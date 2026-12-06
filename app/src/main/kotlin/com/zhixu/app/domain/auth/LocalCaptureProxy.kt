package com.zhixu.app.domain.auth

import androidx.compose.runtime.Immutable
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.vpn.TargetTrafficFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class CaptureProxyState(
    val isRunning: Boolean = false,
    val port: Int = 8899,
    val targetHost: String = PortalCredentials.DEFAULT_HOST,
    val cookieCapturedCount: Int = 0,
    val hasAspxAuth: Boolean = false,
    val hasBearerToken: Boolean = false,
    val statusHint: String = "未启动",
    val errorMessage: String? = null
)

/**
 * Android-native Kotlin loopback HTTP capture proxy.
 *
 * - Listens on localhost (127.0.0.1:port) with zero CA certs and zero root required.
 * - HTTPS CONNECT requests are blind-tunneled untouched (never intercepts or decrypts TLS).
 * - Plaintext HTTP requests/responses matching either the configured [targetHost] or (when blank)
 *   the campus portal protocol signature (`.ASPXAUTH` cookie / `/api/Sch/` Bearer auth) capture
 *   outbound `Cookie` + `Authorization: Bearer` and inbound `Set-Cookie`, preserving the real
 *   observed host and reporting masked progress only (NEVER logging raw secrets).
 */
class LocalCaptureProxy(
    targetHost: String = PortalCredentials.DEFAULT_HOST,
    private val port: Int = 8899,
    private val socketProtector: ((Socket) -> Boolean)? = null
) {
    private val configuredHost: String = PortalCredentials.normalizeHost(targetHost)
    private val configuredBareHost: String = configuredHost.substringBefore(":")
    private val isExplicitMode: Boolean = configuredHost.isNotEmpty()

    private val _state = MutableStateFlow(CaptureProxyState(port = port, targetHost = configuredHost))
    val state: StateFlow<CaptureProxyState> = _state.asStateFlow()

    private val capturedCookies = ConcurrentHashMap<String, String>()
    @Volatile private var discoveredHost: String = ""
    @Volatile private var capturedBearer: String = ""
    @Volatile private var capturedScheme: String = "Bearer"
    @Volatile private var capturedSeenOn: String = ""
    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    fun start(
        scope: CoroutineScope,
        onCredentialsUpdated: (PortalCredentials, isComplete: Boolean) -> Unit
    ) {
        if (_state.value.isRunning) return
        capturedCookies.clear()
        discoveredHost = ""
        capturedBearer = ""
        capturedSeenOn = ""

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val srv = bindLoopbackSocket(port)
                val activePort = srv.localPort
                serverSocket = srv
                _state.value = CaptureProxyState(
                    isRunning = true,
                    port = activePort,
                    targetHost = configuredHost,
                    statusHint = "本地捕获通道已自动启动，请在企业微信打开校园门户日历"
                )

                while (isActive && !srv.isClosed) {
                    val client = try {
                        srv.accept()
                    } catch (_: Exception) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        handleClient(client, onCredentialsUpdated)
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isRunning = false,
                    statusHint = "本地代理不可用",
                    errorMessage = "本地捕获通道初始化失败：${e.message ?: "端口不可用"}"
                )
            } finally {
                stopInternal()
            }
        }
    }

    /**
     * Automatically binds preferred port (default 8899), transparently falling back to nearby
     * loopback ports or an OS-assigned port so users never need to configure ports manually.
     */
    private fun bindLoopbackSocket(preferredPort: Int): ServerSocket {
        val loopback = InetAddress.getByName("127.0.0.1")
        val candidates = listOf(preferredPort) + ((preferredPort + 1)..(preferredPort + 8)).toList() + listOf(0)
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                return ServerSocket(candidate, 50, loopback).apply {
                    reuseAddress = true
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("无法分配本地监听端口")
    }

    fun stop() {
        stopInternal()
        acceptJob?.cancel()
        acceptJob = null
    }

    private fun stopInternal() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = _state.value.copy(
            isRunning = false,
            statusHint = if (_state.value.hasBearerToken && _state.value.cookieCapturedCount > 0) {
                "已捕获完整凭据"
            } else {
                "代理已停止"
            }
        )
    }

    private fun handleClient(
        client: Socket,
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        client.soTimeout = 30_000
        try {
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val (headBytes, restBytes) = readUntilDoubleCrlf(input)
            if (headBytes.isEmpty()) return

            val headText = String(headBytes, Charsets.ISO_8859_1)
            val lines = headText.split("\r\n")
            if (lines.isEmpty()) return
            val parts = lines[0].split(" ")
            if (parts.size < 3) return

            val method = parts[0]
            val target = parts[1]
            val version = parts[2]
            val reqHeaders = parseHeaders(lines.drop(1))

            // 1. HTTPS CONNECT: blind bidirectional TCP tunnel (zero TLS decryption)
            if (method.equals("CONNECT", ignoreCase = true)) {
                val (host, destPort) = parseConnectHostPort(target)
                if (host.isBlank()) return
                openUpstreamSocket(host, destPort).use { upstream ->
                    upstream.soTimeout = 30_000
                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                    tunnelBidirectional(client, upstream)
                }
                return
            }

            // 2. Plaintext HTTP forwarding
            val (hostHeader, path) = if (target.startsWith("http://", ignoreCase = true)) {
                val withoutScheme = target.substring(7)
                val slashIdx = withoutScheme.indexOf('/')
                if (slashIdx >= 0) {
                    withoutScheme.substring(0, slashIdx) to withoutScheme.substring(slashIdx)
                } else {
                    withoutScheme to "/"
                }
            } else {
                val h = reqHeaders.firstOrNull { it.first.equals("Host", ignoreCase = true) }?.second.orEmpty()
                h to target
            }

            if (hostHeader.isBlank()) return
            val normalizedAuthority = PortalCredentials.normalizeHost(hostHeader)
            val bareHost = normalizedAuthority.substringBefore(":")
            val destPort = normalizedAuthority.substringAfter(":", "").toIntOrNull() ?: 80
            if (bareHost.isEmpty()) return

            val observedHost = if (destPort == 80) bareHost else "$bareHost:$destPort"
            var isTarget = isRequestTargetHost(observedHost, bareHost, path, reqHeaders)
            if (isTarget) {
                recordRequestAuth(reqHeaders, path, observedHost, onCredentialsUpdated)
            }

            val contentLength = reqHeaders
                .firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }
                ?.second
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L

            openUpstreamSocket(bareHost, destPort).use { upstream ->
                upstream.soTimeout = 30_000
                val upOut = upstream.getOutputStream()
                val upIn = upstream.getInputStream()

                val forward = StringBuilder()
                forward.append("$method $path $version\r\n")
                for ((k, v) in reqHeaders) {
                    if (k.equals("Proxy-Connection", ignoreCase = true) || k.equals("Connection", ignoreCase = true)) {
                        continue
                    }
                    forward.append("$k: $v\r\n")
                }
                forward.append("Connection: close\r\n\r\n")
                upOut.write(forward.toString().toByteArray(Charsets.ISO_8859_1))
                if (restBytes.isNotEmpty()) {
                    upOut.write(restBytes)
                }
                // Forward any remaining POST/PUT request body bytes cleanly so OAuth callbacks never hang
                var remainingBody = (contentLength - restBytes.size).coerceAtLeast(0L).coerceAtMost(MAX_REQ_BODY_BYTES)
                if (remainingBody > 0L) {
                    val bodyBuf = ByteArray(8192)
                    while (remainingBody > 0L) {
                        val toRead = remainingBody.coerceAtMost(bodyBuf.size.toLong()).toInt()
                        val read = input.read(bodyBuf, 0, toRead)
                        if (read <= 0) break
                        upOut.write(bodyBuf, 0, read)
                        remainingBody -= read
                    }
                }
                upOut.flush()

                val (respHead, respRest) = readUntilDoubleCrlf(upIn)
                if (respHead.isEmpty()) return

                val respLines = String(respHead, Charsets.ISO_8859_1).split("\r\n")
                val respHeaders = parseHeaders(respLines.drop(1))
                if (!isTarget && !isExplicitMode && responseHasAspxAuthCookie(respHeaders)) {
                    discoveredHost = observedHost
                    isTarget = true
                }
                if (isTarget) {
                    recordResponseCookies(respHeaders, observedHost, onCredentialsUpdated)
                }

                output.write(respHead)
                output.write("\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                if (respRest.isNotEmpty()) {
                    output.write(respRest)
                }
                output.flush()

                val buf = ByteArray(16384)
                while (true) {
                    val read = upIn.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } catch (_: Exception) {
            // Normal client timeout or socket close; never log headers or tokens
        } finally {
            runCatching { client.close() }
        }
    }

    private fun parseConnectHostPort(target: String): Pair<String, Int> {
        val trimmed = target.trim()
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx > 1) {
                val host = trimmed.substring(1, closeIdx)
                val port = trimmed.substring(closeIdx + 1).removePrefix(":").toIntOrNull() ?: 443
                return host to port
            }
        }
        val sep = trimmed.lastIndexOf(':')
        return if (sep > 0) {
            trimmed.substring(0, sep) to (trimmed.substring(sep + 1).toIntOrNull() ?: 443)
        } else {
            trimmed to 443
        }
    }

    private fun isRequestTargetHost(
        observedHost: String,
        bareHost: String,
        path: String,
        reqHeaders: List<Pair<String, String>>
    ): Boolean {
        if (isExplicitMode) {
            return observedHost.equals(configuredHost, ignoreCase = true) ||
                bareHost.equals(configuredBareHost, ignoreCase = true)
        }
        val locked = discoveredHost
        if (locked.isNotEmpty() && observedHost.equals(locked, ignoreCase = true)) {
            return true
        }
        val cookieHeader = reqHeaders
            .filter { it.first.equals("Cookie", ignoreCase = true) }
            .joinToString("; ") { it.second }
        val authHeader = reqHeaders.firstOrNull { it.first.equals("Authorization", ignoreCase = true) }?.second.orEmpty()
        val bearerToken = authHeader.trim().split(" ", limit = 2).getOrNull(1).orEmpty().trim()
        if (TargetTrafficFilter.matchesPortalRequestSignature(path, cookieHeader, bearerToken)) {
            discoveredHost = observedHost
            return true
        }
        return false
    }

    private fun responseHasAspxAuthCookie(headers: List<Pair<String, String>>): Boolean {
        return headers.any { (name, value) ->
            name.equals("Set-Cookie", ignoreCase = true) &&
                value.substringBefore(";").substringBefore("=").trim().equals(".ASPXAUTH", ignoreCase = true)
        }
    }

    /**
     * Captures BOTH outbound `Cookie` (for already-logged-in WeCom WebView sessions that do not
     * receive a fresh `Set-Cookie`) AND `Authorization: Bearer ...` headers from target requests.
     */
    private fun recordRequestAuth(
        headers: List<Pair<String, String>>,
        path: String,
        observedHost: String,
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        var changed = false

        for ((name, value) in headers) {
            if (name.equals("Cookie", ignoreCase = true) && value.isNotBlank()) {
                value.split(";").forEach { part ->
                    val eqIdx = part.indexOf('=')
                    if (eqIdx > 0) {
                        val k = part.substring(0, eqIdx).trim()
                        val v = part.substring(eqIdx + 1).trim()
                        if (k.isNotEmpty() && v.isNotEmpty() && capturedCookies[k] != v) {
                            capturedCookies[k] = v
                            changed = true
                        }
                    }
                }
            }
        }

        val authValue = headers.firstOrNull { it.first.equals("Authorization", ignoreCase = true) }?.second
        if (!authValue.isNullOrBlank()) {
            val split = authValue.trim().split(" ", limit = 2)
            val scheme = split.getOrNull(0).orEmpty().ifBlank { "Bearer" }
            val token = split.getOrNull(1)?.trim().orEmpty()
            if (token.isNotEmpty() && token != capturedBearer) {
                capturedScheme = scheme
                capturedBearer = token
                capturedSeenOn = path
                changed = true
            }
        }

        if (changed) {
            emitCapturedSnapshot(observedHost, onCredentialsUpdated)
        }
    }

    private fun recordResponseCookies(
        headers: List<Pair<String, String>>,
        observedHost: String,
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        var changed = false
        for ((name, value) in headers) {
            if (!name.equals("Set-Cookie", ignoreCase = true)) continue
            val pair = value.substringBefore(";").trim()
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val k = pair.substring(0, eqIdx).trim()
            val v = pair.substring(eqIdx + 1).trim()
            if (k.isNotEmpty() && capturedCookies[k] != v) {
                capturedCookies[k] = v
                changed = true
            }
        }
        if (changed) {
            emitCapturedSnapshot(observedHost, onCredentialsUpdated)
        }
    }

    private fun emitCapturedSnapshot(
        observedHost: String,
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        val resolvedHost = when {
            isExplicitMode -> configuredHost
            observedHost.isNotBlank() -> observedHost
            else -> discoveredHost
        }
        val cookieHeader = capturedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val hasAspx = capturedCookies.keys.any { it.equals(".ASPXAUTH", ignoreCase = true) }
        val hasBearer = capturedBearer.isNotBlank()
        val complete = hasBearer && capturedCookies.isNotEmpty()

        val hint = when {
            complete -> "已同时捕获 Cookie 与 Bearer 令牌，正在安全保存并验证"
            hasBearer -> "已捕获 Bearer 令牌，正在等待会话 Cookie"
            capturedCookies.isNotEmpty() -> "已捕获 ${capturedCookies.size} 项 Cookie，请在校园门户内打开“日程/课表”以捕获 API 令牌"
            else -> _state.value.statusHint
        }

        _state.value = _state.value.copy(
            targetHost = resolvedHost,
            cookieCapturedCount = capturedCookies.size,
            hasAspxAuth = hasAspx,
            hasBearerToken = hasBearer,
            statusHint = hint,
            errorMessage = null
        )

        onCredentialsUpdated(
            PortalCredentials(
                cookieHeader = cookieHeader,
                bearerToken = capturedBearer,
                host = resolvedHost,
                authScheme = capturedScheme,
                authSeenOn = capturedSeenOn
            ),
            complete
        )
    }

    private fun openUpstreamSocket(host: String, port: Int): Socket {
        val sock = Socket()
        socketProtector?.invoke(sock)
        sock.connect(java.net.InetSocketAddress(host, port), 10_000)
        return sock
    }

    private fun parseHeaders(lines: List<String>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (line in lines) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                out.add(line.substring(0, idx).trim() to line.substring(idx + 1).trim())
            }
        }
        return out
    }

    private fun readUntilDoubleCrlf(input: InputStream): Pair<ByteArray, ByteArray> {
        val buf = ByteArrayOutputStream()
        val chunk = ByteArray(4096)
        while (buf.size() < 512 * 1024) {
            val n = input.read(chunk)
            if (n <= 0) break
            buf.write(chunk, 0, n)
            val bytes = buf.toByteArray()
            val idx = indexOfDoubleCrlf(bytes)
            if (idx >= 0) {
                return bytes.copyOfRange(0, idx) to bytes.copyOfRange(idx + 4, bytes.size)
            }
        }
        return buf.toByteArray() to ByteArray(0)
    }

    private fun indexOfDoubleCrlf(data: ByteArray): Int {
        for (i in 0..data.size - 4) {
            if (data[i] == 13.toByte() && data[i + 1] == 10.toByte() &&
                data[i + 2] == 13.toByte() && data[i + 3] == 10.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun tunnelBidirectional(a: Socket, b: Socket) {
        val t = Thread {
            pumpStream(a, b)
        }
        t.isDaemon = true
        t.start()
        pumpStream(b, a)
        runCatching { t.join(1000) }
    }

    private fun pumpStream(src: Socket, dst: Socket) {
        try {
            val inp = src.getInputStream()
            val out = dst.getOutputStream()
            val buf = ByteArray(16384)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { src.shutdownInput() }
            runCatching { dst.shutdownOutput() }
        }
    }

    companion object {
        private const val MAX_REQ_BODY_BYTES = 4L * 1024L * 1024L
    }
}

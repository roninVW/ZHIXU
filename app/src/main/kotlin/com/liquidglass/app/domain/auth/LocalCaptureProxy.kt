package com.liquidglass.app.domain.auth

import androidx.compose.runtime.Immutable
import com.liquidglass.app.data.auth.PortalCredentials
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
 * Android-native Kotlin port of zx-portal-auth `proxy_capture.py`.
 *
 * - Listens on localhost (127.0.0.1:port) with zero CA certs and zero root required.
 * - HTTPS CONNECT requests are blind-tunneled untouched (never intercepts or decrypts TLS).
 * - Plaintext HTTP requests/responses for `zx.pzhu.cn` capture `Set-Cookie` and
 *   `Authorization: Bearer ...` headers and report masked progress (NEVER logging raw secrets).
 */
class LocalCaptureProxy(
    private val targetHost: String = PortalCredentials.DEFAULT_HOST,
    private val port: Int = 8899,
    private val socketProtector: ((Socket) -> Boolean)? = null
) {
    private val _state = MutableStateFlow(CaptureProxyState(port = port, targetHost = targetHost))
    val state: StateFlow<CaptureProxyState> = _state.asStateFlow()

    private val capturedCookies = ConcurrentHashMap<String, String>()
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
                    targetHost = targetHost,
                    statusHint = "本地捕获通道已自动启动，请在企业微信打开智行校园日历"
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
     * Automatically binds preferred port (default 8899 from zx-portal-auth),
     * transparently falling back to nearby loopback ports or an OS-assigned port
     * so users never need to configure ports manually.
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
                val hostPort = target.split(":")
                val host = hostPort[0]
                val destPort = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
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
            val hostParts = hostHeader.split(":")
            val bareHost = hostParts[0]
            val destPort = hostParts.getOrNull(1)?.toIntOrNull() ?: 80

            val isTarget = bareHost.equals(targetHost, ignoreCase = true)
            if (isTarget) {
                recordRequestAuth(reqHeaders, path, onCredentialsUpdated)
            }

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
                upOut.flush()

                val (respHead, respRest) = readUntilDoubleCrlf(upIn)
                if (respHead.isEmpty()) return

                if (isTarget) {
                    val respLines = String(respHead, Charsets.ISO_8859_1).split("\r\n")
                    val respHeaders = parseHeaders(respLines.drop(1))
                    recordResponseCookies(respHeaders, onCredentialsUpdated)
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

    private fun recordRequestAuth(
        headers: List<Pair<String, String>>,
        path: String,
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        val authValue = headers.firstOrNull { it.first.equals("Authorization", ignoreCase = true) }?.second ?: return
        val split = authValue.trim().split(" ", limit = 2)
        val scheme = split.getOrNull(0).orEmpty().ifBlank { "Bearer" }
        val token = split.getOrNull(1)?.trim().orEmpty()
        if (token.isEmpty() || token == capturedBearer) return

        capturedScheme = scheme
        capturedBearer = token
        capturedSeenOn = path
        emitCapturedSnapshot(onCredentialsUpdated)
    }

    private fun recordResponseCookies(
        headers: List<Pair<String, String>>,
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
            emitCapturedSnapshot(onCredentialsUpdated)
        }
    }

    private fun emitCapturedSnapshot(
        onCredentialsUpdated: (PortalCredentials, Boolean) -> Unit
    ) {
        val cookieHeader = capturedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val hasAspx = capturedCookies.keys.any { it.equals(".ASPXAUTH", ignoreCase = true) }
        val hasBearer = capturedBearer.isNotBlank()
        val complete = hasBearer && capturedCookies.isNotEmpty()

        val hint = when {
            complete -> "已同时捕获 Cookie 与 Bearer 令牌，正在安全保存并验证"
            hasBearer -> "已捕获 Bearer 令牌，正在等待会话 Cookie"
            capturedCookies.isNotEmpty() -> "已捕获 ${capturedCookies.size} 项 Cookie，请在智行校园内打开“日程/课表”以捕获 API 令牌"
            else -> _state.value.statusHint
        }

        _state.value = _state.value.copy(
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
                host = targetHost,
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
}

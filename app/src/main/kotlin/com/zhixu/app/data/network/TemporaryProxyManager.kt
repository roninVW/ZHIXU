package com.zhixu.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.ProxyInfo
import androidx.compose.runtime.Immutable
import com.zhixu.app.data.auth.CaptureProgressSnapshot
import com.zhixu.app.data.auth.PacketCaptureManager
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.domain.auth.LocalCaptureProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

enum class TemporaryProxyStatus(val badgeLabel: String) {
    Checking("检测中"),
    Ready("已就绪"),
    Capturing("捕获中"),
    Captured("已捕获"),
    NetworkUnavailable("网络异常"),
    Timeout("连接超时"),
    FallbackRequired("建议导入")
}

@Immutable
data class TemporaryProxyState(
    val status: TemporaryProxyStatus = TemporaryProxyStatus.Checking,
    val statusText: String = "正在自动检测网络环境…",
    val isRunning: Boolean = false,
    val hasNetwork: Boolean = true,
    val networkLabel: String = "检测中",
    val activePort: Int = 8899,
    val captureProgress: CaptureProgressSnapshot = CaptureProgressSnapshot(),
    val requiresUserAttention: Boolean = false,
    val attentionHint: String? = null
)

/**
 * Controlled temporary local loopback HTTP proxy lifecycle manager.
 *
 * Architecture & security guarantees:
 * - Reuses the verified `zx-portal-auth` plaintext loopback capture protocol (`LocalCaptureProxy`)
 *   and delegates minimal-field extraction to [PacketCaptureManager] (decoupled from UI).
 * - Automatically selects an available loopback port (prefers 8899, transparently falls back)
 *   and releases all sockets on completion, cancellation, error, or timeout — ZERO manual user config.
 * - Never installs CA certificates, never silently alters system Wi-Fi settings, never decrypts TLS
 *   (`CONNECT` is strictly blind-tunneled), and never writes credentials to logs.
 * - Gracefully degrades to `cookies.json` import or manual entry whenever local proxy capture is
 *   blocked by Android network isolation or port errors.
 */
class TemporaryProxyManager(
    context: Context,
    private val packetCaptureManager: PacketCaptureManager,
    targetHost: String = PortalCredentials.DEFAULT_HOST
) {
    private val appContext = context.applicationContext
    @Volatile private var activeTargetHost: String = PortalCredentials.normalizeHost(targetHost)
    private var captureProxy = LocalCaptureProxy(targetHost = activeTargetHost, port = DEFAULT_PORT)

    private val _state = MutableStateFlow(TemporaryProxyState())
    val state: StateFlow<TemporaryProxyState> = _state.asStateFlow()

    private var detectJob: Job? = null
    private var watcherJob: Job? = null
    private var collectorJob: Job? = null

    fun updateTargetHost(host: String) {
        val normalized = PortalCredentials.normalizeHost(host)
        activeTargetHost = if (PortalCredentials.isUsableHost(normalized)) normalized else ""
        if (!_state.value.isRunning) {
            captureProxy = LocalCaptureProxy(targetHost = activeTargetHost, port = DEFAULT_PORT)
        }
    }

    fun detectEnvironment(scope: CoroutineScope) {
        if (_state.value.isRunning) return
        detectJob?.cancel()
        detectJob = scope.launch {
            _state.value = _state.value.copy(
                status = TemporaryProxyStatus.Checking,
                statusText = "正在自动检测网络与代理环境…",
                requiresUserAttention = false,
                attentionHint = null
            )

            val env = withContext(Dispatchers.IO) { inspectNetworkEnvironment() }
            if (!env.hasInternet) {
                _state.value = _state.value.copy(
                    status = TemporaryProxyStatus.NetworkUnavailable,
                    statusText = "当前无网络连接，请检查 Wi-Fi 或移动数据",
                    hasNetwork = false,
                    networkLabel = "未连接",
                    requiresUserAttention = true,
                    attentionHint = "恢复网络后可重新检测，或直接导入已有凭据文件。"
                )
                return@launch
            }

            val hostToProbe = activeTargetHost
            if (!PortalCredentials.isUsableHost(hostToProbe)) {
                _state.value = _state.value.copy(
                    status = TemporaryProxyStatus.Ready,
                    statusText = "${env.networkTypeLabel} · 网络正常，开启临时 VPN 后将自动识别校园门户",
                    hasNetwork = true,
                    networkLabel = env.networkTypeLabel,
                    requiresUserAttention = false,
                    attentionHint = null
                )
                return@launch
            }

            when (val probe = withContext(Dispatchers.IO) { probePortalReachability(hostToProbe) }) {
                ProbeResult.Reachable -> {
                    val matched = env.isLoopbackProxyTo(captureProxy.state.value.port)
                    _state.value = _state.value.copy(
                        status = TemporaryProxyStatus.Ready,
                        statusText = if (matched) {
                            "${env.networkTypeLabel} · 临时代理通道已自动连接"
                        } else {
                            "${env.networkTypeLabel} · 校园门户可达，可一键启动临时代理捕获"
                        },
                        hasNetwork = true,
                        networkLabel = env.networkTypeLabel,
                        requiresUserAttention = false,
                        attentionHint = null
                    )
                }

                ProbeResult.Timeout -> {
                    _state.value = _state.value.copy(
                        status = TemporaryProxyStatus.Timeout,
                        statusText = "连接校园门户超时，当前网络可能受限",
                        hasNetwork = true,
                        networkLabel = env.networkTypeLabel,
                        requiresUserAttention = true,
                        attentionHint = "可检查校园网连接，或改用右上角“导入凭据文件”。"
                    )
                }

                is ProbeResult.NetworkError -> {
                    _state.value = _state.value.copy(
                        status = TemporaryProxyStatus.NetworkUnavailable,
                        statusText = "无法连接校园门户：${probe.reason}",
                        hasNetwork = true,
                        networkLabel = env.networkTypeLabel,
                        requiresUserAttention = true,
                        attentionHint = "可切换网络后重试，或直接导入凭据文件。"
                    )
                }
            }
        }
    }

    /**
     * Automatically creates, manages, and tears down a temporary local loopback proxy session.
     * Immediately releases sockets once complete credentials are captured or on error/timeout.
     */
    fun startTemporaryCapture(
        scope: CoroutineScope,
        onCredentialsCaptured: (PortalCredentials, isComplete: Boolean) -> Unit
    ) {
        if (_state.value.isRunning) return
        detectJob?.cancel()
        watcherJob?.cancel()
        packetCaptureManager.reset(activeTargetHost)
        captureProxy = LocalCaptureProxy(targetHost = activeTargetHost, port = DEFAULT_PORT)

        scope.launch {
            _state.value = _state.value.copy(
                status = TemporaryProxyStatus.Checking,
                statusText = "正在自动创建临时本地代理…",
                captureProgress = CaptureProgressSnapshot(),
                requiresUserAttention = false,
                attentionHint = null
            )

            val env = withContext(Dispatchers.IO) { inspectNetworkEnvironment() }
            if (!env.hasInternet) {
                _state.value = _state.value.copy(
                    status = TemporaryProxyStatus.NetworkUnavailable,
                    statusText = "网络不可用，已自动退回导入模式",
                    hasNetwork = false,
                    networkLabel = "未连接",
                    requiresUserAttention = true,
                    attentionHint = "请检查网络，或直接导入 cookies.json 完成授权。"
                )
                return@launch
            }

            collectorJob?.cancel()
            collectorJob = scope.launch {
                captureProxy.state.collect { raw ->
                    val snap = packetCaptureManager.snapshot.value
                    val cur = _state.value
                    when {
                        raw.errorMessage != null -> {
                            stopTemporaryCapture()
                            _state.value = cur.copy(
                                status = TemporaryProxyStatus.FallbackRequired,
                                isRunning = false,
                                statusText = "临时代理不可用，请改用导入凭据文件",
                                activePort = raw.port,
                                captureProgress = snap,
                                requiresUserAttention = true,
                                attentionHint = "本地端口初始化异常，不影响通过“导入文件”或手动方式授权。"
                            )
                        }

                        raw.isRunning -> {
                            val msg = when {
                                snap.isComplete -> "已捕获必要凭据，正在释放临时代理并校验有效性…"
                                snap.cookieCount > 0 -> "已捕获会话 Cookie，请在企业微信打开“日程”以获取令牌"
                                snap.hasBearerToken -> "已捕获访问令牌，正在等待会话确认…"
                                else -> "临时代理运行中，请在企业微信打开“校园门户 → 日程”"
                            }
                            _state.value = cur.copy(
                                status = if (snap.isComplete) TemporaryProxyStatus.Captured else TemporaryProxyStatus.Capturing,
                                isRunning = true,
                                hasNetwork = true,
                                networkLabel = env.networkTypeLabel,
                                activePort = raw.port,
                                captureProgress = snap,
                                statusText = msg
                            )
                        }

                        else -> {
                            _state.value = cur.copy(
                                status = if (snap.isComplete) TemporaryProxyStatus.Captured else TemporaryProxyStatus.Ready,
                                isRunning = false,
                                activePort = raw.port,
                                captureProgress = snap,
                                statusText = if (snap.isComplete) {
                                    "凭据已捕获并释放临时代理，正在验证有效性…"
                                } else {
                                    "临时代理已停止并释放资源"
                                }
                            )
                        }
                    }
                }
            }

            captureProxy.start(scope) { rawPacket, _ ->
                val filtered = packetCaptureManager.ingestProxyPacket(rawPacket) ?: return@start
                val (normalized, isComplete) = filtered
                val snap = packetCaptureManager.snapshot.value
                _state.value = _state.value.copy(
                    captureProgress = snap,
                    status = if (isComplete) TemporaryProxyStatus.Captured else TemporaryProxyStatus.Capturing,
                    statusText = if (isComplete) {
                        "已捕获必要凭据，正在释放临时代理并验证有效性…"
                    } else if (snap.cookieCount > 0) {
                        "已捕获会话 Cookie，请在企业微信打开“日程”获取访问令牌"
                    } else {
                        "已捕获访问令牌，正在等待会话确认…"
                    }
                )
                if (isComplete) {
                    // Release temporary proxy immediately upon complete capture
                    stopTemporaryCapture()
                }
                onCredentialsCaptured(normalized, isComplete)
            }

            // Watchdog: if Android isolates third-party app traffic from loopback, show graceful guidance
            // after 15s and automatically release idle temporary proxy after 3 minutes.
            watcherJob = scope.launch {
                delay(15_000L)
                val mid = _state.value
                if (mid.isRunning && !mid.captureProgress.isComplete &&
                    mid.captureProgress.cookieCount == 0 && !mid.captureProgress.hasBearerToken
                ) {
                    val latestEnv = withContext(Dispatchers.IO) { inspectNetworkEnvironment() }
                    if (!latestEnv.isLoopbackProxyTo(mid.activePort)) {
                        _state.value = mid.copy(
                            requiresUserAttention = true,
                            attentionHint = "Android 默认隔离其他应用流量（本应用不会静默修改系统代理或安装证书）。如需从企业微信捕获，可临时在系统 Wi-Fi 将代理指向本机（127.0.0.1:${mid.activePort}），或直接点击“导入文件”。"
                        )
                    }
                }

                // Auto-release temporary proxy after max idle window so no background socket lingers
                delay(165_000L)
                if (_state.value.isRunning) {
                    stopTemporaryCapture()
                    _state.value = _state.value.copy(
                        status = TemporaryProxyStatus.Timeout,
                        statusText = "临时代理等待超时，已自动释放资源",
                        requiresUserAttention = true,
                        attentionHint = "可重新一键启动，或直接通过“导入文件”完成授权。"
                    )
                }
            }
        }
    }

    fun stopTemporaryCapture() {
        watcherJob?.cancel()
        watcherJob = null
        captureProxy.stop()
    }

    fun release() {
        detectJob?.cancel()
        watcherJob?.cancel()
        collectorJob?.cancel()
        captureProxy.stop()
    }

    private data class NetworkEnvironment(
        val hasInternet: Boolean,
        val networkTypeLabel: String,
        val systemProxyHost: String?,
        val systemProxyPort: Int
    ) {
        fun isLoopbackProxyTo(port: Int): Boolean {
            val h = systemProxyHost?.trim().orEmpty()
            return (h == "127.0.0.1" || h.equals("localhost", ignoreCase = true)) && systemProxyPort == port
        }
    }

    private sealed class ProbeResult {
        data object Reachable : ProbeResult()
        data object Timeout : ProbeResult()
        data class NetworkError(val reason: String) : ProbeResult()
    }

    private fun inspectNetworkEnvironment(): NetworkEnvironment {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = if (activeNetwork != null) cm.getNetworkCapabilities(activeNetwork) else null
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val typeLabel = when {
            caps == null -> "未连接"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN 网络"
            else -> "已联网"
        }

        val defaultProxy: ProxyInfo? = runCatching { cm?.defaultProxy }.getOrNull()
        val proxyHost = defaultProxy?.host?.takeIf { it.isNotBlank() }
            ?: System.getProperty("http.proxyHost")?.takeIf { it.isNotBlank() }
        val proxyPort = defaultProxy?.port?.takeIf { it > 0 }
            ?: System.getProperty("http.proxyPort")?.toIntOrNull()
            ?: -1

        return NetworkEnvironment(
            hasInternet = hasInternet,
            networkTypeLabel = typeLabel,
            systemProxyHost = proxyHost,
            systemProxyPort = proxyPort
        )
    }

    private fun probePortalReachability(host: String): ProbeResult {
        var conn: HttpURLConnection? = null
        return try {
            val probeUrl = "http://$host/"
            conn = (URL(probeUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
            }
            conn.responseCode
            ProbeResult.Reachable
        } catch (_: SocketTimeoutException) {
            ProbeResult.Timeout
        } catch (_: UnknownHostException) {
            ProbeResult.NetworkError("域名解析失败")
        } catch (e: IOException) {
            ProbeResult.NetworkError(e.localizedMessage ?: "连接中断")
        } catch (e: Exception) {
            ProbeResult.NetworkError(e.localizedMessage ?: "检测异常")
        } finally {
            conn?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_PORT = 8899
        private const val PROBE_TIMEOUT_MS = 3_500
    }
}

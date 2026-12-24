package com.zhixu.app.data.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.compose.runtime.Immutable
import com.zhixu.app.data.auth.CaptureProgressSnapshot
import com.zhixu.app.data.auth.PacketCaptureManager
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.schedule.maintenance.MaintenanceTrigger
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceEngine
import com.zhixu.app.domain.auth.LocalCaptureProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean

enum class VpnCaptureStatus(val badgeLabel: String) {
    Idle("未启动"),
    Preparing("准备中"),
    Running("VPN 运行中"),
    Captured("已捕获"),
    PermissionDenied("未授权 VPN"),
    Error("启动失败")
}

@Immutable
data class VpnCaptureState(
    val status: VpnCaptureStatus = VpnCaptureStatus.Idle,
    val statusText: String = "点击一键启动应用内临时 VPN 捕获凭据",
    val isRunning: Boolean = false,
    val captureProgress: CaptureProgressSnapshot = CaptureProgressSnapshot(),
    val errorHint: String? = null
)

data class VpnCapturedEvent(
    val credentials: PortalCredentials,
    val isComplete: Boolean
)

/**
 * Process-local state bridge decoupling [PortalCaptureVpnService] from ViewModels & Compose UI.
 * Exposes ONLY redacted progress snapshots and structured credential events (zero logging of secrets).
 */
object VpnCaptureBridge {
    private val _state = MutableStateFlow(VpnCaptureState())
    val state: StateFlow<VpnCaptureState> = _state.asStateFlow()

    private val _capturedEvents = MutableSharedFlow<VpnCapturedEvent>(extraBufferCapacity = 8)
    val capturedEvents: SharedFlow<VpnCapturedEvent> = _capturedEvents.asSharedFlow()

    internal fun updateState(transform: (VpnCaptureState) -> VpnCaptureState) {
        _state.value = transform(_state.value)
    }

    internal fun emitCaptured(credentials: PortalCredentials, isComplete: Boolean) {
        _capturedEvents.tryEmit(VpnCapturedEvent(credentials, isComplete))
    }

    fun reportPermissionDenied() {
        _state.value = VpnCaptureState(
            status = VpnCaptureStatus.PermissionDenied,
            statusText = "未授予系统 VPN 权限，可改用导入文件或手动方式",
            isRunning = false,
            errorHint = "您取消了系统 VPN 授权，已有凭据与课表数据均不受影响，也可改用导入 cookies.json 或手动填入。"
        )
    }

    fun resetToIdle() {
        _state.value = VpnCaptureState()
    }
}

/**
 * Controlled Android [VpnService] global proxy tunnel for campus portal credential capture.
 *
 * Key engineering & security guarantees:
 * - Establishes a real local TUN interface (MTU 1500, IPv4 routing + real system DNS + IPv6 bypass
 *   via `allowFamily(AF_INET6)`) with genuine `protect()`-ed TCP & UDP socket forwarding
 *   ([TunPacketForwarder]) so ALL unrelated apps, DNS, and HTTPS continue working transparently.
 * - Excludes our own app (`addDisallowedApplication(packageName)`) to prevent routing loops.
 * - On Android 10+ (API 29+), attaches a local protected loopback HTTP proxy via `setHttpProxy`
 *   in addition to raw TUN forwarding so WebView / WeCom HTTP traffic is captured cleanly with
 *   zero manual proxy parameters.
 * - Supports both explicit portal host matching and automatic portal host discovery on plaintext
 *   HTTP traffic when no host is preconfigured. Zero CA certs, zero TLS decryption, zero secret logs.
 * - Automatically tears down the TUN interface and foreground notification immediately upon
 *   complete credential capture, user stop, system revocation, or idle timeout.
 */
class PortalCaptureVpnService : VpnService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionActive = AtomicBoolean(false)
    private val completedThisSession = AtomicBoolean(false)

    @Volatile private var trafficFilter = TargetTrafficFilter("")
    @Volatile private var packetCaptureManager = PacketCaptureManager("")

    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunForwarder: TunPacketForwarder? = null
    private var localHttpProxy: LocalCaptureProxy? = null
    private var idleTimeoutJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnSession(reason = "临时 VPN 已停止并恢复常规网络")
                return START_NOT_STICKY
            }

            else -> {
                val rawHost = intent?.getStringExtra(EXTRA_TARGET_HOST).orEmpty()
                val resolvedTarget = PortalCredentials.normalizeHost(rawHost).let { h ->
                    if (PortalCredentials.isUsableHost(h)) h else PortalCredentials.DEFAULT_HOST
                }
                startVpnSession(resolvedTarget)
                return START_NOT_STICKY
            }
        }
    }

    private fun startVpnSession(sessionTargetHost: String) {
        if (!sessionActive.compareAndSet(false, true)) return
        completedThisSession.set(false)

        VpnCaptureBridge.updateState {
            VpnCaptureState(
                status = VpnCaptureStatus.Preparing,
                statusText = "正在建立临时本地 VPN 隧道…",
                isRunning = false,
                captureProgress = CaptureProgressSnapshot(detectedHost = sessionTargetHost),
                errorHint = null
            )
        }

        try {
            startForegroundNotification()
        } catch (e: Exception) {
            sessionActive.set(false)
            VpnCaptureBridge.updateState {
                VpnCaptureState(
                    status = VpnCaptureStatus.Error,
                    statusText = "无法启动前台 VPN 服务",
                    isRunning = false,
                    errorHint = "前台服务启动受限（${e.javaClass.simpleName}），已回退至导入文件与手动授权。"
                )
            }
            stopSelf()
            return
        }

        serviceScope.launch {
            val activeFilter = TargetTrafficFilter(sessionTargetHost)
            val activeCaptureManager = PacketCaptureManager(sessionTargetHost)
            trafficFilter = activeFilter
            packetCaptureManager = activeCaptureManager
            activeFilter.refreshTargetIps()

            // 1. Start loop-safe local HTTP proxy with protected upstream sockets (for API 29+ setHttpProxy)
            val httpProxy = LocalCaptureProxy(
                targetHost = sessionTargetHost,
                port = 8899,
                socketProtector = { sock -> protect(sock) }
            )
            localHttpProxy = httpProxy
            httpProxy.start(serviceScope) { rawPacket, _ ->
                handleObservedPacket(rawPacket)
            }

            // Wait briefly for LocalCaptureProxy to bind its loopback port
            var waited = 0
            while (!httpProxy.state.value.isRunning && httpProxy.state.value.errorMessage == null && waited < 15) {
                delay(50)
                waited++
            }
            val boundProxyPort = httpProxy.state.value.port.takeIf { httpProxy.state.value.isRunning }

            // 2. Build real VPN TUN interface with system DNS, IPv4 routing, IPv6 allow, and self-exclusion
            val dnsList = discoverActiveIpv4Dns()
            val pfd = try {
                val builder = Builder()
                    .setSession("校园课表临时授权通道")
                    .setMtu(VPN_MTU)
                    .addAddress(TUN_IPV4_ADDRESS, 32)
                    .addRoute("0.0.0.0", 0)

                dnsList.forEach { dns ->
                    runCatching { builder.addDnsServer(dns) }
                }

                // Allow IPv6 natively without blackholing IPv6 traffic
                runCatching { builder.allowFamily(OsConstants.AF_INET6) }

                // Exclude our own app so API verification & proxy upstream sockets never loop back
                runCatching { builder.addDisallowedApplication(packageName) }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    builder.setMetered(false)
                    if (boundProxyPort != null) {
                        builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", boundProxyPort))
                    }
                }

                builder.establish()
            } catch (_: Exception) {
                null
            }

            if (pfd == null) {
                httpProxy.stop()
                localHttpProxy = null
                sessionActive.set(false)
                VpnCaptureBridge.updateState {
                    VpnCaptureState(
                        status = VpnCaptureStatus.Error,
                        statusText = "创建 VPN 隧道失败，已自动回退常规方式",
                        isRunning = false,
                        errorHint = "系统未建立 VPN 接口（可能已有其他 VPN 正在运行），可使用“导入文件”或手动填入。"
                    )
                }
                stopSelfSafely()
                return@launch
            }

            vpnInterface = pfd

            // 3. Start genuine IPv4/IPv6 TCP+UDP forwarder so ALL unrelated traffic stays 100% connected
            val tunIn = FileInputStream(pfd.fileDescriptor)
            val tunOut = FileOutputStream(pfd.fileDescriptor)
            val forwarder = TunPacketForwarder(
                tunInput = tunIn,
                tunOutput = tunOut,
                protectSocket = { sock -> protect(sock) },
                protectDatagram = { dg -> protect(dg) },
                trafficFilter = activeFilter,
                onTargetPacketObserved = { rawPacket -> handleObservedPacket(rawPacket) }
            )
            tunForwarder = forwarder
            forwarder.start(serviceScope)

            val runningPrompt = if (sessionTargetHost.isNotEmpty()) {
                "临时 VPN 运行中（目标：$sessionTargetHost，其他流量正常放行），请在企业微信打开“校园门户 → 日程”"
            } else {
                "临时 VPN 运行中（自动识别校园门户，其他流量正常放行），请在企业微信打开“校园门户 → 日程”"
            }
            VpnCaptureBridge.updateState {
                VpnCaptureState(
                    status = VpnCaptureStatus.Running,
                    statusText = runningPrompt,
                    isRunning = true,
                    captureProgress = CaptureProgressSnapshot(detectedHost = sessionTargetHost),
                    errorHint = null
                )
            }

            // 4. Safety idle timeout: automatically release VPN after 3 minutes so it never stays occupied
            idleTimeoutJob?.cancel()
            idleTimeoutJob = serviceScope.launch {
                delay(MAX_VPN_IDLE_MS)
                stopVpnSession(reason = "临时 VPN 等待超时，已自动关闭并恢复网络")
            }
        }
    }

    private fun handleObservedPacket(raw: PortalCredentials) {
        if (completedThisSession.get()) return
        val filtered = packetCaptureManager.ingestProxyPacket(raw) ?: return
        val (normalized, isComplete) = filtered
        val snap = packetCaptureManager.snapshot.value

        if (isComplete) {
            if (!completedThisSession.compareAndSet(false, true)) return
            VpnCaptureBridge.emitCaptured(normalized, true)
            VpnCaptureBridge.updateState {
                VpnCaptureState(
                    status = VpnCaptureStatus.Captured,
                    statusText = "已捕获必要凭据并自动关闭临时 VPN，正在验证有效性…",
                    isRunning = false,
                    captureProgress = snap,
                    errorHint = null
                )
            }
            // Immediately release TUN & sockets, then verify credentials off-main-thread and notify
            // once confirmed valid (works even if MainActivity is backgrounded or reclaimed)
            val appCtx = applicationContext
            serviceScope.launch {
                delay(180)
                stopVpnSession(reason = null, preserveCapturedStatus = true)
            }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
                val verification = ScheduleMaintenanceEngine.verifyAndCommitVpnCapture(appCtx, normalized)
                if (verification.verified) {
                    VpnCaptureBridge.updateState { cur ->
                        cur.copy(
                            status = VpnCaptureStatus.Captured,
                            statusText = "凭证已验证有效并已安全保存，正在同步课表…",
                            isRunning = false,
                            errorHint = null
                        )
                    }
                    ScheduleMaintenanceEngine.runMaintenance(
                        context = appCtx,
                        trigger = MaintenanceTrigger.POST_CREDENTIAL_RECOVERY
                    )
                } else {
                    VpnCaptureBridge.updateState { cur ->
                        cur.copy(
                            status = VpnCaptureStatus.Error,
                            statusText = "捕获到的凭证验证未通过，请重试",
                            isRunning = false,
                            errorHint = verification.summary
                        )
                    }
                }
            }
        } else {
            VpnCaptureBridge.emitCaptured(normalized, false)
            val hostLabel = snap.detectedHost.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
            val hint = when {
                snap.cookieCount > 0 -> "已捕获会话 Cookie$hostLabel，请在企业微信打开“日程”以获取访问令牌"
                snap.hasBearerToken -> "已捕获访问令牌$hostLabel，正在等待会话确认…"
                else -> "临时 VPN 运行中，请在企业微信打开“校园门户 → 日程”"
            }
            VpnCaptureBridge.updateState { cur ->
                cur.copy(
                    status = VpnCaptureStatus.Running,
                    statusText = hint,
                    isRunning = true,
                    captureProgress = snap
                )
            }
        }
    }

    private fun stopVpnSession(reason: String?, preserveCapturedStatus: Boolean = false) {
        idleTimeoutJob?.cancel()
        idleTimeoutJob = null
        tunForwarder?.stop()
        tunForwarder = null
        localHttpProxy?.stop()
        localHttpProxy = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        sessionActive.set(false)

        if (!preserveCapturedStatus) {
            val snap = packetCaptureManager.snapshot.value
            VpnCaptureBridge.updateState { cur ->
                val keepError = cur.status == VpnCaptureStatus.Error || cur.status == VpnCaptureStatus.PermissionDenied
                if (keepError && reason == null) {
                    cur.copy(isRunning = false)
                } else {
                    VpnCaptureState(
                        status = if (snap.isComplete) VpnCaptureStatus.Captured else VpnCaptureStatus.Idle,
                        statusText = reason ?: "临时 VPN 已关闭，网络已恢复",
                        isRunning = false,
                        captureProgress = snap,
                        errorHint = null
                    )
                }
            }
        }

        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
        stopSelf()
    }

    override fun onRevoke() {
        super.onRevoke()
        stopVpnSession(reason = "系统已断开临时 VPN，网络已恢复")
    }

    override fun onDestroy() {
        stopVpnSession(reason = null, preserveCapturedStatus = VpnCaptureBridge.state.value.status == VpnCaptureStatus.Captured)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun discoverActiveIpv4Dns(): List<String> {
        val discovered = mutableListOf<String>()
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val linkProps = if (active != null) cm.getLinkProperties(active) else null
            linkProps?.dnsServers?.forEach { addr ->
                if (addr is Inet4Address) {
                    addr.hostAddress?.takeIf { it.isNotBlank() && !it.startsWith("127.") }?.let {
                        discovered.add(it)
                    }
                }
            }
        }
        if (discovered.isEmpty()) {
            discovered.addAll(listOf("223.5.5.5", "8.8.8.8"))
        }
        return discovered.distinct().take(3)
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "课表授权临时 VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "用于校园门户课表授权期间的临时本地流量筛选，完成后自动关闭"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, PortalCaptureVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1001,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("课表授权临时 VPN 运行中")
            .setContentText("仅观察校园门户必要凭据，其他流量正常放行")
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "立即停止",
                    stopPending
                ).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.zhixu.app.vpn.START"
        const val ACTION_STOP = "com.zhixu.app.vpn.STOP"
        const val EXTRA_TARGET_HOST = "com.zhixu.app.vpn.EXTRA_TARGET_HOST"

        private const val TUN_IPV4_ADDRESS = "10.120.0.2"
        private const val VPN_MTU = 1500
        private const val MAX_VPN_IDLE_MS = 180_000L
        private const val NOTIFICATION_CHANNEL_ID = "zx_portal_vpn_capture"
        private const val NOTIFICATION_ID = 4102

        fun start(context: Context, targetHost: String = "") {
            val intent = Intent(context, PortalCaptureVpnService::class.java).apply {
                action = ACTION_START
                if (targetHost.isNotBlank()) {
                    putExtra(EXTRA_TARGET_HOST, targetHost)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, PortalCaptureVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}

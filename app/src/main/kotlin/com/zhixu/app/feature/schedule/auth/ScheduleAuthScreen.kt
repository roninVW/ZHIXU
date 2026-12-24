package com.zhixu.app.feature.schedule.auth

import android.app.Activity
import android.net.Uri
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.vpn.VpnCaptureStatus
import com.zhixu.app.domain.auth.AuthErrorCategory
import com.zhixu.app.domain.auth.AuthStatus
import com.zhixu.app.feature.schedule.components.SmallStepPill
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.sync.ChaoxingScheduleSyncUiState
import com.zhixu.app.feature.schedule.sync.ScheduleSyncViewModel
import com.zhixu.app.ui.components.MiuixHalfSheet
import com.zhixu.app.ui.miuix.MiuixTagBadge
import com.zhixu.app.ui.submenu.LiquidIconSubmenu
import com.zhixu.app.ui.submenu.LiquidSubmenuItem
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Suppress("DEPRECATION")
private val SecretMaskTransformation = VisualTransformation { text ->
    TransformedText(
        text = AnnotatedString("\u2022".repeat(text.length)),
        offsetMapping = OffsetMapping.Identity
    )
}

@Composable
fun authStatusAccentColor(status: AuthStatus): Color = when (status) {
    AuthStatus.Valid -> Color(0xFF1FA64C)
    AuthStatus.Expired -> MiuixTheme.colorScheme.error
    AuthStatus.Unauthorized -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    AuthStatus.Checking, AuthStatus.Syncing -> MiuixTheme.colorScheme.primary
    AuthStatus.SyncFailed -> Color(0xFFE67817)
}

@Composable
private fun vpnStatusAccentColor(status: VpnCaptureStatus): Color = when (status) {
    VpnCaptureStatus.Captured -> Color(0xFF1FA64C)
    VpnCaptureStatus.Preparing, VpnCaptureStatus.Running -> MiuixTheme.colorScheme.primary
    VpnCaptureStatus.PermissionDenied -> Color(0xFFE67817)
    VpnCaptureStatus.Error -> MiuixTheme.colorScheme.error
    VpnCaptureStatus.Idle -> MiuixTheme.colorScheme.onSurfaceVariantSummary
}

/**
 * Redesigned Half-Screen Schedule Fetch & Authorization Sheet built on [MiuixHalfSheet].
 *
 * - Supports both:
 *   1. **超星学习通课表** (`kb.chaoxing.com`): reuses existing Chaoxing Cookie login session,
 *      shows live per-week sync progress, result metrics (total/succeeded/failed weeks),
 *      automatic bell-table sync badge, incremental week-range sync, retry, and cancel.
 *   2. **企业微信门户** (`portal.example.edu.cn`): 100% preserves existing WeCom VPN capture,
 *      `cookies.json` import, manual entry, and monthly schedule sync.
 * - Sticky bottom action bar respects `navigationBarsPadding()` so primary buttons are never
 *   occluded by system gesture/navigation bars across all screen sizes.
 */
@Composable
fun ScheduleAuthHalfSheet(
    show: Boolean,
    viewModel: ScheduleSyncViewModel,
    onOpenChaoxingLogin: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val syncState by viewModel.syncState.collectAsState()
    val chaoxingState by viewModel.chaoxingSyncState.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val activeSchoolSource by viewModel.activeSchoolSource.collectAsState()
    val baseTeachingWeek by viewModel.baseTeachingWeek.collectAsState()
    val portalHost by viewModel.portalHost.collectAsState()

    val isChaoxingMode = activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB
    val tabSources = remember { listOf(ScheduleSchoolSource.CHAOXING_KB, ScheduleSchoolSource.CAMPUS_PORTAL) }
    val tabLabels = remember { listOf("超星学习通", "企业微信门户") }
    val selectedTabIndex = tabSources.indexOf(activeSchoolSource).coerceAtLeast(0)

    var showMoreMenu by remember { mutableStateOf(false) }
    var showManualSheet by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showSecondaryOptions by remember { mutableStateOf(false) }
    var rangeStartWeek by remember(chaoxingState.semesterMaxWeek) {
        mutableIntStateOf(baseTeachingWeek.coerceIn(1, chaoxingState.semesterMaxWeek.coerceAtLeast(1)))
    }
    var rangeEndWeek by remember(chaoxingState.semesterMaxWeek) {
        mutableIntStateOf(
            (baseTeachingWeek + 2).coerceIn(1, chaoxingState.semesterMaxWeek.coerceAtLeast(1))
        )
    }
    var pastedJsonInput by remember { mutableStateOf("") }
    var manualHostInput by remember(portalHost) { mutableStateOf(portalHost) }
    var manualCookieInput by remember { mutableStateOf("") }
    var manualBearerInput by remember { mutableStateOf("") }
    var portalHostDraft by remember(portalHost) { mutableStateOf(portalHost) }
    var localFeedback by remember { mutableStateOf<String?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.startVpnCapture()
        } else {
            viewModel.onVpnPermissionDenied()
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("无法读取所选文件内容")
            }.onSuccess { raw ->
                viewModel.importCredentialsFromJson(raw)
                    .onSuccess { localFeedback = "凭据已加密保存，正在自动验证并同步…" }
                    .onFailure { localFeedback = "导入失败：${it.message}" }
            }.onFailure {
                localFeedback = "读取文件失败：${it.message}"
            }
        }
    }

    val statusColor = authStatusAccentColor(syncState.authStatus)
    val vpnColor = vpnStatusAccentColor(vpnState.status)
    val captureSnap = vpnState.captureProgress

    MiuixHalfSheet(
        show = show,
        title = "获取课程表",
        subtitle = if (isChaoxingMode) {
            "超星学习通 · 超星学习通整学期与时间表同步"
        } else {
            "企业微信门户 · 校园门户企业微信同步"
        },
        onDismissRequest = onDismiss,
        headerActions = {
            val authMenuItems = remember(isChaoxingMode, chaoxingState.isLoggedIn, syncState.metadata != null) {
                buildList {
                    if (isChaoxingMode) {
                        add(
                            LiquidSubmenuItem(
                                id = "auth_chaoxing_login",
                                text = if (chaoxingState.isLoggedIn) "切换 / 重新登录学习通" else "前往学习通登录",
                                icon = Icons.AutoMirrored.Rounded.Login,
                                onClick = onOpenChaoxingLogin
                            )
                        )
                    } else {
                        add(
                            LiquidSubmenuItem(
                                id = "auth_import_cookies",
                                text = "导入 cookies.json 文件",
                                icon = Icons.Rounded.FileOpen,
                                onClick = {
                                    localFeedback = null
                                    filePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                }
                            )
                        )
                        add(
                            LiquidSubmenuItem(
                                id = "auth_manual_credentials",
                                text = "手动粘贴 / 填入凭据",
                                icon = Icons.Rounded.EditNote,
                                onClick = { showManualSheet = true }
                            )
                        )
                        if (syncState.metadata != null) {
                            add(
                                LiquidSubmenuItem(
                                    id = "auth_clear_wecom",
                                    text = "清除本地企业微信凭据",
                                    icon = Icons.Rounded.DeleteOutline,
                                    isDestructive = true,
                                    onClick = { showClearConfirm = true }
                                )
                            )
                        }
                    }
                }
            }
            LiquidIconSubmenu(
                expanded = showMoreMenu,
                onExpandedChange = { showMoreMenu = it },
                icon = Icons.Rounded.MoreVert,
                contentDescription = "更多操作",
                items = authMenuItems,
                buttonWidth = 34.dp,
                buttonHeight = 34.dp
            )
        },
        modifier = modifier
    ) { isSettledOpen ->
        LaunchedEffect(isSettledOpen) {
            if (isSettledOpen) {
                viewModel.refreshChaoxingLoginStatus()
                viewModel.refreshProxyEnvironment()
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            // Compact source switcher pinned cleanly at top
            TabRowWithContour(
                tabs = tabLabels,
                selectedTabIndex = selectedTabIndex,
                onTabSelected = { idx ->
                    localFeedback = null
                    viewModel.updateSchoolSource(tabSources[idx])
                }
            )

            Spacer(Modifier.height(12.dp))

            // Scrollable middle content area (never squeezes sticky bottom action bar)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isChaoxingMode) {
                    ChaoxingScheduleFetchContent(
                        state = chaoxingState,
                        baseTeachingWeek = baseTeachingWeek,
                        showSecondaryOptions = showSecondaryOptions,
                        onToggleSecondaryOptions = { showSecondaryOptions = !showSecondaryOptions },
                        rangeStartWeek = rangeStartWeek,
                        rangeEndWeek = rangeEndWeek,
                        onRangeStartChange = { next ->
                            val maxW = chaoxingState.semesterMaxWeek.coerceAtLeast(1)
                            rangeStartWeek = next.coerceIn(1, maxW)
                            if (rangeEndWeek < rangeStartWeek) rangeEndWeek = rangeStartWeek
                        },
                        onRangeEndChange = { next ->
                            val maxW = chaoxingState.semesterMaxWeek.coerceAtLeast(1)
                            rangeEndWeek = next.coerceIn(rangeStartWeek, maxW)
                        },
                        onUpdateTeachingWeek = { viewModel.updateBaseTeachingWeek(it) },
                        onSyncSelectedRange = {
                            viewModel.syncChaoxingWeekRange(rangeStartWeek, rangeEndWeek)
                        }
                    )
                } else {
                    PzhWeComScheduleContent(
                        syncState = syncState,
                        statusColor = statusColor,
                        vpnState = vpnState,
                        vpnColor = vpnColor,
                        captureSnap = captureSnap,
                        baseTeachingWeek = baseTeachingWeek,
                        portalHostDraft = portalHostDraft,
                        onPortalHostDraftChange = { portalHostDraft = it },
                        onSavePortalHost = {
                            viewModel.updatePortalHost(portalHostDraft)
                            localFeedback = if (portalHostDraft.isBlank()) {
                                "已切换为 VPN 自动识别校园门户域名"
                            } else {
                                "已保存校园门户域名配置"
                            }
                        },
                        showSecondaryOptions = showSecondaryOptions,
                        onToggleSecondaryOptions = { showSecondaryOptions = !showSecondaryOptions },
                        localFeedback = localFeedback,
                        onUpdateTeachingWeek = { viewModel.updateBaseTeachingWeek(it) },
                        onToggleVpn = {
                            localFeedback = null
                            if (vpnState.isRunning) {
                                viewModel.stopVpnCapture()
                            } else {
                                val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
                                if (prepareIntent != null) {
                                    vpnPermissionLauncher.launch(prepareIntent)
                                } else {
                                    viewModel.startVpnCapture()
                                }
                            }
                        },
                        onImportFile = {
                            localFeedback = null
                            filePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            // Sticky bottom action bar with guaranteed navigation-bar safe padding
            HorizontalDivider(modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isChaoxingMode) {
                    when {
                        chaoxingState.isSyncing -> {
                            TextButton(
                                text = "取消获取（已完成 ${chaoxingState.completedWeeks}/${chaoxingState.totalWeeks.coerceAtLeast(1)} 周）",
                                colors = ButtonDefaults.textButtonColors(
                                    color = MiuixTheme.colorScheme.errorContainer,
                                    textColor = MiuixTheme.colorScheme.error
                                ),
                                onClick = { viewModel.cancelChaoxingSync() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        !chaoxingState.isLoggedIn || chaoxingState.needsRelogin -> {
                            TextButton(
                                text = "前往学习通登录",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = onOpenChaoxingLogin,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (chaoxingState.failedWeeks.isNotEmpty()) {
                                    TextButton(
                                        text = "重试失败 (${chaoxingState.failedWeeks.size}周)",
                                        onClick = { viewModel.retryFailedChaoxingWeeks() },
                                        modifier = Modifier.weight(0.95f)
                                    )
                                }
                                TextButton(
                                    text = if (chaoxingState.totalSyncedCourses > 0) "重新获取整学期" else "获取整学期课表",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = { viewModel.syncChaoxingFullSemester() },
                                    modifier = Modifier.weight(1.25f)
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val needsReauthOrCapture = vpnState.isRunning ||
                            syncState.metadata == null ||
                            syncState.authStatus == AuthStatus.Expired ||
                            syncState.authStatus == AuthStatus.Unauthorized
                        if (!needsReauthOrCapture) {
                            TextButton(
                                text = if (syncState.isBusy) "同步中…" else "立即验证并同步",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                enabled = !syncState.isBusy,
                                onClick = {
                                    localFeedback = null
                                    viewModel.verifyAndSyncNow()
                                },
                                modifier = Modifier.weight(1.25f)
                            )
                        } else {
                            val vpnBtnLabel = when {
                                vpnState.isRunning -> "停止临时 VPN"
                                syncState.authStatus == AuthStatus.Expired -> "重新开启 VPN 授权"
                                else -> "开启临时 VPN 捕获"
                            }
                            TextButton(
                                text = vpnBtnLabel,
                                colors = if (vpnState.isRunning) {
                                    ButtonDefaults.textButtonColors(
                                        color = MiuixTheme.colorScheme.errorContainer,
                                        textColor = MiuixTheme.colorScheme.error
                                    )
                                } else {
                                    ButtonDefaults.textButtonColorsPrimary()
                                },
                                onClick = {
                                    localFeedback = null
                                    if (vpnState.isRunning) {
                                        viewModel.stopVpnCapture()
                                    } else {
                                        val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
                                        if (prepareIntent != null) {
                                            vpnPermissionLauncher.launch(prepareIntent)
                                        } else {
                                            viewModel.startVpnCapture()
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1.25f)
                            )
                        }
                        TextButton(
                            text = "导入文件",
                            onClick = {
                                localFeedback = null
                                filePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(0.75f)
                        )
                    }
                }
            }
        }
    }

    // Fallback Manual / Paste JSON Sheet for Campus Portal Enterprise WeChat
    MiuixHalfSheet(
        show = showManualSheet,
        title = "手动导入企业微信凭据",
        subtitle = "粘贴 cookies.json 完整内容或 Cookie + Bearer",
        onDismissRequest = { showManualSheet = false }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TextField(
                value = pastedJsonInput,
                onValueChange = { pastedJsonInput = it },
                label = "粘贴 cookies.json 完整内容（保存后自动清空）",
                visualTransformation = SecretMaskTransformation,
                maxLines = 3
            )
            TextButton(
                text = "解析 JSON 并同步",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                enabled = pastedJsonInput.isNotBlank(),
                onClick = {
                    viewModel.importCredentialsFromJson(pastedJsonInput)
                        .onSuccess {
                            pastedJsonInput = ""
                            showManualSheet = false
                            localFeedback = "凭据已加密保存，正在自动验证并同步课表"
                        }
                        .onFailure { localFeedback = "解析失败：${it.message}" }
                },
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            TextField(
                value = manualHostInput,
                onValueChange = { manualHostInput = it },
                label = "校园门户域名（如 portal.example.edu.cn）",
                singleLine = true
            )
            TextField(
                value = manualCookieInput,
                onValueChange = { manualCookieInput = it },
                label = "Cookie（.ASPXAUTH=...; ASP.NET_SessionId=...）",
                visualTransformation = SecretMaskTransformation,
                singleLine = true
            )
            TextField(
                value = manualBearerInput,
                onValueChange = { manualBearerInput = it },
                label = "Authorization Bearer Token",
                visualTransformation = SecretMaskTransformation,
                singleLine = true
            )
            TextButton(
                text = "加密保存并同步课表",
                colors = ButtonDefaults.textButtonColorsPrimary(),
                enabled = manualCookieInput.isNotBlank() || manualBearerInput.isNotBlank(),
                onClick = {
                    viewModel.saveManualCredentials(manualCookieInput, manualBearerInput, manualHostInput)
                        .onSuccess {
                            manualCookieInput = ""
                            manualBearerInput = ""
                            showManualSheet = false
                            localFeedback = "凭据已加密保存，正在自动验证并同步课表"
                        }
                        .onFailure { localFeedback = it.message }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    OverlayDialog(
        title = "清除本地企业微信凭据？",
        summary = "清除后将停止校园门户自动同步，已保存的本地课表与手动课程仍会保留。",
        show = showClearConfirm,
        onDismissRequest = { showClearConfirm = false }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TextButton(
                text = "取消",
                onClick = { showClearConfirm = false },
                modifier = Modifier.weight(1f)
            )
            TextButton(
                text = "确认清除",
                colors = ButtonDefaults.textButtonColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    textColor = MiuixTheme.colorScheme.error
                ),
                onClick = {
                    showClearConfirm = false
                    localFeedback = null
                    viewModel.clearCredentials()
                },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ChaoxingScheduleFetchContent(
    state: ChaoxingScheduleSyncUiState,
    baseTeachingWeek: Int,
    showSecondaryOptions: Boolean,
    onToggleSecondaryOptions: () -> Unit,
    rangeStartWeek: Int,
    rangeEndWeek: Int,
    onRangeStartChange: (Int) -> Unit,
    onRangeEndChange: (Int) -> Unit,
    onUpdateTeachingWeek: (Int) -> Unit,
    onSyncSelectedRange: () -> Unit
) {
    val badgeLabel: String
    val badgeAccent: Color
    when {
        state.isSyncing -> {
            badgeLabel = "获取中"
            badgeAccent = MiuixTheme.colorScheme.primary
        }
        state.needsRelogin || !state.isLoggedIn -> {
            badgeLabel = if (state.needsRelogin) "登录已过期" else "未登录"
            badgeAccent = if (state.needsRelogin) MiuixTheme.colorScheme.error else Color(0xFFE67817)
        }
        state.failedWeeks.isNotEmpty() -> {
            badgeLabel = "部分失败"
            badgeAccent = Color(0xFFE67817)
        }
        state.errorMessage != null -> {
            badgeLabel = "获取失败"
            badgeAccent = MiuixTheme.colorScheme.error
        }
        state.totalSyncedCourses > 0 -> {
            badgeLabel = "已同步"
            badgeAccent = Color(0xFF1FA64C)
        }
        else -> {
            badgeLabel = "已就绪"
            badgeAccent = Color(0xFF1FA64C)
        }
    }

    // 1. Primary Status & Session Card
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
        insideMargin = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudSync,
                        contentDescription = null,
                        tint = badgeAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "学习通登录态",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = state.cookieSummary,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                AnimatedContent(
                    targetState = badgeLabel,
                    transitionSpec = {
                        fadeIn(tween(150, easing = LinearEasing)) togetherWith
                            fadeOut(tween(120, easing = LinearEasing))
                    },
                    label = "ChaoxingSyncBadge"
                ) { label ->
                    MiuixTagBadge(text = label, accent = badgeAccent)
                }
            }

            Text(
                text = state.phaseText,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceSecondary
            )

            // Live progress bar & week telemetry while fetching
            if (state.isSyncing) {
                val animatedProgress by animateFloatAsState(
                    targetValue = state.progressFraction,
                    animationSpec = tween(durationMillis = 220),
                    label = "ChaoxingWeekProgress"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedProgress.coerceAtLeast(0.06f))
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(99.dp))
                                .background(MiuixTheme.colorScheme.primary)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (state.currentWeek > 0) "当前：第 ${state.currentWeek} 周" else "正在初始化…",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.primary
                        )
                        Text(
                            text = "已完成 ${state.completedWeeks} / ${state.totalWeeks.coerceAtLeast(1)} 周 · 已收集 ${state.totalSyncedCourses} 节",
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            }

            // Result summary metrics (shown after sync or when cached courses exist)
            if (!state.isSyncing && (state.totalSyncedCourses > 0 || state.succeededWeeksCount > 0 || state.failedWeeks.isNotEmpty())) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricStatTile(
                        label = "课程总数",
                        value = state.totalSyncedCourses.toString(),
                        accent = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    MetricStatTile(
                        label = "成功周数",
                        value = if (state.succeededWeeksCount > 0) "${state.succeededWeeksCount} 周" else "--",
                        accent = Color(0xFF1FA64C),
                        modifier = Modifier.weight(1f)
                    )
                    MetricStatTile(
                        label = "失败周数",
                        value = "${state.failedWeeks.size} 周",
                        accent = if (state.failedWeeks.isNotEmpty()) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (state.timeConfigAutoSyncedCount > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1FA64C).copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = Color(0xFF1FA64C),
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "已自动应用学校 ${state.timeConfigAutoSyncedCount} 节课程时间表（仍可随时手动微调）",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1FA64C)
                        )
                    }
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.errorContainer)
                        .padding(9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = state.errorMessage,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary
                    )
                }
            }

            if (state.lastSyncMillis > 0L && !state.isSyncing) {
                MetaInfoRow("上次同步", formatEpoch(state.lastSyncMillis))
            }
        }
    }

    // 2. Collapsible Secondary Settings (Incremental week range & current teaching week)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleSecondaryOptions)
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "更多选项 · 增量周次与当前周（第 $baseTeachingWeek 周）",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                }
                Icon(
                    imageVector = if (showSecondaryOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = showSecondaryOptions) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "当前教学周",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "同步后自动按北京时间校准，也可手动微调",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SmallStepPill("-") {
                                onUpdateTeachingWeek((baseTeachingWeek - 1).coerceAtLeast(1))
                            }
                            Text(
                                text = "第${baseTeachingWeek}周",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary
                            )
                            SmallStepPill("+") {
                                onUpdateTeachingWeek(
                                    (baseTeachingWeek + 1).coerceAtMost(ScheduleUiState.MAX_TEACHING_WEEK)
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "按周次范围增量同步（保留范围外已同步课程）",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SmallStepPill("-") { onRangeStartChange(rangeStartWeek - 1) }
                                Text(
                                    text = "第${rangeStartWeek}周",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.Medium
                                )
                                SmallStepPill("+") { onRangeStartChange(rangeStartWeek + 1) }
                            }
                            Text(
                                text = "至",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SmallStepPill("-") { onRangeEndChange(rangeEndWeek - 1) }
                                Text(
                                    text = "第${rangeEndWeek}周",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = FontWeight.Medium
                                )
                                SmallStepPill("+") { onRangeEndChange(rangeEndWeek + 1) }
                            }
                        }
                        TextButton(
                            text = "仅同步第 $rangeStartWeek - $rangeEndWeek 周",
                            enabled = state.isLoggedIn && !state.isSyncing,
                            onClick = onSyncSelectedRange,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PzhWeComScheduleContent(
    syncState: com.zhixu.app.feature.schedule.sync.ScheduleSyncUiState,
    statusColor: Color,
    vpnState: com.zhixu.app.data.vpn.VpnCaptureState,
    vpnColor: Color,
    captureSnap: com.zhixu.app.data.auth.CaptureProgressSnapshot,
    baseTeachingWeek: Int,
    portalHostDraft: String,
    onPortalHostDraftChange: (String) -> Unit,
    onSavePortalHost: () -> Unit,
    showSecondaryOptions: Boolean,
    onToggleSecondaryOptions: () -> Unit,
    localFeedback: String?,
    onUpdateTeachingWeek: (Int) -> Unit,
    onToggleVpn: () -> Unit,
    onImportFile: () -> Unit
) {
    // Card 1: Enterprise WeChat Authorization Status
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
        insideMargin = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "企业微信授权状态",
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                MiuixTagBadge(text = syncState.authStatus.label, accent = statusColor)
            }

            Text(
                text = syncState.statusMessage,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceSecondary
            )

            val meta = syncState.metadata
            if (meta != null) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MetaInfoRow("门户站点", meta.host.ifBlank { "待自动识别" })
                    MetaInfoRow("会话 Cookie", if (meta.hasCookie) "已加密 (${meta.cookieCount} 项)" else "未配置")
                    MetaInfoRow("访问令牌", if (meta.hasBearer) meta.remainingSummary ?: "已加密保存" else "缺失")
                    if (syncState.lastSyncTimeMillis > 0L) {
                        MetaInfoRow("上次同步", formatEpoch(syncState.lastSyncTimeMillis))
                    }
                }
            }

            if (syncState.errorCategory != AuthErrorCategory.None && !syncState.errorDetail.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (syncState.errorCategory == AuthErrorCategory.CredentialsExpired ||
                                syncState.errorCategory == AuthErrorCategory.MissingBearer
                            ) {
                                MiuixTheme.colorScheme.errorContainer
                            } else {
                                MiuixTheme.colorScheme.surfaceContainer
                            }
                        )
                        .padding(9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = syncState.errorDetail,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary
                    )
                }
            }

            if (!localFeedback.isNullOrBlank()) {
                Text(
                    text = localFeedback,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary
                )
            }
        }
    }

    // Card 2: In-App Android VpnService Capture for portal.example.edu.cn (100% preserved)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
        insideMargin = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VpnKey,
                        contentDescription = null,
                        tint = vpnColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "应用内 VPN 凭据捕获",
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                MiuixTagBadge(text = vpnState.status.badgeLabel, accent = vpnColor)
            }

            Text(
                text = vpnState.statusText,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceSecondary
            )

            if (captureSnap.detectedHost.isNotBlank()) {
                Text(
                    text = "目标门户域名：${captureSnap.detectedHost}",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary
                )
            }

            if (vpnState.isRunning || captureSnap.cookieCount > 0 || captureSnap.hasBearerToken) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CaptureStepIndicator(
                        label = if (captureSnap.cookieCount > 0) "Cookie ✓" else "等待 Cookie",
                        done = captureSnap.cookieCount > 0,
                        modifier = Modifier.weight(1f)
                    )
                    CaptureStepIndicator(
                        label = if (captureSnap.hasBearerToken) "Bearer ✓" else "等待 Bearer",
                        done = captureSnap.hasBearerToken,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (!vpnState.errorHint.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = vpnColor,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = vpnState.errorHint,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary
                    )
                }
            }

            if (syncState.metadata != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = if (vpnState.isRunning) "停止临时 VPN" else "重新捕获凭据",
                        onClick = onToggleVpn,
                        modifier = Modifier.weight(1.2f)
                    )
                    TextButton(
                        text = "导入 JSON",
                        onClick = onImportFile,
                        modifier = Modifier.weight(0.8f)
                    )
                }
            }
        }
    }

    // Collapsible Secondary Options (Teaching week stepper)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.secondaryContainer),
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleSecondaryOptions)
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "当前教学周：第 $baseTeachingWeek 周",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium
                    )
                }
                Icon(
                    imageVector = if (showSecondaryOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = showSecondaryOptions) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "调整教学周次（本地即时刷新）",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SmallStepPill("-") { onUpdateTeachingWeek((baseTeachingWeek - 1).coerceAtLeast(1)) }
                            Text(
                                text = "第${baseTeachingWeek}周",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.primary
                            )
                            SmallStepPill("+") {
                                onUpdateTeachingWeek((baseTeachingWeek + 1).coerceAtMost(ScheduleUiState.MAX_TEACHING_WEEK))
                            }
                        }
                    }

                    HorizontalDivider()

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "校园门户域名（留空则开启 VPN 后自动识别）",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                        TextField(
                            value = portalHostDraft,
                            onValueChange = onPortalHostDraftChange,
                            label = "例如 zx.campus.edu.cn（可选）",
                            singleLine = true
                        )
                        TextButton(
                            text = "保存门户域名设置",
                            onClick = onSavePortalHost,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1
        )
    }
}

@Composable
private fun CaptureStepIndicator(
    label: String,
    done: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (done) Color(0xFF1FA64C).copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.surfaceContainer
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = if (done) Color(0xFF1FA64C) else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f),
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (done) FontWeight.SemiBold else FontWeight.Normal,
            color = if (done) Color(0xFF1FA64C) else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1
        )
    }
}

@Composable
private fun MetaInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface
        )
    }
}

private fun formatEpoch(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

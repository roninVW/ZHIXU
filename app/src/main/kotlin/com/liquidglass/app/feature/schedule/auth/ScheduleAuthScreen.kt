package com.liquidglass.app.feature.schedule.auth

import android.app.Activity
import android.net.Uri
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liquidglass.app.data.vpn.VpnCaptureStatus
import com.liquidglass.app.domain.auth.AuthErrorCategory
import com.liquidglass.app.domain.auth.AuthStatus
import com.liquidglass.app.feature.schedule.components.SmallStepPill
import com.liquidglass.app.feature.schedule.model.ScheduleSchoolSource
import com.liquidglass.app.feature.schedule.model.ScheduleUiState
import com.liquidglass.app.feature.schedule.sync.ScheduleSyncViewModel
import com.liquidglass.app.ui.components.MiuixHalfSheet
import com.liquidglass.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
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
 * Credential & Authorization Half-Sheet built on the EXACT same [MiuixHalfSheet] container,
 * dimensions, corner radius, scrim, and matched enter/exit motion as [CourseDetailSheet].
 *
 * - Completely independent business state from CourseDetailSheet.
 * - Uses Android `VpnService` (`PortalCaptureVpnService`) for zero-config global proxy capture
 *   of plaintext `zx.pzhu.cn` credentials while transparently forwarding all unrelated traffic.
 * - Gracefully falls back to `cookies.json` import or masked manual entry if VPN permission is
 *   denied or unavailable.
 */
@Composable
fun ScheduleAuthHalfSheet(
    show: Boolean,
    viewModel: ScheduleSyncViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val syncState by viewModel.syncState.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val activeSchoolSource by viewModel.activeSchoolSource.collectAsState()
    val baseTeachingWeek by viewModel.baseTeachingWeek.collectAsState()
    val schoolSources = ScheduleSchoolSource.entries

    var showMoreMenu by remember { mutableStateOf(false) }
    var showManualSheet by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var pastedJsonInput by remember { mutableStateOf("") }
    var manualCookieInput by remember { mutableStateOf("") }
    var manualBearerInput by remember { mutableStateOf("") }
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
        title = "课表授权与同步",
        subtitle = "${activeSchoolSource.displayName} · 共享企业微信凭据",
        onDismissRequest = onDismiss,
        headerActions = {
            Box {
                IconButton(
                    onClick = { showMoreMenu = true },
                    holdDownState = showMoreMenu,
                    minWidth = 34.dp,
                    minHeight = 34.dp
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多方式",
                        tint = MiuixTheme.colorScheme.onSurface
                    )
                }

                val menuItems = buildList {
                    add("导入 cookies.json 文件")
                    add("手动粘贴 / 填入凭据")
                    if (syncState.metadata != null) {
                        add("清除本地授权凭据")
                    }
                }
                OverlayListPopup(
                    show = showMoreMenu,
                    alignment = PopupPositionProvider.Align.TopEnd,
                    onDismissRequest = { showMoreMenu = false }
                ) {
                    ListPopupColumn {
                        menuItems.forEachIndexed { idx, label ->
                            DropdownImpl(
                                text = label,
                                optionSize = menuItems.size,
                                isSelected = false,
                                index = idx,
                                onSelectedIndexChange = {
                                    showMoreMenu = false
                                    when (idx) {
                                        0 -> {
                                            localFeedback = null
                                            filePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                        }
                                        1 -> showManualSheet = true
                                        2 -> showClearConfirm = true
                                    }
                                }
                            )
                        }
                    }
                }
            }
        },
        modifier = modifier
    ) { isSettledOpen ->
        LaunchedEffect(isSettledOpen) {
            if (isSettledOpen) {
                viewModel.refreshProxyEnvironment()
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card 0: School Schedule Source Selection & Quick Teaching Week Switcher
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.secondaryContainer
                )
            ) {
                OverlayDropdownPreference(
                    title = "学校 / 课表获取方式",
                    summary = activeSchoolSource.subtitle,
                    items = schoolSources.map { it.displayName },
                    selectedIndex = schoolSources.indexOf(activeSchoolSource).coerceAtLeast(0),
                    onSelectedIndexChange = { idx ->
                        val chosen = schoolSources.getOrElse(idx) { ScheduleSchoolSource.PZHU_ZHIXING }
                        viewModel.updateSchoolSource(chosen)
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "当前教学周",
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "切换周次立即筛选课程，不重新请求接口",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SmallStepPill("-") {
                            viewModel.updateBaseTeachingWeek((baseTeachingWeek - 1).coerceAtLeast(1))
                        }
                        Text(
                            text = "第${baseTeachingWeek}周",
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary
                        )
                        SmallStepPill("+") {
                            viewModel.updateBaseTeachingWeek(
                                (baseTeachingWeek + 1).coerceAtMost(ScheduleUiState.MAX_TEACHING_WEEK)
                            )
                        }
                    }
                }
            }

            // Card 1: Portal Authorization Status & Safe Metadata
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.secondaryContainer
                ),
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
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "当前授权状态",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        AnimatedContent(
                            targetState = syncState.authStatus,
                            transitionSpec = {
                                fadeIn(tween(150, easing = LinearEasing)) togetherWith
                                    fadeOut(tween(120, easing = LinearEasing))
                            },
                            label = "AuthHalfSheetStatusBadge"
                        ) { status ->
                            MiuixTagBadge(
                                text = status.label,
                                accent = authStatusAccentColor(status)
                            )
                        }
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
                            MetaInfoRow("获取方式", activeSchoolSource.displayName)
                            MetaInfoRow("门户站点", meta.host)
                            MetaInfoRow(
                                "会话凭据",
                                if (meta.hasCookie) "已加密 (${meta.cookieCount} 项)" else "未配置"
                            )
                            MetaInfoRow(
                                "访问令牌",
                                if (meta.hasBearer) meta.remainingSummary ?: "已加密保存" else "缺失"
                            )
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
                                text = syncState.errorDetail.orEmpty(),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary
                            )
                        }
                    }

                    if (!localFeedback.isNullOrBlank()) {
                        Text(
                            text = localFeedback.orEmpty(),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.primary
                        )
                    }

                    if (syncState.metadata != null) {
                        TextButton(
                            text = if (syncState.isBusy) "同步中…" else "立即验证并同步",
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            enabled = !syncState.isBusy,
                            onClick = {
                                localFeedback = null
                                viewModel.verifyAndSyncNow()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Card 2: In-App Android VpnService Global Proxy Capture (Zero manual proxy params)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(
                    color = MiuixTheme.colorScheme.secondaryContainer
                ),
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
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VpnKey,
                                contentDescription = null,
                                tint = vpnColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "应用内 VPN 自动抓取",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        MiuixTagBadge(
                            text = vpnState.status.badgeLabel,
                            accent = vpnColor
                        )
                    }

                    Text(
                        text = vpnState.statusText,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary
                    )

                    if (vpnState.isRunning || captureSnap.cookieCount > 0 || captureSnap.hasBearerToken) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CaptureStepIndicator(
                                label = if (captureSnap.cookieCount > 0) "会话 Cookie ✓" else "等待会话 Cookie",
                                done = captureSnap.cookieCount > 0,
                                modifier = Modifier.weight(1f)
                            )
                            CaptureStepIndicator(
                                label = if (captureSnap.hasBearerToken) "访问令牌 ✓" else "等待访问令牌",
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
                                .padding(9.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = vpnColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = vpnState.errorHint.orEmpty(),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceSecondary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            text = if (vpnState.isRunning) "停止临时 VPN" else "开启临时 VPN 捕获",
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
                            modifier = Modifier.weight(1.3f)
                        )

                        TextButton(
                            text = "导入文件",
                            onClick = {
                                localFeedback = null
                                filePickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            modifier = Modifier.weight(0.8f)
                        )
                    }
                }
            }

            Text(
                text = "仅筛选智行门户必要凭据，其他流量透明放行且不解密 HTTPS；获取完成后自动关闭 VPN 并由 Android Keystore (AES-256-GCM) 加密保存。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }

    // Fallback Manual / Paste JSON Sheet (migrated to unified swipe-to-dismiss MiuixHalfSheet)
    MiuixHalfSheet(
        show = showManualSheet,
        title = "手动导入凭据",
        subtitle = "粘贴 cookies.json 完整内容",
        onDismissRequest = { showManualSheet = false }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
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
                    viewModel.saveManualCredentials(manualCookieInput, manualBearerInput)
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
            Spacer(Modifier.height(2.dp))
        }
    }

    OverlayDialog(
        title = "清除本地授权凭据？",
        summary = "清除后将停止自动同步，已保存的本地课表与手动课程仍会保留。",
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

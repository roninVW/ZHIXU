package com.zhixu.app.feature.update

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.update.UpdateChannel
import com.zhixu.app.data.update.UpdateUiState
import com.zhixu.app.data.update.VerifiedUpdatePackage
import com.zhixu.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Prominent MIUIX modal alert dialog shown immediately whenever an available update is detected
 * (startup cached update, background auto-check, or manual check).
 */
@Composable
fun UpdateStrongPromptDialog(
    screenState: UpdateScreenState,
    onUpdateNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val update = screenState.cachedAvailableUpdate
    val show = screenState.showStrongUpdatePrompt && update != null
    val sizeText = update?.apkAsset?.size
        ?.takeIf { it > 0L }
        ?.let { ChaoxingDetailParser.formatFileSize(it) }
    val summaryLine = update?.let { pkg ->
        buildList {
            add("v${screenState.currentVersionName} → v${pkg.metadata.versionName}")
            add(pkg.channel.displayName)
            if (sizeText != null) add(sizeText)
        }.joinToString(" · ")
    }

    OverlayDialog(
        title = update?.let { "发现新版本 v${it.metadata.versionName}" } ?: "发现新版本",
        summary = summaryLine,
        show = show,
        onDismissRequest = onDismiss
    ) {
        if (update != null) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (update.isMandatory) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.error.copy(alpha = 0.12f))
                            .border(
                                0.75.dp,
                                MiuixTheme.colorScheme.error.copy(alpha = 0.35f),
                                RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NewReleases,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (update.belowMinSupported) "当前版本低于最低支持版本，请尽快升级" else "包含重要修复，建议立即升级",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.error
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    MarkdownReleaseNotes(
                        markdown = update.release.body.ifBlank { "本次更新暂无详细说明。" }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "暂不更新",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "立即更新",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = onUpdateNow,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/**
 * MIUIX-styled Update Details, Changelog & Download Half-Sheet built directly on the project's
 * unified swipe-to-dismiss [MiuixHalfSheet] (consistent corners, scrim, spring snap-back, and exit flight).
 */
@Composable
fun UpdateDialog(
    screenState: UpdateScreenState,
    onDismiss: () -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallVerified: () -> Unit
) {
    val context = LocalContext.current
    val status = screenState.status
    val update: VerifiedUpdatePackage? = when (status) {
        is UpdateUiState.UpdateAvailable -> status.update
        is UpdateUiState.Downloading -> status.update
        is UpdateUiState.Downloaded -> status.update
        is UpdateUiState.Verifying -> status.update
        is UpdateUiState.Verified -> status.update
        is UpdateUiState.Installing -> status.update
        is UpdateUiState.InstallFailed -> status.update
        else -> screenState.cachedAvailableUpdate
    }

    val titleText = update?.let {
        "发现新版本 v${it.metadata.versionName}"
    } ?: "版本更新"
    val subtitleText = update?.let {
        "当前 v${screenState.currentVersionName} (${screenState.currentVersionCode}) → 最新 v${it.metadata.versionName} (${it.metadata.versionCode})"
    }

    MiuixHalfSheet(
        show = screenState.showUpdateSheet && update != null,
        title = titleText,
        subtitle = subtitleText,
        onDismissRequest = onDismiss
    ) {
        if (update != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Version Summary & Mandatory Update Banner
                if (update.isMandatory) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.error.copy(alpha = 0.12f))
                            .border(
                                1.dp,
                                MiuixTheme.colorScheme.error.copy(alpha = 0.35f),
                                RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NewReleases,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (update.belowMinSupported) "需要升级至最低支持版本" else "重要版本更新（推荐立即升级）",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.error
                            )
                            Text(
                                text = if (update.belowMinSupported) {
                                    "当前版本（${screenState.currentVersionCode}）低于最低支持版本（${update.metadata.minSupportedVersionCode}），建议尽快完成升级以确保接口与数据兼容。"
                                } else {
                                    "该版本包含关键修复或安全改进，建议立即更新。"
                                },
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }

                // Meta strip: Channel / Published Date / APK Size
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    UpdateMetaRow("更新渠道", update.channel.displayName)
                    UpdateMetaRow("发布时间", formatIsoTimestamp(update.release.publishedAt))
                    UpdateMetaRow(
                        "安装包大小",
                        if (update.apkAsset.size > 0L) ChaoxingDetailParser.formatFileSize(update.apkAsset.size) else "以实际下载为准"
                    )
                }

                // 2. Markdown Changelog Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .border(0.75.dp, MiuixTheme.colorScheme.dividerLine, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "更新日志",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    val notes = update.release.body.ifBlank { "本次更新暂无详细说明。" }
                    MarkdownReleaseNotes(markdown = notes)
                }

                // 3. Active Download / Verification / Install State Area
                when (status) {
                    is UpdateUiState.Downloading -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.08f))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "正在下载 ${update.apkAsset.name}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${status.percent}%",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MiuixTheme.colorScheme.primary
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(MiuixTheme.colorScheme.secondaryContainer)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(status.fraction.coerceIn(0.03f, 1f))
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(MiuixTheme.colorScheme.primary)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val doneTxt = ChaoxingDetailParser.formatFileSize(status.downloadedBytes)
                                val totalTxt = if (status.totalBytes > 0L) {
                                    ChaoxingDetailParser.formatFileSize(status.totalBytes)
                                } else "未知大小"
                                Text(
                                    text = "$doneTxt / $totalTxt",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                                if (status.speedBytesPerSec > 0L) {
                                    Text(
                                        text = "${ChaoxingDetailParser.formatFileSize(status.speedBytesPerSec)}/s",
                                        fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    is UpdateUiState.Downloaded,
                    is UpdateUiState.Verifying -> {
                        StatusStrip(
                            icon = Icons.Rounded.Security,
                            tint = MiuixTheme.colorScheme.primary,
                            text = "下载完成，正在校验文件大小、SHA-256 与 APK 包信息…"
                        )
                    }

                    is UpdateUiState.Verified -> {
                        StatusStrip(
                            icon = Icons.Rounded.CheckCircle,
                            tint = androidx.compose.ui.graphics.Color(0xFF24B35B),
                            text = "安全校验通过（SHA-256、包名与版本号一致），可以安装。"
                        )
                    }

                    is UpdateUiState.Installing -> {
                        StatusStrip(
                            icon = Icons.Rounded.SystemUpdate,
                            tint = MiuixTheme.colorScheme.primary,
                            text = if (status.waitingForUnknownSourcesPermission) {
                                "请在系统设置中开启「允许安装未知应用」，返回知序后将自动继续安装。"
                            } else {
                                "已调用 Android 系统安装程序，请在系统界面确认安装。"
                            }
                        )
                    }

                    is UpdateUiState.InstallFailed -> {
                        StatusStrip(
                            icon = Icons.Rounded.ErrorOutline,
                            tint = MiuixTheme.colorScheme.error,
                            text = status.message
                        )
                    }

                    else -> Unit
                }

                // 4. Primary & Secondary Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (status) {
                        is UpdateUiState.Downloading -> {
                            TextButton(
                                text = "取消下载",
                                onClick = onCancelDownload,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        is UpdateUiState.Verifying,
                        is UpdateUiState.Downloaded -> {
                            TextButton(
                                text = "校验中…",
                                onClick = {},
                                enabled = false,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        is UpdateUiState.Verified -> {
                            TextButton(
                                text = "稍后安装",
                                onClick = onDismiss,
                                modifier = Modifier.weight(0.75f)
                            )
                            TextButton(
                                text = "立即安装",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = onInstallVerified,
                                modifier = Modifier.weight(1.25f)
                            )
                        }

                        is UpdateUiState.Installing -> {
                            TextButton(
                                text = if (status.waitingForUnknownSourcesPermission) "前往授权" else "重新调起安装",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = onInstallVerified,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        is UpdateUiState.InstallFailed -> {
                            TextButton(
                                text = "关闭",
                                onClick = onDismiss,
                                modifier = Modifier.weight(0.7f)
                            )
                            TextButton(
                                text = if (status.canRetryInstallOnly) "重试安装" else "重新下载",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    if (status.canRetryInstallOnly) onInstallVerified() else onStartDownload()
                                },
                                modifier = Modifier.weight(1.3f)
                            )
                        }

                        else -> {
                            TextButton(
                                text = if (update.isMandatory) "暂不更新" else "稍后更新",
                                onClick = onDismiss,
                                modifier = Modifier.weight(0.8f)
                            )
                            TextButton(
                                text = "立即更新",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = onStartDownload,
                                modifier = Modifier.weight(1.2f)
                            )
                        }
                    }
                }

                // Single repository entry opening the current channel's homepage
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            openUrlInBrowser(context, update.channel.repoPageUrl)
                        }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "打开仓库",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

/**
 * Lightweight, non-intrusive floating pill shown ONLY when background auto-check discovers a new version.
 */
@Composable
fun SubtleUpdateAvailableBanner(
    update: VerifiedUpdatePackage,
    onOpenDetails: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(1.dp, MiuixTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenDetails)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.SystemUpdate,
            contentDescription = null,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "知序有新版本 v${update.metadata.versionName}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (update.isMandatory) "包含重要修复，点击查看更新详情" else "点击查看更新日志与下载",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = "忽略",
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier
                .clickable(onClick = onDismiss)
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun UpdateMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatusStrip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    text: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.11f))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * Clean lightweight Markdown renderer for GitHub Release bodies (headings, bullet lists, bold, inline code).
 */
@Composable
private fun MarkdownReleaseNotes(markdown: String) {
    val lines = markdown.replace("\r\n", "\n").lines()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
            } else {
                when {
                    line.startsWith("### ") -> {
                        Text(
                            text = parseInlineMarkdown(line.removePrefix("### ").trim()),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    line.startsWith("## ") -> {
                        Text(
                            text = parseInlineMarkdown(line.removePrefix("## ").trim()),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    line.startsWith("# ") -> {
                        Text(
                            text = parseInlineMarkdown(line.removePrefix("# ").trim()),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    line.startsWith("- ") || line.startsWith("* ") -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "•",
                                fontSize = 12.5.sp,
                                color = MiuixTheme.colorScheme.primary
                            )
                            Text(
                                text = parseInlineMarkdown(line.drop(2).trim()),
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = parseInlineMarkdown(line),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

private fun parseInlineMarkdown(text: String) = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(text.substring(i + 2, end))
                    }
                    i = end + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

fun formatIsoTimestamp(iso: String): String {
    val trimmed = iso.trim()
    if (trimmed.isBlank()) return "未知"
    val patterns = listOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'" to TimeZone.getTimeZone("UTC"),
        "yyyy-MM-dd'T'HH:mm:ssXXX" to null,
        "yyyy-MM-dd'T'HH:mm:ssZ" to null
    )
    for ((pattern, tz) in patterns) {
        val parsed = runCatching {
            val parser = SimpleDateFormat(pattern, Locale.US).apply {
                if (tz != null) timeZone = tz
            }
            parser.parse(trimmed)
        }.getOrNull()
        if (parsed != null) {
            return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(parsed)
        }
    }
    return trimmed
}

fun formatUpdateCheckTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return "尚未检查"
    return SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(epochMillis))
}

fun summarizeUpdateStatus(status: UpdateUiState): String = when (status) {
    is UpdateUiState.Idle -> "尚未检查更新"
    is UpdateUiState.Checking -> "正在检查更新…"
    is UpdateUiState.UpToDate -> "当前已是最新版本"
    is UpdateUiState.UpdateAvailable -> "发现新版本 v${status.update.metadata.versionName}"
    is UpdateUiState.NoRelease -> "暂无已发布版本"
    is UpdateUiState.Error -> when (status.kind) {
        UpdateUiState.ErrorKind.NETWORK -> "${status.channel.displayName} 网络连接失败"
        UpdateUiState.ErrorKind.RATE_LIMITED -> "${status.channel.displayName} 请求受限"
        UpdateUiState.ErrorKind.INCOMPLETE_METADATA -> "${status.channel.displayName} 更新信息不完整"
        UpdateUiState.ErrorKind.INVALID_RESPONSE -> "${status.channel.displayName} 返回数据异常"
    }
    is UpdateUiState.Downloading -> "正在下载更新（${status.percent}%）"
    is UpdateUiState.Downloaded -> "安装包下载完成"
    is UpdateUiState.Verifying -> "正在校验安装包…"
    is UpdateUiState.Verified -> "新版本已校验，等待安装"
    is UpdateUiState.Installing -> "正在调用系统安装程序…"
    is UpdateUiState.InstallFailed -> "安装未完成：${status.message}"
}

fun openUrlInBrowser(context: android.content.Context, url: String = UpdateChannel.DEFAULT.repoPageUrl) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

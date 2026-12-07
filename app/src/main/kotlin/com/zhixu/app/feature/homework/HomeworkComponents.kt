/*
 * Board cards, fluorescent highlighter MarkBadge, and subject headers adapted from xuexitong-tool
 * (https://github.com/roninVW/xuexitong-tool, Copyright (c) 2026 roninVW, MIT License).
 * Extended with attachment capsules and smooth in-card expandable question/attachment details.
 */
package com.zhixu.app.feature.homework

import android.graphics.BlurMaskFilter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.AttachmentDownloadProgress
import com.zhixu.app.data.homework.AttachmentDownloadState
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkQuestion
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskWithDetails
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.homework.QuestionType
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.feature.hitokoto.HitokotoTypography
import com.zhixu.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Unified Homework / Exam Card replicating xuexitong-tool's left glow sweep & fluorescent
 * highlighter [MarkBadge], enhanced with compact attachment capsules directly on the card
 * and a smooth, integrated in-card expandable detail panel displaying questions and attachments.
 */
@Composable
fun HomeworkTaskCard(
    item: HomeworkTaskWithDetails,
    nowMillis: Long,
    expanded: Boolean,
    loadingDetail: Boolean,
    detailError: String?,
    tokens: HomeworkBoardTokens,
    imageLoader: ChaoxingImageLoader?,
    downloadStates: Map<String, AttachmentDownloadProgress>,
    findSavedFile: (HomeworkAttachment) -> LocalSavedFile?,
    onToggleExpand: () -> Unit,
    onRefreshDetail: () -> Unit,
    onJumpChaoxing: () -> Unit,
    onAttachmentClick: (HomeworkAttachment) -> Unit,
    onPreviewAttachment: (HomeworkAttachment) -> Unit,
    onDownloadAttachment: (HomeworkAttachment) -> Unit,
    onDownloadAllAttachments: () -> Unit,
    onCancelDownload: (String) -> Unit,
    onOpenLocalFile: (LocalSavedFile) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hitokotoSerifFont by HitokotoTypography.activeFontFamily.collectAsState()
    LaunchedEffect(context) {
        HitokotoTypography.ensureLoaded(context)
    }
    val task = item.task
    val effectiveStatus = TaskBuckets.effectiveStatus(task, nowMillis)
    val glow = rememberTaskGlow(isExam = task.type == TaskType.EXAM, tokens = tokens)
    val shape = RoundedCornerShape(12.dp)
    val level = urgencyLevelOf(task.dueAt, nowMillis)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "CardExpandChevron"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.card)
            .border(1.dp, if (expanded) glow.c1.copy(alpha = 0.45f) else tokens.cardBorder, shape)
    ) {
        // 1. Primary Card Header (left 58% horizontal glow + 3dp rounded accent bar; ZERO top white highlight)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawWithCache {
                        val barWidth = 3.dp.toPx()
                        val barInset = 8.dp.toPx()
                        val sweep = size.width * 0.58f
                        val paint = android.graphics.Paint().apply {
                            isAntiAlias = true
                            color = glow.glow.toArgb()
                            maskFilter = BlurMaskFilter(14.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                        }
                        val sweepBrush = Brush.horizontalGradient(
                            colorStops = arrayOf(
                                0f to glow.g1,
                                0.30f to glow.g2,
                                0.76f to Color.Transparent
                            ),
                            startX = 0f,
                            endX = sweep
                        )
                        val barBrush = Brush.verticalGradient(listOf(glow.c1, glow.c2))

                        onDrawBehind {
                            drawRect(brush = sweepBrush, size = Size(sweep, size.height))
                            drawIntoCanvas { canvas ->
                                canvas.nativeCanvas.drawRect(
                                    0f, barInset, barWidth, (size.height - barInset).coerceAtLeast(barInset + 1f), paint
                                )
                            }
                            drawRoundRect(
                                brush = barBrush,
                                topLeft = Offset(0f, barInset),
                                size = Size(barWidth, (size.height - barInset * 2).coerceAtLeast(4f)),
                                cornerRadius = CornerRadius(barWidth, barWidth)
                            )
                        }
                    }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 15.dp, end = 11.dp, top = 11.dp, bottom = 11.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = task.title,
                        fontFamily = hitokotoSerifFont,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 19.sp,
                        color = tokens.ink,
                        maxLines = if (expanded) 4 else 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KindChip(
                            text = kindDisplayLabel(task.type, task.title),
                            glow = glow,
                            dark = tokens.dark
                        )
                        StatusMiniChip(
                            status = effectiveStatus,
                            tokens = tokens
                        )
                        Text(
                            text = task.courseName,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = tokens.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }

                    // Compact low-contrast attachment capsules directly on the card (max 2 + "+N")
                    if (item.attachments.isNotEmpty()) {
                        AttachmentCapsuleRow(
                            attachments = item.attachments,
                            findSavedFile = findSavedFile,
                            tokens = tokens,
                            onAttachmentClick = onAttachmentClick
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Right column: Fluorescent Highlighter MarkBadge + Chaoxing Jump + subtle expand chevron
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    MarkBadge(
                        task = task,
                        effectiveStatus = effectiveStatus,
                        level = level,
                        nowMillis = nowMillis,
                        tokens = tokens
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ChaoxingJumpButton(
                            tokens = tokens,
                            onClick = onJumpChaoxing
                        )
                        Icon(
                            imageVector = Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) "收起详情" else "展开详情",
                            tint = tokens.muted,
                            modifier = Modifier
                                .size(17.dp)
                                .graphicsLayer { rotationZ = chevronRotation }
                        )
                    }
                }
            }
        }

        // 2. Integrated Expandable Secondary Detail Panel (smooth expand/collapse inside SAME card)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(
                animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
                expandFrom = Alignment.Top
            ) + fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = shrinkVertically(
                animationSpec = tween(durationMillis = 230, easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Top
            ) + fadeOut(animationSpec = tween(durationMillis = 160))
        ) {
            HomeworkExpandedDetailPanel(
                item = item,
                effectiveStatus = effectiveStatus,
                loading = loadingDetail,
                errorMessage = detailError,
                tokens = tokens,
                glow = glow,
                imageLoader = imageLoader,
                downloadStates = downloadStates,
                findSavedFile = findSavedFile,
                onRetry = onRefreshDetail,
                onJumpChaoxing = onJumpChaoxing,
                onPreviewAttachment = onPreviewAttachment,
                onDownloadAttachment = onDownloadAttachment,
                onDownloadAllAttachments = onDownloadAllAttachments,
                onCancelDownload = onCancelDownload,
                onOpenLocalFile = onOpenLocalFile
            )
        }
    }
}

@Composable
private fun KindChip(
    text: String,
    glow: TaskGlowColors,
    dark: Boolean
) {
    val bg = if (dark) glow.c1.copy(alpha = 0.22f) else glow.c1.copy(alpha = 0.13f)
    val fg = if (dark) glow.c2 else glow.c1
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 12.sp,
            color = fg
        )
    }
}

@Composable
private fun StatusMiniChip(
    status: TaskStatus,
    tokens: HomeworkBoardTokens
) {
    val color = statusAccentColor(status, tokens)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = if (tokens.dark) 0.16f else 0.10f))
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = statusDisplayLabel(status),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 12.sp,
            color = color
        )
    }
}

/**
 * Signature fluorescent-highlighter countdown / score badge ported directly from xuexitong-tool:
 * paints a marker stroke strictly across the lower half (`top = 0.42f`, `height = 0.52f`)
 * behind crisp `tnum` bold numerals — never wrapping in a solid pill box.
 */
@Composable
fun MarkBadge(
    task: HomeworkTask,
    effectiveStatus: TaskStatus,
    level: Int,
    nowMillis: Long,
    tokens: HomeworkBoardTokens,
    modifier: Modifier = Modifier
) {
    val score = task.score?.takeIf { it.isNotBlank() }
    val markColor = when {
        score != null -> tokens.accentSoft
        effectiveStatus == TaskStatus.EXPIRED || level < 0 -> tokens.markExpired
        level == 3 -> tokens.markHot
        level == 2 -> tokens.markSoon
        else -> tokens.mark
    }
    val inkColor = when {
        score != null -> tokens.accent
        effectiveStatus == TaskStatus.EXPIRED || level < 0 -> tokens.badgeInkExpired
        level == 3 -> tokens.badgeInkHot
        level == 2 -> tokens.badgeInkSoon
        else -> tokens.badgeInk
    }
    val labelText = when {
        score != null -> if (score.endsWith("分")) score else "$score 分"
        effectiveStatus == TaskStatus.SUBMITTED -> "待批阅"
        effectiveStatus == TaskStatus.GRADED -> "已完成"
        else -> formatCountdownBadge(task.dueAt, nowMillis)
    }

    Box(
        modifier = modifier
            .drawWithCache {
                val top = size.height * 0.42f
                val h = size.height * 0.52f
                onDrawBehind {
                    drawRect(
                        color = markColor,
                        topLeft = Offset(0f, top),
                        size = Size(size.width, h)
                    )
                }
            }
            .padding(horizontal = 6.dp, vertical = 2.5.dp)
    ) {
        Text(
            text = labelText,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = inkColor,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun ChaoxingJumpButton(
    tokens: HomeworkBoardTokens,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (tokens.dark) Color(0x0DFFFFFF) else tokens.card.copy(alpha = 0.72f))
            .border(1.dp, tokens.cardBorderSoft, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "学习通",
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
            color = tokens.ink2
        )
        Spacer(modifier = Modifier.width(2.5.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
            contentDescription = "在学习通中打开",
            tint = tokens.ink2,
            modifier = Modifier.size(10.dp)
        )
    }
}

/**
 * Compact low-contrast attachment capsule row placed directly on the task card.
 * Displays at most 2 capsules + a `"+N"` overflow capsule so card height stays scannable
 * and never crowds the title or right-side highlighter badge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AttachmentCapsuleRow(
    attachments: List<HomeworkAttachment>,
    findSavedFile: (HomeworkAttachment) -> LocalSavedFile?,
    tokens: HomeworkBoardTokens,
    onAttachmentClick: (HomeworkAttachment) -> Unit
) {
    val maxVisible = 2
    val visible = attachments.take(maxVisible)
    val overflow = (attachments.size - maxVisible).coerceAtLeast(0)
    val capsuleBg = if (tokens.dark) Color(0xFF28282E) else Color(0xFFF1ECE1)
    val capsuleBorder = if (tokens.dark) Color(0xFF393943) else Color(0xFFE0D6C3)

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 2.dp)
    ) {
        visible.forEach { att ->
            val isSaved = findSavedFile(att) != null
            Row(
                modifier = Modifier
                    .widthIn(max = 160.dp)
                    .clip(RoundedCornerShape(50))
                    .background(capsuleBg)
                    .border(
                        0.75.dp,
                        if (isSaved) tokens.statusGraded.copy(alpha = 0.45f) else capsuleBorder,
                        RoundedCornerShape(50)
                    )
                    .clickable { onAttachmentClick(att) }
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.5.dp)
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Rounded.CheckCircle else attachmentIconFor(att.fileType),
                    contentDescription = if (isSaved) "已保存" else att.fileType.badge,
                    tint = if (isSaved) tokens.statusGraded else tokens.accent,
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = att.name,
                    fontSize = 10.sp,
                    color = tokens.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (overflow > 0) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(capsuleBg)
                    .border(0.75.dp, capsuleBorder, RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = "+$overflow",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.muted
                )
            }
        }
    }
}

@Composable
private fun HomeworkExpandedDetailPanel(
    item: HomeworkTaskWithDetails,
    effectiveStatus: TaskStatus,
    loading: Boolean,
    errorMessage: String?,
    tokens: HomeworkBoardTokens,
    glow: TaskGlowColors,
    imageLoader: ChaoxingImageLoader?,
    downloadStates: Map<String, AttachmentDownloadProgress>,
    findSavedFile: (HomeworkAttachment) -> LocalSavedFile?,
    onRetry: () -> Unit,
    onJumpChaoxing: () -> Unit,
    onPreviewAttachment: (HomeworkAttachment) -> Unit,
    onDownloadAttachment: (HomeworkAttachment) -> Unit,
    onDownloadAllAttachments: () -> Unit,
    onCancelDownload: (String) -> Unit,
    onOpenLocalFile: (LocalSavedFile) -> Unit
) {
    val task = item.task

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.detailSurface)
    ) {
        HorizontalDivider(color = tokens.cardBorder)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // A. Structured Metadata Strip (never fabricated; only displays real parsed timestamps/scores)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.card.copy(alpha = if (tokens.dark) 0.65f else 0.90f))
                    .border(0.75.dp, tokens.cardBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DetailMetaLine("截止时间", formatExactDateTime(task.dueAt), tokens)
                if (task.startAt != null) {
                    DetailMetaLine("开始 / 发布", formatExactDateTime(task.startAt), tokens)
                }
                if (task.submittedAt != null) {
                    DetailMetaLine("提交时间", formatExactDateTime(task.submittedAt), tokens)
                }
                if (!task.score.isNullOrBlank()) {
                    DetailMetaLine("当前成绩", "${task.score.removeSuffix("分")} 分", tokens, highlight = true)
                }
                if (task.isPreviewDemo) {
                    Text(
                        text = "当前为离线示例数据 · 登录学习通后将自动替换为真实课程作业",
                        fontSize = 10.5.sp,
                        color = tokens.accent
                    )
                }
            }

            // B. Requirements / Instructions block (when present)
            if (task.requirementsSummary.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(glow.c1.copy(alpha = if (tokens.dark) 0.10f else 0.06f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "作答说明",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = glow.c1
                    )
                    Text(
                        text = task.requirementsSummary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = tokens.ink
                    )
                }
            }

            // C. Question Section: Loading / Error+Retry / Structured Questions / Honest Empty State
            when {
                loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(tokens.card.copy(alpha = 0.6f))
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "正在拉取并解析题目内容…",
                            fontSize = 12.sp,
                            color = tokens.ink2
                        )
                    }
                }

                !errorMessage.isNullOrBlank() -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(tokens.statusExpired.copy(alpha = if (tokens.dark) 0.16f else 0.10f))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = tokens.statusExpired,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = errorMessage,
                            fontSize = 12.sp,
                            color = tokens.ink,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(tokens.card)
                                .border(0.75.dp, tokens.cardBorderSoft, RoundedCornerShape(6.dp))
                                .clickable(onClick = onRetry)
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "重试",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.accent
                            )
                        }
                    }
                }

                item.questions.isNotEmpty() -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "题目内容（共 ${item.questions.size} 题）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.ink2
                        )
                        item.questions.forEach { q ->
                            QuestionItemCard(
                                question = q,
                                tokens = tokens,
                                glow = glow,
                                imageLoader = imageLoader
                            )
                        }
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(tokens.card.copy(alpha = 0.55f))
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        val emptyCopy = if (effectiveStatus == TaskStatus.EXPIRED) {
                            "该任务已截止，未解析到可公开查看的题目内容，可前往学习通原页面确认。"
                        } else {
                            "暂未解析到结构化题目（可能为纯文件提交或需在答题页查看），可点击下方打开学习通原页面。"
                        }
                        Text(
                            text = emptyCopy,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = tokens.muted
                        )
                    }
                }
            }

            // D. Full Attachments List with Online Preview, Save to Files, Progress, Retry, Cancel, & Open Local
            if (item.attachments.isNotEmpty()) {
                val unsavedCount = item.attachments.count { findSavedFile(it) == null }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "相关附件（${item.attachments.size}）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.ink2
                        )
                        if (unsavedCount > 0) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(tokens.accentSoft)
                                    .clickable(onClick = onDownloadAllAttachments)
                                    .padding(horizontal = 8.dp, vertical = 3.5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = "保存全部预览图",
                                    tint = tokens.accent,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = if (unsavedCount == item.attachments.size) "保存全部预览图" else "保存剩余 ($unsavedCount)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    item.attachments.forEach { att ->
                        val savedLocal = findSavedFile(att)
                        val progress = downloadStates[att.id]
                        AttachmentDetailItemRow(
                            attachment = att,
                            savedLocal = savedLocal,
                            progress = progress,
                            allowDownload = true,
                            tokens = tokens,
                            onPreview = { onPreviewAttachment(att) },
                            onDownload = { onDownloadAttachment(att) },
                            onCancel = { onCancelDownload(att.id) },
                            onOpenLocal = { savedLocal?.let(onOpenLocalFile) }
                        )
                    }
                }
            }

            // E. Bottom Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(glow.c1.copy(alpha = if (tokens.dark) 0.22f else 0.14f))
                        .clickable(onClick = onJumpChaoxing)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = if (tokens.dark) glow.c2 else glow.c1,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "打开学习通原页面",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (tokens.dark) glow.c2 else glow.c1,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!task.isPreviewDemo) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(tokens.card)
                            .border(0.75.dp, tokens.cardBorderSoft, RoundedCornerShape(8.dp))
                            .clickable(enabled = !loading, onClick = onRetry)
                            .padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新题目",
                            tint = tokens.ink2,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "刷新",
                            fontSize = 12.sp,
                            color = tokens.ink2
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetaLine(
    label: String,
    value: String,
    tokens: HomeworkBoardTokens,
    highlight: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 11.5.sp, color = tokens.muted)
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
            color = if (highlight) tokens.accent else tokens.ink
        )
    }
}

@Composable
private fun QuestionItemCard(
    question: HomeworkQuestion,
    tokens: HomeworkBoardTokens,
    glow: TaskGlowColors,
    imageLoader: ChaoxingImageLoader?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(tokens.card)
            .border(0.75.dp, tokens.cardBorder, RoundedCornerShape(9.dp))
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(glow.c1.copy(alpha = if (tokens.dark) 0.24f else 0.14f))
                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
            ) {
                Text(
                    text = "第 ${question.orderIndex} 题",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (tokens.dark) glow.c2 else glow.c1
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(tokens.detailSurface)
                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
            ) {
                Text(
                    text = question.typeLabel,
                    fontSize = 10.5.sp,
                    color = tokens.ink2
                )
            }
            if (!question.scoreText.isNullOrBlank()) {
                Text(
                    text = question.scoreText,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.accent
                )
            }
        }

        // Clean formatted multiline stem (zero raw HTML)
        Text(
            text = question.stem,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = tokens.ink
        )

        // Question images (loaded with authenticated session Cookie + Referer)
        if (question.imageUrls.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                question.imageUrls.forEach { imgUrl ->
                    ChaoxingQuestionImage(url = imgUrl, loader = imageLoader)
                }
            }
        }

        // Choice / True-False options — independent per-option Row with top-aligned fixed label on left
        // and text + all option images (ContentScale.Fit) strictly inside this option's right column!
        if (question.options.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                question.options.forEach { opt ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(tokens.detailSurface.copy(alpha = 0.85f))
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .widthIn(min = 24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(tokens.accentSoft)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = opt.label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = tokens.accent
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (opt.content.isNotBlank()) {
                                Text(
                                    text = opt.content,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    color = tokens.ink
                                )
                            }
                            if (opt.imageUrls.isNotEmpty()) {
                                opt.imageUrls.forEach { optImgUrl ->
                                    ChaoxingQuestionImage(
                                        url = optImgUrl,
                                        loader = imageLoader,
                                        maxHeight = 190.dp,
                                        contentDescription = "选项 ${opt.label} 图片"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fill-blank or short-answer note
        if (!question.extraHint.isNullOrBlank() &&
            (question.questionType == QuestionType.FILL_BLANK || question.questionType == QuestionType.SHORT_ANSWER)
        ) {
            Text(
                text = question.extraHint,
                fontSize = 11.sp,
                color = tokens.muted
            )
        }
    }
}

/**
 * Subject group header matching xuexitong-tool: subject color dot + label + hairline + tabular count.
 */
@Composable
fun SubjectGroupHeader(
    subject: Subject,
    count: Int,
    tokens: HomeworkBoardTokens,
    modifier: Modifier = Modifier
) {
    val dotColor = subjectDotColor(subject, tokens)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 4.dp, start = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = subject.label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            color = tokens.ink2
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(0.8.dp)
                .background(tokens.cardBorder)
        )
        Text(
            text = "$count",
            style = TextStyle(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum"
            ),
            color = tokens.muted
        )
    }
}

/**
 * MIUIX Half-Sheet filter panel for 4 task statuses and 14 academic subjects with live item counts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeworkFilterHalfSheet(
    show: Boolean,
    selectedStatus: TaskStatus?,
    selectedSubject: Subject?,
    statusCounts: Map<TaskStatus, Int>,
    subjectCounts: Map<Subject, Int>,
    tokens: HomeworkBoardTokens,
    onSelectStatus: (TaskStatus?) -> Unit,
    onSelectSubject: (Subject?) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    MiuixHalfSheet(
        show = show,
        title = "筛选作业与考试",
        subtitle = "按完成状态或学科分类快速聚焦",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "任务状态",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.ink2
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChoicePill(
                        label = "全部 (${statusCounts.values.sum()})",
                        selected = selectedStatus == null,
                        accent = tokens.accent,
                        tokens = tokens,
                        onClick = { onSelectStatus(null) }
                    )
                    TaskStatus.entries.forEach { st ->
                        val cnt = statusCounts[st] ?: 0
                        FilterChoicePill(
                            label = "${statusDisplayLabel(st)} ($cnt)",
                            selected = selectedStatus == st,
                            accent = statusAccentColor(st, tokens),
                            tokens = tokens,
                            onClick = { onSelectStatus(if (selectedStatus == st) null else st) }
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "学科分类",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.ink2
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChoicePill(
                        label = "全部学科",
                        selected = selectedSubject == null,
                        accent = tokens.accent,
                        tokens = tokens,
                        onClick = { onSelectSubject(null) }
                    )
                    Subject.entries.forEach { sub ->
                        val cnt = subjectCounts[sub] ?: 0
                        if (cnt > 0 || selectedSubject == sub) {
                            FilterChoicePill(
                                label = "${sub.label} ($cnt)",
                                selected = selectedSubject == sub,
                                accent = subjectDotColor(sub, tokens),
                                tokens = tokens,
                                onClick = { onSelectSubject(if (selectedSubject == sub) null else sub) }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TextButton(
                    text = "重置筛选",
                    onClick = onReset,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = "完成",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun FilterChoicePill(
    label: String,
    selected: Boolean,
    accent: Color,
    tokens: HomeworkBoardTokens,
    onClick: () -> Unit
) {
    val bg = if (selected) accent.copy(alpha = if (tokens.dark) 0.28f else 0.16f) else tokens.card
    val border = if (selected) accent else tokens.cardBorder
    val fg = if (selected) accent else tokens.ink2

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = fg
        )
    }
}

@Composable
private fun AttachmentDetailItemRow(
    attachment: HomeworkAttachment,
    savedLocal: LocalSavedFile?,
    progress: AttachmentDownloadProgress?,
    allowDownload: Boolean,
    tokens: HomeworkBoardTokens,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onOpenLocal: () -> Unit
) {
    val state = when {
        progress?.state == AttachmentDownloadState.QUEUED ||
            progress?.state == AttachmentDownloadState.DOWNLOADING -> progress.state
        savedLocal != null -> if (progress?.state == AttachmentDownloadState.ALREADY_EXISTS) {
            AttachmentDownloadState.ALREADY_EXISTS
        } else {
            AttachmentDownloadState.COMPLETED
        }
        progress != null -> progress.state
        else -> AttachmentDownloadState.IDLE
    }

    val isDownloading = state == AttachmentDownloadState.QUEUED || state == AttachmentDownloadState.DOWNLOADING

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(tokens.card)
            .border(
                0.75.dp,
                if (savedLocal != null) tokens.statusGraded.copy(alpha = 0.45f) else tokens.cardBorder,
                RoundedCornerShape(8.dp)
            )
            .clickable {
                if (savedLocal != null) onOpenLocal() else onPreview()
            }
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(
                        if (savedLocal != null) tokens.statusGraded.copy(alpha = if (tokens.dark) 0.22f else 0.12f)
                        else tokens.accentSoft
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = attachmentIconFor(attachment.fileType),
                    contentDescription = attachment.fileType.badge,
                    tint = if (savedLocal != null) tokens.statusGraded else tokens.accent,
                    modifier = Modifier.size(17.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = attachment.name,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.ink
                )
                val sizeLabel = savedLocal?.let { ChaoxingDetailParser.formatFileSize(it.sizeBytes) }
                    ?: attachment.sizeText?.takeIf { it.isNotBlank() }
                val statusTag = when (state) {
                    AttachmentDownloadState.QUEUED -> progress?.message?.takeIf { it.isNotBlank() } ?: "准备获取预览图…"
                    AttachmentDownloadState.DOWNLOADING -> progress?.message?.takeIf { it.isNotBlank() } ?: "正在保存预览图…"
                    AttachmentDownloadState.COMPLETED -> {
                        val pages = savedLocal?.previewPageCount ?: 0
                        if (pages > 1) "已保存 $pages 页预览图" else "已保存预览图"
                    }
                    AttachmentDownloadState.ALREADY_EXISTS -> "预览图已存在"
                    AttachmentDownloadState.FAILED -> "保存失败"
                    AttachmentDownloadState.IDLE -> null
                }
                val meta = listOfNotNull(attachment.fileType.badge, sizeLabel, statusTag).joinToString(" · ")
                Text(
                    text = meta,
                    fontSize = 10.5.sp,
                    color = when (state) {
                        AttachmentDownloadState.COMPLETED, AttachmentDownloadState.ALREADY_EXISTS -> tokens.statusGraded
                        AttachmentDownloadState.FAILED -> tokens.statusExpired
                        AttachmentDownloadState.DOWNLOADING, AttachmentDownloadState.QUEUED -> tokens.accent
                        else -> tokens.muted
                    }
                )
            }
        }

        // Download progress bar when streaming
        if (isDownloading) {
            val frac = progress?.fraction ?: 0.35f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(tokens.cardBorder)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac.coerceIn(0.08f, 1f))
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(tokens.accent)
                )
            }
        }

        // Explicit failure feedback message
        val failureMessage = progress?.message
        if (state == AttachmentDownloadState.FAILED && !failureMessage.isNullOrBlank()) {
            Text(
                text = failureMessage,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = tokens.statusExpired
            )
        }

        // Action pills: Online Preview + Save to Files / Cancel / Retry / Open Local File
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(tokens.detailSurface)
                    .border(0.75.dp, tokens.cardBorder, RoundedCornerShape(6.dp))
                    .clickable(onClick = onPreview)
                    .padding(horizontal = 9.dp, vertical = 4.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Visibility,
                    contentDescription = "在线预览",
                    tint = tokens.ink2,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "在线预览",
                    fontSize = 11.sp,
                    color = tokens.ink2,
                    maxLines = 1,
                    softWrap = false
                )
            }

            when {
                isDownloading -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(tokens.statusExpired.copy(alpha = if (tokens.dark) 0.20f else 0.10f))
                            .clickable(onClick = onCancel)
                            .padding(horizontal = 9.dp, vertical = 4.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "取消下载",
                            tint = tokens.statusExpired,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "取消",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.statusExpired,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                savedLocal != null -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(tokens.statusGraded.copy(alpha = if (tokens.dark) 0.22f else 0.13f))
                            .clickable(onClick = onOpenLocal)
                            .padding(horizontal = 9.dp, vertical = 4.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Image,
                            contentDescription = "查看预览图",
                            tint = tokens.statusGraded,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "查看预览图",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.statusGraded,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                allowDownload -> {
                    val isRetry = state == AttachmentDownloadState.FAILED
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(tokens.accentSoft)
                            .clickable(onClick = onDownload)
                            .padding(horizontal = 9.dp, vertical = 4.5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (isRetry) Icons.Rounded.Refresh else Icons.Rounded.Image,
                            contentDescription = if (isRetry) "重试保存预览图" else "保存预览图",
                            tint = tokens.accent,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = if (isRetry) "重试保存" else "保存预览图",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.accent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

fun attachmentIconFor(type: AttachmentFileType): ImageVector = when (type) {
    AttachmentFileType.PDF -> Icons.Rounded.PictureAsPdf
    AttachmentFileType.WORD, AttachmentFileType.TEXT -> Icons.Rounded.Description
    AttachmentFileType.EXCEL -> Icons.Rounded.TableChart
    AttachmentFileType.PPT -> Icons.Rounded.Slideshow
    AttachmentFileType.IMAGE -> Icons.Rounded.Image
    AttachmentFileType.ARCHIVE -> Icons.Rounded.FolderZip
    AttachmentFileType.AUDIO -> Icons.Rounded.AudioFile
    AttachmentFileType.VIDEO -> Icons.Rounded.VideoFile
    AttachmentFileType.CODE -> Icons.Rounded.Code
    AttachmentFileType.OTHER -> Icons.Rounded.AttachFile
}

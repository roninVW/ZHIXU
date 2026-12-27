package com.zhixu.app.feature.homework.geometric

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.AttachmentDownloadProgress
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskWithDetails
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.feature.hitokoto.HitokotoTypography
import com.zhixu.app.feature.homework.ChaoxingImageLoader
import com.zhixu.app.feature.homework.HomeworkBoardTokens
import com.zhixu.app.feature.homework.HomeworkExpandedDetailPanel
import com.zhixu.app.feature.homework.attachmentIconFor
import com.zhixu.app.feature.homework.formatCountdownBadge
import com.zhixu.app.feature.homework.kindDisplayLabel
import com.zhixu.app.feature.homework.rememberTaskGlow
import com.zhixu.app.feature.homework.statusDisplayLabel
import com.zhixu.app.feature.homework.urgencyLevelOf
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/** Fixed physical pixel width (15px) of the leftmost vertical yellow accent bar. */
const val GEOMETRIC_LEFT_BAR_WIDTH_PX: Float = 15f

@Immutable
data class GeometricCardPalette(
    val dark: Boolean,
    val surface: Color,
    val border: Color,
    val borderExpanded: Color,
    val yellowBar: Color,
    val ink: Color,
    val inkSecondary: Color,
    val muted: Color,
    val chipBg: Color,
    val chipBorder: Color,
    val tagInvertedBg: Color,
    val tagInvertedInk: Color,
    val statusTodoTint: Color,
    val statusSubmittedTint: Color,
    val statusGradedTint: Color,
    val statusExpiredTint: Color,
    val urgentAccent: Color
)

@Composable
fun rememberGeometricCardPalette(dark: Boolean): GeometricCardPalette = remember(dark) {
    if (dark) {
        GeometricCardPalette(
            dark = true,
            surface = Color(0xFF18191D),
            border = Color(0xFF2B2E36),
            borderExpanded = Color(0xFFF5C819),
            yellowBar = Color(0xFFF5C819),
            ink = Color(0xFFF2F3F6),
            inkSecondary = Color(0xFFB5BAC6),
            muted = Color(0xFF7D8494),
            chipBg = Color(0xFF22242B),
            chipBorder = Color(0xFF343844),
            tagInvertedBg = Color(0xFFF2F3F6),
            tagInvertedInk = Color(0xFF121317),
            statusTodoTint = Color(0xFFB8BECB),
            statusSubmittedTint = Color(0xFFE9C44C),
            statusGradedTint = Color(0xFF56C28A),
            statusExpiredTint = Color(0xFFE06D6D),
            urgentAccent = Color(0xFFF5C819)
        )
    } else {
        GeometricCardPalette(
            dark = false,
            surface = Color(0xFFFCFCFD),
            border = Color(0xFFE2E4EA),
            borderExpanded = Color(0xFF181A20),
            yellowBar = Color(0xFFEAB800),
            ink = Color(0xFF14161A),
            inkSecondary = Color(0xFF4F5563),
            muted = Color(0xFF7C8291),
            chipBg = Color(0xFFF2F3F7),
            chipBorder = Color(0xFFDCDEE6),
            tagInvertedBg = Color(0xFF181A20),
            tagInvertedInk = Color(0xFFFAFAFC),
            statusTodoTint = Color(0xFF727887),
            statusSubmittedTint = Color(0xFFB38600),
            statusGradedTint = Color(0xFF1F8A56),
            statusExpiredTint = Color(0xFFC53F3F),
            urgentAccent = Color(0xFFC98A00)
        )
    }
}

private fun GeometricCardPalette.iconTintFor(status: TaskStatus): Color = when (status) {
    TaskStatus.TODO -> statusTodoTint
    TaskStatus.SUBMITTED -> statusSubmittedTint
    TaskStatus.GRADED -> statusGradedTint
    TaskStatus.EXPIRED -> statusExpiredTint
}

/**
 * Minimalist Endfield-inspired rectangular geometric Homework / Exam card:
 * - Sharp `0dp` rectangular silhouette (`RectangleShape`), clean restrained surface, zero texture clutter.
 * - Exact **5px** vertical yellow bar strictly flush with the card's left edge (zero corner radius).
 * - Oversized minimalist geometric status icon rendered in the background layer at fixed **40% alpha**,
 *   partially clipped by the card's bottom-right boundary without obscuring text or intercepting touches.
 * - Hosts [HomeworkStatusTransitionOverlay] strictly when a verified refresh status update occurs.
 * - Zero Chaoxing jump button on the card face; shares the exact same data & expandable detail panel.
 */
@Composable
fun GeometricHomeworkCard(
    item: HomeworkTaskWithDetails,
    nowMillis: Long,
    expanded: Boolean,
    loadingDetail: Boolean,
    detailError: String?,
    tokens: HomeworkBoardTokens,
    imageLoader: ChaoxingImageLoader?,
    downloadStates: Map<String, AttachmentDownloadProgress>,
    findSavedFile: (HomeworkAttachment) -> LocalSavedFile?,
    activeTransition: QueuedStatusTransition?,
    isPageVisible: Boolean,
    onTransitionFinished: (taskKey: String, eventId: Long) -> Unit,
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

    val palette = rememberGeometricCardPalette(dark = tokens.dark)
    val task = item.task
    val latestStatus = TaskBuckets.effectiveStatus(task, nowMillis)
    val glow = rememberTaskGlow(isExam = task.type == TaskType.EXAM, tokens = tokens)

    // Hold previous status visuals under the white cover during Stages A..C, then reveal updated card in Stage D
    var revealedEventId by remember(task.key) { mutableStateOf(-1L) }
    val showingPreTransition = activeTransition != null && revealedEventId != activeTransition.eventId
    val displayedStatus = if (showingPreTransition) activeTransition.fromStatus else latestStatus
    val level = urgencyLevelOf(task.dueAt, nowMillis)

    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "GeometricCardChevron"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RectangleShape)
            .background(palette.surface)
            .border(
                width = if (expanded) 1.dp else 0.75.dp,
                color = if (expanded) palette.borderExpanded else palette.border,
                shape = RectangleShape
            )
    ) {
        // 1. Primary Rectangular Geometric Card Face
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
        ) {
            // Background Layer A: Oversized minimalist geometric status icon (40% alpha, partially clipped)
            GeometricStatusBackdropIcon(
                status = displayedStatus,
                tint = palette.iconTintFor(displayedStatus),
                modifier = Modifier.matchParentSize()
            )

            // Background Layer B: Exact 15px yellow vertical rectangular bar flush to the card's left edge
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawWithCache {
                        val barColor = palette.yellowBar
                        onDrawBehind {
                            drawRect(
                                color = barColor,
                                topLeft = Offset.Zero,
                                size = Size(width = GEOMETRIC_LEFT_BAR_WIDTH_PX, height = size.height)
                            )
                        }
                    }
            )

            // Foreground Content Layer (dynamic density-aware clearance past the 15px yellow bar; zero Chaoxing jump button)
            val leftBarDp = with(LocalDensity.current) { GEOMETRIC_LEFT_BAR_WIDTH_PX.toDp() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = leftBarDp + 11.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = task.title,
                        fontFamily = hitokotoSerifFont,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 20.sp,
                        color = palette.ink,
                        maxLines = if (expanded) 4 else 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        GeometricKindTag(
                            text = kindDisplayLabel(task.type, task.title),
                            isExam = task.type == TaskType.EXAM,
                            palette = palette
                        )
                        GeometricStatusTag(
                            status = displayedStatus,
                            palette = palette
                        )
                        Text(
                            text = task.courseName,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = palette.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }

                    if (item.attachments.isNotEmpty()) {
                        GeometricAttachmentRow(
                            attachments = item.attachments,
                            findSavedFile = findSavedFile,
                            palette = palette,
                            onAttachmentClick = onAttachmentClick
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Right Column: Crisp geometric deadline/score readout + subtle expand chevron
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GeometricDeadlineBlock(
                        task = task,
                        effectiveStatus = displayedStatus,
                        level = level,
                        nowMillis = nowMillis,
                        palette = palette
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "收起详情" else "展开详情",
                        tint = palette.muted,
                        modifier = Modifier
                            .size(17.dp)
                            .graphicsLayer { rotationZ = chevronRotation }
                    )
                }
            }

            // Stage A -> B+C -> D Status Update Animation Overlay (strictly mounted when active)
            if (activeTransition != null) {
                HomeworkStatusTransitionOverlay(
                    transition = activeTransition,
                    isDarkTheme = tokens.dark,
                    isPageVisible = isPageVisible,
                    onRevealUpdatedCard = { revealedEventId = activeTransition.eventId },
                    onFinished = { doneId -> onTransitionFinished(task.key, doneId) },
                    modifier = Modifier.matchParentSize()
                )
            }
        }

        // 2. Integrated Expandable Detail Panel (preserves all detail features & Chaoxing detail entry)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(
                animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
                expandFrom = Alignment.Top
            ) + fadeIn(animationSpec = tween(durationMillis = 180)),
            exit = shrinkVertically(
                animationSpec = tween(durationMillis = 210, easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Top
            ) + fadeOut(animationSpec = tween(durationMillis = 150))
        ) {
            HomeworkExpandedDetailPanel(
                item = item,
                effectiveStatus = latestStatus,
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
private fun GeometricKindTag(
    text: String,
    isExam: Boolean,
    palette: GeometricCardPalette
) {
    val bg = if (isExam) palette.yellowBar else palette.tagInvertedBg
    val fg = if (isExam) Color(0xFF14161A) else palette.tagInvertedInk
    Box(
        modifier = Modifier
            .background(bg, RectangleShape)
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = text,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 12.sp,
            letterSpacing = 0.4.sp,
            color = fg
        )
    }
}

@Composable
private fun GeometricStatusTag(
    status: TaskStatus,
    palette: GeometricCardPalette
) {
    val accent = palette.iconTintFor(status)
    Box(
        modifier = Modifier
            .background(accent.copy(alpha = if (palette.dark) 0.16f else 0.10f), RectangleShape)
            .border(0.6.dp, accent.copy(alpha = 0.42f), RectangleShape)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = statusDisplayLabel(status),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 12.sp,
            color = accent
        )
    }
}

@Composable
private fun GeometricDeadlineBlock(
    task: HomeworkTask,
    effectiveStatus: TaskStatus,
    level: Int,
    nowMillis: Long,
    palette: GeometricCardPalette
) {
    val score = task.score?.takeIf { it.isNotBlank() }
    val labelText = when {
        score != null -> if (score.endsWith("分")) score else "$score 分"
        effectiveStatus == TaskStatus.SUBMITTED -> "待批阅"
        effectiveStatus == TaskStatus.GRADED -> "已完成"
        else -> formatCountdownBadge(task.dueAt, nowMillis)
    }

    val isUrgent = score == null && effectiveStatus == TaskStatus.TODO && level >= 3
    val isExpired = score == null && (effectiveStatus == TaskStatus.EXPIRED || level < 0)
    val bg = when {
        isUrgent -> palette.yellowBar
        effectiveStatus == TaskStatus.GRADED || score != null -> palette.statusGradedTint.copy(alpha = if (palette.dark) 0.20f else 0.12f)
        isExpired -> palette.statusExpiredTint.copy(alpha = if (palette.dark) 0.20f else 0.11f)
        else -> palette.chipBg
    }
    val fg = when {
        isUrgent -> Color(0xFF14161A)
        effectiveStatus == TaskStatus.GRADED || score != null -> palette.statusGradedTint
        isExpired -> palette.statusExpiredTint
        else -> palette.ink
    }
    val borderColor = when {
        isUrgent -> palette.yellowBar
        effectiveStatus == TaskStatus.GRADED || score != null -> palette.statusGradedTint.copy(alpha = 0.45f)
        isExpired -> palette.statusExpiredTint.copy(alpha = 0.42f)
        else -> palette.chipBorder
    }

    Box(
        modifier = Modifier
            .background(bg, RectangleShape)
            .border(0.75.dp, borderColor, RectangleShape)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = labelText,
            style = TextStyle(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = fg,
            maxLines = 1,
            softWrap = false
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeometricAttachmentRow(
    attachments: List<HomeworkAttachment>,
    findSavedFile: (HomeworkAttachment) -> LocalSavedFile?,
    palette: GeometricCardPalette,
    onAttachmentClick: (HomeworkAttachment) -> Unit
) {
    val maxVisible = 2
    val visible = attachments.take(maxVisible)
    val overflow = (attachments.size - maxVisible).coerceAtLeast(0)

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
                    .background(palette.chipBg, RectangleShape)
                    .border(
                        width = 0.75.dp,
                        color = if (isSaved) palette.statusGradedTint.copy(alpha = 0.55f) else palette.chipBorder,
                        shape = RectangleShape
                    )
                    .clickable { onAttachmentClick(att) }
                    .padding(horizontal = 6.dp, vertical = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.5.dp)
            ) {
                Icon(
                    imageVector = if (isSaved) Icons.Rounded.CheckCircle else attachmentIconFor(att.fileType),
                    contentDescription = if (isSaved) "已保存" else att.fileType.badge,
                    tint = if (isSaved) palette.statusGradedTint else palette.inkSecondary,
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = att.name,
                    fontSize = 10.sp,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (overflow > 0) {
            Box(
                modifier = Modifier
                    .background(palette.chipBg, RectangleShape)
                    .border(0.75.dp, palette.chipBorder, RectangleShape)
                    .padding(horizontal = 6.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = "+$overflow",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.muted
                )
            }
        }
    }
}

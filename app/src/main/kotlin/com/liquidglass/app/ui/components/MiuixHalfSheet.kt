package com.liquidglass.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

object MiuixHalfSheetDefaults {
    val CornerRadius = 28.dp
    val MaxHeightFraction = 0.80f
    const val EnterDurationMs = 360
    const val ExitDurationMs = 310
    val EnterEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
    val ExitEasing = CubicBezierEasing(0.32f, 0.0f, 0.22f, 1.0f)

    /**
     * Pure helper for computing exact vertical panel translation (px) from progress [0f..1f]:
     * - progress = 1f -> 0f (fully settled open)
     * - progress = 0f -> travelDistancePx (entire panel + extra margin cleanly off bottom edge)
     */
    fun computePanelTranslationYPx(
        progress: Float,
        measuredSheetHeightPx: Int,
        fallbackHeightPx: Float,
        extraOffscreenMarginPx: Float
    ): Float {
        val p = progress.coerceIn(0f, 1f)
        val baseHeight = if (measuredSheetHeightPx > 0) measuredSheetHeightPx.toFloat() else fallbackHeightPx
        return (1f - p) * (baseHeight + extraOffscreenMarginPx)
    }
}

/**
 * Unified MIUIX-styled Half-Sheet overlay shared by CourseDetailSheet and ScheduleAuthHalfSheet.
 *
 * Guarantees complete, glitch-free enter & exit motion:
 * - Retains composition & rendered panel content until the downward exit animation finishes (p == 0f),
 *   preventing premature disappearance or height collapse on dismiss.
 * - Translates the ENTIRE rounded half-sheet container (handle + title bar + body) synchronously
 *   along the exact same vertical path in and out, paired with a matched dim scrim.
 * - Safely handles rapid open/close interruption directly from the live animation progress.
 * - Supports both scrim tap and system Back key dismissal via the exact same exit path.
 */
@Composable
fun MiuixHalfSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.(isSettledOpen: Boolean) -> Unit
) {
    var shouldRender by remember { mutableStateOf(show) }
    var retainedTitle by remember { mutableStateOf(title) }
    var retainedSubtitle by remember { mutableStateOf(subtitle) }
    var measuredSheetHeightPx by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(if (show) 1f else 0f) }

    if (show) {
        retainedTitle = title
        retainedSubtitle = subtitle
    }

    LaunchedEffect(show) {
        if (show) {
            shouldRender = true
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = MiuixHalfSheetDefaults.EnterDurationMs,
                    easing = MiuixHalfSheetDefaults.EnterEasing
                )
            )
        } else if (shouldRender) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = MiuixHalfSheetDefaults.ExitDurationMs,
                    easing = MiuixHalfSheetDefaults.ExitEasing
                )
            )
            shouldRender = false
        }
    }

    if (!shouldRender) return

    BackHandler(enabled = show) {
        onDismissRequest()
    }

    val p = progress.value.coerceIn(0f, 1f)
    val density = LocalDensity.current
    val extraMarginPx = with(density) { 44.dp.toPx() }
    val sheetShape = RoundedCornerShape(
        topStart = MiuixHalfSheetDefaults.CornerRadius,
        topEnd = MiuixHalfSheetDefaults.CornerRadius
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val maxViewportHeight = maxHeight
        val maxViewportHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val panelMaxHeight = maxViewportHeight * MiuixHalfSheetDefaults.MaxHeightFraction

        // Matched backdrop scrim: fades smoothly in & out with panel progress; tapping dismisses
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.34f * p))
                .clickable(
                    enabled = show,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
        )

        val translationYPx = MiuixHalfSheetDefaults.computePanelTranslationYPx(
            progress = p,
            measuredSheetHeightPx = measuredSheetHeightPx,
            fallbackHeightPx = maxViewportHeightPx * 0.65f,
            extraOffscreenMarginPx = extraMarginPx
        )

        val contentRelayOffsetPx = with(density) { ((1f - p) * 14f).dp.toPx() }

        // Entire Half-Sheet Container slides & scales as one cohesive continuous trajectory
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = panelMaxHeight)
                .onSizeChanged { size ->
                    if (size.height > 0) {
                        measuredSheetHeightPx = size.height
                    }
                }
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    val s = lerp(0.965f, 1f, p)
                    scaleX = s
                    scaleY = s
                    translationY = translationYPx
                }
                .clip(sheetShape)
                .background(MiuixTheme.colorScheme.surface)
                // Consume touches inside sheet so taps don't leak through to scrim
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Subtle MIUIX top drag pill indicator
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.28f))
                )
            }

            // Clean MIUIX Half-Sheet Header Row (synchronized with unified sheet progress)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .graphicsLayer {
                        translationY = contentRelayOffsetPx * 0.45f
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = retainedTitle,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!retainedSubtitle.isNullOrBlank()) {
                        Text(
                            text = retainedSubtitle.orEmpty(),
                            fontSize = 11.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (headerActions != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        content = headerActions
                    )
                }

                IconButton(
                    onClick = onDismissRequest,
                    minWidth = 34.dp,
                    minHeight = 34.dp
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = contentRelayOffsetPx
                    }
            ) {
                content(show && p > 0.85f)
            }
        }
    }
}

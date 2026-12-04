package com.liquidglass.app.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.liquidglass.app.feature.hitokoto.HitokotoMotionMath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

object CollapsingTitleDefaults {
    /** Compact top bar title font size — 1.5x enlarged from 18sp -> 27sp. */
    val CompactFontSize = 27.sp

    /** Expanded large title font size — 1.5x enlarged from 27sp -> 40.5sp (exact 1.5x compact ratio). */
    val LargeFontSize = 40.5.sp

    /** Exact scale ratio of compact title relative to the single high-res 40.5sp title instance. */
    val CompactScaleRatio: Float = CompactFontSize.value / LargeFontSize.value // 27 / 40.5 = 2/3

    /** Expanded subtitle font size. */
    val ExpandedSubtitleFontSize = 13.sp

    /** Subtle subtitle scale when docked inside the compact top bar. */
    const val CompactSubtitleScale: Float = 0.88f

    /** Reserved height below the top bar row for the resting 40.5sp expanded title + subtitle row. */
    val LargeTitleSlotHeight: Dp = 66.dp

    /** Scroll distance over which the single title glides continuously into the compact top bar. */
    val CollapseThreshold: Dp = 66.dp

    /** Natural nonlinear ease-out cubic Bézier curve for continuous text/month relay motion. */
    val ContinuousRelayEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

    /** Duration for month/week text relay transitions (ms). */
    const val RelayDurationMs = 340
}

/**
 * Deterministic spatial & scale state of the SINGLE unified page title at scroll `collapseProgress in [0..1]`.
 *
 * Visual invariant:
 * - Strictly ONE title instance exists across the entire scroll range.
 * - `alpha` is ALWAYS `1f` and `blurDp` is ALWAYS `0f` — zero fade-out/fade-in, zero dual-title ghosting.
 * - Position `(offsetXDp, offsetYDp)`, title `scale` (`1.0f -> 0.6667f` = `40.5sp -> 27sp`),
 *   effective `fontSizeSp`, and `subtitleScale` are all driven by the exact same nonlinear eased progress.
 */
@Immutable
data class SingleTitleMotion(
    val easedProgress: Float,
    val titleScale: Float,
    val effectiveFontSizeSp: Float,
    val subtitleScale: Float,
    val offsetXDp: Float,
    val offsetYDp: Float,
    val alpha: Float = 1f,
    val blurDp: Float = 0f
)

@Immutable
data class ContinuousRelayMotion(
    val outgoingOffsetYDp: Float,
    val outgoingAlpha: Float,
    val outgoingBlurDp: Float,
    val incomingOffsetYDp: Float,
    val incomingAlpha: Float,
    val incomingBlurDp: Float
)

/**
 * Computes the continuous one-shot spatial trajectory for the SINGLE title instance:
 * - At `collapseProgress = 0f`: rests at `(expandedXDp, expandedYDp)` with `scale = 1.0f` (`40.5sp`).
 * - Across `(0f..1f)`: glides continuously upward OVER the top bar blur (never underneath) with
 *   natural nonlinear [FastOutSlowInEasing], shrinking smoothly to `27sp` while maintaining
 *   `alpha == 1f` and `blurDp == 0f` at every single frame.
 * - At `collapseProgress = 1f`: docks accurately at `(compactXDp, compactYDp)` with `scale = 2/3` (`27sp`).
 * - Scrolling back up plays the exact continuous inverse from any mid-flight position.
 */
fun computeSingleTitleMotion(
    collapseProgress: Float,
    expandedXDp: Float = 14f,
    compactXDp: Float = 12f,
    expandedYDp: Float = 36f,
    compactYDp: Float = 2f
): SingleTitleMotion {
    val p = collapseProgress.coerceIn(0f, 1f)
    val eased = FastOutSlowInEasing.transform(p)
    val titleScale = lerp(1f, CollapsingTitleDefaults.CompactScaleRatio, eased)
    val effectiveFontSp = lerp(
        CollapsingTitleDefaults.LargeFontSize.value,
        CollapsingTitleDefaults.CompactFontSize.value,
        eased
    )
    val subtitleScale = lerp(1f, CollapsingTitleDefaults.CompactSubtitleScale, eased)
    val xDp = lerp(expandedXDp, compactXDp, eased)
    val yDp = lerp(expandedYDp, compactYDp, eased)

    return SingleTitleMotion(
        easedProgress = eased,
        titleScale = titleScale,
        effectiveFontSizeSp = effectiveFontSp,
        subtitleScale = subtitleScale,
        offsetXDp = xDp,
        offsetYDp = yDp,
        alpha = 1f,
        blurDp = 0f
    )
}

/**
 * Pure deterministic math for continuous sink-and-float text relay (used ONLY when text content
 * itself changes, e.g., Month title or Week badge changes on week navigation).
 */
fun computeContinuousRelayMotion(
    progress: Float,
    direction: Int = 1,
    travelDp: Float = 14f
): ContinuousRelayMotion {
    val p = progress.coerceIn(0f, 1f)
    if (p >= 0.999f) {
        return ContinuousRelayMotion(
            outgoingOffsetYDp = travelDp,
            outgoingAlpha = 0f,
            outgoingBlurDp = 0f,
            incomingOffsetYDp = 0f,
            incomingAlpha = 1f,
            incomingBlurDp = 0f
        )
    }
    val dirSign = if (direction < 0) -1f else 1f
    val eased = CollapsingTitleDefaults.ContinuousRelayEasing.transform(p)

    val outOffset = dirSign * travelDp * eased
    val outAlpha = (1f - (p / 0.72f).coerceIn(0f, 1f)).pow(1.05f)

    val settleWave = dirSign * 1.15f * sin(eased * PI).toFloat() * eased
    val inOffset = -dirSign * travelDp * (1f - eased) + settleWave
    val inAlpha = ((p - 0.08f) / 0.68f).coerceIn(0f, 1f).pow(0.95f)

    return ContinuousRelayMotion(
        outgoingOffsetYDp = outOffset,
        outgoingAlpha = outAlpha,
        outgoingBlurDp = 0f,
        incomingOffsetYDp = inOffset,
        incomingAlpha = inAlpha,
        incomingBlurDp = 0f
    )
}

/**
 * Reusable continuous vertical relay text for content changes (e.g. Month / Week changes).
 * When `text` is unchanged during scrolling, renders strictly a single crisp [Text].
 */
@Composable
fun ContinuousRelayText(
    text: String,
    direction: Int,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    color: Color,
    modifier: Modifier = Modifier,
    lineHeight: TextUnit = TextUnit.Unspecified,
    travelDp: Float = 14f,
    maxLines: Int = 1,
    softWrap: Boolean = false
) {
    val density = LocalDensity.current
    var previousText by remember { mutableStateOf<String?>(null) }
    var currentText by remember { mutableStateOf(text) }
    var activeDirection by remember { mutableStateOf(if (direction == 0) 1 else direction) }
    val progress = remember { Animatable(1f) }

    LaunchedEffect(text) {
        if (text != currentText) {
            previousText = currentText
            currentText = text
            activeDirection = if (direction == 0) 1 else direction
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = CollapsingTitleDefaults.RelayDurationMs,
                    easing = FastOutSlowInEasing
                )
            )
            previousText = null
        }
    }

    val motion = computeContinuousRelayMotion(
        progress = progress.value,
        direction = activeDirection,
        travelDp = travelDp
    )

    Box(
        modifier = modifier.clipToBounds(),
        contentAlignment = Alignment.CenterStart
    ) {
        val outgoing = previousText
        if (outgoing != null && motion.outgoingAlpha > 0.01f) {
            Text(
                text = outgoing,
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = fontWeight,
                color = color,
                maxLines = maxLines,
                softWrap = softWrap,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer {
                    translationY = with(density) { motion.outgoingOffsetYDp.dp.toPx() }
                    alpha = motion.outgoingAlpha
                }
            )
        }

        Text(
            text = currentText,
            fontSize = fontSize,
            lineHeight = lineHeight,
            fontWeight = fontWeight,
            color = color,
            maxLines = maxLines,
            softWrap = softWrap,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.graphicsLayer {
                translationY = with(density) { motion.incomingOffsetYDp.dp.toPx() }
                alpha = motion.incomingAlpha
            }
        )
    }
}

/**
 * Derives a single continuous scroll-linked `collapseProgress` [0f..1f] from a [LazyListState].
 */
@Composable
fun rememberLazyListCollapseProgress(
    listState: LazyListState,
    threshold: Dp = CollapsingTitleDefaults.CollapseThreshold
): Float {
    val thresholdPx = with(LocalDensity.current) { threshold.toPx().coerceAtLeast(1f) }
    val progress by remember(listState, thresholdPx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) {
                1f
            } else {
                (listState.firstVisibleItemScrollOffset / thresholdPx).coerceIn(0f, 1f)
            }
        }
    }
    return progress
}

/**
 * Derives a single continuous scroll-linked `collapseProgress` [0f..1f] from a [ScrollState].
 */
@Composable
fun rememberScrollCollapseProgress(
    scrollState: ScrollState,
    threshold: Dp = CollapsingTitleDefaults.CollapseThreshold
): Float {
    val thresholdPx = with(LocalDensity.current) { threshold.toPx().coerceAtLeast(1f) }
    val progress by remember(scrollState, thresholdPx) {
        derivedStateOf {
            (scrollState.value / thresholdPx).coerceIn(0f, 1f)
        }
    }
    return progress
}

/**
 * True Single-Instance One-Shot ("一镜到底") Collapsing Title + Subtitle composable.
 *
 * Guarantees:
 * - Visually and structurally ONE single title [Text] rendered at high-res `40.5sp` (`LargeFontSize`),
 *   smoothly scaled on GPU down to exact `27sp` (`CompactFontSize`) along one continuous spatial path.
 * - Lives in the crisp foreground layer (`zIndex = 2f`) strictly ABOVE the top bar backdrop blur, so
 *   the title moves cleanly OVER the top bar and is NEVER blurred, occluded, or double-rendered.
 * - Custom [Layout] computes exact baseline/spacing between title and subtitle row from the scaled
 *   title height and dynamically constrains width against measured leading/trailing action buttons
 *   so amplified 1.5x titles never overlap actions or clip abruptly.
 */
@Composable
fun UnifiedCollapsingTitle(
    title: String,
    collapseProgress: Float,
    statusBarTop: Dp,
    barHeight: Dp,
    leadingReservedWidth: Dp,
    actionsReservedWidth: Dp,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleChangeDirection: Int = 0,
    idleTakeoverProgress: Float = 0f,
    subtitleLeading: (@Composable RowScope.() -> Unit)? = null,
    subtitleTrailing: (@Composable RowScope.() -> Unit)? = null
) {
    val density = LocalDensity.current
    val hasSubtitleRow = !subtitle.isNullOrBlank() || subtitleLeading != null || subtitleTrailing != null

    val expandedXDp = 14f
    val compactXDp = if (leadingReservedWidth > 0.dp) leadingReservedWidth.value + 6f else 12f
    // Place expanded 40.5sp title cleanly below the compact top action row (statusBarTop + 36dp),
    // eliminating dead top void while leaving crisp clearance above weekday strip & first card.
    val expandedYDp = statusBarTop.value + (barHeight.value - 14f).coerceAtLeast(35f)
    val compactYDp = statusBarTop.value + if (hasSubtitleRow) 2f else 7f

    val motion = computeSingleTitleMotion(
        collapseProgress = collapseProgress,
        expandedXDp = expandedXDp,
        compactXDp = compactXDp,
        expandedYDp = expandedYDp,
        compactYDp = compactYDp
    )

    // Coordinated 10-second idle Hitokoto takeover: blurs & dissolves original title smoothly
    val takeover = if (idleTakeoverProgress > 0.001f) {
        HitokotoMotionMath.computeIdleTakeoverMotion(
            progress = idleTakeoverProgress,
            compactYDp = statusBarTop.value,
            expandedTitleYDp = expandedYDp
        )
    } else null
    val titleAlpha = takeover?.originalTitleAlpha ?: 1f
    val titleBlurPx = with(density) { (takeover?.originalTitleBlurDp ?: 0f).dp.toPx() }

    val titleColor = MiuixTheme.colorScheme.onSurface
    val subtitleColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Layout(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = titleAlpha
                renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && titleBlurPx > 0.4f) {
                    BlurEffect(titleBlurPx, titleBlurPx, TileMode.Decal)
                } else {
                    null
                }
            },
        content = {
            // Child 0: THE SINGLE TITLE INSTANCE (high-res 40.5sp smoothly GPU-scaled down to 27sp)
            ContinuousRelayText(
                text = title,
                direction = titleChangeDirection,
                fontSize = CollapsingTitleDefaults.LargeFontSize,
                lineHeight = 44.sp,
                fontWeight = FontWeight.Bold,
                color = titleColor,
                travelDp = 16f,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = motion.titleScale
                    scaleY = motion.titleScale
                }
            )

            // Child 1: Single unified subtitle + interactive badges row travelling synchronously
            if (hasSubtitleRow) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = motion.subtitleScale
                        scaleY = motion.subtitleScale
                    }
                ) {
                    if (subtitleLeading != null) {
                        subtitleLeading()
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            fontSize = CollapsingTitleDefaults.ExpandedSubtitleFontSize,
                            lineHeight = 16.sp,
                            color = subtitleColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (subtitleTrailing != null) {
                        subtitleTrailing()
                    }
                }
            }
        }
    ) { measurables, constraints ->
        val totalWidthPx = constraints.maxWidth
        val rightEdgeMarginPx = with(density) { 14.dp.roundToPx() }
        val actionGapPx = with(density) { 6.dp.roundToPx() }
        val actionsWidthPx = with(density) { actionsReservedWidth.roundToPx() }

        val xPx = with(density) { motion.offsetXDp.dp.roundToPx() }
        val yPx = with(density) { motion.offsetYDp.dp.roundToPx() }

        // Available visual width smoothly interpolates from full-width (expanded) to bar-left-slot (collapsed)
        val expandedVisualMaxPx = (totalWidthPx - xPx - rightEdgeMarginPx).coerceAtLeast(80)
        val compactVisualMaxPx = (totalWidthPx - xPx - actionsWidthPx - actionGapPx).coerceAtLeast(80)
        val currentVisualMaxPx = lerp(
            expandedVisualMaxPx.toFloat(),
            compactVisualMaxPx.toFloat(),
            motion.easedProgress
        ).roundToInt().coerceAtLeast(80)

        // Convert visual width budget back to unscaled measurement width so GPU scale never clips early
        val titleUnscaledMaxPx = (currentVisualMaxPx / motion.titleScale.coerceAtLeast(0.5f))
            .roundToInt()
            .coerceAtLeast(80)
        val titlePlaceable = measurables[0].measure(
            Constraints(
                minWidth = 0,
                maxWidth = titleUnscaledMaxPx,
                minHeight = 0,
                maxHeight = Constraints.Infinity
            )
        )

        val subtitlePlaceable = measurables.getOrNull(1)?.let { subMeasurable ->
            val subUnscaledMaxPx = (currentVisualMaxPx / motion.subtitleScale.coerceAtLeast(0.5f))
                .roundToInt()
                .coerceAtLeast(80)
            subMeasurable.measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = subUnscaledMaxPx,
                    minHeight = 0,
                    maxHeight = Constraints.Infinity
                )
            )
        }

        val scaledTitleHeightPx = (titlePlaceable.height * motion.titleScale).roundToInt()
        val subtitleGapPx = with(density) { lerp(2f, 0.5f, motion.easedProgress).dp.roundToPx() }
        val scaledSubtitleHeightPx = subtitlePlaceable?.let {
            (it.height * motion.subtitleScale).roundToInt()
        } ?: 0

        val layoutHeight = (yPx + scaledTitleHeightPx + subtitleGapPx + scaledSubtitleHeightPx + with(density) { 4.dp.roundToPx() })
            .coerceAtLeast(1)

        layout(width = totalWidthPx, height = layoutHeight) {
            titlePlaceable.placeRelative(x = xPx, y = yPx)
            subtitlePlaceable?.placeRelative(
                x = xPx,
                y = yPx + scaledTitleHeightPx + subtitleGapPx
            )
        }
    }
}

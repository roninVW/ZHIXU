package com.zhixu.app.feature.hitokoto

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.zhixu.app.data.hitokoto.HitokotoQuote
import com.zhixu.app.data.hitokoto.HitokotoSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max
import kotlin.math.roundToInt

private data class PositionedGlyph(
    val layout: TextLayoutResult,
    val baseX: Float,
    val baseY: Float,
    val profileIndex: Int
)

private class BlurEffectCache(
    var lastQuantizedDp: Float = -1f,
    var effect: BlurEffect? = null
)

private data class CachedHitokotoDrawPlan(
    val glyphs: List<PositionedGlyph>,
    val totalHeightPx: Int,
    val tokenCount: Int
)

/**
 * High-performance Dynamic Hitokoto (一言) Foreground Overlay integrated into [ProgressivePageScaffold].
 *
 * Performance & behavioral guarantees:
 * 1. **Zero per-frame Compose recompositions**: Continuous per-character floating reads the single
 *    shared `floatTimeSec` clock strictly inside [Modifier.drawBehind], and water-surface exit/enter
 *    reads `surfaceProgress.value` strictly inside [Modifier.graphicsLayer].
 * 2. **Independent randomized character floating**: Each glyph has its own stable-per-quote
 *    [CharacterMotionProfile] (direction, amplitude, duration, delay, speed, trajectory, easing).
 *    Paused completely when offscreen, backgrounded, transitioning, or toggled off.
 * 3. **Strict two-phase switching**: Driven solely by [HitokotoUiState.phase] & [HitokotoUiState.transitionToken]
 *    (`Visible -> Exiting -> Loading -> Entering -> Visible`). Page switches, recompositions, and
 *    compact↔expanded transitions NEVER trigger duplicate enter/exit animations.
 * 4. **Always-visible author & semantic multi-line wrapping**: Both compact (top small) and expanded
 *    (centered idle takeover) modes wrap long sentences at natural Chinese punctuation and always
 *    display readable author attribution.
 */
@Composable
fun DynamicHitokotoOverlay(
    uiState: HitokotoUiState,
    isActivePage: Boolean,
    isAppForeground: Boolean,
    idleTakeoverProgress: Float,
    statusBarTop: Dp,
    expandedTitleYDp: Float,
    maxExpandedLines: Int = 4,
    onRequestNextQuote: () -> Unit,
    onExitAnimationCompleted: (Long) -> Unit,
    onEnterAnimationCompleted: (Long) -> Unit,
    onCompactHeightMeasuredDp: (Dp) -> Unit = {},
    onExpandedHeightMeasuredDp: (Dp) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings = uiState.settings
    val quote = uiState.currentQuote
    if (!settings.enabled || quote == null) return

    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val compactYDp = statusBarTop.value + 2f
    val animatedExpandedTopY by animateDpAsState(
        targetValue = expandedTitleYDp.dp,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "HitokotoExpandedTopY"
    )

    // Single authoritative surface Animatable (0f = submerged/invisible, 1f = settled clear)
    val surfaceProgress = remember {
        Animatable(if (uiState.phase == HitokotoTransitionPhase.Visible) 1f else 0f)
    }

    // Plain non-snapshot cache so graphicsLayer never writes snapshot state during draw
    val compactBlurCache = remember { BlurEffectCache() }
    val expandedBlurCache = remember { BlurEffectCache() }

    // SINGLE transition driver strictly keyed on (phase, transitionToken, isActivePage) — NEVER on quote.text!
    LaunchedEffect(uiState.phase, uiState.transitionToken, isActivePage) {
        when (uiState.phase) {
            HitokotoTransitionPhase.Visible -> {
                surfaceProgress.snapTo(1f)
            }

            HitokotoTransitionPhase.Loading -> {
                surfaceProgress.snapTo(0f)
            }

            HitokotoTransitionPhase.Exiting -> {
                if (isActivePage) {
                    surfaceProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = if (settings.effectiveWaterTransition) 220 else 150,
                            easing = HitokotoMotionMath.SinkEasing
                        )
                    )
                    onExitAnimationCompleted(uiState.transitionToken)
                } else {
                    surfaceProgress.snapTo(0f)
                }
            }

            HitokotoTransitionPhase.Entering -> {
                if (isActivePage) {
                    surfaceProgress.snapTo(0f)
                    surfaceProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = if (settings.effectiveWaterTransition) 380 else 220,
                            easing = HitokotoMotionMath.EmergeEasing
                        )
                    )
                    onEnterAnimationCompleted(uiState.transitionToken)
                } else {
                    surfaceProgress.snapTo(1f)
                }
            }
        }
    }

    val quoteSeed = remember(uiState.quoteVersion, quote.id, quote.text) {
        var h = 1125899906842597L
        h = h * 31L + uiState.quoteVersion.toLong()
        h = h * 31L + quote.id.hashCode().toLong()
        h = h * 31L + quote.text.hashCode().toLong()
        h
    }
    val attributionText = remember(quote.from, quote.fromWho, uiState.statusHint) {
        val base = quote.formatDisplayAttribution()
        val hint = uiState.statusHint
        if (hint.isNullOrBlank()) base else "$base · $hint"
    }

    val shouldAnimateFloat = settings.effectiveFloating &&
        isActivePage &&
        isAppForeground &&
        uiState.phase == HitokotoTransitionPhase.Visible

    val compactColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val expandedColor = MiuixTheme.colorScheme.onSurface
    val attributionColor = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.86f)

    // Smooth GPU cross-morph weights between Compact and Expanded (zero sudden reflow jump!)
    val compactMorphAlpha = (1f - (idleTakeoverProgress / 0.42f).coerceIn(0f, 1f))
    val expandedMorphAlpha = ((idleTakeoverProgress - 0.34f) / 0.66f).coerceIn(0f, 1f)
    val showCompactLayer = compactMorphAlpha > 0.01f
    val showExpandedLayer = expandedMorphAlpha > 0.01f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(120f) }
        val maxWidthInt = maxWidthPx.roundToInt()

        // 1. Compact (小号) Layer — semantic 1..3 line wrap + ALWAYS visible author
        if (showCompactLayer) {
            val compactLines = remember(quote.text, maxWidthInt) {
                HitokotoTextSegmenter.breakIntoLines(
                    text = quote.text,
                    maxWidthPx = maxWidthPx,
                    measureTextWidthPx = { sample ->
                        textMeasurer.measure(
                            text = sample,
                            style = HitokotoTypography.CompactStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    }
                )
            }
            val compactPages = remember(compactLines) {
                HitokotoTextSegmenter.paginateLines(compactLines, maxLinesPerPage = 3)
            }
            var compactPageIdx by remember(uiState.quoteVersion, compactPages) { mutableIntStateOf(0) }
            val compactPageAlpha = remember { Animatable(1f) }

            // Paginate only for extraordinarily long quotes (> 3 compact lines) without touching state machine
            LaunchedEffect(uiState.quoteVersion, compactPages, isActivePage, isAppForeground, uiState.phase) {
                compactPageAlpha.snapTo(1f)
                if (!isActivePage || !isAppForeground || uiState.phase != HitokotoTransitionPhase.Visible || compactPages.size <= 1) {
                    return@LaunchedEffect
                }
                while (isActive) {
                    val curLines = compactPages.getOrElse(compactPageIdx) { compactPages.first() }
                    delay(HitokotoTextSegmenter.dwellDurationMs(curLines.joinToString("")))
                    compactPageAlpha.animateTo(0f, tween(180))
                    compactPageIdx = (compactPageIdx + 1) % compactPages.size
                    compactPageAlpha.animateTo(1f, tween(260))
                }
            }

            val activeCompactLines = compactPages.getOrElse(compactPageIdx) { compactLines }
            val compactDriftY = with(density) { (idleTakeoverProgress * 18f).dp.toPx() }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset {
                        IntOffset(0, with(density) { compactYDp.dp.roundToPx() })
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = uiState.phase == HitokotoTransitionPhase.Visible,
                        onClick = onRequestNextQuote
                    )
                    .onSizeChanged { sz ->
                        if (sz.height > 0 && idleTakeoverProgress < 0.05f) {
                            onCompactHeightMeasuredDp(with(density) { sz.height.toDp() } + 2.dp)
                        }
                    }
                    .graphicsLayer {
                        val water = HitokotoMotionMath.computeWaterSurfaceMotion(
                            progress = surfaceProgress.value,
                            waterEffectEnabled = settings.effectiveWaterTransition,
                            travelDp = 9f,
                            maxBlurDp = 6.5f
                        )
                        translationY = with(density) { water.offsetYDp.dp.toPx() } + compactDriftY
                        alpha = water.alpha * compactMorphAlpha * compactPageAlpha.value
                        val qBlur = HitokotoMotionMath.quantizeBlurDp(water.blurDp, 0.5f)
                        renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && qBlur >= 0.5f) {
                            if (qBlur != compactBlurCache.lastQuantizedDp) {
                                val px = with(density) { qBlur.dp.toPx() }
                                compactBlurCache.effect = BlurEffect(px, px, TileMode.Decal)
                                compactBlurCache.lastQuantizedDp = qBlur
                            }
                            compactBlurCache.effect
                        } else {
                            null
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                FloatingHitokotoTextCanvas(
                    lines = activeCompactLines,
                    quoteSeed = quoteSeed,
                    style = HitokotoTypography.CompactStyle,
                    color = compactColor,
                    maxWidthPx = maxWidthPx,
                    centered = false,
                    floatingActive = shouldAnimateFloat && !showExpandedLayer,
                    amplitudeScale = 0.85f
                )

                Text(
                    text = attributionText,
                    style = HitokotoTypography.CompactAttributionStyle,
                    color = attributionColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Pre-compute expanded line layout whenever quote/width changes so ProgressivePageScaffold
        // already knows the exact expanded block height BEFORE the first frame of idle takeover!
        val expandedStyle = remember(quote.text.length, maxExpandedLines) {
            if (quote.text.length >= 24 || maxExpandedLines <= 3) {
                HitokotoTypography.ExpandedLongStyle
            } else {
                HitokotoTypography.ExpandedStyle
            }
        }
        val expandedLines = remember(quote.text, maxWidthInt, expandedStyle) {
            HitokotoTextSegmenter.breakIntoLines(
                text = quote.text,
                maxWidthPx = maxWidthPx,
                measureTextWidthPx = { sample ->
                    textMeasurer.measure(
                        text = sample,
                        style = expandedStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                }
            )
        }
        val expandedPages = remember(expandedLines, maxExpandedLines) {
            HitokotoTextSegmenter.paginateLines(expandedLines, maxLinesPerPage = maxExpandedLines.coerceIn(2, 4))
        }
        var expandedPageIdx by remember(uiState.quoteVersion, expandedPages) { mutableIntStateOf(0) }
        val activeExpandedLines = expandedPages.getOrElse(expandedPageIdx) { expandedLines }
        val estimatedExpandedHeightDp = remember(activeExpandedLines.size, expandedStyle) {
            val lineCount = activeExpandedLines.size.coerceAtLeast(1)
            val linesDp = lineCount * expandedStyle.lineHeight.value + 5f
            val attrDp = HitokotoTypography.AttributionStyle.lineHeight.value + 5f
            (linesDp + attrDp).dp
        }
        LaunchedEffect(estimatedExpandedHeightDp, isActivePage) {
            if (isActivePage) {
                onExpandedHeightMeasuredDp(estimatedExpandedHeightDp)
            }
        }

        // 2. Expanded (大号) Layer — dynamically centered inside the reclaimed showcase area + always-visible centered author
        if (showExpandedLayer) {
            val expandedPageAlpha = remember { Animatable(1f) }

            LaunchedEffect(uiState.quoteVersion, expandedPages, isActivePage, isAppForeground, uiState.phase) {
                expandedPageAlpha.snapTo(1f)
                if (!isActivePage || !isAppForeground || uiState.phase != HitokotoTransitionPhase.Visible || expandedPages.size <= 1) {
                    return@LaunchedEffect
                }
                while (isActive) {
                    val curLines = expandedPages.getOrElse(expandedPageIdx) { expandedPages.first() }
                    delay(HitokotoTextSegmenter.dwellDurationMs(curLines.joinToString("")))
                    expandedPageAlpha.animateTo(0f, tween(200))
                    expandedPageIdx = (expandedPageIdx + 1) % expandedPages.size
                    expandedPageAlpha.animateTo(1f, tween(280))
                }
            }

            val expandedSlideOffsetPx = with(density) { ((1f - expandedMorphAlpha) * -8f).dp.toPx() }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset {
                        IntOffset(0, with(density) { animatedExpandedTopY.roundToPx() })
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = uiState.phase == HitokotoTransitionPhase.Visible,
                        onClick = onRequestNextQuote
                    )
                    .onSizeChanged { sz ->
                        if (sz.height > 0 && isActivePage) {
                            onExpandedHeightMeasuredDp(with(density) { sz.height.toDp() })
                        }
                    }
                    .graphicsLayer {
                        val water = HitokotoMotionMath.computeWaterSurfaceMotion(
                            progress = surfaceProgress.value,
                            waterEffectEnabled = settings.effectiveWaterTransition,
                            travelDp = 13f,
                            maxBlurDp = 8.5f
                        )
                        translationY = with(density) { water.offsetYDp.dp.toPx() } + expandedSlideOffsetPx
                        alpha = water.alpha * expandedMorphAlpha * expandedPageAlpha.value
                        val qBlur = HitokotoMotionMath.quantizeBlurDp(water.blurDp, 0.5f)
                        renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && qBlur >= 0.5f) {
                            if (qBlur != expandedBlurCache.lastQuantizedDp) {
                                val px = with(density) { qBlur.dp.toPx() }
                                expandedBlurCache.effect = BlurEffect(px, px, TileMode.Decal)
                                expandedBlurCache.lastQuantizedDp = qBlur
                            }
                            expandedBlurCache.effect
                        } else {
                            null
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                FloatingHitokotoTextCanvas(
                    lines = activeExpandedLines,
                    quoteSeed = quoteSeed,
                    style = expandedStyle,
                    color = expandedColor,
                    maxWidthPx = maxWidthPx,
                    centered = true,
                    floatingActive = shouldAnimateFloat,
                    amplitudeScale = 1.25f
                )

                Text(
                    text = attributionText,
                    style = HitokotoTypography.AttributionStyle,
                    color = attributionColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * Isolated leaf Composable drawing pre-measured glyph [TextLayoutResult]s on a single Canvas pass.
 *
 * Performance invariant:
 * - `floatTimeSec` is NEVER read during composition — ONLY inside [Modifier.drawBehind].
 * - Zero per-character Composable nodes, zero FlowRow layout passes, zero heap allocations per frame.
 * - When [floatingActive] is false, the frame clock coroutine does not run (0 CPU / 0 GPU cost) and
 *   every glyph sits rock-steady at its exact baseline.
 */
@Composable
private fun FloatingHitokotoTextCanvas(
    lines: List<String>,
    quoteSeed: Long,
    style: TextStyle,
    color: Color,
    maxWidthPx: Float,
    centered: Boolean,
    floatingActive: Boolean,
    amplitudeScale: Float
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val drawPlan = remember(lines, style, maxWidthPx.roundToInt(), centered) {
        val glyphs = mutableListOf<PositionedGlyph>()
        val lineHeightPx = with(density) { style.lineHeight.toPx() }.coerceAtLeast(14f)
        val verticalPadPx = with(density) { 2.5.dp.toPx() }
        var cursorY = verticalPadPx
        var globalIdx = 0

        for (line in lines) {
            val tokens = HitokotoTextSegmenter.tokenizePreservingWordsAndNumbers(line)
            if (tokens.isEmpty()) continue
            val measured = tokens.map { tok ->
                textMeasurer.measure(
                    text = tok,
                    style = style,
                    maxLines = 1,
                    softWrap = false
                )
            }
            val lineWidthPx = measured.sumOf { it.size.width }.toFloat()
            val startX = if (centered) {
                ((maxWidthPx - lineWidthPx) * 0.5f).coerceAtLeast(0f)
            } else {
                0f
            }

            var cursorX = startX
            var maxRowH = lineHeightPx
            for (layout in measured) {
                glyphs.add(
                    PositionedGlyph(
                        layout = layout,
                        baseX = cursorX,
                        baseY = cursorY,
                        profileIndex = globalIdx++
                    )
                )
                cursorX += layout.size.width
                if (layout.size.height > maxRowH) maxRowH = layout.size.height.toFloat()
            }
            cursorY += max(lineHeightPx, maxRowH)
        }

        val totalHeight = (cursorY + verticalPadPx).roundToInt().coerceAtLeast(1)
        CachedHitokotoDrawPlan(
            glyphs = glyphs,
            totalHeightPx = totalHeight,
            tokenCount = globalIdx
        )
    }

    // Per-quote randomized character motion profiles: stable across recompositions, regenerated per new quote
    val profiles = remember(quoteSeed, drawPlan.tokenCount) {
        HitokotoMotionMath.generateCharacterProfiles(quoteSeed, drawPlan.tokenCount)
    }

    // Shared frame clock state read STRICTLY inside drawBehind (ZERO recompositions per frame!)
    val floatTimeState = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(floatingActive) {
        if (!floatingActive) {
            floatTimeState.floatValue = 0f
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dtSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    floatTimeState.floatValue = (floatTimeState.floatValue + dtSec) % 3_600f
                }
                lastNanos = frameNanos
            }
        }
    }

    val heightDp = with(density) { drawPlan.totalHeightPx.toDp() }
    val pxPerDp = density.density

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .drawBehind {
                val t = if (floatingActive) floatTimeState.floatValue else 0f
                val glyphs = drawPlan.glyphs
                for (i in glyphs.indices) {
                    val g = glyphs[i]
                    if (floatingActive && g.profileIndex < profiles.size) {
                        val p = profiles[g.profileIndex]
                        val dxPx = HitokotoMotionMath.evaluateFloatXDp(p, t, amplitudeScale) * pxPerDp
                        val dyPx = HitokotoMotionMath.evaluateFloatYDp(p, t, amplitudeScale) * pxPerDp
                        drawText(
                            textLayoutResult = g.layout,
                            color = color,
                            topLeft = Offset(g.baseX + dxPx, g.baseY + dyPx)
                        )
                    } else {
                        drawText(
                            textLayoutResult = g.layout,
                            color = color,
                            topLeft = Offset(g.baseX, g.baseY)
                        )
                    }
                }
            }
    )
}

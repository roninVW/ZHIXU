package com.zhixu.app.feature.hitokoto

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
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
import kotlin.math.pow
import kotlin.math.roundToInt

private data class PositionedLine(
    val layout: TextLayoutResult,
    val baseX: Float,
    val baseY: Float
)

private data class PositionedGlyph(
    val layout: TextLayoutResult,
    val baseX: Float,
    val baseY: Float,
    val widthDp: Dp,
    val heightDp: Dp,
    val centerX: Float,
    val centerY: Float,
    val profileIndex: Int
)

private class FloatPhaseHolder(
    var lastPhaseRad: Float = 0f
)

private class BlurEffectCache(
    var lastQuantizedDp: Float = -1f,
    var effect: BlurEffect? = null
) {
    fun clear() {
        lastQuantizedDp = -1f
        effect = null
    }
}

private data class CachedHitokotoLinePlan(
    val lines: List<PositionedLine>,
    val totalHeightPx: Int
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

    val context = LocalContext.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 0)

    // Ensure the bundled Noto Serif SC OTF typeface is loaded on IO and triggers fresh measurement once ready
    val activeFontFamily by HitokotoTypography.activeFontFamily.collectAsState()
    LaunchedEffect(context) {
        HitokotoTypography.ensureLoaded(context)
    }
    val compactStyle = remember(activeFontFamily) {
        HitokotoTypography.compactStyle(activeFontFamily)
    }
    val compactAttributionStyle = remember(activeFontFamily) {
        HitokotoTypography.compactAttributionStyle(activeFontFamily)
    }
    val attributionStyle = remember(activeFontFamily) {
        HitokotoTypography.attributionStyle(activeFontFamily)
    }

    // Respect Android system animator duration scale (when 0f, degrade gracefully to brief fade)
    val systemAnimationsEnabled = remember(context, uiState.transitionToken, isActivePage) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    val useShatterMode = systemAnimationsEnabled && settings.effectiveShatterTransition
    val useWaterMode = systemAnimationsEnabled && settings.effectiveWaterTransition && !useShatterMode
    val isShatterTransitionActive = useShatterMode &&
        (uiState.phase == HitokotoTransitionPhase.Exiting || uiState.phase == HitokotoTransitionPhase.Entering)
    val isShatterExiting = uiState.phase == HitokotoTransitionPhase.Exiting

    val compactYDp = statusBarTop.value + 2f
    val animatedExpandedTopY by animateDpAsState(
        targetValue = expandedTitleYDp.dp,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "HitokotoExpandedTopY"
    )

    // Single authoritative surface Animatable (0f = submerged/dissolved, 1f = settled clear)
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
                    val exitDurationMs = when {
                        useShatterMode -> HitokotoMotionMath.SHATTER_EXIT_DURATION_MS
                        useWaterMode -> 220
                        else -> 150
                    }
                    val exitEasing = when {
                        useShatterMode -> LinearEasing
                        useWaterMode -> HitokotoMotionMath.SinkEasing
                        else -> LinearEasing
                    }
                    surfaceProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = exitDurationMs,
                            easing = exitEasing
                        )
                    )
                    onExitAnimationCompleted(uiState.transitionToken)
                } else {
                    surfaceProgress.snapTo(0f)
                }
            }

            HitokotoTransitionPhase.Entering -> {
                if (isActivePage) {
                    val enterDurationMs = when {
                        useShatterMode -> HitokotoMotionMath.SHATTER_ENTER_DURATION_MS
                        useWaterMode -> 380
                        else -> 180
                    }
                    val enterEasing = when {
                        useShatterMode -> LinearEasing
                        useWaterMode -> HitokotoMotionMath.EmergeEasing
                        else -> FastOutSlowInEasing
                    }
                    surfaceProgress.snapTo(0f)
                    surfaceProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(
                            durationMillis = enterDurationMs,
                            easing = enterEasing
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

    // Explicit mutual-exclusion stage control:
    // Reassembling (`Entering`) -> Settling (`Visible`, brief natural buffer) -> Floating (`Visible`, continuous).
    // Floating NEVER runs during Exiting, Loading, Reassembling, offscreen, backgrounded, or animation scale == 0.
    val isVisibleAndForeground = isActivePage && isAppForeground
    val floatingEligible = settings.effectiveFloating && systemAnimationsEnabled && isVisibleAndForeground
    var settleCompleted by remember(uiState.transitionToken, uiState.quoteVersion) {
        mutableStateOf(false)
    }
    LaunchedEffect(uiState.phase, uiState.transitionToken, uiState.quoteVersion, floatingEligible) {
        if (uiState.phase == HitokotoTransitionPhase.Visible && floatingEligible) {
            settleCompleted = false
            delay(HitokotoMotionMath.FLOAT_SETTLE_DELAY_MS)
            settleCompleted = true
        } else {
            settleCompleted = false
        }
    }

    val textAnimStage = HitokotoMotionMath.resolveTextAnimStage(
        phase = uiState.phase,
        floatingEnabled = settings.effectiveFloating,
        systemAnimationsEnabled = systemAnimationsEnabled,
        isVisibleAndForeground = isVisibleAndForeground,
        settleCompleted = settleCompleted
    )

    // Compose-native continuous floating clock mounted ONLY during HitokotoTextAnimStage.Floating.
    // Drives per-character integer-harmonic floating across a 60s master revolution (`0 -> 2π`)
    // so every character maintains its own period, amplitude, and phase with exact C-infinity
    // continuity at loop boundaries. Read ONLY inside graphicsLayer/drawBehind -> 0 recompositions/frame.
    val activeFloatPhaseState: State<Float>? = if (textAnimStage == HitokotoTextAnimStage.Floating) {
        val infiniteTransition = rememberInfiniteTransition(label = "HitokotoContinuousFloat")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = HitokotoMotionMath.TWO_PI_RAD,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = HitokotoMotionMath.FLOAT_MASTER_CYCLE_MS,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "HitokotoFloatMasterPhaseRad"
        )
    } else {
        null
    }

    val floatEnvelope = remember { Animatable(0f) }
    val lastPhaseHolder = remember { FloatPhaseHolder() }

    LaunchedEffect(textAnimStage, systemAnimationsEnabled) {
        when (textAnimStage) {
            HitokotoTextAnimStage.Floating -> {
                floatEnvelope.snapTo(0f)
                floatEnvelope.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = HitokotoMotionMath.FLOAT_RAMP_IN_MS,
                        easing = HitokotoMotionMath.FloatRampEasing
                    )
                )
            }

            HitokotoTextAnimStage.Exiting,
            HitokotoTextAnimStage.Idle -> {
                if (floatEnvelope.value > 0.005f && systemAnimationsEnabled) {
                    floatEnvelope.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = 90, easing = FastOutSlowInEasing)
                    )
                } else {
                    floatEnvelope.snapTo(0f)
                }
            }

            HitokotoTextAnimStage.Loading,
            HitokotoTextAnimStage.Reassembling,
            HitokotoTextAnimStage.Settling -> {
                lastPhaseHolder.lastPhaseRad = 0f
                floatEnvelope.snapTo(0f)
            }
        }
    }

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
            val compactLines = remember(quote.text, maxWidthInt, compactStyle) {
                HitokotoTextSegmenter.breakIntoLines(
                    text = quote.text,
                    maxWidthPx = maxWidthPx,
                    measureTextWidthPx = { sample ->
                        textMeasurer.measure(
                            text = sample,
                            style = compactStyle,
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
                        clip = false
                        if (useShatterMode) {
                            translationY = compactDriftY
                            val phaseAlpha = if (uiState.phase == HitokotoTransitionPhase.Loading) 0f else 1f
                            alpha = phaseAlpha * compactMorphAlpha * compactPageAlpha.value
                            compactBlurCache.clear()
                            renderEffect = null
                        } else {
                            val water = HitokotoMotionMath.computeWaterSurfaceMotion(
                                progress = surfaceProgress.value,
                                waterEffectEnabled = useWaterMode,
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
                                compactBlurCache.clear()
                                null
                            }
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                FloatingHitokotoTextCanvas(
                    lines = activeCompactLines,
                    quoteSeed = quoteSeed,
                    style = compactStyle,
                    color = compactColor,
                    maxWidthPx = maxWidthPx,
                    centered = false,
                    perCharFloatingEnabled = settings.effectiveFloating && systemAnimationsEnabled && !showExpandedLayer,
                    floatPhaseProvider = {
                        if (textAnimStage == HitokotoTextAnimStage.Floating && activeFloatPhaseState != null) {
                            val phase = activeFloatPhaseState.value
                            lastPhaseHolder.lastPhaseRad = phase
                            phase
                        } else {
                            lastPhaseHolder.lastPhaseRad
                        }
                    },
                    floatEnvelopeProvider = {
                        when {
                            showExpandedLayer -> 0f
                            textAnimStage == HitokotoTextAnimStage.Floating ||
                                textAnimStage == HitokotoTextAnimStage.Exiting ||
                                textAnimStage == HitokotoTextAnimStage.Idle -> floatEnvelope.value
                            else -> 0f
                        }
                    },
                    floatAmplitudeScale = 0.90f,
                    shatterActive = isShatterTransitionActive,
                    isShatterExiting = isShatterExiting,
                    shatterTransitionToken = uiState.transitionToken,
                    shatterProgressProvider = {
                        if (isShatterExiting) {
                            (1f - surfaceProgress.value).coerceIn(0f, 1f)
                        } else {
                            surfaceProgress.value.coerceIn(0f, 1f)
                        }
                    },
                    shatterDistanceScale = 0.78f,
                    shatterMaxBlurDp = 6.0f
                )

                Text(
                    text = attributionText,
                    style = compactAttributionStyle,
                    fontFamily = activeFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    color = attributionColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        if (useShatterMode) {
                            val sp = surfaceProgress.value.coerceIn(0f, 1f)
                            alpha = when (uiState.phase) {
                                HitokotoTransitionPhase.Visible -> 1f
                                HitokotoTransitionPhase.Loading -> 0f
                                HitokotoTransitionPhase.Exiting -> sp.pow(1.45f)
                                HitokotoTransitionPhase.Entering -> sp.pow(0.95f)
                            }
                            translationY = when (uiState.phase) {
                                HitokotoTransitionPhase.Exiting -> with(density) { ((1f - sp) * 6f).dp.toPx() }
                                HitokotoTransitionPhase.Entering -> with(density) { ((1f - sp) * 4f).dp.toPx() }
                                else -> 0f
                            }
                        } else {
                            alpha = 1f
                            translationY = 0f
                        }
                    }
                )
            }
        }

        // Pre-compute expanded line layout whenever quote/width/font changes so ProgressivePageScaffold
        // already knows the exact expanded block height BEFORE the first frame of idle takeover!
        val expandedStyle = remember(quote.text.length, maxExpandedLines, activeFontFamily) {
            if (quote.text.length >= 24 || maxExpandedLines <= 3) {
                HitokotoTypography.expandedLongStyle(activeFontFamily)
            } else {
                HitokotoTypography.expandedStyle(activeFontFamily)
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
                        clip = false
                        if (useShatterMode) {
                            translationY = expandedSlideOffsetPx
                            val phaseAlpha = if (uiState.phase == HitokotoTransitionPhase.Loading) 0f else 1f
                            alpha = phaseAlpha * expandedMorphAlpha * expandedPageAlpha.value
                            expandedBlurCache.clear()
                            renderEffect = null
                        } else {
                            val water = HitokotoMotionMath.computeWaterSurfaceMotion(
                                progress = surfaceProgress.value,
                                waterEffectEnabled = useWaterMode,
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
                                expandedBlurCache.clear()
                                null
                            }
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
                    perCharFloatingEnabled = settings.effectiveFloating && systemAnimationsEnabled,
                    floatPhaseProvider = {
                        if (textAnimStage == HitokotoTextAnimStage.Floating && activeFloatPhaseState != null) {
                            val phase = activeFloatPhaseState.value
                            lastPhaseHolder.lastPhaseRad = phase
                            phase
                        } else {
                            lastPhaseHolder.lastPhaseRad
                        }
                    },
                    floatEnvelopeProvider = {
                        when (textAnimStage) {
                            HitokotoTextAnimStage.Floating,
                            HitokotoTextAnimStage.Exiting,
                            HitokotoTextAnimStage.Idle -> floatEnvelope.value
                            else -> 0f
                        }
                    },
                    floatAmplitudeScale = 1.25f,
                    shatterActive = isShatterTransitionActive,
                    isShatterExiting = isShatterExiting,
                    shatterTransitionToken = uiState.transitionToken,
                    shatterProgressProvider = {
                        if (isShatterExiting) {
                            (1f - surfaceProgress.value).coerceIn(0f, 1f)
                        } else {
                            surfaceProgress.value.coerceIn(0f, 1f)
                        }
                    },
                    shatterDistanceScale = 1.0f,
                    shatterMaxBlurDp = 7.5f
                )

                Text(
                    text = attributionText,
                    style = attributionStyle,
                    fontFamily = activeFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    color = attributionColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            if (useShatterMode) {
                                val sp = surfaceProgress.value.coerceIn(0f, 1f)
                                alpha = when (uiState.phase) {
                                    HitokotoTransitionPhase.Visible -> 1f
                                    HitokotoTransitionPhase.Loading -> 0f
                                    HitokotoTransitionPhase.Exiting -> sp.pow(1.45f)
                                    HitokotoTransitionPhase.Entering -> sp.pow(0.95f)
                                }
                                translationY = when (uiState.phase) {
                                    HitokotoTransitionPhase.Exiting -> with(density) { ((1f - sp) * 8f).dp.toPx() }
                                    HitokotoTransitionPhase.Entering -> with(density) { ((1f - sp) * 5f).dp.toPx() }
                                    else -> 0f
                                }
                            } else {
                                alpha = 1f
                                translationY = 0f
                            }
                        }
                )
            }
        }
    }
}

/**
 * Isolated leaf Composable rendering settled Hitokoto lines with GPU-translated independent
 * per-character continuous floating and per-character 「击散重组」 transitions.
 *
 * Performance & smoothness guarantees:
 * - Each floating character renders its pre-measured glyph ONCE onto its own RenderNode display
 *   list and translates strictly in GPU [Modifier.graphicsLayer] using its own [CharacterMotionProfile]
 *   (sub-pixel smooth at 60/90/120Hz, zero Skia integer glyph-hinting staircase jitter, zero
 *   per-frame Canvas redraws, zero Compose recompositions, zero allocations).
 * - Shatter per-character 3-bucket blur layers exist ONLY during active transitions and release
 *   blur caches immediately once settled.
 */
@Composable
private fun FloatingHitokotoTextCanvas(
    lines: List<String>,
    quoteSeed: Long,
    style: TextStyle,
    color: Color,
    maxWidthPx: Float,
    centered: Boolean,
    perCharFloatingEnabled: Boolean,
    floatPhaseProvider: () -> Float,
    floatEnvelopeProvider: () -> Float,
    floatAmplitudeScale: Float = 1f,
    shatterActive: Boolean = false,
    isShatterExiting: Boolean = false,
    shatterTransitionToken: Long = 0L,
    shatterProgressProvider: () -> Float = { 1f },
    shatterDistanceScale: Float = 1f,
    shatterMaxBlurDp: Float = 7.5f
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 0)

    val linePlan = remember(lines, style, maxWidthPx.roundToInt(), centered) {
        val positionedLines = ArrayList<PositionedLine>(lines.size)
        val lineHeightPx = with(density) { style.lineHeight.toPx() }.coerceAtLeast(14f)
        val verticalPadPx = with(density) { 2.5.dp.toPx() }
        var cursorY = verticalPadPx

        for (line in lines) {
            if (line.isEmpty()) continue
            val lineLayout = textMeasurer.measure(
                text = line,
                style = style,
                maxLines = 1,
                softWrap = false
            )
            val lineWidthPx = lineLayout.size.width.toFloat()
            val startX = if (centered) {
                ((maxWidthPx - lineWidthPx) * 0.5f).coerceAtLeast(0f)
            } else {
                0f
            }
            positionedLines.add(
                PositionedLine(
                    layout = lineLayout,
                    baseX = startX,
                    baseY = cursorY
                )
            )
            cursorY += max(lineHeightPx, lineLayout.size.height.toFloat())
        }

        val totalHeight = (cursorY + verticalPadPx).roundToInt().coerceAtLeast(1)
        CachedHitokotoLinePlan(
            lines = positionedLines,
            totalHeightPx = totalHeight
        )
    }

    // Character-level draw plan (every CJK char, Latin letter, digit, and punctuation as an independent unit),
    // shared between shatter reassembly and independent per-character GPU floating so positions match 1:1.
    val needsGlyphPlan = shatterActive || perCharFloatingEnabled
    val glyphPlan = remember(lines, style, maxWidthPx.roundToInt(), centered, needsGlyphPlan) {
        if (!needsGlyphPlan) {
            null
        } else {
            val glyphs = mutableListOf<PositionedGlyph>()
            val lineHeightPx = with(density) { style.lineHeight.toPx() }.coerceAtLeast(14f)
            val verticalPadPx = with(density) { 2.5.dp.toPx() }
            var cursorY = verticalPadPx
            var globalIdx = 0

            for (line in lines) {
                if (line.isEmpty()) continue
                val lineLayout = textMeasurer.measure(
                    text = line,
                    style = style,
                    maxLines = 1,
                    softWrap = false
                )
                val lineWidthPx = lineLayout.size.width.toFloat()
                val startX = if (centered) {
                    ((maxWidthPx - lineWidthPx) * 0.5f).coerceAtLeast(0f)
                } else {
                    0f
                }

                var maxRowH = max(lineHeightPx, lineLayout.size.height.toFloat())
                var charIdx = 0
                while (charIdx < line.length) {
                    val cp = line.codePointAt(charIdx)
                    val charCount = Character.charCount(cp)
                    val piece = line.substring(charIdx, (charIdx + charCount).coerceAtMost(line.length))
                    if (piece.isNotBlank()) {
                        val pieceLayout = textMeasurer.measure(
                            text = piece,
                            style = style,
                            maxLines = 1,
                            softWrap = false
                        )
                        val x = startX + lineLayout.getHorizontalPosition(charIdx, usePrimaryDirection = true)
                        val wDp = with(density) { pieceLayout.size.width.coerceAtLeast(1).toDp() }
                        val hDp = with(density) { pieceLayout.size.height.coerceAtLeast(1).toDp() }
                        glyphs.add(
                            PositionedGlyph(
                                layout = pieceLayout,
                                baseX = x,
                                baseY = cursorY,
                                widthDp = wDp,
                                heightDp = hDp,
                                centerX = x + pieceLayout.size.width * 0.5f,
                                centerY = cursorY + pieceLayout.size.height * 0.5f,
                                profileIndex = globalIdx++
                            )
                        )
                        if (pieceLayout.size.height > maxRowH) maxRowH = pieceLayout.size.height.toFloat()
                    }
                    charIdx += charCount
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
    }

    val floatProfiles = remember(quoteSeed, glyphPlan?.tokenCount) {
        val count = glyphPlan?.tokenCount ?: 0
        if (count <= 0) {
            emptyList()
        } else {
            HitokotoMotionMath.generateCharacterProfiles(quoteSeed = quoteSeed, count = count)
        }
    }

    val shatterProfiles = remember(quoteSeed, shatterTransitionToken, glyphPlan?.tokenCount, shatterActive) {
        val count = if (shatterActive) (glyphPlan?.tokenCount ?: 0) else 0
        if (count <= 0) {
            emptyList()
        } else {
            HitokotoMotionMath.generateShatterProfiles(
                seed = quoteSeed xor (shatterTransitionToken * 2654435761L),
                count = count
            )
        }
    }

    // Bounded 3-bucket BlurEffect caches (freed immediately as soon as shatterActive becomes false)
    val bucketBlurCaches = remember {
        Array(HitokotoMotionMath.SHATTER_BLUR_BUCKET_COUNT) { BlurEffectCache() }
    }
    LaunchedEffect(shatterActive) {
        if (!shatterActive) {
            for (cache in bucketBlurCaches) {
                cache.clear()
            }
        }
    }

    val heightDp = with(density) { (glyphPlan?.totalHeightPx ?: linePlan.totalHeightPx).toDp() }
    val pxPerDp = density.density

    if (shatterActive && glyphPlan != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp)
                .graphicsLayer {
                    clip = false
                }
        ) {
            for (bucket in 0 until HitokotoMotionMath.SHATTER_BLUR_BUCKET_COUNT) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            clip = false
                            val rawBlur = HitokotoMotionMath.evaluateShatterBucketBlurDp(
                                bucket = bucket,
                                isExiting = isShatterExiting,
                                globalProgress = shatterProgressProvider(),
                                maxBlurDp = shatterMaxBlurDp
                            )
                            val qBlur = HitokotoMotionMath.quantizeBlurDp(rawBlur, 0.75f)
                            val cache = bucketBlurCaches[bucket]
                            renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && qBlur >= 0.75f) {
                                if (qBlur != cache.lastQuantizedDp) {
                                    val px = with(density) { qBlur.dp.toPx() }
                                    cache.effect = BlurEffect(px, px, TileMode.Decal)
                                    cache.lastQuantizedDp = qBlur
                                }
                                cache.effect
                            } else {
                                cache.clear()
                                null
                            }
                        }
                        .drawBehind {
                            val p = shatterProgressProvider()
                            val residualEnv = if (isShatterExiting) floatEnvelopeProvider() else 0f
                            val residualPhase = if (residualEnv > 0.0005f) floatPhaseProvider() else 0f
                            val glyphs = glyphPlan.glyphs
                            for (i in glyphs.indices) {
                                val g = glyphs[i]
                                if (g.profileIndex >= shatterProfiles.size) continue
                                val prof = shatterProfiles[g.profileIndex]
                                val glyphBucket = if (isShatterExiting) prof.exitBlurBucket else prof.enterBlurBucket
                                if (glyphBucket != bucket) continue
                                val tr = if (isShatterExiting) {
                                    HitokotoMotionMath.evaluateShatterExit(prof, p, shatterDistanceScale)
                                } else {
                                    HitokotoMotionMath.evaluateShatterEnter(prof, p, shatterDistanceScale)
                                }
                                if (tr.alpha <= 0.004f) continue
                                var dxPx = tr.offsetXDp * pxPerDp
                                var dyPx = tr.offsetYDp * pxPerDp
                                if (residualEnv > 0.0005f && g.profileIndex < floatProfiles.size) {
                                    val fProf = floatProfiles[g.profileIndex]
                                    dxPx += HitokotoMotionMath.evaluateCharContinuousFloatXDp(
                                        profile = fProf,
                                        masterPhaseRad = residualPhase,
                                        envelope = residualEnv,
                                        amplitudeScale = floatAmplitudeScale
                                    ) * pxPerDp
                                    dyPx += HitokotoMotionMath.evaluateCharContinuousFloatYDp(
                                        profile = fProf,
                                        masterPhaseRad = residualPhase,
                                        envelope = residualEnv,
                                        amplitudeScale = floatAmplitudeScale
                                    ) * pxPerDp
                                }
                                withTransform({
                                    translate(left = dxPx, top = dyPx)
                                    if (tr.rotationDeg != 0f) {
                                        rotate(
                                            degrees = tr.rotationDeg,
                                            pivot = Offset(g.centerX, g.centerY)
                                        )
                                    }
                                }) {
                                    drawText(
                                        textLayoutResult = g.layout,
                                        color = color.copy(alpha = (color.alpha * tr.alpha).coerceIn(0f, 1f)),
                                        topLeft = Offset(g.baseX, g.baseY)
                                    )
                                }
                            }
                        }
                )
            }
        }
    } else if (perCharFloatingEnabled && glyphPlan != null && glyphPlan.glyphs.isNotEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp)
                .graphicsLayer {
                    clip = false
                }
        ) {
            val glyphs = glyphPlan.glyphs
            for (i in glyphs.indices) {
                val g = glyphs[i]
                val fProf = floatProfiles.getOrNull(g.profileIndex)
                Spacer(
                    modifier = Modifier
                        .size(width = g.widthDp, height = g.heightDp)
                        .graphicsLayer {
                            clip = false
                            val env = floatEnvelopeProvider()
                            if (fProf != null && env > 0.0005f) {
                                val phase = floatPhaseProvider()
                                val dxDp = HitokotoMotionMath.evaluateCharContinuousFloatXDp(
                                    profile = fProf,
                                    masterPhaseRad = phase,
                                    envelope = env,
                                    amplitudeScale = floatAmplitudeScale
                                )
                                val dyDp = HitokotoMotionMath.evaluateCharContinuousFloatYDp(
                                    profile = fProf,
                                    masterPhaseRad = phase,
                                    envelope = env,
                                    amplitudeScale = floatAmplitudeScale
                                )
                                translationX = g.baseX + dxDp * pxPerDp
                                translationY = g.baseY + dyDp * pxPerDp
                            } else {
                                translationX = g.baseX
                                translationY = g.baseY
                            }
                        }
                        .drawBehind {
                            drawText(
                                textLayoutResult = g.layout,
                                color = color,
                                topLeft = Offset.Zero
                            )
                        }
                )
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp)
                .drawBehind {
                    val positioned = linePlan.lines
                    for (i in positioned.indices) {
                        val line = positioned[i]
                        drawText(
                            textLayoutResult = line.layout,
                            color = color,
                            topLeft = Offset(line.baseX, line.baseY)
                        )
                    }
                }
        )
    }
}

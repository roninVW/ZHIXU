package com.liquidglass.app.feature.hitokoto

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liquidglass.app.data.hitokoto.HitokotoQuote
import com.liquidglass.app.data.hitokoto.HitokotoSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * Dynamic Hitokoto (一言) Foreground Overlay integrated seamlessly into [ProgressivePageScaffold].
 *
 * Features:
 * - Compact, borderless Noto Serif SC strip above the top bar (height 24dp) aligned with page margins.
 * - Water-surface emerge (initial load & new quote) and sink-then-emerge click switch (toggleable).
 * - Automatic punctuation- and width-aware segmentation with carousel playback for long sentences.
 * - Weightless per-character gentle vertical floating driven by ONE shared frame clock (paused offscreen
 *   and completely halted when toggled off).
 * - Smooth 10-second idle title takeover driven by ONE coordinated `idleTakeoverProgress` shared with
 *   [UnifiedCollapsingTitle], enlarging and gliding into the title slot with attribution fade-in.
 */
@Composable
fun DynamicHitokotoOverlay(
    quote: HitokotoQuote?,
    quoteVersion: Int,
    settings: HitokotoSettings,
    isActivePage: Boolean,
    idleTakeoverProgress: Float,
    statusBarTop: Dp,
    expandedTitleYDp: Float,
    onRequestNextQuote: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!settings.enabled || quote == null) return

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()

    val compactYDp = statusBarTop.value + 2f
    val idleMotion = HitokotoMotionMath.computeIdleTakeoverMotion(
        progress = idleTakeoverProgress,
        compactYDp = compactYDp,
        expandedTitleYDp = expandedTitleYDp
    )
    val isExpandedLayout = idleTakeoverProgress > 0.35f

    // Water surface progress: 0f = submerged beneath surface, 1f = settled clear at surface
    val surfaceProgress = remember { Animatable(0f) }
    var displayedText by remember { mutableStateOf("") }
    var displayedAttribution by remember { mutableStateOf("") }
    var currentSegmentIndex by remember { mutableIntStateOf(0) }
    var transitionJob by remember { mutableStateOf<Job?>(null) }
    var pendingClickSwitch by remember { mutableStateOf(false) }

    // Measure available horizontal budget dynamically for punctuation-aware segmentation
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .offset {
                IntOffset(
                    x = 0,
                    y = with(density) { idleMotion.hitokotoOffsetYDp.dp.roundToPx() }
                )
            }
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(120f) }
        val activeFontStyle = remember(isExpandedLayout) {
            if (isExpandedLayout) HitokotoTypography.ExpandedStyle else HitokotoTypography.CompactStyle
        }
        val activeMaxLines = if (isExpandedLayout) 2 else 1

        val segments = remember(quote.text, maxWidthPx.roundToInt(), activeMaxLines, activeFontStyle) {
            HitokotoTextSegmenter.segment(
                text = quote.text,
                maxWidthPx = maxWidthPx,
                maxLines = activeMaxLines,
                measureTextWidthPx = { sample ->
                    textMeasurer.measure(
                        text = sample,
                        style = activeFontStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                }
            )
        }

        // First appearance & incoming quote switch (water emerge or gentle crossfade)
        LaunchedEffect(quoteVersion, quote.text) {
            val firstSegment = segments.firstOrNull().orEmpty()
            val attribution = quote.formatAttribution()
            if (displayedText.isEmpty()) {
                // First load: emerge cleanly from beneath the surface (0f -> 1f)
                displayedText = firstSegment
                displayedAttribution = attribution
                currentSegmentIndex = 0
                surfaceProgress.snapTo(0f)
                surfaceProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = if (settings.effectiveWaterTransition) 460 else 240,
                        easing = HitokotoMotionMath.EmergeEasing
                    )
                )
            } else if (displayedText != firstSegment || pendingClickSwitch) {
                // Sink current text completely (if not already submerged), swap, then emerge new quote
                pendingClickSwitch = false
                if (surfaceProgress.value > 0.02f) {
                    surfaceProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(
                            durationMillis = if (settings.effectiveWaterTransition) 220 else 160,
                            easing = HitokotoMotionMath.SinkEasing
                        )
                    )
                }
                displayedText = firstSegment
                displayedAttribution = attribution
                currentSegmentIndex = 0
                surfaceProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = if (settings.effectiveWaterTransition) 400 else 220,
                        easing = HitokotoMotionMath.EmergeEasing
                    )
                )
            }
        }

        // When available width / layout mode changes (compact <-> expanded idle), keep segment valid
        LaunchedEffect(segments) {
            if (segments.isNotEmpty() && displayedText.isNotEmpty()) {
                val safeIdx = currentSegmentIndex.coerceIn(0, segments.lastIndex)
                currentSegmentIndex = safeIdx
                displayedText = segments[safeIdx]
            }
        }

        // Multi-segment carousel for long sentences using the EXACT same sink-then-emerge animation
        LaunchedEffect(quoteVersion, segments, isActivePage, settings.effectiveWaterTransition) {
            if (!isActivePage || segments.size <= 1) return@LaunchedEffect
            while (isActive) {
                val seg = segments.getOrElse(currentSegmentIndex) { segments.first() }
                delay(HitokotoTextSegmenter.dwellDurationMs(seg))
                if (pendingClickSwitch) continue

                val nextIdx = (currentSegmentIndex + 1) % segments.size
                // Sink previous segment cleanly to 0f (no overlap)
                surfaceProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = if (settings.effectiveWaterTransition) 230 else 160,
                        easing = HitokotoMotionMath.SinkEasing
                    )
                )
                currentSegmentIndex = nextIdx
                displayedText = segments[nextIdx]
                // Emerge next segment cleanly to 1f
                surfaceProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = if (settings.effectiveWaterTransition) 380 else 220,
                        easing = HitokotoMotionMath.EmergeEasing
                    )
                )
            }
        }

        // ONE shared gentle floating phase clock — completely stopped when disabled or page offscreen
        var floatPhaseRad by remember { mutableFloatStateOf(0f) }
        val shouldFloat = settings.effectiveFloating && isActivePage && surfaceProgress.value > 0.85f
        LaunchedEffect(shouldFloat) {
            if (!shouldFloat) {
                floatPhaseRad = 0f
                return@LaunchedEffect
            }
            var lastNanos = 0L
            while (isActive) {
                withFrameNanos { frameNanos ->
                    if (lastNanos != 0L) {
                        val dtSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                        floatPhaseRad = (floatPhaseRad + dtSec * 1.15f) % (Math.PI.toFloat() * 40f)
                    }
                    lastNanos = frameNanos
                }
            }
        }

        val water = HitokotoMotionMath.computeWaterSurfaceMotion(
            progress = surfaceProgress.value,
            waterEffectEnabled = settings.effectiveWaterTransition,
            travelDp = if (isExpandedLayout) 14f else 10f,
            maxBlurDp = if (isExpandedLayout) 9f else 7f
        )

        val liveStyle = TextStyle(
            fontFamily = HitokotoTypography.SerifFontFamily,
            fontWeight = HitokotoTypography.CompactStyle.fontWeight,
            fontSize = idleMotion.hitokotoFontSizeSp.sp,
            lineHeight = idleMotion.hitokotoLineHeightSp.sp,
            letterSpacing = if (isExpandedLayout) 0.55.sp else 0.35.sp
        )

        val textColor = if (idleTakeoverProgress > 0.45f) {
            MiuixTheme.colorScheme.onSurface
        } else {
            MiuixTheme.colorScheme.onSurfaceVariantSummary
        }

        val blurPx = with(density) { water.blurDp.dp.toPx() }
        val waterOffsetPx = with(density) { water.offsetYDp.dp.toPx() }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = HitokotoMotionMath.COMPACT_STRIP_HEIGHT_DP.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        // Immediate click feedback: sink current text right away & request next quote
                        pendingClickSwitch = true
                        transitionJob?.cancel()
                        transitionJob = scope.launch {
                            surfaceProgress.animateTo(
                                targetValue = 0f,
                                animationSpec = tween(
                                    durationMillis = if (settings.effectiveWaterTransition) 210 else 150,
                                    easing = HitokotoMotionMath.SinkEasing
                                )
                            )
                            onRequestNextQuote()
                            // Safety guard: if quote didn't change (e.g. offline single fallback), re-emerge smoothly
                            delay(260L)
                            if (pendingClickSwitch && surfaceProgress.value < 0.05f) {
                                pendingClickSwitch = false
                                surfaceProgress.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(
                                        durationMillis = if (settings.effectiveWaterTransition) 360 else 200,
                                        easing = HitokotoMotionMath.EmergeEasing
                                    )
                                )
                            }
                        }
                    }
                )
                .graphicsLayer {
                    translationY = waterOffsetPx
                    alpha = water.alpha
                    renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurPx > 0.4f) {
                        BlurEffect(blurPx, blurPx, TileMode.Decal)
                    } else {
                        null
                    }
                },
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val activeText = displayedText
            if (activeText.isNotEmpty()) {
                if (settings.effectiveFloating && isActivePage) {
                    WeightlessFloatingText(
                        text = activeText,
                        style = liveStyle,
                        color = textColor,
                        phaseRad = floatPhaseRad,
                        amplitudeDp = if (isExpandedLayout) 2.0f else 1.35f,
                        multiLine = isExpandedLayout
                    )
                } else {
                    Text(
                        text = activeText,
                        style = liveStyle,
                        color = textColor,
                        maxLines = if (isExpandedLayout) 2 else 1,
                        overflow = TextOverflow.Clip
                    )
                }
            }

            // Attribution fades in gently ONLY during expanded 10s idle title takeover
            if (idleMotion.attributionAlpha > 0.02f && displayedAttribution.isNotBlank()) {
                Text(
                    text = displayedAttribution,
                    style = HitokotoTypography.AttributionStyle,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        alpha = idleMotion.attributionAlpha
                    }
                )
            }
        }
    }
}

/**
 * Lightweight per-character weightless floating text powered by ONE shared [phaseRad] value.
 * Zero per-character coroutines; only GPU `graphicsLayer.translationY` updates each frame so layout
 * remains rock-steady and Noto Serif SC character widths & spacing never jitter.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeightlessFloatingText(
    text: String,
    style: TextStyle,
    color: Color,
    phaseRad: Float,
    amplitudeDp: Float,
    multiLine: Boolean
) {
    val density = LocalDensity.current
    val tokens = remember(text) {
        HitokotoTextSegmenter.tokenizePreservingWordsAndNumbers(text)
    }

    if (multiLine) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            tokens.forEachIndexed { idx, token ->
                Text(
                    text = token,
                    style = style,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer {
                        val dyDp = HitokotoMotionMath.computeCharacterFloatOffsetDp(
                            charIndex = idx,
                            phaseRad = phaseRad,
                            amplitudeDp = amplitudeDp
                        )
                        translationY = with(density) { dyDp.dp.toPx() }
                    }
                )
            }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tokens.forEachIndexed { idx, token ->
                Text(
                    text = token,
                    style = style,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer {
                        val dyDp = HitokotoMotionMath.computeCharacterFloatOffsetDp(
                            charIndex = idx,
                            phaseRad = phaseRad,
                            amplitudeDp = amplitudeDp
                        )
                        translationY = with(density) { dyDp.dp.toPx() }
                    }
                )
            }
        }
    }
}

package com.liquidglass.app.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import kotlinx.coroutines.flow.collectLatest

/**
 * Authentic Liquid Glass Slider following Kyant0/AndroidLiquidGlass LiquidSlider:
 * - Combines outer backdrop and trackBackdrop so the thumb simultaneously refracts the track & background
 * - Chromatic aberration lens + velocity squash/stretch deformation on drag
 * - Tap anywhere on track to animate smoothly to value
 */
@Composable
fun LiquidSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    backdrop: Backdrop,
    modifier: Modifier = Modifier
) {
    val colors = LiquidGlassTheme.colors
    val optical = LiquidGlassTheme.optical
    val accentColor = colors.accentBlue
    val trackColor = if (colors.isLight) Color(0xFF787880).copy(alpha = 0.20f) else Color(0xFF787880).copy(alpha = 0.34f)
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    var currentVal by remember { mutableFloatStateOf(value().coerceIn(valueRange)) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val trackWidth = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val thumbWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.toPx() }
        val usableWidth = (trackWidth - thumbWidthPx).coerceAtLeast(1f)

        val dampedDragAnimation = remember(animationScope, valueRange, usableWidth) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = currentVal,
                valueRange = valueRange,
                visibilityThreshold = span * 0.001f,
                initialScale = 1f,
                pressedScale = 1.45f,
                onDrag = { _, dragAmount ->
                    val deltaFraction = dragAmount.x / usableWidth
                    val deltaValue = (if (isLtr) deltaFraction else -deltaFraction) * span
                    currentVal = (currentVal + deltaValue).coerceIn(valueRange)
                    updateValue(currentVal)
                    onValueChange(currentVal)
                }
            )
        }

        LaunchedEffect(value) {
            snapshotFlow { value() }
                .collectLatest { external ->
                    val clamped = external.coerceIn(valueRange)
                    if (kotlin.math.abs(clamped - currentVal) > span * 0.005f) {
                        currentVal = clamped
                        dampedDragAnimation.updateValue(clamped)
                    }
                }
        }

        val trackBackdrop = rememberLayerBackdrop()

        // Track
        Box(
            Modifier
                .layerBackdrop(trackBackdrop)
                .clip(Capsule())
                .background(trackColor)
                .pointerInput(animationScope, valueRange, trackWidth) {
                    detectTapGestures { offset ->
                        val fraction = (offset.x / trackWidth).fastCoerceIn(0f, 1f)
                        val oriented = if (isLtr) fraction else 1f - fraction
                        val target = valueRange.start + oriented * span
                        currentVal = target
                        onValueChange(target)
                        dampedDragAnimation.animateToValue(target)
                    }
                }
                .height(6.dp)
                .fillMaxWidth()
        ) {
            Box(
                Modifier
                    .clip(Capsule())
                    .background(accentColor)
                    .height(6.dp)
                    .layout { measurable, constraints ->
                        val filledWidth = (constraints.maxWidth * dampedDragAnimation.progress)
                            .fastRoundToInt()
                            .coerceIn(0, constraints.maxWidth)
                        val placeable = measurable.measure(
                            constraints.copy(minWidth = filledWidth, maxWidth = filledWidth)
                        )
                        layout(placeable.width, placeable.height) {
                            placeable.place(0, 0)
                        }
                    }
            )
        }

        val combinedBackdrop = rememberCombinedBackdrop(
            backdrop,
            rememberBackdrop(trackBackdrop) { drawBackdrop ->
                val progress = dampedDragAnimation.pressProgress
                val scaleX = lerp(2f / 3f, 1f, progress)
                val scaleY = lerp(0f, 1f, progress)
                scale(scaleX, scaleY) { drawBackdrop() }
            }
        )

        // Thumb
        Box(
            Modifier
                .graphicsLayer {
                    val f = dampedDragAnimation.progress
                    translationX = if (isLtr) {
                        usableWidth * f
                    } else {
                        usableWidth * (1f - f)
                    }
                }
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = combinedBackdrop,
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        blur(8f.dp.toPx() * (1f - progress) * optical.blurIntensity)
                        lens(
                            refractionHeight = 10f.dp.toPx() * progress * optical.refractionIntensity,
                            refractionAmount = 14f.dp.toPx() * progress * optical.refractionIntensity,
                            chromaticAberration = optical.chromaticAberrationEnabled
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.5f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                            alpha = progress
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 4.dp,
                            color = Color.Black.copy(alpha = 0.08f)
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 4.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(Color.White.copy(alpha = 1f - progress))
                    }
                )
                .size(40.dp, 24.dp)
        )
    }
}

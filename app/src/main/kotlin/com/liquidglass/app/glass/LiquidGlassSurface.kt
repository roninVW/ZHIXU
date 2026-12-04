package com.liquidglass.app.glass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.RoundedRectangle
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Unified reusable Liquid Glass container.
 *
 * Implements the official Backdrop optical pipeline:
 *   vibrancy() -> blur() -> lens(refractionHeight, refractionAmount, depthEffect, chromaticAberration)
 * with:
 * - G2-continuous rounded shapes
 * - Fixed specular rim highlight (HighlightStyle.Default)
 * - Jelly press & drag deformation inside drawBackdrop's layerBlock (background never scales/drifts)
 * - Optional exportedBackdrop for glass-on-glass composition without recursion crashes
 */
@Composable
fun LiquidGlassSurface(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    shape: () -> Shape = { RoundedRectangle(28.dp) },
    blurRadius: Dp = LiquidGlassTheme.tokens.cardBlurRadius,
    refractionHeight: Dp = LiquidGlassTheme.tokens.cardRefractionHeight,
    refractionAmount: Dp = LiquidGlassTheme.tokens.cardRefractionAmount,
    depthEffect: Boolean = true,
    chromaticAberration: Boolean = false,
    surfaceColor: Color = LiquidGlassTheme.colors.glassCardSurface,
    tint: Color = Color.Unspecified,
    showShadow: Boolean = true,
    showInnerShadow: Boolean = false,
    interactive: Boolean = false,
    exportedBackdrop: LayerBackdrop? = null,
    onClick: (() -> Unit)? = null,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LiquidGlassTheme.colors
    val optical = LiquidGlassTheme.optical
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight = remember(animationScope, interactive) {
        if (interactive) InteractiveHighlight(animationScope) else null
    }

    val effectiveBlur = blurRadius * optical.blurIntensity
    val effectiveRefractH = refractionHeight * optical.refractionIntensity
    val effectiveRefractAmt = refractionAmount * optical.refractionIntensity
    val useChromatic = chromaticAberration && optical.chromaticAberrationEnabled

    val glassModifier = modifier
        .drawBackdrop(
            backdrop = backdrop,
            shape = shape,
            effects = {
                vibrancy()
                if (effectiveBlur.value > 0f) {
                    blur(effectiveBlur.toPx())
                }
                if (effectiveRefractH.value > 0f && effectiveRefractAmt.value > 0f) {
                    lens(
                        refractionHeight = effectiveRefractH.toPx(),
                        refractionAmount = effectiveRefractAmt.toPx(),
                        depthEffect = depthEffect,
                        chromaticAberration = useChromatic
                    )
                }
            },
            highlight = {
                val pressBoost = interactiveHighlight?.pressProgress ?: 0f
                Highlight(
                    width = 0.65.dp,
                    alpha = lerp(if (colors.isLight) 0.92f else 0.78f, 1f, pressBoost),
                    style = HighlightStyle.Default(
                        color = Color.White.copy(alpha = if (colors.isLight) 0.65f else 0.45f),
                        angle = 45f + pressBoost * 18f,
                        falloff = lerp(1.6f, 1.0f, pressBoost)
                    )
                )
            },
            shadow = if (showShadow) {
                {
                    val pressBoost = interactiveHighlight?.pressProgress ?: 0f
                    Shadow(
                        radius = lerp(22f, 28f, pressBoost).dp,
                        color = colors.shadowColor
                    )
                }
            } else {
                null
            },
            innerShadow = if (showInnerShadow) {
                {
                    InnerShadow(
                        radius = 12.dp,
                        color = Color.Black.copy(alpha = if (colors.isLight) 0.08f else 0.22f)
                    )
                }
            } else {
                null
            },
            layerBlock = if (interactiveHighlight != null) {
                {
                    val width = size.width
                    val height = size.height
                    val progress = interactiveHighlight.pressProgress
                    val baseScale = lerp(1f, 1f + 5f.dp.toPx() / size.maxDimension.coerceAtLeast(1f), progress)

                    val maxOffset = size.minDimension.coerceAtLeast(1f)
                    val offset = interactiveHighlight.offset
                    translationX = maxOffset * tanh(0.035f * offset.x / maxOffset)
                    translationY = maxOffset * tanh(0.035f * offset.y / maxOffset)

                    val maxDragScale = 4f.dp.toPx() / size.maxDimension.coerceAtLeast(1f)
                    val offsetAngle = atan2(offset.y, offset.x)
                    scaleX = baseScale + maxDragScale *
                        abs(cos(offsetAngle) * offset.x / size.maxDimension.coerceAtLeast(1f)) *
                        (width / height.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                    scaleY = baseScale + maxDragScale *
                        abs(sin(offsetAngle) * offset.y / size.maxDimension.coerceAtLeast(1f)) *
                        (height / width.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                }
            } else {
                null
            },
            exportedBackdrop = exportedBackdrop,
            onDrawSurface = {
                if (tint.isSpecified) {
                    drawRect(tint, blendMode = BlendMode.Hue)
                    drawRect(tint.copy(alpha = 0.65f))
                }
                if (surfaceColor.isSpecified) {
                    drawRect(surfaceColor)
                }
            }
        )
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick
                )
            } else {
                Modifier
            }
        )
        .then(interactiveHighlight?.modifier ?: Modifier)
        .then(interactiveHighlight?.gestureModifier ?: Modifier)

    Box(
        modifier = glassModifier,
        contentAlignment = contentAlignment,
        content = content
    )
}

package com.liquidglass.app.glass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Interactive Liquid Glass button modeled after Kyant0/AndroidLiquidGlass LiquidButton:
 * - True backdrop vibrancy + blur + AGSL lens refraction
 * - BlendMode.Hue tint adaptation for colored buttons
 * - Press & drag jelly deformation inside drawBackdrop's layerBlock (zero backdrop drift)
 * - Touch-position radial specular highlight
 */
@Composable
fun LiquidButton(
    onClick: () -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    isInteractive: Boolean = true,
    shape: () -> Shape = { Capsule() },
    height: Dp = 44.dp,
    horizontalPadding: Dp = 16.dp,
    tint: Color = Color.Unspecified,
    surfaceColor: Color = LiquidGlassTheme.colors.glassChipSurface,
    chromaticAberration: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    val colors = LiquidGlassTheme.colors
    val tokens = LiquidGlassTheme.tokens
    val optical = LiquidGlassTheme.optical
    val animationScope = rememberCoroutineScope()
    val interactiveHighlight = remember(animationScope, isInteractive) {
        if (isInteractive) InteractiveHighlight(animationScope) else null
    }

    val blurRadius = tokens.buttonBlurRadius * optical.blurIntensity
    val refractH = tokens.buttonRefractionHeight * optical.refractionIntensity
    val refractAmt = tokens.buttonRefractionAmount * optical.refractionIntensity
    val useChromatic = chromaticAberration && optical.chromaticAberrationEnabled

    Row(
        modifier = modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = shape,
                effects = {
                    vibrancy()
                    if (blurRadius.value > 0f) blur(blurRadius.toPx())
                    if (refractH.value > 0f && refractAmt.value > 0f) {
                        lens(
                            refractionHeight = refractH.toPx(),
                            refractionAmount = refractAmt.toPx(),
                            chromaticAberration = useChromatic
                        )
                    }
                },
                highlight = {
                    val progress = interactiveHighlight?.pressProgress ?: 0f
                    Highlight(
                        width = 0.6.dp,
                        alpha = lerp(0.88f, 1f, progress),
                        style = HighlightStyle.Default(
                            color = Color.White.copy(alpha = if (colors.isLight) 0.72f else 0.50f),
                            angle = 45f + progress * 22f,
                            falloff = lerp(1.4f, 0.9f, progress)
                        )
                    )
                },
                shadow = {
                    Shadow(
                        radius = 16.dp,
                        color = colors.shadowColor
                    )
                },
                layerBlock = if (interactiveHighlight != null) {
                    {
                        val width = size.width
                        val heightPx = size.height
                        val progress = interactiveHighlight.pressProgress
                        val scale = lerp(1f, 1f + 4f.dp.toPx() / heightPx.coerceAtLeast(1f), progress)

                        val maxOffset = size.minDimension.coerceAtLeast(1f)
                        val offset = interactiveHighlight.offset
                        translationX = maxOffset * tanh(0.05f * offset.x / maxOffset)
                        translationY = maxOffset * tanh(0.05f * offset.y / maxOffset)

                        val maxDragScale = 4f.dp.toPx() / heightPx.coerceAtLeast(1f)
                        val offsetAngle = atan2(offset.y, offset.x)
                        scaleX = scale + maxDragScale *
                            abs(cos(offsetAngle) * offset.x / size.maxDimension.coerceAtLeast(1f)) *
                            (width / heightPx.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                        scaleY = scale + maxDragScale *
                            abs(sin(offsetAngle) * offset.y / size.maxDimension.coerceAtLeast(1f)) *
                            (heightPx / width.coerceAtLeast(1f)).fastCoerceAtMost(1f)
                    }
                } else {
                    null
                },
                onDrawSurface = {
                    if (tint.isSpecified) {
                        drawRect(tint, blendMode = BlendMode.Hue)
                        drawRect(tint.copy(alpha = 0.72f))
                    } else if (surfaceColor.isSpecified) {
                        drawRect(surfaceColor)
                    }
                }
            )
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .then(interactiveHighlight?.modifier ?: Modifier)
            .then(interactiveHighlight?.gestureModifier ?: Modifier)
            .height(height)
            .padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

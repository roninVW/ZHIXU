package com.liquidglass.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.isRuntimeShaderSupported
import com.liquidglass.app.glass.LiquidButton
import com.liquidglass.app.glass.captureAnchorBounds
import com.liquidglass.app.ui.theme.LiquidGlassTheme

private const val TopProgressiveMaskShader = """
uniform shader content;

uniform float2 size;
layout(color) uniform half4 tint;
uniform float tintIntensity;

half4 main(float2 coord) {
    float normY = clamp(coord.y / max(size.y, 1.0), 0.0, 1.0);
    // Smooth progressive falloff: fully blurred across status bar + header, feathering smoothly to 0 at bottom edge
    float blurAlpha = 1.0 - smoothstep(0.54, 1.0, normY);
    float tintAlpha = 1.0 - smoothstep(0.32, 1.0, normY);
    half4 blurred = content.eval(coord) * blurAlpha;
    return mix(blurred, tint * tintAlpha, tintIntensity * tintAlpha);
}
"""

/**
 * Persistent top progressive Gaussian blur bar.
 *
 * Uses Backdrop's drawPlainBackdrop + blur + AGSL smoothstep alpha mask (Android 13+)
 * so there is NEVER a hard rectangular blur boundary and the blur never flickers or resets
 * during page transitions. Foreground typography & Liquid Glass buttons sit above the blur
 * and remain razor-sharp.
 */
@Composable
fun TopProgressiveBlurBar(
    backdrop: Backdrop,
    title: String,
    subtitle: String,
    secondaryIcon: ImageVector = Icons.Rounded.Tune,
    secondaryContentDescription: String = "快捷筛选",
    onSecondaryClick: (Rect) -> Unit,
    onPrimaryMenuClick: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LiquidGlassTheme.colors
    val tokens = LiquidGlassTheme.tokens
    val optical = LiquidGlassTheme.optical
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    // Extend the progressive fade zone 30dp below the header text so the transition into content is seamless
    val blurTotalHeight = statusBarTop + tokens.topHeaderHeight + 30.dp
    val tintColor = colors.topBlurTint
    val tintIntensity = if (colors.isLight) 0.72f else 0.74f

    var secondaryBounds by remember { mutableStateOf(Rect.Zero) }
    var primaryBounds by remember { mutableStateOf(Rect.Zero) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(blurTotalHeight)
    ) {
        // Layer 1: Progressive Gaussian blur sampling rootBackdrop directly beneath the header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(blurTotalHeight)
                .then(
                    if (isRuntimeShaderSupported()) {
                        Modifier.drawPlainBackdrop(
                            backdrop = backdrop,
                            shape = { RectangleShape },
                            effects = {
                                vibrancy()
                                val radius = tokens.topProgressiveBlurRadius.toPx() * optical.blurIntensity
                                if (radius > 0.5f) {
                                    blur(radius)
                                }
                                runtimeShaderEffect(
                                    key = "TopProgressiveMask",
                                    shaderString = TopProgressiveMaskShader,
                                    uniformShaderName = "content"
                                ) {
                                    setFloatUniform("size", size.width, size.height)
                                    setColorUniform("tint", tintColor)
                                    setFloatUniform("tintIntensity", tintIntensity)
                                }
                            }
                        )
                    } else {
                        // Clean gradient fallback on API < 33 where AGSL RuntimeShader is unavailable
                        Modifier.background(
                            Brush.verticalGradient(
                                0.0f to tintColor.copy(alpha = 0.88f),
                                0.65f to tintColor.copy(alpha = 0.62f),
                                1.0f to Color.Transparent
                            )
                        )
                    }
                )
        )

        // Layer 2: Crisp foreground header content (never blurred)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = statusBarTop + 10.dp, start = 20.dp, end = 18.dp)
                .height(tokens.topHeaderHeight - 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            AnimatedContent(
                targetState = title to subtitle,
                transitionSpec = {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                },
                label = "TopHeaderTitle",
                modifier = Modifier.weight(1f)
            ) { (t, sub) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        text = t,
                        style = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp
                        )
                    )
                    BasicText(
                        text = sub,
                        style = TextStyle(
                            color = colors.textSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidButton(
                    onClick = { onSecondaryClick(secondaryBounds) },
                    backdrop = backdrop,
                    height = 42.dp,
                    horizontalPadding = 11.dp,
                    modifier = Modifier.captureAnchorBounds { secondaryBounds = it }
                ) {
                    Image(
                        painter = rememberVectorPainter(secondaryIcon),
                        contentDescription = secondaryContentDescription,
                        colorFilter = ColorFilter.tint(colors.textPrimary),
                        modifier = Modifier.size(20.dp)
                    )
                }

                LiquidButton(
                    onClick = { onPrimaryMenuClick(primaryBounds) },
                    backdrop = backdrop,
                    height = 42.dp,
                    horizontalPadding = 11.dp,
                    chromaticAberration = true,
                    modifier = Modifier.captureAnchorBounds { primaryBounds = it }
                ) {
                    Image(
                        painter = rememberVectorPainter(Icons.Rounded.MoreHoriz),
                        contentDescription = "展开菜单",
                        colorFilter = ColorFilter.tint(colors.textPrimary),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

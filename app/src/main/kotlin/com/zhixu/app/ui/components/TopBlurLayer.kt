package com.zhixu.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.isRuntimeShaderSupported
import com.zhixu.app.ui.adaptive.isLiquidGlassTheme
import io.github.neoruaa.glasmio.core.GlasmioTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme

object TopBlurLayerDefaults {
    /** Fixed 12dp progressive Gaussian blur fade region beneath every page's top header. */
    val Height: Dp = 12.dp
    val BlurRadius: Dp = 10.dp
    val HeaderHeight: Dp = 48.dp
}

private const val TopFeatherBlurShader = """
uniform shader content;
uniform float2 size;
layout(color) uniform half4 surfaceTint;

half4 main(float2 coord) {
    float normY = clamp(coord.y / max(size.y, 1.0), 0.0, 1.0);
    // Smooth cosine/smoothstep feather from 1.0 at top seam down to 0.0 at bottom edge (no hard rectangle)
    float fade = 1.0 - smoothstep(0.0, 1.0, normY);
    float blurWeight = fade * fade;
    float tintWeight = pow(fade, 1.45) * 0.88;
    half4 sampled = content.eval(coord);
    half4 blended = mix(sampled, surfaceTint, tintWeight);
    return blended * blurWeight;
}
"""

/**
 * Unified 12dp progressive Gaussian blur transition strip placed immediately beneath a page's
 * top navigation bar so scrolling page content feathers seamlessly without any hard rectangular seam.
 *
 * - Fixed height: 12dp
 * - Samples the page's scrolling content LayerBackdrop with Gaussian blur + AGSL vertical feather mask
 * - Never blurs top bar titles, icons, or actions (those live in the crisp bar above)
 * - Lives inside each page's own coordinate space so it travels synchronously during horizontal transitions
 */
@Composable
fun TopBlurLayer(
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    height: Dp = TopBlurLayerDefaults.Height,
    blurRadius: Dp = TopBlurLayerDefaults.BlurRadius,
    surfaceColor: Color = MiuixTheme.colorScheme.surface
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (isRuntimeShaderSupported()) {
                    Modifier.drawPlainBackdrop(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = {
                            val px = blurRadius.toPx()
                            if (px > 0.5f) {
                                blur(px)
                            }
                            runtimeShaderEffect(
                                key = "Top12dpFeatherMask",
                                shaderString = TopFeatherBlurShader,
                                uniformShaderName = "content"
                            ) {
                                setFloatUniform("size", size.width, size.height)
                                setColorUniform("surfaceTint", surfaceColor)
                            }
                        }
                    )
                } else {
                    Modifier.background(
                        Brush.verticalGradient(
                            0.0f to surfaceColor.copy(alpha = 0.94f),
                            0.45f to surfaceColor.copy(alpha = 0.48f),
                            1.0f to Color.Transparent
                        )
                    )
                }
            )
    )
}

/**
 * Unified MIUIX page layout container used by ALL main pages and the authorization subpage:
 * - Compact top bar with adaptive left-aligned [AnimatedPageTitle] and trailing actions
 * - Full-bleed scrolling content area captured into a page-local LayerBackdrop
 * - Fixed 12dp [TopBlurLayer] overlaid at the top edge of the content viewport so scrolling items
 *   transition through a seamless 12dp progressive Gaussian blur while header controls stay razor-sharp
 * - Entire container moves as one cohesive unit inside [HorizontalPagerHost] (zero blur flicker!)
 */
@Composable
fun UnifiedPageScaffold(
    title: String,
    isActive: Boolean,
    enterDirection: Int = 0,
    subtitle: String? = null,
    showContentTopBlur: Boolean = true,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    inlineTitleTrailing: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val surfaceColor = if (isLiquidGlassTheme) {
        GlasmioTheme.colors.groupedBackground
    } else {
        MiuixTheme.colorScheme.surface
    }
    val pageContentBackdrop = rememberLayerBackdrop(onDraw = {
        drawRect(surfaceColor)
        drawContent()
    })

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor)
    ) {
        // Crisp top navigation bar (never blurred)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(surfaceColor)
                .statusBarsPadding()
                .height(TopBlurLayerDefaults.HeaderHeight)
                .padding(
                    start = if (leadingContent != null) 4.dp else 14.dp,
                    end = 8.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (leadingContent != null) {
                leadingContent()
            }

            AnimatedPageTitle(
                title = title,
                subtitle = subtitle,
                isActive = isActive,
                enterDirection = enterDirection,
                inlineTrailing = inlineTitleTrailing,
                modifier = Modifier.weight(1f)
            )

            if (actions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    content = actions
                )
            }
        }

        // Content viewport + 12dp progressive Gaussian blur strip at its top edge
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (showContentTopBlur) Modifier.layerBackdrop(pageContentBackdrop)
                        else Modifier
                    ),
                content = content
            )

            if (showContentTopBlur) {
                TopBlurLayer(
                    backdrop = pageContentBackdrop,
                    height = TopBlurLayerDefaults.Height,
                    surfaceColor = surfaceColor,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }
        }
    }
}

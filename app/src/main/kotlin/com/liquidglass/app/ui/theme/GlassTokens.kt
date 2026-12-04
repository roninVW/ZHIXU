package com.liquidglass.app.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Centralized optical, geometric, and physics parameters for the entire Liquid Glass UI system.
 */
@Immutable
data class GlassTokens(
    // Corner radii (G2-continuous via com.kyant.shapes.RoundedRectangle)
    val cardCornerRadius: Dp = 28.dp,
    val compactCardCornerRadius: Dp = 22.dp,
    val menuCornerRadius: Dp = 28.dp,

    // Blur radii (base values, scaled by user optical config)
    val cardBlurRadius: Dp = 10.dp,
    val dockBlurRadius: Dp = 8.dp,
    val buttonBlurRadius: Dp = 3.dp,
    val menuExpandedBlurRadius: Dp = 18.dp,
    val topProgressiveBlurRadius: Dp = 18.dp,

    // Lens refraction parameters
    val cardRefractionHeight: Dp = 14.dp,
    val cardRefractionAmount: Dp = 28.dp,
    val dockRefractionHeight: Dp = 22.dp,
    val dockRefractionAmount: Dp = 26.dp,
    val dockIndicatorRefractionHeight: Dp = 10.dp,
    val dockIndicatorRefractionAmount: Dp = 16.dp,
    val buttonRefractionHeight: Dp = 12.dp,
    val buttonRefractionAmount: Dp = 24.dp,
    val menuRefractionHeight: Dp = 22.dp,
    val menuRefractionAmount: Dp = 42.dp,

    // Layout metrics
    val dockHeight: Dp = 64.dp,
    val dockHorizontalMargin: Dp = 18.dp,
    val dockBottomMargin: Dp = 12.dp,
    val topHeaderHeight: Dp = 74.dp,

    // Shared spring physics
    val pressSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.55f,
        stiffness = 320f,
        visibilityThreshold = 0.001f
    ),
    val menuExpandSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.72f,
        stiffness = 340f,
        visibilityThreshold = 0.001f
    ),
    val menuCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.90f,
        stiffness = 460f,
        visibilityThreshold = 0.001f
    ),
    val tabValueSpring: SpringSpec<Float> = spring(
        dampingRatio = 1f,
        stiffness = 1000f,
        visibilityThreshold = 0.001f
    )
)

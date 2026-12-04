package com.liquidglass.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import com.liquidglass.app.core.GlassOpticalConfig

val LocalLiquidGlassColors = staticCompositionLocalOf { LightLiquidGlassColors }
val LocalGlassTokens = staticCompositionLocalOf { GlassTokens() }
val LocalGlassOpticalConfig = staticCompositionLocalOf { GlassOpticalConfig() }

object LiquidGlassTheme {
    val colors: LiquidGlassColors
        @Composable
        @ReadOnlyComposable
        get() = LocalLiquidGlassColors.current

    val tokens: GlassTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalGlassTokens.current

    val optical: GlassOpticalConfig
        @Composable
        @ReadOnlyComposable
        get() = LocalGlassOpticalConfig.current
}

@Composable
fun LiquidGlassTheme(
    darkTheme: Boolean = false,
    opticalConfig: GlassOpticalConfig = GlassOpticalConfig(),
    tokens: GlassTokens = GlassTokens(),
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) DarkLiquidGlassColors else LightLiquidGlassColors
    CompositionLocalProvider(
        LocalLiquidGlassColors provides colors,
        LocalGlassTokens provides tokens,
        LocalGlassOpticalConfig provides opticalConfig,
        content = content
    )
}

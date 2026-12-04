package com.liquidglass.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
data class LiquidGlassColors(
    val isLight: Boolean,
    val baseBackground: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accentBlue: Color,
    val accentIndigo: Color,
    val accentTeal: Color,
    val accentOrange: Color,
    val accentPink: Color,
    val accentGreen: Color,
    val glassCardSurface: Color,
    val glassDockSurface: Color,
    val glassMenuSurface: Color,
    val glassChipSurface: Color,
    val glassDivider: Color,
    val topBlurTint: Color,
    val scrimColor: Color,
    val shadowColor: Color
)

val LightLiquidGlassColors = LiquidGlassColors(
    isLight = true,
    baseBackground = Color(0xFFF2F5FA),
    textPrimary = Color(0xFF0E1320),
    textSecondary = Color(0xFF454F63),
    textTertiary = Color(0xFF6E7A91),
    accentBlue = Color(0xFF007AFF),
    accentIndigo = Color(0xFF5856D6),
    accentTeal = Color(0xFF00A8B5),
    accentOrange = Color(0xFFFF8A1F),
    accentPink = Color(0xFFFF2D55),
    accentGreen = Color(0xFF28CD41),
    glassCardSurface = Color(0xFFFFFFFF).copy(alpha = 0.44f),
    glassDockSurface = Color(0xFFFAFAFA).copy(alpha = 0.42f),
    glassMenuSurface = Color(0xFFFCFDFF).copy(alpha = 0.56f),
    glassChipSurface = Color(0xFFFFFFFF).copy(alpha = 0.36f),
    glassDivider = Color(0xFF1A2438).copy(alpha = 0.10f),
    topBlurTint = Color(0xFFF4F7FC),
    scrimColor = Color(0xFF1A2236).copy(alpha = 0.16f),
    shadowColor = Color(0xFF0B152B).copy(alpha = 0.11f)
)

val DarkLiquidGlassColors = LiquidGlassColors(
    isLight = false,
    baseBackground = Color(0xFF0B101B),
    textPrimary = Color(0xFFF5F8FF),
    textSecondary = Color(0xFFB5C0D6),
    textTertiary = Color(0xFF7D8AA6),
    accentBlue = Color(0xFF0A91FF),
    accentIndigo = Color(0xFF7D7AFF),
    accentTeal = Color(0xFF32D2E0),
    accentOrange = Color(0xFFFF9F2E),
    accentPink = Color(0xFFFF456E),
    accentGreen = Color(0xFF34D952),
    glassCardSurface = Color(0xFF151C2C).copy(alpha = 0.46f),
    glassDockSurface = Color(0xFF121622).copy(alpha = 0.48f),
    glassMenuSurface = Color(0xFF161D2E).copy(alpha = 0.62f),
    glassChipSurface = Color(0xFF1A2236).copy(alpha = 0.44f),
    glassDivider = Color(0xFFFFFFFF).copy(alpha = 0.12f),
    topBlurTint = Color(0xFF0E1422),
    scrimColor = Color(0xFF03060D).copy(alpha = 0.42f),
    shadowColor = Color(0xFF000000).copy(alpha = 0.36f)
)

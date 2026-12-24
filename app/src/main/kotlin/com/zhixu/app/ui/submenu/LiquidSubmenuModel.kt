package com.zhixu.app.ui.submenu

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Presentation style of a [LiquidSubmenu].
 *
 * - [Transform]: Grows directly out of a button/icon trigger with dual-spring bounds/center motion,
 *   corner-radius morphing, staggered icon-to-content blur crossfade, and trigger close-rebound.
 * - [DropdownArc]: Opens along a curved arc from a preference row's trailing value anchor,
 *   starting as a wide low-profile capsule with sharp entry and blurred exit.
 */
enum class LiquidSubmenuPresentation {
    Transform,
    DropdownArc
}

/**
 * Single selectable or actionable item inside a [LiquidSubmenu].
 */
@Immutable
data class LiquidSubmenuItem(
    val id: String,
    val text: String,
    val summary: String? = null,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
    val selected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

/**
 * Logical group of menu items; consecutive non-empty groups are separated by a hairline divider.
 */
@Immutable
data class LiquidSubmenuGroup(
    val items: List<LiquidSubmenuItem>,
    val enabled: Boolean = true
)

/**
 * Panel size constraints and safe-area margin for a [LiquidSubmenu].
 */
@Immutable
data class LiquidSubmenuSizing(
    val minWidth: Dp = LiquidSubmenuDefaults.MinWidth,
    val maxWidth: Dp = LiquidSubmenuDefaults.MaxWidth,
    val maxHeight: Dp = LiquidSubmenuDefaults.MaxHeight,
    val safeMargin: Dp = LiquidSubmenuDefaults.SafeMargin,
    val cornerRadius: Dp = LiquidSubmenuDefaults.CornerRadius
)

/**
 * Visual and layout tokens for [LiquidSubmenu], calibrated for light and dark glass surfaces.
 */
object LiquidSubmenuDefaults {
    val MinWidth: Dp = 200.dp
    val MaxWidth: Dp = 288.dp
    val MaxHeight: Dp = 416.dp
    val SafeMargin: Dp = 12.dp
    val CornerRadius: Dp = 24.dp
    val ContentPadding: PaddingValues = PaddingValues(vertical = 8.dp)

    val ItemMinHeight: Dp = 44.dp
    val ItemPaddingHorizontal: Dp = 20.dp
    val ItemPaddingVertical: Dp = 10.dp
    val ItemIconSize: Dp = 20.dp
    val ItemIconGap: Dp = 10.dp
    val ItemCheckSize: Dp = 16.dp
    val ItemPressInset: Dp = 7.dp
    val ItemPressCornerRadius: Dp = 15.dp

    val DividerHorizontalPadding: Dp = 20.dp
    val DividerVerticalPadding: Dp = 6.dp
    val DividerThickness: Dp = 0.5.dp

    val FrostedBlurRadius: Dp = 18.dp

    @Composable
    @ReadOnlyComposable
    fun isDarkTheme(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f

    /**
     * Theme surface color with gentle translucency over a subtle frosted blur.
     */
    @Composable
    @ReadOnlyComposable
    fun frostedSurfaceColor(): Color {
        val isDark = isDarkTheme()
        val container = MiuixTheme.colorScheme.surfaceContainer
        return container.copy(alpha = if (isDark) 0.84f else 0.86f)
    }

    /**
     * Fallback surface color when backdrop blur is unavailable (API < 31 or null backdrop).
     */
    @Composable
    @ReadOnlyComposable
    fun fallbackSurfaceColor(): Color = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f)

    @Composable
    @ReadOnlyComposable
    fun borderColor(): Color = MiuixTheme.colorScheme.onSurface.copy(
        alpha = if (isDarkTheme()) 0.12f else 0.08f
    )

    @Composable
    @ReadOnlyComposable
    fun shadowColor(): Color = if (isDarkTheme()) {
        Color.Black.copy(alpha = 0.30f)
    } else {
        Color.Black.copy(alpha = 0.11f)
    }

    @Composable
    @ReadOnlyComposable
    fun itemPressedColor(): Color = if (isDarkTheme()) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }

    @Composable
    @ReadOnlyComposable
    fun dividerColor(): Color = MiuixTheme.colorScheme.onSurface.copy(
        alpha = if (isDarkTheme()) 0.12f else 0.09f
    )
}

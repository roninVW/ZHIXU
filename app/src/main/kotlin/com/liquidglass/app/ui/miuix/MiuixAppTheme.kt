package com.liquidglass.app.ui.miuix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.liquidglass.app.core.AppState
import com.liquidglass.app.core.ThemeMode
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Unified theme wrapper bridging MIUIX (for all pages/components) and LiquidGlassTheme
 * (exclusively for the preserved floating Liquid Glass Dock).
 */
@Composable
fun HybridAppTheme(
    appState: AppState,
    content: @Composable (resolvedDark: Boolean) -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val resolvedDark = when (appState.themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    LaunchedEffect(resolvedDark) {
        appState.isDarkTheme = resolvedDark
    }

    val colorSchemeMode = when {
        appState.useMonetColor && appState.themeMode == ThemeMode.System -> ColorSchemeMode.MonetSystem
        appState.useMonetColor && appState.themeMode == ThemeMode.Light -> ColorSchemeMode.MonetLight
        appState.useMonetColor && appState.themeMode == ThemeMode.Dark -> ColorSchemeMode.MonetDark
        appState.themeMode == ThemeMode.Light -> ColorSchemeMode.Light
        appState.themeMode == ThemeMode.Dark -> ColorSchemeMode.Dark
        else -> ColorSchemeMode.System
    }

    val controller = remember(colorSchemeMode) {
        ThemeController(colorSchemeMode = colorSchemeMode)
    }

    MiuixTheme(controller = controller) {
        LiquidGlassTheme(
            darkTheme = resolvedDark,
            opticalConfig = appState.opticalConfig
        ) {
            content(resolvedDark)
        }
    }
}

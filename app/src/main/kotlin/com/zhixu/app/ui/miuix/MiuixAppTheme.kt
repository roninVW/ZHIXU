package com.zhixu.app.ui.miuix

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.zhixu.app.core.AppState
import com.zhixu.app.core.ThemeMode
import com.zhixu.app.ui.adaptive.AppUiThemeStore
import com.zhixu.app.ui.adaptive.AppUiThemeStyle
import com.zhixu.app.ui.adaptive.LocalUiThemeStyle
import com.zhixu.app.ui.theme.LiquidGlassTheme
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.glasmioColorScheme
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Unified theme wrapper bridging MIUIX, Glasmio Liquid Glass (when switchable Liquid Glass theme
 * is enabled on API 31+), and LiquidGlassTheme (for the floating Liquid Glass Dock).
 */
@Composable
fun HybridAppTheme(
    appState: AppState,
    content: @Composable (resolvedDark: Boolean) -> Unit
) {
    val context = LocalContext.current
    remember(context) { AppUiThemeStore.ensureInitialized(context) }
    val requestedStyle by AppUiThemeStore.styleState.collectAsState()
    val effectiveStyle = remember(requestedStyle) {
        AppUiThemeStore.resolveEffectiveStyle(requestedStyle)
    }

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

    CompositionLocalProvider(LocalUiThemeStyle provides effectiveStyle) {
        MiuixTheme(controller = controller) {
            LiquidGlassTheme(
                darkTheme = resolvedDark,
                opticalConfig = appState.opticalConfig
            ) {
                if (effectiveStyle == AppUiThemeStyle.LIQUID_GLASS) {
                    val accent = if (appState.useMonetColor) {
                        MiuixTheme.colorScheme.primary
                    } else {
                        if (resolvedDark) androidx.compose.ui.graphics.Color(0xFF0A84FF)
                        else androidx.compose.ui.graphics.Color(0xFF007AFF)
                    }
                    GlasmioTheme(
                        isDark = resolvedDark,
                        colorScheme = glasmioColorScheme(isDark = resolvedDark, accent = accent),
                        appearance = GlassAppearance(
                            liquidGlassEnabled = true,
                            reduceTransparency = false
                        )
                    ) {
                        content(resolvedDark)
                    }
                } else {
                    content(resolvedDark)
                }
            }
        }
    }
}

package com.zhixu.app.ui.adaptive

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Switchable application UI component & material theme:
 * - [MIUIX]: Original HyperOS / MIUIX cards, preferences, controls & dialogs.
 * - [LIQUID_GLASS]: Glasmio iOS Liquid Glass components enhanced with Kyant0-style
 *   interactive button touch feedback (requires Android 12 / API 31+; safely falls back
 *   to [MIUIX] on older Android releases).
 */
enum class AppUiThemeStyle(
    val storageKey: String,
    val label: String,
    val description: String
) {
    MIUIX(
        storageKey = "miuix",
        label = "MIUIX",
        description = "经典圆角卡片与轻快控件"
    ),
    LIQUID_GLASS(
        storageKey = "liquid_glass",
        label = "液态玻璃",
        description = "Glasmio 液态玻璃组件与弹性触控反馈"
    );

    companion object {
        fun fromStorageKey(key: String?): AppUiThemeStyle =
            entries.firstOrNull { it.storageKey == key } ?: MIUIX
    }
}

/**
 * Persistent store for the user's selected [AppUiThemeStyle].
 * Thread-safe, lightweight SharedPreferences storage with automatic API 31+ guard.
 */
object AppUiThemeStore {
    private const val PREFS_NAME = "app_ui_theme_style_prefs_v1"
    private const val KEY_UI_THEME_STYLE = "ui_theme_style"

    /** Glasmio requires Android 12 (API 31) RenderEffect support. */
    const val MIN_LIQUID_GLASS_API: Int = Build.VERSION_CODES.S

    @Volatile
    private var initialized: Boolean = false

    private val _styleState = MutableStateFlow(AppUiThemeStyle.MIUIX)
    val styleState: StateFlow<AppUiThemeStyle> = _styleState.asStateFlow()

    fun isLiquidGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= MIN_LIQUID_GLASS_API

    fun resolveEffectiveStyle(
        requested: AppUiThemeStyle,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): AppUiThemeStyle {
        return if (requested == AppUiThemeStyle.LIQUID_GLASS && !isLiquidGlassSupported(sdkInt)) {
            AppUiThemeStyle.MIUIX
        } else {
            requested
        }
    }

    fun ensureInitialized(context: Context): AppUiThemeStyle {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val saved = AppUiThemeStyle.fromStorageKey(prefs.getString(KEY_UI_THEME_STYLE, null))
                    _styleState.value = resolveEffectiveStyle(saved)
                    initialized = true
                }
            }
        }
        return _styleState.value
    }

    fun setStyle(context: Context, style: AppUiThemeStyle): AppUiThemeStyle {
        val effective = resolveEffectiveStyle(style)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_UI_THEME_STYLE, effective.storageKey).apply()
        initialized = true
        _styleState.value = effective
        return effective
    }
}

val LocalUiThemeStyle = compositionLocalOf { AppUiThemeStyle.MIUIX }

val isLiquidGlassTheme: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalUiThemeStyle.current == AppUiThemeStyle.LIQUID_GLASS

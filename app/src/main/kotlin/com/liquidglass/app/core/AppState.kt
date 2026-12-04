package com.liquidglass.app.core

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.liquidglass.app.navigation.AppDestination

enum class ThemeMode(val label: String) {
    System("跟随系统"),
    Light("浅色模式"),
    Dark("深色模式")
}

enum class ScheduleViewMode(val label: String) {
    Traditional("传统课表"),
    WeeklyCalendar("日历周视图")
}

enum class AmbientStyle(val label: String, val description: String) {
    Aurora("极光流彩", "柔和高饱和渐变，突出棱镜折射"),
    Ocean("深海晴岚", "清透蓝青层次，还原 iOS 质感"),
    Sunset("暮光琥珀", "暖调光晕与冷色边缘碰撞"),
    Graphite("石墨曜影", "克制低饱和极简光影")
}

@Immutable
data class GlassOpticalConfig(
    val refractionIntensity: Float = 1f,
    val blurIntensity: Float = 1f,
    val chromaticAberrationEnabled: Boolean = true
)

@Stable
class AppState(
    initialDestination: AppDestination = AppDestination.Schedule,
    initialDarkTheme: Boolean = false
) {
    var currentDestination by mutableStateOf(initialDestination)
    var themeMode by mutableStateOf(if (initialDarkTheme) ThemeMode.Dark else ThemeMode.System)
    var useMonetColor by mutableStateOf(false)
    var isDarkTheme by mutableStateOf(initialDarkTheme)

    // Schedule view mode remembered across page switches
    var scheduleViewMode by mutableStateOf(ScheduleViewMode.WeeklyCalendar)

    // Dock Liquid Glass optical tuning (still live-configurable in Settings!)
    var ambientStyle by mutableStateOf(AmbientStyle.Aurora)
    var refractionScale by mutableFloatStateOf(1f)
    var blurScale by mutableFloatStateOf(1f)
    var chromaticAberrationEnabled by mutableStateOf(true)

    val opticalConfig: GlassOpticalConfig
        get() = GlassOpticalConfig(
            refractionIntensity = refractionScale,
            blurIntensity = blurScale,
            chromaticAberrationEnabled = chromaticAberrationEnabled
        )
}

@Composable
fun rememberAppState(
    initialDestination: AppDestination = AppDestination.Schedule,
    initialDarkTheme: Boolean = false
): AppState {
    return remember {
        AppState(
            initialDestination = initialDestination,
            initialDarkTheme = initialDarkTheme
        )
    }
}

val LocalAppState = staticCompositionLocalOf<AppState> {
    error("LocalAppState not provided")
}

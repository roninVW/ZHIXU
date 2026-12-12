package com.zhixu.app.feature.schedule.widget

import android.content.Context

/**
 * Text readability overlay mode applied strictly to custom background images on the desktop
 * schedule widget (foreground text, accent bar, and icons are never blurred):
 * - [GRADIENT_ALPHA]: Left-to-right weakening translucent scrim (classic high-contrast fade).
 * - [PROGRESSIVE_BLUR]: Left-to-right weakening Gaussian blur on the background image itself,
 *   frosted behind left text and crystal clear across the right side.
 */
enum class WidgetTextScrimMode(
    val wire: String,
    val label: String,
    val summary: String
) {
    GRADIENT_ALPHA(
        wire = "gradient_alpha",
        label = "渐变透明度遮罩",
        summary = "背景从左向右平滑降低透明度，右侧清晰展示图片"
    ),
    PROGRESSIVE_BLUR(
        wire = "progressive_blur",
        label = "渐进式高斯模糊遮罩",
        summary = "仅模糊背景左侧文字区，向右平滑恢复清晰"
    );

    companion object {
        fun fromWire(wire: String?): WidgetTextScrimMode =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: GRADIENT_ALPHA
    }
}

/**
 * Independent persisted preferences for the desktop schedule App Widget ("知序课表").
 * Completely decoupled from course records and the in-app schedule screens.
 */
object ScheduleWidgetSettings {

    private const val PREFS_NAME = "schedule_widget_settings_v1"
    private const val KEY_TEXT_SCRIM_MODE = "text_scrim_mode"
    private const val KEY_PROGRESSIVE_BLUR_WIDTH = "progressive_blur_width"
    private const val KEY_HIDE_EMPTY_WEEKEND = "hide_empty_weekend"

    const val MIN_PROGRESSIVE_BLUR_WIDTH: Float = 0.30f
    const val MAX_PROGRESSIVE_BLUR_WIDTH: Float = 1.00f
    const val DEFAULT_PROGRESSIVE_BLUR_WIDTH: Float = 0.78f

    fun clampProgressiveBlurWidth(widthFraction: Float): Float {
        if (!widthFraction.isFinite()) return DEFAULT_PROGRESSIVE_BLUR_WIDTH
        return widthFraction.coerceIn(MIN_PROGRESSIVE_BLUR_WIDTH, MAX_PROGRESSIVE_BLUR_WIDTH)
    }

    fun getTextScrimMode(context: Context): WidgetTextScrimMode {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WidgetTextScrimMode.fromWire(prefs.getString(KEY_TEXT_SCRIM_MODE, null))
    }

    fun setTextScrimMode(context: Context, mode: WidgetTextScrimMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TEXT_SCRIM_MODE, mode.wire)
            .apply()
    }

    fun getProgressiveBlurWidth(context: Context): Float {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return clampProgressiveBlurWidth(
            prefs.getFloat(KEY_PROGRESSIVE_BLUR_WIDTH, DEFAULT_PROGRESSIVE_BLUR_WIDTH)
        )
    }

    fun setProgressiveBlurWidth(context: Context, widthFraction: Float) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_PROGRESSIVE_BLUR_WIDTH, clampProgressiveBlurWidth(widthFraction))
            .apply()
    }

    fun isHideEmptyWeekendEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_HIDE_EMPTY_WEEKEND, false)
    }

    fun setHideEmptyWeekendEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_EMPTY_WEEKEND, enabled)
            .apply()
    }
}

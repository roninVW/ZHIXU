package com.zhixu.app.feature.homework.geometric

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Display style modes for Homework cards.
 * Only affects Homework cards; never alters other pages or underlying homework data/logic.
 */
enum class HomeworkCardStyle(
    val wire: String,
    val label: String,
    val summary: String
) {
    DEFAULT(
        wire = "default",
        label = "默认风格",
        summary = "经典圆角卡片"
    ),
    GEOMETRIC(
        wire = "geometric",
        label = "几何风格",
        summary = "极简直角与状态动效"
    );

    companion object {
        fun fromWire(value: String?): HomeworkCardStyle =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Persists the user's [HomeworkCardStyle] preference in SharedPreferences and exposes a reactive
 * [StateFlow] so Settings and HomeworkScreen stay synchronized without recreating ViewModels.
 */
object HomeworkCardStyleStore {
    private const val PREFS_NAME = "homework_card_style_prefs_v1"
    private const val KEY_STYLE = "card_style"

    @Volatile
    private var initialized = false

    private val _styleState = MutableStateFlow(HomeworkCardStyle.DEFAULT)
    val styleState: StateFlow<HomeworkCardStyle> = _styleState.asStateFlow()

    fun ensureInitialized(context: Context): HomeworkCardStyle {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val saved = readStyle(context)
                    _styleState.value = saved
                    initialized = true
                }
            }
        }
        return _styleState.value
    }

    fun getStyle(context: Context): HomeworkCardStyle = ensureInitialized(context)

    fun setStyle(context: Context, style: HomeworkCardStyle) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_STYLE, style.wire).apply()
        initialized = true
        _styleState.value = style
    }

    private fun readStyle(context: Context): HomeworkCardStyle {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return HomeworkCardStyle.fromWire(prefs.getString(KEY_STYLE, HomeworkCardStyle.DEFAULT.wire))
    }
}

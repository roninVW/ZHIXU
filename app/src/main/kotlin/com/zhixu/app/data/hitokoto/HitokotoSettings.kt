package com.zhixu.app.data.hitokoto

import android.content.Context
import androidx.compose.runtime.Immutable

/**
 * Available Hitokoto quote-switching transition animations.
 * Preserves [WATER_SURFACE] as the original effect and adds [SHATTER_REASSEMBLE] ("击散重组").
 */
enum class HitokotoTransitionStyle(val id: String, val label: String) {
    WATER_SURFACE("water_surface", "水面沉浮"),
    SHATTER_REASSEMBLE("shatter_reassemble", "击散重组");

    companion object {
        val DEFAULT: HitokotoTransitionStyle = WATER_SURFACE

        fun fromId(raw: String?): HitokotoTransitionStyle =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

@Immutable
data class HitokotoSettings(
    val enabled: Boolean = true,
    val floatingEnabled: Boolean = true,
    val waterTransitionEnabled: Boolean = true,
    val transitionStyle: HitokotoTransitionStyle = HitokotoTransitionStyle.DEFAULT,
    val idleTitleTakeoverEnabled: Boolean = true,
    val autoRefreshEnabled: Boolean = true,
    val autoRefreshIntervalMinutes: Int = 1,
    val autoRefreshIntervalSeconds: Int = DEFAULT_AUTO_REFRESH_SECONDS,
    val autoRefreshIntervalCustomized: Boolean = false
) {
    /** Effective flags strictly respect the master switch [enabled]. */
    val effectiveFloating: Boolean get() = enabled && floatingEnabled
    val effectiveWaterTransition: Boolean get() = enabled && waterTransitionEnabled
    val effectiveTransitionEnabled: Boolean get() = enabled && waterTransitionEnabled
    val effectiveShatterTransition: Boolean
        get() = effectiveTransitionEnabled && transitionStyle == HitokotoTransitionStyle.SHATTER_REASSEMBLE
    val effectiveIdleTakeover: Boolean get() = enabled && idleTitleTakeoverEnabled
    val effectiveAutoRefresh: Boolean get() = enabled && autoRefreshEnabled

    val safeAutoRefreshIntervalMinutes: Int
        get() = autoRefreshIntervalMinutes.coerceIn(MIN_AUTO_REFRESH_MINUTES, MAX_AUTO_REFRESH_MINUTES)

    val safeAutoRefreshIntervalSeconds: Int
        get() = autoRefreshIntervalSeconds.coerceIn(MIN_AUTO_REFRESH_SECONDS, MAX_AUTO_REFRESH_SECONDS)

    val autoRefreshIntervalMillis: Long
        get() = safeAutoRefreshIntervalSeconds * 1_000L

    fun formatAutoRefreshInterval(): String = formatIntervalSeconds(safeAutoRefreshIntervalSeconds)

    companion object {
        const val DEFAULT_AUTO_REFRESH_SECONDS = 30
        const val MIN_AUTO_REFRESH_SECONDS = 5
        const val MAX_AUTO_REFRESH_SECONDS = 180 * 60

        const val LEGACY_DEFAULT_AUTO_REFRESH_MINUTES = 5
        const val DEFAULT_AUTO_REFRESH_MINUTES = 5
        const val MIN_AUTO_REFRESH_MINUTES = 1
        const val MAX_AUTO_REFRESH_MINUTES = 180

        fun formatIntervalSeconds(seconds: Int): String {
            val safe = seconds.coerceIn(MIN_AUTO_REFRESH_SECONDS, MAX_AUTO_REFRESH_SECONDS)
            return when {
                safe < 60 -> "$safe 秒"
                safe % 60 == 0 -> "${safe / 60} 分钟"
                else -> "${safe / 60} 分 ${safe % 60} 秒"
            }
        }
    }
}

@Immutable
data class HitokotoQuote(
    val id: String,
    val text: String,
    val from: String = "",
    val fromWho: String = "",
    val type: String = ""
) {
    fun formatAttribution(): String {
        val parts = buildList {
            if (fromWho.isNotBlank()) add(fromWho.trim())
            if (from.isNotBlank()) add("《${from.trim()}》")
        }
        return if (parts.isEmpty()) "" else "—— ${parts.joinToString(" · ")}"
    }

    /** Always produces a readable attribution line (even when both API author/source fields are empty). */
    fun formatDisplayAttribution(): String =
        formatAttribution().ifBlank { "—— 佚名" }
}

class HitokotoSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): HitokotoSettings {
        val customized = prefs.getBoolean(KEY_AUTO_REFRESH_CUSTOMIZED, false)
        val storedSeconds: Int
        val isCustomized: Boolean
        if (prefs.contains(KEY_AUTO_REFRESH_INTERVAL_SEC)) {
            storedSeconds = prefs.getInt(
                KEY_AUTO_REFRESH_INTERVAL_SEC,
                HitokotoSettings.DEFAULT_AUTO_REFRESH_SECONDS
            )
            isCustomized = customized
        } else if (prefs.contains(KEY_AUTO_REFRESH_INTERVAL_MIN)) {
            val legacyMin = prefs.getInt(
                KEY_AUTO_REFRESH_INTERVAL_MIN,
                HitokotoSettings.LEGACY_DEFAULT_AUTO_REFRESH_MINUTES
            )
            // Preserve user's explicit legacy custom minute interval; otherwise adopt new 30s default
            if (legacyMin != HitokotoSettings.LEGACY_DEFAULT_AUTO_REFRESH_MINUTES) {
                storedSeconds = legacyMin * 60
                isCustomized = true
            } else {
                storedSeconds = HitokotoSettings.DEFAULT_AUTO_REFRESH_SECONDS
                isCustomized = false
            }
        } else {
            storedSeconds = HitokotoSettings.DEFAULT_AUTO_REFRESH_SECONDS
            isCustomized = false
        }

        val safeSeconds = storedSeconds.coerceIn(
            HitokotoSettings.MIN_AUTO_REFRESH_SECONDS,
            HitokotoSettings.MAX_AUTO_REFRESH_SECONDS
        )
        val derivedMinutes = ((safeSeconds + 59) / 60).coerceIn(
            HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
            HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
        )

        return HitokotoSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            floatingEnabled = prefs.getBoolean(KEY_FLOATING, true),
            waterTransitionEnabled = prefs.getBoolean(KEY_WATER_TRANSITION, true),
            transitionStyle = HitokotoTransitionStyle.fromId(prefs.getString(KEY_TRANSITION_STYLE, null)),
            idleTitleTakeoverEnabled = prefs.getBoolean(KEY_IDLE_TAKEOVER, true),
            autoRefreshEnabled = prefs.getBoolean(KEY_AUTO_REFRESH_ENABLED, true),
            autoRefreshIntervalMinutes = derivedMinutes,
            autoRefreshIntervalSeconds = safeSeconds,
            autoRefreshIntervalCustomized = isCustomized
        )
    }

    fun save(settings: HitokotoSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_FLOATING, settings.floatingEnabled)
            .putBoolean(KEY_WATER_TRANSITION, settings.waterTransitionEnabled)
            .putString(KEY_TRANSITION_STYLE, settings.transitionStyle.id)
            .putBoolean(KEY_IDLE_TAKEOVER, settings.idleTitleTakeoverEnabled)
            .putBoolean(KEY_AUTO_REFRESH_ENABLED, settings.autoRefreshEnabled)
            .putInt(KEY_AUTO_REFRESH_INTERVAL_MIN, settings.safeAutoRefreshIntervalMinutes)
            .putInt(KEY_AUTO_REFRESH_INTERVAL_SEC, settings.safeAutoRefreshIntervalSeconds)
            .putBoolean(KEY_AUTO_REFRESH_CUSTOMIZED, settings.autoRefreshIntervalCustomized)
            .apply()
    }

    fun loadLastQuote(): HitokotoQuote? {
        val text = prefs.getString(KEY_LAST_TEXT, null)?.trim().orEmpty()
        if (text.isEmpty()) return null
        return HitokotoQuote(
            id = prefs.getString(KEY_LAST_ID, "") ?: "",
            text = text,
            from = prefs.getString(KEY_LAST_FROM, "") ?: "",
            fromWho = prefs.getString(KEY_LAST_WHO, "") ?: "",
            type = prefs.getString(KEY_LAST_TYPE, "") ?: ""
        )
    }

    fun saveLastQuote(quote: HitokotoQuote) {
        if (quote.text.isBlank()) return
        prefs.edit()
            .putString(KEY_LAST_ID, quote.id)
            .putString(KEY_LAST_TEXT, quote.text)
            .putString(KEY_LAST_FROM, quote.from)
            .putString(KEY_LAST_WHO, quote.fromWho)
            .putString(KEY_LAST_TYPE, quote.type)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "hitokoto_settings_v1"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_FLOATING = "floating_enabled"
        private const val KEY_WATER_TRANSITION = "water_transition_enabled"
        private const val KEY_TRANSITION_STYLE = "transition_style"
        private const val KEY_IDLE_TAKEOVER = "idle_takeover_enabled"
        private const val KEY_AUTO_REFRESH_ENABLED = "auto_refresh_enabled"
        private const val KEY_AUTO_REFRESH_INTERVAL_MIN = "auto_refresh_interval_minutes"
        private const val KEY_AUTO_REFRESH_INTERVAL_SEC = "auto_refresh_interval_seconds"
        private const val KEY_AUTO_REFRESH_CUSTOMIZED = "auto_refresh_interval_customized"
        private const val KEY_LAST_ID = "last_quote_id"
        private const val KEY_LAST_TEXT = "last_quote_text"
        private const val KEY_LAST_FROM = "last_quote_from"
        private const val KEY_LAST_WHO = "last_quote_who"
        private const val KEY_LAST_TYPE = "last_quote_type"
    }
}

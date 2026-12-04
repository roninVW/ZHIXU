package com.liquidglass.app.data.hitokoto

import android.content.Context
import androidx.compose.runtime.Immutable

@Immutable
data class HitokotoSettings(
    val enabled: Boolean = true,
    val floatingEnabled: Boolean = true,
    val waterTransitionEnabled: Boolean = true,
    val idleTitleTakeoverEnabled: Boolean = true
) {
    /** Effective flags strictly respect the master switch [enabled]. */
    val effectiveFloating: Boolean get() = enabled && floatingEnabled
    val effectiveWaterTransition: Boolean get() = enabled && waterTransitionEnabled
    val effectiveIdleTakeover: Boolean get() = enabled && idleTitleTakeoverEnabled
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
}

class HitokotoSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): HitokotoSettings = HitokotoSettings(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        floatingEnabled = prefs.getBoolean(KEY_FLOATING, true),
        waterTransitionEnabled = prefs.getBoolean(KEY_WATER_TRANSITION, true),
        idleTitleTakeoverEnabled = prefs.getBoolean(KEY_IDLE_TAKEOVER, true)
    )

    fun save(settings: HitokotoSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_FLOATING, settings.floatingEnabled)
            .putBoolean(KEY_WATER_TRANSITION, settings.waterTransitionEnabled)
            .putBoolean(KEY_IDLE_TAKEOVER, settings.idleTitleTakeoverEnabled)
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
        private const val KEY_IDLE_TAKEOVER = "idle_takeover_enabled"
        private const val KEY_LAST_ID = "last_quote_id"
        private const val KEY_LAST_TEXT = "last_quote_text"
        private const val KEY_LAST_FROM = "last_quote_from"
        private const val KEY_LAST_WHO = "last_quote_who"
        private const val KEY_LAST_TYPE = "last_quote_type"
    }
}

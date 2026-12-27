package com.zhixu.app.data.homework.reminder

import android.content.Context
import com.zhixu.app.data.homework.TaskType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thread-safe, lightweight SharedPreferences store for [DeadlineReminderConfig], currently
 * registered [ScheduledDeadlineAlarm] entries, and deduplicated [SentDeadlineReminder] history.
 *
 * Strictly stores non-sensitive reminder state only (zero cookies, tokens, or credentials).
 */
object DeadlineReminderStore {
    private const val PREFS_NAME = "deadline_reminder_prefs_v1"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_HOMEWORK_ENABLED = "homework_enabled"
    private const val KEY_EXAM_ENABLED = "exam_enabled"
    private const val KEY_HOMEWORK_LEAD_MIN = "homework_lead_minutes"
    private const val KEY_EXAM_LEAD_MIN = "exam_lead_minutes"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val KEY_SCHEDULED_ALARMS_JSON = "scheduled_alarms_json"
    private const val KEY_SENT_REMINDERS_JSON = "sent_reminders_json"

    private val lock = Any()

    @Volatile
    private var loaded = false

    private val _configState = MutableStateFlow(DeadlineReminderConfig())
    val configState: StateFlow<DeadlineReminderConfig> = _configState.asStateFlow()

    private val _lastSummary = MutableStateFlow<DeadlineReminderSummary?>(null)
    val lastSummary: StateFlow<DeadlineReminderSummary?> = _lastSummary.asStateFlow()

    fun ensureLoaded(context: Context): DeadlineReminderConfig {
        if (!loaded) {
            synchronized(lock) {
                if (!loaded) {
                    val cfg = readConfigLocked(context)
                    _configState.value = cfg
                    loaded = true
                }
            }
        }
        return _configState.value
    }

    fun currentConfig(context: Context): DeadlineReminderConfig = ensureLoaded(context)

    fun saveConfig(context: Context, config: DeadlineReminderConfig): DeadlineReminderConfig {
        val sanitized = config.copy(
            homeworkLeadMinutes = config.safeHomeworkLeadMinutes,
            examLeadMinutes = config.safeExamLeadMinutes,
            updatedAt = System.currentTimeMillis()
        )
        synchronized(lock) {
            prefs(context).edit()
                .putBoolean(KEY_ENABLED, sanitized.enabled)
                .putBoolean(KEY_HOMEWORK_ENABLED, sanitized.homeworkEnabled)
                .putBoolean(KEY_EXAM_ENABLED, sanitized.examEnabled)
                .putInt(KEY_HOMEWORK_LEAD_MIN, sanitized.homeworkLeadMinutes)
                .putInt(KEY_EXAM_LEAD_MIN, sanitized.examLeadMinutes)
                .putLong(KEY_UPDATED_AT, sanitized.updatedAt)
                .apply()
            _configState.value = sanitized
            loaded = true
        }
        return sanitized
    }

    fun updateSummary(summary: DeadlineReminderSummary) {
        _lastSummary.value = summary
    }

    fun readScheduledAlarms(context: Context): List<ScheduledDeadlineAlarm> = synchronized(lock) {
        val raw = prefs(context).getString(KEY_SCHEDULED_ALARMS_JSON, null).orEmpty()
        if (raw.isBlank()) return@synchronized emptyList()
        runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<ScheduledDeadlineAlarm>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("k").trim()
                if (key.isEmpty()) continue
                out.add(
                    ScheduledDeadlineAlarm(
                        taskKey = key,
                        taskType = TaskType.fromWire(o.optString("t")),
                        requestCode = o.optInt("rc", 0),
                        triggerAtMillis = o.optLong("tr", 0L),
                        dueAtMillis = o.optLong("d", 0L),
                        leadMinutes = o.optInt("l", DeadlineReminderConfig.DEFAULT_HOMEWORK_LEAD_MINUTES)
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    fun writeScheduledAlarms(context: Context, alarms: List<ScheduledDeadlineAlarm>) = synchronized(lock) {
        val arr = JSONArray()
        for (a in alarms) {
            arr.put(
                JSONObject().apply {
                    put("k", a.taskKey)
                    put("t", a.taskType.wire)
                    put("rc", a.requestCode)
                    put("tr", a.triggerAtMillis)
                    put("d", a.dueAtMillis)
                    put("l", a.leadMinutes)
                }
            )
        }
        prefs(context).edit()
            .putString(KEY_SCHEDULED_ALARMS_JSON, arr.toString())
            .apply()
    }

    fun readSentFingerprints(context: Context): Set<String> = synchronized(lock) {
        readSentRecordsLocked(context).mapTo(HashSet()) { it.fingerprint }
    }

    /**
     * Atomically checks & records a sent reminder fingerprint.
     * Returns `true` if newly recorded (caller should post notification), or `false` if already sent.
     */
    fun markSentIfAbsent(context: Context, record: SentDeadlineReminder): Boolean = synchronized(lock) {
        val current = readSentRecordsLocked(context).toMutableList()
        if (current.any { it.fingerprint == record.fingerprint }) {
            return@synchronized false
        }
        current.add(record)
        writeSentRecordsLocked(context, current)
        true
    }

    fun pruneExpiredSent(context: Context, minDueAtMillis: Long) = synchronized(lock) {
        val current = readSentRecordsLocked(context)
        val kept = current.filter { it.dueAtMillis >= minDueAtMillis }
        if (kept.size != current.size) {
            writeSentRecordsLocked(context, kept)
        }
    }

    private fun readConfigLocked(context: Context): DeadlineReminderConfig {
        val p = prefs(context)
        return DeadlineReminderConfig(
            enabled = p.getBoolean(KEY_ENABLED, false),
            homeworkEnabled = p.getBoolean(KEY_HOMEWORK_ENABLED, true),
            examEnabled = p.getBoolean(KEY_EXAM_ENABLED, true),
            homeworkLeadMinutes = p.getInt(KEY_HOMEWORK_LEAD_MIN, DeadlineReminderConfig.DEFAULT_HOMEWORK_LEAD_MINUTES)
                .coerceIn(DeadlineReminderConfig.MIN_LEAD_MINUTES, DeadlineReminderConfig.MAX_LEAD_MINUTES),
            examLeadMinutes = p.getInt(KEY_EXAM_LEAD_MIN, DeadlineReminderConfig.DEFAULT_EXAM_LEAD_MINUTES)
                .coerceIn(DeadlineReminderConfig.MIN_LEAD_MINUTES, DeadlineReminderConfig.MAX_LEAD_MINUTES),
            updatedAt = p.getLong(KEY_UPDATED_AT, 0L)
        )
    }

    private fun readSentRecordsLocked(context: Context): List<SentDeadlineReminder> {
        val raw = prefs(context).getString(KEY_SENT_REMINDERS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<SentDeadlineReminder>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val fp = o.optString("fp").trim()
                if (fp.isEmpty()) continue
                out.add(
                    SentDeadlineReminder(
                        fingerprint = fp,
                        taskKey = o.optString("k"),
                        dueAtMillis = o.optLong("d", 0L),
                        leadMinutes = o.optInt("l", 0),
                        sentAtMillis = o.optLong("at", 0L)
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeSentRecordsLocked(context: Context, records: List<SentDeadlineReminder>) {
        val arr = JSONArray()
        for (r in records) {
            arr.put(
                JSONObject().apply {
                    put("fp", r.fingerprint)
                    put("k", r.taskKey)
                    put("d", r.dueAtMillis)
                    put("l", r.leadMinutes)
                    put("at", r.sentAtMillis)
                }
            )
        }
        prefs(context).edit()
            .putString(KEY_SENT_REMINDERS_JSON, arr.toString())
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

package com.zhixu.app.data.schedule.maintenance

import android.content.Context
import android.content.SharedPreferences
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent state store for background schedule sync and credential maintenance.
 *
 * Security guarantee: ONLY stores redacted status labels, health enums, timestamps, course
 * fingerprints, and user config. Raw cookies, bearer tokens, or credentials are NEVER written here.
 */
object ScheduleMaintenanceStore {
    private const val PREFS_NAME = "schedule_maintenance_prefs_v1"

    private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
    private const val KEY_INTERVAL_HOURS = "interval_hours"
    private const val KEY_PAUSED_DUE_TO_EXPIRY = "paused_due_to_expiry"
    private const val KEY_ACTIVE_SOURCE_ID = "active_source_id"
    private const val KEY_CREDENTIAL_HEALTH = "credential_health"
    private const val KEY_CREDENTIAL_DETAIL = "credential_detail"
    private const val KEY_TOKEN_EXPIRES_AT = "token_expires_at"
    private const val KEY_LAST_SYNC_AT = "last_sync_at"
    private const val KEY_LAST_SYNC_OUTCOME = "last_sync_outcome"
    private const val KEY_LAST_SYNC_SUMMARY = "last_sync_summary"
    private const val KEY_NEXT_SCHEDULED_AT = "next_scheduled_at"
    private const val KEY_LAST_COURSE_FINGERPRINT = "last_course_fingerprint"
    private const val KEY_EXPIRY_ALERT_PENDING = "expiry_alert_pending"
    private const val KEY_EXPIRY_NOTIFIED_AT = "expiry_notified_at"

    private val lock = Any()
    @Volatile private var initialized = false
    private val _snapshot = MutableStateFlow(ScheduleMaintenanceSnapshot())
    val snapshot: StateFlow<ScheduleMaintenanceSnapshot> = _snapshot.asStateFlow()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun ensureLoaded(context: Context): ScheduleMaintenanceSnapshot {
        if (initialized) return _snapshot.value
        synchronized(lock) {
            if (initialized) return _snapshot.value
            val loaded = readFromPrefs(prefs(context))
            _snapshot.value = loaded
            initialized = true
            return loaded
        }
    }

    fun current(context: Context): ScheduleMaintenanceSnapshot = ensureLoaded(context)

    fun update(
        context: Context,
        transform: (ScheduleMaintenanceSnapshot) -> ScheduleMaintenanceSnapshot
    ): ScheduleMaintenanceSnapshot {
        synchronized(lock) {
            if (!initialized) {
                _snapshot.value = readFromPrefs(prefs(context))
                initialized = true
            }
            val prev = _snapshot.value
            val next = transform(prev)
            if (next != prev) {
                _snapshot.value = next
                writeToPrefs(prefs(context), next)
            }
            return next
        }
    }

    fun setRunning(context: Context, running: Boolean) {
        synchronized(lock) {
            if (!initialized) {
                _snapshot.value = readFromPrefs(prefs(context))
                initialized = true
            }
            val prev = _snapshot.value
            if (prev.isRunning != running) {
                _snapshot.value = prev.copy(isRunning = running)
            }
        }
    }

    private fun readFromPrefs(sp: SharedPreferences): ScheduleMaintenanceSnapshot {
        val config = ScheduleMaintenanceConfig(
            autoSyncEnabled = sp.getBoolean(KEY_AUTO_SYNC_ENABLED, true),
            intervalHours = sp.getInt(KEY_INTERVAL_HOURS, ScheduleMaintenanceConfig.DEFAULT_INTERVAL_HOURS)
                .coerceIn(ScheduleMaintenanceConfig.MIN_INTERVAL_HOURS, ScheduleMaintenanceConfig.MAX_INTERVAL_HOURS),
            pausedDueToExpiry = sp.getBoolean(KEY_PAUSED_DUE_TO_EXPIRY, false)
        )
        val health = runCatching {
            CredentialHealthState.valueOf(sp.getString(KEY_CREDENTIAL_HEALTH, CredentialHealthState.UNKNOWN.name).orEmpty())
        }.getOrDefault(CredentialHealthState.UNKNOWN)
        val outcome = runCatching {
            SyncOutcomeCategory.valueOf(sp.getString(KEY_LAST_SYNC_OUTCOME, SyncOutcomeCategory.IDLE.name).orEmpty())
        }.getOrDefault(SyncOutcomeCategory.IDLE)

        return ScheduleMaintenanceSnapshot(
            config = config,
            activeSourceId = sp.getString(KEY_ACTIVE_SOURCE_ID, ScheduleSchoolSource.CAMPUS_PORTAL.id)
                ?: ScheduleSchoolSource.CAMPUS_PORTAL.id,
            credentialHealth = health,
            credentialDetail = sp.getString(KEY_CREDENTIAL_DETAIL, "尚未检查凭证状态") ?: "尚未检查凭证状态",
            tokenExpiresAtMillis = sp.getLong(KEY_TOKEN_EXPIRES_AT, 0L),
            lastSyncAtMillis = sp.getLong(KEY_LAST_SYNC_AT, 0L),
            lastSyncOutcome = outcome,
            lastSyncSummary = sp.getString(KEY_LAST_SYNC_SUMMARY, "尚未执行后台同步") ?: "尚未执行后台同步",
            nextScheduledAtMillis = sp.getLong(KEY_NEXT_SCHEDULED_AT, 0L),
            lastCourseFingerprint = sp.getString(KEY_LAST_COURSE_FINGERPRINT, "").orEmpty(),
            expiryAlertPending = sp.getBoolean(KEY_EXPIRY_ALERT_PENDING, false),
            expiryNotificationSentAtMillis = sp.getLong(KEY_EXPIRY_NOTIFIED_AT, 0L),
            isRunning = false
        )
    }

    private fun writeToPrefs(sp: SharedPreferences, snap: ScheduleMaintenanceSnapshot) {
        sp.edit()
            .putBoolean(KEY_AUTO_SYNC_ENABLED, snap.config.autoSyncEnabled)
            .putInt(KEY_INTERVAL_HOURS, snap.config.effectiveIntervalHours)
            .putBoolean(KEY_PAUSED_DUE_TO_EXPIRY, snap.config.pausedDueToExpiry)
            .putString(KEY_ACTIVE_SOURCE_ID, snap.activeSourceId)
            .putString(KEY_CREDENTIAL_HEALTH, snap.credentialHealth.name)
            .putString(KEY_CREDENTIAL_DETAIL, snap.credentialDetail)
            .putLong(KEY_TOKEN_EXPIRES_AT, snap.tokenExpiresAtMillis)
            .putLong(KEY_LAST_SYNC_AT, snap.lastSyncAtMillis)
            .putString(KEY_LAST_SYNC_OUTCOME, snap.lastSyncOutcome.name)
            .putString(KEY_LAST_SYNC_SUMMARY, snap.lastSyncSummary)
            .putLong(KEY_NEXT_SCHEDULED_AT, snap.nextScheduledAtMillis)
            .putString(KEY_LAST_COURSE_FINGERPRINT, snap.lastCourseFingerprint)
            .putBoolean(KEY_EXPIRY_ALERT_PENDING, snap.expiryAlertPending)
            .putLong(KEY_EXPIRY_NOTIFIED_AT, snap.expiryNotificationSentAtMillis)
            .apply()
    }
}

package com.zhixu.app.data.schedule.maintenance

import androidx.compose.runtime.Immutable
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Five canonical credential health states surfaced in settings and alerts.
 */
enum class CredentialHealthState(val label: String) {
    VALID("有效"),
    EXPIRING_SOON("即将过期"),
    EXPIRED("已过期"),
    VERIFY_FAILED("验证失败"),
    UNKNOWN("未知")
}

/**
 * Categorized outcome of the latest background or foreground schedule maintenance run.
 */
enum class SyncOutcomeCategory(val label: String) {
    IDLE("尚未执行"),
    SUCCESS_UPDATED("同步成功（已更新）"),
    SUCCESS_UNCHANGED("同步成功（无变化）"),
    TOKEN_RENEWED("凭证已自动续期并同步"),
    CREDENTIAL_EXPIRED("凭证已过期"),
    NETWORK_ERROR("网络异常"),
    SERVER_ERROR("服务端异常"),
    PARSE_ERROR("数据解析异常"),
    UNAUTHORIZED("未配置凭证"),
    SKIPPED_EXPIRED_PAUSED("已暂停（待重新授权）")
}

/**
 * Trigger origin used to distinguish periodic WorkManager runs from foreground manual/startup runs.
 */
enum class MaintenanceTrigger {
    PERIODIC_WORKER,
    IMMEDIATE_MANUAL,
    STARTUP_CHECK,
    POST_CREDENTIAL_RECOVERY
}

/**
 * User-configurable periodic maintenance settings (persisted in SharedPreferences).
 */
@Immutable
data class ScheduleMaintenanceConfig(
    val autoSyncEnabled: Boolean = true,
    val intervalHours: Int = DEFAULT_INTERVAL_HOURS,
    val pausedDueToExpiry: Boolean = false
) {
    val effectiveIntervalHours: Int
        get() = intervalHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)

    companion object {
        const val DEFAULT_INTERVAL_HOURS: Int = 3
        const val MIN_INTERVAL_HOURS: Int = 1
        const val MAX_INTERVAL_HOURS: Int = 24
        val INTERVAL_HOUR_OPTIONS: List<Int> = listOf(1, 2, 3, 6, 12, 24)

        fun formatIntervalLabel(hours: Int): String = when (hours) {
            DEFAULT_INTERVAL_HOURS -> "每 $hours 小时（默认）"
            else -> "每 $hours 小时"
        }
    }
}

/**
 * Redacted, UI-safe snapshot of background schedule sync & credential maintenance state.
 * Never holds raw cookies, bearer tokens, or passwords.
 */
@Immutable
data class ScheduleMaintenanceSnapshot(
    val config: ScheduleMaintenanceConfig = ScheduleMaintenanceConfig(),
    val activeSourceId: String = ScheduleSchoolSource.CAMPUS_PORTAL.id,
    val credentialHealth: CredentialHealthState = CredentialHealthState.UNKNOWN,
    val credentialDetail: String = "尚未检查凭证状态",
    val tokenExpiresAtMillis: Long = 0L,
    val lastSyncAtMillis: Long = 0L,
    val lastSyncOutcome: SyncOutcomeCategory = SyncOutcomeCategory.IDLE,
    val lastSyncSummary: String = "尚未执行后台同步",
    val nextScheduledAtMillis: Long = 0L,
    val lastCourseFingerprint: String = "",
    val expiryAlertPending: Boolean = false,
    val expiryNotificationSentAtMillis: Long = 0L,
    val isRunning: Boolean = false
) {
    val activeSource: ScheduleSchoolSource
        get() = ScheduleSchoolSource.fromId(activeSourceId)
}

/**
 * Pure, JVM-testable business rules for credential health classification, error separation,
 * incremental course fingerprinting, and notification deduplication.
 */
object ScheduleMaintenancePolicy {
    /** Treat JWT tokens with <= 6 hours left as "expiring soon". */
    const val EXPIRING_SOON_WINDOW_MS: Long = 6L * 60L * 60L * 1000L

    /** Minimum cooldown between duplicate expiry notifications during the same expiry episode. */
    const val EXPIRY_NOTIFICATION_COOLDOWN_MS: Long = 12L * 60L * 60L * 1000L

    /** Coalescing window to prevent startup / worker / manual duplicate runs within 90 seconds. */
    const val DUPLICATE_TRIGGER_COALESCE_MS: Long = 90_000L

    /** Bounded exponential retry attempts for transient network/server errors in WorkManager. */
    const val MAX_WORKER_RETRY_ATTEMPTS: Int = 2

    /**
     * Strictly separates authentication failures (401 / 403 / login redirect) from transient
     * network or 5xx server failures so temporary outages NEVER trigger false expiry alerts.
     */
    fun classifyHttpStatus(statusCode: Int?): SyncOutcomeCategory = when {
        statusCode == 401 || statusCode == 403 -> SyncOutcomeCategory.CREDENTIAL_EXPIRED
        statusCode != null && statusCode in 300..399 -> SyncOutcomeCategory.CREDENTIAL_EXPIRED
        statusCode != null && statusCode >= 500 -> SyncOutcomeCategory.SERVER_ERROR
        statusCode != null && statusCode in 400..499 -> SyncOutcomeCategory.SERVER_ERROR
        else -> SyncOutcomeCategory.NETWORK_ERROR
    }

    /**
     * Evaluates the user-facing [CredentialHealthState] from local metadata and latest check result.
     */
    fun evaluateCredentialHealth(
        source: ScheduleSchoolSource,
        portalCredentials: PortalCredentials?,
        hasChaoxingCookie: Boolean,
        confirmedExpired: Boolean,
        lastVerifyFailed: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): CredentialHealthState {
        if (confirmedExpired) return CredentialHealthState.EXPIRED

        return when (source) {
            ScheduleSchoolSource.CAMPUS_PORTAL -> {
                if (portalCredentials == null || !portalCredentials.isUsableForApi) {
                    return CredentialHealthState.UNKNOWN
                }
                val meta = portalCredentials.toSafeMetadata(nowMillis)
                if (meta.isLocallyExpired) {
                    return CredentialHealthState.EXPIRED
                }
                if (lastVerifyFailed) {
                    return CredentialHealthState.VERIFY_FAILED
                }
                val exp = meta.jwtExpiresAtMillis
                if (exp != null && (exp - nowMillis) <= EXPIRING_SOON_WINDOW_MS) {
                    CredentialHealthState.EXPIRING_SOON
                } else {
                    CredentialHealthState.VALID
                }
            }

            ScheduleSchoolSource.CHAOXING_KB -> {
                if (!hasChaoxingCookie) {
                    CredentialHealthState.UNKNOWN
                } else if (lastVerifyFailed) {
                    CredentialHealthState.VERIFY_FAILED
                } else {
                    CredentialHealthState.VALID
                }
            }
        }
    }

    /**
     * Deduplicates background expiry notifications so repeated failures or worker triggers never spam.
     */
    fun shouldSendExpiryNotification(
        expiryNotificationSentAtMillis: Long,
        nowMillis: Long,
        cooldownMs: Long = EXPIRY_NOTIFICATION_COOLDOWN_MS
    ): Boolean {
        if (expiryNotificationSentAtMillis <= 0L) return true
        return (nowMillis - expiryNotificationSentAtMillis) >= cooldownMs
    }

    /**
     * Returns true if a non-manual trigger (startup / periodic worker) fired too soon after an
     * already-completed sync and should be coalesced.
     */
    fun shouldCoalesceTrigger(
        trigger: MaintenanceTrigger,
        lastSyncAtMillis: Long,
        nowMillis: Long,
        minSpacingMs: Long = DUPLICATE_TRIGGER_COALESCE_MS
    ): Boolean {
        if (trigger == MaintenanceTrigger.IMMEDIATE_MANUAL || trigger == MaintenanceTrigger.POST_CREDENTIAL_RECOVERY) {
            return false
        }
        if (lastSyncAtMillis <= 0L) return false
        return (nowMillis - lastSyncAtMillis) in 0 until minSpacingMs
    }

    /**
     * Computes a deterministic SHA-256 fingerprint over all semantically relevant course fields
     * so unchanged remote sync payloads skip disk writes and full UI invalidations.
     */
    fun computeCoursesFingerprint(courses: List<CourseItem>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val canonical = courses.sortedWith(
            compareBy<CourseItem>(
                { it.effectiveProviderId },
                { it.remoteId.orEmpty() },
                { it.id },
                { it.dayOfWeek },
                { it.startMinute },
                { it.endMinute },
                { it.startDate.orEmpty() }
            )
        )
        for (c in canonical) {
            val line = buildString {
                append(c.id).append('|')
                append(c.remoteId.orEmpty()).append('|')
                append(c.effectiveProviderId).append('|')
                append(c.source.name).append('|')
                append(c.title).append('|')
                append(c.location).append('|')
                append(c.teacher).append('|')
                append(c.dayOfWeek).append('|')
                append(c.startMinute).append('-').append(c.endMinute).append('|')
                append(c.startSection ?: -1).append('-').append(c.endSection ?: -1).append('|')
                append(c.startWeek).append('-').append(c.endWeek).append('|')
                append(c.activeWeeks.joinToString(",")).append('|')
                append(c.startDate.orEmpty()).append('|')
                append(c.endDate.orEmpty()).append('|')
                append(c.sourceMonthKey.orEmpty()).append('|')
                append(c.resolvedSubjectCategory).append('\n')
            }
            digest.update(line.toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Pure retry decision for WorkManager: retries transient network/server failures up to
     * [MAX_WORKER_RETRY_ATTEMPTS] times, never retries confirmed credential expiry or missing credentials.
     */
    fun shouldWorkerRetry(outcome: SyncOutcomeCategory, runAttemptCount: Int): Boolean {
        if (runAttemptCount >= MAX_WORKER_RETRY_ATTEMPTS) return false
        return outcome == SyncOutcomeCategory.NETWORK_ERROR || outcome == SyncOutcomeCategory.SERVER_ERROR
    }

    fun formatTimestamp(millis: Long): String {
        if (millis <= 0L) return "尚未记录"
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
    }
}

package com.zhixu.app.data.schedule.reminder

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.ScheduledCourseAlarmEntity
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Calendar

data class ReminderScheduleSummary(
    val enabled: Boolean,
    val leadMinutes: Int,
    val scheduledCount: Int,
    val usedInexactFallback: Boolean,
    val hasNotificationPermission: Boolean,
    val canScheduleExactAlarms: Boolean
)

/**
 * Event-driven course reminder scheduler powered by Android [AlarmManager] (ZERO periodic polling):
 * - Computes trigger timestamps strictly from each school's independent [ScheduleTimeConfigState]
 *   via [ScheduleOccurrenceResolver].
 * - Assigns each course instance a deterministic unique requestCode & Intent data URI so
 *   simultaneous/conflicting courses NEVER overwrite each other.
 * - Uses exact alarms (`setExactAndAllowWhileIdle`) when permitted on API 31+, and gracefully
 *   degrades to `setAndAllowWhileIdle` with clear status feedback when exact alarm permission is off.
 * - Schedules one lightweight daily rollover alarm at 00:05 to keep future alarms populated across
 *   weeks without background polling.
 */
object CourseReminderScheduler {

    const val CHANNEL_ID = "zhixu_course_reminder"
    const val CHANNEL_NAME = "课程上课提醒"
    const val CHANNEL_DESCRIPTION = "在上课前按设定的提前时间发送课程提醒通知"

    const val ACTION_TRIGGER_REMINDER = "com.zhixu.app.reminder.ACTION_TRIGGER"
    const val ACTION_DAILY_ROLLOVER = "com.zhixu.app.reminder.ACTION_DAILY_ROLLOVER"

    const val EXTRA_INSTANCE_KEY = "extra_instance_key"
    const val EXTRA_COURSE_ID = "extra_course_id"
    const val EXTRA_COURSE_TITLE = "extra_course_title"
    const val EXTRA_COURSE_LOCATION = "extra_course_location"
    const val EXTRA_TIME_RANGE = "extra_time_range"
    const val EXTRA_START_MILLIS = "extra_start_millis"
    const val EXTRA_LEAD_MINUTES = "extra_lead_minutes"

    const val MIN_LEAD_MINUTES = 1
    const val MAX_LEAD_MINUTES = 180
    private const val MAX_SCHEDULED_ALARMS = 64
    private const val HORIZON_DAYS = 14
    private const val DAILY_ROLLOVER_REQUEST_CODE = 0x5A720001
    private const val TRIGGERED_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = CHANNEL_DESCRIPTION
            enableVibration(true)
            setShowBadge(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    fun buildExactAlarmSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Deterministic positive 31-bit request code / notification ID derived from [instanceKey]
     * using SHA-256 so simultaneous or conflicting courses never collide.
     */
    fun stableRequestCode(instanceKey: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(instanceKey.toByteArray(Charsets.UTF_8))
        val raw = ((digest[0].toInt() and 0xFF) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return (raw and 0x7FFFFFFF).coerceAtLeast(1000)
    }

    fun stableNotificationId(instanceKey: String): Int {
        return 20000 + (stableRequestCode(instanceKey) % 500_000)
    }

    /**
     * Pure planner used both in production scheduling and unit tests to compute exact alarm plans
     * without duplicating schedule logic.
     */
    fun planAlarms(
        occurrences: List<ResolvedCourseOccurrence>,
        leadMinutes: Int,
        nowMillis: Long,
        alreadyTriggeredKeys: Set<String>,
        maxAlarms: Int = MAX_SCHEDULED_ALARMS
    ): List<Pair<ResolvedCourseOccurrence, Long>> {
        val leadMs = leadMinutes.coerceIn(MIN_LEAD_MINUTES, MAX_LEAD_MINUTES) * 60_000L
        val planned = ArrayList<Pair<ResolvedCourseOccurrence, Long>>()
        val seenKeys = HashSet<String>()
        for (occ in occurrences) {
            if (occ.isAllDay) continue
            if (!seenKeys.add(occ.instanceKey)) continue
            if (occ.instanceKey in alreadyTriggeredKeys) continue
            val triggerAt = occ.startMillis - leadMs
            if (triggerAt <= nowMillis) continue
            planned.add(occ to triggerAt)
            if (planned.size >= maxAlarms) break
        }
        return planned
    }

    suspend fun saveConfigAndReschedule(
        context: Context,
        enabled: Boolean,
        leadMinutes: Int
    ): ReminderScheduleSummary = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val safeLead = leadMinutes.coerceIn(MIN_LEAD_MINUTES, MAX_LEAD_MINUTES)
        val dao = HomeworkDatabase.getInstance(appContext).dao()
        dao.upsertReminderConfig(
            CourseReminderConfigEntity(
                id = 1,
                enabled = enabled,
                leadMinutes = safeLead,
                updatedAt = System.currentTimeMillis()
            )
        )
        rescheduleAllInternal(appContext, dao)
    }

    suspend fun rescheduleAll(context: Context): ReminderScheduleSummary = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val dao = HomeworkDatabase.getInstance(appContext).dao()
        rescheduleAllInternal(appContext, dao)
    }

    private suspend fun rescheduleAllInternal(
        context: Context,
        dao: HomeworkDao
    ): ReminderScheduleSummary {
        ensureNotificationChannel(context)
        val nowMillis = System.currentTimeMillis()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

        // 1. Cancel every previously scheduled course alarm cleanly
        val oldAlarms = dao.allScheduledAlarms()
        if (alarmManager != null) {
            for (old in oldAlarms) {
                val pi = buildTriggerPendingIntent(
                    context = context,
                    instanceKey = old.instanceKey,
                    requestCode = old.requestCode,
                    courseId = old.courseId,
                    title = "",
                    location = "",
                    timeRange = "",
                    startMillis = old.startTimeMillis,
                    leadMinutes = 15,
                    flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) {
                    alarmManager.cancel(pi)
                    pi.cancel()
                }
            }
            cancelDailyRollover(context, alarmManager)
        }
        dao.clearAllScheduledAlarms()
        dao.pruneOldTriggeredReminders(nowMillis - TRIGGERED_RETENTION_MS)

        val config = dao.getReminderConfig() ?: CourseReminderConfigEntity(id = 1, enabled = false, leadMinutes = 15)
        val canExact = canScheduleExactAlarms(context)
        val hasNotifPerm = hasNotificationPermission(context)

        if (!config.enabled || alarmManager == null) {
            return ReminderScheduleSummary(
                enabled = config.enabled,
                leadMinutes = config.leadMinutes,
                scheduledCount = 0,
                usedInexactFallback = !canExact,
                hasNotificationPermission = hasNotifPerm,
                canScheduleExactAlarms = canExact
            )
        }

        // 2. Expand real upcoming timed classes from unified resolver
        val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(context, nowMillis)
        val upcoming = ScheduleOccurrenceResolver.resolveUpcomingOccurrences(
            snapshot = snapshot,
            fromMillis = nowMillis,
            horizonDays = HORIZON_DAYS,
            includeAllDay = false
        )

        val triggeredKeys = HashSet<String>()
        for (occ in upcoming) {
            if (dao.hasTriggeredReminder(occ.instanceKey)) {
                triggeredKeys.add(occ.instanceKey)
            }
        }

        val plan = planAlarms(
            occurrences = upcoming,
            leadMinutes = config.leadMinutes,
            nowMillis = nowMillis,
            alreadyTriggeredKeys = triggeredKeys,
            maxAlarms = MAX_SCHEDULED_ALARMS
        )

        var usedInexactFallback = !canExact
        val scheduledEntities = ArrayList<ScheduledCourseAlarmEntity>(plan.size)

        for ((occ, triggerAt) in plan) {
            val reqCode = stableRequestCode(occ.instanceKey)
            val pi = buildTriggerPendingIntent(
                context = context,
                instanceKey = occ.instanceKey,
                requestCode = reqCode,
                courseId = occ.course.id,
                title = occ.course.title,
                location = occ.course.location,
                timeRange = occ.formattedTimeRange,
                startMillis = occ.startMillis,
                leadMinutes = config.leadMinutes,
                flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ) ?: continue

            val exactSuccess = scheduleSingleAlarm(alarmManager, triggerAt, pi, allowExact = canExact)
            if (!exactSuccess) {
                usedInexactFallback = true
            }
            scheduledEntities.add(
                ScheduledCourseAlarmEntity(
                    instanceKey = occ.instanceKey,
                    requestCode = reqCode,
                    courseId = occ.course.id,
                    triggerAtMillis = triggerAt,
                    startTimeMillis = occ.startMillis
                )
            )
        }

        if (scheduledEntities.isNotEmpty()) {
            dao.upsertScheduledAlarms(scheduledEntities)
        }

        // 3. Schedule lightweight daily 00:05 rollover to keep future weeks populated & refresh widgets
        scheduleDailyRollover(context, alarmManager, nowMillis)

        return ReminderScheduleSummary(
            enabled = true,
            leadMinutes = config.leadMinutes,
            scheduledCount = scheduledEntities.size,
            usedInexactFallback = usedInexactFallback,
            hasNotificationPermission = hasNotifPerm,
            canScheduleExactAlarms = canExact
        )
    }

    private fun scheduleSingleAlarm(
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        operation: PendingIntent,
        allowExact: Boolean
    ): Boolean {
        if (allowExact) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    operation
                )
                return true
            } catch (_: SecurityException) {
                // Fall through cleanly to inexact alarm
            }
        }
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            operation
        )
        return false
    }

    private fun scheduleDailyRollover(
        context: Context,
        alarmManager: AlarmManager,
        nowMillis: Long
    ) {
        val nextRollover = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 5)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val pi = buildDailyRolloverPendingIntent(
            context,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            nextRollover.timeInMillis,
            pi
        )
    }

    private fun cancelDailyRollover(context: Context, alarmManager: AlarmManager) {
        val pi = buildDailyRolloverPendingIntent(
            context,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    private fun buildDailyRolloverPendingIntent(context: Context, flags: Int): PendingIntent? {
        val intent = Intent(context, CourseReminderReceiver::class.java).apply {
            action = ACTION_DAILY_ROLLOVER
            data = Uri.parse("zhixu://reminder/daily_rollover")
        }
        return PendingIntent.getBroadcast(context, DAILY_ROLLOVER_REQUEST_CODE, intent, flags)
    }

    private fun buildTriggerPendingIntent(
        context: Context,
        instanceKey: String,
        requestCode: Int,
        courseId: String,
        title: String,
        location: String,
        timeRange: String,
        startMillis: Long,
        leadMinutes: Int,
        flags: Int
    ): PendingIntent? {
        val intent = Intent(context, CourseReminderReceiver::class.java).apply {
            action = ACTION_TRIGGER_REMINDER
            data = Uri.parse("zhixu://reminder/${Uri.encode(instanceKey)}")
            putExtra(EXTRA_INSTANCE_KEY, instanceKey)
            putExtra(EXTRA_COURSE_ID, courseId)
            putExtra(EXTRA_COURSE_TITLE, title)
            putExtra(EXTRA_COURSE_LOCATION, location)
            putExtra(EXTRA_TIME_RANGE, timeRange)
            putExtra(EXTRA_START_MILLIS, startMillis)
            putExtra(EXTRA_LEAD_MINUTES, leadMinutes)
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }
}

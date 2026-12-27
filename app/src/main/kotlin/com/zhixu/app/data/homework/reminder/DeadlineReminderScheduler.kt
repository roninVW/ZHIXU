package com.zhixu.app.data.homework.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Low-power, event-driven Homework & Exam deadline reminder scheduler powered by [AlarmManager].
 *
 * Architectural guarantees:
 * - ZERO persistent foreground/background services or polling loops; alarms are registered strictly
 *   on-demand for eligible upcoming unfinished tasks (`dueAt - leadMinutes`).
 * - Protected by [scheduleMutex] so simultaneous syncs, config updates, and broadcasts never race.
 * - All Room queries and storage writes execute strictly on [Dispatchers.IO].
 * - Gracefully degrades to `setAndAllowWhileIdle` when Android 12+ exact alarm permission is denied.
 * - Handles imminent-deadline boundary: newly synced unfinished tasks with `0 < remaining <= leadMinutes`
 *   that were never previously notified trigger once immediately; already-expired tasks NEVER fire.
 */
object DeadlineReminderScheduler {

    const val ACTION_TRIGGER_DEADLINE_REMINDER = "com.zhixu.app.homework.reminder.ACTION_TRIGGER"
    const val EXTRA_TASK_KEY = "extra_deadline_task_key"
    const val EXTRA_DUE_AT_MILLIS = "extra_deadline_due_at"
    const val EXTRA_LEAD_MINUTES = "extra_deadline_lead_minutes"
    const val EXTRA_FINGERPRINT = "extra_deadline_fingerprint"

    private val scheduleMutex = Mutex()
    private val asyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun hasNotificationPermission(context: Context): Boolean =
        CourseReminderScheduler.hasNotificationPermission(context)

    fun canScheduleExactAlarms(context: Context): Boolean =
        CourseReminderScheduler.canScheduleExactAlarms(context)

    fun buildExactAlarmSettingsIntent(context: Context): Intent =
        CourseReminderScheduler.buildExactAlarmSettingsIntent(context)

    /**
     * Non-blocking trigger for UI/lifecycle callbacks (runs on IO, serialized by [scheduleMutex]).
     */
    fun rescheduleAsync(context: Context, allowImmediateTrigger: Boolean = true) {
        val appContext = context.applicationContext
        asyncScope.launch {
            runCatching { rescheduleAll(appContext, allowImmediateTrigger = allowImmediateTrigger) }
        }
    }

    /**
     * Persists [config] and immediately cancels/rebuilds all pending deadline alarms.
     */
    suspend fun saveConfigAndReschedule(
        context: Context,
        config: DeadlineReminderConfig
    ): DeadlineReminderSummary = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        DeadlineReminderStore.saveConfig(appContext, config)
        rescheduleAll(appContext, allowImmediateTrigger = true)
    }

    /**
     * Reconciles all pending [AlarmManager] deadline alarms against Room `tasks` and current config.
     */
    suspend fun rescheduleAll(
        context: Context,
        allowImmediateTrigger: Boolean = true
    ): DeadlineReminderSummary = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        scheduleMutex.withLock {
            rescheduleLocked(appContext, allowImmediateTrigger)
        }
    }

    /**
     * Invoked by [DeadlineReminderReceiver] off the main thread when a scheduled deadline alarm fires.
     * Re-verifies live config, live Room task status/deadline, and atomic fingerprint deduplication
     * before posting a notification.
     */
    suspend fun handleAlarmFired(
        context: Context,
        taskKey: String,
        expectedDueAtMillis: Long,
        expectedLeadMinutes: Int
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        scheduleMutex.withLock {
            val nowMillis = System.currentTimeMillis()
            val config = DeadlineReminderStore.currentConfig(appContext)
            if (!config.enabled) return@withLock false

            val dao = HomeworkDatabase.getInstance(appContext).dao()
            val liveTask = dao.getTask(taskKey)?.toDomain()

            if (!DeadlineReminderPolicy.isEligibleAtFireTime(
                    liveTask = liveTask,
                    config = config,
                    expectedDueAtMillis = expectedDueAtMillis,
                    expectedLeadMinutes = expectedLeadMinutes,
                    nowMillis = nowMillis
                )
            ) {
                return@withLock false
            }

            val task = liveTask!!
            val dueAt = task.dueAt!!
            val fp = DeadlineReminderPolicy.fingerprintOf(task.key, dueAt, expectedLeadMinutes)

            // Atomic check-and-insert BEFORE posting so concurrent triggers cannot duplicate
            val newlyRecorded = DeadlineReminderStore.markSentIfAbsent(
                appContext,
                SentDeadlineReminder(
                    fingerprint = fp,
                    taskKey = task.key,
                    dueAtMillis = dueAt,
                    leadMinutes = expectedLeadMinutes,
                    sentAtMillis = nowMillis
                )
            )
            if (!newlyRecorded) return@withLock false

            // Remove the fired alarm from persisted scheduled registry cleanly
            val remainingAlarms = DeadlineReminderStore.readScheduledAlarms(appContext)
                .filterNot { it.taskKey == task.key && it.dueAtMillis == dueAt && it.leadMinutes == expectedLeadMinutes }
            DeadlineReminderStore.writeScheduledAlarms(appContext, remainingAlarms)

            DeadlineReminderNotifier.notifyTask(
                context = appContext,
                task = task,
                dueAtMillis = dueAt,
                fingerprint = fp,
                nowMillis = nowMillis
            )
        }
    }

    private suspend fun rescheduleLocked(
        context: Context,
        allowImmediateTrigger: Boolean
    ): DeadlineReminderSummary {
        DeadlineReminderNotifier.ensureNotificationChannel(context)
        val nowMillis = System.currentTimeMillis()
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

        // 1. Cancel every previously registered deadline alarm cleanly (prevents stale ghosts)
        val oldAlarms = DeadlineReminderStore.readScheduledAlarms(context)
        if (alarmManager != null) {
            for (old in oldAlarms) {
                val oldFp = DeadlineReminderPolicy.fingerprintOf(old.taskKey, old.dueAtMillis, old.leadMinutes)
                val pi = buildTriggerPendingIntent(
                    context = context,
                    taskKey = old.taskKey,
                    dueAtMillis = old.dueAtMillis,
                    leadMinutes = old.leadMinutes,
                    fingerprint = oldFp,
                    requestCode = old.requestCode,
                    flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) {
                    alarmManager.cancel(pi)
                    pi.cancel()
                }
            }
        }
        DeadlineReminderStore.writeScheduledAlarms(context, emptyList())
        DeadlineReminderStore.pruneExpiredSent(context, nowMillis - DeadlineReminderPolicy.SENT_RETENTION_MS)

        val config = DeadlineReminderStore.currentConfig(context)
        val canExact = canScheduleExactAlarms(context)
        val hasNotifPerm = hasNotificationPermission(context)

        if (!config.enabled || (!config.homeworkEnabled && !config.examEnabled) || alarmManager == null) {
            val summary = DeadlineReminderSummary(
                enabled = config.enabled,
                homeworkEnabled = config.homeworkEnabled,
                examEnabled = config.examEnabled,
                homeworkLeadMinutes = config.safeHomeworkLeadMinutes,
                examLeadMinutes = config.safeExamLeadMinutes,
                scheduledCount = 0,
                immediateTriggeredCount = 0,
                usedInexactFallback = !canExact,
                hasNotificationPermission = hasNotifPerm,
                canScheduleExactAlarms = canExact
            )
            DeadlineReminderStore.updateSummary(summary)
            return summary
        }

        // 2. Query live tasks from Room on IO and build deterministic plan
        val tasks = HomeworkDatabase.getInstance(context).dao().allTasks().map { it.toDomain() }
        val sentFingerprints = DeadlineReminderStore.readSentFingerprints(context)
        val plan = DeadlineReminderPolicy.planReminders(
            tasks = tasks,
            config = config,
            nowMillis = nowMillis,
            sentFingerprints = sentFingerprints
        )

        // 3. Handle imminent-deadline tasks (remaining <= leadMinutes, not yet expired, never notified)
        var immediatePosted = 0
        if (allowImmediateTrigger && plan.toNotifyImmediately.isNotEmpty()) {
            for (item in plan.toNotifyImmediately) {
                val newlyMarked = DeadlineReminderStore.markSentIfAbsent(
                    context,
                    SentDeadlineReminder(
                        fingerprint = item.fingerprint,
                        taskKey = item.task.key,
                        dueAtMillis = item.dueAtMillis,
                        leadMinutes = item.leadMinutes,
                        sentAtMillis = nowMillis
                    )
                )
                if (newlyMarked) {
                    val posted = DeadlineReminderNotifier.notifyTask(
                        context = context,
                        task = item.task,
                        dueAtMillis = item.dueAtMillis,
                        fingerprint = item.fingerprint,
                        nowMillis = nowMillis
                    )
                    if (posted) immediatePosted++
                }
            }
        }

        // 4. Register on-demand AlarmManager schedules for future triggers only
        var usedInexactFallback = !canExact
        val scheduledList = ArrayList<ScheduledDeadlineAlarm>(plan.toSchedule.size)
        for (item in plan.toSchedule) {
            val pi = buildTriggerPendingIntent(
                context = context,
                taskKey = item.task.key,
                dueAtMillis = item.dueAtMillis,
                leadMinutes = item.leadMinutes,
                fingerprint = item.fingerprint,
                requestCode = item.requestCode,
                flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            ) ?: continue

            val exactSuccess = scheduleSingleAlarm(alarmManager, item.triggerAtMillis, pi, allowExact = canExact)
            if (!exactSuccess) usedInexactFallback = true

            scheduledList.add(
                ScheduledDeadlineAlarm(
                    taskKey = item.task.key,
                    taskType = item.task.type,
                    requestCode = item.requestCode,
                    triggerAtMillis = item.triggerAtMillis,
                    dueAtMillis = item.dueAtMillis,
                    leadMinutes = item.leadMinutes
                )
            )
        }

        DeadlineReminderStore.writeScheduledAlarms(context, scheduledList)

        val summary = DeadlineReminderSummary(
            enabled = true,
            homeworkEnabled = config.homeworkEnabled,
            examEnabled = config.examEnabled,
            homeworkLeadMinutes = config.safeHomeworkLeadMinutes,
            examLeadMinutes = config.safeExamLeadMinutes,
            scheduledCount = scheduledList.size,
            immediateTriggeredCount = immediatePosted,
            usedInexactFallback = usedInexactFallback,
            hasNotificationPermission = hasNotifPerm,
            canScheduleExactAlarms = canExact
        )
        DeadlineReminderStore.updateSummary(summary)
        return summary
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
                // Gracefully fall back to inexact alarm without crashing
            }
        }
        alarmManager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerAtMillis,
            operation
        )
        return false
    }

    private fun buildTriggerPendingIntent(
        context: Context,
        taskKey: String,
        dueAtMillis: Long,
        leadMinutes: Int,
        fingerprint: String,
        requestCode: Int,
        flags: Int
    ): PendingIntent? {
        val intent = Intent(context, DeadlineReminderReceiver::class.java).apply {
            action = ACTION_TRIGGER_DEADLINE_REMINDER
            data = Uri.parse("zhixu://deadline_alarm/${Uri.encode(fingerprint)}")
            putExtra(EXTRA_TASK_KEY, taskKey)
            putExtra(EXTRA_DUE_AT_MILLIS, dueAtMillis)
            putExtra(EXTRA_LEAD_MINUTES, leadMinutes)
            putExtra(EXTRA_FINGERPRINT, fingerprint)
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags)
    }
}

package com.zhixu.app.data.homework.reminder

import androidx.compose.runtime.Immutable
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Immutable
data class DeadlineReminderConfig(
    val enabled: Boolean = false,
    val homeworkEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    val homeworkLeadMinutes: Int = DEFAULT_HOMEWORK_LEAD_MINUTES,
    val examLeadMinutes: Int = DEFAULT_EXAM_LEAD_MINUTES,
    val updatedAt: Long = 0L
) {
    val safeHomeworkLeadMinutes: Int
        get() = homeworkLeadMinutes.coerceIn(MIN_LEAD_MINUTES, MAX_LEAD_MINUTES)

    val safeExamLeadMinutes: Int
        get() = examLeadMinutes.coerceIn(MIN_LEAD_MINUTES, MAX_LEAD_MINUTES)

    fun isTypeEnabled(type: TaskType): Boolean = enabled && when (type) {
        TaskType.WORK -> homeworkEnabled
        TaskType.EXAM -> examEnabled
    }

    fun leadMinutesFor(type: TaskType): Int = when (type) {
        TaskType.WORK -> safeHomeworkLeadMinutes
        TaskType.EXAM -> safeExamLeadMinutes
    }

    companion object {
        const val MIN_LEAD_MINUTES: Int = 5
        /** Up to 7 days (10,080 minutes) advance reminder. */
        const val MAX_LEAD_MINUTES: Int = 7 * 24 * 60
        const val DEFAULT_HOMEWORK_LEAD_MINUTES: Int = 60
        const val DEFAULT_EXAM_LEAD_MINUTES: Int = 30

        val HOMEWORK_PRESET_MINUTES: List<Int> = listOf(15, 30, 60, 180, 720, 1440)
        val EXAM_PRESET_MINUTES: List<Int> = listOf(15, 30, 60, 120, 360, 1440)
    }
}

@Immutable
data class ScheduledDeadlineAlarm(
    val taskKey: String,
    val taskType: TaskType,
    val requestCode: Int,
    val triggerAtMillis: Long,
    val dueAtMillis: Long,
    val leadMinutes: Int
)

@Immutable
data class SentDeadlineReminder(
    val fingerprint: String,
    val taskKey: String,
    val dueAtMillis: Long,
    val leadMinutes: Int,
    val sentAtMillis: Long
)

@Immutable
data class PlannedDeadlineReminder(
    val task: HomeworkTask,
    val dueAtMillis: Long,
    val leadMinutes: Int,
    val triggerAtMillis: Long,
    val fingerprint: String,
    val requestCode: Int,
    val notificationId: Int
)

@Immutable
data class DeadlinePlanResult(
    val toSchedule: List<PlannedDeadlineReminder>,
    val toNotifyImmediately: List<PlannedDeadlineReminder>
)

@Immutable
data class DeadlineReminderSummary(
    val enabled: Boolean = false,
    val homeworkEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    val homeworkLeadMinutes: Int = DeadlineReminderConfig.DEFAULT_HOMEWORK_LEAD_MINUTES,
    val examLeadMinutes: Int = DeadlineReminderConfig.DEFAULT_EXAM_LEAD_MINUTES,
    val scheduledCount: Int = 0,
    val immediateTriggeredCount: Int = 0,
    val usedInexactFallback: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val canScheduleExactAlarms: Boolean = true
)

/**
 * Pure, deterministic planning & formatting rules for Homework & Exam deadline reminders.
 * Zero Android framework dependency so all scheduling/dedup/boundary cases are 100% unit-testable.
 */
object DeadlineReminderPolicy {
    const val MAX_SCHEDULED_ALARMS: Int = 64
    const val SENT_RETENTION_MS: Long = 14L * 24L * 60L * 60L * 1000L

    /**
     * Deduplication key binding task identity + deadline timestamp + configured lead time.
     * - Prevents duplicate notifications across restarts, reschedules, or repeated syncs.
     * - Automatically invalidates (re-enables reminder) when a deadline is extended OR lead time changes.
     */
    fun fingerprintOf(taskKey: String, dueAtMillis: Long, leadMinutes: Int): String =
        "$taskKey|$dueAtMillis|$leadMinutes"

    /**
     * Deterministic positive 31-bit request code separated from CourseReminderScheduler IDs.
     */
    fun stableRequestCode(seed: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("deadline_req|$seed".toByteArray(Charsets.UTF_8))
        val raw = ((digest[0].toInt() and 0xFF) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return 0x1000_0000 or (raw and 0x0FFF_FFFF)
    }

    /**
     * Unique notification ID in `[700_000 .. 1_199_999]` (disjoint from course reminders `20_000..520_000`
     * and auth notifications `9101..9102`), preventing simultaneous tasks from overwriting one another.
     */
    fun stableNotificationId(fingerprint: String): Int {
        val code = stableRequestCode("notif|$fingerprint") and 0x7FFF_FFFF
        return 700_000 + (code % 500_000)
    }

    /**
     * Evaluates all local tasks and partitions eligible pending tasks into:
     * - [DeadlinePlanResult.toSchedule]: future trigger timestamps (`triggerAt > nowMillis`), sorted soonest-first.
     * - [DeadlinePlanResult.toNotifyImmediately]: tasks whose remaining time is already `<= leadMinutes`
     *   but NOT yet past deadline (`dueAt > nowMillis`) and never previously notified for this fingerprint.
     *
     * Strictly excludes:
     * - preview demo tasks,
     * - tasks without a deadline (`dueAt == null`),
     * - completed / submitted / graded / already expired tasks (`effectiveStatus != TODO` or `dueAt <= nowMillis`),
     * - disabled reminder types,
     * - already-sent fingerprints.
     */
    fun planReminders(
        tasks: List<HomeworkTask>,
        config: DeadlineReminderConfig,
        nowMillis: Long,
        sentFingerprints: Set<String>,
        maxAlarms: Int = MAX_SCHEDULED_ALARMS
    ): DeadlinePlanResult {
        if (!config.enabled || (!config.homeworkEnabled && !config.examEnabled)) {
            return DeadlinePlanResult(emptyList(), emptyList())
        }

        val immediate = ArrayList<PlannedDeadlineReminder>()
        val future = ArrayList<PlannedDeadlineReminder>()
        val seenKeys = HashSet<String>()

        for (task in tasks) {
            if (task.isPreviewDemo) continue
            if (!seenKeys.add(task.key)) continue
            if (!config.isTypeEnabled(task.type)) continue

            val dueAt = task.dueAt ?: continue
            if (dueAt <= nowMillis) continue

            val effectiveStatus = TaskBuckets.effectiveStatus(task, nowMillis)
            if (effectiveStatus != TaskStatus.TODO) continue

            val leadMinutes = config.leadMinutesFor(task.type)
            val fp = fingerprintOf(task.key, dueAt, leadMinutes)
            if (fp in sentFingerprints) continue

            val triggerAt = dueAt - leadMinutes.toLong() * 60_000L
            val item = PlannedDeadlineReminder(
                task = task,
                dueAtMillis = dueAt,
                leadMinutes = leadMinutes,
                triggerAtMillis = triggerAt,
                fingerprint = fp,
                requestCode = stableRequestCode(fp),
                notificationId = stableNotificationId(fp)
            )
            if (triggerAt <= nowMillis) {
                immediate.add(item)
            } else {
                future.add(item)
            }
        }

        immediate.sortBy { it.dueAtMillis }
        future.sortBy { it.triggerAtMillis }

        return DeadlinePlanResult(
            toSchedule = future.take(maxAlarms.coerceAtLeast(0)),
            toNotifyImmediately = immediate
        )
    }

    /**
     * Verifies at alarm fire time whether a live task is still eligible to notify.
     */
    fun isEligibleAtFireTime(
        liveTask: HomeworkTask?,
        config: DeadlineReminderConfig,
        expectedDueAtMillis: Long,
        expectedLeadMinutes: Int,
        nowMillis: Long
    ): Boolean {
        if (liveTask == null || liveTask.isPreviewDemo) return false
        if (!config.isTypeEnabled(liveTask.type)) return false
        val dueAt = liveTask.dueAt ?: return false
        if (dueAt <= nowMillis) return false
        if (dueAt != expectedDueAtMillis) return false
        if (config.leadMinutesFor(liveTask.type) != expectedLeadMinutes) return false
        return TaskBuckets.effectiveStatus(liveTask, nowMillis) == TaskStatus.TODO
    }

    fun formatLeadDuration(minutes: Int): String {
        val safe = minutes.coerceIn(DeadlineReminderConfig.MIN_LEAD_MINUTES, DeadlineReminderConfig.MAX_LEAD_MINUTES)
        val days = safe / (24 * 60)
        val remAfterDays = safe % (24 * 60)
        val hours = remAfterDays / 60
        val mins = remAfterDays % 60
        return buildString {
            if (days > 0) append("${days}天")
            if (hours > 0) append("${hours}小时")
            if (mins > 0 || (days == 0 && hours == 0)) append("${mins}分钟")
        }
    }

    fun formatRemainingTime(remainingMillis: Long): String {
        if (remainingMillis <= 0L) return "已截止"
        val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(remainingMillis)
        if (totalMinutes < 1L) return "不足 1 分钟"
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes % (24 * 60)) / 60
        val mins = totalMinutes % 60
        return buildString {
            if (days > 0L) append("${days}天")
            if (hours > 0L) append("${hours}小时")
            if (mins > 0L && days == 0L) append("${mins}分钟")
        }.ifBlank { "不足 1 分钟" }
    }
}

package com.zhixu.app.data.schedule.reminder

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.zhixu.app.MainActivity
import com.zhixu.app.R
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.TriggeredCourseReminderEntity
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives scheduled course reminder alarms and daily rollover triggers.
 * Strictly enforces:
 * - Zero duplicate notifications per exact course instance (`triggered_course_reminders`).
 * - Re-verifies the course still exists and has not already passed before posting.
 * - Tapping a notification opens [MainActivity] directly to that course's detail sheet.
 */
class CourseReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        when (intent.action) {
            CourseReminderScheduler.ACTION_DAILY_ROLLOVER -> {
                val pending = goAsync()
                receiverScope.launch {
                    try {
                        CourseReminderScheduler.rescheduleAll(appContext)
                        ScheduleWidgetProvider.refreshAllWidgetsSuspend(
                            context = appContext,
                            force = true,
                            reason = WidgetRefreshReason.TIMELINE_TICK
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }

            CourseReminderScheduler.ACTION_TRIGGER_REMINDER -> {
                val instanceKey = intent.getStringExtra(CourseReminderScheduler.EXTRA_INSTANCE_KEY)
                    ?.takeIf { it.isNotBlank() } ?: return
                val courseId = intent.getStringExtra(CourseReminderScheduler.EXTRA_COURSE_ID).orEmpty()
                val fallbackTitle = intent.getStringExtra(CourseReminderScheduler.EXTRA_COURSE_TITLE).orEmpty()
                val fallbackLocation = intent.getStringExtra(CourseReminderScheduler.EXTRA_COURSE_LOCATION).orEmpty()
                val fallbackTimeRange = intent.getStringExtra(CourseReminderScheduler.EXTRA_TIME_RANGE).orEmpty()
                val fallbackStartMillis = intent.getLongExtra(CourseReminderScheduler.EXTRA_START_MILLIS, 0L)

                val pending = goAsync()
                receiverScope.launch {
                    try {
                        handleReminderTrigger(
                            context = appContext,
                            instanceKey = instanceKey,
                            courseId = courseId,
                            fallbackTitle = fallbackTitle,
                            fallbackLocation = fallbackLocation,
                            fallbackTimeRange = fallbackTimeRange,
                            fallbackStartMillis = fallbackStartMillis
                        )
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private suspend fun handleReminderTrigger(
        context: Context,
        instanceKey: String,
        courseId: String,
        fallbackTitle: String,
        fallbackLocation: String,
        fallbackTimeRange: String,
        fallbackStartMillis: Long
    ) {
        val dao = HomeworkDatabase.getInstance(context).dao()
        val config = dao.getReminderConfig()
        if (config == null || !config.enabled) return

        // Strict single-fire deduplication
        if (dao.hasTriggeredReminder(instanceKey)) return

        val nowMillis = System.currentTimeMillis()
        // Re-verify live schedule so deleted or moved courses NEVER trigger stale reminders
        val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(context, nowMillis)
        val liveOccurrence = ScheduleOccurrenceResolver.resolveUpcomingOccurrences(
            snapshot = snapshot,
            fromMillis = nowMillis - 15L * 60_000L,
            horizonDays = 2,
            includeAllDay = false
        ).firstOrNull { it.instanceKey == instanceKey }

        if (liveOccurrence == null) {
            // Course was deleted, rescheduled, or already past
            return
        }

        val startMillis = liveOccurrence.startMillis.takeIf { it > 0L } ?: fallbackStartMillis
        if (nowMillis > startMillis + 15L * 60_000L) {
            // Already significantly past start time (e.g. device was powered off)
            return
        }

        val title = liveOccurrence.course.title.ifBlank { fallbackTitle }.ifBlank { "课程提醒" }
        val location = liveOccurrence.course.location.trim().ifBlank { fallbackLocation.trim() }
        val timeRange = liveOccurrence.formattedTimeRange.ifBlank { fallbackTimeRange }
        val resolvedCourseId = liveOccurrence.course.id.ifBlank { courseId }

        // Mark triggered BEFORE posting so concurrent retries cannot duplicate
        dao.markReminderTriggered(
            TriggeredCourseReminderEntity(
                instanceKey = instanceKey,
                courseId = resolvedCourseId,
                startTimeMillis = startMillis,
                triggeredAt = nowMillis
            )
        )

        if (!CourseReminderScheduler.hasNotificationPermission(context)) return
        CourseReminderScheduler.ensureNotificationChannel(context)

        val remainingMin = ((startMillis - nowMillis) / 60_000L).coerceAtLeast(0L)
        val leadHint = when {
            remainingMin == 0L -> "即将开始"
            else -> "还有 ${remainingMin} 分钟上课"
        }
        val contentText = if (location.isNotEmpty()) {
            "$timeRange · $location · $leadHint"
        } else {
            "$timeRange · $leadHint"
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_SCHEDULE_DEEP_LINK
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_SCHEDULE)
            if (resolvedCourseId.isNotBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_COURSE_ID, resolvedCourseId)
            }
            data = Uri.parse("zhixu://open/course/${Uri.encode(instanceKey)}")
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            CourseReminderScheduler.stableRequestCode("notif|$instanceKey"),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CourseReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(CourseReminderScheduler.stableNotificationId(instanceKey), notification)
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

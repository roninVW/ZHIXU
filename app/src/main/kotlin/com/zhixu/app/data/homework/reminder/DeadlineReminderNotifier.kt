package com.zhixu.app.data.homework.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.zhixu.app.MainActivity
import com.zhixu.app.R
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated notification builder & channel manager for Homework & Exam deadline reminders.
 *
 * Security & UX guarantees:
 * - Dedicated [CHANNEL_ID] independent of course reminders and auth alerts so users can tune
 *   sound/vibration in system settings.
 * - Each notification carries a unique ID & unique PendingIntent URI so simultaneous tasks at
 *   the same deadline NEVER overwrite each other.
 * - Never includes cookies, tokens, credentials, or school-identifying strings in content or extras.
 * - Complies with Android background Activity launch rules (user-tapped PendingIntent only).
 */
object DeadlineReminderNotifier {

    const val CHANNEL_ID = "zhixu_deadline_reminder"
    const val CHANNEL_NAME = "作业与考试截止提醒"
    const val CHANNEL_DESCRIPTION = "在作业截止或考试结束前按设定的提前时间发送提醒通知"
    private const val NOTIFICATION_GROUP_KEY = "com.zhixu.app.group.DEADLINE_REMINDERS"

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

    /**
     * Posts a deadline reminder notification for [task] if Android 13+ notification permission is granted.
     * Returns `true` when posted, `false` when suppressed due to missing permission or unavailable service.
     */
    fun notifyTask(
        context: Context,
        task: HomeworkTask,
        dueAtMillis: Long,
        fingerprint: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val appContext = context.applicationContext
        if (!CourseReminderScheduler.hasNotificationPermission(appContext)) return false
        ensureNotificationChannel(appContext)

        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

        val typePrefix = if (task.type == TaskType.EXAM) "考试结束提醒" else "作业截止提醒"
        val verbLabel = if (task.type == TaskType.EXAM) "结束" else "截止"
        val safeTitle = task.title.trim().ifBlank { if (task.type == TaskType.EXAM) "未命名考试" else "未命名作业" }
        val notifTitle = "[$typePrefix] $safeTitle"

        val remainingStr = DeadlineReminderPolicy.formatRemainingTime((dueAtMillis - nowMillis).coerceAtLeast(0L))
        val deadlineStr = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(dueAtMillis))
        val parts = buildList {
            task.courseName.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            add("距${verbLabel}约 $remainingStr")
            add("$deadlineStr $verbLabel")
        }
        val contentText = parts.joinToString(" · ")

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_HOMEWORK_DEEP_LINK
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_HOMEWORK)
            putExtra(MainActivity.EXTRA_OPEN_TASK_KEY, task.key)
            data = Uri.parse("zhixu://open/homework/deadline/${Uri.encode(fingerprint)}")
        }
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            DeadlineReminderPolicy.stableRequestCode("open|$fingerprint"),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(notifTitle)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroup(NOTIFICATION_GROUP_KEY)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        nm.notify(DeadlineReminderPolicy.stableNotificationId(fingerprint), notification)
        return true
    }
}

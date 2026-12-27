package com.zhixu.app.data.schedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceScheduler
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import com.zhixu.app.feature.schedule.widget.WidgetRefreshTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores course reminder alarms and refreshes BOTH desktop widgets (Schedule & Homework) plus
 * their unified background jobs/alarms after device reboot, system time/timezone/date changes,
 * or app upgrades (zero high-frequency polling).
 */
class ScheduleSystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val refreshReason = when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> WidgetRefreshReason.BOOT_OR_RESTORE
            else -> WidgetRefreshReason.TIME_OR_DATE_CHANGED
        }
        val pending = goAsync()
        receiverScope.launch {
            try {
                CourseReminderScheduler.rescheduleAll(appContext)
                DeadlineReminderScheduler.rescheduleAll(appContext)
                ScheduleMaintenanceScheduler.ensureScheduled(appContext)
                ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                    context = appContext,
                    reason = refreshReason,
                    force = true,
                    target = WidgetRefreshTarget.ALL
                )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED
        )
    }
}

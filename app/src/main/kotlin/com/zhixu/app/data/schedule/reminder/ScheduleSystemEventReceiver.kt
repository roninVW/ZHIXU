package com.zhixu.app.data.schedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restores course reminder alarms and refreshes desktop schedule widgets automatically after
 * device reboot, system time/timezone/date changes, or app upgrades (zero background polling).
 */
class ScheduleSystemEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val pending = goAsync()
        receiverScope.launch {
            try {
                CourseReminderScheduler.rescheduleAll(appContext)
                ScheduleWidgetProvider.refreshAllWidgetsSuspend(
                    context = appContext,
                    force = true,
                    reason = WidgetRefreshReason.TIME_OR_DATE_CHANGED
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

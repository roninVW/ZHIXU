package com.zhixu.app.data.homework.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Low-power [BroadcastReceiver] triggered by [AlarmManager] at a homework or exam's
 * `(dueAt - leadMinutes)` instant.
 *
 * Uses [goAsync] + IO coroutine so Room queries, live status verification, deduplication, and
 * notification posting never block the main thread.
 */
class DeadlineReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DeadlineReminderScheduler.ACTION_TRIGGER_DEADLINE_REMINDER) return
        val taskKey = intent.getStringExtra(DeadlineReminderScheduler.EXTRA_TASK_KEY)
            ?.takeIf { it.isNotBlank() } ?: return
        val dueAtMillis = intent.getLongExtra(DeadlineReminderScheduler.EXTRA_DUE_AT_MILLIS, 0L)
        val leadMinutes = intent.getIntExtra(
            DeadlineReminderScheduler.EXTRA_LEAD_MINUTES,
            DeadlineReminderConfig.DEFAULT_HOMEWORK_LEAD_MINUTES
        )
        if (dueAtMillis <= 0L) return

        val appContext = context.applicationContext
        val pending = goAsync()
        receiverScope.launch {
            try {
                DeadlineReminderScheduler.handleAlarmFired(
                    context = appContext,
                    taskKey = taskKey,
                    expectedDueAtMillis = dueAtMillis,
                    expectedLeadMinutes = leadMinutes
                )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

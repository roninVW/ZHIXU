package com.zhixu.app.data.schedule.maintenance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingSource
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.HomeworkSyncEngine
import com.zhixu.app.data.homework.HomeworkSyncScope
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.reminder.DeadlineReminderStore
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator

/**
 * WorkManager [CoroutineWorker] executing periodic schedule sync & credential validity checks.
 *
 * - Runs completely off the main thread via [ScheduleMaintenanceEngine.runMaintenance].
 * - Retries transient network/server errors with bounded exponential backoff (max 2 retries).
 * - Never retries confirmed credential expiry; instead pauses periodic scheduling until recovery.
 */
class ScheduleMaintenanceWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val result = ScheduleMaintenanceEngine.runMaintenance(
            context = applicationContext,
            trigger = MaintenanceTrigger.PERIODIC_WORKER
        )

        // Update next estimated execution timestamp for periodic runs when still enabled & active
        val snap = ScheduleMaintenanceStore.current(applicationContext)
        if (snap.config.autoSyncEnabled && !snap.config.pausedDueToExpiry) {
            val nextEst = System.currentTimeMillis() + snap.config.effectiveIntervalHours * 60L * 60L * 1000L
            ScheduleMaintenanceStore.update(applicationContext) { cur ->
                cur.copy(nextScheduledAtMillis = nextEst)
            }
        }

        // Piggyback lightweight homework/exam deadline reconciliation when deadline reminders are enabled
        runCatching {
            val deadlineCfg = DeadlineReminderStore.currentConfig(applicationContext)
            if (deadlineCfg.enabled) {
                val vault = ChaoxingCookieVault(applicationContext)
                if (vault.hasCookie()) {
                    val dao = HomeworkDatabase.getInstance(applicationContext).dao()
                    val http = ChaoxingHttp(cookieProvider = { vault.getCookie() })
                    val syncRes = HomeworkSyncEngine(ChaoxingSource(http), dao).sync(HomeworkSyncScope.ALL)
                    if (!syncRes.authExpired && syncRes.hasDataChanged) {
                        ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(applicationContext)
                    }
                }
                DeadlineReminderScheduler.rescheduleAll(applicationContext)
            }
        }

        return when {
            ScheduleMaintenancePolicy.shouldWorkerRetry(result.outcome, runAttemptCount) -> Result.retry()
            result.outcome == SyncOutcomeCategory.NETWORK_ERROR ||
                result.outcome == SyncOutcomeCategory.SERVER_ERROR ||
                result.outcome == SyncOutcomeCategory.PARSE_ERROR -> Result.failure()
            else -> Result.success()
        }
    }
}

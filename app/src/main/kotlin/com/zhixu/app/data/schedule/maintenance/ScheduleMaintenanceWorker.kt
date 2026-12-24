package com.zhixu.app.data.schedule.maintenance

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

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

        return when {
            ScheduleMaintenancePolicy.shouldWorkerRetry(result.outcome, runAttemptCount) -> Result.retry()
            result.outcome == SyncOutcomeCategory.NETWORK_ERROR ||
                result.outcome == SyncOutcomeCategory.SERVER_ERROR ||
                result.outcome == SyncOutcomeCategory.PARSE_ERROR -> Result.failure()
            else -> Result.success()
        }
    }
}

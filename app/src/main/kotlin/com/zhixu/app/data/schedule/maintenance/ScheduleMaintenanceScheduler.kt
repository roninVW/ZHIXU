package com.zhixu.app.data.schedule.maintenance

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Central WorkManager scheduler for periodic schedule sync & credential maintenance.
 *
 * Guarantees:
 * - Single unique periodic work name ([UNIQUE_PERIODIC_WORK_NAME]) prevents duplicate jobs.
 * - Uses [ExistingPeriodicWorkPolicy.UPDATE] so changing the interval replaces the active job cleanly.
 * - Enforces connected-network & battery-not-low constraints to protect battery and cellular data.
 * - Cancels the periodic task immediately when disabled or paused due to confirmed credential expiry.
 */
object ScheduleMaintenanceScheduler {
    const val UNIQUE_PERIODIC_WORK_NAME = "zhixu_schedule_periodic_maintenance"
    private const val BACKOFF_DELAY_MINUTES = 15L

    /**
     * Ensures WorkManager matches persisted [ScheduleMaintenanceConfig] (called on app startup,
     * boot/upgrade restore, config change, or credential recovery).
     */
    fun ensureScheduled(context: Context) {
        val appContext = context.applicationContext
        ScheduleAuthNotificationHelper.ensureChannels(appContext)
        val snap = ScheduleMaintenanceStore.ensureLoaded(appContext)
        syncScheduleWithConfig(appContext, snap.config)
    }

    /**
     * Updates user auto-sync toggle and/or interval hours and immediately updates WorkManager.
     */
    fun updateConfig(
        context: Context,
        autoSyncEnabled: Boolean? = null,
        intervalHours: Int? = null
    ): ScheduleMaintenanceSnapshot {
        val appContext = context.applicationContext
        val updated = ScheduleMaintenanceStore.update(appContext) { cur ->
            val nextEnabled = autoSyncEnabled ?: cur.config.autoSyncEnabled
            val nextInterval = (intervalHours ?: cur.config.intervalHours)
                .coerceIn(ScheduleMaintenanceConfig.MIN_INTERVAL_HOURS, ScheduleMaintenanceConfig.MAX_INTERVAL_HOURS)
            cur.copy(
                config = cur.config.copy(
                    autoSyncEnabled = nextEnabled,
                    intervalHours = nextInterval
                )
            )
        }
        syncScheduleWithConfig(appContext, updated.config, resetEstimate = true)
        return ScheduleMaintenanceStore.current(appContext)
    }

    /**
     * Applies [config] to Android WorkManager idempotently.
     */
    fun syncScheduleWithConfig(
        context: Context,
        config: ScheduleMaintenanceConfig,
        resetEstimate: Boolean = false
    ) {
        val appContext = context.applicationContext
        val wm = runCatching { WorkManager.getInstance(appContext) }.getOrNull() ?: return

        if (!config.autoSyncEnabled || config.pausedDueToExpiry) {
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME)
            ScheduleMaintenanceStore.update(appContext) { cur ->
                cur.copy(nextScheduledAtMillis = 0L)
            }
            return
        }

        val hours = config.effectiveIntervalHours.toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<ScheduleMaintenanceWorker>(
            repeatInterval = hours,
            repeatIntervalTimeUnit = TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MINUTES,
                TimeUnit.MINUTES
            )
            .addTag(UNIQUE_PERIODIC_WORK_NAME)
            .build()

        wm.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )

        val now = System.currentTimeMillis()
        val estimatedNext = now + hours * 60L * 60L * 1000L
        ScheduleMaintenanceStore.update(appContext) { cur ->
            val currentNext = cur.nextScheduledAtMillis
            val nextTarget = if (
                !resetEstimate &&
                currentNext > now &&
                (currentNext - now) <= hours * 60L * 60L * 1000L + 60_000L
            ) {
                currentNext
            } else {
                estimatedNext
            }
            cur.copy(nextScheduledAtMillis = nextTarget)
        }
    }
}

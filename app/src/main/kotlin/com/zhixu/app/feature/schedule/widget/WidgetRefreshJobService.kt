package com.zhixu.app.feature.schedule.widget

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified, lightweight Android [JobService] shared by BOTH the Schedule desktop widget and the
 * Homework desktop widget:
 * - Zero foreground service, zero infinite loops, zero network requests.
 * - Survives process reclamation, Doze maintenance windows, and device reboots (`setPersisted(true)`).
 * - Delegates directly to [ScheduleWidgetRefreshCoordinator] so concurrent triggers coalesce,
 *   local data is read once, unchanged RemoteViews are skipped via render-fingerprint diffing,
 *   and the next course/homework boundary alarm + job are re-armed automatically.
 */
class WidgetRefreshJobService : JobService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningJobs = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val jobId = params.jobId
        val appContext = applicationContext
        val previous = runningJobs.remove(jobId)
        previous?.cancel()

        val job = serviceScope.launch {
            try {
                ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                    context = appContext,
                    reason = WidgetRefreshReason.BACKGROUND_JOB,
                    force = true,
                    target = WidgetRefreshTarget.ALL
                )
            } finally {
                runningJobs.remove(jobId)
                jobFinished(params, false)
            }
        }
        runningJobs[jobId] = job
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val job = runningJobs.remove(params.jobId)
        val wasActive = job?.isActive == true
        job?.cancel()
        // Only reschedule if Android interrupted active work before completion
        return wasActive
    }
}

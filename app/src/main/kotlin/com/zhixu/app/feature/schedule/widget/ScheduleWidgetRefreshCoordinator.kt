package com.zhixu.app.feature.schedule.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import androidx.core.content.ContextCompat
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.schedule.ActiveScheduleSnapshot
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.ScheduleLocalStore
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import com.zhixu.app.feature.homework.widget.HomeworkWidgetProvider
import com.zhixu.app.feature.homework.widget.HomeworkWidgetSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class WidgetRefreshReason {
    APPWIDGET_UPDATE,
    OPTIONS_CHANGED,
    USER_INTERACTION,
    DATA_CHANGED,
    USER_PRESENT,
    SCREEN_ON,
    APP_BACKGROUNDED,
    APP_FOREGROUNDED,
    TIME_OR_DATE_CHANGED,
    CONFIG_CHANGED,
    TIMELINE_TICK,
    MINUTE_TICK,
    BACKGROUND_JOB,
    BOOT_OR_RESTORE,
    PROCESS_START,
    MANUAL_REFRESH
}

enum class WidgetRefreshTarget {
    ALL,
    SCHEDULE_ONLY,
    HOMEWORK_ONLY;

    fun merge(other: WidgetRefreshTarget): WidgetRefreshTarget = when {
        this == other -> this
        else -> ALL
    }
}

/**
 * Unified standard-Android refresh coordinator shared by both [ScheduleWidgetProvider] and
 * [HomeworkWidgetProvider]:
 * - Dynamically registers standard visibility & system-clock broadcasts (`ACTION_USER_PRESENT`,
 *   `ACTION_SCREEN_ON`, `ACTION_TIME_TICK`, `ACTION_DATE_CHANGED`, `ACTION_TIME_CHANGED`,
 *   `ACTION_TIMEZONE_CHANGED`, `ACTION_CONFIGURATION_CHANGED`) while at least one schedule OR
 *   homework widget is placed on the home screen.
 * - Schedules ONE lightweight [AlarmManager] state-transition alarm targeting
 *   [ScheduleWidgetProvider.ACTION_TIMELINE_TICK] at the earliest next state boundary across both
 *   widget types (course imminent/start/end, homework overdue/urgent, or midnight rollover) so
 *   updates recover reliably even after process death.
 * - Applies concurrency serialization (`Mutex`), target-aware request coalescing, and lightweight
 *   debouncing so schedule and homework widgets never duplicate each other's local reads or trigger
 *   network requests.
 */
object ScheduleWidgetRefreshCoordinator {

    const val DEFAULT_DEBOUNCE_WINDOW_MS: Long = 1_200L
    const val PERIODIC_JOB_INTERVAL_MS: Long = 15L * 60_000L
    const val BOUNDARY_JOB_DEADLINE_SLACK_MS: Long = 120_000L
    private const val TIMELINE_ALARM_REQUEST_CODE: Int = 0x5A721001
    private const val JOB_ID_PERIODIC: Int = 0x5A722001
    private const val JOB_ID_BOUNDARY: Int = 0x5A722002
    private const val ALARM_FIRE_GUARD_MS: Long = 1_500L
    private const val INEXACT_ALARM_WINDOW_MS: Long = 60_000L
    private const val EARLY_BOUNDARY_TOLERANCE_MS: Long = 3_000L
    private const val MIDNIGHT_ROLLOVER_OFFSET_MS: Long = 2_000L

    private val coordinatorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()
    private val workerActive = AtomicBoolean(false)
    private val pendingRefresh = AtomicBoolean(false)
    private val pendingForcedRefresh = AtomicBoolean(false)
    private val pendingTarget = AtomicReference<WidgetRefreshTarget?>(null)

    private val homeworkDataVersion = AtomicLong(0L)

    private val receiverLock = Any()
    @Volatile
    private var runtimeReceiverRegistered = false
    private var runtimeReceiver: BroadcastReceiver? = null

    @Volatile
    private var lastRefreshCompletedAtMillis: Long = 0L
    @Volatile
    private var lastRenderedDateIso: String = ""
    @Volatile
    private var lastRenderedStoreModifiedMillis: Long = -1L
    @Volatile
    private var lastRenderedHomeworkVersion: Long = -1L
    @Volatile
    private var lastRenderedNightMode: Int = Configuration.UI_MODE_NIGHT_UNDEFINED
    @Volatile
    private var scheduleNextBoundaryMillis: Long = 0L
    @Volatile
    private var homeworkNextBoundaryMillis: Long = 0L
    @Volatile
    private var homeworkNextCountdownTickMillis: Long = 0L
    @Volatile
    private var nextScheduledBoundaryMillis: Long = 0L

    fun hasAnyActiveWidgets(context: Context): Boolean {
        val appContext = context.applicationContext
        return ScheduleWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty() ||
            HomeworkWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty()
    }

    /**
     * Pure computation of the earliest timestamp strictly after [nowMillis] at which schedule
     * widget display or course statuses will change.
     */
    fun computeNextTransitionMillis(
        todayOccurrences: List<ResolvedCourseOccurrence>,
        tomorrowOccurrences: List<ResolvedCourseOccurrence>,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        imminentWindowMs: Long = ScheduleWidgetProvider.UPCOMING_IMMINENT_WINDOW_MS
    ): Long {
        val nextMidnight = nextMidnightMillis(nowMillis, timeZone) + MIDNIGHT_ROLLOVER_OFFSET_MS
        var earliest = nextMidnight

        val allCandidates = todayOccurrences + tomorrowOccurrences
        for (occ in allCandidates) {
            if (occ.isAllDay) continue
            val dayStart = startOfDayMillis(occ.day.year, occ.day.month, occ.day.dayOfMonth, timeZone)
            val imminentAt = maxOf(occ.startMillis - imminentWindowMs, dayStart)
            if (imminentAt in (nowMillis + 1L) until earliest) {
                earliest = imminentAt
            }
            if (occ.startMillis in (nowMillis + 1L) until earliest) {
                earliest = occ.startMillis
            }
            if (occ.endMillis in (nowMillis + 1L) until earliest) {
                earliest = occ.endMillis
            }
        }
        return earliest
    }

    /**
     * Pure helper combining schedule & homework transition timestamps into ONE shared alarm time.
     */
    fun combineNextBoundaries(
        scheduleBoundaryMillis: Long,
        homeworkBoundaryMillis: Long
    ): Long {
        return when {
            scheduleBoundaryMillis > 0L && homeworkBoundaryMillis > 0L ->
                minOf(scheduleBoundaryMillis, homeworkBoundaryMillis)
            scheduleBoundaryMillis > 0L -> scheduleBoundaryMillis
            homeworkBoundaryMillis > 0L -> homeworkBoundaryMillis
            else -> 0L
        }
    }

    /**
     * Pure guard for `ACTION_TIME_TICK` (minute ticks while screen is on): returns `true` ONLY when
     * a real status boundary, calendar day, local schedule/homework data, or light/dark theme changed.
     */
    fun shouldTriggerMinuteTickRefresh(
        nowMillis: Long,
        currentTodayIso: String,
        lastRenderedDateIso: String,
        currentStoreModifiedMillis: Long,
        lastRenderedStoreModifiedMillis: Long,
        nextScheduledBoundaryMillis: Long,
        currentNightMode: Int,
        lastRenderedNightMode: Int,
        currentHomeworkVersion: Long = 0L,
        lastRenderedHomeworkVersion: Long = 0L
    ): Boolean {
        if (lastRenderedDateIso.isEmpty() || currentTodayIso != lastRenderedDateIso) return true
        if (lastRenderedStoreModifiedMillis < 0L || currentStoreModifiedMillis != lastRenderedStoreModifiedMillis) return true
        if (lastRenderedHomeworkVersion >= 0L && currentHomeworkVersion != lastRenderedHomeworkVersion) return true
        if (nextScheduledBoundaryMillis in 1L..nowMillis) return true
        if (lastRenderedNightMode != Configuration.UI_MODE_NIGHT_UNDEFINED &&
            currentNightMode != lastRenderedNightMode
        ) {
            return true
        }
        return false
    }

    /**
     * Pure policy controlling whether unchanged widgets may skip RemoteViews IPC redraws via
     * render-fingerprint comparison. Structural/explicit updates always redraw; background,
     * periodic, visibility, and tick refreshes redraw ONLY widgets whose content actually changed.
     */
    fun shouldAllowFingerprintSkip(reason: WidgetRefreshReason): Boolean = when (reason) {
        WidgetRefreshReason.APPWIDGET_UPDATE,
        WidgetRefreshReason.OPTIONS_CHANGED,
        WidgetRefreshReason.USER_INTERACTION,
        WidgetRefreshReason.CONFIG_CHANGED,
        WidgetRefreshReason.BOOT_OR_RESTORE,
        WidgetRefreshReason.MANUAL_REFRESH -> false
        WidgetRefreshReason.DATA_CHANGED,
        WidgetRefreshReason.USER_PRESENT,
        WidgetRefreshReason.SCREEN_ON,
        WidgetRefreshReason.APP_BACKGROUNDED,
        WidgetRefreshReason.APP_FOREGROUNDED,
        WidgetRefreshReason.TIME_OR_DATE_CHANGED,
        WidgetRefreshReason.TIMELINE_TICK,
        WidgetRefreshReason.MINUTE_TICK,
        WidgetRefreshReason.BACKGROUND_JOB,
        WidgetRefreshReason.PROCESS_START -> true
    }

    /**
     * Pure computation of the one-shot [JobScheduler] boundary backstop delay (ms) strictly after
     * [nowMillis], clamping tiny delays to a safe minimum floor. Returns `null` if no valid future
     * boundary exists.
     */
    fun computeBoundaryJobDelayMs(
        combinedBoundaryMillis: Long,
        nowMillis: Long,
        minDelayMs: Long = 5_000L
    ): Long? {
        if (combinedBoundaryMillis <= 0L) return null
        val rawDelay = combinedBoundaryMillis - nowMillis + ALARM_FIRE_GUARD_MS
        return rawDelay.coerceAtLeast(minDelayMs)
    }

    /**
     * Pure debounce decision to suppress back-to-back visibility bursts (e.g. `ACTION_SCREEN_ON`
     * followed immediately by `ACTION_USER_PRESENT`) when nothing has changed since the last render.
     */
    fun shouldSkipDebouncedRefresh(
        force: Boolean,
        nowMillis: Long,
        lastRefreshCompletedAtMillis: Long,
        debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
        hasStateOrDataChange: Boolean
    ): Boolean {
        if (force || hasStateOrDataChange) return false
        if (lastRefreshCompletedAtMillis <= 0L) return false
        val elapsed = nowMillis - lastRefreshCompletedAtMillis
        return elapsed in 0L until debounceWindowMs
    }

    /**
     * Event-driven notification invoked whenever Room `tasks` changes (sync, detail update, demo
     * seed, logout). Bumps the in-memory homework version and refreshes active homework widgets
     * only (never re-reads schedule JSON and never triggers network calls).
     */
    fun notifyHomeworkDataChanged(context: Context) {
        homeworkDataVersion.incrementAndGet()
        val appContext = context.applicationContext
        if (HomeworkWidgetProvider.getActiveWidgetIds(appContext).isEmpty()) return
        requestRefreshAsync(
            context = appContext,
            reason = WidgetRefreshReason.DATA_CHANGED,
            force = true,
            target = WidgetRefreshTarget.HOMEWORK_ONLY
        )
    }

    /**
     * Called when either widget type is deleted or disabled: cleans up runtime triggers & shared
     * timeline alarm ONLY when zero schedule AND zero homework widgets remain.
     */
    fun onWidgetSetChanged(context: Context) {
        val appContext = context.applicationContext
        val hasSchedule = ScheduleWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty()
        val hasHomework = HomeworkWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty()
        if (!hasSchedule) scheduleNextBoundaryMillis = 0L
        if (!hasHomework) {
            homeworkNextBoundaryMillis = 0L
            homeworkNextCountdownTickMillis = 0L
        }

        if (!hasSchedule && !hasHomework) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
            cancelBackgroundJobs(appContext)
            ScheduleWidgetProvider.clearRenderFingerprints()
            HomeworkWidgetProvider.clearRenderFingerprints()
        } else {
            val now = System.currentTimeMillis()
            val combined = combineNextBoundaries(scheduleNextBoundaryMillis, homeworkNextBoundaryMillis)
            nextScheduledBoundaryMillis = combined
            if (combined > now) {
                scheduleTimelineAlarm(appContext, combined + ALARM_FIRE_GUARD_MS)
            }
            ensureBackgroundJobsScheduled(appContext, combined, now)
        }
    }

    fun ensureRuntimeTriggersRegistered(context: Context) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
            cancelBackgroundJobs(appContext)
            return
        }
        synchronized(receiverLock) {
            if (runtimeReceiverRegistered) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent?) {
                    val action = intent?.action ?: return
                    val ac = ctx.applicationContext
                    when (action) {
                        Intent.ACTION_USER_PRESENT -> {
                            requestRefreshAsync(ac, WidgetRefreshReason.USER_PRESENT, force = false)
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            requestRefreshAsync(ac, WidgetRefreshReason.SCREEN_ON, force = false)
                        }
                        Intent.ACTION_TIME_TICK -> {
                            onMinuteTick(ac)
                        }
                        Intent.ACTION_TIME_CHANGED,
                        Intent.ACTION_TIMEZONE_CHANGED,
                        Intent.ACTION_DATE_CHANGED -> {
                            requestRefreshAsync(ac, WidgetRefreshReason.TIME_OR_DATE_CHANGED, force = true)
                        }
                        Intent.ACTION_CONFIGURATION_CHANGED -> {
                            val currentNight = currentNightMode(ac)
                            if (currentNight != lastRenderedNightMode) {
                                requestRefreshAsync(ac, WidgetRefreshReason.CONFIG_CHANGED, force = true)
                            }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                runtimeReceiver = receiver
                runtimeReceiverRegistered = true
            }
        }
    }

    fun unregisterRuntimeTriggers(context: Context) {
        val appContext = context.applicationContext
        synchronized(receiverLock) {
            val receiver = runtimeReceiver
            if (runtimeReceiverRegistered && receiver != null) {
                runCatching { appContext.unregisterReceiver(receiver) }
            }
            runtimeReceiver = null
            runtimeReceiverRegistered = false
        }
    }

    private fun onMinuteTick(appContext: Context) {
        if (!hasAnyActiveWidgets(appContext)) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
            cancelBackgroundJobs(appContext)
            return
        }
        val nowMillis = System.currentTimeMillis()
        val todayIso = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis).isoDate
        val storeMod = ScheduleLocalStore(appContext).lastModifiedMillis()
        val nightMode = currentNightMode(appContext)
        val shouldRefreshAll = shouldTriggerMinuteTickRefresh(
            nowMillis = nowMillis,
            currentTodayIso = todayIso,
            lastRenderedDateIso = lastRenderedDateIso,
            currentStoreModifiedMillis = storeMod,
            lastRenderedStoreModifiedMillis = lastRenderedStoreModifiedMillis,
            nextScheduledBoundaryMillis = nextScheduledBoundaryMillis,
            currentNightMode = nightMode,
            lastRenderedNightMode = lastRenderedNightMode,
            currentHomeworkVersion = homeworkDataVersion.get(),
            lastRenderedHomeworkVersion = lastRenderedHomeworkVersion
        )
        if (shouldRefreshAll) {
            requestRefreshAsync(appContext, WidgetRefreshReason.MINUTE_TICK, force = true, target = WidgetRefreshTarget.ALL)
            return
        }
        val homeworkCountdownDue = homeworkNextCountdownTickMillis in 1L..nowMillis &&
            HomeworkWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty()
        if (homeworkCountdownDue) {
            requestRefreshAsync(appContext, WidgetRefreshReason.MINUTE_TICK, force = true, target = WidgetRefreshTarget.HOMEWORK_ONLY)
        }
    }

    fun requestRefreshAsync(
        context: Context,
        reason: WidgetRefreshReason,
        force: Boolean = false,
        target: WidgetRefreshTarget = WidgetRefreshTarget.ALL
    ) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
            cancelBackgroundJobs(appContext)
            return
        }
        pendingTarget.updateAndGet { prev -> prev?.merge(target) ?: target }
        pendingRefresh.set(true)
        if (force) pendingForcedRefresh.set(true)
        launchDrainWorkerIfNeeded(appContext, reason)
    }

    private fun launchDrainWorkerIfNeeded(
        appContext: Context,
        initialReason: WidgetRefreshReason
    ) {
        if (!workerActive.compareAndSet(false, true)) return
        coordinatorScope.launch {
            try {
                var reason = initialReason
                while (pendingRefresh.getAndSet(false)) {
                    val force = pendingForcedRefresh.getAndSet(false)
                    val target = pendingTarget.getAndSet(null) ?: WidgetRefreshTarget.ALL
                    executeRefreshLocked(appContext, reason, force, target)
                    reason = WidgetRefreshReason.MANUAL_REFRESH
                }
            } finally {
                workerActive.set(false)
                if (pendingRefresh.get()) {
                    launchDrainWorkerIfNeeded(appContext, WidgetRefreshReason.MANUAL_REFRESH)
                }
            }
        }
    }

    suspend fun requestRefreshSuspend(
        context: Context,
        reason: WidgetRefreshReason,
        force: Boolean = true,
        target: WidgetRefreshTarget = WidgetRefreshTarget.ALL
    ) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
            cancelBackgroundJobs(appContext)
            return
        }
        // If an alarm woke up slightly early before a scheduled transition boundary, wait out the
        // tiny remainder (<= 3s) so status calculation crosses the exact boundary cleanly.
        if (reason == WidgetRefreshReason.TIMELINE_TICK) {
            val earlyGap = nextScheduledBoundaryMillis - System.currentTimeMillis()
            if (earlyGap in 1L..EARLY_BOUNDARY_TOLERANCE_MS) {
                delay(earlyGap + 250L)
            }
        }
        executeRefreshLocked(appContext, reason, force, target)
    }

    private suspend fun executeRefreshLocked(
        appContext: Context,
        reason: WidgetRefreshReason,
        force: Boolean,
        target: WidgetRefreshTarget
    ) {
        refreshMutex.withLock {
            val scheduleIds = ScheduleWidgetProvider.getActiveWidgetIds(appContext)
            val homeworkIds = HomeworkWidgetProvider.getActiveWidgetIds(appContext)
            if (scheduleIds.isEmpty() && homeworkIds.isEmpty()) {
                unregisterRuntimeTriggers(appContext)
                cancelTimelineAlarm(appContext)
                cancelBackgroundJobs(appContext)
                ScheduleWidgetProvider.clearRenderFingerprints()
                HomeworkWidgetProvider.clearRenderFingerprints()
                pendingRefresh.set(false)
                pendingForcedRefresh.set(false)
                pendingTarget.set(null)
                return
            }
            ensureRuntimeTriggersRegistered(appContext)

            val nowMillis = System.currentTimeMillis()
            val todayIso = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis).isoDate
            val storeMod = ScheduleLocalStore(appContext).lastModifiedMillis()
            val hwVersion = homeworkDataVersion.get()
            val nightMode = currentNightMode(appContext)
            val homeworkCountdownDue = homeworkIds.isNotEmpty() &&
                homeworkNextCountdownTickMillis in 1L..nowMillis
            val hasStateOrDataChange = homeworkCountdownDue || shouldTriggerMinuteTickRefresh(
                nowMillis = nowMillis,
                currentTodayIso = todayIso,
                lastRenderedDateIso = lastRenderedDateIso,
                currentStoreModifiedMillis = storeMod,
                lastRenderedStoreModifiedMillis = lastRenderedStoreModifiedMillis,
                nextScheduledBoundaryMillis = nextScheduledBoundaryMillis,
                currentNightMode = nightMode,
                lastRenderedNightMode = lastRenderedNightMode,
                currentHomeworkVersion = hwVersion,
                lastRenderedHomeworkVersion = lastRenderedHomeworkVersion
            )

            val skip = shouldSkipDebouncedRefresh(
                force = force,
                nowMillis = nowMillis,
                lastRefreshCompletedAtMillis = lastRefreshCompletedAtMillis,
                hasStateOrDataChange = hasStateOrDataChange
            )
            if (skip) return

            val allowFingerprintSkip = shouldAllowFingerprintSkip(reason)
            val refreshSchedule = scheduleIds.isNotEmpty() &&
                (target == WidgetRefreshTarget.ALL || target == WidgetRefreshTarget.SCHEDULE_ONLY)
            val refreshHomework = homeworkIds.isNotEmpty() &&
                (target == WidgetRefreshTarget.ALL || target == WidgetRefreshTarget.HOMEWORK_ONLY)

            if (!scheduleIds.isNotEmpty()) scheduleNextBoundaryMillis = 0L
            if (!homeworkIds.isNotEmpty()) {
                homeworkNextBoundaryMillis = 0L
                homeworkNextCountdownTickMillis = 0L
            }

            if (refreshSchedule) {
                val scheduleNext = ScheduleWidgetProvider.performCoordinatedRefresh(
                    context = appContext,
                    appWidgetIds = scheduleIds,
                    nowMillis = nowMillis,
                    reason = reason,
                    allowSkipIfUnchanged = allowFingerprintSkip
                )
                scheduleNextBoundaryMillis = scheduleNext
            }
            if (refreshHomework) {
                val hwBoundaries = HomeworkWidgetProvider.performCoordinatedRefresh(
                    context = appContext,
                    appWidgetIds = homeworkIds,
                    nowMillis = nowMillis,
                    reason = reason,
                    allowSkipIfUnchanged = allowFingerprintSkip
                )
                homeworkNextBoundaryMillis = hwBoundaries.alarmBoundaryMillis
                homeworkNextCountdownTickMillis = hwBoundaries.countdownTickMillis
                lastRenderedHomeworkVersion = hwVersion
            }

            if (refreshSchedule || refreshHomework) {
                val completedAt = System.currentTimeMillis()
                lastRefreshCompletedAtMillis = completedAt
                lastRenderedDateIso = todayIso
                lastRenderedStoreModifiedMillis = storeMod
                lastRenderedNightMode = nightMode
                rescheduleCombinedTimelineAlarm(appContext, completedAt)
            }
        }
    }

    /**
     * Pure helper computing the earliest schedule widget transition boundary for [snapshot] at [nowMillis].
     */
    fun computeScheduleNextBoundaryMillis(
        snapshot: ActiveScheduleSnapshot,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val todayInfo = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone)
        val tomorrowMillis = startOfDayMillis(todayInfo.year, todayInfo.month, todayInfo.dayOfMonth, timeZone) + 86_400_000L
        val tomorrowInfo = ScheduleOccurrenceResolver.dayInfoForMillis(tomorrowMillis, nowMillis, timeZone)

        val todayOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(
            snapshot = snapshot,
            day = todayInfo,
            teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, todayInfo),
            timeZone = timeZone
        )
        val tomorrowOccs = ScheduleOccurrenceResolver.resolveOccurrencesForDay(
            snapshot = snapshot,
            day = tomorrowInfo,
            teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, tomorrowInfo),
            timeZone = timeZone
        )

        return computeNextTransitionMillis(
            todayOccurrences = todayOccs,
            tomorrowOccurrences = tomorrowOccs,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
    }

    /**
     * Records completed direct schedule widget render state (e.g. user day/week switch or resize)
     * and updates the shared timeline alarm + background jobs.
     */
    fun onWidgetRendered(
        context: Context,
        snapshot: ActiveScheduleSnapshot,
        nowMillis: Long
    ) {
        val appContext = context.applicationContext
        val timeZone = TimeZone.getDefault()
        val todayInfo = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone)
        scheduleNextBoundaryMillis = computeScheduleNextBoundaryMillis(snapshot, nowMillis, timeZone)
        val completedAt = System.currentTimeMillis()
        lastRefreshCompletedAtMillis = completedAt
        lastRenderedDateIso = todayInfo.isoDate
        lastRenderedStoreModifiedMillis = ScheduleLocalStore(appContext).lastModifiedMillis()
        lastRenderedNightMode = currentNightMode(appContext)
        rescheduleCombinedTimelineAlarm(appContext, completedAt)
    }

    /**
     * Records completed direct homework widget render (e.g. `onAppWidgetOptionsChanged`) and
     * updates the shared timeline alarm + background jobs.
     */
    fun onHomeworkWidgetRendered(
        context: Context,
        tasks: List<HomeworkTask>,
        nowMillis: Long
    ) {
        val appContext = context.applicationContext
        val timeZone = TimeZone.getDefault()
        val overdueDays = HomeworkWidgetSettings.getOverdueWindowDays(appContext)
        homeworkNextBoundaryMillis = HomeworkWidgetProvider.computeNextTransitionMillis(tasks, nowMillis, timeZone, overdueDays)
        homeworkNextCountdownTickMillis = HomeworkWidgetProvider.computeNextCountdownTickMillis(tasks, nowMillis, timeZone, overdueDays)
        val completedAt = System.currentTimeMillis()
        lastRefreshCompletedAtMillis = completedAt
        lastRenderedDateIso = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone).isoDate
        lastRenderedHomeworkVersion = homeworkDataVersion.get()
        lastRenderedNightMode = currentNightMode(appContext)
        rescheduleCombinedTimelineAlarm(appContext, completedAt)
    }

    private fun rescheduleCombinedTimelineAlarm(
        appContext: Context,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val combined = combineNextBoundaries(scheduleNextBoundaryMillis, homeworkNextBoundaryMillis)
        nextScheduledBoundaryMillis = combined
        if (combined > 0L) {
            scheduleTimelineAlarm(appContext, maxOf(combined, nowMillis) + ALARM_FIRE_GUARD_MS)
        } else {
            cancelTimelineAlarm(appContext)
        }
        ensureBackgroundJobsScheduled(appContext, combined, nowMillis)
    }

    /**
     * Schedules ONE unified lightweight periodic [JobScheduler] sweep (15 min, persisted across
     * reboots) plus ONE one-shot boundary backstop job targeting the earliest combined course/homework
     * transition. Guarantees widgets recover cleanly after process death, Doze, or dropped alarms
     * without running any foreground service or high-frequency polling.
     */
    fun ensureBackgroundJobsScheduled(
        context: Context,
        combinedBoundaryMillis: Long = nextScheduledBoundaryMillis,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            cancelBackgroundJobs(appContext)
            return
        }
        val scheduler = appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val component = ComponentName(appContext, WidgetRefreshJobService::class.java)

        // 1. Periodic 15-minute safety sweep (only schedule if not already registered so we never reset its timer)
        if (scheduler.getPendingJob(JOB_ID_PERIODIC) == null) {
            val periodic = JobInfo.Builder(JOB_ID_PERIODIC, component)
                .setPeriodic(PERIODIC_JOB_INTERVAL_MS)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(periodic) }
        }

        // 2. One-shot exact-boundary backstop job for the earliest course or homework state transition
        val boundaryDelayMs = computeBoundaryJobDelayMs(combinedBoundaryMillis, nowMillis)
        if (boundaryDelayMs != null) {
            val boundaryJob = JobInfo.Builder(JOB_ID_BOUNDARY, component)
                .setMinimumLatency(boundaryDelayMs)
                .setOverrideDeadline(boundaryDelayMs + BOUNDARY_JOB_DEADLINE_SLACK_MS)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(boundaryJob) }
        } else {
            runCatching { scheduler.cancel(JOB_ID_BOUNDARY) }
        }
    }

    fun cancelBackgroundJobs(context: Context) {
        val scheduler = context.applicationContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        runCatching { scheduler.cancel(JOB_ID_PERIODIC) }
        runCatching { scheduler.cancel(JOB_ID_BOUNDARY) }
    }

    fun scheduleTimelineAlarm(context: Context, triggerAtMillis: Long) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            cancelTimelineAlarm(appContext)
            return
        }
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildTimelinePendingIntent(appContext, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            ?: return

        val canExact = CourseReminderScheduler.canScheduleExactAlarms(appContext)
        runCatching {
            if (canExact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                // setWindow never fires early before triggerAtMillis and stays tightly bounded (~60s)
                alarmManager.setWindow(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    INEXACT_ALARM_WINDOW_MS,
                    pi
                )
            }
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis + 2_000L, pi)
            }
        }
    }

    fun cancelTimelineAlarm(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = buildTimelinePendingIntent(appContext, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            ?: return
        runCatching {
            alarmManager.cancel(pi)
            pi.cancel()
        }
        nextScheduledBoundaryMillis = 0L
    }

    private fun buildTimelinePendingIntent(context: Context, flags: Int): PendingIntent? {
        val intent = Intent(context, ScheduleWidgetProvider::class.java).apply {
            action = ScheduleWidgetProvider.ACTION_TIMELINE_TICK
        }
        return PendingIntent.getBroadcast(
            context,
            TIMELINE_ALARM_REQUEST_CODE,
            intent,
            flags
        )
    }

    private fun currentNightMode(context: Context): Int {
        return context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    private fun startOfDayMillis(year: Int, month1Based: Int, dayOfMonth: Int, timeZone: TimeZone): Long {
        return Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month1Based - 1, dayOfMonth, 0, 0, 0)
        }.timeInMillis
    }

    private fun nextMidnightMillis(nowMillis: Long, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH)
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return Calendar.getInstance(timeZone).apply {
            clear()
            set(y, m, d, 0, 0, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
    }
}

package com.zhixu.app.feature.schedule.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    private const val TIMELINE_ALARM_REQUEST_CODE: Int = 0x5A721001
    private const val ALARM_FIRE_GUARD_MS: Long = 500L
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
        } else {
            val combined = combineNextBoundaries(scheduleNextBoundaryMillis, homeworkNextBoundaryMillis)
            nextScheduledBoundaryMillis = combined
            if (combined > System.currentTimeMillis()) {
                scheduleTimelineAlarm(appContext, combined + ALARM_FIRE_GUARD_MS)
            }
        }
    }

    fun ensureRuntimeTriggersRegistered(context: Context) {
        val appContext = context.applicationContext
        if (!hasAnyActiveWidgets(appContext)) {
            unregisterRuntimeTriggers(appContext)
            cancelTimelineAlarm(appContext)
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
            return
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
                ScheduleWidgetProvider.performCoordinatedRefresh(
                    context = appContext,
                    appWidgetIds = scheduleIds,
                    nowMillis = nowMillis,
                    reason = reason
                )
            }
            if (refreshHomework) {
                val hwBoundaries = HomeworkWidgetProvider.performCoordinatedRefresh(
                    context = appContext,
                    appWidgetIds = homeworkIds,
                    nowMillis = nowMillis,
                    reason = reason
                )
                homeworkNextBoundaryMillis = hwBoundaries.alarmBoundaryMillis
                homeworkNextCountdownTickMillis = hwBoundaries.countdownTickMillis
                lastRenderedHomeworkVersion = hwVersion
            }

            if (refreshSchedule || refreshHomework) {
                lastRefreshCompletedAtMillis = System.currentTimeMillis()
                lastRenderedDateIso = todayIso
                lastRenderedStoreModifiedMillis = storeMod
                lastRenderedNightMode = nightMode
                rescheduleCombinedTimelineAlarm(appContext)
            }
        }
    }

    /**
     * Records completed schedule widget render state and updates the shared timeline alarm.
     */
    fun onWidgetRendered(
        context: Context,
        snapshot: ActiveScheduleSnapshot,
        nowMillis: Long
    ) {
        val appContext = context.applicationContext
        val timeZone = TimeZone.getDefault()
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

        scheduleNextBoundaryMillis = computeNextTransitionMillis(
            todayOccurrences = todayOccs,
            tomorrowOccurrences = tomorrowOccs,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        lastRefreshCompletedAtMillis = System.currentTimeMillis()
        lastRenderedDateIso = todayInfo.isoDate
        lastRenderedStoreModifiedMillis = ScheduleLocalStore(appContext).lastModifiedMillis()
        lastRenderedNightMode = currentNightMode(appContext)
        rescheduleCombinedTimelineAlarm(appContext)
    }

    /**
     * Records completed direct homework widget render (e.g. `onAppWidgetOptionsChanged`) and
     * updates the shared timeline alarm.
     */
    fun onHomeworkWidgetRendered(
        context: Context,
        tasks: List<HomeworkTask>,
        nowMillis: Long
    ) {
        val appContext = context.applicationContext
        val timeZone = TimeZone.getDefault()
        homeworkNextBoundaryMillis = HomeworkWidgetProvider.computeNextTransitionMillis(tasks, nowMillis, timeZone)
        homeworkNextCountdownTickMillis = HomeworkWidgetProvider.computeNextCountdownTickMillis(tasks, nowMillis, timeZone)
        lastRefreshCompletedAtMillis = System.currentTimeMillis()
        lastRenderedDateIso = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone).isoDate
        lastRenderedHomeworkVersion = homeworkDataVersion.get()
        lastRenderedNightMode = currentNightMode(appContext)
        rescheduleCombinedTimelineAlarm(appContext)
    }

    private fun rescheduleCombinedTimelineAlarm(appContext: Context) {
        val combined = combineNextBoundaries(scheduleNextBoundaryMillis, homeworkNextBoundaryMillis)
        nextScheduledBoundaryMillis = combined
        if (combined > 0L) {
            scheduleTimelineAlarm(appContext, combined + ALARM_FIRE_GUARD_MS)
        } else {
            cancelTimelineAlarm(appContext)
        }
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
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        }.onFailure {
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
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

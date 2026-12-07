package com.zhixu.app.feature.homework.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.zhixu.app.MainActivity
import com.zhixu.app.R
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class WidgetHomeworkEntry(
    val task: HomeworkTask,
    val effectiveStatus: TaskStatus,
    val isOverdue: Boolean,
    val isUrgent: Boolean,
    val statusLabel: String,
    val countdownLabel: String,
    val formattedDueTime: String
)

internal data class HomeworkWidgetRefreshBoundaries(
    val alarmBoundaryMillis: Long,
    val countdownTickMillis: Long
)

/**
 * Lightweight persisted preferences for the desktop Homework App Widget.
 * Default hides overdue tasks older than 7 days (1 week); configurable from Settings.
 */
object HomeworkWidgetSettings {
    const val DEFAULT_OVERDUE_WINDOW_DAYS: Int = 7
    const val OVERDUE_WINDOW_UNLIMITED: Int = -1
    val OVERDUE_WINDOW_OPTIONS: List<Int> = listOf(0, 3, 7, 14, 30, OVERDUE_WINDOW_UNLIMITED)

    private const val PREFS_NAME = "homework_widget_settings_v1"
    private const val KEY_OVERDUE_WINDOW_DAYS = "overdue_window_days"

    fun getOverdueWindowDays(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getInt(KEY_OVERDUE_WINDOW_DAYS, DEFAULT_OVERDUE_WINDOW_DAYS)
        return if (raw == OVERDUE_WINDOW_UNLIMITED || raw >= 0) raw else DEFAULT_OVERDUE_WINDOW_DAYS
    }

    fun setOverdueWindowDays(context: Context, days: Int) {
        val normalized = if (days < 0) OVERDUE_WINDOW_UNLIMITED else days
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_OVERDUE_WINDOW_DAYS, normalized)
            .apply()
    }

    fun optionLabel(days: Int): String = when {
        days < 0 -> "全部显示"
        days == 0 -> "不显示逾期"
        days == DEFAULT_OVERDUE_WINDOW_DAYS -> "${days} 天内（默认）"
        else -> "${days} 天内"
    }

    fun summaryLabel(days: Int): String = when {
        days < 0 -> "显示全部未完成逾期作业"
        days == 0 -> "隐藏所有已逾期作业"
        else -> "仅显示 ${days} 天内逾期，更早自动隐藏"
    }
}

/**
 * Native Desktop Homework App Widget ("知序作业"):
 * - Coexists cleanly alongside [com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider].
 * - Reuses the local Room `tasks` table ([HomeworkDatabase]) & [TaskBuckets.effectiveStatus]
 *   directly (zero duplicate storage, zero network requests on refresh).
 * - Shares [ScheduleWidgetRefreshCoordinator] for visibility triggers, debouncing, concurrency
 *   control, and process-death-proof timeline transitions.
 * - Displays unfinished homework prioritized by nearest deadline (explicit due dates before
 *   undated tasks), removes completed items immediately, and retains overdue unfinished items with
 *   explicit overdue styling.
 */
class HomeworkWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        val appContext = context.applicationContext
        ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                    context = appContext,
                    reason = WidgetRefreshReason.APPWIDGET_UPDATE,
                    force = true
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDisabled(context: Context) {
        ScheduleWidgetRefreshCoordinator.onWidgetSetChanged(context.applicationContext)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            lastRenderFingerprints.remove(id)
        }
        ScheduleWidgetRefreshCoordinator.onWidgetSetChanged(context.applicationContext)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                    context = appContext,
                    reason = WidgetRefreshReason.APPWIDGET_UPDATE,
                    force = true
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val appContext = context.applicationContext
        ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                val nowMillis = System.currentTimeMillis()
                val overdueDays = HomeworkWidgetSettings.getOverdueWindowDays(appContext)
                val tasks = HomeworkDatabase.getInstance(appContext).dao().allTasks().map { it.toDomain() }
                val entries = selectTasksForWidget(tasks, nowMillis, overdueRetentionDays = overdueDays)
                renderSingleWidget(
                    context = appContext,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = appWidgetId,
                    entries = entries,
                    optionsOverride = newOptions
                )
                ScheduleWidgetRefreshCoordinator.onHomeworkWidgetRendered(appContext, tasks, nowMillis)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray?, newWidgetIds: IntArray?) {
        val appContext = context.applicationContext
        ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                    context = appContext,
                    reason = WidgetRefreshReason.APPWIDGET_UPDATE,
                    force = true
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> {
                val appContext = context.applicationContext
                val pendingResult = goAsync()
                widgetScope.launch {
                    try {
                        ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                            context = appContext,
                            reason = WidgetRefreshReason.MANUAL_REFRESH,
                            force = true
                        )
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            else -> super.onReceive(context, intent)
        }
    }

    private data class SlotViewIds(
        val containerId: Int,
        val bgId: Int,
        val barId: Int,
        val titleId: Int,
        val statusId: Int,
        val metaId: Int
    )

    companion object {
        const val ACTION_REFRESH = "com.zhixu.app.homework_widget.ACTION_REFRESH"
        const val URGENT_WINDOW_MS: Long = 24L * 60L * 60_000L
        const val MAX_SLOTS: Int = 6
        private const val MIDNIGHT_ROLLOVER_OFFSET_MS: Long = 2_000L

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val lastRenderFingerprints = ConcurrentHashMap<Int, String>()

        fun clearRenderFingerprints() {
            lastRenderFingerprints.clear()
        }

        /**
         * Pure render-fingerprint builder encoding every visible homework card's title, course,
         * countdown, overdue/urgent state, due date label, count, and theme so background sweeps
         * skip RemoteViews IPC when nothing displayed has changed.
         */
        fun computeRenderFingerprint(
            appWidgetId: Int,
            entries: List<WidgetHomeworkEntry>,
            minHeightDp: Int,
            isDark: Boolean
        ): String {
            val (visibleCount, remainingCount) = computeVisibleCapacity(entries.size, minHeightDp, SLOTS.size)
            val overdueCount = entries.count { it.isOverdue }
            val sb = StringBuilder(256)
            sb.append(appWidgetId).append('|')
                .append(minHeightDp).append('|')
                .append(if (isDark) 'D' else 'L').append('|')
                .append(entries.size).append('|')
                .append(overdueCount).append('|')
                .append(remainingCount)
            for (i in 0 until visibleCount) {
                val e = entries[i]
                sb.append(';')
                    .append(e.task.key).append(',')
                    .append(e.task.title).append(',')
                    .append(e.task.courseName).append(',')
                    .append(e.effectiveStatus.ordinal).append(',')
                    .append(e.isOverdue).append(',')
                    .append(e.isUrgent).append(',')
                    .append(e.countdownLabel).append(',')
                    .append(e.formattedDueTime)
            }
            return sb.toString()
        }

        private val SLOTS = listOf(
            SlotViewIds(R.id.hw_slot_0, R.id.hw_slot_0_bg, R.id.hw_slot_0_bar, R.id.hw_slot_0_title, R.id.hw_slot_0_status, R.id.hw_slot_0_meta),
            SlotViewIds(R.id.hw_slot_1, R.id.hw_slot_1_bg, R.id.hw_slot_1_bar, R.id.hw_slot_1_title, R.id.hw_slot_1_status, R.id.hw_slot_1_meta),
            SlotViewIds(R.id.hw_slot_2, R.id.hw_slot_2_bg, R.id.hw_slot_2_bar, R.id.hw_slot_2_title, R.id.hw_slot_2_status, R.id.hw_slot_2_meta),
            SlotViewIds(R.id.hw_slot_3, R.id.hw_slot_3_bg, R.id.hw_slot_3_bar, R.id.hw_slot_3_title, R.id.hw_slot_3_status, R.id.hw_slot_3_meta),
            SlotViewIds(R.id.hw_slot_4, R.id.hw_slot_4_bg, R.id.hw_slot_4_bar, R.id.hw_slot_4_title, R.id.hw_slot_4_status, R.id.hw_slot_4_meta),
            SlotViewIds(R.id.hw_slot_5, R.id.hw_slot_5_bg, R.id.hw_slot_5_bar, R.id.hw_slot_5_title, R.id.hw_slot_5_status, R.id.hw_slot_5_meta)
        )

        fun getActiveWidgetIds(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context.applicationContext)
            val component = ComponentName(context.applicationContext, HomeworkWidgetProvider::class.java)
            return manager.getAppWidgetIds(component)
        }

        /**
         * Pure helper determining whether an overdue unfinished [task] falls within the configured
         * [overdueRetentionDays] window (`-1` = unlimited, `0` = hide all overdue, `> 0` = keep
         * overdue tasks whose age since deadline does not exceed `overdueRetentionDays` days).
         */
        fun isOverdueWithinWindow(
            task: HomeworkTask,
            nowMillis: Long,
            overdueRetentionDays: Int = HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS
        ): Boolean {
            if (overdueRetentionDays < 0) return true
            if (overdueRetentionDays == 0) return false
            val maxAgeMs = overdueRetentionDays.toLong() * 86_400_000L
            val dueAt = task.dueAt ?: return false
            val overdueAgeMs = (nowMillis - dueAt).coerceAtLeast(0L)
            return overdueAgeMs <= maxAgeMs
        }

        /**
         * Pure selector & sorter reusing [HomeworkTask] and [TaskBuckets.effectiveStatus]:
         * - Keeps ONLY [TaskType.WORK] items that are NOT completed (excludes [TaskStatus.SUBMITTED]
         *   and [TaskStatus.GRADED]).
         * - Retains overdue unfinished items ([TaskStatus.EXPIRED]) only within [overdueRetentionDays]
         *   (default 7 days; older overdue items are automatically hidden from the desktop widget).
         * - Ordering:
         *   0) Active [TaskStatus.TODO] with explicit `dueAt` -> `dueAt` ascending (nearest first)
         *   1) Overdue [TaskStatus.EXPIRED] with explicit `dueAt` -> `dueAt` descending (most recent first)
         *   2) Active [TaskStatus.TODO] with `dueAt == null` -> `title` ascending
         *   3) Overdue [TaskStatus.EXPIRED] with `dueAt == null` -> `title` ascending
         */
        fun selectTasksForWidget(
            tasks: List<HomeworkTask>,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault(),
            overdueRetentionDays: Int = HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS
        ): List<WidgetHomeworkEntry> {
            return tasks
                .asSequence()
                .filter { it.type == TaskType.WORK }
                .mapNotNull { task ->
                    val effective = TaskBuckets.effectiveStatus(task, nowMillis)
                    if (effective == TaskStatus.SUBMITTED || effective == TaskStatus.GRADED) {
                        return@mapNotNull null
                    }
                    val isOverdue = effective == TaskStatus.EXPIRED
                    if (isOverdue && !isOverdueWithinWindow(task, nowMillis, overdueRetentionDays)) {
                        return@mapNotNull null
                    }
                    val dueAt = task.dueAt
                    val isUrgent = !isOverdue && dueAt != null && (dueAt - nowMillis) in 1L..URGENT_WINDOW_MS
                    WidgetHomeworkEntry(
                        task = task,
                        effectiveStatus = effective,
                        isOverdue = isOverdue,
                        isUrgent = isUrgent,
                        statusLabel = if (isOverdue) "已逾期" else "未完成",
                        countdownLabel = formatCountdown(dueAt, isOverdue, nowMillis),
                        formattedDueTime = formatDueTime(dueAt, isOverdue, nowMillis, timeZone)
                    )
                }
                .sortedWith(
                    Comparator { a, b ->
                        val bucketA = sortBucket(a)
                        val bucketB = sortBucket(b)
                        if (bucketA != bucketB) return@Comparator bucketA.compareTo(bucketB)
                        when (bucketA) {
                            0 -> {
                                val cmp = (a.task.dueAt ?: Long.MAX_VALUE).compareTo(b.task.dueAt ?: Long.MAX_VALUE)
                                if (cmp != 0) cmp else a.task.title.compareTo(b.task.title)
                            }
                            1 -> {
                                val cmp = (b.task.dueAt ?: Long.MIN_VALUE).compareTo(a.task.dueAt ?: Long.MIN_VALUE)
                                if (cmp != 0) cmp else a.task.title.compareTo(b.task.title)
                            }
                            else -> a.task.title.compareTo(b.task.title)
                        }
                    }
                )
                .toList()
        }

        private fun sortBucket(entry: WidgetHomeworkEntry): Int {
            val hasDue = entry.task.dueAt != null
            return when {
                !entry.isOverdue && hasDue -> 0
                entry.isOverdue && hasDue -> 1
                !entry.isOverdue -> 2
                else -> 3
            }
        }

        /**
         * Pure countdown formatter prioritizing concise remaining time / overdue duration:
         * - Undated: "未设置" (or "已逾期" if server marked expired without timestamp).
         * - Upcoming: "不足1分钟", "35分钟", "5时20分" / "4小时", "2天5时" / "3天".
         * - Overdue unfinished: "已逾期 1分钟内", "已逾期 30分钟", "已逾期 2小时", "已逾期 2天".
         * Strictly non-negative across timezone & cross-day boundaries because it operates on UTC epoch millis.
         */
        fun formatCountdown(
            dueAt: Long?,
            isOverdue: Boolean,
            nowMillis: Long
        ): String {
            if (dueAt == null) return if (isOverdue) "已逾期" else "未设置"
            if (isOverdue || dueAt <= nowMillis) {
                val overdueMs = (nowMillis - dueAt).coerceAtLeast(0L)
                return when {
                    overdueMs < 60_000L -> "已逾期 1分钟内"
                    overdueMs < 3_600_000L -> "已逾期 ${overdueMs / 60_000L}分钟"
                    overdueMs < 86_400_000L -> "已逾期 ${overdueMs / 3_600_000L}小时"
                    else -> "已逾期 ${overdueMs / 86_400_000L}天"
                }
            }
            val remainingMs = dueAt - nowMillis
            return when {
                remainingMs < 60_000L -> "不足1分钟"
                remainingMs < 3_600_000L -> "${remainingMs / 60_000L}分钟"
                remainingMs < 86_400_000L -> {
                    val hours = remainingMs / 3_600_000L
                    val mins = (remainingMs % 3_600_000L) / 60_000L
                    if (mins > 0L) "${hours}时${mins}分" else "${hours}小时"
                }
                else -> {
                    val days = remainingMs / 86_400_000L
                    val hours = (remainingMs % 86_400_000L) / 3_600_000L
                    if (hours > 0L) "${days}天${hours}时" else "${days}天"
                }
            }
        }

        /**
         * Pure timezone-safe deadline date/time formatter for secondary card metadata.
         */
        fun formatDueTime(
            dueAt: Long?,
            @Suppress("UNUSED_PARAMETER") isOverdue: Boolean,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): String {
            if (dueAt == null) return "未设置"
            val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
            val dueCal = Calendar.getInstance(timeZone).apply { timeInMillis = dueAt }
            val timePart = String.format(
                Locale.US,
                "%02d:%02d",
                dueCal.get(Calendar.HOUR_OF_DAY),
                dueCal.get(Calendar.MINUTE)
            )

            val todayStart = Calendar.getInstance(timeZone).apply {
                clear()
                set(nowCal.get(Calendar.YEAR), nowCal.get(Calendar.MONTH), nowCal.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            }
            val yesterdayStart = (todayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -1) }
            val tomorrowStart = (todayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
            val dayAfterStart = (todayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 2) }

            return when {
                dueAt >= yesterdayStart.timeInMillis && dueAt < todayStart.timeInMillis -> "昨天 $timePart"
                dueAt >= todayStart.timeInMillis && dueAt < tomorrowStart.timeInMillis -> "今天 $timePart"
                dueAt >= tomorrowStart.timeInMillis && dueAt < dayAfterStart.timeInMillis -> "明天 $timePart"
                else -> String.format(
                    Locale.US,
                    "%d/%d %s",
                    dueCal.get(Calendar.MONTH) + 1,
                    dueCal.get(Calendar.DAY_OF_MONTH),
                    timePart
                )
            }
        }

        /**
         * Pure adaptive slot-count calculator based on widget height (`minHeightDp`) so cards
         * never overflow or stretch regardless of launcher grid dimensions.
         */
        fun computeVisibleCapacity(
            totalCount: Int,
            minHeightDp: Int,
            maxSlots: Int = MAX_SLOTS
        ): Pair<Int, Int> {
            if (totalCount <= 0) return 0 to 0
            val maxNoOverflow = when {
                minHeightDp < 130 -> 1
                minHeightDp < 170 -> 2
                minHeightDp < 215 -> 3
                minHeightDp < 260 -> 4
                minHeightDp < 305 -> 5
                else -> 6
            }.coerceAtMost(maxSlots)

            if (totalCount <= maxNoOverflow) {
                return totalCount to 0
            }
            val withMoreCapacity = when {
                minHeightDp < 150 -> 1
                minHeightDp < 190 -> 2
                minHeightDp < 235 -> 3
                minHeightDp < 280 -> 4
                else -> 5
            }.coerceAtMost(maxSlots)
            val remaining = (totalCount - withMoreCapacity).coerceAtLeast(1)
            return withMoreCapacity to remaining
        }

        /**
         * Pure computation of the earliest timestamp strictly after [nowMillis] when a homework
         * item's visual state, overdue visibility window, or relative deadline date changes.
         */
        fun computeNextTransitionMillis(
            tasks: List<HomeworkTask>,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault(),
            overdueRetentionDays: Int = HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS
        ): Long {
            val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
            val nextMidnight = Calendar.getInstance(timeZone).apply {
                clear()
                set(nowCal.get(Calendar.YEAR), nowCal.get(Calendar.MONTH), nowCal.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
                add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis + MIDNIGHT_ROLLOVER_OFFSET_MS

            var earliest = nextMidnight
            for (task in tasks) {
                if (task.type != TaskType.WORK) continue
                val effective = TaskBuckets.effectiveStatus(task, nowMillis)
                if (effective == TaskStatus.SUBMITTED || effective == TaskStatus.GRADED) continue
                val isOverdue = effective == TaskStatus.EXPIRED
                if (isOverdue && !isOverdueWithinWindow(task, nowMillis, overdueRetentionDays)) continue
                val dueAt = task.dueAt ?: continue
                if (dueAt in (nowMillis + 1L) until earliest) {
                    earliest = dueAt
                }
                val urgentAt = dueAt - URGENT_WINDOW_MS
                if (urgentAt in (nowMillis + 1L) until earliest) {
                    earliest = urgentAt
                }
                if (overdueRetentionDays > 0) {
                    val hideAt = dueAt + overdueRetentionDays.toLong() * 86_400_000L + 1_000L
                    if (hideAt in (nowMillis + 1L) until earliest) {
                        earliest = hideAt
                    }
                }
            }
            return earliest
        }

        /**
         * Pure computation of the earliest timestamp strictly after [nowMillis] when ANY visible
         * homework countdown text actually changes (minute rollover for <24h upcoming or <1h overdue,
         * hour rollover for >=24h upcoming or 1h..24h overdue, day rollover for >=24h overdue, plus
         * state/date/overdue-retention transitions).
         */
        fun computeNextCountdownTickMillis(
            tasks: List<HomeworkTask>,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault(),
            overdueRetentionDays: Int = HomeworkWidgetSettings.DEFAULT_OVERDUE_WINDOW_DAYS
        ): Long {
            var earliest = computeNextTransitionMillis(tasks, nowMillis, timeZone, overdueRetentionDays)
            val nextWallMinute = ((nowMillis / 60_000L) + 1L) * 60_000L
            for (task in tasks) {
                if (task.type != TaskType.WORK) continue
                val effective = TaskBuckets.effectiveStatus(task, nowMillis)
                if (effective == TaskStatus.SUBMITTED || effective == TaskStatus.GRADED) continue
                val isOverdue = effective == TaskStatus.EXPIRED
                if (isOverdue && !isOverdueWithinWindow(task, nowMillis, overdueRetentionDays)) continue
                val dueAt = task.dueAt ?: continue
                val candidate = if (dueAt > nowMillis) {
                    val rem = dueAt - nowMillis
                    when {
                        rem < 60_000L -> dueAt
                        rem < 86_400_000L -> minOf(dueAt, nextWallMinute)
                        else -> {
                            val wholeHours = rem / 3_600_000L
                            val nextHours = if (rem % 3_600_000L == 0L) wholeHours - 1L else wholeHours
                            dueAt - nextHours * 3_600_000L
                        }
                    }
                } else {
                    val overdue = nowMillis - dueAt
                    when {
                        overdue < 3_600_000L -> dueAt + ((overdue / 60_000L) + 1L) * 60_000L
                        overdue < 86_400_000L -> dueAt + ((overdue / 3_600_000L) + 1L) * 3_600_000L
                        else -> dueAt + ((overdue / 86_400_000L) + 1L) * 86_400_000L
                    }
                }
                if (candidate in (nowMillis + 1L) until earliest) {
                    earliest = candidate
                }
            }
            return earliest
        }

        /**
         * Shared coordinated refresh entry invoked by [ScheduleWidgetRefreshCoordinator].
         * Reads Room `tasks` ONCE for all active homework widget instances (zero network calls)
         * and returns both the coarse AlarmManager boundary and the fine countdown display boundary.
         */
        internal suspend fun performCoordinatedRefresh(
            context: Context,
            appWidgetIds: IntArray,
            nowMillis: Long,
            @Suppress("UNUSED_PARAMETER") reason: WidgetRefreshReason,
            allowSkipIfUnchanged: Boolean = false
        ): HomeworkWidgetRefreshBoundaries {
            val appContext = context.applicationContext
            val timeZone = TimeZone.getDefault()
            val overdueDays = HomeworkWidgetSettings.getOverdueWindowDays(appContext)
            val tasks = HomeworkDatabase.getInstance(appContext).dao().allTasks().map { it.toDomain() }
            if (appWidgetIds.isNotEmpty()) {
                val manager = AppWidgetManager.getInstance(appContext)
                val entries = selectTasksForWidget(tasks, nowMillis, timeZone, overdueDays)
                for (id in appWidgetIds) {
                    runCatching {
                        renderSingleWidget(
                            context = appContext,
                            appWidgetManager = manager,
                            appWidgetId = id,
                            entries = entries,
                            allowSkipIfUnchanged = allowSkipIfUnchanged
                        )
                    }
                }
            }
            return HomeworkWidgetRefreshBoundaries(
                alarmBoundaryMillis = computeNextTransitionMillis(tasks, nowMillis, timeZone, overdueDays),
                countdownTickMillis = computeNextCountdownTickMillis(tasks, nowMillis, timeZone, overdueDays)
            )
        }

        private fun renderSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            entries: List<WidgetHomeworkEntry>,
            optionsOverride: Bundle? = null,
            allowSkipIfUnchanged: Boolean = false
        ) {
            val options = optionsOverride ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
                .takeIf { it > 0 } ?: 180
            val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

            val fingerprint = computeRenderFingerprint(
                appWidgetId = appWidgetId,
                entries = entries,
                minHeightDp = minHeightDp,
                isDark = isDark
            )
            if (allowSkipIfUnchanged && lastRenderFingerprints[appWidgetId] == fingerprint) {
                return
            }

            val views = RemoteViews(context.packageName, R.layout.widget_homework)
            val openListIntent = createOpenHomeworkPendingIntent(context, appWidgetId, taskKey = null)

            // Blank area, root, header & empty state all open the Homework List page
            views.setOnClickPendingIntent(R.id.hw_widget_root, openListIntent)
            views.setOnClickPendingIntent(R.id.hw_widget_header, openListIntent)
            views.setOnClickPendingIntent(R.id.hw_widget_content, openListIntent)

            val overdueCount = entries.count { it.isOverdue }
            val totalCount = entries.size
            val subtitleText = when {
                totalCount == 0 -> "暂无待办 · "
                overdueCount > 0 -> "$overdueCount 项已逾期 · 共 $totalCount 项 · "
                else -> "$totalCount 项未完成 · "
            }
            views.setTextViewText(R.id.hw_widget_subtitle, subtitleText)

            val badgeBgColor: Int
            val badgeTextColor: Int
            if (overdueCount > 0) {
                badgeBgColor = ContextCompat.getColor(context, R.color.widget_hw_badge_overdue_bg)
                badgeTextColor = ContextCompat.getColor(context, R.color.widget_hw_badge_overdue_text)
            } else {
                badgeBgColor = ContextCompat.getColor(context, R.color.widget_accent_soft)
                badgeTextColor = ContextCompat.getColor(context, R.color.widget_accent)
            }
            views.setInt(R.id.hw_widget_count_bg, "setColorFilter", badgeBgColor)
            views.setTextColor(R.id.hw_widget_count_text, badgeTextColor)
            views.setTextViewText(R.id.hw_widget_count_text, if (totalCount == 0) "✓" else totalCount.toString())

            if (entries.isEmpty()) {
                SLOTS.forEach { slot -> views.setViewVisibility(slot.containerId, View.GONE) }
                views.setViewVisibility(R.id.hw_widget_more, View.GONE)
                views.setViewVisibility(R.id.hw_widget_empty, View.VISIBLE)
                views.setOnClickPendingIntent(R.id.hw_widget_empty, openListIntent)
                appWidgetManager.updateAppWidget(appWidgetId, views)
                lastRenderFingerprints[appWidgetId] = fingerprint
                return
            }

            views.setViewVisibility(R.id.hw_widget_empty, View.GONE)
            val (visibleCount, remainingCount) = computeVisibleCapacity(entries.size, minHeightDp, SLOTS.size)

            val todoBg = ContextCompat.getColor(context, R.color.widget_hw_todo_bg)
            val todoBar = ContextCompat.getColor(context, R.color.widget_hw_todo_bar)
            val todoStatus = ContextCompat.getColor(context, R.color.widget_hw_todo_status)
            val urgentBg = ContextCompat.getColor(context, R.color.widget_hw_urgent_bg)
            val urgentBar = ContextCompat.getColor(context, R.color.widget_hw_urgent_bar)
            val urgentStatus = ContextCompat.getColor(context, R.color.widget_hw_urgent_status)
            val overdueBg = ContextCompat.getColor(context, R.color.widget_hw_overdue_bg)
            val overdueBar = ContextCompat.getColor(context, R.color.widget_hw_overdue_bar)
            val overdueStatus = ContextCompat.getColor(context, R.color.widget_hw_overdue_status)
            val secondaryText = ContextCompat.getColor(context, R.color.widget_text_secondary)

            for (i in SLOTS.indices) {
                val slot = SLOTS[i]
                if (i < visibleCount) {
                    val entry = entries[i]
                    val (bgColor, barColor, countdownColor) = when {
                        entry.isOverdue -> Triple(overdueBg, overdueBar, overdueStatus)
                        entry.isUrgent -> Triple(urgentBg, urgentBar, urgentStatus)
                        entry.task.dueAt == null -> Triple(todoBg, todoBar, secondaryText)
                        else -> Triple(todoBg, todoBar, todoStatus)
                    }

                    views.setViewVisibility(slot.containerId, View.VISIBLE)
                    views.setInt(slot.bgId, "setColorFilter", bgColor)
                    views.setInt(slot.barId, "setColorFilter", barColor)
                    views.setTextViewText(slot.titleId, entry.task.title.ifBlank { "未命名作业" })
                    views.setTextViewText(slot.statusId, entry.countdownLabel)
                    views.setTextColor(slot.statusId, countdownColor)

                    val courseLabel = entry.task.courseName.trim().ifBlank { entry.task.subject.label }
                    val metaText = if (entry.task.dueAt != null) {
                        "$courseLabel · ${entry.formattedDueTime}"
                    } else {
                        "$courseLabel · ${entry.statusLabel}"
                    }
                    views.setTextViewText(slot.metaId, metaText)
                    views.setTextColor(slot.metaId, if (entry.isOverdue) overdueStatus else secondaryText)

                    views.setOnClickPendingIntent(
                        slot.containerId,
                        createOpenHomeworkPendingIntent(context, appWidgetId, entry.task.key, i)
                    )
                } else {
                    views.setViewVisibility(slot.containerId, View.GONE)
                }
            }

            if (remainingCount > 0) {
                views.setViewVisibility(R.id.hw_widget_more, View.VISIBLE)
                views.setTextViewText(R.id.hw_widget_more, "还有 $remainingCount 项未完成作业")
                views.setOnClickPendingIntent(R.id.hw_widget_more, openListIntent)
            } else {
                views.setViewVisibility(R.id.hw_widget_more, View.GONE)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
            lastRenderFingerprints[appWidgetId] = fingerprint
        }

        private fun createOpenHomeworkPendingIntent(
            context: Context,
            appWidgetId: Int,
            taskKey: String?,
            slotIndex: Int = -1
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_HOMEWORK_DEEP_LINK
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_HOMEWORK)
                if (!taskKey.isNullOrBlank()) {
                    putExtra(MainActivity.EXTRA_OPEN_TASK_KEY, taskKey)
                }
                data = Uri.parse("zhixu://open/homework/$appWidgetId/$slotIndex/${Uri.encode(taskKey.orEmpty())}")
            }
            val code = (appWidgetId * 41 + slotIndex * 19 + taskKey.orEmpty().hashCode()) and 0x7FFFFFFF
            return PendingIntent.getActivity(
                context,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}

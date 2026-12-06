package com.zhixu.app.feature.schedule.widget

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
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.zhixu.app.MainActivity
import com.zhixu.app.R
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.ScheduleWidgetStateEntity
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CoursePalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamic visual status of each course occurrence rendered in the 2x3 desktop widget:
 * - [ONGOING]: Currently in session (`startMillis <= now < endMillis`) -> high-contrast active accent card.
 * - [UPCOMING_NEXT]: Nearest imminent upcoming course -> solid vivid `CoursePalette` card as visual focus.
 * - [UPCOMING_LATER]: Future course that is NOT the immediate next one -> soft tinted normal card with accent bar.
 * - [ENDED]: Already ended (`now >= endMillis`) -> muted low-saturation gray card.
 */
enum class WidgetCourseVisualStatus {
    ONGOING,
    UPCOMING_NEXT,
    UPCOMING_LATER,
    ENDED
}

/**
 * 2x3 Native Desktop Schedule App Widget ("知序课表"):
 * - Reads directly from [ScheduleOccurrenceResolver] (single source of truth; independent per-school time configs).
 * - Supports Current Teaching Week (`weekOffset = 0`) and Next Teaching Week (`weekOffset = 1`) switching,
 *   resetting selected day to Monday on week switch while preserving Mon-Sun daily switching inside the week.
 * - Per-widget Mutex serializes rapid consecutive switches so week/day state can never race or corrupt.
 * - Dynamic 4-tier visual hierarchy ([WidgetCourseVisualStatus]) recomputed from real start/end timestamps.
 * - Uses smooth native [android.widget.ViewFlipper] transitions, adapts cleanly to light/dark themes and resizing.
 */
class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                for (widgetId in appWidgetIds) {
                    updateSingleWidget(
                        context = context.applicationContext,
                        appWidgetManager = appWidgetManager,
                        appWidgetId = widgetId,
                        widgetAction = WidgetAction.KEEP
                    )
                }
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
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                updateSingleWidget(
                    context = context.applicationContext,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = appWidgetId,
                    widgetAction = WidgetAction.KEEP,
                    optionsOverride = newOptions
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                val dao = HomeworkDatabase.getInstance(context.applicationContext).dao()
                for (id in appWidgetIds) {
                    dao.deleteWidgetState(id)
                    widgetLocks.remove(id)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        when (action) {
            ACTION_PREV_DAY,
            ACTION_NEXT_DAY,
            ACTION_SELECT_DAY,
            ACTION_PREV_WEEK,
            ACTION_NEXT_WEEK,
            ACTION_TOGGLE_WEEK,
            ACTION_REFRESH -> {
                val appContext = context.applicationContext
                val appWidgetManager = AppWidgetManager.getInstance(appContext)
                val targetId = intent.getIntExtra(
                    EXTRA_APP_WIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                val selectedDay = intent.getIntExtra(EXTRA_DAY_OF_WEEK, -1)
                val pendingResult = goAsync()
                widgetScope.launch {
                    try {
                        if (action == ACTION_REFRESH || targetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
                            val ids = getActiveWidgetIds(appContext)
                            for (id in ids) {
                                updateSingleWidget(appContext, appWidgetManager, id, WidgetAction.KEEP)
                            }
                        } else {
                            val widgetAction = when (action) {
                                ACTION_PREV_DAY -> WidgetAction.PREV_DAY
                                ACTION_NEXT_DAY -> WidgetAction.NEXT_DAY
                                ACTION_PREV_WEEK -> WidgetAction.PREV_WEEK
                                ACTION_NEXT_WEEK -> WidgetAction.NEXT_WEEK
                                ACTION_TOGGLE_WEEK -> WidgetAction.TOGGLE_WEEK
                                ACTION_SELECT_DAY -> if (selectedDay in 1..7) {
                                    WidgetAction.SELECT_DAY(selectedDay)
                                } else {
                                    WidgetAction.KEEP
                                }
                                else -> WidgetAction.KEEP
                            }
                            updateSingleWidget(appContext, appWidgetManager, targetId, widgetAction)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            else -> super.onReceive(context, intent)
        }
    }

    private sealed interface WidgetAction {
        data object KEEP : WidgetAction
        data object PREV_DAY : WidgetAction
        data object NEXT_DAY : WidgetAction
        data object PREV_WEEK : WidgetAction
        data object NEXT_WEEK : WidgetAction
        data object TOGGLE_WEEK : WidgetAction
        data class SELECT_DAY(val dayOfWeek: Int) : WidgetAction
    }

    private data class SlotViewIds(
        val containerId: Int,
        val bgId: Int,
        val barId: Int,
        val titleId: Int,
        val metaId: Int
    )

    private data class PageViewIds(
        val slots: List<SlotViewIds>,
        val morePillId: Int,
        val emptyViewId: Int
    )

    companion object {
        const val ACTION_PREV_DAY = "com.zhixu.app.widget.ACTION_PREV_DAY"
        const val ACTION_NEXT_DAY = "com.zhixu.app.widget.ACTION_NEXT_DAY"
        const val ACTION_SELECT_DAY = "com.zhixu.app.widget.ACTION_SELECT_DAY"
        const val ACTION_PREV_WEEK = "com.zhixu.app.widget.ACTION_PREV_WEEK"
        const val ACTION_NEXT_WEEK = "com.zhixu.app.widget.ACTION_NEXT_WEEK"
        const val ACTION_TOGGLE_WEEK = "com.zhixu.app.widget.ACTION_TOGGLE_WEEK"
        const val ACTION_REFRESH = "com.zhixu.app.widget.ACTION_REFRESH"

        const val EXTRA_APP_WIDGET_ID = "extra_app_widget_id"
        const val EXTRA_DAY_OF_WEEK = "extra_day_of_week"

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val widgetLocks = ConcurrentHashMap<Int, Mutex>()

        private val DAY_STRIP_IDS = intArrayOf(
            R.id.widget_day_1,
            R.id.widget_day_2,
            R.id.widget_day_3,
            R.id.widget_day_4,
            R.id.widget_day_5,
            R.id.widget_day_6,
            R.id.widget_day_7
        )

        private val PAGE_A_IDS = PageViewIds(
            slots = listOf(
                SlotViewIds(R.id.page_a_slot_0, R.id.page_a_slot_0_bg, R.id.page_a_slot_0_bar, R.id.page_a_slot_0_title, R.id.page_a_slot_0_meta),
                SlotViewIds(R.id.page_a_slot_1, R.id.page_a_slot_1_bg, R.id.page_a_slot_1_bar, R.id.page_a_slot_1_title, R.id.page_a_slot_1_meta),
                SlotViewIds(R.id.page_a_slot_2, R.id.page_a_slot_2_bg, R.id.page_a_slot_2_bar, R.id.page_a_slot_2_title, R.id.page_a_slot_2_meta),
                SlotViewIds(R.id.page_a_slot_3, R.id.page_a_slot_3_bg, R.id.page_a_slot_3_bar, R.id.page_a_slot_3_title, R.id.page_a_slot_3_meta),
                SlotViewIds(R.id.page_a_slot_4, R.id.page_a_slot_4_bg, R.id.page_a_slot_4_bar, R.id.page_a_slot_4_title, R.id.page_a_slot_4_meta)
            ),
            morePillId = R.id.page_a_more,
            emptyViewId = R.id.page_a_empty
        )

        private val PAGE_B_IDS = PageViewIds(
            slots = listOf(
                SlotViewIds(R.id.page_b_slot_0, R.id.page_b_slot_0_bg, R.id.page_b_slot_0_bar, R.id.page_b_slot_0_title, R.id.page_b_slot_0_meta),
                SlotViewIds(R.id.page_b_slot_1, R.id.page_b_slot_1_bg, R.id.page_b_slot_1_bar, R.id.page_b_slot_1_title, R.id.page_b_slot_1_meta),
                SlotViewIds(R.id.page_b_slot_2, R.id.page_b_slot_2_bg, R.id.page_b_slot_2_bar, R.id.page_b_slot_2_title, R.id.page_b_slot_2_meta),
                SlotViewIds(R.id.page_b_slot_3, R.id.page_b_slot_3_bg, R.id.page_b_slot_3_bar, R.id.page_b_slot_3_title, R.id.page_b_slot_3_meta),
                SlotViewIds(R.id.page_b_slot_4, R.id.page_b_slot_4_bg, R.id.page_b_slot_4_bar, R.id.page_b_slot_4_title, R.id.page_b_slot_4_meta)
            ),
            morePillId = R.id.page_b_more,
            emptyViewId = R.id.page_b_empty
        )

        /**
         * Pure, timezone-safe 4-tier visual status classifier for a day's chronologically sorted
         * [occurrences] relative to [nowMillis]:
         * - `now >= endMillis` -> [WidgetCourseVisualStatus.ENDED]
         * - `startMillis <= now < endMillis` -> [WidgetCourseVisualStatus.ONGOING]
         * - Earliest future occurrence (`startMillis > now`) -> [WidgetCourseVisualStatus.UPCOMING_NEXT]
         *   (only highlighted as immediate solid focus when viewing today or if no course is ongoing;
         *   on future days/next week, the first future class gets subtle highlight only on today,
         *   keeping future days calm & scannable unless the day is today!)
         * - All other future occurrences -> [WidgetCourseVisualStatus.UPCOMING_LATER]
         */
        fun classifyCourseStatuses(
            occurrences: List<ResolvedCourseOccurrence>,
            nowMillis: Long
        ): Map<String, WidgetCourseVisualStatus> {
            if (occurrences.isEmpty()) return emptyMap()
            val result = LinkedHashMap<String, WidgetCourseVisualStatus>(occurrences.size)
            var nearestFutureKey: String? = null
            var nearestFutureStart = Long.MAX_VALUE

            for (occ in occurrences) {
                when {
                    nowMillis >= occ.endMillis -> {
                        result[occ.instanceKey] = WidgetCourseVisualStatus.ENDED
                    }
                    nowMillis >= occ.startMillis -> {
                        result[occ.instanceKey] = WidgetCourseVisualStatus.ONGOING
                    }
                    else -> {
                        result[occ.instanceKey] = WidgetCourseVisualStatus.UPCOMING_LATER
                        if (occ.startMillis < nearestFutureStart) {
                            nearestFutureStart = occ.startMillis
                            nearestFutureKey = occ.instanceKey
                        }
                    }
                }
            }
            if (nearestFutureKey != null) {
                // Highlight the nearest upcoming class (including simultaneous classes starting at the exact same minute)
                for (occ in occurrences) {
                    if (result[occ.instanceKey] == WidgetCourseVisualStatus.UPCOMING_LATER &&
                        occ.startMillis == nearestFutureStart
                    ) {
                        result[occ.instanceKey] = WidgetCourseVisualStatus.UPCOMING_NEXT
                    }
                }
            }
            return result
        }

        fun refreshAllWidgets(context: Context) {
            val appContext = context.applicationContext
            val ids = getActiveWidgetIds(appContext)
            if (ids.isEmpty()) return
            val manager = AppWidgetManager.getInstance(appContext)
            widgetScope.launch {
                for (id in ids) {
                    runCatching {
                        updateSingleWidget(appContext, manager, id, WidgetAction.KEEP)
                    }
                }
            }
        }

        fun getActiveWidgetIds(context: Context): IntArray {
            val manager = AppWidgetManager.getInstance(context.applicationContext)
            val component = ComponentName(context.applicationContext, ScheduleWidgetProvider::class.java)
            return manager.getAppWidgetIds(component)
        }

        private suspend fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            widgetAction: WidgetAction,
            optionsOverride: Bundle? = null
        ) {
            val mutex = widgetLocks.computeIfAbsent(appWidgetId) { Mutex() }
            mutex.withLock {
                val nowMillis = System.currentTimeMillis()
                val dao = HomeworkDatabase.getInstance(context).dao()
                val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(context, nowMillis)
                val currentWeekDays = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(nowMillis, weekOffset = 0)
                val todayInfo = currentWeekDays.firstOrNull { it.isToday }
                    ?: ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis)
                val currentMondayIso = ScheduleOccurrenceResolver.mondayIsoForMillis(nowMillis)

                val prevState = dao.getWidgetState(appWidgetId)
                val isNewWeek = prevState == null || prevState.anchoredWeekMondayIso != currentMondayIso
                val baseWeekOffset = if (isNewWeek) 0 else prevState.weekOffset.coerceIn(0, 1)
                val baseDay = if (isNewWeek) todayInfo.dayOfWeek else prevState.selectedDayOfWeek.coerceIn(1, 7)
                val prevPage = (prevState?.lastDirection ?: 0).coerceIn(0, 1)

                var targetWeekOffset = baseWeekOffset
                var targetDay = baseDay

                when (widgetAction) {
                    WidgetAction.KEEP -> Unit
                    WidgetAction.PREV_DAY -> targetDay = if (baseDay <= 1) 7 else baseDay - 1
                    WidgetAction.NEXT_DAY -> targetDay = if (baseDay >= 7) 1 else baseDay + 1
                    is WidgetAction.SELECT_DAY -> targetDay = widgetAction.dayOfWeek.coerceIn(1, 7)
                    WidgetAction.PREV_WEEK -> {
                        if (baseWeekOffset != 0) {
                            targetWeekOffset = 0
                            targetDay = 1 // Reset to Monday upon week transition
                        }
                    }
                    WidgetAction.NEXT_WEEK -> {
                        if (baseWeekOffset != 1) {
                            targetWeekOffset = 1
                            targetDay = 1 // Reset to Monday upon week transition
                        }
                    }
                    WidgetAction.TOGGLE_WEEK -> {
                        targetWeekOffset = if (baseWeekOffset == 0) 1 else 0
                        targetDay = 1 // Reset to Monday upon week transition
                    }
                }

                val didTransition = widgetAction != WidgetAction.KEEP &&
                    (targetWeekOffset != baseWeekOffset || targetDay != baseDay)
                val targetPage = if (didTransition) 1 - prevPage else prevPage

                dao.upsertWidgetState(
                    ScheduleWidgetStateEntity(
                        appWidgetId = appWidgetId,
                        selectedDayOfWeek = targetDay,
                        anchoredWeekMondayIso = currentMondayIso,
                        lastDirection = targetPage,
                        weekOffset = targetWeekOffset,
                        updatedAt = nowMillis
                    )
                )

                val displayedWeekDays = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(
                    nowMillis = nowMillis,
                    weekOffset = targetWeekOffset
                )
                val selectedDayInfo: CalendarDayInfo = displayedWeekDays.firstOrNull { it.dayOfWeek == targetDay }
                    ?: displayedWeekDays.first()
                val teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, selectedDayInfo)
                val occurrences = ScheduleOccurrenceResolver.resolveOccurrencesForDay(
                    snapshot = snapshot,
                    day = selectedDayInfo,
                    teachingWeek = teachingWeek
                )
                val statusMap = classifyCourseStatuses(occurrences, nowMillis)

                val options = optionsOverride ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                val minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 180)
                    .takeIf { it > 0 } ?: 180
                val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES

                val views = RemoteViews(context.packageName, R.layout.widget_schedule_2x3)

                // Header: Teaching week + Current/Next badge + Week date range
                val weekLabel = if (targetWeekOffset == 0) "第${teachingWeek}周 · 本周" else "第${teachingWeek}周 · 下周"
                views.setTextViewText(R.id.widget_week_subtitle, weekLabel)
                val firstDay = displayedWeekDays.first()
                val lastDay = displayedWeekDays.last()
                val rangeText = String.format(
                    Locale.US,
                    "%d/%d-%d/%d · %s",
                    firstDay.month,
                    firstDay.dayOfMonth,
                    lastDay.month,
                    lastDay.dayOfMonth,
                    if (selectedDayInfo.isToday) "今天" else selectedDayInfo.weekdayShort
                )
                views.setTextViewText(R.id.widget_date_title, rangeText)

                val openScheduleIntent = createOpenSchedulePendingIntent(context, appWidgetId, null)
                views.setOnClickPendingIntent(R.id.widget_header_title_group, openScheduleIntent)

                // Week switch arrows: ‹ returns to current week, › enters next week
                val primaryText = ContextCompat.getColor(context, R.color.widget_text_primary)
                val secondaryText = ContextCompat.getColor(context, R.color.widget_text_secondary)
                val mutedArrow = ColorUtils.setAlphaComponent(secondaryText, 95)

                views.setTextColor(R.id.widget_btn_prev, if (targetWeekOffset == 1) primaryText else mutedArrow)
                views.setTextColor(R.id.widget_btn_next, if (targetWeekOffset == 0) primaryText else mutedArrow)

                views.setOnClickPendingIntent(
                    R.id.widget_btn_prev,
                    createActionPendingIntent(context, appWidgetId, ACTION_PREV_WEEK, -1)
                )
                views.setOnClickPendingIntent(
                    R.id.widget_btn_next,
                    createActionPendingIntent(context, appWidgetId, ACTION_NEXT_WEEK, -1)
                )

                // 7-day selector strip (Mon-Sun)
                val selectedTextColor = ContextCompat.getColor(context, R.color.widget_day_selected_text)
                val accentColor = ContextCompat.getColor(context, R.color.widget_accent)

                for (dayIndex in 1..7) {
                    val viewId = DAY_STRIP_IDS[dayIndex - 1]
                    val isSelected = dayIndex == targetDay
                    val isToday = targetWeekOffset == 0 && dayIndex == todayInfo.dayOfWeek
                    when {
                        isSelected -> {
                            views.setInt(viewId, "setBackgroundResource", R.drawable.widget_day_selected_bg)
                            views.setTextColor(viewId, selectedTextColor)
                        }
                        isToday -> {
                            views.setInt(viewId, "setBackgroundResource", R.drawable.widget_day_today_bg)
                            views.setTextColor(viewId, accentColor)
                        }
                        else -> {
                            views.setInt(viewId, "setBackgroundResource", 0)
                            views.setTextColor(viewId, secondaryText)
                        }
                    }
                    views.setOnClickPendingIntent(
                        viewId,
                        createActionPendingIntent(context, appWidgetId, ACTION_SELECT_DAY, dayIndex)
                    )
                }

                // Populate target ViewFlipper page
                val pageIds = if (targetPage == 0) PAGE_A_IDS else PAGE_B_IDS
                bindCoursePage(
                    context = context,
                    views = views,
                    pageIds = pageIds,
                    appWidgetId = appWidgetId,
                    occurrences = occurrences,
                    statusMap = statusMap,
                    minHeightDp = minHeightDp,
                    isDark = isDark,
                    openScheduleIntent = openScheduleIntent
                )
                views.setDisplayedChild(R.id.widget_view_flipper, targetPage)

                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }

        private fun bindCoursePage(
            context: Context,
            views: RemoteViews,
            pageIds: PageViewIds,
            appWidgetId: Int,
            occurrences: List<ResolvedCourseOccurrence>,
            statusMap: Map<String, WidgetCourseVisualStatus>,
            minHeightDp: Int,
            isDark: Boolean,
            openScheduleIntent: PendingIntent
        ) {
            if (occurrences.isEmpty()) {
                pageIds.slots.forEach { slot ->
                    views.setViewVisibility(slot.containerId, View.GONE)
                }
                views.setViewVisibility(pageIds.morePillId, View.GONE)
                views.setViewVisibility(pageIds.emptyViewId, View.VISIBLE)
                views.setOnClickPendingIntent(pageIds.emptyViewId, openScheduleIntent)
                return
            }

            views.setViewVisibility(pageIds.emptyViewId, View.GONE)

            val maxNoOverflow = when {
                minHeightDp < 155 -> 2
                minHeightDp < 225 -> 3
                minHeightDp < 285 -> 4
                else -> 5
            }
            val visibleCount: Int
            val remainingCount: Int
            if (occurrences.size <= maxNoOverflow) {
                visibleCount = occurrences.size
                remainingCount = 0
            } else {
                val withMorePillCapacity = when {
                    minHeightDp < 155 -> 1
                    minHeightDp < 190 -> 2
                    minHeightDp < 255 -> 3
                    else -> 4
                }.coerceAtMost(pageIds.slots.size)
                visibleCount = withMorePillCapacity
                remainingCount = (occurrences.size - visibleCount).coerceAtLeast(1)
            }

            val surfaceColor = ContextCompat.getColor(context, R.color.widget_surface)
            val textPrimary = ContextCompat.getColor(context, R.color.widget_text_primary)
            val textSecondary = ContextCompat.getColor(context, R.color.widget_text_secondary)
            val endedBg = ContextCompat.getColor(context, R.color.widget_course_ended_bg)
            val endedBar = ContextCompat.getColor(context, R.color.widget_course_ended_bar)
            val endedTitle = ContextCompat.getColor(context, R.color.widget_course_ended_title)
            val endedMeta = ContextCompat.getColor(context, R.color.widget_course_ended_meta)

            for (i in pageIds.slots.indices) {
                val slot = pageIds.slots[i]
                if (i < visibleCount) {
                    val occ = occurrences[i]
                    val style = CoursePalette.styleForHex(occ.colorHex, isDark)
                        ?: CoursePalette.styleFor(occ.course.colorIndex, isDark)
                    val status = statusMap[occ.instanceKey] ?: WidgetCourseVisualStatus.UPCOMING_LATER
                    val fillArgb = style.solidFill.toArgb()
                    val accentArgb = style.accent.toArgb()

                    val bgArgb: Int
                    val barArgb: Int
                    val titleArgb: Int
                    val metaArgb: Int
                    val statusTag: String?

                    when (status) {
                        WidgetCourseVisualStatus.ONGOING -> {
                            // Active ongoing class: deep accent solid card + high-contrast white bar & tag
                            bgArgb = accentArgb
                            barArgb = 0xFFFFFFFF.toInt()
                            titleArgb = style.solidTitle.toArgb()
                            metaArgb = style.solidSubtitle.toArgb()
                            statusTag = "进行中"
                        }
                        WidgetCourseVisualStatus.UPCOMING_NEXT -> {
                            // Immediate upcoming class: vivid solid CoursePalette card as primary visual focus
                            bgArgb = fillArgb
                            barArgb = 0xE6FFFFFF.toInt()
                            titleArgb = style.solidTitle.toArgb()
                            metaArgb = style.solidSubtitle.toArgb()
                            statusTag = "即将开始"
                        }
                        WidgetCourseVisualStatus.UPCOMING_LATER -> {
                            // Later future class: calm soft tinted card (NOT heavy solid highlight) + course accent bar
                            bgArgb = ColorUtils.blendARGB(surfaceColor, fillArgb, if (isDark) 0.22f else 0.13f)
                            barArgb = accentArgb
                            titleArgb = textPrimary
                            metaArgb = textSecondary
                            statusTag = null
                        }
                        WidgetCourseVisualStatus.ENDED -> {
                            // Ended class: low-saturation gray card with reduced visual weight
                            bgArgb = endedBg
                            barArgb = endedBar
                            titleArgb = endedTitle
                            metaArgb = endedMeta
                            statusTag = "已结束"
                        }
                    }

                    views.setViewVisibility(slot.containerId, View.VISIBLE)
                    views.setInt(slot.bgId, "setColorFilter", bgArgb)
                    views.setInt(slot.barId, "setColorFilter", barArgb)
                    views.setTextViewText(slot.titleId, occ.course.title)
                    views.setTextColor(slot.titleId, titleArgb)

                    val loc = occ.course.location.trim()
                    val metaParts = buildList {
                        if (statusTag != null) add(statusTag)
                        add(occ.formattedStartTime)
                        if (loc.isNotEmpty()) add(loc)
                    }
                    views.setTextViewText(slot.metaId, metaParts.joinToString(" · "))
                    views.setTextColor(slot.metaId, metaArgb)

                    views.setOnClickPendingIntent(
                        slot.containerId,
                        createOpenSchedulePendingIntent(context, appWidgetId, occ.course.id, i)
                    )
                } else {
                    views.setViewVisibility(slot.containerId, View.GONE)
                }
            }

            if (remainingCount > 0) {
                views.setViewVisibility(pageIds.morePillId, View.VISIBLE)
                views.setTextViewText(pageIds.morePillId, "还有 $remainingCount 节课程")
                views.setOnClickPendingIntent(pageIds.morePillId, openScheduleIntent)
            } else {
                views.setViewVisibility(pageIds.morePillId, View.GONE)
            }
        }

        private fun createActionPendingIntent(
            context: Context,
            appWidgetId: Int,
            action: String,
            dayOfWeek: Int
        ): PendingIntent {
            val intent = Intent(context, ScheduleWidgetProvider::class.java).apply {
                this.action = action
                putExtra(EXTRA_APP_WIDGET_ID, appWidgetId)
                if (dayOfWeek in 1..7) {
                    putExtra(EXTRA_DAY_OF_WEEK, dayOfWeek)
                }
                data = Uri.parse("zhixu://widget/$appWidgetId/$action/$dayOfWeek")
            }
            val code = (appWidgetId * 31 + action.hashCode() * 17 + dayOfWeek) and 0x7FFFFFFF
            return PendingIntent.getBroadcast(
                context,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createOpenSchedulePendingIntent(
            context: Context,
            appWidgetId: Int,
            courseId: String?,
            slotIndex: Int = -1
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_SCHEDULE_DEEP_LINK
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_SCHEDULE)
                if (!courseId.isNullOrBlank()) {
                    putExtra(MainActivity.EXTRA_OPEN_COURSE_ID, courseId)
                }
                data = Uri.parse("zhixu://open/schedule/$appWidgetId/$slotIndex/${courseId.orEmpty()}")
            }
            val code = (appWidgetId * 37 + slotIndex * 13 + courseId.orEmpty().hashCode()) and 0x7FFFFFFF
            return PendingIntent.getActivity(
                context,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}

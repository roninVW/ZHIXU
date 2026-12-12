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
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.schedule.ActiveScheduleSnapshot
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.data.schedule.background.CourseBackgroundCropParams
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundImageStore
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CoursePalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Dynamic visual status of each course occurrence rendered in the 2x3 desktop widget:
 * - [ONGOING]: Currently in session (`startMillis <= now < endMillis`) -> high-contrast active accent card.
 * - [UPCOMING_NEXT]: Today's single nearest imminent unstarted course (strictly `now < startMillis`,
 *   on today's local date, within [ScheduleWidgetProvider.UPCOMING_IMMINENT_WINDOW_MS]) -> solid vivid focus card.
 * - [UPCOMING_LATER]: All other future courses (later today beyond imminent window, or future days/weeks)
 *   -> calm soft tinted card with accent bar.
 * - [ENDED]: Already ended (`now >= endMillis`) -> muted low-saturation gray card.
 */
enum class WidgetCourseVisualStatus {
    ONGOING,
    UPCOMING_NEXT,
    UPCOMING_LATER,
    ENDED
}

data class WidgetBaseSelection(
    val weekOffset: Int,
    val dayOfWeek: Int,
    val didAutoRollover: Boolean
)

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
                    force = true,
                    target = WidgetRefreshTarget.SCHEDULE_ONLY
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
                val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(appContext, nowMillis)
                updateSingleWidget(
                    context = appContext,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = appWidgetId,
                    widgetAction = WidgetAction.KEEP,
                    nowMillis = nowMillis,
                    preloadedSnapshot = snapshot,
                    optionsOverride = newOptions
                )
                ScheduleWidgetRefreshCoordinator.onWidgetRendered(appContext, snapshot, nowMillis)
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
                if (oldWidgetIds != null && newWidgetIds != null) {
                    val dao = HomeworkDatabase.getInstance(appContext).dao()
                    val count = minOf(oldWidgetIds.size, newWidgetIds.size)
                    for (i in 0 until count) {
                        val oldId = oldWidgetIds[i]
                        val newId = newWidgetIds[i]
                        if (oldId != newId) {
                            val existing = dao.getWidgetState(oldId)
                            if (existing != null) {
                                dao.upsertWidgetState(existing.copy(appWidgetId = newId))
                                dao.deleteWidgetState(oldId)
                            }
                            widgetLocks.remove(oldId)
                            lastRenderFingerprints.remove(oldId)
                        }
                    }
                }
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

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                val dao = HomeworkDatabase.getInstance(appContext).dao()
                for (id in appWidgetIds) {
                    dao.deleteWidgetState(id)
                    widgetLocks.remove(id)
                    lastRenderFingerprints.remove(id)
                }
                ScheduleWidgetRefreshCoordinator.onWidgetSetChanged(appContext)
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
            ACTION_REFRESH,
            ACTION_TIMELINE_TICK -> {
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
                        if (action == ACTION_REFRESH ||
                            action == ACTION_TIMELINE_TICK ||
                            targetId == AppWidgetManager.INVALID_APPWIDGET_ID
                        ) {
                            val reason = if (action == ACTION_TIMELINE_TICK) {
                                WidgetRefreshReason.TIMELINE_TICK
                            } else {
                                WidgetRefreshReason.MANUAL_REFRESH
                            }
                            ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                                context = appContext,
                                reason = reason,
                                force = true
                            )
                        } else {
                            ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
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
                            val nowMillis = System.currentTimeMillis()
                            val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(appContext, nowMillis)
                            updateSingleWidget(
                                context = appContext,
                                appWidgetManager = appWidgetManager,
                                appWidgetId = targetId,
                                widgetAction = widgetAction,
                                nowMillis = nowMillis,
                                preloadedSnapshot = snapshot
                            )
                            ScheduleWidgetRefreshCoordinator.onWidgetRendered(appContext, snapshot, nowMillis)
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
        val photoBgId: Int,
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
        const val ACTION_TIMELINE_TICK = "com.zhixu.app.widget.ACTION_TIMELINE_TICK"

        /**
         * Lead window before class start during which today's single nearest unstarted course is
         * highlighted as [WidgetCourseVisualStatus.UPCOMING_NEXT] ("即将开始").
         */
        const val UPCOMING_IMMINENT_WINDOW_MS: Long = 60L * 60_000L

        const val EXTRA_APP_WIDGET_ID = "extra_app_widget_id"
        const val EXTRA_DAY_OF_WEEK = "extra_day_of_week"
        const val DEFAULT_WIDGET_WIDTH_DP: Int = 164
        const val DEFAULT_SLOT_HEIGHT_DP: Int = 40
        val ALL_WEEK_DAYS: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val widgetLocks = ConcurrentHashMap<Int, Mutex>()
        private val lastRenderFingerprints = ConcurrentHashMap<Int, String>()

        fun clearRenderFingerprints() {
            lastRenderFingerprints.clear()
        }

        /** Resolves actual physical widget width (dp) for the current screen orientation. */
        fun resolveEffectiveWidthDp(
            minWidthDp: Int,
            maxWidthDp: Int,
            isLandscape: Boolean
        ): Int {
            val raw = if (isLandscape && maxWidthDp > 0) maxWidthDp else minWidthDp
            return raw.takeIf { it > 0 } ?: DEFAULT_WIDGET_WIDTH_DP
        }

        /** Resolves actual physical widget height (dp) for the current screen orientation. */
        fun resolveEffectiveHeightDp(
            minHeightDp: Int,
            maxHeightDp: Int,
            isLandscape: Boolean
        ): Int {
            val raw = if (isLandscape) {
                minHeightDp.takeIf { it > 0 } ?: maxHeightDp
            } else {
                minHeightDp.takeIf { it > 0 } ?: maxHeightDp
            }
            return raw.takeIf { it > 0 } ?: 180
        }

        /**
         * Determines visible days of week (1=Mon .. 7=Sun) for the currently displayed week:
         * - When [hideEmptyWeekend] is false: always returns all 7 days.
         * - When [hideEmptyWeekend] is true: always keeps Mon–Fri (`1..5`), keeps Sat (`6`) iff
         *   [saturdayHasCourses], and keeps Sun (`7`) iff [sundayHasCourses].
         */
        fun resolveVisibleDaysOfWeek(
            hideEmptyWeekend: Boolean,
            saturdayHasCourses: Boolean,
            sundayHasCourses: Boolean
        ): List<Int> {
            if (!hideEmptyWeekend) return ALL_WEEK_DAYS
            return buildList(7) {
                add(1); add(2); add(3); add(4); add(5)
                if (saturdayHasCourses) add(6)
                if (sundayHasCourses) add(7)
            }
        }

        /** Snaps a requested day cleanly into [visibleDays] so hidden weekend tabs are never selected. */
        fun resolveEffectiveSelectedDay(
            requestedDay: Int,
            visibleDays: List<Int>
        ): Int {
            val safe = if (visibleDays.isEmpty()) ALL_WEEK_DAYS else visibleDays
            if (requestedDay in safe) return requestedDay
            return safe.lastOrNull { it < requestedDay } ?: safe.first()
        }

        /** Steps forward/backward strictly within [visibleDays] (wrapping cleanly at ends). */
        fun stepVisibleDay(
            currentDay: Int,
            visibleDays: List<Int>,
            delta: Int
        ): Int {
            val safe = if (visibleDays.isEmpty()) ALL_WEEK_DAYS else visibleDays
            val idx = safe.indexOf(currentDay)
            if (idx < 0) return resolveEffectiveSelectedDay(currentDay, safe)
            val nextIdx = ((idx + delta) % safe.size + safe.size) % safe.size
            return safe[nextIdx]
        }

        /** Computes the actual course slot width/height aspect ratio for a widget of [minWidthDp]. */
        fun estimateSlotAspectRatioForWidthDp(minWidthDp: Int): Float {
            val contentWidthDp = (minWidthDp - 20).coerceIn(110, 460).toFloat()
            return (contentWidthDp / DEFAULT_SLOT_HEIGHT_DP.toFloat()).coerceIn(2.2f, 7.5f)
        }

        /** Computes compact, aspect-exact Bitmap pixel dimensions for a course slot on a widget of [minWidthDp]. */
        fun computeSlotBitmapSize(minWidthDp: Int): Pair<Int, Int> {
            val aspect = estimateSlotAspectRatioForWidthDp(minWidthDp)
            val contentWidthDp = (minWidthDp - 20).coerceIn(110, 460).toFloat()
            val targetW = (contentWidthDp * 2.4f).roundToInt().coerceIn(260, 640)
            val targetH = (targetW / aspect).roundToInt().coerceIn(72, 168)
            return targetW to targetH
        }

        /** Queries the real placed desktop schedule widget's slot aspect ratio for 1:1 crop preview. */
        fun estimateActiveSlotAspectRatio(context: Context): Float {
            return runCatching {
                val appContext = context.applicationContext
                val ids = getActiveWidgetIds(appContext)
                if (ids.isEmpty()) return@runCatching CourseBackgroundCropParams.DEFAULT_WIDGET_ASPECT_RATIO
                val manager = AppWidgetManager.getInstance(appContext)
                val opts = manager.getAppWidgetOptions(ids.first())
                val isLand = appContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val effW = resolveEffectiveWidthDp(
                    minWidthDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
                    maxWidthDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0),
                    isLandscape = isLand
                )
                estimateSlotAspectRatioForWidthDp(effW)
            }.getOrDefault(CourseBackgroundCropParams.DEFAULT_WIDGET_ASPECT_RATIO)
        }

        /**
         * Formats the streamlined second line of a desktop widget course card:
         * - Omits the redundant "已结束" status tag so ended courses stay uncluttered and leave
         *   right-side breathing room for custom backgrounds.
         * - Guarantees zero leading dot/bullet decoration (`·`, `•`, etc.) at the start of line 2.
         * - Preserves active status tags ("进行中" / "即将开始"), start time, and location cleanly.
         */
        fun formatCourseMetaLine(
            status: WidgetCourseVisualStatus,
            formattedStartTime: String,
            location: String
        ): String {
            val statusTag: String? = when (status) {
                WidgetCourseVisualStatus.ONGOING -> "进行中"
                WidgetCourseVisualStatus.UPCOMING_NEXT -> "即将开始"
                WidgetCourseVisualStatus.UPCOMING_LATER -> null
                WidgetCourseVisualStatus.ENDED -> null
            }
            fun cleanSegment(raw: String): String =
                raw.trim().trimStart('·', '•', '・', '●', '◦', '.', ' ').trim()

            val parts = buildList {
                statusTag?.let { add(it) }
                val timePart = cleanSegment(formattedStartTime)
                if (timePart.isNotEmpty()) add(timePart)
                val locPart = cleanSegment(location)
                if (locPart.isNotEmpty()) add(locPart)
            }
            return parts.joinToString(" · ")
        }

        /**
         * Pure render-fingerprint builder encoding every visible field of a schedule widget instance
         * (date, teaching week, theme, width/height capacity, course details, independent widget
         * background crop signature, and dynamically computed 4-tier course visual statuses) so
         * background sweeps skip RemoteViews IPC when nothing changed.
         */
        fun computeRenderFingerprint(
            appWidgetId: Int,
            targetWeekOffset: Int,
            targetDay: Int,
            teachingWeek: Int,
            todayIso: String,
            selectedDayIso: String,
            occurrences: List<ResolvedCourseOccurrence>,
            statusMap: Map<String, WidgetCourseVisualStatus>,
            minHeightDp: Int,
            isDark: Boolean,
            targetPage: Int,
            courseBackgrounds: Map<String, CourseBlockBackground> = emptyMap(),
            subjectCategories: Map<String, String> = emptyMap(),
            minWidthDp: Int = DEFAULT_WIDGET_WIDTH_DP,
            visibleDays: List<Int> = ALL_WEEK_DAYS,
            textScrimMode: WidgetTextScrimMode = WidgetTextScrimMode.GRADIENT_ALPHA,
            progressiveBlurWidth: Float = ScheduleWidgetSettings.DEFAULT_PROGRESSIVE_BLUR_WIDTH
        ): String {
            val blurWidthKey = if (textScrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR) {
                (ScheduleWidgetSettings.clampProgressiveBlurWidth(progressiveBlurWidth) * 100f).roundToInt()
            } else {
                0
            }
            val sb = StringBuilder(256)
            sb.append(appWidgetId).append('|')
                .append(targetWeekOffset).append('|')
                .append(targetDay).append('|')
                .append(teachingWeek).append('|')
                .append(todayIso).append('|')
                .append(selectedDayIso).append('|')
                .append(minWidthDp).append('x').append(minHeightDp).append('|')
                .append(if (isDark) 'D' else 'L').append('|')
                .append(targetPage).append('|')
                .append(visibleDays.joinToString("")).append('|')
                .append(textScrimMode.wire).append(':').append(blurWidthKey).append('|')
                .append(occurrences.size)
            for (occ in occurrences) {
                val status = statusMap[occ.instanceKey] ?: WidgetCourseVisualStatus.UPCOMING_LATER
                val syncedBg = CourseBackgroundIdentity.resolveForWidget(occ.course, courseBackgrounds, subjectCategories)
                sb.append(';')
                    .append(occ.instanceKey).append(',')
                    .append(status.ordinal).append(',')
                    .append(occ.course.title).append(',')
                    .append(occ.course.location).append(',')
                    .append(occ.formattedStartTime).append(',')
                    .append(occ.colorHex.ifBlank { occ.course.colorIndex.toString() })
                if (syncedBg != null) {
                    // include synced background + independent widget crop signature so updates always refresh
                    sb.append(',')
                    sb.append(syncedBg.mode.wire).append(':')
                        .append(syncedBg.colorHex.orEmpty()).append(':')
                        .append(syncedBg.imageFileName.orEmpty()).append(':')
                        .append(syncedBg.widgetCropParams?.cacheKey.orEmpty()).append(':')
                        .append(syncedBg.updatedAt)
                }
            }
            return sb.toString()
        }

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
                SlotViewIds(R.id.page_a_slot_0, R.id.page_a_slot_0_bg, R.id.page_a_slot_0_photo_bg, R.id.page_a_slot_0_bar, R.id.page_a_slot_0_title, R.id.page_a_slot_0_meta),
                SlotViewIds(R.id.page_a_slot_1, R.id.page_a_slot_1_bg, R.id.page_a_slot_1_photo_bg, R.id.page_a_slot_1_bar, R.id.page_a_slot_1_title, R.id.page_a_slot_1_meta),
                SlotViewIds(R.id.page_a_slot_2, R.id.page_a_slot_2_bg, R.id.page_a_slot_2_photo_bg, R.id.page_a_slot_2_bar, R.id.page_a_slot_2_title, R.id.page_a_slot_2_meta),
                SlotViewIds(R.id.page_a_slot_3, R.id.page_a_slot_3_bg, R.id.page_a_slot_3_photo_bg, R.id.page_a_slot_3_bar, R.id.page_a_slot_3_title, R.id.page_a_slot_3_meta),
                SlotViewIds(R.id.page_a_slot_4, R.id.page_a_slot_4_bg, R.id.page_a_slot_4_photo_bg, R.id.page_a_slot_4_bar, R.id.page_a_slot_4_title, R.id.page_a_slot_4_meta)
            ),
            morePillId = R.id.page_a_more,
            emptyViewId = R.id.page_a_empty
        )

        private val PAGE_B_IDS = PageViewIds(
            slots = listOf(
                SlotViewIds(R.id.page_b_slot_0, R.id.page_b_slot_0_bg, R.id.page_b_slot_0_photo_bg, R.id.page_b_slot_0_bar, R.id.page_b_slot_0_title, R.id.page_b_slot_0_meta),
                SlotViewIds(R.id.page_b_slot_1, R.id.page_b_slot_1_bg, R.id.page_b_slot_1_photo_bg, R.id.page_b_slot_1_bar, R.id.page_b_slot_1_title, R.id.page_b_slot_1_meta),
                SlotViewIds(R.id.page_b_slot_2, R.id.page_b_slot_2_bg, R.id.page_b_slot_2_photo_bg, R.id.page_b_slot_2_bar, R.id.page_b_slot_2_title, R.id.page_b_slot_2_meta),
                SlotViewIds(R.id.page_b_slot_3, R.id.page_b_slot_3_bg, R.id.page_b_slot_3_photo_bg, R.id.page_b_slot_3_bar, R.id.page_b_slot_3_title, R.id.page_b_slot_3_meta),
                SlotViewIds(R.id.page_b_slot_4, R.id.page_b_slot_4_bg, R.id.page_b_slot_4_photo_bg, R.id.page_b_slot_4_bar, R.id.page_b_slot_4_title, R.id.page_b_slot_4_meta)
            ),
            morePillId = R.id.page_b_more,
            emptyViewId = R.id.page_b_empty
        )

        /**
         * Pure, timezone-safe 4-tier visual status classifier for a day's chronologically sorted
         * [occurrences] relative to [nowMillis]:
         * - `now >= endMillis` -> [WidgetCourseVisualStatus.ENDED]
         * - `startMillis <= now < endMillis` -> [WidgetCourseVisualStatus.ONGOING]
         * - Strictly ONE nearest unstarted course on **today's local date** whose start time is
         *   within `(nowMillis, nowMillis + imminentWindowMs]` -> [WidgetCourseVisualStatus.UPCOMING_NEXT]
         * - All other future occurrences (later today beyond the imminent window, or any future day /
         *   next week) -> [WidgetCourseVisualStatus.UPCOMING_LATER]
         */
        fun classifyCourseStatuses(
            occurrences: List<ResolvedCourseOccurrence>,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault(),
            imminentWindowMs: Long = UPCOMING_IMMINENT_WINDOW_MS
        ): Map<String, WidgetCourseVisualStatus> {
            if (occurrences.isEmpty()) return emptyMap()
            val todayIso = ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone).isoDate
            val result = LinkedHashMap<String, WidgetCourseVisualStatus>(occurrences.size)
            var nearestTodayUpcoming: ResolvedCourseOccurrence? = null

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
                        val millisUntilStart = occ.startMillis - nowMillis
                        if (!occ.isAllDay &&
                            occ.day.isoDate == todayIso &&
                            millisUntilStart in 1L..imminentWindowMs
                        ) {
                            val currentBest = nearestTodayUpcoming
                            if (currentBest == null ||
                                occ.startMillis < currentBest.startMillis ||
                                (occ.startMillis == currentBest.startMillis && occ.endMillis < currentBest.endMillis) ||
                                (occ.startMillis == currentBest.startMillis && occ.endMillis == currentBest.endMillis && occ.instanceKey < currentBest.instanceKey)
                            ) {
                                nearestTodayUpcoming = occ
                            }
                        }
                    }
                }
            }
            if (nearestTodayUpcoming != null) {
                result[nearestTodayUpcoming.instanceKey] = WidgetCourseVisualStatus.UPCOMING_NEXT
            }
            return result
        }

        /**
         * Pure widget selection resolver: preserves the user's manual day/week selection within the
         * same local calendar day, and automatically rolls back to Current Week + Today whenever
         * either the calendar day or the calendar week has advanced.
         */
        fun resolveBaseSelection(
            prevState: ScheduleWidgetStateEntity?,
            currentMondayIso: String,
            todayInfo: CalendarDayInfo,
            nowMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault()
        ): WidgetBaseSelection {
            if (prevState == null) {
                return WidgetBaseSelection(
                    weekOffset = 0,
                    dayOfWeek = todayInfo.dayOfWeek,
                    didAutoRollover = false
                )
            }
            val isNewWeek = prevState.anchoredWeekMondayIso != currentMondayIso
            val prevDayIso = if (prevState.updatedAt > 0L) {
                ScheduleOccurrenceResolver.dayInfoForMillis(prevState.updatedAt, nowMillis, timeZone).isoDate
            } else {
                ""
            }
            val isNewCalendarDay = prevDayIso != todayInfo.isoDate
            return if (isNewWeek || isNewCalendarDay) {
                WidgetBaseSelection(
                    weekOffset = 0,
                    dayOfWeek = todayInfo.dayOfWeek,
                    didAutoRollover = true
                )
            } else {
                WidgetBaseSelection(
                    weekOffset = prevState.weekOffset.coerceIn(0, 1),
                    dayOfWeek = prevState.selectedDayOfWeek.coerceIn(1, 7),
                    didAutoRollover = false
                )
            }
        }

        fun refreshAllWidgets(context: Context) {
            ScheduleWidgetRefreshCoordinator.requestRefreshAsync(
                context = context.applicationContext,
                reason = WidgetRefreshReason.DATA_CHANGED,
                force = true,
                target = WidgetRefreshTarget.SCHEDULE_ONLY
            )
        }

        suspend fun refreshAllWidgetsSuspend(
            context: Context,
            force: Boolean = true,
            reason: WidgetRefreshReason = WidgetRefreshReason.DATA_CHANGED
        ) {
            ScheduleWidgetRefreshCoordinator.requestRefreshSuspend(
                context = context.applicationContext,
                reason = reason,
                force = force
            )
        }

        internal suspend fun performCoordinatedRefresh(
            context: Context,
            appWidgetIds: IntArray,
            nowMillis: Long,
            @Suppress("UNUSED_PARAMETER") reason: WidgetRefreshReason,
            allowSkipIfUnchanged: Boolean = false
        ): Long {
            if (appWidgetIds.isEmpty()) return 0L
            val appContext = context.applicationContext
            val timeZone = TimeZone.getDefault()
            val manager = AppWidgetManager.getInstance(appContext)
            val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(appContext, nowMillis)
            for (id in appWidgetIds) {
                runCatching {
                    updateSingleWidget(
                        context = appContext,
                        appWidgetManager = manager,
                        appWidgetId = id,
                        widgetAction = WidgetAction.KEEP,
                        nowMillis = nowMillis,
                        preloadedSnapshot = snapshot,
                        allowSkipIfUnchanged = allowSkipIfUnchanged
                    )
                }
            }
            return ScheduleWidgetRefreshCoordinator.computeScheduleNextBoundaryMillis(
                snapshot = snapshot,
                nowMillis = nowMillis,
                timeZone = timeZone
            )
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
            nowMillis: Long = System.currentTimeMillis(),
            preloadedSnapshot: ActiveScheduleSnapshot? = null,
            optionsOverride: Bundle? = null,
            allowSkipIfUnchanged: Boolean = false
        ) {
            val mutex = widgetLocks.computeIfAbsent(appWidgetId) { Mutex() }
            mutex.withLock {
                val timeZone = TimeZone.getDefault()
                val dao = HomeworkDatabase.getInstance(context).dao()
                val snapshot = preloadedSnapshot ?: ScheduleOccurrenceResolver.loadActiveSnapshot(context, nowMillis)
                val currentWeekDays = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(nowMillis, weekOffset = 0, timeZone = timeZone)
                val todayInfo = currentWeekDays.firstOrNull { it.isToday }
                    ?: ScheduleOccurrenceResolver.dayInfoForMillis(nowMillis, nowMillis, timeZone)
                val currentMondayIso = ScheduleOccurrenceResolver.mondayIsoForMillis(nowMillis, timeZone)

                val prevState = dao.getWidgetState(appWidgetId)
                val baseSelection = resolveBaseSelection(
                    prevState = prevState,
                    currentMondayIso = currentMondayIso,
                    todayInfo = todayInfo,
                    nowMillis = nowMillis,
                    timeZone = timeZone
                )
                val baseWeekOffset = baseSelection.weekOffset
                val baseDay = baseSelection.dayOfWeek
                val prevPage = (prevState?.lastDirection ?: 0).coerceIn(0, 1)

                val hideEmptyWeekend = ScheduleWidgetSettings.isHideEmptyWeekendEnabled(context)
                val textScrimMode = ScheduleWidgetSettings.getTextScrimMode(context)
                val progressiveBlurWidth = ScheduleWidgetSettings.getProgressiveBlurWidth(context)

                var targetWeekOffset = baseWeekOffset
                when (widgetAction) {
                    WidgetAction.PREV_WEEK -> if (baseWeekOffset != 0) targetWeekOffset = 0
                    WidgetAction.NEXT_WEEK -> if (baseWeekOffset != 1) targetWeekOffset = 1
                    WidgetAction.TOGGLE_WEEK -> targetWeekOffset = if (baseWeekOffset == 0) 1 else 0
                    else -> Unit
                }

                // Resolve displayed week days & compute visible weekend days strictly for targetWeekOffset
                val displayedWeekDays = ScheduleOccurrenceResolver.resolveWeekDaysForMillis(
                    nowMillis = nowMillis,
                    weekOffset = targetWeekOffset,
                    timeZone = timeZone
                )
                val visibleDays: List<Int> = if (hideEmptyWeekend) {
                    val satDay = displayedWeekDays.firstOrNull { it.dayOfWeek == 6 }
                    val sunDay = displayedWeekDays.firstOrNull { it.dayOfWeek == 7 }
                    val satHasCourses = satDay != null && ScheduleOccurrenceResolver.resolveOccurrencesForDay(
                        snapshot = snapshot,
                        day = satDay,
                        teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, satDay),
                        timeZone = timeZone
                    ).isNotEmpty()
                    val sunHasCourses = sunDay != null && ScheduleOccurrenceResolver.resolveOccurrencesForDay(
                        snapshot = snapshot,
                        day = sunDay,
                        teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, sunDay),
                        timeZone = timeZone
                    ).isNotEmpty()
                    resolveVisibleDaysOfWeek(
                        hideEmptyWeekend = true,
                        saturdayHasCourses = satHasCourses,
                        sundayHasCourses = sunHasCourses
                    )
                } else {
                    ALL_WEEK_DAYS
                }

                val rawTargetDay = when (widgetAction) {
                    WidgetAction.KEEP -> baseDay
                    WidgetAction.PREV_DAY -> stepVisibleDay(baseDay, visibleDays, -1)
                    WidgetAction.NEXT_DAY -> stepVisibleDay(baseDay, visibleDays, 1)
                    is WidgetAction.SELECT_DAY -> widgetAction.dayOfWeek.coerceIn(1, 7)
                    WidgetAction.PREV_WEEK -> if (targetWeekOffset != baseWeekOffset) 1 else baseDay
                    WidgetAction.NEXT_WEEK -> if (targetWeekOffset != baseWeekOffset) 1 else baseDay
                    WidgetAction.TOGGLE_WEEK -> 1
                }
                val targetDay = resolveEffectiveSelectedDay(rawTargetDay, visibleDays)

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

                val selectedDayInfo: CalendarDayInfo = displayedWeekDays.firstOrNull { it.dayOfWeek == targetDay }
                    ?: displayedWeekDays.first()
                val teachingWeek = ScheduleOccurrenceResolver.teachingWeekForDay(snapshot, selectedDayInfo)
                val occurrences = ScheduleOccurrenceResolver.resolveOccurrencesForDay(
                    snapshot = snapshot,
                    day = selectedDayInfo,
                    teachingWeek = teachingWeek,
                    timeZone = timeZone
                )
                val statusMap = classifyCourseStatuses(occurrences, nowMillis, timeZone)
                val db = HomeworkDatabase.getInstance(context)
                val courseBackgrounds = runCatching {
                    db.courseBackgroundDao().getAll()
                        .associate { entity ->
                            val domain = entity.toDomain()
                            domain.targetKey to domain
                        }
                }.getOrDefault(emptyMap())
                val subjectCategories = runCatching {
                    db.courseSubjectDao().getAll()
                        .filter { it.subjectCategory.isNotBlank() }
                        .associate { it.groupKey to it.subjectCategory }
                }.getOrDefault(emptyMap())

                val options = optionsOverride ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                val isLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val effectiveWidthDp = resolveEffectiveWidthDp(
                    minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0),
                    maxWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0),
                    isLandscape = isLandscape
                )
                val effectiveHeightDp = resolveEffectiveHeightDp(
                    minHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0),
                    maxHeightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0),
                    isLandscape = isLandscape
                )
                val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES

                val fingerprint = computeRenderFingerprint(
                    appWidgetId = appWidgetId,
                    targetWeekOffset = targetWeekOffset,
                    targetDay = targetDay,
                    teachingWeek = teachingWeek,
                    todayIso = todayInfo.isoDate,
                    selectedDayIso = selectedDayInfo.isoDate,
                    occurrences = occurrences,
                    statusMap = statusMap,
                    minHeightDp = effectiveHeightDp,
                    isDark = isDark,
                    targetPage = targetPage,
                    courseBackgrounds = courseBackgrounds,
                    subjectCategories = subjectCategories,
                    minWidthDp = effectiveWidthDp,
                    visibleDays = visibleDays,
                    textScrimMode = textScrimMode,
                    progressiveBlurWidth = progressiveBlurWidth
                )
                if (allowSkipIfUnchanged && !didTransition && lastRenderFingerprints[appWidgetId] == fingerprint) {
                    return
                }

                val views = RemoteViews(context.packageName, R.layout.widget_schedule_2x3)

                // Header: Teaching week + Current/Next badge + fresh selected date/weekday & live clock
                val weekLabel = if (targetWeekOffset == 0) "第${teachingWeek}周 · 本周" else "第${teachingWeek}周 · 下周"
                views.setTextViewText(R.id.widget_week_subtitle, weekLabel)
                if (selectedDayInfo.isToday) {
                    val todayHeader = String.format(
                        Locale.US,
                        "%d/%d %s · ",
                        selectedDayInfo.month,
                        selectedDayInfo.dayOfMonth,
                        selectedDayInfo.weekdayShort
                    )
                    views.setTextViewText(R.id.widget_date_title, todayHeader)
                    views.setViewVisibility(R.id.widget_live_clock, View.VISIBLE)
                } else {
                    val otherDayHeader = String.format(
                        Locale.US,
                        "%d/%d %s",
                        selectedDayInfo.month,
                        selectedDayInfo.dayOfMonth,
                        selectedDayInfo.weekdayShort
                    )
                    views.setTextViewText(R.id.widget_date_title, otherDayHeader)
                    views.setViewVisibility(R.id.widget_live_clock, View.GONE)
                }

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

                // Dynamic day selector strip (5/6/7 equal-width columns when hiding empty weekend days)
                val selectedTextColor = ContextCompat.getColor(context, R.color.widget_day_selected_text)
                val accentColor = ContextCompat.getColor(context, R.color.widget_accent)

                for (dayIndex in 1..7) {
                    val viewId = DAY_STRIP_IDS[dayIndex - 1]
                    if (dayIndex !in visibleDays) {
                        views.setViewVisibility(viewId, View.GONE)
                        continue
                    }
                    views.setViewVisibility(viewId, View.VISIBLE)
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
                    courseBackgrounds = courseBackgrounds,
                    subjectCategories = subjectCategories,
                    minWidthDp = effectiveWidthDp,
                    minHeightDp = effectiveHeightDp,
                    isDark = isDark,
                    textScrimMode = textScrimMode,
                    progressiveBlurWidth = progressiveBlurWidth,
                    openScheduleIntent = openScheduleIntent
                )
                views.setDisplayedChild(R.id.widget_view_flipper, targetPage)

                appWidgetManager.updateAppWidget(appWidgetId, views)
                lastRenderFingerprints[appWidgetId] = fingerprint
            }
        }

        private fun bindCoursePage(
            context: Context,
            views: RemoteViews,
            pageIds: PageViewIds,
            appWidgetId: Int,
            occurrences: List<ResolvedCourseOccurrence>,
            statusMap: Map<String, WidgetCourseVisualStatus>,
            courseBackgrounds: Map<String, CourseBlockBackground>,
            subjectCategories: Map<String, String> = emptyMap(),
            minWidthDp: Int,
            minHeightDp: Int,
            isDark: Boolean,
            textScrimMode: WidgetTextScrimMode,
            progressiveBlurWidth: Float,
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

            val (slotBitmapW, slotBitmapH) = computeSlotBitmapSize(minWidthDp)

            for (i in pageIds.slots.indices) {
                val slot = pageIds.slots[i]
                if (i < visibleCount) {
                    val occ = occurrences[i]
                    val style = CoursePalette.styleForHex(occ.colorHex, isDark)
                        ?: CoursePalette.styleFor(occ.course.colorIndex, isDark)
                    val status = statusMap[occ.instanceKey] ?: WidgetCourseVisualStatus.UPCOMING_LATER
                    val syncedBg = CourseBackgroundIdentity.resolveForWidget(occ.course, courseBackgrounds, subjectCategories)
                    val isEnded = status == WidgetCourseVisualStatus.ENDED
                    val fillArgb = style.solidFill.toArgb()
                    val accentArgb = style.accent.toArgb()

                    // Try synced custom image/GIF static background preserving exact crop aspect ratio
                    val customWidgetBitmap = if (
                        syncedBg != null &&
                        (syncedBg.mode == CourseBackgroundMode.IMAGE || syncedBg.mode == CourseBackgroundMode.GIF)
                    ) {
                        CourseBackgroundImageStore.renderWidgetSlotBitmap(
                            context = context,
                            config = syncedBg,
                            widthPx = slotBitmapW,
                            heightPx = slotBitmapH,
                            isEnded = isEnded,
                            textScrimMode = textScrimMode,
                            progressiveBlurWidth = progressiveBlurWidth
                        )
                    } else {
                        null
                    }

                    views.setViewVisibility(slot.containerId, View.VISIBLE)

                    if (customWidgetBitmap != null && !customWidgetBitmap.isRecycled && syncedBg != null) {
                        val adaptive = if (isEnded) {
                            CourseBackgroundMath.endedWidgetForegroundStyle()
                        } else {
                            CourseBackgroundMath.adaptiveTextStyleForImage(
                                meanLuminance = syncedBg.effectiveWidgetLuminance,
                                isHighVariance = syncedBg.effectiveWidgetHighVariance
                            )
                        }
                        views.setViewVisibility(slot.bgId, View.GONE)
                        views.setViewVisibility(slot.photoBgId, View.VISIBLE)
                        views.setImageViewBitmap(slot.photoBgId, customWidgetBitmap)
                        views.setInt(slot.barId, "setColorFilter", adaptive.examBarColor.toArgb())
                        views.setTextColor(slot.titleId, adaptive.titleColor.toArgb())
                        views.setTextColor(slot.metaId, adaptive.subtitleColor.toArgb())
                    } else if (syncedBg?.mode == CourseBackgroundMode.SOLID &&
                        CourseBackgroundMath.parseHexToArgb(syncedBg.colorHex) != null
                    ) {
                        val rawSolid = CourseBackgroundMath.parseHexToArgb(syncedBg.colorHex)!!
                        val effectiveSolid = if (isEnded) {
                            CourseBackgroundMath.dimAndDesaturateArgbForEnded(rawSolid)
                        } else {
                            rawSolid
                        }
                        val adaptive = if (isEnded) {
                            CourseBackgroundMath.endedWidgetForegroundStyle()
                        } else {
                            CourseBackgroundMath.adaptiveTextStyleForSolid(effectiveSolid)
                        }
                        views.setViewVisibility(slot.photoBgId, View.GONE)
                        views.setViewVisibility(slot.bgId, View.VISIBLE)
                        views.setImageViewResource(slot.bgId, R.drawable.widget_course_block_bg)
                        views.setInt(slot.bgId, "setColorFilter", effectiveSolid)
                        views.setInt(slot.barId, "setColorFilter", adaptive.examBarColor.toArgb())
                        views.setTextColor(slot.titleId, adaptive.titleColor.toArgb())
                        views.setTextColor(slot.metaId, adaptive.subtitleColor.toArgb())
                    } else {
                        val bgArgb: Int
                        val barArgb: Int
                        val titleArgb: Int
                        val metaArgb: Int

                        when (status) {
                            WidgetCourseVisualStatus.ONGOING -> {
                                bgArgb = accentArgb
                                barArgb = 0xFFFFFFFF.toInt()
                                titleArgb = style.solidTitle.toArgb()
                                metaArgb = style.solidSubtitle.toArgb()
                            }
                            WidgetCourseVisualStatus.UPCOMING_NEXT -> {
                                bgArgb = fillArgb
                                barArgb = 0xE6FFFFFF.toInt()
                                titleArgb = style.solidTitle.toArgb()
                                metaArgb = style.solidSubtitle.toArgb()
                            }
                            WidgetCourseVisualStatus.UPCOMING_LATER -> {
                                bgArgb = ColorUtils.blendARGB(surfaceColor, fillArgb, if (isDark) 0.22f else 0.13f)
                                barArgb = accentArgb
                                titleArgb = textPrimary
                                metaArgb = textSecondary
                            }
                            WidgetCourseVisualStatus.ENDED -> {
                                bgArgb = endedBg
                                barArgb = endedBar
                                titleArgb = endedTitle
                                metaArgb = endedMeta
                            }
                        }
                        views.setViewVisibility(slot.photoBgId, View.GONE)
                        views.setViewVisibility(slot.bgId, View.VISIBLE)
                        views.setImageViewResource(slot.bgId, R.drawable.widget_course_block_bg)
                        views.setInt(slot.bgId, "setColorFilter", bgArgb)
                        views.setInt(slot.barId, "setColorFilter", barArgb)
                        views.setTextColor(slot.titleId, titleArgb)
                        views.setTextColor(slot.metaId, metaArgb)
                    }

                    views.setTextViewText(slot.titleId, occ.course.title)

                    views.setTextViewText(
                        slot.metaId,
                        formatCourseMetaLine(
                            status = status,
                            formattedStartTime = occ.formattedStartTime,
                            location = occ.course.location
                        )
                    )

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

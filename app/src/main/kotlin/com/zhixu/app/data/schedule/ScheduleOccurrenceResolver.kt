package com.zhixu.app.data.schedule

import android.content.Context
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Unified, read-only schedule snapshot loaded directly from [ScheduleLocalStore] so the desktop
 * App Widget, Course Reminder Scheduler, and Android System Calendar Exporter all share ONE single
 * source of truth with independent per-school time configurations.
 */
data class ActiveScheduleSnapshot(
    val activeSchoolSource: ScheduleSchoolSource,
    val visibleCourses: List<CourseItem>,
    val timeConfig: ScheduleTimeConfigState,
    val baseTeachingWeek: Int,
    val anchoredMondayIso: String,
    val semesterFirstWeekDateMillis: Long,
    val semesterMaxWeek: Int,
    val userTitleColors: Map<String, String>,
    val autoTitleColors: Map<String, String>
) {
    fun resolveColorHexFor(course: CourseItem): String {
        val normTitle = CourseItem.normalizeIdentityPart(course.title)
        userTitleColors[normTitle]?.let { return it }
        autoTitleColors[normTitle]?.let { return it }
        CoursePalette.normalizeHex(course.remoteColorHex)?.let { return it }
        val swatches = CoursePalette.swatchHexes
        val idx = ((course.colorIndex % swatches.size) + swatches.size) % swatches.size
        return swatches[idx]
    }
}

/**
 * Concrete dated class occurrence with exact local-timezone epoch start/end timestamps,
 * deterministic [instanceKey] (used for zero-duplicate reminders & calendar upserts), and
 * [contentHash] (used to detect modified course metadata on calendar re-sync).
 */
data class ResolvedCourseOccurrence(
    val instanceKey: String,
    val course: CourseItem,
    val day: CalendarDayInfo,
    val teachingWeek: Int,
    val startMinute: Int,
    val endMinute: Int,
    val startMillis: Long,
    val endMillis: Long,
    val isAllDay: Boolean,
    val colorHex: String,
    val sectionLabel: String,
    val contentHash: String
) {
    val formattedStartTime: String
        get() = if (isAllDay) "全天" else ScheduleTimeConfig.formatMinute(startMinute)

    val formattedTimeRange: String
        get() = if (isAllDay) "全天" else "${ScheduleTimeConfig.formatMinute(startMinute)}-${ScheduleTimeConfig.formatMinute(endMinute)}"
}

object ScheduleOccurrenceResolver {

    /**
     * Loads the live [ActiveScheduleSnapshot] directly from [ScheduleLocalStore] (never duplicating
     * course storage). Preserves independent per-school time configurations strictly.
     */
    fun loadActiveSnapshot(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): ActiveScheduleSnapshot {
        val bundle = ScheduleLocalStore(context).load()
        return fromBundle(bundle, nowMillis)
    }

    fun fromBundle(
        bundle: PersistedScheduleBundle?,
        nowMillis: Long = System.currentTimeMillis()
    ): ActiveScheduleSnapshot {
        val source = bundle?.activeSchoolSource ?: ScheduleSchoolSource.CAMPUS_PORTAL
        val timeConfig = ScheduleTimeConfigState()
        val schoolSnap = bundle?.schoolTimeConfigs?.get(source)
            ?: if (bundle != null && bundle.sections.isNotEmpty()) {
                SchoolTimeConfigSnapshot(
                    schoolSource = source,
                    sections = bundle.sections,
                    defaultBreakMinutes = bundle.defaultBreakMinutes,
                    afternoonBoundaryMinute = bundle.afternoonBoundaryMinute,
                    eveningBoundaryMinute = bundle.eveningBoundaryMinute
                )
            } else {
                SchoolTimeConfigSnapshot.defaultFor(source)
            }
        timeConfig.applySnapshot(schoolSnap)

        val allCourses = bundle?.courses ?: ScheduleUiState(timeConfig).courses.toList()
        val visible = allCourses.filter { item ->
            when (item.source) {
                CourseSource.SYNCED -> item.effectiveProviderId == source.id
                CourseSource.MANUAL, CourseSource.DEMO -> true
            }
        }

        val currentMondayIso = mondayIsoForMillis(nowMillis)
        val anchoredMonday = bundle?.baseTeachingWeekAnchoredMondayIso?.takeIf { parseIsoDate(it) != null }
            ?: currentMondayIso

        return ActiveScheduleSnapshot(
            activeSchoolSource = source,
            visibleCourses = visible,
            timeConfig = timeConfig,
            baseTeachingWeek = (bundle?.baseTeachingWeek ?: ScheduleTimeConfig.BASE_CURRENT_WEEK)
                .coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK),
            anchoredMondayIso = anchoredMonday,
            semesterFirstWeekDateMillis = bundle?.semesterFirstWeekDateMillis ?: 0L,
            semesterMaxWeek = (bundle?.semesterMaxWeek ?: 20).coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK),
            userTitleColors = bundle?.userTitleColors.orEmpty(),
            autoTitleColors = bundle?.autoTitleColors.orEmpty()
        )
    }

    /**
     * Computes the real teaching week number for any calendar date [day] (automatically advancing
     * across new calendar weeks when Monday arrives).
     */
    fun teachingWeekForDay(
        snapshot: ActiveScheduleSnapshot,
        day: CalendarDayInfo
    ): Int {
        val targetMonday = mondayCalendarFor(day.year, day.month, day.dayOfMonth)
        val week1Monday = resolveWeekOneMonday(snapshot, targetMonday)
        val diffWeeks = weeksBetweenMondays(week1Monday, targetMonday)
        return (1 + diffWeeks).coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
    }

    fun currentTeachingWeek(
        snapshot: ActiveScheduleSnapshot,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        val today = dayInfoForMillis(nowMillis, nowMillis)
        return teachingWeekForDay(snapshot, today)
    }

    fun resolveWeekDaysForMillis(
        nowMillis: Long = System.currentTimeMillis(),
        weekOffset: Int = 0,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<CalendarDayInfo> {
        val todayCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val todayY = todayCal.get(Calendar.YEAR)
        val todayM = todayCal.get(Calendar.MONTH) + 1
        val todayD = todayCal.get(Calendar.DAY_OF_MONTH)
        val monday = mondayCalendarFor(todayY, todayM, todayD, timeZone).apply {
            if (weekOffset != 0) add(Calendar.DAY_OF_MONTH, weekOffset * 7)
        }

        return (0..6).map { offset ->
            val c = (monday.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, offset) }
            val y = c.get(Calendar.YEAR)
            val m = c.get(Calendar.MONTH) + 1
            val d = c.get(Calendar.DAY_OF_MONTH)
            CalendarDayInfo(
                year = y,
                month = m,
                dayOfMonth = d,
                dayOfWeek = offset + 1,
                isToday = (y == todayY && m == todayM && d == todayD)
            )
        }
    }

    /**
     * Resolves all course occurrences on a specific [day] in [teachingWeek], sorted chronologically.
     */
    fun resolveOccurrencesForDay(
        snapshot: ActiveScheduleSnapshot,
        day: CalendarDayInfo,
        teachingWeek: Int = teachingWeekForDay(snapshot, day),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ResolvedCourseOccurrence> {
        return snapshot.visibleCourses
            .mapNotNull { course ->
                val proj = course.projectOntoDay(day, teachingWeek, snapshot.timeConfig) ?: return@mapNotNull null
                toResolvedOccurrence(snapshot, proj, teachingWeek, timeZone)
            }
            .distinctBy { it.instanceKey }
            .sortedWith(
                compareBy<ResolvedCourseOccurrence> { !it.isAllDay }
                    .thenBy { it.startMinute }
                    .thenBy { it.course.title }
            )
    }

    /**
     * Resolves upcoming timed class occurrences starting within `[fromMillis, fromMillis + horizonDays]`.
     * Used by the Course Reminder scheduler so notifications strictly honor real time configs.
     */
    fun resolveUpcomingOccurrences(
        snapshot: ActiveScheduleSnapshot,
        fromMillis: Long = System.currentTimeMillis(),
        horizonDays: Int = 14,
        includeAllDay: Boolean = false,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ResolvedCourseOccurrence> {
        val out = LinkedHashMap<String, ResolvedCourseOccurrence>()
        val baseCal = Calendar.getInstance(timeZone).apply { timeInMillis = fromMillis }
        val todayY = baseCal.get(Calendar.YEAR)
        val todayM = baseCal.get(Calendar.MONTH) + 1
        val todayD = baseCal.get(Calendar.DAY_OF_MONTH)

        for (dayOffset in 0..horizonDays.coerceAtLeast(1)) {
            val c = Calendar.getInstance(timeZone).apply {
                clear()
                set(todayY, todayM - 1, todayD, 0, 0, 0)
                add(Calendar.DAY_OF_MONTH, dayOffset)
            }
            val y = c.get(Calendar.YEAR)
            val m = c.get(Calendar.MONTH) + 1
            val d = c.get(Calendar.DAY_OF_MONTH)
            val dayInfo = CalendarDayInfo(
                year = y,
                month = m,
                dayOfMonth = d,
                dayOfWeek = calendarDayToIso(c.get(Calendar.DAY_OF_WEEK)),
                isToday = dayOffset == 0
            )
            val weekNum = teachingWeekForDay(snapshot, dayInfo)
            val dayOccs = resolveOccurrencesForDay(snapshot, dayInfo, weekNum, timeZone)
            for (occ in dayOccs) {
                if (!includeAllDay && occ.isAllDay) continue
                if (occ.startMillis >= fromMillis) {
                    out.putIfAbsent(occ.instanceKey, occ)
                }
            }
        }
        return out.values.sortedWith(compareBy<ResolvedCourseOccurrence> { it.startMillis }.thenBy { it.course.title })
    }

    /**
     * Expands ALL real semester occurrences for Android System Calendar export:
     * - Courses with explicit `startDate` (`yyyy-MM-dd`) are expanded strictly on their real dates.
     * - Recurring courses (`activeWeeks` or `startWeek..endWeek`) are expanded strictly on their
     *   exact active teaching weeks & weekdays (100% accurate for odd/even & discontinuous weeks;
     *   NEVER writes non-teaching weeks!).
     */
    fun resolveAllSemesterOccurrences(
        snapshot: ActiveScheduleSnapshot,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ResolvedCourseOccurrence> {
        val out = LinkedHashMap<String, ResolvedCourseOccurrence>()
        val today = dayInfoForMillis(nowMillis, nowMillis)
        val fallbackMonday = mondayCalendarFor(today.year, today.month, today.dayOfMonth)
        val week1Monday = resolveWeekOneMonday(snapshot, fallbackMonday)

        for (course in snapshot.visibleCourses) {
            val sd = course.startDate?.trim()?.takeIf { it.isNotEmpty() }
            if (sd != null) {
                val startTriple = parseIsoDate(sd) ?: continue
                val ed = course.endDate?.trim()?.takeIf { it.isNotEmpty() && it >= sd } ?: sd
                val endTriple = parseIsoDate(ed) ?: startTriple
                val cursor = Calendar.getInstance(timeZone).apply {
                    clear()
                    set(startTriple.first, startTriple.second - 1, startTriple.third, 0, 0, 0)
                }
                val endCal = Calendar.getInstance(timeZone).apply {
                    clear()
                    set(endTriple.first, endTriple.second - 1, endTriple.third, 0, 0, 0)
                }
                var guard = 0
                while (!cursor.after(endCal) && guard < 60) {
                    val y = cursor.get(Calendar.YEAR)
                    val m = cursor.get(Calendar.MONTH) + 1
                    val d = cursor.get(Calendar.DAY_OF_MONTH)
                    val dayInfo = CalendarDayInfo(
                        year = y,
                        month = m,
                        dayOfMonth = d,
                        dayOfWeek = calendarDayToIso(cursor.get(Calendar.DAY_OF_WEEK)),
                        isToday = (y == today.year && m == today.month && d == today.dayOfMonth)
                    )
                    val weekNum = teachingWeekForDay(snapshot, dayInfo)
                    course.projectOntoDay(dayInfo, weekNum, snapshot.timeConfig)?.let { proj ->
                        val resolved = toResolvedOccurrence(snapshot, proj, weekNum, timeZone)
                        out.putIfAbsent(resolved.instanceKey, resolved)
                    }
                    cursor.add(Calendar.DAY_OF_MONTH, 1)
                    guard++
                }
            } else {
                // Recurring course: strictly iterate ONLY active teaching weeks
                val activeWeekList = if (course.activeWeeks.isNotEmpty()) {
                    course.activeWeeks.filter { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }.distinct().sorted()
                } else {
                    val s = course.startWeek.coerceAtLeast(1)
                    val e = course.endWeek.coerceAtMost(snapshot.semesterMaxWeek.coerceAtLeast(s))
                    (s..e).toList()
                }
                val dayOffset = (course.dayOfWeek - 1).coerceIn(0, 6)
                for (week in activeWeekList) {
                    val c = (week1Monday.clone() as Calendar).apply {
                        add(Calendar.DAY_OF_MONTH, (week - 1) * 7 + dayOffset)
                    }
                    val y = c.get(Calendar.YEAR)
                    val m = c.get(Calendar.MONTH) + 1
                    val d = c.get(Calendar.DAY_OF_MONTH)
                    val dayInfo = CalendarDayInfo(
                        year = y,
                        month = m,
                        dayOfMonth = d,
                        dayOfWeek = course.dayOfWeek.coerceIn(1, 7),
                        isToday = (y == today.year && m == today.month && d == today.dayOfMonth)
                    )
                    course.projectOntoDay(dayInfo, week, snapshot.timeConfig)?.let { proj ->
                        val resolved = toResolvedOccurrence(snapshot, proj, week, timeZone)
                        out.putIfAbsent(resolved.instanceKey, resolved)
                    }
                }
            }
        }

        return out.values.sortedWith(compareBy<ResolvedCourseOccurrence> { it.startMillis }.thenBy { it.course.title })
    }

    private fun toResolvedOccurrence(
        snapshot: ActiveScheduleSnapshot,
        proj: DayCourseOccurrence,
        teachingWeek: Int,
        timeZone: TimeZone
    ): ResolvedCourseOccurrence {
        val course = proj.course
        val startCal = Calendar.getInstance(timeZone).apply {
            clear()
            if (proj.renderAsAllDay) {
                set(proj.day.year, proj.day.month - 1, proj.day.dayOfMonth, 0, 0, 0)
            } else {
                set(
                    proj.day.year,
                    proj.day.month - 1,
                    proj.day.dayOfMonth,
                    proj.startMinuteOnDay / 60,
                    proj.startMinuteOnDay % 60,
                    0
                )
            }
        }
        val endCal = Calendar.getInstance(timeZone).apply {
            clear()
            if (proj.renderAsAllDay) {
                set(proj.day.year, proj.day.month - 1, proj.day.dayOfMonth, 0, 0, 0)
                add(Calendar.DAY_OF_MONTH, 1)
            } else {
                val safeEnd = proj.endMinuteOnDay.coerceAtLeast(proj.startMinuteOnDay + 15)
                set(
                    proj.day.year,
                    proj.day.month - 1,
                    proj.day.dayOfMonth,
                    safeEnd / 60,
                    safeEnd % 60,
                    0
                )
            }
        }

        val stableCourseKey = course.remoteId?.takeIf { it.isNotBlank() }
            ?: course.id.takeIf { it.isNotBlank() }
            ?: course.courseIdentityKey
        val instanceKey = "${snapshot.activeSchoolSource.id}|$stableCourseKey|${proj.day.isoDate}|${proj.startMinuteOnDay}-${proj.endMinuteOnDay}"
        val sectionLabel = course.sectionLabel(snapshot.timeConfig)
        val contentHash = computeContentHash(
            title = course.title,
            location = course.location,
            teacher = course.teacher,
            notes = course.notes,
            sectionLabel = sectionLabel,
            startMillis = startCal.timeInMillis,
            endMillis = endCal.timeInMillis,
            isAllDay = proj.renderAsAllDay
        )

        return ResolvedCourseOccurrence(
            instanceKey = instanceKey,
            course = course,
            day = proj.day,
            teachingWeek = teachingWeek,
            startMinute = proj.startMinuteOnDay,
            endMinute = proj.endMinuteOnDay,
            startMillis = startCal.timeInMillis,
            endMillis = endCal.timeInMillis,
            isAllDay = proj.renderAsAllDay,
            colorHex = snapshot.resolveColorHexFor(course),
            sectionLabel = sectionLabel,
            contentHash = contentHash
        )
    }

    private fun resolveWeekOneMonday(
        snapshot: ActiveScheduleSnapshot,
        fallbackCurrentMonday: Calendar
    ): Calendar {
        if (snapshot.semesterFirstWeekDateMillis > 0L) {
            val c = Calendar.getInstance().apply { timeInMillis = snapshot.semesterFirstWeekDateMillis }
            return mondayCalendarFor(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        }
        val anchorTriple = parseIsoDate(snapshot.anchoredMondayIso)
        val anchorMonday = if (anchorTriple != null) {
            mondayCalendarFor(anchorTriple.first, anchorTriple.second, anchorTriple.third)
        } else {
            fallbackCurrentMonday.clone() as Calendar
        }
        return (anchorMonday.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, -((snapshot.baseTeachingWeek - 1).coerceAtLeast(0) * 7))
        }
    }

    fun mondayIsoForMillis(
        millis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val c = Calendar.getInstance(timeZone).apply { timeInMillis = millis }
        val mon = mondayCalendarFor(
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH),
            timeZone
        )
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            mon.get(Calendar.YEAR),
            mon.get(Calendar.MONTH) + 1,
            mon.get(Calendar.DAY_OF_MONTH)
        )
    }

    fun dayInfoForMillis(
        targetMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): CalendarDayInfo {
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val tCal = Calendar.getInstance(timeZone).apply { timeInMillis = targetMillis }
        val y = tCal.get(Calendar.YEAR)
        val m = tCal.get(Calendar.MONTH) + 1
        val d = tCal.get(Calendar.DAY_OF_MONTH)
        return CalendarDayInfo(
            year = y,
            month = m,
            dayOfMonth = d,
            dayOfWeek = calendarDayToIso(tCal.get(Calendar.DAY_OF_WEEK)),
            isToday = (y == nowCal.get(Calendar.YEAR) && m == nowCal.get(Calendar.MONTH) + 1 && d == nowCal.get(Calendar.DAY_OF_MONTH))
        )
    }

    fun mondayCalendarFor(
        year: Int,
        month1Based: Int,
        dayOfMonth: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Calendar {
        val cal = Calendar.getInstance(timeZone).apply {
            clear()
            set(year, month1Based - 1, dayOfMonth, 0, 0, 0)
        }
        val iso = calendarDayToIso(cal.get(Calendar.DAY_OF_WEEK))
        cal.add(Calendar.DAY_OF_MONTH, -(iso - 1))
        return cal
    }

    fun parseIsoDate(iso: String?): Triple<Int, Int, Int>? {
        if (iso.isNullOrBlank()) return null
        val parts = iso.trim().split("-")
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val d = parts[2].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
        return Triple(y, m, d)
    }

    private fun weeksBetweenMondays(startMonday: Calendar, targetMonday: Calendar): Int {
        val sUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(startMonday.get(Calendar.YEAR), startMonday.get(Calendar.MONTH), startMonday.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
        }
        val tUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(targetMonday.get(Calendar.YEAR), targetMonday.get(Calendar.MONTH), targetMonday.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
        }
        val diffDays = ((tUtc.timeInMillis - sUtc.timeInMillis) / 86_400_000L).toInt()
        return Math.floorDiv(diffDays, 7)
    }

    private fun calendarDayToIso(calDay: Int): Int = when (calDay) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY -> 4
        Calendar.FRIDAY -> 5
        Calendar.SATURDAY -> 6
        Calendar.SUNDAY -> 7
        else -> 1
    }

    private fun computeContentHash(
        title: String,
        location: String,
        teacher: String,
        notes: String,
        sectionLabel: String,
        startMillis: Long,
        endMillis: Long,
        isAllDay: Boolean
    ): String {
        val raw = "$title|$location|$teacher|$notes|$sectionLabel|$startMillis|$endMillis|$isAllDay"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
    }
}

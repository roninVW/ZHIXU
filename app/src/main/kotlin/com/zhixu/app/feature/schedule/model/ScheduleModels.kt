package com.zhixu.app.feature.schedule.model

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import java.util.Calendar
import java.util.Locale

enum class CourseSource {
    DEMO,
    MANUAL,
    SYNCED
}

enum class ScheduleSchoolSource(
    val id: String,
    val displayName: String,
    val shortName: String,
    val subtitle: String
) {
    CAMPUS_PORTAL(
        id = "campus_portal",
        displayName = "企业微信门户（日程模式）",
        shortName = "企业微信门户",
        subtitle = "企业微信门户凭据按月拉取 · 自动按 45+10+45 推导节次"
    ),
    CHAOXING_KB(
        id = "chaoxing_kb",
        displayName = "超星学习通（整学期课表）",
        shortName = "学习通课表",
        subtitle = "kb.chaoxing.com · 复用学习通登录态，自动同步时间表"
    );

    companion object {
        fun fromId(id: String?): ScheduleSchoolSource {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CAMPUS_PORTAL
        }
    }
}

enum class ScheduleEventType(val defaultLabel: String, val shortBadge: String) {
    COURSE("课务类", "课"),
    EXAM("考务类", "考"),
    OTHER("其他事件", "事");

    companion object {
        /**
         * Classifies remote events strictly by `typeName` (never by color alone).
         * Unknown type names map to [OTHER] while preserving their exact raw `typeName`.
         */
        fun fromTypeName(typeName: String?): ScheduleEventType {
            val clean = typeName?.trim().orEmpty()
            return when {
                clean.contains("考务") || clean.contains("考试") -> EXAM
                clean.contains("课务") || clean.contains("课程") || clean.isEmpty() -> COURSE
                else -> OTHER
            }
        }
    }
}

/**
 * Represents how a single [CourseItem] projects onto a specific calendar day (handling single-day,
 * all-day, and multi-day/cross-day spans accurately).
 */
@Immutable
data class DayCourseOccurrence(
    val course: CourseItem,
    val day: CalendarDayInfo,
    val renderAsAllDay: Boolean,
    val startMinuteOnDay: Int,
    val endMinuteOnDay: Int,
    val spanPositionLabel: String? = null // e.g., "开始", "持续", "结束" for cross-day events
)

@Immutable
data class TrackedWeekCourseSlot(
    val slotKey: String,
    val occurrence: DayCourseOccurrence,
    val isVisible: Boolean,
    val movedFromPrevious: Boolean = false
)

/**
 * Pure, deterministic week-transition matcher identifying courses by `title + location + teacher`
 * (with compatible fallback when `teacher` is blank):
 *
 * 1. Exact static match (same identity + same day/start/end): retains exact [slotKey], ZERO animation.
 * 2. Moved same-course match (same identity at new day/time): retains exact [slotKey], glides smoothly.
 * 3. Unmatched old slots: marked `isVisible = false` for sink + blur exit.
 * 4. Unmatched new occurrences: allocated fresh [slotKey] for float-up + clarify enter.
 */
object CourseIdentityMatcher {
    fun reconcileWeekSlots(
        previousActiveSlots: List<TrackedWeekCourseSlot>,
        nextOccurrences: List<DayCourseOccurrence>,
        allocateSlotKey: () -> String,
        canReuseSlotOnOverlap: (previous: DayCourseOccurrence, next: DayCourseOccurrence) -> Boolean = { _, _ -> false }
    ): List<TrackedWeekCourseSlot> {
        val oldVisible = previousActiveSlots.filter { it.isVisible }
        val matchedOldIndices = HashSet<Int>()
        val matchedNewIndices = HashSet<Int>()
        val result = mutableListOf<TrackedWeekCourseSlot>()

        fun sameIdentityStrict(a: CourseItem, b: CourseItem): Boolean =
            a.courseIdentityKey == b.courseIdentityKey

        fun sameIdentityCompatible(a: CourseItem, b: CourseItem): Boolean {
            if (sameIdentityStrict(a, b)) return true
            val aNoTeacher = a.teacher.isBlank()
            val bNoTeacher = b.teacher.isBlank()
            return (aNoTeacher || bNoTeacher) &&
                a.courseIdentityKeyWithoutTeacher == b.courseIdentityKeyWithoutTeacher
        }

        // Pass 1: Exact static match (same identity + exact same day & start/end time -> zero animation)
        for (ni in nextOccurrences.indices) {
            val nextOcc = nextOccurrences[ni]
            val oi = oldVisible.indices.firstOrNull { idx ->
                if (idx in matchedOldIndices) return@firstOrNull false
                val prevOcc = oldVisible[idx].occurrence
                sameIdentityCompatible(prevOcc.course, nextOcc.course) &&
                    prevOcc.day.dayOfWeek == nextOcc.day.dayOfWeek &&
                    prevOcc.startMinuteOnDay == nextOcc.startMinuteOnDay &&
                    prevOcc.endMinuteOnDay == nextOcc.endMinuteOnDay
            }
            if (oi != null) {
                matchedOldIndices.add(oi)
                matchedNewIndices.add(ni)
                result.add(
                    TrackedWeekCourseSlot(
                        slotKey = oldVisible[oi].slotKey,
                        occurrence = nextOcc,
                        isVisible = true,
                        movedFromPrevious = false
                    )
                )
            }
        }

        // Pass 2: Same course identity (`title + location + teacher`) moved to a new day or time slot
        for (ni in nextOccurrences.indices) {
            if (ni in matchedNewIndices) continue
            val nextOcc = nextOccurrences[ni]
            val bestOi = oldVisible.indices
                .filter { idx ->
                    idx !in matchedOldIndices &&
                        sameIdentityCompatible(oldVisible[idx].occurrence.course, nextOcc.course)
                }
                .minByOrNull { idx ->
                    val prevOcc = oldVisible[idx].occurrence
                    val dayDist = kotlin.math.abs(prevOcc.day.dayOfWeek - nextOcc.day.dayOfWeek)
                    val timeDist = kotlin.math.abs(prevOcc.startMinuteOnDay - nextOcc.startMinuteOnDay)
                    val strictBonus = if (sameIdentityStrict(prevOcc.course, nextOcc.course)) 0 else 50
                    dayDist * 1000 + timeDist + strictBonus
                }
            if (bestOi != null) {
                matchedOldIndices.add(bestOi)
                matchedNewIndices.add(ni)
                result.add(
                    TrackedWeekCourseSlot(
                        slotKey = oldVisible[bestOi].slotKey,
                        occurrence = nextOcc,
                        isVisible = true,
                        movedFromPrevious = true
                    )
                )
            }
        }

        // Pass 2.5: Same-day overlapping slot replacement opted-in by caller (e.g. default-background
        // course transitioning into a custom-background course at the same slot across weeks).
        for (ni in nextOccurrences.indices) {
            if (ni in matchedNewIndices) continue
            val nextOcc = nextOccurrences[ni]
            val nextDur = (nextOcc.endMinuteOnDay - nextOcc.startMinuteOnDay).coerceAtLeast(1)
            var bestOi: Int? = null
            var bestOverlapRatio = -1f
            for (oi in oldVisible.indices) {
                if (oi in matchedOldIndices) continue
                val prevOcc = oldVisible[oi].occurrence
                if (prevOcc.day.dayOfWeek != nextOcc.day.dayOfWeek) continue
                val overlapStart = maxOf(prevOcc.startMinuteOnDay, nextOcc.startMinuteOnDay)
                val overlapEnd = minOf(prevOcc.endMinuteOnDay, nextOcc.endMinuteOnDay)
                val overlapMins = overlapEnd - overlapStart
                if (overlapMins <= 0) continue
                val prevDur = (prevOcc.endMinuteOnDay - prevOcc.startMinuteOnDay).coerceAtLeast(1)
                val overlapRatio = overlapMins.toFloat() / maxOf(prevDur, nextDur).toFloat()
                if (overlapRatio < 0.5f) continue
                if (!canReuseSlotOnOverlap(prevOcc, nextOcc)) continue
                if (overlapRatio > bestOverlapRatio) {
                    bestOverlapRatio = overlapRatio
                    bestOi = oi
                }
            }
            if (bestOi != null) {
                matchedOldIndices.add(bestOi)
                matchedNewIndices.add(ni)
                val prevOcc = oldVisible[bestOi].occurrence
                val moved = prevOcc.startMinuteOnDay != nextOcc.startMinuteOnDay ||
                    prevOcc.endMinuteOnDay != nextOcc.endMinuteOnDay
                result.add(
                    TrackedWeekCourseSlot(
                        slotKey = oldVisible[bestOi].slotKey,
                        occurrence = nextOcc,
                        isVisible = true,
                        movedFromPrevious = moved
                    )
                )
            }
        }

        // Pass 3A: Truly removed slots -> retain briefly with isVisible = false for sink + blur exit
        for (oi in oldVisible.indices) {
            if (oi !in matchedOldIndices) {
                result.add(oldVisible[oi].copy(isVisible = false, movedFromPrevious = false))
            }
        }
        // Keep already-exiting slots alive until their exit callback cleans them up
        previousActiveSlots.filterNot { it.isVisible }.forEach { exiting ->
            if (result.none { it.slotKey == exiting.slotKey }) {
                result.add(exiting)
            }
        }

        // Pass 3B: Truly added courses -> allocate fresh slotKey for float-up + clarify enter
        for (ni in nextOccurrences.indices) {
            if (ni !in matchedNewIndices) {
                result.add(
                    TrackedWeekCourseSlot(
                        slotKey = allocateSlotKey(),
                        occurrence = nextOccurrences[ni],
                        isVisible = true,
                        movedFromPrevious = false
                    )
                )
            }
        }

        return result
    }
}

/**
 * Unified course/event model shared by Traditional Schedule View, Weekly Calendar View,
 * Course Detail Half-Sheet, and ZxPortal sync pipeline.
 *
 * - Remote synced events carry exact `startDate`/`endDate`/`startTime`/`endTime` and set
 *   `usesCustomTime = true` so real remote times always take precedence over default section configs.
 * - Preserves all `GetMyEvents` fields (`eventId`, `text`, `typeId`, `typeName`, `allDay`,
 *   `recurring`, `color`, `status`, `userId`, `isBusinessEvent`, and extra compatibility fields).
 */
@Immutable
data class CourseItem(
    val id: String,
    val title: String,
    val location: String,
    val teacher: String,
    val dayOfWeek: Int, // 1 = Monday .. 7 = Sunday
    val startMinute: Int,
    val endMinute: Int,
    val startSection: Int? = null,
    val endSection: Int? = null,
    val usesCustomTime: Boolean = false,
    val startWeek: Int = 1,
    val endWeek: Int = 18,
    val tag: String = "必修",
    val colorIndex: Int = 0,
    val source: CourseSource = CourseSource.MANUAL,
    val remoteId: String? = null,
    // Full GetMyEvents schema fields
    val notes: String = "", // API `text`
    val eventType: ScheduleEventType = ScheduleEventType.COURSE,
    val typeId: String? = null,
    val typeName: String = "",
    val startDate: String? = null, // "yyyy-MM-dd"
    val endDate: String? = null,   // "yyyy-MM-dd"
    val startTimeRaw: String? = null, // "HH:mm"
    val endTimeRaw: String? = null,   // "HH:mm"
    val isAllDay: Boolean = false,
    val recurring: String? = null,
    val remoteColorHex: String? = null,
    val status: String? = null,
    val userId: String? = null,
    val isBusinessEvent: Boolean? = null,
    val extraRawJson: String? = null,
    val sourceMonthKey: String? = null, // "yyyy-MM" for partial-month sync preservation
    // Multi-source isolation & extended curriculum metadata (Chaoxing / Portal unified)
    val providerId: String? = null,
    val activeWeeks: List<Int> = emptyList(),
    val classWeek: String? = null,
    val classWeekDetails: String? = null,
    val classTimeRaw: String? = null,
    val buildingName: String = "",
    val classroomName: String = "",
    val classGroup: String = "",
    val assessmentMethod: String = "",
    val courseNo: String = "",
    val remoteCourseId: String = "",
    val lessonConfigId: String = "",
    val sourceWeekNumber: Int? = null,
    val subjectCategory: String = ""
) {
    /** Stable resolved subject category (explicit/online metadata first, fallback automatic classification). */
    val resolvedSubjectCategory: String
        get() = subjectCategory.ifBlank { CourseSubjectClassifier.resolveCategory(this) }
    val displayTypeName: String
        get() = typeName.ifBlank {
            when (eventType) {
                ScheduleEventType.COURSE -> if (source == CourseSource.SYNCED) "课务类" else tag.ifBlank { "课务类" }
                ScheduleEventType.EXAM -> "考务类"
                ScheduleEventType.OTHER -> tag.ifBlank { "其他事件" }
            }
        }

    val isMultiDay: Boolean
        get() = !startDate.isNullOrBlank() && !endDate.isNullOrBlank() && endDate > startDate

    /**
     * Normalized course identity strictly based on `title + location + teacher`, ignoring
     * leading/trailing whitespace, repeated spaces, and case differences.
     */
    val courseIdentityKey: String
        get() = buildCourseIdentityKey(title, location, teacher)

    /** Compatible fallback key when `teacher` is absent on one occurrence. */
    val courseIdentityKeyWithoutTeacher: String
        get() = "${normalizeIdentityPart(title)}|${normalizeIdentityPart(location)}"

    companion object {
        fun normalizeIdentityPart(raw: String): String =
            raw.trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)

        fun buildCourseIdentityKey(title: String, location: String, teacher: String): String =
            "${normalizeIdentityPart(title)}|${normalizeIdentityPart(location)}|${normalizeIdentityPart(teacher)}"

        fun formatWeeksCompact(weeks: List<Int>): String {
            val sorted = weeks.filter { it > 0 }.distinct().sorted()
            if (sorted.isEmpty()) return ""
            val ranges = mutableListOf<String>()
            var start = sorted.first()
            var prev = start
            for (i in 1 until sorted.size) {
                val cur = sorted[i]
                if (cur == prev + 1) {
                    prev = cur
                } else {
                    ranges.add(if (start == prev) "$start" else "$start-$prev")
                    start = cur
                    prev = cur
                }
            }
            ranges.add(if (start == prev) "$start" else "$start-$prev")
            return ranges.joinToString(", ")
        }
    }

    fun resolvedTimeRange(config: ScheduleTimeConfigState): Pair<Int, Int> {
        if (isAllDay) return 0 to (23 * 60 + 59)
        // Remote synced events with explicit times always prioritize their actual parsed start/end times
        if (usesCustomTime) {
            return startMinute to endMinute.coerceAtLeast(startMinute + 15)
        }
        if (startSection != null && endSection != null) {
            val mapped = config.timeForSectionRange(startSection, endSection)
            if (mapped != null) return mapped
        }
        return startMinute to endMinute.coerceAtLeast(startMinute + 15)
    }

    fun formattedTimeRange(config: ScheduleTimeConfigState): String {
        if (isAllDay) return "全天"
        val (s, e) = resolvedTimeRange(config)
        val sText = startTimeRaw?.takeIf { it.isNotBlank() } ?: ScheduleTimeConfig.formatMinute(s)
        val eText = endTimeRaw?.takeIf { it.isNotBlank() } ?: ScheduleTimeConfig.formatMinute(e)
        return "$sText - $eText"
    }

    fun formattedDateTimeSummary(config: ScheduleTimeConfigState): String {
        val sd = startDate?.takeIf { it.isNotBlank() }
        val ed = endDate?.takeIf { it.isNotBlank() } ?: sd
        if (sd == null) {
            return if (isAllDay) "全天" else formattedTimeRange(config)
        }
        return when {
            isAllDay && ed != null && ed != sd -> "$sd 至 $ed · 全天"
            isAllDay -> "$sd · 全天"
            ed != null && ed != sd -> {
                val sText = startTimeRaw?.takeIf { it.isNotBlank() } ?: ScheduleTimeConfig.formatMinute(startMinute)
                val eText = endTimeRaw?.takeIf { it.isNotBlank() } ?: ScheduleTimeConfig.formatMinute(endMinute)
                "$sd $sText 至 $ed $eText"
            }
            else -> "$sd · ${formattedTimeRange(config)}"
        }
    }

    fun durationMinutes(config: ScheduleTimeConfigState): Int {
        if (isAllDay) return 24 * 60
        val (s, e) = resolvedTimeRange(config)
        return (e - s).coerceAtLeast(15)
    }

    fun sectionLabel(config: ScheduleTimeConfigState): String {
        if (isAllDay) return "全天"
        if (startSection != null && endSection != null) {
            return if (startSection == endSection) "第 $startSection 节" else "$startSection-$endSection 节"
        }
        val (s, e) = resolvedTimeRange(config)
        return ScheduleTimeConfig.inferSectionSummary(s, e, config.sections)
    }

    fun isActiveInWeek(week: Int): Boolean {
        if (activeWeeks.isNotEmpty()) return week in activeWeeks
        return week in startWeek..endWeek
    }

    fun formattedWeekSummary(): String {
        if (activeWeeks.isNotEmpty()) {
            val compact = formatWeeksCompact(activeWeeks)
            val rangeHint = classWeek?.trim()?.takeIf { it.isNotEmpty() }
            return if (rangeHint != null && rangeHint != compact && !compact.contains(rangeHint)) {
                "第 $compact 周（原始范围：$rangeHint）"
            } else {
                "第 $compact 周"
            }
        }
        val rawRange = classWeek?.trim()?.takeIf { it.isNotEmpty() }
        if (rawRange != null) return "第 $rawRange 周"
        return if (startWeek == endWeek) "第 $startWeek 周" else "第 $startWeek - $endWeek 周"
    }

    val effectiveProviderId: String?
        get() = when (source) {
            CourseSource.SYNCED -> providerId?.takeIf { it.isNotBlank() } ?: ScheduleSchoolSource.CAMPUS_PORTAL.id
            else -> null
        }

    /**
     * Projects this course onto a specific [CalendarDayInfo].
     * - Events with explicit `startDate` (remote synced events) match strictly by real calendar date
     *   range `[startDate .. endDate]`, properly supporting single-day, cross-day, and all-day spans.
     * - Events without `startDate` (demo/manual recurring courses) match by `dayOfWeek` & `weekNumber`.
     */
    fun projectOntoDay(
        day: CalendarDayInfo,
        weekNumber: Int,
        config: ScheduleTimeConfigState
    ): DayCourseOccurrence? {
        val sd = startDate?.takeIf { it.isNotBlank() }
        if (sd != null) {
            val ed = endDate?.takeIf { it.isNotBlank() }?.takeIf { it >= sd } ?: sd
            val targetIso = day.isoDate
            if (targetIso < sd || targetIso > ed) return null

            if (isAllDay) {
                val spanLabel = when {
                    sd == ed -> null
                    targetIso == sd -> "第1天"
                    targetIso == ed -> "最后1天"
                    else -> "持续中"
                }
                return DayCourseOccurrence(
                    course = this,
                    day = day,
                    renderAsAllDay = true,
                    startMinuteOnDay = 0,
                    endMinuteOnDay = 23 * 60 + 59,
                    spanPositionLabel = spanLabel
                )
            }

            if (sd == ed) {
                val (s, e) = resolvedTimeRange(config)
                return DayCourseOccurrence(
                    course = this,
                    day = day,
                    renderAsAllDay = false,
                    startMinuteOnDay = s,
                    endMinuteOnDay = e
                )
            }

            // Multi-day timed event: split cleanly across start day / middle full days / end day
            val firstDayMinute = config.sections.firstOrNull()?.startMinute ?: (8 * 60)
            val lastDayMinute = config.sections.lastOrNull()?.endMinute ?: (21 * 60)
            return when (targetIso) {
                sd -> DayCourseOccurrence(
                    course = this,
                    day = day,
                    renderAsAllDay = false,
                    startMinuteOnDay = startMinute,
                    endMinuteOnDay = maxOf(lastDayMinute, startMinute + 45).coerceAtMost(23 * 60 + 55),
                    spanPositionLabel = "跨天开始"
                )

                ed -> {
                    if (endMinute <= firstDayMinute) {
                        DayCourseOccurrence(
                            course = this,
                            day = day,
                            renderAsAllDay = true,
                            startMinuteOnDay = 0,
                            endMinuteOnDay = endMinute.coerceAtLeast(15),
                            spanPositionLabel = "跨天结束"
                        )
                    } else {
                        DayCourseOccurrence(
                            course = this,
                            day = day,
                            renderAsAllDay = false,
                            startMinuteOnDay = minOf(firstDayMinute, (endMinute - 30).coerceAtLeast(0)),
                            endMinuteOnDay = endMinute.coerceAtLeast(firstDayMinute + 15),
                            spanPositionLabel = "跨天结束"
                        )
                    }
                }

                else -> DayCourseOccurrence(
                    course = this,
                    day = day,
                    renderAsAllDay = true,
                    startMinuteOnDay = 0,
                    endMinuteOnDay = 23 * 60 + 59,
                    spanPositionLabel = "跨天持续"
                )
            }
        }

        // Recurring manual/demo course without fixed calendar date
        if (dayOfWeek != day.dayOfWeek || !isActiveInWeek(weekNumber)) return null
        val (s, e) = resolvedTimeRange(config)
        return DayCourseOccurrence(
            course = this,
            day = day,
            renderAsAllDay = isAllDay,
            startMinuteOnDay = s,
            endMinuteOnDay = e
        )
    }
}

@Immutable
data class CalendarDayInfo(
    val year: Int,
    val month: Int, // 1..12
    val dayOfMonth: Int,
    val dayOfWeek: Int, // 1 = Mon .. 7 = Sun
    val isToday: Boolean
) {
    val isoDate: String
        get() = String.format(Locale.US, "%04d-%02d-%02d", year, month, dayOfMonth)

    val weekdayShort: String
        get() = WeekdayShortNames[(dayOfWeek - 1).coerceIn(0, 6)]

    val weekdaySingle: String
        get() = WeekdaySingleNames[(dayOfWeek - 1).coerceIn(0, 6)]
}

val WeekdayShortNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
val WeekdaySingleNames = listOf("一", "二", "三", "四", "五", "六", "日")

@Immutable
data class CourseColorStyle(
    val solidFill: Color,
    val solidTitle: Color,
    val solidSubtitle: Color,
    val accent: Color
)

object CoursePalette {
    val swatchNames = listOf(
        "晴空蓝", "靛青紫", "青碧绿", "暖阳橙",
        "绯樱红", "森翠绿", "湖水青", "琥珀黄",
        "梅子紫", "珊瑚粉", "橄榄青", "墨海蓝"
    )

    val swatchHexes = listOf(
        "#3A82F6", "#6E5CE6", "#149E92", "#EC8020",
        "#E5456A", "#2CA858", "#0EA5E9", "#D98A16",
        "#A855F7", "#F05656", "#65A30D", "#3F51B5"
    )

    private val lightStyles = listOf(
        CourseColorStyle(Color(0xFF3A82F6), Color.White, Color(0xFFEAF2FF), Color(0xFF2574F5)),
        CourseColorStyle(Color(0xFF6E5CE6), Color.White, Color(0xFFF0EDFF), Color(0xFF6652E3)),
        CourseColorStyle(Color(0xFF149E92), Color.White, Color(0xFFE0F9F6), Color(0xFF009B8E)),
        CourseColorStyle(Color(0xFFEC8020), Color.White, Color(0xFFFFF2E4), Color(0xFFE67817)),
        CourseColorStyle(Color(0xFFE5456A), Color.White, Color(0xFFFFE8EE), Color(0xFFE0345B)),
        CourseColorStyle(Color(0xFF2CA858), Color.White, Color(0xFFE5FAEC), Color(0xFF1FA64C)),
        CourseColorStyle(Color(0xFF0EA5E9), Color.White, Color(0xFFE3F6FF), Color(0xFF0284C7)),
        CourseColorStyle(Color(0xFFD98A16), Color.White, Color(0xFFFFF4E0), Color(0xFFC47A0E)),
        CourseColorStyle(Color(0xFFA855F7), Color.White, Color(0xFFF5EAFF), Color(0xFF9333EA)),
        CourseColorStyle(Color(0xFFF05656), Color.White, Color(0xFFFFEBEB), Color(0xFFDC3E3E)),
        CourseColorStyle(Color(0xFF65A30D), Color.White, Color(0xFFF0FAD9), Color(0xFF4D7C0F)),
        CourseColorStyle(Color(0xFF3F51B5), Color.White, Color(0xFFE8ECFF), Color(0xFF3344A5))
    )

    private val darkStyles = listOf(
        CourseColorStyle(Color(0xFF2258AD), Color(0xFFF2F7FF), Color(0xFFC4DBFF), Color(0xFF4D94FF)),
        CourseColorStyle(Color(0xFF473A9E), Color(0xFFF5F3FF), Color(0xFFD2CBFF), Color(0xFF8C7DFF)),
        CourseColorStyle(Color(0xFF126E66), Color(0xFFEBFAF8), Color(0xFFB3EAE4), Color(0xFF2CC7BA)),
        CourseColorStyle(Color(0xFFA85411), Color(0xFFFFF5EB), Color(0xFFFFD8B5), Color(0xFFFF9B42)),
        CourseColorStyle(Color(0xFFA32645), Color(0xFFFFF0F4), Color(0xFFFFC5D4), Color(0xFFFF5C80)),
        CourseColorStyle(Color(0xFF1D733B), Color(0xFFEDFAF1), Color(0xFFBBEBC9), Color(0xFF3CD16C)),
        CourseColorStyle(Color(0xFF0C6B99), Color(0xFFEBF8FF), Color(0xFFB8E6FF), Color(0xFF38BDF8)),
        CourseColorStyle(Color(0xFF965E0E), Color(0xFFFFF7EB), Color(0xFFFFDFB0), Color(0xFFF5B041)),
        CourseColorStyle(Color(0xFF6E32A8), Color(0xFFF8F0FF), Color(0xFFDEC4FF), Color(0xFFC084FC)),
        CourseColorStyle(Color(0xFFA83232), Color(0xFFFFF0F0), Color(0xFFFFC7C7), Color(0xFFFF7070)),
        CourseColorStyle(Color(0xFF446E09), Color(0xFFF3FCEB), Color(0xFFCFEBA8), Color(0xFF84CC16)),
        CourseColorStyle(Color(0xFF2A3780), Color(0xFFEEF1FF), Color(0xFFC2CBFF), Color(0xFF6E80E8))
    )

    fun styleFor(index: Int, isDark: Boolean): CourseColorStyle {
        val list = if (isDark) darkStyles else lightStyles
        val safeIdx = ((index % list.size) + list.size) % list.size
        return list[safeIdx]
    }

    fun swatchIndexForHex(hex: String?): Int {
        val clean = normalizeHex(hex) ?: return -1
        return swatchHexes.indexOfFirst { it.equals(clean, ignoreCase = true) }
    }

    fun normalizeHex(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (!clean.startsWith("#")) return null
        val digits = clean.removePrefix("#")
        if (digits.length != 6 && digits.length != 8) return null
        if (digits.toLongOrNull(16) == null) return null
        val rgb = if (digits.length == 8) digits.substring(2) else digits
        return "#${rgb.uppercase(Locale.US)}"
    }

    fun styleForHex(hex: String?, isDark: Boolean): CourseColorStyle? {
        val idx = swatchIndexForHex(hex)
        if (idx >= 0) return styleFor(idx, isDark)
        val parsed = parseHexColor(hex) ?: return null
        val fill = if (isDark) darkenForDarkMode(parsed) else parsed
        return CourseColorStyle(
            solidFill = fill,
            solidTitle = Color.White,
            solidSubtitle = Color.White.copy(alpha = 0.88f),
            accent = parsed
        )
    }

    /**
     * Resolves card color style strictly respecting per-title color configuration:
     * 1. [resolvedTitleHex] (user custom color > stable per-title auto color)
     * 2. Remote `color` hex fallback
     * 3. Indexed palette fallback
     *
     * Note: Course type (`课务类` / `考务类`) is displayed independently via explicit badges and
     * structural indicators — never reliant on color alone.
     */
    fun styleForCourse(
        course: CourseItem,
        isDark: Boolean,
        resolvedTitleHex: String? = null
    ): CourseColorStyle {
        styleForHex(resolvedTitleHex, isDark)?.let { return it }
        styleForHex(course.remoteColorHex, isDark)?.let { return it }
        return styleFor(course.colorIndex, isDark)
    }

    internal fun parseHexColor(raw: String?): Color? {
        val clean = raw?.trim().orEmpty()
        if (!clean.startsWith("#")) return null
        val hex = clean.removePrefix("#")
        val value = hex.toLongOrNull(16) ?: return null
        return when (hex.length) {
            6 -> Color((0xFF000000L or value).toInt())
            8 -> Color(value.toInt())
            else -> null
        }
    }

    private fun darkenForDarkMode(color: Color): Color = Color(
        red = (color.red * 0.68f).coerceIn(0f, 1f),
        green = (color.green * 0.68f).coerceIn(0f, 1f),
        blue = (color.blue * 0.68f).coerceIn(0f, 1f),
        alpha = 1f
    )
}

object ScheduleDateUtils {
    fun todayDayOfWeek(): Int {
        val cal = Calendar.getInstance()
        return calendarDayToIso(cal.get(Calendar.DAY_OF_WEEK))
    }

    fun currentTimeMinutes(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    fun weekDaysForOffset(weekOffset: Int): List<CalendarDayInfo> {
        val today = Calendar.getInstance()
        val todayYear = today.get(Calendar.YEAR)
        val todayMonth = today.get(Calendar.MONTH)
        val todayDay = today.get(Calendar.DAY_OF_MONTH)

        val monday = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            val iso = calendarDayToIso(get(Calendar.DAY_OF_WEEK))
            add(Calendar.DAY_OF_MONTH, -(iso - 1) + weekOffset * 7)
        }

        return (0..6).map { offset ->
            val d = (monday.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, offset) }
            CalendarDayInfo(
                year = d.get(Calendar.YEAR),
                month = d.get(Calendar.MONTH) + 1,
                dayOfMonth = d.get(Calendar.DAY_OF_MONTH),
                dayOfWeek = offset + 1,
                isToday = d.get(Calendar.YEAR) == todayYear &&
                    d.get(Calendar.MONTH) == todayMonth &&
                    d.get(Calendar.DAY_OF_MONTH) == todayDay
            )
        }
    }

    fun formatMonthYear(days: List<CalendarDayInfo>): String {
        val first = days.first()
        val last = days.last()
        return if (first.year == last.year && first.month == last.month) {
            "${first.year}年${first.month}月"
        } else if (first.year == last.year) {
            "${first.year}年${first.month}-${last.month}月"
        } else {
            "${first.year}年${first.month}月"
        }
    }

    fun formatWeekRange(days: List<CalendarDayInfo>): String {
        val first = days.first()
        val last = days.last()
        return "${first.month}/${first.dayOfMonth} - ${last.month}/${last.dayOfMonth}"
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
}

/**
 * Single shared source of truth for BOTH Traditional Schedule View and Weekly Calendar View.
 */
@Stable
class ScheduleUiState(
    val timeConfig: ScheduleTimeConfigState,
    private val onCoursesMutated: ((List<CourseItem>) -> Unit)? = null
) {
    val courses = mutableStateListOf<CourseItem>().apply {
        addAll(initialDemoCourses())
    }

    /**
     * User-customized per-title colors (`normalizedTitle -> #RRGGBB`).
     * Highest priority — NEVER overwritten by remote sync, restart, or week switching.
     */
    val userTitleColors = mutableStateMapOf<String, String>()

    /**
     * Stable auto-assigned per-title colors (`normalizedTitle -> #RRGGBB`).
     * Ensures identical titles share one color across days/weeks while distinct titles get distinct colors.
     */
    val autoTitleColors = mutableStateMapOf<String, String>()

    /**
     * Permanently flips to true once the first verified non-empty remote timetable sync succeeds.
     * Persisted in ScheduleLocalStore so preset demo courses NEVER regenerate after restarts or recompositions.
     */
    var demoCoursesCleared by mutableStateOf(false)
        private set

    /** User-selected school schedule source (defaults to existing Portal Zhixing portal). */
    var activeSchoolSource by mutableStateOf(ScheduleSchoolSource.CAMPUS_PORTAL)
        private set

    /** User-configured current teaching week (for `weekOffset == 0`), never derived from calendar week. */
    var baseTeachingWeek by mutableIntStateOf(ScheduleTimeConfig.BASE_CURRENT_WEEK)
        private set

    var weekOffset by mutableIntStateOf(0)
        private set

    /** Tracks last week navigation direction (+1 forward, -1 backward, 0 jump/reset) for smooth title relay. */
    var lastWeekChangeDirection by mutableIntStateOf(0)
        private set

    var selectedDayOfWeek by mutableIntStateOf(ScheduleDateUtils.todayDayOfWeek())
        private set

    init {
        ensureTitleColorsAssigned(courses)
    }

    val currentWeekNumber: Int
        get() = (baseTeachingWeek + weekOffset).coerceIn(1, MAX_TEACHING_WEEK)

    val weekDays: List<CalendarDayInfo>
        get() = ScheduleDateUtils.weekDaysForOffset(weekOffset)

    val isCurrentWeek: Boolean
        get() = weekOffset == 0

    /**
     * Courses visible under the currently selected [activeSchoolSource]:
     * - Always includes all user [CourseSource.MANUAL] courses (and [CourseSource.DEMO] before first sync).
     * - Includes ONLY [CourseSource.SYNCED] courses belonging to [activeSchoolSource], strictly
     *   isolating data across different schools without deleting any other school's cached data.
     */
    val visibleCourses: List<CourseItem>
        get() = courses.filter { item ->
            when (item.source) {
                CourseSource.SYNCED -> item.effectiveProviderId == activeSchoolSource.id
                CourseSource.MANUAL, CourseSource.DEMO -> true
            }
        }

    fun selectSchoolSource(source: ScheduleSchoolSource) {
        if (activeSchoolSource == source) return
        activeSchoolSource = source
        onCoursesMutated?.invoke(courses.toList())
    }

    fun applyBaseTeachingWeek(week: Int) {
        val clamped = week.coerceIn(1, MAX_TEACHING_WEEK)
        if (baseTeachingWeek == clamped && weekOffset == 0) return
        val prevDisplayed = currentWeekNumber
        baseTeachingWeek = clamped
        weekOffset = 0
        lastWeekChangeDirection = when {
            clamped > prevDisplayed -> 1
            clamped < prevDisplayed -> -1
            else -> 0
        }
        onCoursesMutated?.invoke(courses.toList())
    }

    /**
     * Projects all matching courses onto [day] (supporting exact calendar dates, multi-day spans,
     * all-day events, teaching-week matched courses, and recurring manual/demo courses) for
     * consistent display across both views.
     */
    fun occurrencesForDay(day: CalendarDayInfo, weekNumber: Int = currentWeekNumber): List<DayCourseOccurrence> {
        return visibleCourses
            .mapNotNull { it.projectOntoDay(day, weekNumber, timeConfig) }
            .sortedWith(
                compareBy<DayCourseOccurrence> { !it.renderAsAllDay }
                    .thenBy { it.startMinuteOnDay }
                    .thenBy { it.course.title }
            )
    }

    fun coursesForDay(dayOfWeek: Int): List<CourseItem> {
        val day = weekDays[(dayOfWeek - 1).coerceIn(0, 6)]
        return occurrencesForDay(day, currentWeekNumber).map { it.course }
    }

    fun goToPreviousWeek() {
        if (currentWeekNumber > 1) {
            lastWeekChangeDirection = -1
            weekOffset -= 1
        }
    }

    fun goToNextWeek() {
        if (currentWeekNumber < MAX_TEACHING_WEEK) {
            lastWeekChangeDirection = 1
            weekOffset += 1
        }
    }

    fun jumpToToday() {
        lastWeekChangeDirection = when {
            weekOffset > 0 -> -1
            weekOffset < 0 -> 1
            else -> 0
        }
        weekOffset = 0
        selectedDayOfWeek = ScheduleDateUtils.todayDayOfWeek()
    }

    fun selectDay(dayOfWeek: Int) {
        selectedDayOfWeek = dayOfWeek.coerceIn(1, 7)
    }

    fun resolveColorHexFor(course: CourseItem): String {
        val key = normalizeTitleKey(course.title)
        userTitleColors[key]?.let { return it }
        autoTitleColors[key]?.let { return it }
        val fallbackIdx = ((course.colorIndex % CoursePalette.swatchHexes.size) + CoursePalette.swatchHexes.size) % CoursePalette.swatchHexes.size
        return CoursePalette.swatchHexes[fallbackIdx]
    }

    fun resolveColorStyleFor(course: CourseItem, isDark: Boolean): CourseColorStyle {
        return CoursePalette.styleForCourse(
            course = course,
            isDark = isDark,
            resolvedTitleHex = resolveColorHexFor(course)
        )
    }

    fun hasUserCustomColor(title: String): Boolean =
        userTitleColors.containsKey(normalizeTitleKey(title))

    /**
     * Sets a user-chosen color for all courses matching [title] (across all days & weeks).
     * Persisted immediately and NEVER overwritten by future remote syncs.
     */
    fun setUserColorForTitle(title: String, colorHex: String) {
        val key = normalizeTitleKey(title)
        val normalized = CoursePalette.normalizeHex(colorHex) ?: return
        userTitleColors[key] = normalized
        val swatchIdx = CoursePalette.swatchIndexForHex(normalized)
        if (swatchIdx >= 0) {
            for (i in courses.indices) {
                if (normalizeTitleKey(courses[i].title) == key) {
                    courses[i] = courses[i].copy(colorIndex = swatchIdx)
                }
            }
        }
        onCoursesMutated?.invoke(courses.toList())
    }

    fun clearUserColorForTitle(title: String) {
        val key = normalizeTitleKey(title)
        if (userTitleColors.remove(key) != null) {
            onCoursesMutated?.invoke(courses.toList())
        }
    }

    /**
     * Guarantees every distinct course `title` has a stable color in [autoTitleColors] while
     * never overwriting [userTitleColors] or existing [autoTitleColors] assignments.
     */
    fun ensureTitleColorsAssigned(items: List<CourseItem>) {
        val usageCounts = mutableMapOf<String, Int>()
        CoursePalette.swatchHexes.forEach { usageCounts[it] = 0 }
        (autoTitleColors.values + userTitleColors.values).forEach { hex ->
            val norm = CoursePalette.normalizeHex(hex) ?: return@forEach
            usageCounts[norm] = (usageCounts[norm] ?: 0) + 1
        }

        items.forEach { item ->
            val key = normalizeTitleKey(item.title)
            if (key.isEmpty()) return@forEach
            if (userTitleColors.containsKey(key) || autoTitleColors.containsKey(key)) return@forEach

            // On first import of a title, optionally adopt remote API color if valid & not overused
            val remoteHex = CoursePalette.normalizeHex(item.remoteColorHex)
            val chosenHex = if (remoteHex != null && (usageCounts[remoteHex] ?: 0) == 0) {
                remoteHex
            } else {
                // Pick the least-used distinct swatch so adjacent courses stay visually distinguishable
                CoursePalette.swatchHexes.minByOrNull { usageCounts[it] ?: 0 }
                    ?: CoursePalette.swatchHexes.first()
            }
            autoTitleColors[key] = chosenHex
            usageCounts[chosenHex] = (usageCounts[chosenHex] ?: 0) + 1
        }
    }

    fun addCourse(course: CourseItem) {
        val added = course.copy(source = CourseSource.MANUAL)
        courses.add(added)
        ensureTitleColorsAssigned(listOf(added))
        onCoursesMutated?.invoke(courses.toList())
    }

    fun updateCourse(updated: CourseItem) {
        val index = courses.indexOfFirst { it.id == updated.id }
        val normalized = updated.copy(source = CourseSource.MANUAL)
        if (index >= 0) {
            courses[index] = normalized
        } else {
            courses.add(normalized)
        }
        ensureTitleColorsAssigned(listOf(normalized))
        onCoursesMutated?.invoke(courses.toList())
    }

    fun deleteCourse(id: String) {
        courses.removeAll { it.id == id }
        onCoursesMutated?.invoke(courses.toList())
    }

    fun replaceFromPersistence(
        saved: List<CourseItem>,
        demoCleared: Boolean = false,
        savedUserColors: Map<String, String> = emptyMap(),
        savedAutoColors: Map<String, String> = emptyMap(),
        savedSchoolSource: ScheduleSchoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
        savedBaseTeachingWeek: Int = ScheduleTimeConfig.BASE_CURRENT_WEEK
    ) {
        activeSchoolSource = savedSchoolSource
        baseTeachingWeek = savedBaseTeachingWeek.coerceIn(1, MAX_TEACHING_WEEK)
        if (savedUserColors.isNotEmpty()) {
            userTitleColors.clear()
            savedUserColors.forEach { (k, v) ->
                CoursePalette.normalizeHex(v)?.let { userTitleColors[k] = it }
            }
        }
        if (savedAutoColors.isNotEmpty()) {
            autoTitleColors.clear()
            savedAutoColors.forEach { (k, v) ->
                CoursePalette.normalizeHex(v)?.let { autoTitleColors[k] = it }
            }
        }
        val effectiveCleared = demoCleared || saved.any { it.source == CourseSource.SYNCED }
        demoCoursesCleared = effectiveCleared
        if (effectiveCleared) {
            courses.clear()
            courses.addAll(saved.filterNot { it.source == CourseSource.DEMO })
        } else if (saved.isNotEmpty()) {
            courses.clear()
            courses.addAll(saved)
        }
        ensureTitleColorsAssigned(courses)
    }

    /**
     * Atomic, idempotent, school-isolated merge of verified remote synced courses:
     * - Strictly isolates data by [providerId]: synced courses from OTHER schools are NEVER touched.
     * - Strictly preserves 100% of user [CourseSource.MANUAL] courses.
     * - When [succeededMonthKeys] is non-empty and [fullRangeSucceeded] is true (month-window sync),
     *   replaces old synced events for [providerId] inside those months while keeping outside months.
     * - When [replaceAllForProvider] is true and [fullRangeSucceeded] is true (full-term curriculum sync),
     *   replaces old synced events belonging ONLY to [providerId].
     * - Rejects empty or invalid batches without modifying existing courses or [demoCoursesCleared].
     * - On first valid batch, permanently clears ALL [CourseSource.DEMO] courses across all weeks.
     */
    fun mergeSyncedCourses(
        incoming: List<CourseItem>,
        succeededMonthKeys: Set<String> = emptySet(),
        succeededWeeks: Set<Int> = emptySet(),
        fullRangeSucceeded: Boolean = true,
        providerId: String = ScheduleSchoolSource.CAMPUS_PORTAL.id,
        replaceAllForProvider: Boolean = false
    ): Int {
        val validIncoming = incoming.filter(::isValidSyncedCourse)
        if (validIncoming.isEmpty()) return 0

        val manualCourses = courses.filter { it.source == CourseSource.MANUAL }
        val otherProviderSynced = courses.filter {
            it.source == CourseSource.SYNCED && it.effectiveProviderId != providerId
        }
        val targetProviderSynced = courses.filter {
            it.source == CourseSource.SYNCED && it.effectiveProviderId == providerId
        }

        val mergedSyncedByKey = LinkedHashMap<String, CourseItem>()

        targetProviderSynced.forEach { item ->
            val inReplacedMonthWindow = fullRangeSucceeded &&
                succeededMonthKeys.isNotEmpty() &&
                item.sourceMonthKey != null &&
                item.sourceMonthKey in succeededMonthKeys
            val inReplacedWeekWindow = succeededWeeks.isNotEmpty() &&
                item.sourceWeekNumber != null &&
                item.sourceWeekNumber in succeededWeeks
            val replacedByFullProviderSync = fullRangeSucceeded && replaceAllForProvider
            if (!inReplacedMonthWindow && !inReplacedWeekWindow && !replacedByFullProviderSync) {
                mergedSyncedByKey[syncKeyOf(item)] = item
            }
        }

        validIncoming.forEach { raw ->
            val keepCustomTime = raw.usesCustomTime || raw.startSection == null
            val syncedItem = raw.copy(
                source = CourseSource.SYNCED,
                providerId = providerId,
                usesCustomTime = keepCustomTime
            )
            val key = syncKeyOf(syncedItem)
            val prev = mergedSyncedByKey[key]
            mergedSyncedByKey[key] = if (prev != null) {
                syncedItem.copy(id = prev.id)
            } else {
                syncedItem
            }
        }

        demoCoursesCleared = true
        courses.clear()
        courses.addAll(manualCourses)
        courses.addAll(otherProviderSynced)
        courses.addAll(mergedSyncedByKey.values)
        // Assign stable colors for newly imported titles while strictly preserving all user custom colors
        ensureTitleColorsAssigned(courses)
        onCoursesMutated?.invoke(courses.toList())
        return validIncoming.size
    }

    companion object {
        const val MAX_TEACHING_WEEK = 30

        fun normalizeTitleKey(title: String): String = title.trim().lowercase(Locale.US)
        fun isValidSyncedCourse(course: CourseItem): Boolean {
            if (course.title.isBlank() || course.dayOfWeek !in 1..7) return false
            if (course.isAllDay) return true
            if (course.isMultiDay) return course.startMinute in 0 until 24 * 60 && course.endMinute in 0..24 * 60
            return course.startMinute in 0 until 24 * 60 &&
                course.endMinute > course.startMinute &&
                course.endMinute <= 24 * 60
        }

        /**
         * Stable school-scoped deduplication key:
         * - Always prefixed with `providerId` so different schools never collide on ID or title.
         * - Primary: remote `eventId` / composite remote key (when non-null & non-blank).
         * - Fallback: composite `(userId, title, location, startDate, startTime, endDate, endTime, allDay, dayOfWeek, activeWeeks)`.
         */
        fun syncKeyOf(course: CourseItem): String {
            val prov = course.providerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: ScheduleSchoolSource.CAMPUS_PORTAL.id
            val rid = course.remoteId?.trim().orEmpty()
            if (rid.isNotEmpty() && !rid.equals("null", ignoreCase = true)) {
                return "$prov|eid:$rid"
            }
            val uid = course.userId?.trim().orEmpty()
            val t = course.title.trim().lowercase()
            val loc = course.location.trim().lowercase()
            val sd = course.startDate.orEmpty()
            val ed = course.endDate.orEmpty()
            val st = course.startTimeRaw ?: course.startMinute.toString()
            val et = course.endTimeRaw ?: course.endMinute.toString()
            val weeks = if (course.activeWeeks.isNotEmpty()) course.activeWeeks.joinToString(",") else ""
            return "$prov|fb:$uid|$t|$loc|$sd|$st|$ed|$et|${course.isAllDay}|${course.dayOfWeek}|$weeks"
        }
    }
}

@Composable
fun rememberScheduleUiState(
    timeConfig: ScheduleTimeConfigState = rememberScheduleTimeConfigState()
): ScheduleUiState {
    return remember(timeConfig) { ScheduleUiState(timeConfig) }
}

private fun initialDemoCourses(): List<CourseItem> = listOf(
    CourseItem("c1", "高等数学 A", "教三 204", "张教授", 1, 8 * 60, 9 * 60 + 40, startSection = 1, endSection = 2, usesCustomTime = false, 1, 18, "必修", 0, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c2", "操作系统原理", "教一 108", "陈教授", 1, 14 * 60, 15 * 60 + 40, startSection = 5, endSection = 6, usesCustomTime = false, 1, 16, "必修", 3, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c3", "线代研讨", "理学 B202", "刘助教", 1, 19 * 60, 20 * 60 + 40, startSection = 9, endSection = 10, usesCustomTime = false, 1, 16, "研讨", 5, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c4", "计算机图形学", "实验 402", "李副教授", 2, 10 * 60 + 10, 11 * 60 + 50, startSection = 3, endSection = 4, usesCustomTime = false, 1, 18, "核心", 1, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c5", "交互设计工作室", "设计 B301", "王讲师", 2, 14 * 60, 16 * 60 + 30, startSection = null, endSection = null, usesCustomTime = true, 1, 18, "实践", 2, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c6", "高等数学 A", "教三 204", "张教授", 3, 8 * 60, 9 * 60 + 40, startSection = 1, endSection = 2, usesCustomTime = false, 1, 18, "必修", 0, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c7", "计算机图形学", "实验 402", "李副教授", 3, 10 * 60 + 10, 11 * 60 + 50, startSection = 3, endSection = 4, usesCustomTime = false, 1, 18, "核心", 1, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c8", "移动交互设计", "设计 B301", "王讲师", 3, 14 * 60, 15 * 60 + 40, startSection = 5, endSection = 6, usesCustomTime = false, 1, 18, "实践", 2, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c9", "操作系统原理", "教一 108", "陈教授", 3, 16 * 60 + 10, 17 * 60 + 50, startSection = 7, endSection = 8, usesCustomTime = false, 1, 18, "必修", 3, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c10", "机器学习导论", "图西报告厅", "周研究员", 3, 19 * 60, 20 * 60 + 40, startSection = 9, endSection = 10, usesCustomTime = false, 8, 16, "选修", 4, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c11", "数据结构实践", "计算 305", "赵副教授", 4, 8 * 60 + 55, 11 * 60 + 50, startSection = 2, endSection = 4, usesCustomTime = false, 1, 16, "实验", 5, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c12", "人机交互讲座", "工科 101", "吴教授", 4, 16 * 60 + 10, 17 * 60 + 50, startSection = 7, endSection = 8, usesCustomTime = false, 10, 14, "讲座", 4, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c13", "高等数学 A", "教三 204", "张教授", 5, 8 * 60, 9 * 60 + 40, startSection = 1, endSection = 2, usesCustomTime = false, 1, 18, "必修", 0, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c14", "软件工程架构", "信息 506", "孙教授", 5, 10 * 60 + 10, 11 * 60 + 50, startSection = 3, endSection = 4, usesCustomTime = false, 1, 18, "核心", 2, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c15", "操作系统实验", "系统 209", "陈教授", 5, 14 * 60, 16 * 60 + 30, startSection = null, endSection = null, usesCustomTime = true, 1, 16, "实验", 3, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c16", "开源项目实践", "创客 2F", "导师团", 6, 10 * 60 + 10, 11 * 60 + 50, startSection = 3, endSection = 4, usesCustomTime = false, 11, 15, "选修", 1, CourseSource.DEMO, typeName = "课务类"),
    CourseItem("c17", "视觉评审复盘", "设计 104", "王讲师", 7, 14 * 60, 15 * 60 + 40, startSection = 5, endSection = 6, usesCustomTime = false, 12, 16, "实践", 4, CourseSource.DEMO, typeName = "课务类")
)

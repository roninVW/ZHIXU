package com.zhixu.app.data.schedule

import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.SectionSlot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin

data class PortalMappedTimeConfig(
    val sections: List<SectionSlot>,
    val defaultBreakMinutes: Int,
    val afternoonBoundaryMinute: Int,
    val eveningBoundaryMinute: Int,
    val analyzedCourseCount: Int,
    val acceptedBlockCount: Int,
    val ignoredOutlierCount: Int,
    val summary: String
) {
    fun toSnapshot(syncedAtMillis: Long = System.currentTimeMillis()): SchoolTimeConfigSnapshot =
        SchoolTimeConfigSnapshot(
            schoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
            sections = sections,
            defaultBreakMinutes = defaultBreakMinutes,
            afternoonBoundaryMinute = afternoonBoundaryMinute,
            eveningBoundaryMinute = eveningBoundaryMinute,
            origin = TimeConfigOrigin.AUTO_MAPPED,
            lastSyncedAtMillis = syncedAtMillis,
            mappingSummary = summary
        )
}

/**
 * Automatic section timetable inference for Campus Portal (企业微信门户, `portal.example.edu.cn`).
 *
 * Rules:
 * 1. Inspects ONLY genuine course-type events (`ScheduleEventType.COURSE`), explicitly excluding
 *    exam events (`ScheduleEventType.EXAM`), other events (`ScheduleEventType.OTHER`), all-day,
 *    and multi-day spans — never guessing event category by title!
 * 2. Standard 100-minute (`1h 40m`) Portal class blocks map strictly to:
 *      - Section 1: 45 minutes (`start .. start + 45`)
 *      - Break: 10 minutes (`start + 45 .. start + 55`)
 *      - Section 2: 45 minutes (`end - 45 .. end`)
 *    Example: `08:20 - 10:00` -> `08:20 - 09:05` (Section 1) + `09:15 - 10:00` (Section 2).
 * 3. Cross-validates across multiple course records by block frequency so a single anomalous
 *    record cannot corrupt the school's consensus timetable.
 * 4. Derives exact start/end times solely from observed course data (never hardcoding `08:00`).
 * 5. Pure read-only derivation: NEVER alters any original [CourseItem]'s `startMinute`/`endMinute`
 *    and NEVER splits any course item into multiple cards.
 */
object PortalTimeConfigMapper {
    const val STANDARD_SECTION_MINUTES = 45
    const val STANDARD_BREAK_MINUTES = 10
    const val STANDARD_DOUBLE_BLOCK_MINUTES = 100 // 45 + 10 + 45

    private data class CandidateBlock(
        val startMinute: Int,
        val endMinute: Int,
        val frequency: Int,
        val derivedSlots: List<Pair<Int, Int>>,
        val isExactStandardDouble: Boolean
    )

    fun inferFromCourses(courses: List<CourseItem>): PortalMappedTimeConfig? {
        // 1. Strictly filter genuine Portal 课务类 courses (NEVER include 考务类 or 其他事件!)
        val courseTypeEvents = courses.filter { item ->
            val isPzhOrSynced = item.providerId == null ||
                item.providerId == ScheduleSchoolSource.CAMPUS_PORTAL.id
            isPzhOrSynced &&
                item.source == CourseSource.SYNCED &&
                item.eventType == ScheduleEventType.COURSE &&
                !item.isAllDay &&
                !item.isMultiDay &&
                item.startMinute in (6 * 60)..(22 * 60) &&
                item.endMinute > item.startMinute &&
                item.endMinute <= 23 * 60 + 55
        }
        if (courseTypeEvents.isEmpty()) return null

        // 2. Group identical (startMinute, endMinute) windows and derive candidate section slots
        val grouped = courseTypeEvents.groupingBy { it.startMinute to it.endMinute }.eachCount()
        val candidates = mutableListOf<CandidateBlock>()
        var nonStandardIgnored = 0

        for ((window, freq) in grouped) {
            val (start, end) = window
            val slots = decomposeCourseBlock(start, end)
            if (slots == null) {
                nonStandardIgnored += freq
                continue
            }
            candidates.add(
                CandidateBlock(
                    startMinute = start,
                    endMinute = end,
                    frequency = freq,
                    derivedSlots = slots,
                    isExactStandardDouble = (end - start) == STANDARD_DOUBLE_BLOCK_MINUTES
                )
            )
        }
        if (candidates.isEmpty()) return null

        // 3. Multi-course cross-validation: prioritize higher-frequency consensus blocks & exact 100-min blocks
        val prioritized = candidates.sortedWith(
            compareByDescending<CandidateBlock> { it.frequency }
                .thenByDescending { it.isExactStandardDouble }
                .thenByDescending { it.derivedSlots.size }
                .thenBy { it.startMinute }
        )

        val acceptedBlocks = mutableListOf<CandidateBlock>()
        var overlapOutliers = nonStandardIgnored

        for (candidate in prioritized) {
            val overlapsAccepted = acceptedBlocks.any { existing ->
                candidate.startMinute < existing.endMinute && candidate.endMinute > existing.startMinute
            }
            if (overlapsAccepted) {
                overlapOutliers += candidate.frequency
                continue
            }
            acceptedBlocks.add(candidate)
        }

        if (acceptedBlocks.isEmpty()) return null

        // 4. Flatten accepted blocks in chronological order into numbered SectionSlots (1..N)
        val chronologicalSlots = acceptedBlocks
            .sortedBy { it.startMinute }
            .flatMap { it.derivedSlots }
            .sortedBy { it.first }

        // Final non-overlap guard on individual sections
        val cleanPairs = mutableListOf<Pair<Int, Int>>()
        for ((s, e) in chronologicalSlots) {
            val prev = cleanPairs.lastOrNull()
            if (prev == null || s >= prev.second) {
                cleanPairs.add(s to e)
            }
        }
        if (cleanPairs.size < 2) return null

        val numberedSections = cleanPairs.mapIndexed { idx, (s, e) ->
            SectionSlot(section = idx + 1, startMinute = s, endMinute = e)
        }
        val (afternoonBoundary, eveningBoundary) = ScheduleTimeConfigState.inferPeriodBoundaries(numberedSections)

        val firstStart = ScheduleTimeConfig.formatMinute(numberedSections.first().startMinute)
        val lastEnd = ScheduleTimeConfig.formatMinute(numberedSections.last().endMinute)
        val summary = "已据 ${courseTypeEvents.size} 条课务记录自动推导 ${numberedSections.size} 节" +
            "（$firstStart-$lastEnd，45+10+45 标准）"

        return PortalMappedTimeConfig(
            sections = numberedSections,
            defaultBreakMinutes = STANDARD_BREAK_MINUTES,
            afternoonBoundaryMinute = afternoonBoundary,
            eveningBoundaryMinute = eveningBoundary,
            analyzedCourseCount = courseTypeEvents.size,
            acceptedBlockCount = acceptedBlocks.size,
            ignoredOutlierCount = overlapOutliers,
            summary = summary
        )
    }

    /**
     * Decomposes a single Portal 课务类 time block `(start, end)` into standard 45-min section slots:
     * - 95..105 min (standard 100 min = 45 + 10 + 45) -> 2 sections: `[start, start+45]` & `[end-45, end]`
     * - 40..50 min (single section) -> 1 section: `[start, end]`
     * - 150..160 min (triple = 45 + 10 + 45 + 10 + 45) -> 3 sections
     * - 205..215 min (quad = 4 × 45 + 3 × 10) -> 4 sections
     * Returns `null` for non-standard durations so anomalies don't pollute standard sections.
     */
    internal fun decomposeCourseBlock(startMinute: Int, endMinute: Int): List<Pair<Int, Int>>? {
        val duration = endMinute - startMinute
        return when (duration) {
            in 95..105 -> {
                val firstEnd = startMinute + STANDARD_SECTION_MINUTES
                val secondStart = endMinute - STANDARD_SECTION_MINUTES
                if (secondStart >= firstEnd) {
                    listOf(startMinute to firstEnd, secondStart to endMinute)
                } else {
                    null
                }
            }

            in 40..50 -> {
                listOf(startMinute to endMinute)
            }

            in 150..160 -> {
                val s1End = startMinute + STANDARD_SECTION_MINUTES
                val s2Start = s1End + STANDARD_BREAK_MINUTES
                val s2End = s2Start + STANDARD_SECTION_MINUTES
                val s3Start = endMinute - STANDARD_SECTION_MINUTES
                if (s3Start >= s2End) {
                    listOf(startMinute to s1End, s2Start to s2End, s3Start to endMinute)
                } else {
                    null
                }
            }

            in 205..215 -> {
                val s1End = startMinute + STANDARD_SECTION_MINUTES
                val s2Start = s1End + STANDARD_BREAK_MINUTES
                val s2End = s2Start + STANDARD_SECTION_MINUTES
                val s3Start = s2End + STANDARD_BREAK_MINUTES
                val s3End = s3Start + STANDARD_SECTION_MINUTES
                val s4Start = endMinute - STANDARD_SECTION_MINUTES
                if (s4Start >= s3End) {
                    listOf(
                        startMinute to s1End,
                        s2Start to s2End,
                        s3Start to s3End,
                        s4Start to endMinute
                    )
                } else {
                    null
                }
            }

            else -> null
        }
    }
}

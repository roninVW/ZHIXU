package com.zhixu.app.feature.schedule.model

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale

enum class DayPeriod(val label: String) {
    Morning("上午"),
    Afternoon("下午"),
    Evening("晚上")
}

enum class TimeConfigOrigin(val label: String) {
    DEFAULT("默认配置"),
    AUTO_MAPPED("自动映射"),
    USER_MANUAL("手动修改")
}

/**
 * Independent persisted snapshot of a single school's course bell timetable and metadata.
 * Campus Portal (`Portal_ZHIXING`) and Chaoxing Timetable (`CHAOXING_KB`)
 * each maintain their own isolated snapshot so edits or syncs never interfere across schools.
 */
@Immutable
data class SchoolTimeConfigSnapshot(
    val schoolSource: ScheduleSchoolSource,
    val sections: List<SectionSlot>,
    val defaultBreakMinutes: Int = 10,
    val afternoonBoundaryMinute: Int = 12 * 60 + 30,
    val eveningBoundaryMinute: Int = 18 * 60 + 15,
    val origin: TimeConfigOrigin = TimeConfigOrigin.DEFAULT,
    val lastSyncedAtMillis: Long = 0L,
    val mappingSummary: String? = null
) {
    companion object {
        fun defaultFor(source: ScheduleSchoolSource): SchoolTimeConfigSnapshot =
            SchoolTimeConfigSnapshot(
                schoolSource = source,
                sections = ScheduleTimeConfigState.defaultSections(),
                defaultBreakMinutes = 10,
                afternoonBoundaryMinute = 12 * 60,
                eveningBoundaryMinute = 18 * 60,
                origin = TimeConfigOrigin.DEFAULT,
                lastSyncedAtMillis = 0L,
                mappingSummary = null
            )
    }
}

@Immutable
data class PendingRemoteTimeConfigUpdate(
    val schoolSource: ScheduleSchoolSource,
    val sections: List<SectionSlot>,
    val summary: String,
    val detectedAtMillis: Long
)

@Immutable
data class SectionSlot(
    val section: Int,
    val startMinute: Int,
    val endMinute: Int
) {
    val durationMinutes: Int
        get() = (endMinute - startMinute).coerceAtLeast(15)

    val formattedStart: String
        get() = ScheduleTimeConfig.formatMinute(startMinute)

    val formattedEnd: String
        get() = ScheduleTimeConfig.formatMinute(endMinute)
}

/**
 * Independent, reactive course time configuration state shared across:
 * - WeeklyCalendarView (left time axis, period separators, course vertical mapping)
 * - TraditionalScheduleView (section time resolution)
 * - SettingsScreen & ScheduleTimeConfigSheet (live user customization)
 */
@Stable
class ScheduleTimeConfigState {
    val sections = mutableStateListOf<SectionSlot>().apply {
        addAll(defaultSections())
    }

    var defaultBreakMinutes by mutableIntStateOf(10)
    var afternoonBoundaryMinute by mutableIntStateOf(12 * 60) // 12:00
    var eveningBoundaryMinute by mutableIntStateOf(18 * 60)   // 18:00

    val sectionCount: Int
        get() = sections.size

    fun periodForMinute(minute: Int): DayPeriod = when {
        minute < afternoonBoundaryMinute -> DayPeriod.Morning
        minute < eveningBoundaryMinute -> DayPeriod.Afternoon
        else -> DayPeriod.Evening
    }

    fun timeForSectionRange(startSection: Int, endSection: Int): Pair<Int, Int>? {
        val sorted = sections.sortedBy { it.section }
        val start = sorted.firstOrNull { it.section == startSection } ?: return null
        val end = sorted.firstOrNull { it.section == endSection } ?: sorted.lastOrNull() ?: return null
        val sMin = start.startMinute
        val eMin = end.endMinute.coerceAtLeast(sMin + 15)
        return sMin to eMin
    }

    fun sectionPresets(): List<Pair<String, Pair<Int, Int>>> {
        val sorted = sections.sortedBy { it.section }
        val result = mutableListOf<Pair<String, Pair<Int, Int>>>()
        var i = 0
        while (i < sorted.size) {
            val first = sorted[i]
            val second = sorted.getOrNull(i + 1)
            if (second != null && periodForMinute(first.startMinute) == periodForMinute(second.startMinute)) {
                val label = "${first.section}-${second.section} 节 (${first.formattedStart}-${second.formattedEnd})"
                result.add(label to (first.section to second.section))
                i += 2
            } else {
                val label = "第 ${first.section} 节 (${first.formattedStart}-${first.formattedEnd})"
                result.add(label to (first.section to first.section))
                i += 1
            }
        }
        return result
    }

    fun setSectionCount(targetCount: Int) {
        val clamped = targetCount.coerceIn(4, 14)
        while (sections.size > clamped) {
            sections.removeAt(sections.lastIndex)
        }
        while (sections.size < clamped) {
            val nextNum = sections.size + 1
            val prev = sections.lastOrNull()
            val prevDuration = prev?.durationMinutes ?: 45
            val start = if (prev != null) {
                (prev.endMinute + defaultBreakMinutes).coerceAtMost(23 * 60)
            } else {
                8 * 60
            }
            val end = (start + prevDuration).coerceAtMost(23 * 60 + 45)
            sections.add(SectionSlot(nextNum, start, end))
        }
    }

    fun updateSectionTime(index: Int, newStartMinute: Int, newEndMinute: Int) {
        if (index !in sections.indices) return
        val safeStart = newStartMinute.coerceIn(6 * 60, 23 * 60)
        val safeEnd = newEndMinute.coerceIn(safeStart + 15, 23 * 60 + 55)
        val old = sections[index]
        sections[index] = old.copy(startMinute = safeStart, endMinute = safeEnd)
    }

    /**
     * Re-spaces adjacent sections within the same period (Morning / Afternoon / Evening)
     * using defaultBreakMinutes while keeping each section's own custom duration intact.
     */
    fun applyBreakAcrossPeriods(breakMinutes: Int) {
        defaultBreakMinutes = breakMinutes.coerceIn(0, 45)
        if (sections.size <= 1) return
        for (i in 1 until sections.size) {
            val prev = sections[i - 1]
            val curr = sections[i]
            // Preserve natural long lunch/dinner gaps when crossing into a new period
            if (periodForMinute(prev.startMinute) == periodForMinute(curr.startMinute)) {
                val duration = curr.durationMinutes
                val newStart = (prev.endMinute + defaultBreakMinutes).coerceAtMost(23 * 60)
                val newEnd = (newStart + duration).coerceAtMost(23 * 60 + 55)
                sections[i] = curr.copy(startMinute = newStart, endMinute = newEnd)
            }
        }
    }

    fun updateBoundaries(afternoonStart: Int, eveningStart: Int) {
        val safeAfternoon = afternoonStart.coerceIn(10 * 60, 15 * 60)
        val safeEvening = eveningStart.coerceIn(safeAfternoon + 120, 21 * 60)
        afternoonBoundaryMinute = safeAfternoon
        eveningBoundaryMinute = safeEvening
    }

    /**
     * Applies a verified school bell timetable parsed from Chaoxing's `lessonTimeConfigArray`
     * directly into the schedule time configuration (preserving true lunch/dinner gaps).
     * Returns `true` if the timetable was valid and applied.
     */
    fun applyRemoteSections(newSections: List<SectionSlot>): Boolean {
        val cleaned = newSections
            .filter { it.section in 1..20 && it.startMinute in 0 until 24 * 60 && it.endMinute > it.startMinute && it.endMinute <= 24 * 60 }
            .distinctBy { it.section }
            .sortedBy { it.section }
        if (cleaned.size < 2) return false
        for (i in 1 until cleaned.size) {
            if (cleaned[i].startMinute < cleaned[i - 1].startMinute) return false
        }

        sections.clear()
        sections.addAll(cleaned)

        val (inferredAfternoon, inferredEvening) = inferPeriodBoundaries(cleaned)
        updateBoundaries(inferredAfternoon, inferredEvening)

        // Infer typical intra-period short break without altering any section's exact time
        val shortBreaks = cleaned.zipWithNext()
            .map { (a, b) -> b.startMinute - a.endMinute }
            .filter { it in 0..30 }
        if (shortBreaks.isNotEmpty()) {
            defaultBreakMinutes = shortBreaks.sorted()[shortBreaks.size / 2].coerceIn(0, 45)
        }
        return true
    }

    fun applySnapshot(snapshot: SchoolTimeConfigSnapshot) {
        val valid = snapshot.sections.filter {
            it.section in 1..20 && it.startMinute in 0 until 24 * 60 && it.endMinute > it.startMinute && it.endMinute <= 24 * 60
        }.sortedBy { it.section }
        sections.clear()
        sections.addAll(if (valid.isNotEmpty()) valid else defaultSections())
        defaultBreakMinutes = snapshot.defaultBreakMinutes.coerceIn(0, 45)
        updateBoundaries(snapshot.afternoonBoundaryMinute, snapshot.eveningBoundaryMinute)
    }

    fun toSnapshot(
        schoolSource: ScheduleSchoolSource,
        origin: TimeConfigOrigin,
        lastSyncedAtMillis: Long,
        mappingSummary: String?
    ): SchoolTimeConfigSnapshot = SchoolTimeConfigSnapshot(
        schoolSource = schoolSource,
        sections = sections.toList(),
        defaultBreakMinutes = defaultBreakMinutes,
        afternoonBoundaryMinute = afternoonBoundaryMinute,
        eveningBoundaryMinute = eveningBoundaryMinute,
        origin = origin,
        lastSyncedAtMillis = lastSyncedAtMillis,
        mappingSummary = mappingSummary
    )

    fun resetDefaults() {
        defaultBreakMinutes = 10
        afternoonBoundaryMinute = 12 * 60
        eveningBoundaryMinute = 18 * 60
        sections.clear()
        sections.addAll(defaultSections())
    }

    companion object {
        fun inferPeriodBoundaries(sortedSections: List<SectionSlot>): Pair<Int, Int> {
            val lunchPair = sortedSections.zipWithNext()
                .filter { (a, b) -> a.endMinute in (11 * 60)..(13 * 60 + 30) && b.startMinute >= 13 * 60 && (b.startMinute - a.endMinute) >= 40 }
                .maxByOrNull { (a, b) -> b.startMinute - a.endMinute }
            val inferredAfternoon = lunchPair?.let { (a, b) -> (a.endMinute + b.startMinute) / 2 }
                ?: (12 * 60 + 30)

            val dinnerPair = sortedSections.zipWithNext()
                .filter { (a, b) -> a.endMinute in (16 * 60 + 30)..(19 * 60) && b.startMinute >= 18 * 60 && (b.startMinute - a.endMinute) >= 35 }
                .maxByOrNull { (a, b) -> b.startMinute - a.endMinute }
            val inferredEvening = dinnerPair?.let { (a, b) -> (a.endMinute + b.startMinute) / 2 }
                ?: (18 * 60 + 15)
            return inferredAfternoon to inferredEvening
        }

        fun defaultSections(): List<SectionSlot> = listOf(
            SectionSlot(1, 8 * 60, 8 * 60 + 45),
            SectionSlot(2, 8 * 60 + 55, 9 * 60 + 40),
            SectionSlot(3, 10 * 60 + 10, 10 * 60 + 55),
            SectionSlot(4, 11 * 60 + 5, 11 * 60 + 50),
            SectionSlot(5, 14 * 60, 14 * 60 + 45),
            SectionSlot(6, 14 * 60 + 55, 15 * 60 + 40),
            SectionSlot(7, 16 * 60 + 10, 16 * 60 + 55),
            SectionSlot(8, 17 * 60 + 5, 17 * 60 + 50),
            SectionSlot(9, 19 * 60, 19 * 60 + 45),
            SectionSlot(10, 19 * 60 + 55, 20 * 60 + 40)
        )
    }
}

@Composable
fun rememberScheduleTimeConfigState(): ScheduleTimeConfigState {
    return remember { ScheduleTimeConfigState() }
}

/**
 * Computed vertical layout band for either a teaching section or a narrow period divider.
 */
@Immutable
data class SectionLayoutBand(
    val slot: SectionSlot,
    val period: DayPeriod,
    val topDp: Dp,
    val heightDp: Dp
) {
    val bottomDp: Dp get() = topDp + heightDp
}

@Immutable
data class PeriodSeparatorBand(
    val label: String,
    val topDp: Dp,
    val heightDp: Dp
) {
    val bottomDp: Dp get() = topDp + heightDp
}

/**
 * Unified piecewise vertical timeline computed dynamically from ScheduleTimeConfigState.
 *
 * Guarantees:
 * - Every section's height is proportional to its real duration (supports variable section durations).
 * - Narrow horizontal separators appear dynamically between Morning / Afternoon / Evening based on
 *   actual time boundaries (never hardcoded blank rows).
 * - Both section-bound courses and custom-timed courses map accurately to pixel-aligned positions.
 */
@Immutable
data class ScheduleTimelineLayout(
    val sectionBands: List<SectionLayoutBand>,
    val separatorBands: List<PeriodSeparatorBand>,
    val totalHeightDp: Dp
) {
    val firstMinute: Int
        get() = sectionBands.firstOrNull()?.slot?.startMinute ?: (8 * 60)

    val lastMinute: Int
        get() = sectionBands.lastOrNull()?.slot?.endMinute ?: (21 * 60)

    fun yForMinute(minute: Int): Dp {
        if (sectionBands.isEmpty()) return 0.dp
        val first = sectionBands.first()
        if (minute <= first.slot.startMinute) return first.topDp

        for (i in sectionBands.indices) {
            val band = sectionBands[i]
            if (minute <= band.slot.endMinute) {
                val frac = ((minute - band.slot.startMinute).toFloat() / band.slot.durationMinutes.toFloat())
                    .coerceIn(0f, 1f)
                return band.topDp + band.heightDp * frac
            }
            val next = sectionBands.getOrNull(i + 1)
            if (next != null && minute < next.slot.startMinute) {
                // Inside inter-section break or lunch/dinner gap: interpolate cleanly between end of prev and start of next
                val gapMinutes = (next.slot.startMinute - band.slot.endMinute).coerceAtLeast(1)
                val frac = ((minute - band.slot.endMinute).toFloat() / gapMinutes.toFloat()).coerceIn(0f, 1f)
                return band.bottomDp + (next.topDp - band.bottomDp) * frac
            }
        }
        return sectionBands.last().bottomDp
    }

    /**
     * Resolves a vertical tap coordinate back to the nearest teaching section slot
     * (never treats a period separator band as a course section).
     */
    fun sectionAtY(yDp: Dp): SectionSlot? {
        // Ignore direct taps inside separator bands
        if (separatorBands.any { yDp >= it.topDp && yDp <= it.bottomDp }) {
            return null
        }
        return sectionBands.firstOrNull { yDp >= it.topDp && yDp <= it.bottomDp }?.slot
            ?: sectionBands.minByOrNull { band ->
                val center = band.topDp + band.heightDp / 2f
                kotlin.math.abs((yDp - center).value)
            }?.slot
    }

    companion object {
        private val SeparatorHeight = 18.dp
        private val IntraPeriodGap = 1.dp

        fun build(
            sections: List<SectionSlot>,
            afternoonBoundaryMinute: Int,
            eveningBoundaryMinute: Int,
            dpPerMinute: Float = 1.18f
        ): ScheduleTimelineLayout {
            val sorted = sections.sortedBy { it.startMinute }
            if (sorted.isEmpty()) {
                return ScheduleTimelineLayout(emptyList(), emptyList(), 0.dp)
            }

            fun periodOf(min: Int): DayPeriod = when {
                min < afternoonBoundaryMinute -> DayPeriod.Morning
                min < eveningBoundaryMinute -> DayPeriod.Afternoon
                else -> DayPeriod.Evening
            }

            val sectionBands = mutableListOf<SectionLayoutBand>()
            val separatorBands = mutableListOf<PeriodSeparatorBand>()
            var cursor = 0.dp
            var prevPeriod: DayPeriod? = null

            sorted.forEach { slot ->
                val period = periodOf(slot.startMinute)
                if (prevPeriod != null && period != prevPeriod) {
                    separatorBands.add(
                        PeriodSeparatorBand(
                            label = period.label,
                            topDp = cursor,
                            heightDp = SeparatorHeight
                        )
                    )
                    cursor += SeparatorHeight
                } else if (prevPeriod != null) {
                    cursor += IntraPeriodGap
                }

                val height = (slot.durationMinutes * dpPerMinute).dp.coerceIn(40.dp, 128.dp)
                sectionBands.add(
                    SectionLayoutBand(
                        slot = slot,
                        period = period,
                        topDp = cursor,
                        heightDp = height
                    )
                )
                cursor += height
                prevPeriod = period
            }

            return ScheduleTimelineLayout(
                sectionBands = sectionBands,
                separatorBands = separatorBands,
                totalHeightDp = cursor
            )
        }
    }
}

object ScheduleTimeConfig {
    const val BASE_CURRENT_WEEK = 12

    fun formatMinute(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceIn(0, 23 * 60 + 59)
        val h = clamped / 60
        val m = clamped % 60
        return String.format(Locale.getDefault(), "%02d:%02d", h, m)
    }

    fun inferSectionSummary(
        startMinute: Int,
        endMinute: Int,
        sections: List<SectionSlot>
    ): String {
        val matching = sections.filter { it.startMinute < endMinute && it.endMinute > startMinute }
        return if (matching.isNotEmpty()) {
            val first = matching.first().section
            val last = matching.last().section
            if (first == last) "第 $first 节" else "$first-$last 节"
        } else {
            "${(endMinute - startMinute).coerceAtLeast(15)} 分钟"
        }
    }
}

package com.zhixu.app.feature.schedule.easteregg

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.runtime.Immutable
import com.zhixu.app.R
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.SectionSlot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Supported playful schedule easter egg characters rendered ONLY in unoccupied blank cells.
 * Never persisted to course databases or exposed to reminders, widgets, stats, or exports.
 */
enum class ScheduleEasterEggCharacter(
    val id: String,
    val displayName: String,
    @DrawableRes val drawableRes: Int,
    @RawRes val soundRes: Int
) {
    TAFFY(
        id = "taffy",
        displayName = "永雏塔菲",
        drawableRes = R.drawable.easter_egg_taffy,
        soundRes = R.raw.easter_egg_taffy
    ),
    NAIWA(
        id = "naiwa",
        displayName = "奶娃",
        drawableRes = R.drawable.easter_egg_naiwa,
        soundRes = R.raw.easter_egg_naiwa
    )
}

@Immutable
data class ScheduleEasterEggPrefs(
    val enabled: Boolean = true,
    val seed: Long = DEFAULT_SEED
) {
    companion object {
        const val DEFAULT_SEED: Long = 0x5A72E6612026L
    }
}

@Immutable
data class ScheduleEasterEggPlacement(
    val id: String,
    val dayIsoDate: String,
    val dayOfWeek: Int,
    val startSection: Int,
    val endSection: Int,
    val startMinute: Int,
    val endMinute: Int,
    val character: ScheduleEasterEggCharacter
)

/**
 * Lightweight persisted settings & reactive state for the "课程表彩蛋" toggle.
 * - Persists the user's enabled/disabled toggle across app restarts.
 * - Generates a fresh session seed on cold launch and whenever [reroll] is called (e.g. each time
 *   the Schedule screen refreshes), while remaining completely stable across ordinary Compose
 *   recompositions, scrolling, and animations between refreshes.
 * - Disabling immediately clears all rendered easter eggs without affecting real courses.
 */
object ScheduleEasterEggSettings {
    private const val PREFS_NAME = "schedule_easter_egg_prefs_v1"
    private const val KEY_ENABLED = "enabled"

    private val initialized = AtomicBoolean(false)
    private val rollCounter = AtomicLong(0L)
    private val _state = MutableStateFlow(ScheduleEasterEggPrefs())
    val state: StateFlow<ScheduleEasterEggPrefs> = _state.asStateFlow()

    fun ensureInitialized(context: Context): ScheduleEasterEggPrefs {
        if (initialized.compareAndSet(false, true)) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(KEY_ENABLED, true)
            val freshSeed = nextFreshSeed(ScheduleEasterEggPrefs.DEFAULT_SEED)
            _state.value = ScheduleEasterEggPrefs(enabled = enabled, seed = freshSeed)
        }
        return _state.value
    }

    /**
     * Computes a fresh easter egg seed for the next Schedule screen refresh.
     * Safe no-op while disabled; never writes to disk so UI refreshes stay instant.
     */
    fun reroll(): Long {
        val current = _state.value
        if (!current.enabled) return current.seed
        val nextSeed = nextFreshSeed(current.seed)
        _state.value = current.copy(seed = nextSeed)
        return nextSeed
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val current = ensureInitialized(context)
        if (current.enabled == enabled) return
        val nextSeed = if (enabled) nextFreshSeed(current.seed) else current.seed
        val next = ScheduleEasterEggPrefs(enabled = enabled, seed = nextSeed)
        _state.value = next
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .apply()
    }

    private fun nextFreshSeed(previousSeed: Long): Long {
        val seq = rollCounter.incrementAndGet()
        val entropy = previousSeed xor
            System.nanoTime() xor
            (System.currentTimeMillis() shl 17) xor
            (seq * 0x9E3779B97F4A7C15UL.toLong())
        val candidate = mixSeed(entropy)
        return if (candidate == previousSeed) mixSeed(candidate xor 0xBF58476D1CE4E5B9UL.toLong()) else candidate
    }

    private fun mixSeed(raw: Long): Long {
        var z = raw + 0x9E3779B97F4A7C15UL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return z xor (z ushr 31)
    }
}

/**
 * Pure, deterministic 1%-probability blank-slot easter egg placement generator.
 *
 * Guarantees:
 * - Strictly skips every section overlapping any real timed course (0% chance of covering a course).
 * - Pairs adjacent unoccupied sections within the same period (morning/afternoon/evening) into
 *   natural course-block-sized slots so character art renders clearly and harmoniously.
 * - Uses deterministic SplitMix64 hashing keyed on `(seed, dayIsoDate, startSection)` so Compose
 *   recompositions, animations, and repeated visits to the same date/week NEVER flicker or re-roll.
 */
object ScheduleEasterEggGenerator {

    const val SPAWN_PROBABILITY: Double = 0.01

    /**
     * Groups unoccupied [sections] on a single day into non-overlapping candidate blank slots
     * (paired 2-section blocks within the same period, or 1-section blocks for unpaired gaps).
     */
    fun buildCandidateBlankSlots(
        sections: List<SectionSlot>,
        periodForMinute: (Int) -> Int,
        occupiedMinuteRanges: List<IntRange>
    ): List<Pair<SectionSlot, SectionSlot>> {
        if (sections.isEmpty()) return emptyList()
        val sorted = sections.sortedBy { it.section }
        val freeSections = sorted.filter { sec ->
            occupiedMinuteRanges.none { occ ->
                occ.first < sec.endMinute && occ.last > sec.startMinute
            }
        }
        if (freeSections.isEmpty()) return emptyList()

        val slots = ArrayList<Pair<SectionSlot, SectionSlot>>()
        var i = 0
        while (i < freeSections.size) {
            val first = freeSections[i]
            val second = freeSections.getOrNull(i + 1)
            val canPair = second != null &&
                second.section == first.section + 1 &&
                periodForMinute(first.startMinute) == periodForMinute(second.startMinute) &&
                // Prefer natural standard pairs (1-2, 3-4, 5-6, 7-8, 9-10) when both are free
                (first.section % 2 == 1 || i + 2 >= freeSections.size)
            if (canPair) {
                slots.add(first to second)
                i += 2
            } else {
                slots.add(first to first)
                i += 1
            }
        }
        return slots
    }

    /**
     * Pure deterministic generator for a single calendar day.
     */
    fun generateForDay(
        day: CalendarDayInfo,
        sections: List<SectionSlot>,
        periodForMinute: (Int) -> Int,
        dayTimedOccurrences: List<DayCourseOccurrence>,
        enabled: Boolean,
        seed: Long
    ): List<ScheduleEasterEggPlacement> {
        if (!enabled || sections.isEmpty()) return emptyList()
        val occupied = dayTimedOccurrences.map { it.startMinuteOnDay..it.endMinuteOnDay }
        val candidates = buildCandidateBlankSlots(sections, periodForMinute, occupied)
        if (candidates.isEmpty()) return emptyList()

        val result = ArrayList<ScheduleEasterEggPlacement>()
        for ((startSec, endSec) in candidates) {
            val hash1 = splitMix64(slotHashKey(seed, day.isoDate, startSec.section))
            val unitRoll = (hash1 ushr 11).toDouble() / (1L shl 53).toDouble()
            if (unitRoll < SPAWN_PROBABILITY) {
                val hash2 = splitMix64(hash1 xor 0xD1B54A32D192ED03UL.toLong())
                val character = if ((hash2 and 1L) == 0L) {
                    ScheduleEasterEggCharacter.TAFFY
                } else {
                    ScheduleEasterEggCharacter.NAIWA
                }
                result.add(
                    ScheduleEasterEggPlacement(
                        id = "egg_${day.isoDate}_${startSec.section}_${endSec.section}_${character.id}",
                        dayIsoDate = day.isoDate,
                        dayOfWeek = day.dayOfWeek,
                        startSection = startSec.section,
                        endSection = endSec.section,
                        startMinute = startSec.startMinute,
                        endMinute = endSec.endMinute,
                        character = character
                    )
                )
            }
        }
        return result
    }

    /**
     * Pure deterministic generator for an entire 7-day week grid.
     */
    fun generateForWeek(
        weekDays: List<CalendarDayInfo>,
        sections: List<SectionSlot>,
        periodForMinute: (Int) -> Int,
        timedOccurrencesByDay: List<List<DayCourseOccurrence>>,
        enabled: Boolean,
        seed: Long
    ): List<ScheduleEasterEggPlacement> {
        if (!enabled || weekDays.isEmpty() || sections.isEmpty()) return emptyList()
        val out = ArrayList<ScheduleEasterEggPlacement>()
        weekDays.forEachIndexed { idx, day ->
            val dayOccs = timedOccurrencesByDay.getOrElse(idx) { emptyList() }
            out.addAll(
                generateForDay(
                    day = day,
                    sections = sections,
                    periodForMinute = periodForMinute,
                    dayTimedOccurrences = dayOccs,
                    enabled = true,
                    seed = seed
                )
            )
        }
        return out
    }

    private fun slotHashKey(seed: Long, isoDate: String, startSection: Int): Long {
        var h = seed xor 0x2545F4914F6CDD1DUL.toLong()
        for (i in isoDate.indices) {
            h = (h xor isoDate[i].code.toLong()) * 0x100000001B3L
        }
        h = (h xor (startSection.toLong() * 0x9E3779B97F4A7C15UL.toLong()))
        return h
    }

    private fun splitMix64(x: Long): Long {
        var z = x + 0x9E3779B97F4A7C15UL.toLong()
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return z xor (z ushr 31)
    }
}

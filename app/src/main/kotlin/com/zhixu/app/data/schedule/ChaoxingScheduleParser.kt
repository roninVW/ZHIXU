package com.zhixu.app.data.schedule

import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SectionSlot
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Parsed metadata from Chaoxing `getMyLessons` `data.curriculum` and `data.sysTime`.
 */
data class ChaoxingCurriculumMeta(
    val maxWeek: Int,
    val firstWeekDateMillis: Long,
    val sysTimeMillis: Long,
    val realCurrentWeek: Int?,
    val currentWeek: Int?,
    val sectionSlots: List<SectionSlot>,
    val rawSectionTimes: Map<Int, Pair<String, String>>
) {
    /**
     * Computes actual current teaching week in Beijing Time (UTC+8) from `sysTimeMillis` and
     * `firstWeekDateMillis`. Never confuses `realCurrentWeek` with the queried week of `lessonArray`.
     */
    fun resolveRealCurrentWeek(fallbackNowMillis: Long = System.currentTimeMillis()): Int? {
        val nowMs = if (sysTimeMillis > 0L) sysTimeMillis else fallbackNowMillis
        if (firstWeekDateMillis > 0L) {
            return ChaoxingWeekCalculator.weekForTimestampBeijing(nowMs, firstWeekDateMillis)
                .coerceIn(1, maxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
        }
        return realCurrentWeek?.takeIf { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }
            ?: currentWeek?.takeIf { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }
    }
}

sealed class ChaoxingWeekParseOutcome {
    data class Success(
        val meta: ChaoxingCurriculumMeta,
        val lessons: List<CourseItem>,
        val warnings: List<String> = emptyList()
    ) : ChaoxingWeekParseOutcome()

    data class ApiFailure(val message: String, val isAuthFailure: Boolean = false) : ChaoxingWeekParseOutcome()
    data class ParseError(val reason: String) : ChaoxingWeekParseOutcome()
}

/**
 * Pure Beijing Time (UTC+8) calendar & week calculation utilities for Chaoxing `getMyLessons`.
 */
object ChaoxingWeekCalculator {
    private const val BEIJING_OFFSET_MS = 8L * 60L * 60L * 1000L
    private const val WEEK_MS = 7L * 24L * 60L * 60L * 1000L
    private val ISO_DATE_REGEX = Regex("""(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})""")
    private val COMPACT_DATE_REGEX = Regex("""^(\d{4})(\d{2})(\d{2})$""")
    private val RANGE_REGEX = Regex("""(\d{1,2})\s*[-~至到]\s*(\d{1,2})""")

    /**
     * Equivalent to JavaScript:
     * `Math.floor((Date.UTC(y, m - 1, d) - firstWeekDate + 8 * 3600 * 1000) / (7 * 86400 * 1000)) + 1`
     * Ensures consistent UTC+8 (Beijing Time) week numbers without UTC day-shift bugs.
     */
    fun weekForDateBeijing(year: Int, month: Int, day: Int, firstWeekDateMillis: Long): Int {
        val utcMidnight = utcMidnightMillis(year, month, day)
        return Math.floorDiv(utcMidnight - firstWeekDateMillis + BEIJING_OFFSET_MS, WEEK_MS).toInt() + 1
    }

    /**
     * Computes Beijing Time teaching week for a given epoch millisecond timestamp (`sysTime` or `now`).
     */
    fun weekForTimestampBeijing(timestampMillis: Long, firstWeekDateMillis: Long): Int {
        val cal = GregorianCalendar(TimeZone.getTimeZone("GMT+8")).apply {
            timeInMillis = timestampMillis
        }
        return weekForDateBeijing(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH),
            firstWeekDateMillis = firstWeekDateMillis
        )
    }

    fun utcMidnightMillis(year: Int, month: Int, day: Int): Long {
        val cal = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /**
     * Parses `wholeDay` (prioritized over yearless `day`) into `(year, month, dayOfMonth)`.
     * Supports `"yyyy-MM-dd"`, `"yyyy/MM/dd"`, `"yyyyMMdd"`, and epoch millisecond timestamps (UTC+8).
     */
    fun parseWholeDay(raw: Any?): Triple<Int, Int, Int>? {
        if (raw == null || raw == JSONObject.NULL) return null
        if (raw is Number) {
            val v = raw.toLong()
            if (v > 100_000_000_000L) {
                val cal = GregorianCalendar(TimeZone.getTimeZone("GMT+8")).apply { timeInMillis = v }
                return Triple(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
            }
        }
        val text = raw.toString().trim()
        if (text.isEmpty() || text.equals("null", ignoreCase = true)) return null

        text.toLongOrNull()?.takeIf { it > 100_000_000_000L }?.let { epochMs ->
            val cal = GregorianCalendar(TimeZone.getTimeZone("GMT+8")).apply { timeInMillis = epochMs }
            return Triple(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
        }

        ISO_DATE_REGEX.find(text)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val d = m.groupValues[3].toIntOrNull() ?: return null
            if (y in 2000..2100 && mo in 1..12 && d in 1..31) return Triple(y, mo, d)
        }

        COMPACT_DATE_REGEX.matchEntire(text)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val d = m.groupValues[3].toIntOrNull() ?: return null
            if (y in 2000..2100 && mo in 1..12 && d in 1..31) return Triple(y, mo, d)
        }
        return null
    }

    fun formatIsoDate(date: Triple<Int, Int, Int>): String =
        String.format(Locale.US, "%04d-%02d-%02d", date.first, date.second, date.third)

    /** Returns ISO weekday `1 = Monday .. 7 = Sunday` for the given Gregorian calendar date. */
    fun isoDayOfWeek(year: Int, month: Int, day: Int): Int {
        val cal = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, 0, 0, 0)
        }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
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
     * Parses Chaoxing `weeks` string supporting single week (`"14"`), ranges (`"1-16"`),
     * discrete lists (`"1,3,5"`), mixed combinations (`"1-8,10-16"`), and odd/even qualifiers.
     * NEVER converts raw string blindly with `toInt()`.
     */
    fun parseWeeksString(raw: String?): List<Int> {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return emptyList()
        val out = mutableSetOf<Int>()
        val segments = clean.split(',', '，', ';', '；', '、', ' ')
        for (segRaw in segments) {
            val seg = segRaw.trim()
            if (seg.isEmpty()) continue
            val oddOnly = seg.contains("单")
            val evenOnly = seg.contains("双")
            val range = RANGE_REGEX.find(seg)
            if (range != null) {
                val a = range.groupValues[1].toIntOrNull() ?: continue
                val b = range.groupValues[2].toIntOrNull() ?: continue
                if (a in 1..ScheduleUiState.MAX_TEACHING_WEEK && b in a..ScheduleUiState.MAX_TEACHING_WEEK) {
                    for (w in a..b) {
                        if (oddOnly && w % 2 == 0) continue
                        if (evenOnly && w % 2 != 0) continue
                        out.add(w)
                    }
                }
            } else {
                Regex("""\d{1,2}""").findAll(seg).forEach { m ->
                    val w = m.value.toIntOrNull() ?: return@forEach
                    if (w in 1..ScheduleUiState.MAX_TEACHING_WEEK) {
                        if (oddOnly && w % 2 == 0) return@forEach
                        if (evenOnly && w % 2 != 0) return@forEach
                        out.add(w)
                    }
                }
            }
        }
        return out.sorted()
    }
}

/**
 * Parser & lookup helper for Chaoxing's 1-indexed `data.curriculum.lessonTimeConfigArray`.
 *
 * Index 0 is an empty placeholder; index `1..N` hold `"HH:mm-HH:mm"` strings.
 * Lesson start/end times are ALWAYS resolved directly by table lookup:
 *   `startTime = lessonTimeConfigArray[beginNumber].substringBefore("-")`
 *   `endTime = lessonTimeConfigArray[beginNumber + length - 1].substringAfter("-")`
 * NEVER synthesized via `begin + length * sectionTime`.
 */
object ChaoxingTimeConfigParser {
    private val CLOCK_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")

    data class ParsedTimeTable(
        val slots: List<SectionSlot>,
        val rawStringsBySection: Map<Int, Pair<String, String>>
    )

    data class ResolvedLessonTime(
        val startMinute: Int,
        val endMinute: Int,
        val startTimeStr: String,
        val endTimeStr: String,
        val startSection: Int?,
        val endSection: Int?,
        val warning: String?
    )

    fun parseTimeArray(arr: JSONArray?): ParsedTimeTable {
        if (arr == null || arr.length() <= 1) {
            return ParsedTimeTable(emptyList(), emptyMap())
        }
        val slots = mutableListOf<SectionSlot>()
        val rawMap = LinkedHashMap<Int, Pair<String, String>>()

        // Strictly start at index 1 (`[0]` is empty string per Chaoxing schema)
        for (idx in 1 until arr.length()) {
            val raw = arr.optString(idx).trim()
            if (raw.isEmpty() || !raw.contains("-")) continue
            val startRaw = raw.substringBefore("-").trim()
            val endRaw = raw.substringAfter("-").trim()
            val startMin = parseClockMinutes(startRaw) ?: continue
            val endMin = parseClockMinutes(endRaw) ?: continue
            if (endMin <= startMin) continue
            val startNorm = ScheduleTimeConfig.formatMinute(startMin)
            val endNorm = ScheduleTimeConfig.formatMinute(endMin)
            slots.add(SectionSlot(section = idx, startMinute = startMin, endMinute = endMin))
            rawMap[idx] = startNorm to endNorm
        }
        return ParsedTimeTable(slots = slots, rawStringsBySection = rawMap)
    }

    fun resolveLessonTime(
        beginNumber: Int,
        length: Int,
        table: ParsedTimeTable,
        fallbackConfig: ScheduleTimeConfigState
    ): ResolvedLessonTime {
        if (beginNumber <= 0 || length <= 0) {
            val fb = fallbackConfig.sections.firstOrNull()
            val s = fb?.startMinute ?: (8 * 60)
            val e = fb?.endMinute ?: (8 * 60 + 45)
            return ResolvedLessonTime(
                startMinute = s,
                endMinute = e,
                startTimeStr = ScheduleTimeConfig.formatMinute(s),
                endTimeStr = ScheduleTimeConfig.formatMinute(e),
                startSection = null,
                endSection = null,
                warning = "节次参数异常（beginNumber=$beginNumber, length=$length），已使用默认时间占位"
            )
        }

        val endSection = beginNumber + length - 1
        val startEntry = table.rawStringsBySection[beginNumber]
        val endEntry = table.rawStringsBySection[endSection]

        if (startEntry != null && endEntry != null) {
            val startStr = startEntry.first
            val endStr = endEntry.second
            val startMin = parseClockMinutes(startStr)
            val endMin = parseClockMinutes(endStr)
            if (startMin != null && endMin != null && endMin > startMin) {
                return ResolvedLessonTime(
                    startMinute = startMin,
                    endMinute = endMin,
                    startTimeStr = startStr,
                    endTimeStr = endStr,
                    startSection = beginNumber,
                    endSection = endSection,
                    warning = null
                )
            }
        }

        // Fallback to existing local timeConfig if remote timetable lacked that section index
        val fallbackPair = fallbackConfig.timeForSectionRange(beginNumber, endSection)
        if (fallbackPair != null && fallbackPair.second > fallbackPair.first) {
            val outOfRemoteRange = table.rawStringsBySection.isNotEmpty()
            return ResolvedLessonTime(
                startMinute = fallbackPair.first,
                endMinute = fallbackPair.second,
                startTimeStr = ScheduleTimeConfig.formatMinute(fallbackPair.first),
                endTimeStr = ScheduleTimeConfig.formatMinute(fallbackPair.second),
                startSection = beginNumber,
                endSection = endSection,
                warning = if (outOfRemoteRange) {
                    "节次 $beginNumber-$endSection 超出接口时间表范围（共 ${table.rawStringsBySection.size} 节），已回退本地节次时间"
                } else {
                    null
                }
            )
        }

        // Last resort safe fallback so abnormal courses are NEVER dropped
        val safeStart = (8 * 60 + (beginNumber - 1).coerceAtLeast(0) * 50).coerceAtMost(22 * 60)
        val safeEnd = (safeStart + (length * 45).coerceIn(45, 240)).coerceAtMost(23 * 60 + 55)
        return ResolvedLessonTime(
            startMinute = safeStart,
            endMinute = safeEnd,
            startTimeStr = ScheduleTimeConfig.formatMinute(safeStart),
            endTimeStr = ScheduleTimeConfig.formatMinute(safeEnd),
            startSection = beginNumber,
            endSection = endSection,
            warning = "节次 $beginNumber-$endSection 无法在时间表中匹配，已使用估算时段"
        )
    }

    internal fun parseClockMinutes(raw: String): Int? {
        val m = CLOCK_REGEX.matchEntire(raw.trim()) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return h * 60 + min
    }
}

/**
 * Complete parser for Chaoxing `GET https://kb.chaoxing.com/pc/curriculum/getMyLessons`.
 */
object ChaoxingLessonParser {

    /**
     * Explicit list of technical/advanced fields always preserved inside `CourseItem.extraRawJson`
     * for the collapsible "高级数据" panel (alongside any unknown future API fields).
     */
    private val ADVANCED_KEYS = listOf(
        "lessonId", "courseId", "personId", "classId",
        "lessonConfigId", "lessonConfigUuid", "courseNo",
        "weekType", "role", "hideConflict", "conflictUuids",
        "extend", "pptObjectId", "teachLogType", "teachLogUseForm",
        "day", "wholeDay", "dayOfWeek", "beginNumber", "length", "weeks"
    )

    fun parseWeekResponse(
        rawJson: String,
        queriedWeek: Int,
        fallbackTimeConfig: ScheduleTimeConfigState
    ): ChaoxingWeekParseOutcome {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return ChaoxingWeekParseOutcome.ParseError("服务端返回空响应")
        }
        val lower = trimmed.take(256).lowercase(Locale.US)
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.contains("passport2.chaoxing.com")) {
            return ChaoxingWeekParseOutcome.ApiFailure(
                message = "学习通登录态已失效，请重新登录学习通",
                isAuthFailure = true
            )
        }

        val root = runCatching { JSONTokener(trimmed).nextValue() as? JSONObject }.getOrNull()
            ?: return ChaoxingWeekParseOutcome.ParseError("课表响应不是有效的 JSON 对象")

        val result = root.optInt("result", -1)
        val msg = optCleanString(root, "msg").orEmpty()
        if (result == 0) {
            val authFail = msg.contains("登录", ignoreCase = true) ||
                msg.contains("login", ignoreCase = true) ||
                msg.contains("未授权", ignoreCase = true) ||
                msg.contains("过期", ignoreCase = true)
            return ChaoxingWeekParseOutcome.ApiFailure(
                message = msg.ifBlank { "获取学习通课表失败（result=0）" },
                isAuthFailure = authFail
            )
        }
        if (result != 1) {
            return ChaoxingWeekParseOutcome.ParseError("接口返回异常状态（result=$result ${msg.ifBlank { "" }}）".trim())
        }

        val dataObj = root.optJSONObject("data")
            ?: return ChaoxingWeekParseOutcome.ParseError("课表响应缺少 data 字段")

        val sysTimeMillis = dataObj.optLong("sysTime", 0L)
        val curriculumObj = dataObj.optJSONObject("curriculum") ?: JSONObject()
        val maxWeek = curriculumObj.optInt("maxWeek", 20).coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
        val firstWeekDateMillis = curriculumObj.optLong("firstWeekDate", 0L)
        val realCurrentWeek = curriculumObj.optInt("realCurrentWeek", -1).takeIf { it > 0 }
        val currentWeek = curriculumObj.optInt("currentWeek", -1).takeIf { it > 0 }

        val parsedTable = ChaoxingTimeConfigParser.parseTimeArray(
            curriculumObj.optJSONArray("lessonTimeConfigArray")
        )

        val meta = ChaoxingCurriculumMeta(
            maxWeek = maxWeek,
            firstWeekDateMillis = firstWeekDateMillis,
            sysTimeMillis = sysTimeMillis,
            realCurrentWeek = realCurrentWeek,
            currentWeek = currentWeek,
            sectionSlots = parsedTable.slots,
            rawSectionTimes = parsedTable.rawStringsBySection
        )

        val lessonArray = dataObj.optJSONArray("lessonArray") ?: JSONArray()
        val warnings = mutableListOf<String>()
        val dedupedByLessonId = LinkedHashMap<String, CourseItem>()

        for (i in 0 until lessonArray.length()) {
            val obj = lessonArray.optJSONObject(i) ?: continue
            val mapped = mapLessonObject(
                obj = obj,
                queriedWeek = queriedWeek,
                firstWeekDateMillis = firstWeekDateMillis,
                parsedTable = parsedTable,
                fallbackTimeConfig = fallbackTimeConfig,
                warningsOut = warnings
            ) ?: continue
            val dedupKey = mapped.remoteId ?: mapped.id
            if (!dedupedByLessonId.containsKey(dedupKey)) {
                dedupedByLessonId[dedupKey] = mapped
            }
        }

        return ChaoxingWeekParseOutcome.Success(
            meta = meta,
            lessons = dedupedByLessonId.values.toList(),
            warnings = warnings
        )
    }

    private fun mapLessonObject(
        obj: JSONObject,
        queriedWeek: Int,
        firstWeekDateMillis: Long,
        parsedTable: ChaoxingTimeConfigParser.ParsedTimeTable,
        fallbackTimeConfig: ScheduleTimeConfigState,
        warningsOut: MutableList<String>
    ): CourseItem? {
        val name = optCleanString(obj, "name") ?: return null
        val teacherName = optCleanString(obj, "teacherName").orEmpty()
        val location = optCleanString(obj, "location").orEmpty()
        val className = optCleanString(obj, "className").orEmpty()
        val courseNo = optCleanString(obj, "courseNo").orEmpty()
        val remoteCourseId = optRawValueString(obj, "courseId")
        val lessonConfigId = optRawValueString(obj, "lessonConfigId")

        // Unique primary key MUST be `lessonId` (NEVER `courseId`, because `courseId` can be 0)
        val rawLessonId = optRawValueString(obj, "lessonId")

        val beginNumber = obj.optInt("beginNumber", -1)
        val length = obj.optInt("length", -1)
        val resolvedTime = ChaoxingTimeConfigParser.resolveLessonTime(
            beginNumber = beginNumber,
            length = length,
            table = parsedTable,
            fallbackConfig = fallbackTimeConfig
        )
        resolvedTime.warning?.let { warningsOut.add("$name：$it") }

        // Prioritize `wholeDay` (complete date with year) — NEVER rely on yearless `day`
        val wholeDayParsed = ChaoxingWeekCalculator.parseWholeDay(obj.opt("wholeDay"))
        val wholeDayIso = wholeDayParsed?.let { ChaoxingWeekCalculator.formatIsoDate(it) }

        val rawDayOfWeek = obj.optInt("dayOfWeek", -1)
        val actualWeekdayFromDate = wholeDayParsed?.let { (y, m, d) ->
            ChaoxingWeekCalculator.isoDayOfWeek(y, m, d)
        }
        var dayOfWeekMismatchWarning: String? = null
        val resolvedDayOfWeek = when {
            rawDayOfWeek in 1..7 && actualWeekdayFromDate != null -> {
                if (rawDayOfWeek != actualWeekdayFromDate) {
                    dayOfWeekMismatchWarning =
                        "星期校验异常：dayOfWeek=$rawDayOfWeek 与 wholeDay=$wholeDayIso 实际星期($actualWeekdayFromDate)不一致，已保留原始数据"
                    warningsOut.add("$name：$dayOfWeekMismatchWarning")
                }
                rawDayOfWeek
            }
            rawDayOfWeek in 1..7 -> rawDayOfWeek
            actualWeekdayFromDate != null -> actualWeekdayFromDate
            else -> return null
        }

        // Parse `weeks` string safely ("14", "1-16", "1,3,5", etc.) — NEVER blind Number(weeks)
        val weeksRaw = optCleanString(obj, "weeks")
        val parsedWeeks = ChaoxingWeekCalculator.parseWeeksString(weeksRaw)
        val dateComputedWeek = if (wholeDayParsed != null && firstWeekDateMillis > 0L) {
            ChaoxingWeekCalculator.weekForDateBeijing(
                wholeDayParsed.first,
                wholeDayParsed.second,
                wholeDayParsed.third,
                firstWeekDateMillis
            ).takeIf { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }
        } else {
            null
        }

        val activeWeeks = when {
            parsedWeeks.isNotEmpty() -> parsedWeeks
            dateComputedWeek != null -> listOf(dateComputedWeek)
            queriedWeek in 1..ScheduleUiState.MAX_TEACHING_WEEK -> listOf(queriedWeek)
            else -> emptyList()
        }
        val effectiveWeek = dateComputedWeek ?: queriedWeek.takeIf { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }
        val startWeek = activeWeeks.firstOrNull() ?: effectiveWeek ?: 1
        val endWeek = activeWeeks.lastOrNull() ?: effectiveWeek ?: 20

        // Composite fallback only if lessonId itself is completely absent in a malformed record
        val stableRemoteId = if (rawLessonId.isNotEmpty() && rawLessonId != "0") {
            rawLessonId
        } else {
            "cx_fb_${name}_${wholeDayIso.orEmpty()}_${resolvedDayOfWeek}_${beginNumber}_${length}_${location}"
        }
        val stableLocalId = "sync_chaoxing_${abs(stableRemoteId.hashCode())}_${resolvedDayOfWeek}_${resolvedTime.startMinute}"
        val colorIdx = abs(name.hashCode()) % CoursePalette.swatchNames.size

        // Preserve ALL advanced / technical / unknown fields verbatim inside `extraRawJson`
        val extraJson = buildAdvancedDataJson(
            obj = obj,
            queriedWeek = queriedWeek,
            computedWeekFromDate = dateComputedWeek,
            timeWarning = resolvedTime.warning,
            dayOfWeekWarning = dayOfWeekMismatchWarning
        )

        val noteWarnings = listOfNotNull(resolvedTime.warning, dayOfWeekMismatchWarning).joinToString("；")
        val remoteSubjectHint = CourseSubjectClassifier.extractRemoteSubjectHint(
            obj = obj,
            notes = noteWarnings,
            excludeSameAsTitle = name
        )
        val resolvedSubjectCategory = CourseSubjectClassifier.classifyCourse(
            title = name,
            explicitRemoteSubject = remoteSubjectHint,
            courseNo = courseNo,
            tag = className,
            notes = noteWarnings
        )

        return CourseItem(
            id = stableLocalId,
            title = name,
            location = location,
            teacher = teacherName,
            dayOfWeek = resolvedDayOfWeek,
            startMinute = resolvedTime.startMinute,
            endMinute = resolvedTime.endMinute,
            startSection = resolvedTime.startSection,
            endSection = resolvedTime.endSection,
            usesCustomTime = true,
            startWeek = startWeek,
            endWeek = endWeek,
            tag = "课程",
            colorIndex = colorIdx,
            source = CourseSource.SYNCED,
            remoteId = stableRemoteId,
            notes = noteWarnings,
            eventType = ScheduleEventType.COURSE,
            typeName = "课程",
            startDate = wholeDayIso,
            endDate = wholeDayIso,
            startTimeRaw = resolvedTime.startTimeStr,
            endTimeRaw = resolvedTime.endTimeStr,
            isAllDay = false,
            extraRawJson = extraJson,
            sourceMonthKey = wholeDayIso?.take(7),
            providerId = ScheduleSchoolSource.CHAOXING_KB.id,
            activeWeeks = activeWeeks,
            classWeek = weeksRaw,
            classGroup = className,
            courseNo = courseNo,
            remoteCourseId = remoteCourseId,
            lessonConfigId = lessonConfigId,
            sourceWeekNumber = effectiveWeek,
            subjectCategory = resolvedSubjectCategory
        )
    }

    private fun buildAdvancedDataJson(
        obj: JSONObject,
        queriedWeek: Int,
        computedWeekFromDate: Int?,
        timeWarning: String?,
        dayOfWeekWarning: String?
    ): String {
        val out = JSONObject()
        // Ordered priority technical fields first
        for (key in ADVANCED_KEYS) {
            if (obj.has(key)) {
                out.put(key, obj.opt(key) ?: JSONObject.NULL)
            }
        }
        // Preserve any additional unknown fields returned by the API
        val allKeys = obj.keys()
        while (allKeys.hasNext()) {
            val k = allKeys.next()
            if (!out.has(k) && k !in setOf("name", "teacherName", "location", "className")) {
                out.put(k, obj.opt(k) ?: JSONObject.NULL)
            }
        }
        out.put("_queriedWeek", queriedWeek)
        if (computedWeekFromDate != null) out.put("_computedWeekFromWholeDay", computedWeekFromDate)
        if (timeWarning != null) out.put("_timeWarning", timeWarning)
        if (dayOfWeekWarning != null) out.put("_dayOfWeekWarning", dayOfWeekWarning)
        return out.toString()
    }

    private fun optCleanString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.optString(key).trim()
        return v.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun optRawValueString(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.opt(key) ?: return ""
        val s = raw.toString().trim()
        return if (s.equals("null", ignoreCase = true)) "" else s
    }
}

package com.liquidglass.app.data.schedule

import com.liquidglass.app.data.auth.PortalCredentials
import com.liquidglass.app.domain.auth.AuthErrorCategory
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.model.CoursePalette
import com.liquidglass.app.feature.schedule.model.CourseSource
import com.liquidglass.app.feature.schedule.model.ScheduleEventType
import com.liquidglass.app.feature.schedule.model.ScheduleSchoolSource
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfig
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import kotlin.math.abs

/**
 * Parsed representation of CQJTU's `classTime` encoding.
 */
data class ParsedClassTime(
    val embeddedWeekDay: Int?, // 1..7 if encoded in leading digit (e.g. "10102" -> 1)
    val sections: List<Int>    // Sorted positive section indices (e.g. [1, 2] or [1, 2, 3, 4])
) {
    val startSection: Int get() = sections.first()
    val endSection: Int get() = sections.last()
}

/**
 * Exact parser for Chongqing Jiaotong University (重庆交通大学) curriculum responses from:
 *   `https://jwgln.cqjtu.edu.cn/njwhd/student/curriculum?week=&kbjcmsid=`
 *
 * Key guarantees:
 * - Tolerates flexible outer JSON wrappers (`{ courses: [...] }`, `{ code, data: { courses: [...] } }`,
 *   `{ code, data: [{ courses: [...] }] }`, `{ code, data: [{ item: [...] }] }`, or bare array).
 * - Parses all documented fields (`courseName`, `teacherName`, `weekDay`, `classWeek`, `classWeekDetails`,
 *   `classTime`, `startTime`, `endTIme`, `buildingName`, `classroomName`, `location`, `ktmc`, `khfs`, `coursesNote`)
 *   and preserves every additional field verbatim inside `CourseItem.extraRawJson`.
 * - Prioritizes `classWeekDetails` over `classWeek` for exact active teaching weeks so odd/even or
 *   suspended weeks are never falsely rendered across the entire range.
 * - Decodes Qiangzhi `classTime` encodings (`10102`, `20304`, `301020304`, `5091011`, `0102`, `1-2`, etc.),
 *   cross-validates with `startTime` / `endTIme`, and gracefully falls back to timeline display if
 *   `classTime` cannot be reliably decoded instead of dropping the course.
 */
object CqjtuCurriculumParser {

    private val CORE_KEYS = setOf(
        "courseName", "teacherName", "weekDay",
        "classWeek", "classWeekDetails", "classTime",
        "startTime", "endTIme", "endTime",
        "buildingName", "classroomName", "location",
        "ktmc", "khfs", "coursesNote"
    )

    private val ARRAY_KEYS_PRIORITY = listOf(
        "courses", "Courses", "item", "Item", "items", "Items"
    )

    private val WRAPPER_OBJECT_KEYS = listOf(
        "data", "Data", "result", "Result", "curriculum", "Curriculum", "rows", "Rows", "list", "List"
    )

    private val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    private val RANGE_REGEX = Regex("""(\d{1,2})\s*[-~至到]\s*(\d{1,2})""")

    // Fallback bell table when API omits startTime/endTIme and section exceeds local timeConfig count
    private val FALLBACK_SECTION_TIMES = mapOf(
        1 to (8 * 60 to 8 * 60 + 45),
        2 to (8 * 60 + 55 to 9 * 60 + 40),
        3 to (10 * 60 + 10 to 10 * 60 + 55),
        4 to (11 * 60 + 5 to 11 * 60 + 50),
        5 to (14 * 60 to 14 * 60 + 45),
        6 to (14 * 60 + 55 to 15 * 60 + 40),
        7 to (16 * 60 + 10 to 16 * 60 + 55),
        8 to (17 * 60 + 5 to 17 * 60 + 50),
        9 to (19 * 60 to 19 * 60 + 45),
        10 to (19 * 60 + 55 to 20 * 60 + 40),
        11 to (20 * 60 + 50 to 21 * 60 + 35),
        12 to (21 * 60 + 45 to 22 * 60 + 30)
    )

    /**
     * Extracts all raw course `JSONObject` entries from a CQJTU curriculum JSON payload.
     * Returns `null` if the payload is malformed or does not contain a recognized structure;
     * returns an empty list if the payload is a valid envelope with an empty `courses` array.
     */
    fun extractCoursesList(rawJson: String): List<JSONObject>? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty() || trimmed == "null") return null
        val root = runCatching { JSONTokener(trimmed).nextValue() }.getOrNull() ?: return null

        val collected = mutableListOf<JSONObject>()
        var recognizedContainer = false

        fun looksLikeCourseObject(obj: JSONObject): Boolean {
            return obj.has("courseName") ||
                obj.has("classTime") ||
                obj.has("classWeekDetails") ||
                obj.has("teacherName")
        }

        fun visit(node: Any?) {
            when (node) {
                is JSONArray -> {
                    if (node.length() == 0) {
                        recognizedContainer = true
                        return
                    }
                    var sawCourseDirectly = false
                    for (i in 0 until node.length()) {
                        val el = node.opt(i)
                        if (el is JSONObject && looksLikeCourseObject(el)) {
                            sawCourseDirectly = true
                            recognizedContainer = true
                            collected.add(el)
                        } else if (el is JSONObject || el is JSONArray) {
                            visit(el)
                        }
                    }
                    if (!sawCourseDirectly && node.length() > 0) {
                        // Already recursed into children
                    }
                }

                is JSONObject -> {
                    var matchedPriorityKey = false
                    for (key in ARRAY_KEYS_PRIORITY) {
                        if (!node.has(key)) continue
                        val child = node.opt(key)
                        if (child == null || child == JSONObject.NULL) {
                            recognizedContainer = true
                            matchedPriorityKey = true
                            continue
                        }
                        if (child is JSONArray) {
                            recognizedContainer = true
                            matchedPriorityKey = true
                            for (i in 0 until child.length()) {
                                val el = child.optJSONObject(i)
                                if (el != null) {
                                    if (looksLikeCourseObject(el)) {
                                        collected.add(el)
                                    } else {
                                        visit(el)
                                    }
                                }
                            }
                        } else if (child is JSONObject) {
                            matchedPriorityKey = true
                            visit(child)
                        }
                    }
                    if (matchedPriorityKey) return

                    if (looksLikeCourseObject(node)) {
                        recognizedContainer = true
                        collected.add(node)
                        return
                    }

                    for (key in WRAPPER_OBJECT_KEYS) {
                        if (!node.has(key)) continue
                        val child = node.opt(key)
                        if (child is JSONArray || child is JSONObject) {
                            visit(child)
                        }
                    }
                }
            }
        }

        visit(root)
        return if (recognizedContainer) collected else null
    }

    /**
     * Parses a complete CQJTU response strictly into [CourseItem] models tagged with
     * `providerId = ScheduleSchoolSource.CQJTU.id`.
     */
    fun parseCurriculumStrict(
        rawJson: String,
        timeConfig: ScheduleTimeConfigState
    ): Result<List<CourseItem>> = runCatching {
        val rawCourses = extractCoursesList(rawJson)
            ?: error("重交大课表响应格式异常，未找到 courses 课程列表")

        val deduped = LinkedHashMap<String, CourseItem>()
        for (obj in rawCourses) {
            val mapped = mapCourseObject(obj, timeConfig) ?: continue
            val dedupKey = mapped.remoteId ?: mapped.id
            if (!deduped.containsKey(dedupKey)) {
                deduped[dedupKey] = mapped
            }
        }

        deduped.values.sortedWith(
            compareBy<CourseItem> { it.dayOfWeek }
                .thenBy { it.startMinute }
                .thenBy { it.title }
        )
    }

    /**
     * Parses `classWeekDetails` (comma-separated week numbers, e.g. `",4,5,6,7,8,9,10,11,12,13,14,15,"`).
     * Takes strict precedence over `classWeek`.
     */
    fun parseClassWeekDetails(raw: String?): List<Int> {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return emptyList()
        val result = mutableSetOf<Int>()
        val tokens = clean.split(',', '，', ';', '；', ' ', '\t')
        for (tokenRaw in tokens) {
            val token = tokenRaw.trim().removePrefix("第").removeSuffix("周").trim()
            if (token.isEmpty()) continue
            val single = token.toIntOrNull()
            if (single != null) {
                if (single in 1..30) result.add(single)
                continue
            }
            RANGE_REGEX.find(token)?.let { m ->
                val a = m.groupValues[1].toIntOrNull() ?: return@let
                val b = m.groupValues[2].toIntOrNull() ?: return@let
                if (a in 1..30 && b in a..30) {
                    for (w in a..b) result.add(w)
                }
            }
        }
        return result.sorted()
    }

    /**
     * Fallback parser for `classWeek` range expressions (e.g. `"4-15"`, `"1-16(双)"`, `"1-8,10-14"`).
     * Used ONLY when `classWeekDetails` is absent, empty, or unparseable.
     */
    fun parseClassWeekRange(raw: String?): List<Int> {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return emptyList()
        val result = mutableSetOf<Int>()
        val segments = clean.split(',', '，', ';', '；', '、')
        for (segRaw in segments) {
            val seg = segRaw.trim()
            if (seg.isEmpty()) continue
            val oddOnly = seg.contains("单")
            val evenOnly = seg.contains("双")
            val rangeMatch = RANGE_REGEX.find(seg)
            if (rangeMatch != null) {
                val a = rangeMatch.groupValues[1].toIntOrNull() ?: continue
                val b = rangeMatch.groupValues[2].toIntOrNull() ?: continue
                if (a in 1..30 && b in a..30) {
                    for (w in a..b) {
                        if (oddOnly && w % 2 == 0) continue
                        if (evenOnly && w % 2 != 0) continue
                        result.add(w)
                    }
                }
            } else {
                Regex("""\d{1,2}""").findAll(seg).forEach { m ->
                    val w = m.value.toIntOrNull() ?: return@forEach
                    if (w in 1..30) {
                        if (oddOnly && w % 2 == 0) return@forEach
                        if (evenOnly && w % 2 != 0) return@forEach
                        result.add(w)
                    }
                }
            }
        }
        return result.sorted()
    }

    /**
     * Decodes Qiangzhi `classTime` section codes cleanly without fixed-length guessing:
     * - Standard Qiangzhi weekday + 2-digit sections: `"10102"` -> Mon [1,2], `"20304"` -> Tue [3,4],
     *   `"301020304"` -> Wed [1,2,3,4], `"5091011"` -> Fri [9,10,11], `"405"` -> Thu [5].
     * - 2-digit section sequence without weekday prefix: `"0102"` -> [1,2], `"091011"` -> [9,10,11].
     * - Explicit delimited section ranges: `"1-2"`, `"3-4节"`, `"第5,6,7节"`.
     * - Rejects clock time strings (`"08:00-09:40"`) and invalid/corrupt codes (`null`) so caller
     *   falls back to `startTime`/`endTIme` timeline placement cleanly.
     */
    fun parseClassTimeCode(raw: String?, expectedWeekDay: Int? = null): ParsedClassTime? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
        // Never misinterpret clock time strings like "08:00-09:40" as section encodings
        if (clean.contains(':') || clean.contains('：')) return null

        // 1. Pure numeric Qiangzhi encoding
        if (clean.all { it.isDigit() }) {
            // 1A: Odd length >= 3 -> [weekday (1 digit)] + [2-digit sections...]
            if (clean.length >= 3 && clean.length % 2 == 1) {
                val leadDay = clean[0] - '0'
                if (leadDay in 1..7 && (expectedWeekDay == null || expectedWeekDay == leadDay)) {
                    val chunks = parseTwoDigitSectionChunks(clean.substring(1))
                    if (chunks != null) {
                        return ParsedClassTime(embeddedWeekDay = leadDay, sections = chunks)
                    }
                }
            }
            // 1B: Even length >= 2 -> [2-digit sections...] without leading weekday
            if (clean.length >= 2 && clean.length % 2 == 0) {
                val chunks = parseTwoDigitSectionChunks(clean)
                if (chunks != null) {
                    return ParsedClassTime(embeddedWeekDay = null, sections = chunks)
                }
            }
            // 1C: Single digit section ("1".."9")
            if (clean.length == 1) {
                val sec = clean.toIntOrNull()
                if (sec != null && sec in 1..9) {
                    return ParsedClassTime(embeddedWeekDay = null, sections = listOf(sec))
                }
            }
            return null
        }

        // 2. Explicit range text like "1-2", "03-04节", "第5~6节"
        RANGE_REGEX.find(clean)?.let { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@let
            val b = m.groupValues[2].toIntOrNull() ?: return@let
            if (a in 1..20 && b in a..20) {
                return ParsedClassTime(embeddedWeekDay = null, sections = (a..b).toList())
            }
        }

        // 3. Delimited list of section numbers like "1,2" or "3、4节"
        if (clean.contains(',') || clean.contains('，') || clean.contains('、')) {
            val nums = Regex("""\d{1,2}""").findAll(clean)
                .mapNotNull { it.value.toIntOrNull() }
                .filter { it in 1..20 }
                .distinct()
                .sorted()
                .toList()
            if (nums.isNotEmpty() && isStrictlyAscending(nums)) {
                return ParsedClassTime(embeddedWeekDay = null, sections = nums)
            }
        }

        return null
    }

    /**
     * Merges `buildingName` and `classroomName` (e.g. `"A01教学楼 A01122"`), avoiding duplicate
     * prefixes and falling back to `location` when both are absent.
     */
    fun formatCourseLocation(buildingName: String, classroomName: String, rawLocation: String): String {
        val b = buildingName.trim()
        val r = classroomName.trim()
        val loc = rawLocation.trim()
        return when {
            b.isNotEmpty() && r.isNotEmpty() -> {
                if (r.startsWith(b, ignoreCase = true)) r else "$b $r"
            }
            b.isNotEmpty() -> b
            r.isNotEmpty() -> r
            else -> loc
        }
    }

    private fun parseTwoDigitSectionChunks(digits: String): List<Int>? {
        if (digits.isEmpty() || digits.length % 2 != 0) return null
        val out = mutableListOf<Int>()
        var i = 0
        while (i < digits.length) {
            val v = digits.substring(i, i + 2).toIntOrNull() ?: return null
            if (v !in 1..20) return null
            out.add(v)
            i += 2
        }
        return if (out.isNotEmpty() && isStrictlyAscending(out)) out else null
    }

    private fun isStrictlyAscending(list: List<Int>): Boolean {
        for (i in 1 until list.size) {
            if (list[i] <= list[i - 1]) return false
        }
        return true
    }

    private fun mapCourseObject(
        obj: JSONObject,
        timeConfig: ScheduleTimeConfigState
    ): CourseItem? {
        val courseName = optNonBlankString(obj, "courseName") ?: return null
        val teacherName = optNonBlankString(obj, "teacherName").orEmpty()
        val buildingName = optNonBlankString(obj, "buildingName").orEmpty()
        val classroomName = optNonBlankString(obj, "classroomName").orEmpty()
        val rawLocation = optNonBlankString(obj, "location").orEmpty()
        val displayLocation = formatCourseLocation(buildingName, classroomName, rawLocation)

        val ktmc = optNonBlankString(obj, "ktmc").orEmpty()
        val khfs = optNonBlankString(obj, "khfs").orEmpty()
        val coursesNote = optFlexibleNote(obj, "coursesNote")

        val classWeekRaw = optNonBlankString(obj, "classWeek")
        val classWeekDetailsRaw = optNonBlankString(obj, "classWeekDetails")
        val classTimeRaw = optNonBlankString(obj, "classTime")

        // 1. Resolve weekday (explicit `weekDay` preferred; fallback to `classTime` leading digit)
        val explicitWeekDay = parseWeekDay(obj.opt("weekDay"))
        val parsedClassTime = parseClassTimeCode(classTimeRaw, expectedWeekDay = explicitWeekDay)
        val dayOfWeek = explicitWeekDay ?: parsedClassTime?.embeddedWeekDay ?: return null

        // 2. Resolve actual teaching weeks (`classWeekDetails` strictly prioritized over `classWeek`)
        val weeksFromDetails = parseClassWeekDetails(classWeekDetailsRaw)
        val activeWeeks = if (weeksFromDetails.isNotEmpty()) {
            weeksFromDetails
        } else {
            parseClassWeekRange(classWeekRaw)
        }
        val startWeek = activeWeeks.firstOrNull() ?: 1
        val endWeek = activeWeeks.lastOrNull() ?: 20

        // 3. Resolve exact start/end times (`endTIme` exact spelling + `endTime` fallback) & validate sections
        val parsedStart = parseClockTime(optNonBlankString(obj, "startTime"))
        val parsedEnd = parseClockTime(optNonBlankString(obj, "endTIme") ?: optNonBlankString(obj, "endTime"))
        val hasValidClockRange = parsedStart != null && parsedEnd != null && parsedEnd.first > parsedStart.first

        var resolvedStartSec: Int? = parsedClassTime?.startSection
        var resolvedEndSec: Int? = parsedClassTime?.endSection

        // Cross-validate decoded sections against explicit clock times when both are present
        if (resolvedStartSec != null && resolvedEndSec != null && hasValidClockRange && parsedStart != null && parsedEnd != null) {
            val expectedRange = resolveSectionMinutes(resolvedStartSec, resolvedEndSec, timeConfig)
            if (expectedRange != null) {
                val startDiff = abs(expectedRange.first - parsedStart.first)
                val endDiff = abs(expectedRange.second - parsedEnd.first)
                // If decoded section wildly contradicts explicit clock times (> 3h off), trust clock times
                if (startDiff > 180 || endDiff > 180) {
                    resolvedStartSec = null
                    resolvedEndSec = null
                }
            }
        }

        val startMinute: Int
        val endMinute: Int
        val startTimeStr: String?
        val endTimeStr: String?
        val usesCustomTime: Boolean

        if (hasValidClockRange && parsedStart != null && parsedEnd != null) {
            startMinute = parsedStart.first
            endMinute = parsedEnd.first
            startTimeStr = parsedStart.second
            endTimeStr = parsedEnd.second
            usesCustomTime = true
        } else if (resolvedStartSec != null && resolvedEndSec != null) {
            val fallbackRange = resolveSectionMinutes(resolvedStartSec, resolvedEndSec, timeConfig)
                ?: return null
            startMinute = fallbackRange.first
            endMinute = fallbackRange.second
            startTimeStr = ScheduleTimeConfig.formatMinute(startMinute)
            endTimeStr = ScheduleTimeConfig.formatMinute(endMinute)
            usesCustomTime = false
        } else {
            // Neither valid classTime nor valid startTime/endTIme -> cannot place on schedule
            return null
        }

        // Preserve every extra raw field in `extraRawJson` so no future metadata is lost
        val extraJson = collectExtraFieldsJson(obj)

        // Composite remote key includes weekday + time + weeks so multi-slot courses sharing one
        // teaching-task ID (e.g. `jx0408id`) never overwrite each other!
        val taskId = optNonBlankString(obj, "jx0408id")
            ?: optNonBlankString(obj, "jx0404id")
            ?: optNonBlankString(obj, "id")
            ?: ""
        val weeksKey = if (activeWeeks.isNotEmpty()) activeWeeks.joinToString(",") else (classWeekRaw ?: "")
        val compositeRemoteId = listOf(
            "cqjtu",
            taskId,
            courseName.lowercase(Locale.US),
            dayOfWeek.toString(),
            classTimeRaw.orEmpty(),
            startTimeStr.orEmpty(),
            endTimeStr.orEmpty(),
            displayLocation.lowercase(Locale.US),
            weeksKey
        ).joinToString("|")

        val stableId = "sync_cqjtu_${abs(compositeRemoteId.hashCode())}_${dayOfWeek}_${startMinute}"
        val colorIdx = abs(courseName.hashCode()) % CoursePalette.swatchNames.size

        return CourseItem(
            id = stableId,
            title = courseName,
            location = displayLocation,
            teacher = teacherName,
            dayOfWeek = dayOfWeek,
            startMinute = startMinute,
            endMinute = endMinute,
            startSection = resolvedStartSec,
            endSection = resolvedEndSec,
            usesCustomTime = usesCustomTime,
            startWeek = startWeek,
            endWeek = endWeek,
            tag = khfs.ifBlank { "课程" },
            colorIndex = colorIdx,
            source = CourseSource.SYNCED,
            remoteId = compositeRemoteId,
            notes = coursesNote,
            eventType = ScheduleEventType.COURSE,
            typeName = khfs.ifBlank { "课程" },
            startDate = null, // CQJTU matches by teaching week + dayOfWeek, never by fixed calendar date
            endDate = null,
            startTimeRaw = startTimeStr,
            endTimeRaw = endTimeStr,
            isAllDay = false,
            extraRawJson = extraJson,
            sourceMonthKey = null,
            providerId = ScheduleSchoolSource.CQJTU.id,
            activeWeeks = activeWeeks,
            classWeek = classWeekRaw,
            classWeekDetails = classWeekDetailsRaw,
            classTimeRaw = classTimeRaw,
            buildingName = buildingName,
            classroomName = classroomName,
            classGroup = ktmc,
            assessmentMethod = khfs
        )
    }

    private fun resolveSectionMinutes(
        startSection: Int,
        endSection: Int,
        timeConfig: ScheduleTimeConfigState
    ): Pair<Int, Int>? {
        timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
            // Only accept timeConfig match if it actually contains endSection (otherwise it clamps)
            if (timeConfig.sections.any { it.section == startSection } &&
                timeConfig.sections.any { it.section == endSection }
            ) {
                return s to e
            }
        }
        val fallbackStart = FALLBACK_SECTION_TIMES[startSection]?.first ?: return null
        val fallbackEnd = FALLBACK_SECTION_TIMES[endSection]?.second ?: (fallbackStart + 45)
        return fallbackStart to fallbackEnd.coerceAtLeast(fallbackStart + 15)
    }

    private fun parseWeekDay(raw: Any?): Int? {
        if (raw == null || raw == JSONObject.NULL) return null
        if (raw is Number) {
            val v = raw.toInt()
            return v.takeIf { it in 1..7 }
        }
        val s = raw.toString().trim()
        if (s.isEmpty() || s.equals("null", ignoreCase = true)) return null
        s.toIntOrNull()?.let { return it.takeIf { d -> d in 1..7 } }
        return when {
            s.contains("一") -> 1
            s.contains("二") -> 2
            s.contains("三") -> 3
            s.contains("四") -> 4
            s.contains("五") -> 5
            s.contains("六") -> 6
            s.contains("日") || s.contains("天") -> 7
            else -> null
        }
    }

    private fun parseClockTime(raw: String?): Pair<Int, String>? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val match = TIME_REGEX.find(clean) ?: return null
        val h = match.groupValues[1].toIntOrNull() ?: return null
        val m = match.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        val total = h * 60 + m
        return total to String.format(Locale.US, "%02d:%02d", h, m)
    }

    private fun optNonBlankString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.optString(key).trim()
        return v.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun optFlexibleNote(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val v = obj.opt(key) ?: return ""
        val s = v.toString().trim()
        return if (s.isEmpty() || s.equals("null", ignoreCase = true)) "" else s
    }

    private fun collectExtraFieldsJson(obj: JSONObject): String? {
        val extras = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k in CORE_KEYS || obj.isNull(k)) continue
            extras.put(k, obj.opt(k))
        }
        return if (extras.length() > 0) extras.toString() else null
    }
}

/**
 * Chongqing Jiaotong University (重庆交通大学) [ScheduleProvider] implementation.
 * Reuses the existing WeCom credentials and maps `njwhd/student/curriculum` into unified [CourseItem]s.
 */
class CqjtuScheduleProvider(
    private val apiClient: CqjtuApiClient
) : ScheduleProvider {
    override val source: ScheduleSchoolSource = ScheduleSchoolSource.CQJTU

    override fun validateCredentials(
        credentials: PortalCredentials,
        nowMillis: Long
    ): CredentialValidationIssue? {
        if (!credentials.hasBearer && !credentials.hasCookie) {
            return CredentialValidationIssue(
                statusMessage = "缺少企业微信授权凭据，请先完成授权",
                errorCategory = AuthErrorCategory.MissingCredentials,
                errorDetail = "重庆交通大学课表复用现有企业微信授权凭据，请先捕获或导入凭据。"
            )
        }
        val meta = credentials.toSafeMetadata(nowMillis)
        if (credentials.hasBearer && meta.isLocallyExpired) {
            return CredentialValidationIssue(
                statusMessage = "JWT 授权令牌已过期，请重新在企业微信授权",
                errorCategory = AuthErrorCategory.CredentialsExpired,
                errorDetail = "本地解析令牌过期时间已过，保留现有本地课表。"
            )
        }
        return null
    }

    override fun syncingStatusMessage(request: ScheduleSyncRequest): String =
        "正在后台同步重庆交通大学教务课表…"

    override suspend fun fetchAndParse(request: ScheduleSyncRequest): ScheduleProviderOutcome {
        val fetchOutcome = withContext(Dispatchers.IO) {
            apiClient.fetchCurriculumResilient(
                credentials = request.credentials,
                maxRetries = request.maxRetries.coerceAtMost(2)
            )
        }

        return when (fetchOutcome) {
            is CqjtuFetchOutcome.SessionExpired -> {
                ScheduleProviderOutcome.SessionExpired(fetchOutcome.reason)
            }

            is CqjtuFetchOutcome.NetworkError -> {
                ScheduleProviderOutcome.NetworkError(fetchOutcome.reason)
            }

            is CqjtuFetchOutcome.ServerError -> {
                ScheduleProviderOutcome.NetworkError(fetchOutcome.reason)
            }

            is CqjtuFetchOutcome.Success -> {
                val parseResult = withContext(Dispatchers.Default) {
                    CqjtuCurriculumParser.parseCurriculumStrict(
                        rawJson = fetchOutcome.rawJson,
                        timeConfig = request.timeConfig
                    )
                }
                val parsedCourses = parseResult.getOrElse { parseErr ->
                    return ScheduleProviderOutcome.ParseError(
                        reason = "重交大课表数据解析异常，已保留原有课表",
                        detail = "${parseErr.message ?: "响应结构异常"}（未清空任何本地课程）"
                    )
                }

                if (parsedCourses.isEmpty()) {
                    return ScheduleProviderOutcome.ParseError(
                        reason = "未获取到有效重交大课表数据，已保留原有课表",
                        detail = "接口返回的 courses 为空或字段不完整，未执行全量清理。"
                    )
                }

                ScheduleProviderOutcome.Success(
                    courses = parsedCourses,
                    rangeLabel = "重庆交通大学教务课表",
                    succeededMonthKeys = emptySet(),
                    fullRangeSucceeded = true,
                    replaceAllForProvider = true,
                    partialFailureDetail = null
                )
            }
        }
    }
}

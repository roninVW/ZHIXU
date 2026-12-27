package com.zhixu.app.data.schedule

import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Exact parser for `http://portal.example.edu.cn/api/Sch/GetMyEvents` responses.
 *
 * Maps all documented API fields:
 * - `eventId`, `title`, `location`, `text` (remarks), `typeId`, `typeName` (`课务类` / `考务类` / unknown),
 *   `startDate`, `endDate`, `startTime`, `endTime`, `allDay`, `recurring`, `color`, `status`,
 *   `userId`, `isBusinessEvent`, plus extra fields (`userName`, `receivers`, `shareFromUserId`, etc.).
 * - Strictly separates date parsing (`startDate`/`endDate`) and time parsing (`startTime`/`endTime`),
 *   preserving actual remote times over default section configs (`usesCustomTime = true`).
 * - Supports cross-day, multi-day, and all-day events accurately.
 * - Deduplicates across months by `eventId` or stable composite fallback key when `eventId` is null.
 */
object ZxEventParser {
    private val WRAPPER_KEYS = listOf(
        "data", "Data", "items", "Items", "rows", "Rows",
        "result", "Result", "list", "List", "events", "Events"
    )

    private val CORE_KEYS = setOf(
        "eventId", "EventId", "id", "Id", "ID",
        "title", "Title", "name", "Name", "subject", "Subject",
        "location", "Location", "address", "Address", "room", "Room",
        "text", "Text", "remark", "Remark", "description", "Description",
        "typeId", "TypeId", "typeName", "TypeName",
        "startDate", "StartDate", "endDate", "EndDate",
        "startTime", "StartTime", "endTime", "EndTime",
        "start", "Start", "end", "End",
        "allDay", "AllDay", "recurring", "Recurring",
        "color", "Color", "status", "Status",
        "userId", "UserId", "isBusinessEvent", "IsBusinessEvent",
        "teacher", "Teacher", "teacherName", "TeacherName"
    )

    private val ASPNET_DATE_REGEX = Regex("""/Date\((-?\d+)([+-]\d{4})?\)/""")
    private val DATE_ONLY_REGEX = Regex("""^(\d{4})[-/](\d{1,2})[-/](\d{1,2})""")
    private val TIME_ONLY_REGEX = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?""")

    private val FULL_DATETIME_FORMATS = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm"
    )

    private data class ParsedDate(
        val year: Int,
        val month: Int, // 1..12
        val day: Int,
        val isoDate: String,
        val dayOfWeek: Int, // 1 = Mon .. 7 = Sun
        val embeddedMinute: Int? = null
    )

    private data class ParsedTime(
        val minuteOfDay: Int, // 0..1439
        val formattedHHmm: String
    )

    fun extractEventsArray(rawJson: String): JSONArray? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty() || trimmed == "null") return JSONArray()
        val parsed = runCatching { JSONTokener(trimmed).nextValue() }.getOrNull() ?: return null
        return tryExtractArray(parsed)
    }

    private fun tryExtractArray(node: Any?): JSONArray? {
        if (node == null || node == JSONObject.NULL) return JSONArray()
        if (node is JSONArray) return node
        if (node is JSONObject) {
            for (key in WRAPPER_KEYS) {
                if (!node.has(key)) continue
                val child = node.opt(key)
                if (child == null || child == JSONObject.NULL) return JSONArray()
                if (child is JSONArray) return child
                if (child is JSONObject) {
                    val nested = tryExtractArray(child)
                    if (nested != null) return nested
                }
            }
        }
        return null
    }

    /**
     * Parses monthly `(YearMonth, rawJson)` responses strictly, tagging each item with its
     * `sourceMonthKey` and unifying cross-month deduplication.
     */
    fun parseMonthPayloadsWithSource(
        monthPayloads: List<Pair<YearMonth, String>>,
        timeConfig: ScheduleTimeConfigState
    ): Result<List<CourseItem>> = runCatching {
        require(monthPayloads.isNotEmpty()) { "服务端未返回课表数据" }
        var recognizedPayloads = 0
        val deduped = LinkedHashMap<String, CourseItem>()

        for ((ym, raw) in monthPayloads) {
            val arr = extractEventsArray(raw) ?: continue
            recognizedPayloads++
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val item = mapEventObject(obj, timeConfig, ym.key) ?: continue
                val key = ScheduleUiState.syncKeyOf(item)
                if (!deduped.containsKey(key)) {
                    deduped[key] = item
                }
            }
        }

        require(recognizedPayloads > 0) { "课表响应格式异常，无法解析事件列表" }
        deduped.values.sortedWith(
            compareBy<CourseItem> { it.startDate.orEmpty() }
                .thenBy { it.dayOfWeek }
                .thenBy { !it.isAllDay }
                .thenBy { it.startMinute }
        )
    }

    fun parseMonthlyPayloadsStrict(
        rawPayloads: List<String>,
        timeConfig: ScheduleTimeConfigState
    ): Result<List<CourseItem>> = runCatching {
        require(rawPayloads.isNotEmpty()) { "服务端未返回课表数据" }
        var recognizedPayloads = 0
        val deduped = LinkedHashMap<String, CourseItem>()

        for (raw in rawPayloads) {
            val arr = extractEventsArray(raw) ?: continue
            recognizedPayloads++
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val item = mapEventObject(obj, timeConfig, null) ?: continue
                val key = ScheduleUiState.syncKeyOf(item)
                if (!deduped.containsKey(key)) {
                    deduped[key] = item
                }
            }
        }

        require(recognizedPayloads > 0) { "课表响应格式异常，无法解析事件列表" }
        deduped.values.sortedWith(
            compareBy<CourseItem> { it.startDate.orEmpty() }
                .thenBy { it.dayOfWeek }
                .thenBy { !it.isAllDay }
                .thenBy { it.startMinute }
        )
    }

    fun parseMonthlyPayloads(
        rawPayloads: List<String>,
        timeConfig: ScheduleTimeConfigState
    ): List<CourseItem> = parseMonthlyPayloadsStrict(rawPayloads, timeConfig).getOrDefault(emptyList())

    private fun mapEventObject(
        obj: JSONObject,
        timeConfig: ScheduleTimeConfigState,
        sourceMonthKey: String?
    ): CourseItem? {
        val primaryTitle = firstNonBlank(obj, "title", "Title", "name", "Name", "courseName", "CourseName")
        val titleFromSubjectFallback = primaryTitle == null
        val title = primaryTitle
            ?: firstNonBlank(obj, "subject", "Subject")
            ?: return null

        val rawEventId = firstNonBlank(obj, "eventId", "EventId", "id", "Id", "ID", "schId", "SchId")
            ?.takeUnless { it == "0" }
        val location = firstNonBlank(obj, "location", "Location", "address", "Address", "room", "Room", "classroom", "Classroom").orEmpty()
        val notes = firstNonBlank(obj, "text", "Text", "remark", "Remark", "description", "Description").orEmpty()
        val typeId = firstNonBlank(obj, "typeId", "TypeId")
        val rawTypeName = firstNonBlank(obj, "typeName", "TypeName", "category", "Category").orEmpty()
        val eventType = ScheduleEventType.fromTypeName(rawTypeName)

        val userId = firstNonBlank(obj, "userId", "UserId")
        val userName = firstNonBlank(obj, "userName", "UserName")
        val teacher = firstNonBlank(obj, "teacher", "Teacher", "teacherName", "TeacherName", "organizer", "Organizer")
            ?: userName.orEmpty()
        val recurring = firstNonBlank(obj, "recurring", "Recurring")
        val remoteColorHex = firstNonBlank(obj, "color", "Color")
        val status = firstNonBlank(obj, "status", "Status")
        val isBusinessEvent = optNullableBoolean(obj, "isBusinessEvent", "IsBusinessEvent")
        val isAllDay = optNullableBoolean(obj, "allDay", "AllDay") ?: false

        // 1. Parse dates strictly (startDate, endDate; fallback to start/end if older format)
        val parsedStartDate = parseDateFromKeys(obj, "startDate", "StartDate", "start", "Start", "beginDate", "BeginDate")
        val parsedEndDateRaw = parseDateFromKeys(obj, "endDate", "EndDate", "end", "End", "finishDate", "FinishDate")
        val explicitDay = firstPositiveInt(obj, "dayOfWeek", "DayOfWeek", "weekDay", "WeekDay")

        val startDateIso: String?
        val endDateIso: String?
        val dayOfWeek: Int

        if (parsedStartDate != null) {
            startDateIso = parsedStartDate.isoDate
            endDateIso = when {
                parsedEndDateRaw != null && parsedEndDateRaw.isoDate >= parsedStartDate.isoDate -> parsedEndDateRaw.isoDate
                else -> parsedStartDate.isoDate
            }
            dayOfWeek = explicitDay?.coerceIn(1, 7) ?: parsedStartDate.dayOfWeek
        } else if (explicitDay != null) {
            startDateIso = null
            endDateIso = null
            dayOfWeek = explicitDay.coerceIn(1, 7)
        } else {
            return null
        }

        val isMultiDay = startDateIso != null && endDateIso != null && endDateIso > startDateIso

        // 2. Parse times strictly (startTime, endTime; fallback to embedded timestamps from startDate/start)
        val parsedStartTime = parseTimeFromKeys(obj, "startTime", "StartTime", "beginTime", "BeginTime")
            ?: parsedStartDate?.embeddedMinute?.let { ParsedTime(it, ScheduleTimeConfig.formatMinute(it)) }
        val parsedEndTime = parseTimeFromKeys(obj, "endTime", "EndTime", "finishTime", "FinishTime")
            ?: parsedEndDateRaw?.embeddedMinute?.let { ParsedTime(it, ScheduleTimeConfig.formatMinute(it)) }

        val startMinute: Int
        val endMinute: Int
        val startTimeRaw: String?
        val endTimeRaw: String?

        if (isAllDay) {
            startMinute = 0
            endMinute = 23 * 60 + 59
            startTimeRaw = parsedStartTime?.formattedHHmm ?: "00:00"
            endTimeRaw = parsedEndTime?.formattedHHmm ?: "23:59"
        } else {
            val sMin = (parsedStartTime?.minuteOfDay ?: (8 * 60)).coerceIn(0, 23 * 60 + 45)
            val eMin = when {
                parsedEndTime != null && isMultiDay -> parsedEndTime.minuteOfDay.coerceIn(0, 23 * 60 + 59)
                parsedEndTime != null && parsedEndTime.minuteOfDay > sMin -> parsedEndTime.minuteOfDay.coerceAtMost(23 * 60 + 59)
                else -> (sMin + 90).coerceAtMost(23 * 60 + 59)
            }
            startMinute = sMin
            endMinute = eMin
            startTimeRaw = parsedStartTime?.formattedHHmm ?: ScheduleTimeConfig.formatMinute(sMin)
            endTimeRaw = parsedEndTime?.formattedHHmm ?: ScheduleTimeConfig.formatMinute(eMin)
        }

        // Preserve extra compatibility fields (userName, receivers, shareFromUserId, etc.)
        val extraJson = collectExtraFieldsJson(obj)

        val colorIdx = when (eventType) {
            ScheduleEventType.EXAM -> 4 // Distinctive crimson slot fallback
            else -> abs(title.hashCode()) % CoursePalette.swatchNames.size
        }
        val tagLabel = rawTypeName.ifBlank { eventType.defaultLabel }
        val remoteSubjectHint = CourseSubjectClassifier.extractRemoteSubjectHint(
            obj = obj,
            notes = notes,
            excludeSameAsTitle = if (titleFromSubjectFallback) title else null
        )
        val resolvedSubjectCategory = CourseSubjectClassifier.classifyCourse(
            title = title,
            explicitRemoteSubject = remoteSubjectHint,
            tag = tagLabel,
            notes = notes
        )

        val candidate = CourseItem(
            id = "",
            title = title,
            location = location,
            teacher = teacher,
            dayOfWeek = dayOfWeek,
            startMinute = startMinute,
            endMinute = endMinute,
            startSection = null, // Remote events never overwrite actual time with default section timings
            endSection = null,
            usesCustomTime = true,
            startWeek = 1,
            endWeek = 24,
            tag = tagLabel,
            colorIndex = colorIdx,
            source = CourseSource.SYNCED,
            remoteId = rawEventId,
            notes = notes,
            eventType = eventType,
            typeId = typeId,
            typeName = rawTypeName,
            startDate = startDateIso,
            endDate = endDateIso,
            startTimeRaw = startTimeRaw,
            endTimeRaw = endTimeRaw,
            isAllDay = isAllDay,
            recurring = recurring,
            remoteColorHex = remoteColorHex,
            status = status,
            userId = userId,
            isBusinessEvent = isBusinessEvent,
            extraRawJson = extraJson,
            sourceMonthKey = sourceMonthKey ?: startDateIso?.take(7),
            providerId = ScheduleSchoolSource.CAMPUS_PORTAL.id,
            subjectCategory = resolvedSubjectCategory
        )

        val stableDedupKey = ScheduleUiState.syncKeyOf(candidate)
        val stableId = "sync_${abs(stableDedupKey.hashCode())}_${rawEventId ?: startDateIso.orEmpty()}"
        return candidate.copy(id = stableId)
    }

    private fun parseDateFromKeys(obj: JSONObject, vararg keys: String): ParsedDate? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val raw = obj.opt(k) ?: continue
            val parsed = parseDateValue(raw)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parseDateValue(raw: Any): ParsedDate? {
        if (raw is Number) {
            val ms = normalizeEpochMillis(raw.toLong()) ?: return null
            return calendarToParsedDate(Calendar.getInstance().apply { timeInMillis = ms }, includeTime = true)
        }
        val str = raw.toString().trim()
        if (str.isEmpty() || str.equals("null", ignoreCase = true)) return null

        // ASP.NET JSON Date format: /Date(1733100000000)/
        ASPNET_DATE_REGEX.find(str)?.let { m ->
            val ms = m.groupValues[1].toLongOrNull() ?: return null
            return calendarToParsedDate(Calendar.getInstance().apply { timeInMillis = ms }, includeTime = true)
        }

        // Pure numeric timestamp string
        str.toLongOrNull()?.let { v ->
            val ms = normalizeEpochMillis(v) ?: return null
            return calendarToParsedDate(Calendar.getInstance().apply { timeInMillis = ms }, includeTime = true)
        }

        // Try full datetime first so embedded time is preserved if `startTime` is omitted
        for (pattern in FULL_DATETIME_FORMATS) {
            runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.isLenient = false
                val d: Date? = sdf.parse(str)
                if (d != null) {
                    return calendarToParsedDate(Calendar.getInstance().apply { time = d }, includeTime = true)
                }
            }
        }

        // Strict date-only format: yyyy-MM-dd or yyyy/MM/dd (or leading date prefix)
        DATE_ONLY_REGEX.find(str)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val da = m.groupValues[3].toIntOrNull() ?: return null
            if (mo !in 1..12 || da !in 1..31) return null
            val cal = Calendar.getInstance().apply {
                clear()
                set(y, mo - 1, da)
            }
            return calendarToParsedDate(cal, includeTime = false)
        }

        return null
    }

    private fun parseTimeFromKeys(obj: JSONObject, vararg keys: String): ParsedTime? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val raw = obj.opt(k) ?: continue
            val parsed = parseTimeValue(raw)
            if (parsed != null) return parsed
        }
        return null
    }

    private fun parseTimeValue(raw: Any): ParsedTime? {
        val str = raw.toString().trim()
        if (str.isEmpty() || str.equals("null", ignoreCase = true)) return null

        // If a full datetime string was placed into startTime/endTime, extract its HH:mm part cleanly
        val afterDate = if (str.contains("T")) str.substringAfter("T")
        else if (str.contains(" ")) str.substringAfter(" ")
        else str

        TIME_ONLY_REGEX.find(afterDate)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return null
            val min = m.groupValues[2].toIntOrNull() ?: return null
            if (h !in 0..23 || min !in 0..59) return null
            val total = h * 60 + min
            return ParsedTime(
                minuteOfDay = total,
                formattedHHmm = String.format(Locale.US, "%02d:%02d", h, min)
            )
        }
        return null
    }

    private fun calendarToParsedDate(cal: Calendar, includeTime: Boolean): ParsedDate {
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val iso = String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
        val embedded = if (includeTime) cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE) else null
        return ParsedDate(
            year = y,
            month = m,
            day = d,
            isoDate = iso,
            dayOfWeek = calendarDayToIso(cal.get(Calendar.DAY_OF_WEEK)),
            embeddedMinute = embedded
        )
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

    private fun normalizeEpochMillis(v: Long): Long? = when {
        v in 1_000_000_000L..9_999_999_999L -> v * 1000L
        v > 10_000_000_000L -> v
        else -> null
    }

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.optString(k).trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) return v
        }
        return null
    }

    private fun firstPositiveInt(obj: JSONObject, vararg keys: String): Int? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.optInt(k, -1)
            if (v > 0) return v
        }
        return null
    }

    private fun optNullableBoolean(obj: JSONObject, vararg keys: String): Boolean? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)
            when (v) {
                is Boolean -> return v
                is Number -> return v.toInt() != 0
                is String -> {
                    val s = v.trim().lowercase()
                    if (s == "true" || s == "1") return true
                    if (s == "false" || s == "0") return false
                }
            }
        }
        return null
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

package com.zhixu.app.data.schedule

import android.content.Context
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.SectionSlot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PersistedScheduleBundle(
    val courses: List<CourseItem>,
    val sections: List<SectionSlot>,
    val defaultBreakMinutes: Int,
    val afternoonBoundaryMinute: Int,
    val eveningBoundaryMinute: Int,
    val lastSyncTimeMillis: Long,
    val demoCoursesCleared: Boolean = false,
    val syncMonthCount: Int = ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT,
    val syncMonthCountCustomized: Boolean = false,
    val userTitleColors: Map<String, String> = emptyMap(),
    val autoTitleColors: Map<String, String> = emptyMap(),
    val activeSchoolSource: ScheduleSchoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
    val baseTeachingWeek: Int = ScheduleTimeConfig.BASE_CURRENT_WEEK,
    val baseTeachingWeekAnchoredMondayIso: String = "",
    val semesterFirstWeekDateMillis: Long = 0L,
    val semesterMaxWeek: Int = 20,
    val schoolTimeConfigs: Map<ScheduleSchoolSource, SchoolTimeConfigSnapshot> = emptyMap()
)

/**
 * Local JSON persistence for courses (manual + full-schema synced), custom time configuration,
 * demo-cleared state, and user-configurable sync month range.
 */
class ScheduleLocalStore(context: Context) {
    private val appContext = context.applicationContext
    private val storeFile: File
        get() = File(appContext.filesDir, "schedule_local_store.json")

    fun lastModifiedMillis(): Long = storeFile.takeIf { it.exists() }?.lastModified() ?: 0L

    @Synchronized
    fun load(): PersistedScheduleBundle? {
        val file = storeFile
        if (!file.exists()) return null
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val coursesArr = root.optJSONArray("courses") ?: JSONArray()
            val courses = mutableListOf<CourseItem>()
            for (i in 0 until coursesArr.length()) {
                val c = coursesArr.optJSONObject(i) ?: continue
                val typeName = c.optString("typeName")
                val parsedEventType = runCatching {
                    ScheduleEventType.valueOf(c.optString("eventType"))
                }.getOrElse { ScheduleEventType.fromTypeName(typeName) }

                courses.add(
                    CourseItem(
                        id = c.optString("id"),
                        title = c.optString("title"),
                        location = c.optString("location"),
                        teacher = c.optString("teacher"),
                        dayOfWeek = c.optInt("dayOfWeek", 1).coerceIn(1, 7),
                        startMinute = c.optInt("startMinute", 8 * 60),
                        endMinute = c.optInt("endMinute", 9 * 60 + 40),
                        startSection = if (c.has("startSection") && !c.isNull("startSection")) c.optInt("startSection") else null,
                        endSection = if (c.has("endSection") && !c.isNull("endSection")) c.optInt("endSection") else null,
                        usesCustomTime = c.optBoolean("usesCustomTime", false),
                        startWeek = c.optInt("startWeek", 1),
                        endWeek = c.optInt("endWeek", 18),
                        tag = c.optString("tag", "必修"),
                        colorIndex = c.optInt("colorIndex", 0),
                        source = runCatching { CourseSource.valueOf(c.optString("source", "MANUAL")) }
                            .getOrDefault(CourseSource.MANUAL),
                        remoteId = optNullableString(c, "remoteId"),
                        notes = c.optString("notes"),
                        eventType = parsedEventType,
                        typeId = optNullableString(c, "typeId"),
                        typeName = typeName,
                        startDate = optNullableString(c, "startDate"),
                        endDate = optNullableString(c, "endDate"),
                        startTimeRaw = optNullableString(c, "startTimeRaw"),
                        endTimeRaw = optNullableString(c, "endTimeRaw"),
                        isAllDay = c.optBoolean("isAllDay", false),
                        recurring = optNullableString(c, "recurring"),
                        remoteColorHex = optNullableString(c, "remoteColorHex"),
                        status = optNullableString(c, "status"),
                        userId = optNullableString(c, "userId"),
                        isBusinessEvent = if (c.has("isBusinessEvent") && !c.isNull("isBusinessEvent")) c.optBoolean("isBusinessEvent") else null,
                        extraRawJson = optNullableString(c, "extraRawJson"),
                        sourceMonthKey = optNullableString(c, "sourceMonthKey"),
                        providerId = optNullableString(c, "providerId"),
                        activeWeeks = readIntList(c.optJSONArray("activeWeeks")),
                        classWeek = optNullableString(c, "classWeek"),
                        classWeekDetails = optNullableString(c, "classWeekDetails"),
                        classTimeRaw = optNullableString(c, "classTimeRaw"),
                        buildingName = c.optString("buildingName"),
                        classroomName = c.optString("classroomName"),
                        classGroup = c.optString("classGroup"),
                        assessmentMethod = c.optString("assessmentMethod"),
                        courseNo = c.optString("courseNo"),
                        remoteCourseId = c.optString("remoteCourseId"),
                        lessonConfigId = c.optString("lessonConfigId"),
                        sourceWeekNumber = if (c.has("sourceWeekNumber") && !c.isNull("sourceWeekNumber")) c.optInt("sourceWeekNumber") else null,
                        subjectCategory = c.optString("subjectCategory").trim()
                    )
                )
            }

            val sectionsArr = root.optJSONArray("sections") ?: JSONArray()
            val sections = mutableListOf<SectionSlot>()
            for (i in 0 until sectionsArr.length()) {
                val s = sectionsArr.optJSONObject(i) ?: continue
                sections.add(
                    SectionSlot(
                        section = s.optInt("section", i + 1),
                        startMinute = s.optInt("startMinute", 8 * 60),
                        endMinute = s.optInt("endMinute", 8 * 60 + 45)
                    )
                )
            }

            val demoCleared = root.optBoolean("demoCoursesCleared", false) ||
                courses.any { it.source == CourseSource.SYNCED }
            val effectiveCourses = if (demoCleared) {
                courses.filterNot { it.source == CourseSource.DEMO }
            } else {
                courses
            }

            val userTitleColors = readStringMap(root.optJSONObject("userTitleColors"))
            val autoTitleColors = readStringMap(root.optJSONObject("autoTitleColors"))
            val customizedRange = root.optBoolean("syncMonthCountCustomized", false)
            val resolvedSyncMonthCount = if (customizedRange) {
                root.optInt("syncMonthCount", ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT).coerceIn(1, 12)
            } else {
                ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT
            }

            val resolvedSchoolSource = ScheduleSchoolSource.fromId(optNullableString(root, "activeSchoolSource"))
            val resolvedTeachingWeek = root.optInt("baseTeachingWeek", ScheduleTimeConfig.BASE_CURRENT_WEEK)
                .coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)

            val schoolConfigsObj = root.optJSONObject("schoolTimeConfigs")
            val schoolTimeConfigs = LinkedHashMap<ScheduleSchoolSource, SchoolTimeConfigSnapshot>()
            if (schoolConfigsObj != null) {
                ScheduleSchoolSource.entries.forEach { src ->
                    val cfgObj = schoolConfigsObj.optJSONObject(src.id) ?: return@forEach
                    val secArr = cfgObj.optJSONArray("sections") ?: JSONArray()
                    val parsedSecs = mutableListOf<SectionSlot>()
                    for (i in 0 until secArr.length()) {
                        val s = secArr.optJSONObject(i) ?: continue
                        parsedSecs.add(
                            SectionSlot(
                                section = s.optInt("section", i + 1),
                                startMinute = s.optInt("startMinute", 8 * 60),
                                endMinute = s.optInt("endMinute", 8 * 60 + 45)
                            )
                        )
                    }
                    if (parsedSecs.isNotEmpty()) {
                        val origin = runCatching {
                            TimeConfigOrigin.valueOf(cfgObj.optString("origin", TimeConfigOrigin.DEFAULT.name))
                        }.getOrDefault(TimeConfigOrigin.DEFAULT)
                        schoolTimeConfigs[src] = SchoolTimeConfigSnapshot(
                            schoolSource = src,
                            sections = parsedSecs,
                            defaultBreakMinutes = cfgObj.optInt("defaultBreakMinutes", 10),
                            afternoonBoundaryMinute = cfgObj.optInt("afternoonBoundaryMinute", 12 * 60),
                            eveningBoundaryMinute = cfgObj.optInt("eveningBoundaryMinute", 18 * 60),
                            origin = origin,
                            lastSyncedAtMillis = cfgObj.optLong("lastSyncedAtMillis", 0L),
                            mappingSummary = optNullableString(cfgObj, "mappingSummary")
                        )
                    }
                }
            }
            // Migrate legacy single-table sections to the active school if per-school map wasn't persisted yet
            if (schoolTimeConfigs.isEmpty() && sections.isNotEmpty()) {
                schoolTimeConfigs[resolvedSchoolSource] = SchoolTimeConfigSnapshot(
                    schoolSource = resolvedSchoolSource,
                    sections = sections,
                    defaultBreakMinutes = root.optInt("defaultBreakMinutes", 10),
                    afternoonBoundaryMinute = root.optInt("afternoonBoundaryMinute", 12 * 60),
                    eveningBoundaryMinute = root.optInt("eveningBoundaryMinute", 18 * 60),
                    origin = TimeConfigOrigin.DEFAULT
                )
            }

            PersistedScheduleBundle(
                courses = effectiveCourses,
                sections = sections,
                defaultBreakMinutes = root.optInt("defaultBreakMinutes", 10),
                afternoonBoundaryMinute = root.optInt("afternoonBoundaryMinute", 12 * 60),
                eveningBoundaryMinute = root.optInt("eveningBoundaryMinute", 18 * 60),
                lastSyncTimeMillis = root.optLong("lastSyncTimeMillis", 0L),
                demoCoursesCleared = demoCleared,
                syncMonthCount = resolvedSyncMonthCount,
                syncMonthCountCustomized = customizedRange,
                userTitleColors = userTitleColors,
                autoTitleColors = autoTitleColors,
                activeSchoolSource = resolvedSchoolSource,
                baseTeachingWeek = resolvedTeachingWeek,
                baseTeachingWeekAnchoredMondayIso = optNullableString(root, "baseTeachingWeekAnchoredMondayIso").orEmpty(),
                semesterFirstWeekDateMillis = root.optLong("semesterFirstWeekDateMillis", 0L),
                semesterMaxWeek = root.optInt("semesterMaxWeek", 20).coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK),
                schoolTimeConfigs = schoolTimeConfigs
            )
        }.getOrNull()
    }

    @Synchronized
    fun save(
        courses: List<CourseItem>,
        timeConfig: ScheduleTimeConfigState,
        lastSyncTimeMillis: Long,
        demoCoursesCleared: Boolean = false,
        syncMonthCount: Int = ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT,
        syncMonthCountCustomized: Boolean = false,
        userTitleColors: Map<String, String> = emptyMap(),
        autoTitleColors: Map<String, String> = emptyMap(),
        activeSchoolSource: ScheduleSchoolSource = ScheduleSchoolSource.CAMPUS_PORTAL,
        baseTeachingWeek: Int = ScheduleTimeConfig.BASE_CURRENT_WEEK,
        baseTeachingWeekAnchoredMondayIso: String = "",
        semesterFirstWeekDateMillis: Long = 0L,
        semesterMaxWeek: Int = 20,
        schoolTimeConfigs: Map<ScheduleSchoolSource, SchoolTimeConfigSnapshot> = emptyMap()
    ) {
        runCatching {
            val effectiveDemoCleared = demoCoursesCleared || courses.any { it.source == CourseSource.SYNCED }
            val coursesToWrite = if (effectiveDemoCleared) {
                courses.filterNot { it.source == CourseSource.DEMO }
            } else {
                courses
            }
            val root = JSONObject().apply {
                put("lastSyncTimeMillis", lastSyncTimeMillis)
                put("demoCoursesCleared", effectiveDemoCleared)
                put("syncMonthCount", syncMonthCount.coerceIn(1, 12))
                put("syncMonthCountCustomized", syncMonthCountCustomized)
                put("activeSchoolSource", activeSchoolSource.id)
                put("baseTeachingWeek", baseTeachingWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
                if (baseTeachingWeekAnchoredMondayIso.isNotBlank()) {
                    put("baseTeachingWeekAnchoredMondayIso", baseTeachingWeekAnchoredMondayIso)
                }
                put("semesterFirstWeekDateMillis", semesterFirstWeekDateMillis)
                put("semesterMaxWeek", semesterMaxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
                put("defaultBreakMinutes", timeConfig.defaultBreakMinutes)
                put("afternoonBoundaryMinute", timeConfig.afternoonBoundaryMinute)
                put("eveningBoundaryMinute", timeConfig.eveningBoundaryMinute)

                val coursesArr = JSONArray()
                coursesToWrite.forEach { item ->
                    coursesArr.put(
                        JSONObject().apply {
                            put("id", item.id)
                            put("title", item.title)
                            put("location", item.location)
                            put("teacher", item.teacher)
                            put("dayOfWeek", item.dayOfWeek)
                            put("startMinute", item.startMinute)
                            put("endMinute", item.endMinute)
                            if (item.startSection != null) put("startSection", item.startSection)
                            if (item.endSection != null) put("endSection", item.endSection)
                            put("usesCustomTime", item.usesCustomTime)
                            put("startWeek", item.startWeek)
                            put("endWeek", item.endWeek)
                            put("tag", item.tag)
                            put("colorIndex", item.colorIndex)
                            put("source", item.source.name)
                            if (item.remoteId != null) put("remoteId", item.remoteId)
                            put("notes", item.notes)
                            put("eventType", item.eventType.name)
                            if (item.typeId != null) put("typeId", item.typeId)
                            put("typeName", item.typeName)
                            if (item.startDate != null) put("startDate", item.startDate)
                            if (item.endDate != null) put("endDate", item.endDate)
                            if (item.startTimeRaw != null) put("startTimeRaw", item.startTimeRaw)
                            if (item.endTimeRaw != null) put("endTimeRaw", item.endTimeRaw)
                            put("isAllDay", item.isAllDay)
                            if (item.recurring != null) put("recurring", item.recurring)
                            if (item.remoteColorHex != null) put("remoteColorHex", item.remoteColorHex)
                            if (item.status != null) put("status", item.status)
                            if (item.userId != null) put("userId", item.userId)
                            if (item.isBusinessEvent != null) put("isBusinessEvent", item.isBusinessEvent)
                            if (item.extraRawJson != null) put("extraRawJson", item.extraRawJson)
                            if (item.sourceMonthKey != null) put("sourceMonthKey", item.sourceMonthKey)
                            if (item.providerId != null) put("providerId", item.providerId)
                            if (item.activeWeeks.isNotEmpty()) {
                                val weeksArr = JSONArray()
                                item.activeWeeks.forEach { weeksArr.put(it) }
                                put("activeWeeks", weeksArr)
                            }
                            if (item.classWeek != null) put("classWeek", item.classWeek)
                            if (item.classWeekDetails != null) put("classWeekDetails", item.classWeekDetails)
                            if (item.classTimeRaw != null) put("classTimeRaw", item.classTimeRaw)
                            if (item.buildingName.isNotBlank()) put("buildingName", item.buildingName)
                            if (item.classroomName.isNotBlank()) put("classroomName", item.classroomName)
                            if (item.classGroup.isNotBlank()) put("classGroup", item.classGroup)
                            if (item.assessmentMethod.isNotBlank()) put("assessmentMethod", item.assessmentMethod)
                            if (item.courseNo.isNotBlank()) put("courseNo", item.courseNo)
                            if (item.remoteCourseId.isNotBlank()) put("remoteCourseId", item.remoteCourseId)
                            if (item.lessonConfigId.isNotBlank()) put("lessonConfigId", item.lessonConfigId)
                            if (item.sourceWeekNumber != null) put("sourceWeekNumber", item.sourceWeekNumber)
                            val subjectToWrite = item.resolvedSubjectCategory
                            if (subjectToWrite.isNotBlank()) put("subjectCategory", subjectToWrite)
                        }
                    )
                }
                put("courses", coursesArr)

                val secArr = JSONArray()
                timeConfig.sections.forEach { slot ->
                    secArr.put(
                        JSONObject().apply {
                            put("section", slot.section)
                            put("startMinute", slot.startMinute)
                            put("endMinute", slot.endMinute)
                        }
                    )
                }
                put("sections", secArr)
                if (schoolTimeConfigs.isNotEmpty()) {
                    val mapObj = JSONObject()
                    schoolTimeConfigs.forEach { (src, snap) ->
                        val cfgObj = JSONObject().apply {
                            put("defaultBreakMinutes", snap.defaultBreakMinutes)
                            put("afternoonBoundaryMinute", snap.afternoonBoundaryMinute)
                            put("eveningBoundaryMinute", snap.eveningBoundaryMinute)
                            put("origin", snap.origin.name)
                            put("lastSyncedAtMillis", snap.lastSyncedAtMillis)
                            if (!snap.mappingSummary.isNullOrBlank()) put("mappingSummary", snap.mappingSummary)
                            val arr = JSONArray()
                            snap.sections.forEach { slot ->
                                arr.put(
                                    JSONObject().apply {
                                        put("section", slot.section)
                                        put("startMinute", slot.startMinute)
                                        put("endMinute", slot.endMinute)
                                    }
                                )
                            }
                            put("sections", arr)
                        }
                        mapObj.put(src.id, cfgObj)
                    }
                    put("schoolTimeConfigs", mapObj)
                }
                put("userTitleColors", writeStringMap(userTitleColors))
                put("autoTitleColors", writeStringMap(autoTitleColors))
            }

            val tmp = File(appContext.filesDir, "schedule_local_store.json.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(storeFile)) {
                storeFile.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.optString(key).takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun readStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = optNullableString(obj, k) ?: continue
            out[k] = v
        }
        return out
    }

    private fun writeStringMap(map: Map<String, String>): JSONObject {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj
    }

    private fun readIntList(arr: JSONArray?): List<Int> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = mutableListOf<Int>()
        for (i in 0 until arr.length()) {
            val v = arr.optInt(i, -1)
            if (v > 0) out.add(v)
        }
        return out.distinct().sorted()
    }
}

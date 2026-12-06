package com.zhixu.app.data.schedule.calendar

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.zhixu.app.data.homework.CalendarExportEventEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.schedule.ActiveScheduleSnapshot
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.TimeZone

data class DeviceCalendarInfo(
    val id: Long,
    val displayName: String,
    val accountName: String,
    val accountType: String,
    val colorInt: Int,
    val isPrimary: Boolean
)

data class CalendarEventPayload(
    val title: String,
    val location: String,
    val description: String,
    val startMillis: Long,
    val endMillis: Long,
    val timeZoneId: String,
    val isAllDay: Boolean
)

data class CalendarExportResult(
    val totalOccurrences: Int,
    val insertedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val batchId: String,
    val targetCalendarName: String,
    val errorMessage: String? = null
)

data class CalendarDeleteResult(
    val deletedCount: Int,
    val alreadyGoneCount: Int,
    val failedCount: Int,
    val errorMessage: String? = null
)

/**
 * Abstraction over Android [CalendarContract.Events] operations so batch export, duplicate
 * prevention, in-place updates, and exact-ID-only deletion can be exhaustively unit-tested.
 */
interface SystemCalendarGateway {
    fun eventExists(eventId: Long): Boolean
    fun insertEvent(calendarId: Long, payload: CalendarEventPayload): Long?
    fun updateEvent(eventId: Long, payload: CalendarEventPayload): Boolean
    fun deleteEventById(eventId: Long): Boolean
}

class AndroidSystemCalendarGateway(
    private val contentResolver: ContentResolver
) : SystemCalendarGateway {

    override fun eventExists(eventId: Long): Boolean {
        if (eventId <= 0L) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.DELETED
        )
        return runCatching {
            contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val deletedIdx = cursor.getColumnIndex(CalendarContract.Events.DELETED)
                val deleted = if (deletedIdx >= 0) cursor.getInt(deletedIdx) else 0
                deleted == 0
            } ?: false
        }.getOrDefault(false)
    }

    override fun insertEvent(calendarId: Long, payload: CalendarEventPayload): Long? {
        val values = buildContentValues(calendarId = calendarId, payload = payload)
        val insertedUri = contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return null
        return runCatching { ContentUris.parseId(insertedUri) }.getOrNull()?.takeIf { it > 0L }
    }

    override fun updateEvent(eventId: Long, payload: CalendarEventPayload): Boolean {
        if (eventId <= 0L) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val values = buildContentValues(calendarId = null, payload = payload)
        return contentResolver.update(uri, values, null, null) > 0
    }

    override fun deleteEventById(eventId: Long): Boolean {
        if (eventId <= 0L) return false
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        return contentResolver.delete(uri, null, null) > 0
    }

    private fun buildContentValues(
        calendarId: Long?,
        payload: CalendarEventPayload
    ): ContentValues = ContentValues().apply {
        if (calendarId != null) {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
        }
        put(CalendarContract.Events.TITLE, payload.title)
        put(CalendarContract.Events.EVENT_LOCATION, payload.location)
        put(CalendarContract.Events.DESCRIPTION, payload.description)
        put(CalendarContract.Events.DTSTART, payload.startMillis)
        put(CalendarContract.Events.DTEND, payload.endMillis)
        put(CalendarContract.Events.EVENT_TIMEZONE, payload.timeZoneId)
        put(CalendarContract.Events.ALL_DAY, if (payload.isAllDay) 1 else 0)
        put(CalendarContract.Events.HAS_ALARM, 0)
    }
}

/**
 * Batch exports ZHIXU schedules into Android System Calendar via [CalendarContract] and supports
 * exact one-tap removal strictly by persisted `Events._ID`:
 * - Expands ONLY real active teaching occurrences (odd/even, discontinuous weeks, explicit dates,
 *   cross-period and lunch/evening breaks). NEVER writes non-teaching weeks.
 * - Idempotent upsert keyed by `(targetCalendarId, instanceKey)` + `contentHash`: skips unchanged
 *   events, updates modified events in-place, inserts new or manually-removed events.
 * - One-tap deletion deletes ONLY ZHIXU-recorded Event IDs; NEVER fuzzy-matches by title/date and
 *   NEVER modifies or deletes any user calendar event outside ZHIXU's Room registry.
 * - Zero school names, domains, cookies, or secrets in event descriptions or logs.
 */
object SystemCalendarSyncManager {

    fun hasCalendarPermissions(context: Context): Boolean {
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val write = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        return read && write
    }

    suspend fun listWritableCalendars(context: Context): List<DeviceCalendarInfo> =
        withContext(Dispatchers.IO) {
            if (!hasCalendarPermissions(context)) return@withContext emptyList()
            val projection = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.CALENDAR_COLOR,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.IS_PRIMARY
            )
            val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?"
            val selectionArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())

            val result = mutableListOf<DeviceCalendarInfo>()
            runCatching {
                context.contentResolver.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
                    val nameIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME)
                    val accNameIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_NAME)
                    val accTypeIdx = cursor.getColumnIndex(CalendarContract.Calendars.ACCOUNT_TYPE)
                    val colorIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_COLOR)
                    val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val accountName = if (accNameIdx >= 0) cursor.getString(accNameIdx).orEmpty() else ""
                        val accountType = if (accTypeIdx >= 0) cursor.getString(accTypeIdx).orEmpty() else ""
                        val colorInt = if (colorIdx >= 0) cursor.getInt(colorIdx) else 0xFF3A82F6.toInt()
                        val isPrimary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                        result.add(
                            DeviceCalendarInfo(
                                id = id,
                                displayName = displayName.ifBlank { accountName.ifBlank { "日历 #$id" } },
                                accountName = accountName,
                                accountType = accountType,
                                colorInt = colorInt,
                                isPrimary = isPrimary
                            )
                        )
                    }
                }
            }
            result.sortedWith(compareByDescending<DeviceCalendarInfo> { it.isPrimary }.thenBy { it.displayName })
        }

    suspend fun exportScheduleToCalendar(
        context: Context,
        targetCalendar: DeviceCalendarInfo,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): CalendarExportResult = withContext(Dispatchers.IO) {
        if (!hasCalendarPermissions(context)) {
            return@withContext CalendarExportResult(
                totalOccurrences = 0,
                insertedCount = 0,
                updatedCount = 0,
                skippedCount = 0,
                failedCount = 0,
                batchId = "",
                targetCalendarName = targetCalendar.displayName,
                errorMessage = "未授予系统日历读写权限"
            )
        }
        val appContext = context.applicationContext
        val snapshot = ScheduleOccurrenceResolver.loadActiveSnapshot(appContext)
        val dao = HomeworkDatabase.getInstance(appContext).dao()
        val gateway = AndroidSystemCalendarGateway(appContext.contentResolver)
        exportOccurrences(
            targetCalendar = targetCalendar,
            snapshot = snapshot,
            dao = dao,
            gateway = gateway,
            onProgress = onProgress
        )
    }

    /**
     * Core export engine separated from Android Context for deterministic unit testing.
     */
    suspend fun exportOccurrences(
        targetCalendar: DeviceCalendarInfo,
        snapshot: ActiveScheduleSnapshot,
        dao: HomeworkDao,
        gateway: SystemCalendarGateway,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): CalendarExportResult {
        val occurrences = ScheduleOccurrenceResolver.resolveAllSemesterOccurrences(
            snapshot = snapshot,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        val batchId = "zhixu_batch_$nowMillis"
        if (occurrences.isEmpty()) {
            return CalendarExportResult(
                totalOccurrences = 0,
                insertedCount = 0,
                updatedCount = 0,
                skippedCount = 0,
                failedCount = 0,
                batchId = batchId,
                targetCalendarName = targetCalendar.displayName
            )
        }

        var inserted = 0
        var updated = 0
        var skipped = 0
        var failed = 0
        var firstError: String? = null

        occurrences.forEachIndexed { index, occ ->
            val registryKey = "cal:${targetCalendar.id}|${occ.instanceKey}"
            val payload = buildPayload(occ, timeZone)
            val outcome = runCatching {
                val existing = dao.getCalendarExportEvent(registryKey)
                if (existing != null && gateway.eventExists(existing.calendarEventId)) {
                    if (existing.contentHash == occ.contentHash) {
                        skipped++
                    } else {
                        val ok = gateway.updateEvent(existing.calendarEventId, payload)
                        if (ok) {
                            dao.upsertCalendarExportEvent(
                                existing.copy(
                                    targetCalendarName = targetCalendar.displayName,
                                    batchId = batchId,
                                    courseTitle = occ.course.title,
                                    courseDateIso = occ.day.isoDate,
                                    startTimeMillis = occ.startMillis,
                                    endTimeMillis = occ.endMillis,
                                    location = occ.course.location,
                                    contentHash = occ.contentHash,
                                    exportedAt = nowMillis
                                )
                            )
                            updated++
                        } else {
                            failed++
                            if (firstError == null) firstError = "更新日历事件失败"
                        }
                    }
                } else {
                    val newEventId = gateway.insertEvent(targetCalendar.id, payload)
                    if (newEventId != null && newEventId > 0L) {
                        dao.upsertCalendarExportEvent(
                            CalendarExportEventEntity(
                                instanceKey = registryKey,
                                calendarEventId = newEventId,
                                targetCalendarId = targetCalendar.id,
                                targetCalendarName = targetCalendar.displayName,
                                batchId = batchId,
                                courseId = occ.course.id,
                                courseTitle = occ.course.title,
                                courseDateIso = occ.day.isoDate,
                                startTimeMillis = occ.startMillis,
                                endTimeMillis = occ.endMillis,
                                location = occ.course.location,
                                contentHash = occ.contentHash,
                                exportedAt = nowMillis
                            )
                        )
                        inserted++
                    } else {
                        failed++
                        if (firstError == null) firstError = "系统日历未返回有效事件 ID"
                    }
                }
            }
            if (outcome.isFailure) {
                failed++
                if (firstError == null) {
                    firstError = outcome.exceptionOrNull()?.message ?: "写入系统日历异常"
                }
            }
            onProgress?.invoke(index + 1, occurrences.size)
        }

        return CalendarExportResult(
            totalOccurrences = occurrences.size,
            insertedCount = inserted,
            updatedCount = updated,
            skippedCount = skipped,
            failedCount = failed,
            batchId = batchId,
            targetCalendarName = targetCalendar.displayName,
            errorMessage = firstError
        )
    }

    suspend fun deleteAllExportedEvents(
        context: Context,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): CalendarDeleteResult = withContext(Dispatchers.IO) {
        if (!hasCalendarPermissions(context)) {
            return@withContext CalendarDeleteResult(
                deletedCount = 0,
                alreadyGoneCount = 0,
                failedCount = 0,
                errorMessage = "未授予系统日历读写权限，无法删除已写入日程"
            )
        }
        val appContext = context.applicationContext
        val dao = HomeworkDatabase.getInstance(appContext).dao()
        val gateway = AndroidSystemCalendarGateway(appContext.contentResolver)
        deleteRecordedEvents(dao = dao, gateway = gateway, onProgress = onProgress)
    }

    /**
     * Exact-ID-only deletion engine:
     * - Deletes ONLY events whose exact `calendarEventId` is stored in Room `calendar_exported_events`.
     * - Cleans up local records for events already manually deleted by the user.
     * - Retains local records for any event whose deletion fails so the user can retry safely.
     */
    suspend fun deleteRecordedEvents(
        dao: HomeworkDao,
        gateway: SystemCalendarGateway,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): CalendarDeleteResult {
        val records = dao.allCalendarExportEvents()
        if (records.isEmpty()) {
            return CalendarDeleteResult(deletedCount = 0, alreadyGoneCount = 0, failedCount = 0)
        }

        var deleted = 0
        var alreadyGone = 0
        var failed = 0
        var firstError: String? = null

        records.forEachIndexed { index, record ->
            val outcome = runCatching {
                if (!gateway.eventExists(record.calendarEventId)) {
                    dao.deleteCalendarExportEvent(record.instanceKey)
                    alreadyGone++
                } else {
                    val removed = gateway.deleteEventById(record.calendarEventId)
                    if (removed) {
                        dao.deleteCalendarExportEvent(record.instanceKey)
                        deleted++
                    } else {
                        failed++
                        if (firstError == null) firstError = "部分日历事件未能删除，可稍后重试"
                    }
                }
            }
            if (outcome.isFailure) {
                failed++
                if (firstError == null) {
                    firstError = outcome.exceptionOrNull()?.message ?: "删除日历事件时发生异常"
                }
            }
            onProgress?.invoke(index + 1, records.size)
        }

        return CalendarDeleteResult(
            deletedCount = deleted,
            alreadyGoneCount = alreadyGone,
            failedCount = failed,
            errorMessage = firstError
        )
    }

    private fun buildPayload(
        occ: ResolvedCourseOccurrence,
        timeZone: TimeZone
    ): CalendarEventPayload {
        val descLines = buildList {
            add("第${occ.teachingWeek}周 · ${occ.sectionLabel}")
            val teacher = occ.course.teacher.trim()
            if (teacher.isNotEmpty()) add("教师：$teacher")
            val notes = occ.course.notes.trim()
            if (notes.isNotEmpty()) add("备注：$notes")
            add("由知序课表写入")
        }

        return if (occ.isAllDay) {
            val utc = TimeZone.getTimeZone("UTC")
            val startUtc = Calendar.getInstance(utc).apply {
                clear()
                set(occ.day.year, occ.day.month - 1, occ.day.dayOfMonth, 0, 0, 0)
            }
            val endUtc = (startUtc.clone() as Calendar).apply {
                add(Calendar.DAY_OF_MONTH, 1)
            }
            CalendarEventPayload(
                title = occ.course.title,
                location = occ.course.location.trim(),
                description = descLines.joinToString("\n"),
                startMillis = startUtc.timeInMillis,
                endMillis = endUtc.timeInMillis,
                timeZoneId = "UTC",
                isAllDay = true
            )
        } else {
            CalendarEventPayload(
                title = occ.course.title,
                location = occ.course.location.trim(),
                description = descLines.joinToString("\n"),
                startMillis = occ.startMillis,
                endMillis = occ.endMillis.coerceAtLeast(occ.startMillis + 15L * 60_000L),
                timeZoneId = timeZone.id,
                isAllDay = false
            )
        }
    }
}

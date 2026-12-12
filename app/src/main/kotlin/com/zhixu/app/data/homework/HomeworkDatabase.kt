/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.zhixu.app.data.schedule.background.CourseBackgroundCropParams
import com.zhixu.app.data.schedule.background.CourseBackgroundFillMode
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBackgroundScope
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "courses")
data class ChaoxingCourseEntity(
    @PrimaryKey val id: String,
    val name: String,
    val clazzId: String,
    val teacher: String = "",
    val subject: String = Subject.OTHER.code,
    val updatedAt: Long = 0L,
    val cpi: String = ""
)

@Entity(
    tableName = "tasks",
    indices = [Index("courseId"), Index("status"), Index("dueAt")]
)
data class HomeworkTaskEntity(
    @PrimaryKey val key: String,
    val courseId: String,
    val courseName: String,
    val clazzId: String,
    val subject: String,
    val type: String,
    val title: String,
    val status: String,
    val statusText: String,
    val dueAt: Long? = null,
    val startAt: Long? = null,
    val submittedAt: Long? = null,
    val score: String? = null,
    val url: String = "",
    val answerUrl: String = "",
    val detailFetchedAt: Long = 0L,
    val requirementsSummary: String = "",
    val questionCount: Int = 0,
    val firstSeenAt: Long = 0L,
    val updatedAt: Long = 0L,
    val isPreviewDemo: Int = 0,
    val cpi: String = "",
    val workId: String = "",
    val workAnswerId: String = "",
    val oldWorkId: String = "",
    val workEnc: String = ""
)

@Entity(
    tableName = "status_history",
    indices = [Index("taskKey"), Index("at")]
)
data class StatusHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val taskKey: String,
    val fromStatus: String,
    val toStatus: String,
    val at: Long
)

@Entity(
    tableName = "task_questions",
    primaryKeys = ["taskKey", "orderIndex"],
    indices = [Index("taskKey")]
)
data class HomeworkQuestionEntity(
    val taskKey: String,
    val orderIndex: Int,
    val questionType: String,
    val typeLabel: String,
    val scoreText: String?,
    val stem: String,
    val optionsJson: String,
    val imageUrlsJson: String,
    val extraHint: String?
)

@Entity(
    tableName = "task_attachments",
    primaryKeys = ["taskKey", "attachmentId"],
    indices = [Index("taskKey")]
)
data class HomeworkAttachmentEntity(
    val taskKey: String,
    val attachmentId: String,
    val name: String,
    val url: String,
    val objectId: String?,
    val fileType: String,
    val sizeText: String?,
    val mimeType: String?,
    val source: String
)

/**
 * Independent persistent local file registry for user-downloaded homework attachments.
 * Survives homework sync updates, logout, and task deletion until explicitly removed by the user in Files.
 */
@Entity(
    tableName = "local_files",
    indices = [
        Index("objectId"),
        Index("attachmentId"),
        Index("taskKey"),
        Index("courseName"),
        Index("fileType"),
        Index("contentUri"),
        Index("linkedCourseKey"),
        Index("subjectCode"),
        Index("collectionId")
    ]
)
data class LocalFileEntity(
    @PrimaryKey val localFileId: String,
    val attachmentId: String,
    val objectId: String?,
    val sourceUrl: String,
    val resolvedDownloadUrl: String,
    val fileName: String,
    val localPath: String,
    val fileType: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val taskKey: String,
    val taskTitle: String,
    val courseId: String,
    val courseName: String,
    val savedAt: Long,
    val downloadState: String,
    val contentUri: String = "",
    val fileOrigin: String = LocalFileOrigin.LEGACY_ATTACHMENT.wire,
    val originalFileName: String = "",
    val originalFileType: String = "",
    val previewPageIndex: Int = 0,
    val previewPageCount: Int = 0,
    val linkedCourseKey: String = "",
    val subjectCode: String = "",
    val collectionId: String = ""
)

/**
 * Per-homework Collection grouping all saved attachments & preview pages of a single assignment
 * under `Subject -> Course -> Homework Collection -> Attachment -> Preview Pages`.
 */
@Entity(
    tableName = "homework_collections",
    indices = [
        Index(value = ["taskKey"], unique = true),
        Index("courseName"),
        Index("linkedCourseKey"),
        Index("subjectCode")
    ]
)
data class HomeworkCollectionEntity(
    @PrimaryKey val collectionId: String,
    val taskKey: String,
    val homeworkTitle: String,
    val courseId: String,
    val courseName: String,
    val linkedCourseKey: String,
    val subjectCode: String,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * Distinct attachment belonging to a [HomeworkCollectionEntity], preserving original filename,
 * file type, Chaoxing `objectId`, and display order so multiple attachments in the same homework
 * remain cleanly separated.
 */
@Entity(
    tableName = "collection_attachments",
    indices = [
        Index("collectionId"),
        Index("objectId"),
        Index("attachmentId")
    ]
)
data class CollectionAttachmentEntity(
    @PrimaryKey val collectionAttachmentId: String,
    val collectionId: String,
    val attachmentId: String,
    val objectId: String?,
    val originalFileName: String,
    val originalFileType: String,
    val sourcePreviewUrl: String,
    val orderIndex: Int,
    val pageCount: Int,
    val createdAt: Long,
    val updatedAt: Long
)

/**
 * Ordered preview image page belonging to a single [CollectionAttachmentEntity].
 * References the persistent local file on disk without duplicating image bytes.
 */
@Entity(
    tableName = "collection_preview_pages",
    indices = [
        Index("collectionAttachmentId"),
        Index("collectionId"),
        Index("localFileId")
    ]
)
data class CollectionPreviewPageEntity(
    @PrimaryKey val pageId: String,
    val collectionAttachmentId: String,
    val collectionId: String,
    val localFileId: String,
    val pageIndex: Int,
    val localPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val savedAt: Long
)

/**
 * Persistent course class-reminder settings stored in Room (single-row config id = 1).
 */
@Entity(tableName = "course_reminder_config")
data class CourseReminderConfigEntity(
    @PrimaryKey val id: Int = 1,
    val enabled: Boolean = false,
    val leadMinutes: Int = 15,
    val updatedAt: Long = 0L
)

/**
 * Deduplication registry ensuring each exact course occurrence triggers at most ONE reminder.
 */
@Entity(
    tableName = "triggered_course_reminders",
    indices = [Index("startTimeMillis")]
)
data class TriggeredCourseReminderEntity(
    @PrimaryKey val instanceKey: String,
    val courseId: String,
    val startTimeMillis: Long,
    val triggeredAt: Long
)

/**
 * Active scheduled alarm registry so removed/past/updated alarms can be cleanly cancelled.
 */
@Entity(tableName = "scheduled_course_alarms")
data class ScheduledCourseAlarmEntity(
    @PrimaryKey val instanceKey: String,
    val requestCode: Int,
    val courseId: String,
    val triggerAtMillis: Long,
    val startTimeMillis: Long
)

/**
 * Per-instance App Widget state so each desktop widget independently tracks its selected day.
 */
@Entity(tableName = "schedule_widget_states")
data class ScheduleWidgetStateEntity(
    @PrimaryKey val appWidgetId: Int,
    val selectedDayOfWeek: Int, // 1 = Monday .. 7 = Sunday
    val anchoredWeekMondayIso: String,
    val lastDirection: Int = 0, // displayed ViewFlipper page (0 or 1)
    val weekOffset: Int = 0,    // 0 = current teaching week, 1 = next teaching week
    val updatedAt: Long = 0L
)

/**
 * Exact tracking of Android Calendar Provider events created by ZHIXU so repeated syncs update
 * in place (zero duplicates) and one-tap delete removes ONLY ZHIXU-created events by exact Event ID.
 */
@Entity(
    tableName = "calendar_exported_events",
    indices = [
        Index("targetCalendarId"),
        Index("batchId"),
        Index("courseDateIso")
    ]
)
data class CalendarExportEventEntity(
    @PrimaryKey val instanceKey: String,
    val calendarEventId: Long,
    val targetCalendarId: Long,
    val targetCalendarName: String,
    val batchId: String,
    val courseId: String,
    val courseTitle: String,
    val courseDateIso: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val location: String,
    val contentHash: String,
    val exportedAt: Long
)

/**
 * Independent persistent store for per-block (`instance`) and per-course-identity (`group`)
 * custom backgrounds. Stores only local file names & normalized crop parameters — never raw image
 * bytes and never mutating [com.zhixu.app.feature.schedule.model.CourseItem].
 */
@Entity(
    tableName = "course_block_backgrounds",
    indices = [
        Index("scope"),
        Index("imageFileName")
    ]
)
data class CourseBlockBackgroundEntity(
    @PrimaryKey val targetKey: String,
    val scope: String,
    val mode: String,
    val colorHex: String? = null,
    val imageFileName: String? = null,
    val cropScale: Float = 1f,
    val cropOffsetX: Float = 0f,
    val cropOffsetY: Float = 0f,
    val cropAspectRatio: Float = 0.62f,
    val cropRotationDeg: Float = 0f,
    val cropFillMode: String = "repeat",
    val cropProgressiveBlur: Int = 1,
    val imageLuminance: Float = 0.35f,
    val imageHighVariance: Int = 0,
    val syncToWidget: Int = 0,
    val isSharedSource: Int = 0,
    val widgetCropScale: Float = 1f,
    val widgetCropOffsetX: Float = 0f,
    val widgetCropOffsetY: Float = 0f,
    val widgetCropAspectRatio: Float = 3.6f,
    val widgetCropRotationDeg: Float = 0f,
    val widgetCropFillMode: String = "repeat",
    val widgetCropProgressiveBlur: Int = 1,
    val widgetImageLuminance: Float = -1f,
    val widgetImageHighVariance: Int = -1,
    val hasCustomWidgetCrop: Int = 0,
    val updatedAt: Long = 0L
)

/**
 * Independent persistent store mapping stable course `groupKey` -> resolved/user-assigned
 * `subjectCategory` so course subject classification survives schedule refreshes, re-imports,
 * week switches, and app restarts without mutating raw course payloads.
 */
@Entity(
    tableName = "course_subject_categories",
    indices = [
        Index("subjectCategory")
    ]
)
data class CourseSubjectCategoryEntity(
    @PrimaryKey val groupKey: String,
    val subjectCategory: String,
    val isManualOverride: Int = 0,
    val updatedAt: Long = 0L
)

@Dao
interface CourseSubjectDao {

    @Query("SELECT * FROM course_subject_categories")
    fun observeAll(): Flow<List<CourseSubjectCategoryEntity>>

    @Query("SELECT * FROM course_subject_categories")
    suspend fun getAll(): List<CourseSubjectCategoryEntity>

    @Query("SELECT * FROM course_subject_categories WHERE groupKey = :groupKey LIMIT 1")
    suspend fun getByGroupKey(groupKey: String): CourseSubjectCategoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CourseSubjectCategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CourseSubjectCategoryEntity>)

    @Query("DELETE FROM course_subject_categories WHERE groupKey = :groupKey")
    suspend fun deleteByGroupKey(groupKey: String)
}

@Dao
interface CourseBackgroundDao {

    @Query("SELECT * FROM course_block_backgrounds")
    fun observeAll(): Flow<List<CourseBlockBackgroundEntity>>

    @Query("SELECT * FROM course_block_backgrounds")
    suspend fun getAll(): List<CourseBlockBackgroundEntity>

    @Query("SELECT * FROM course_block_backgrounds WHERE targetKey = :targetKey LIMIT 1")
    suspend fun getByTargetKey(targetKey: String): CourseBlockBackgroundEntity?

    @Upsert
    suspend fun upsert(entity: CourseBlockBackgroundEntity)

    @Query("DELETE FROM course_block_backgrounds WHERE targetKey = :targetKey")
    suspend fun deleteByTargetKey(targetKey: String)

    @Query("SELECT COUNT(*) FROM course_block_backgrounds WHERE imageFileName = :imageFileName")
    suspend fun countImageReferences(imageFileName: String): Int
}

@Dao
interface HomeworkDao {

    @Query("SELECT * FROM courses ORDER BY name ASC")
    fun observeCourses(): Flow<List<ChaoxingCourseEntity>>

    @Query("SELECT * FROM courses")
    suspend fun allCourses(): List<ChaoxingCourseEntity>

    @Upsert
    suspend fun upsertCourses(list: List<ChaoxingCourseEntity>)

    @Query("SELECT * FROM tasks ORDER BY CASE WHEN dueAt IS NULL THEN 1 ELSE 0 END, dueAt ASC, title ASC")
    fun observeTasks(): Flow<List<HomeworkTaskEntity>>

    @Query("SELECT * FROM tasks")
    suspend fun allTasks(): List<HomeworkTaskEntity>

    @Query("SELECT * FROM tasks WHERE key = :key LIMIT 1")
    suspend fun getTask(key: String): HomeworkTaskEntity?

    @Upsert
    suspend fun upsertTasks(list: List<HomeworkTaskEntity>)

    @Query("DELETE FROM tasks WHERE isPreviewDemo = 1")
    suspend fun deletePreviewDemoTasks()

    @Query("DELETE FROM task_questions WHERE taskKey NOT IN (SELECT key FROM tasks)")
    suspend fun pruneOrphanQuestions()

    @Query("DELETE FROM task_attachments WHERE taskKey NOT IN (SELECT key FROM tasks)")
    suspend fun pruneOrphanAttachments()

    @Query("DELETE FROM tasks WHERE courseId = :courseId AND type = 'work' AND key NOT IN (:keepKeys) AND isPreviewDemo = 0")
    suspend fun deleteStaleTasksInCourse(courseId: String, keepKeys: List<String>)

    @Query("DELETE FROM tasks WHERE courseId = :courseId AND type = 'work' AND isPreviewDemo = 0")
    suspend fun deleteAllTasksInCourse(courseId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addHistory(entry: StatusHistoryEntity)

    @Query("SELECT * FROM status_history WHERE taskKey = :taskKey ORDER BY at DESC")
    suspend fun historyForTask(taskKey: String): List<StatusHistoryEntity>

    @Query("SELECT * FROM task_questions ORDER BY taskKey ASC, orderIndex ASC")
    fun observeAllQuestions(): Flow<List<HomeworkQuestionEntity>>

    @Query("SELECT * FROM task_questions WHERE taskKey = :taskKey ORDER BY orderIndex ASC")
    suspend fun getQuestionsForTask(taskKey: String): List<HomeworkQuestionEntity>

    @Query("DELETE FROM task_questions WHERE taskKey = :taskKey")
    suspend fun deleteQuestionsForTask(taskKey: String)

    @Upsert
    suspend fun upsertQuestions(list: List<HomeworkQuestionEntity>)

    /**
     * Replaces cached questions for a task ONLY when [questions] is non-empty, guaranteeing that
     * transient empty/failed sync passes never wipe previously parsed questions.
     */
    @Transaction
    suspend fun replaceQuestionsIfNonEmpty(taskKey: String, questions: List<HomeworkQuestionEntity>) {
        if (questions.isEmpty()) return
        deleteQuestionsForTask(taskKey)
        upsertQuestions(questions)
    }

    @Query("SELECT * FROM task_attachments ORDER BY taskKey ASC, name ASC")
    fun observeAllAttachments(): Flow<List<HomeworkAttachmentEntity>>

    @Query("SELECT * FROM task_attachments WHERE taskKey = :taskKey ORDER BY name ASC")
    suspend fun getAttachmentsForTask(taskKey: String): List<HomeworkAttachmentEntity>

    @Upsert
    suspend fun upsertAttachments(list: List<HomeworkAttachmentEntity>)

    /**
     * Merges newly discovered attachments into cache without wiping previously known attachments
     * when a partial page does not repeat them.
     */
    @Transaction
    suspend fun mergeAttachmentsIfNonEmpty(attachments: List<HomeworkAttachmentEntity>) {
        if (attachments.isEmpty()) return
        upsertAttachments(attachments)
    }

    @Query("DELETE FROM tasks")
    suspend fun clearAllTasks()

    @Query("DELETE FROM courses")
    suspend fun clearAllCourses()

    @Query("DELETE FROM task_questions")
    suspend fun clearAllQuestions()

    @Query("DELETE FROM task_attachments")
    suspend fun clearAllAttachments()

    @Query("SELECT * FROM local_files ORDER BY savedAt DESC")
    fun observeLocalFiles(): Flow<List<LocalFileEntity>>

    @Query("SELECT * FROM local_files ORDER BY savedAt DESC")
    suspend fun allLocalFiles(): List<LocalFileEntity>

    @Query("SELECT * FROM local_files WHERE localFileId = :localFileId LIMIT 1")
    suspend fun getLocalFile(localFileId: String): LocalFileEntity?

    @Query("SELECT * FROM local_files WHERE objectId = :objectId LIMIT 1")
    suspend fun findLocalFileByObjectId(objectId: String): LocalFileEntity?

    @Query("SELECT * FROM local_files WHERE objectId = :objectId ORDER BY previewPageIndex ASC, savedAt ASC")
    suspend fun findLocalFilesByObjectId(objectId: String): List<LocalFileEntity>

    @Query("SELECT * FROM local_files WHERE attachmentId = :attachmentId LIMIT 1")
    suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity?

    @Query("SELECT * FROM local_files WHERE attachmentId = :attachmentId ORDER BY previewPageIndex ASC, savedAt ASC")
    suspend fun findLocalFilesByAttachmentId(attachmentId: String): List<LocalFileEntity>

    @Query("SELECT * FROM local_files WHERE contentUri = :contentUri AND contentUri != '' LIMIT 1")
    suspend fun findLocalFileByContentUri(contentUri: String): LocalFileEntity?

    @Query("SELECT * FROM local_files WHERE sha256 = :sha256 AND sha256 != '' LIMIT 1")
    suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity?

    @Upsert
    suspend fun upsertLocalFile(entity: LocalFileEntity)

    @Upsert
    suspend fun upsertLocalFiles(entities: List<LocalFileEntity>)

    @Query(
        "UPDATE local_files SET courseId = :courseId, courseName = :courseName, linkedCourseKey = :linkedCourseKey, " +
            "subjectCode = :subjectCode, taskKey = :taskKey, taskTitle = :taskTitle " +
            "WHERE localFileId = :localFileId"
    )
    suspend fun updateLocalFileAssociations(
        localFileId: String,
        courseId: String,
        courseName: String,
        linkedCourseKey: String,
        subjectCode: String,
        taskKey: String,
        taskTitle: String
    )

    @Query(
        "UPDATE local_files SET courseId = :courseId, courseName = :courseName, linkedCourseKey = :linkedCourseKey " +
            "WHERE localFileId = :localFileId"
    )
    suspend fun updateLocalFileCourseAssociation(
        localFileId: String,
        courseId: String,
        courseName: String,
        linkedCourseKey: String
    )

    @Query(
        "UPDATE tasks SET cpi = :cpi, workId = :workId, workAnswerId = :workAnswerId, " +
            "oldWorkId = :oldWorkId, workEnc = :workEnc, answerUrl = :answerUrl, updatedAt = :updatedAt " +
            "WHERE key = :key"
    )
    suspend fun updateTaskWorkParams(
        key: String,
        cpi: String,
        workId: String,
        workAnswerId: String,
        oldWorkId: String,
        workEnc: String,
        answerUrl: String,
        updatedAt: Long
    )

    @Query("DELETE FROM local_files WHERE localFileId = :localFileId")
    suspend fun deleteLocalFileById(localFileId: String)

    @Query("DELETE FROM local_files WHERE localFileId IN (:localFileIds)")
    suspend fun deleteLocalFilesByIds(localFileIds: List<String>)

    // ---- Homework Attachment Collections & Ordered Preview Pages ----

    @Query("SELECT * FROM homework_collections ORDER BY updatedAt DESC")
    fun observeHomeworkCollections(): Flow<List<HomeworkCollectionEntity>>

    @Query("SELECT * FROM homework_collections ORDER BY updatedAt DESC")
    suspend fun allHomeworkCollections(): List<HomeworkCollectionEntity>

    @Query("SELECT * FROM homework_collections WHERE taskKey = :taskKey LIMIT 1")
    suspend fun getHomeworkCollectionByTaskKey(taskKey: String): HomeworkCollectionEntity?

    @Query("SELECT * FROM homework_collections WHERE collectionId = :collectionId LIMIT 1")
    suspend fun getHomeworkCollectionById(collectionId: String): HomeworkCollectionEntity?

    @Upsert
    suspend fun upsertHomeworkCollection(collection: HomeworkCollectionEntity)

    @Query("DELETE FROM homework_collections WHERE collectionId = :collectionId")
    suspend fun deleteHomeworkCollectionById(collectionId: String)

    @Query("SELECT * FROM collection_attachments ORDER BY collectionId ASC, orderIndex ASC, createdAt ASC")
    fun observeAllCollectionAttachments(): Flow<List<CollectionAttachmentEntity>>

    @Query("SELECT * FROM collection_attachments WHERE collectionId = :collectionId ORDER BY orderIndex ASC, createdAt ASC")
    suspend fun getCollectionAttachments(collectionId: String): List<CollectionAttachmentEntity>

    @Query("SELECT * FROM collection_attachments WHERE collectionAttachmentId = :collectionAttachmentId LIMIT 1")
    suspend fun getCollectionAttachmentById(collectionAttachmentId: String): CollectionAttachmentEntity?

    @Query("SELECT * FROM collection_attachments WHERE collectionId = :collectionId AND objectId = :objectId LIMIT 1")
    suspend fun findCollectionAttachmentByObjectId(collectionId: String, objectId: String): CollectionAttachmentEntity?

    @Query("SELECT * FROM collection_attachments WHERE collectionId = :collectionId AND attachmentId = :attachmentId LIMIT 1")
    suspend fun findCollectionAttachmentByAttachmentId(collectionId: String, attachmentId: String): CollectionAttachmentEntity?

    @Upsert
    suspend fun upsertCollectionAttachment(attachment: CollectionAttachmentEntity)

    @Query("DELETE FROM collection_attachments WHERE collectionAttachmentId = :collectionAttachmentId")
    suspend fun deleteCollectionAttachmentById(collectionAttachmentId: String)

    @Query("DELETE FROM collection_attachments WHERE collectionId = :collectionId")
    suspend fun deleteCollectionAttachmentsForCollection(collectionId: String)

    @Query("SELECT * FROM collection_preview_pages ORDER BY collectionAttachmentId ASC, pageIndex ASC")
    fun observeAllCollectionPreviewPages(): Flow<List<CollectionPreviewPageEntity>>

    @Query("SELECT * FROM collection_preview_pages WHERE collectionAttachmentId = :collectionAttachmentId ORDER BY pageIndex ASC")
    suspend fun getPagesForCollectionAttachment(collectionAttachmentId: String): List<CollectionPreviewPageEntity>

    @Query("SELECT * FROM collection_preview_pages WHERE collectionId = :collectionId ORDER BY collectionAttachmentId ASC, pageIndex ASC")
    suspend fun getPagesForCollection(collectionId: String): List<CollectionPreviewPageEntity>

    @Upsert
    suspend fun upsertCollectionPreviewPages(pages: List<CollectionPreviewPageEntity>)

    @Query("DELETE FROM collection_preview_pages WHERE pageId = :pageId")
    suspend fun deleteCollectionPreviewPageById(pageId: String)

    @Query("DELETE FROM collection_preview_pages WHERE collectionAttachmentId = :collectionAttachmentId")
    suspend fun deleteCollectionPreviewPagesForAttachment(collectionAttachmentId: String)

    @Query("DELETE FROM collection_preview_pages WHERE collectionId = :collectionId")
    suspend fun deleteCollectionPreviewPagesForCollection(collectionId: String)

    // ---- Course Reminder Config & Deduplication ----

    @Query("SELECT * FROM course_reminder_config WHERE id = 1 LIMIT 1")
    fun observeReminderConfig(): Flow<CourseReminderConfigEntity?>

    @Query("SELECT * FROM course_reminder_config WHERE id = 1 LIMIT 1")
    suspend fun getReminderConfig(): CourseReminderConfigEntity?

    @Upsert
    suspend fun upsertReminderConfig(config: CourseReminderConfigEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM triggered_course_reminders WHERE instanceKey = :instanceKey)")
    suspend fun hasTriggeredReminder(instanceKey: String): Boolean

    @Upsert
    suspend fun markReminderTriggered(entry: TriggeredCourseReminderEntity)

    @Query("DELETE FROM triggered_course_reminders WHERE startTimeMillis < :olderThanMillis")
    suspend fun pruneOldTriggeredReminders(olderThanMillis: Long)

    @Query("SELECT * FROM scheduled_course_alarms")
    suspend fun allScheduledAlarms(): List<ScheduledCourseAlarmEntity>

    @Upsert
    suspend fun upsertScheduledAlarms(alarms: List<ScheduledCourseAlarmEntity>)

    @Query("DELETE FROM scheduled_course_alarms")
    suspend fun clearAllScheduledAlarms()

    // ---- Desktop Schedule Widget Per-Instance State ----

    @Query("SELECT * FROM schedule_widget_states WHERE appWidgetId = :appWidgetId LIMIT 1")
    suspend fun getWidgetState(appWidgetId: Int): ScheduleWidgetStateEntity?

    @Upsert
    suspend fun upsertWidgetState(state: ScheduleWidgetStateEntity)

    @Query("DELETE FROM schedule_widget_states WHERE appWidgetId = :appWidgetId")
    suspend fun deleteWidgetState(appWidgetId: Int)

    // ---- System Calendar Exported Events Registry ----

    @Query("SELECT * FROM calendar_exported_events ORDER BY startTimeMillis ASC")
    fun observeCalendarExportEvents(): Flow<List<CalendarExportEventEntity>>

    @Query("SELECT * FROM calendar_exported_events ORDER BY startTimeMillis ASC")
    suspend fun allCalendarExportEvents(): List<CalendarExportEventEntity>

    @Query("SELECT * FROM calendar_exported_events WHERE instanceKey = :instanceKey LIMIT 1")
    suspend fun getCalendarExportEvent(instanceKey: String): CalendarExportEventEntity?

    @Upsert
    suspend fun upsertCalendarExportEvent(event: CalendarExportEventEntity)

    @Upsert
    suspend fun upsertCalendarExportEvents(events: List<CalendarExportEventEntity>)

    @Query("DELETE FROM calendar_exported_events WHERE instanceKey = :instanceKey")
    suspend fun deleteCalendarExportEvent(instanceKey: String)

    @Query("DELETE FROM calendar_exported_events")
    suspend fun clearAllCalendarExportEvents()

    @Transaction
    suspend fun clearAllUserHomeworkData() {
        clearAllQuestions()
        clearAllAttachments()
        clearAllTasks()
        clearAllCourses()
        // Intentionally NEVER clears `local_files` — downloaded files remain managed in Files.
    }
}

@Database(
    entities = [
        ChaoxingCourseEntity::class,
        HomeworkTaskEntity::class,
        StatusHistoryEntity::class,
        HomeworkQuestionEntity::class,
        HomeworkAttachmentEntity::class,
        LocalFileEntity::class,
        HomeworkCollectionEntity::class,
        CollectionAttachmentEntity::class,
        CollectionPreviewPageEntity::class,
        CourseReminderConfigEntity::class,
        TriggeredCourseReminderEntity::class,
        ScheduledCourseAlarmEntity::class,
        ScheduleWidgetStateEntity::class,
        CalendarExportEventEntity::class,
        CourseBlockBackgroundEntity::class,
        CourseSubjectCategoryEntity::class
    ],
    version = 12,
    exportSchema = false
)
abstract class HomeworkDatabase : RoomDatabase() {
    abstract fun dao(): HomeworkDao
    abstract fun courseBackgroundDao(): CourseBackgroundDao
    abstract fun courseSubjectDao(): CourseSubjectDao

    companion object {
        const val DB_NAME = "chaoxing_homework.db"

        /**
         * Safe, non-destructive migration from v1 (base courses/tasks/status_history schema)
         * to v2 (adds answerUrl, requirementsSummary, questionCount, isPreviewDemo,
         * task_questions, and task_attachments while preserving all existing tasks & status history).
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tasks ADD COLUMN answerUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN requirementsSummary TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN questionCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tasks ADD COLUMN isPreviewDemo INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_questions` (
                        `taskKey` TEXT NOT NULL,
                        `orderIndex` INTEGER NOT NULL,
                        `questionType` TEXT NOT NULL,
                        `typeLabel` TEXT NOT NULL,
                        `scoreText` TEXT,
                        `stem` TEXT NOT NULL,
                        `optionsJson` TEXT NOT NULL,
                        `imageUrlsJson` TEXT NOT NULL,
                        `extraHint` TEXT,
                        PRIMARY KEY(`taskKey`, `orderIndex`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_questions_taskKey` ON `task_questions` (`taskKey`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `task_attachments` (
                        `taskKey` TEXT NOT NULL,
                        `attachmentId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `objectId` TEXT,
                        `fileType` TEXT NOT NULL,
                        `sizeText` TEXT,
                        `mimeType` TEXT,
                        `source` TEXT NOT NULL,
                        PRIMARY KEY(`taskKey`, `attachmentId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_task_attachments_taskKey` ON `task_attachments` (`taskKey`)")
            }
        }

        /**
         * Safe, non-destructive migration from v2 to v3 adding persistent `local_files` table
         * for user-downloaded homework attachments without touching existing tasks/questions/attachments.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `local_files` (
                        `localFileId` TEXT NOT NULL,
                        `attachmentId` TEXT NOT NULL,
                        `objectId` TEXT,
                        `sourceUrl` TEXT NOT NULL,
                        `resolvedDownloadUrl` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `fileType` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `taskKey` TEXT NOT NULL,
                        `taskTitle` TEXT NOT NULL,
                        `courseId` TEXT NOT NULL,
                        `courseName` TEXT NOT NULL,
                        `savedAt` INTEGER NOT NULL,
                        `downloadState` TEXT NOT NULL,
                        PRIMARY KEY(`localFileId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_objectId` ON `local_files` (`objectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_attachmentId` ON `local_files` (`attachmentId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_taskKey` ON `local_files` (`taskKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_courseName` ON `local_files` (`courseName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_fileType` ON `local_files` (`fileType`)")
            }
        }

        /**
         * Safe, non-destructive migration from v3 to v4 adding:
         * - Chaoxing homework URL parameters (`cpi`, `workId`, `workAnswerId`, `oldWorkId`, `workEnc`)
         * - SAF local document URI, preview-image metadata, and course association columns on `local_files`.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE courses ADD COLUMN cpi TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN cpi TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN workId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN workAnswerId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN oldWorkId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tasks ADD COLUMN workEnc TEXT NOT NULL DEFAULT ''")

                db.execSQL("ALTER TABLE local_files ADD COLUMN contentUri TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_files ADD COLUMN fileOrigin TEXT NOT NULL DEFAULT 'legacy_attachment'")
                db.execSQL("ALTER TABLE local_files ADD COLUMN originalFileName TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_files ADD COLUMN originalFileType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_files ADD COLUMN previewPageIndex INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_files ADD COLUMN previewPageCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_files ADD COLUMN linkedCourseKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_contentUri` ON `local_files` (`contentUri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_linkedCourseKey` ON `local_files` (`linkedCourseKey`)")
            }
        }

        /**
         * Safe, non-destructive migration from v4 to v5 adding persistent tables for:
         * - Course reminder settings, triggered-reminder dedup, and scheduled alarm tracking
         * - Per-instance desktop schedule widget state
         * - System calendar exported event ID registry for duplicate prevention & exact one-tap delete
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `course_reminder_config` (
                        `id` INTEGER NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `leadMinutes` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `triggered_course_reminders` (
                        `instanceKey` TEXT NOT NULL,
                        `courseId` TEXT NOT NULL,
                        `startTimeMillis` INTEGER NOT NULL,
                        `triggeredAt` INTEGER NOT NULL,
                        PRIMARY KEY(`instanceKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_triggered_course_reminders_startTimeMillis` ON `triggered_course_reminders` (`startTimeMillis`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_course_alarms` (
                        `instanceKey` TEXT NOT NULL,
                        `requestCode` INTEGER NOT NULL,
                        `courseId` TEXT NOT NULL,
                        `triggerAtMillis` INTEGER NOT NULL,
                        `startTimeMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`instanceKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `schedule_widget_states` (
                        `appWidgetId` INTEGER NOT NULL,
                        `selectedDayOfWeek` INTEGER NOT NULL,
                        `anchoredWeekMondayIso` TEXT NOT NULL,
                        `lastDirection` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`appWidgetId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `calendar_exported_events` (
                        `instanceKey` TEXT NOT NULL,
                        `calendarEventId` INTEGER NOT NULL,
                        `targetCalendarId` INTEGER NOT NULL,
                        `targetCalendarName` TEXT NOT NULL,
                        `batchId` TEXT NOT NULL,
                        `courseId` TEXT NOT NULL,
                        `courseTitle` TEXT NOT NULL,
                        `courseDateIso` TEXT NOT NULL,
                        `startTimeMillis` INTEGER NOT NULL,
                        `endTimeMillis` INTEGER NOT NULL,
                        `location` TEXT NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `exportedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`instanceKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calendar_exported_events_targetCalendarId` ON `calendar_exported_events` (`targetCalendarId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calendar_exported_events_batchId` ON `calendar_exported_events` (`batchId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_calendar_exported_events_courseDateIso` ON `calendar_exported_events` (`courseDateIso`)")
            }
        }

        /**
         * Safe, non-destructive migration from v5 to v6 adding Homework Collection hierarchy:
         * `Subject -> Course -> Homework Collection -> Attachment -> Ordered Preview Pages`.
         * Automatically migrates previously saved independent homework preview images into their
         * corresponding homework Collections without deleting or duplicating any files; preview
         * records without identifiable homework ownership remain safely preserved in `local_files`.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_files ADD COLUMN subjectCode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_files ADD COLUMN collectionId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE schedule_widget_states ADD COLUMN weekOffset INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_subjectCode` ON `local_files` (`subjectCode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_files_collectionId` ON `local_files` (`collectionId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `homework_collections` (
                        `collectionId` TEXT NOT NULL,
                        `taskKey` TEXT NOT NULL,
                        `homeworkTitle` TEXT NOT NULL,
                        `courseId` TEXT NOT NULL,
                        `courseName` TEXT NOT NULL,
                        `linkedCourseKey` TEXT NOT NULL,
                        `subjectCode` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`collectionId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_homework_collections_taskKey` ON `homework_collections` (`taskKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_homework_collections_courseName` ON `homework_collections` (`courseName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_homework_collections_linkedCourseKey` ON `homework_collections` (`linkedCourseKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_homework_collections_subjectCode` ON `homework_collections` (`subjectCode`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `collection_attachments` (
                        `collectionAttachmentId` TEXT NOT NULL,
                        `collectionId` TEXT NOT NULL,
                        `attachmentId` TEXT NOT NULL,
                        `objectId` TEXT,
                        `originalFileName` TEXT NOT NULL,
                        `originalFileType` TEXT NOT NULL,
                        `sourcePreviewUrl` TEXT NOT NULL,
                        `orderIndex` INTEGER NOT NULL,
                        `pageCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`collectionAttachmentId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_attachments_collectionId` ON `collection_attachments` (`collectionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_attachments_objectId` ON `collection_attachments` (`objectId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_attachments_attachmentId` ON `collection_attachments` (`attachmentId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `collection_preview_pages` (
                        `pageId` TEXT NOT NULL,
                        `collectionAttachmentId` TEXT NOT NULL,
                        `collectionId` TEXT NOT NULL,
                        `localFileId` TEXT NOT NULL,
                        `pageIndex` INTEGER NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `widthPx` INTEGER NOT NULL,
                        `heightPx` INTEGER NOT NULL,
                        `savedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`pageId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_preview_pages_collectionAttachmentId` ON `collection_preview_pages` (`collectionAttachmentId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_preview_pages_collectionId` ON `collection_preview_pages` (`collectionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_collection_preview_pages_localFileId` ON `collection_preview_pages` (`localFileId`)")

                // Backfill subjectCode on existing local_files from tasks or courses when available
                db.execSQL(
                    """
                    UPDATE local_files
                    SET subjectCode = COALESCE(
                        (SELECT subject FROM tasks WHERE tasks.key = local_files.taskKey LIMIT 1),
                        (SELECT subject FROM courses WHERE courses.id = local_files.courseId AND local_files.courseId != '' LIMIT 1),
                        ''
                    )
                    WHERE subjectCode = ''
                    """.trimIndent()
                )

                // Migrate previously saved independent homework preview images with known taskKey into Collections
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO homework_collections (
                        collectionId, taskKey, homeworkTitle, courseId, courseName,
                        linkedCourseKey, subjectCode, createdAt, updatedAt
                    )
                    SELECT
                        'hwcol_mig_' || taskKey,
                        taskKey,
                        COALESCE(NULLIF(MAX(taskTitle), ''), '作业附件合集'),
                        MAX(courseId),
                        MAX(courseName),
                        MAX(linkedCourseKey),
                        MAX(subjectCode),
                        MIN(savedAt),
                        MAX(savedAt)
                    FROM local_files
                    WHERE fileOrigin = 'homework_preview' AND taskKey != ''
                    GROUP BY taskKey
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT OR IGNORE INTO collection_attachments (
                        collectionAttachmentId, collectionId, attachmentId, objectId,
                        originalFileName, originalFileType, sourcePreviewUrl,
                        orderIndex, pageCount, createdAt, updatedAt
                    )
                    SELECT
                        'att_mig_' || taskKey || '|' || COALESCE(NULLIF(objectId, ''), NULLIF(attachmentId, ''), NULLIF(originalFileName, ''), localFileId),
                        'hwcol_mig_' || taskKey,
                        MAX(attachmentId),
                        MAX(objectId),
                        COALESCE(NULLIF(MAX(originalFileName), ''), MAX(fileName)),
                        COALESCE(NULLIF(MAX(originalFileType), ''), MAX(fileType)),
                        MAX(sourceUrl),
                        0,
                        COUNT(*),
                        MIN(savedAt),
                        MAX(savedAt)
                    FROM local_files
                    WHERE fileOrigin = 'homework_preview' AND taskKey != ''
                    GROUP BY taskKey, COALESCE(NULLIF(objectId, ''), NULLIF(attachmentId, ''), NULLIF(originalFileName, ''), localFileId)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT OR IGNORE INTO collection_preview_pages (
                        pageId, collectionAttachmentId, collectionId, localFileId,
                        pageIndex, localPath, mimeType, sizeBytes, sha256,
                        widthPx, heightPx, savedAt
                    )
                    SELECT
                        'pg_mig_' || localFileId,
                        'att_mig_' || taskKey || '|' || COALESCE(NULLIF(objectId, ''), NULLIF(attachmentId, ''), NULLIF(originalFileName, ''), localFileId),
                        'hwcol_mig_' || taskKey,
                        localFileId,
                        CASE WHEN previewPageIndex > 0 THEN previewPageIndex ELSE 1 END,
                        localPath,
                        mimeType,
                        sizeBytes,
                        sha256,
                        0,
                        0,
                        savedAt
                    FROM local_files
                    WHERE fileOrigin = 'homework_preview' AND taskKey != ''
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    UPDATE local_files
                    SET collectionId = 'hwcol_mig_' || taskKey
                    WHERE fileOrigin = 'homework_preview' AND taskKey != ''
                    """.trimIndent()
                )
            }
        }

        /**
         * Safe, non-destructive migration from v6 to v7 adding independent `course_block_backgrounds`
         * storage for per-instance and per-course-identity custom solid/image backgrounds.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `course_block_backgrounds` (
                        `targetKey` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `colorHex` TEXT,
                        `imageFileName` TEXT,
                        `cropScale` REAL NOT NULL,
                        `cropOffsetX` REAL NOT NULL,
                        `cropOffsetY` REAL NOT NULL,
                        `cropAspectRatio` REAL NOT NULL,
                        `imageLuminance` REAL NOT NULL,
                        `imageHighVariance` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`targetKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_course_block_backgrounds_scope` ON `course_block_backgrounds` (`scope`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_course_block_backgrounds_imageFileName` ON `course_block_backgrounds` (`imageFileName`)")
            }
        }

        /**
         * Safe, non-destructive migration from v7 to v8 adding desktop-widget sync toggle column
         * (`syncToWidget`) to `course_block_backgrounds`.
         */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN syncToWidget INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Safe, non-destructive migration from v8 to v9 adding shared-source flag, main-page free
         * rotation persistence, and independent desktop-widget crop & left-zone readability fields
         * to `course_block_backgrounds`.
         */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN cropRotationDeg REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN isSharedSource INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropScale REAL NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropOffsetX REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropOffsetY REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropAspectRatio REAL NOT NULL DEFAULT 3.6")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropRotationDeg REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetImageLuminance REAL NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetImageHighVariance INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN hasCustomWidgetCrop INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Safe, non-destructive migration from v9 to v10 adding independent out-of-bounds fill mode
         * columns (`cropFillMode` & `widgetCropFillMode`: `gradient_blur` / `image_stitch`).
         */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN cropFillMode TEXT NOT NULL DEFAULT 'gradient_blur'")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropFillMode TEXT NOT NULL DEFAULT 'gradient_blur'")
            }
        }

        /**
         * Safe, non-destructive migration from v10 to v11 separating progressive outward blur into
         * independent boolean toggles (`cropProgressiveBlur` & `widgetCropProgressiveBlur`) while
         * mapping fill mode columns to orthogonal tiling styles (`repeat` / `mirror`).
         */
        val MIGRATION_10_11: Migration = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN cropProgressiveBlur INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE course_block_backgrounds ADD COLUMN widgetCropProgressiveBlur INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE course_block_backgrounds SET cropProgressiveBlur = 0 WHERE cropFillMode = 'image_stitch'")
                db.execSQL("UPDATE course_block_backgrounds SET widgetCropProgressiveBlur = 0 WHERE widgetCropFillMode = 'image_stitch'")
                db.execSQL("UPDATE course_block_backgrounds SET cropFillMode = 'repeat' WHERE cropFillMode IN ('gradient_blur', 'image_stitch')")
                db.execSQL("UPDATE course_block_backgrounds SET widgetCropFillMode = 'repeat' WHERE widgetCropFillMode IN ('gradient_blur', 'image_stitch')")
            }
        }

        /**
         * Safe, non-destructive migration from v11 to v12 adding independent `course_subject_categories`
         * persistence so course subject classifications survive refreshes, re-imports, and restarts.
         */
        val MIGRATION_11_12: Migration = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `course_subject_categories` (
                        `groupKey` TEXT NOT NULL,
                        `subjectCategory` TEXT NOT NULL,
                        `isManualOverride` INTEGER NOT NULL DEFAULT 0,
                        `updatedAt` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`groupKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_course_subject_categories_subjectCategory` ON `course_subject_categories` (`subjectCategory`)")
            }
        }

        @Volatile
        private var instance: HomeworkDatabase? = null

        fun getInstance(context: Context): HomeworkDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HomeworkDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12
                    )
                    .build()
                    .also { instance = it }
            }
    }
}

/* ---------- Entity <-> Domain mapping helpers ---------- */

fun HomeworkTaskEntity.toDomain(): HomeworkTask = HomeworkTask(
    key = key,
    courseId = courseId,
    courseName = courseName,
    clazzId = clazzId,
    subject = Subject.fromCode(subject),
    type = TaskType.fromWire(type),
    title = title,
    status = TaskStatus.fromWire(status),
    statusText = statusText,
    dueAt = dueAt,
    startAt = startAt,
    submittedAt = submittedAt,
    score = score,
    url = url,
    answerUrl = answerUrl,
    detailFetchedAt = detailFetchedAt,
    requirementsSummary = requirementsSummary,
    questionCount = questionCount,
    isPreviewDemo = isPreviewDemo != 0,
    cpi = cpi,
    workId = workId,
    workAnswerId = workAnswerId,
    oldWorkId = oldWorkId,
    workEnc = workEnc
)

fun HomeworkQuestion.toEntity(): HomeworkQuestionEntity {
    val optsArr = JSONArray()
    options.forEach { opt ->
        optsArr.put(JSONObject().apply {
            put("l", opt.label)
            put("c", opt.content)
            if (opt.imageUrls.isNotEmpty()) {
                val optImgs = JSONArray()
                opt.imageUrls.forEach { optImgs.put(it) }
                put("imgs", optImgs)
            }
        })
    }
    val imgsArr = JSONArray()
    imageUrls.forEach { imgsArr.put(it) }
    return HomeworkQuestionEntity(
        taskKey = taskKey,
        orderIndex = orderIndex,
        questionType = questionType.wire,
        typeLabel = typeLabel,
        scoreText = scoreText,
        stem = stem,
        optionsJson = optsArr.toString(),
        imageUrlsJson = imgsArr.toString(),
        extraHint = extraHint
    )
}

fun HomeworkQuestionEntity.toDomain(): HomeworkQuestion {
    val opts = buildList {
        runCatching {
            val arr = JSONArray(optionsJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val l = obj.optString("l", "")
                val c = obj.optString("c", "")
                val optImgs = buildList {
                    val imgArr = obj.optJSONArray("imgs")
                    if (imgArr != null) {
                        for (j in 0 until imgArr.length()) {
                            val u = imgArr.optString(j, "")
                            if (u.isNotBlank()) add(u)
                        }
                    }
                }
                if (l.isNotEmpty() || c.isNotEmpty() || optImgs.isNotEmpty()) {
                    add(QuestionOption(label = l, content = c, imageUrls = optImgs))
                }
            }
        }
    }
    val imgs = buildList {
        runCatching {
            val arr = JSONArray(imageUrlsJson)
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "")
                if (u.isNotBlank()) add(u)
            }
        }
    }
    return HomeworkQuestion(
        taskKey = taskKey,
        orderIndex = orderIndex,
        questionType = QuestionType.fromWire(questionType),
        typeLabel = typeLabel,
        scoreText = scoreText,
        stem = stem,
        options = opts,
        imageUrls = imgs,
        extraHint = extraHint
    )
}

fun HomeworkAttachment.toEntity(): HomeworkAttachmentEntity = HomeworkAttachmentEntity(
    taskKey = taskKey,
    attachmentId = id,
    name = name,
    url = url,
    objectId = objectId,
    fileType = fileType.wire,
    sizeText = sizeText,
    mimeType = mimeType,
    source = source
)

fun HomeworkAttachmentEntity.toDomain(): HomeworkAttachment = HomeworkAttachment(
    id = attachmentId,
    taskKey = taskKey,
    name = name,
    url = url,
    objectId = objectId,
    fileType = AttachmentFileType.fromWire(fileType),
    sizeText = sizeText,
    mimeType = mimeType,
    source = source
)

fun LocalSavedFile.toEntity(): LocalFileEntity = LocalFileEntity(
    localFileId = localFileId,
    attachmentId = attachmentId,
    objectId = objectId,
    sourceUrl = sourceUrl,
    resolvedDownloadUrl = resolvedDownloadUrl,
    fileName = fileName,
    localPath = localPath,
    fileType = fileType.wire,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    sha256 = sha256,
    taskKey = taskKey,
    taskTitle = taskTitle,
    courseId = courseId,
    courseName = courseName,
    savedAt = savedAt,
    downloadState = downloadState.wire,
    contentUri = contentUri,
    fileOrigin = fileOrigin.wire,
    originalFileName = originalFileName,
    originalFileType = originalFileType,
    previewPageIndex = previewPageIndex,
    previewPageCount = previewPageCount,
    linkedCourseKey = linkedCourseKey.ifBlank { normalizeCourseLinkKey(courseName) },
    subjectCode = subjectCode,
    collectionId = collectionId
)

fun LocalFileEntity.toDomain(): LocalSavedFile = LocalSavedFile(
    localFileId = localFileId,
    attachmentId = attachmentId,
    objectId = objectId,
    sourceUrl = sourceUrl,
    resolvedDownloadUrl = resolvedDownloadUrl,
    fileName = fileName,
    localPath = localPath,
    fileType = AttachmentFileType.fromWire(fileType),
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    sha256 = sha256,
    taskKey = taskKey,
    taskTitle = taskTitle,
    courseId = courseId,
    courseName = courseName,
    savedAt = savedAt,
    downloadState = AttachmentDownloadState.fromWire(downloadState),
    contentUri = contentUri,
    fileOrigin = LocalFileOrigin.fromWire(fileOrigin),
    originalFileName = originalFileName,
    originalFileType = originalFileType,
    previewPageIndex = previewPageIndex,
    previewPageCount = previewPageCount,
    linkedCourseKey = linkedCourseKey.ifBlank { normalizeCourseLinkKey(courseName) },
    subjectCode = subjectCode,
    collectionId = collectionId
)

fun CollectionPreviewPageEntity.toDomain(): CollectionPreviewPage = CollectionPreviewPage(
    pageId = pageId,
    collectionAttachmentId = collectionAttachmentId,
    collectionId = collectionId,
    localFileId = localFileId,
    pageIndex = pageIndex,
    localPath = localPath,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    sha256 = sha256,
    widthPx = widthPx,
    heightPx = heightPx,
    savedAt = savedAt
)

fun CollectionAttachmentEntity.toDomain(pages: List<CollectionPreviewPage>): CollectionAttachmentItem =
    CollectionAttachmentItem(
        collectionAttachmentId = collectionAttachmentId,
        collectionId = collectionId,
        attachmentId = attachmentId,
        objectId = objectId,
        originalFileName = originalFileName,
        originalFileType = AttachmentFileType.fromWire(originalFileType),
        sourcePreviewUrl = sourcePreviewUrl,
        orderIndex = orderIndex,
        createdAt = createdAt,
        updatedAt = updatedAt,
        pages = pages.sortedBy { it.pageIndex }
    )

fun HomeworkCollectionEntity.toDomain(attachments: List<CollectionAttachmentItem>): HomeworkCollection =
    HomeworkCollection(
        collectionId = collectionId,
        taskKey = taskKey,
        homeworkTitle = homeworkTitle,
        courseId = courseId,
        courseName = courseName,
        linkedCourseKey = linkedCourseKey,
        subjectCode = subjectCode,
        createdAt = createdAt,
        updatedAt = updatedAt,
        attachments = attachments.sortedWith(compareBy<CollectionAttachmentItem> { it.orderIndex }.thenBy { it.createdAt })
    )

fun CourseBlockBackgroundEntity.toDomain(): CourseBlockBackground = CourseBlockBackground(
    targetKey = targetKey,
    scope = CourseBackgroundScope.fromWire(scope),
    mode = CourseBackgroundMode.fromWire(mode),
    colorHex = colorHex,
    imageFileName = imageFileName,
    cropParams = CourseBackgroundCropParams(
        scale = cropScale,
        offsetX = cropOffsetX,
        offsetY = cropOffsetY,
        aspectRatio = cropAspectRatio,
        rotationDeg = cropRotationDeg,
        fillMode = CourseBackgroundFillMode.fromWire(cropFillMode),
        progressiveBlur = cropProgressiveBlur != 0
    ).normalized(),
    imageLuminance = imageLuminance.coerceIn(0f, 1f),
    imageHighVariance = imageHighVariance != 0,
    syncToWidget = syncToWidget != 0,
    isSharedSource = isSharedSource != 0,
    widgetCropParams = if (hasCustomWidgetCrop != 0) {
        CourseBackgroundCropParams(
            scale = widgetCropScale,
            offsetX = widgetCropOffsetX,
            offsetY = widgetCropOffsetY,
            aspectRatio = widgetCropAspectRatio,
            rotationDeg = widgetCropRotationDeg,
            fillMode = CourseBackgroundFillMode.fromWire(widgetCropFillMode),
            progressiveBlur = widgetCropProgressiveBlur != 0
        ).normalized()
    } else {
        null
    },
    widgetImageLuminance = widgetImageLuminance.takeIf { it in 0f..1f },
    widgetImageHighVariance = when (widgetImageHighVariance) {
        0 -> false
        1 -> true
        else -> null
    },
    updatedAt = updatedAt
)

fun CourseBlockBackground.toEntity(): CourseBlockBackgroundEntity {
    val normMain = cropParams.normalized()
    val normWidget = widgetCropParams?.normalized()
    return CourseBlockBackgroundEntity(
        targetKey = targetKey,
        scope = scope.wire,
        mode = mode.wire,
        colorHex = colorHex,
        imageFileName = imageFileName,
        cropScale = normMain.scale,
        cropOffsetX = normMain.offsetX,
        cropOffsetY = normMain.offsetY,
        cropAspectRatio = normMain.aspectRatio,
        cropRotationDeg = normMain.rotationDeg,
        cropFillMode = normMain.fillMode.wire,
        cropProgressiveBlur = if (normMain.progressiveBlur) 1 else 0,
        imageLuminance = imageLuminance,
        imageHighVariance = if (imageHighVariance) 1 else 0,
        syncToWidget = if (syncToWidget) 1 else 0,
        isSharedSource = if (isSharedSource) 1 else 0,
        widgetCropScale = normWidget?.scale ?: 1f,
        widgetCropOffsetX = normWidget?.offsetX ?: 0f,
        widgetCropOffsetY = normWidget?.offsetY ?: 0f,
        widgetCropAspectRatio = normWidget?.aspectRatio ?: CourseBackgroundCropParams.DEFAULT_WIDGET_ASPECT_RATIO,
        widgetCropRotationDeg = normWidget?.rotationDeg ?: 0f,
        widgetCropFillMode = (normWidget?.fillMode ?: CourseBackgroundFillMode.REPEAT).wire,
        widgetCropProgressiveBlur = if (normWidget?.progressiveBlur ?: true) 1 else 0,
        widgetImageLuminance = widgetImageLuminance?.coerceIn(0f, 1f) ?: -1f,
        widgetImageHighVariance = when (widgetImageHighVariance) {
            true -> 1
            false -> 0
            null -> -1
        },
        hasCustomWidgetCrop = if (normWidget != null) 1 else 0,
        updatedAt = updatedAt
    )
}

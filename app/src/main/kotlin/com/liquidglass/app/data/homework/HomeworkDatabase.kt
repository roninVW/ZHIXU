/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.data.homework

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
    val updatedAt: Long = 0L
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
    val isPreviewDemo: Int = 0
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
        Index("fileType")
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
    val downloadState: String
)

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

    @Query("SELECT * FROM local_files WHERE attachmentId = :attachmentId LIMIT 1")
    suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity?

    @Query("SELECT * FROM local_files WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity?

    @Upsert
    suspend fun upsertLocalFile(entity: LocalFileEntity)

    @Query("DELETE FROM local_files WHERE localFileId = :localFileId")
    suspend fun deleteLocalFileById(localFileId: String)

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
        LocalFileEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class HomeworkDatabase : RoomDatabase() {
    abstract fun dao(): HomeworkDao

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

        @Volatile
        private var instance: HomeworkDatabase? = null

        fun getInstance(context: Context): HomeworkDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HomeworkDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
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
    isPreviewDemo = isPreviewDemo != 0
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
    downloadState = downloadState.wire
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
    downloadState = AttachmentDownloadState.fromWire(downloadState)
)

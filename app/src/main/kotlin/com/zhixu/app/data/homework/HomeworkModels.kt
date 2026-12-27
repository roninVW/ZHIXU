/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import androidx.compose.runtime.Immutable

enum class TaskType(val wire: String, val label: String) {
    WORK("work", "作业"),
    EXAM("exam", "考试");

    companion object {
        fun fromWire(value: String?): TaskType =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: WORK
    }
}

enum class TaskStatus(val wire: String, val label: String) {
    TODO("todo", "未交"),
    SUBMITTED("submitted", "已交"),
    GRADED("graded", "已批"),
    EXPIRED("expired", "过期");

    companion object {
        fun fromWire(value: String?): TaskStatus =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: TODO
    }
}

/**
 * 14-category academic subject taxonomy ported directly from xuexitong-tool.
 */
enum class Subject(val code: String, val label: String) {
    MATH("math", "数学"),
    CS("cs", "计算机"),
    EE("ee", "电子电气"),
    PHYSICS("physics", "物理"),
    CHEM("chem", "化学材料"),
    BIO("bio", "生物医学"),
    MECH("mech", "机械土木"),
    ENGLISH("english", "外语"),
    POLITICS("politics", "思政通识"),
    ECON("econ", "经管法"),
    ART("art", "人文艺术"),
    PE("pe", "体育"),
    CAREER("career", "就业实践"),
    OTHER("other", "其他");

    companion object {
        fun fromCode(code: String?): Subject =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: OTHER
    }
}

@Immutable
data class ChaoxingCourse(
    val id: String,
    val name: String,
    val clazzId: String,
    val teacher: String = "",
    val subject: Subject = Subject.OTHER,
    val cpi: String = ""
)

@Immutable
data class ChaoxingWorkUrlParams(
    val courseId: String = "",
    val workId: String = "",
    val cpi: String = "",
    val workAnswerId: String = "",
    val classId: String = "",
    val oldWorkId: String = "",
    val enc: String = ""
) {
    fun mergeWith(fallback: ChaoxingWorkUrlParams): ChaoxingWorkUrlParams = ChaoxingWorkUrlParams(
        courseId = courseId.ifBlank { fallback.courseId },
        workId = workId.ifBlank { fallback.workId },
        cpi = cpi.ifBlank { fallback.cpi },
        workAnswerId = workAnswerId.ifBlank { fallback.workAnswerId },
        classId = classId.ifBlank { fallback.classId },
        oldWorkId = oldWorkId.ifBlank { fallback.oldWorkId },
        enc = enc.ifBlank { fallback.enc }
    )

    fun missingRequiredFields(): List<String> = buildList {
        if (courseId.isBlank()) add("courseId")
        if (workId.isBlank()) add("workId")
        if (cpi.isBlank()) add("cpi")
        if (workAnswerId.isBlank()) add("workAnswerId")
        if (classId.isBlank()) add("classId")
        if (oldWorkId.isBlank()) add("oldWorkId")
        if (enc.isBlank()) add("enc")
    }

    val isCompleteForDoHomeWork: Boolean
        get() = missingRequiredFields().isEmpty()
}

@Immutable
data class HomeworkTask(
    val key: String,
    val courseId: String,
    val courseName: String,
    val clazzId: String,
    val subject: Subject,
    val type: TaskType,
    val title: String,
    val status: TaskStatus,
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
    val isPreviewDemo: Boolean = false,
    val cpi: String = "",
    val workId: String = "",
    val workAnswerId: String = "",
    val oldWorkId: String = "",
    val workEnc: String = ""
)

enum class QuestionType(val wire: String, val label: String) {
    SINGLE_CHOICE("single_choice", "单选题"),
    MULTI_CHOICE("multi_choice", "多选题"),
    TRUE_FALSE("true_false", "判断题"),
    FILL_BLANK("fill_blank", "填空题"),
    SHORT_ANSWER("short_answer", "简答题"),
    OTHER("other", "题目");

    companion object {
        fun fromWire(wire: String?): QuestionType =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: OTHER
    }
}

@Immutable
data class QuestionOption(
    val label: String,
    val content: String = "",
    val imageUrls: List<String> = emptyList()
)

@Immutable
data class HomeworkQuestion(
    val taskKey: String,
    val orderIndex: Int,
    val questionType: QuestionType,
    val typeLabel: String,
    val scoreText: String? = null,
    val stem: String,
    val options: List<QuestionOption> = emptyList(),
    val imageUrls: List<String> = emptyList(),
    val extraHint: String? = null
)

enum class AttachmentFileType(val wire: String, val badge: String) {
    PDF("pdf", "PDF"),
    WORD("word", "DOC"),
    EXCEL("excel", "XLS"),
    PPT("ppt", "PPT"),
    IMAGE("image", "图"),
    ARCHIVE("archive", "包"),
    AUDIO("audio", "音"),
    VIDEO("video", "视"),
    CODE("code", "代码"),
    TEXT("text", "文"),
    OTHER("other", "附件");

    companion object {
        fun fromWire(wire: String?): AttachmentFileType =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: OTHER

        fun fromFileNameOrMime(fileName: String, mimeType: String? = null): AttachmentFileType {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val mime = mimeType?.lowercase().orEmpty()
            return when {
                ext == "pdf" || mime.contains("pdf") -> PDF
                ext in setOf("doc", "docx", "wps", "rtf") || mime.contains("word") -> WORD
                ext in setOf("xls", "xlsx", "csv") || mime.contains("excel") || mime.contains("sheet") -> EXCEL
                ext in setOf("ppt", "pptx") || mime.contains("presentation") || mime.contains("powerpoint") -> PPT
                ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg") || mime.startsWith("image/") -> IMAGE
                ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2") -> ARCHIVE
                ext in setOf("mp3", "wav", "m4a", "flac", "aac", "ogg") || mime.startsWith("audio/") -> AUDIO
                ext in setOf("mp4", "mov", "mkv", "avi", "webm") || mime.startsWith("video/") -> VIDEO
                ext in setOf("c", "cpp", "h", "java", "kt", "py", "js", "ts", "html", "css", "json", "xml", "sql", "sh") -> CODE
                ext in setOf("txt", "md", "log") || mime.startsWith("text/") -> TEXT
                else -> OTHER
            }
        }
    }
}

@Immutable
data class HomeworkAttachment(
    val id: String,
    val taskKey: String,
    val name: String,
    val url: String,
    val objectId: String? = null,
    val fileType: AttachmentFileType = AttachmentFileType.OTHER,
    val sizeText: String? = null,
    val mimeType: String? = null,
    val source: String = "detail"
)

enum class AttachmentDownloadState(val wire: String, val label: String) {
    IDLE("idle", "未保存"),
    QUEUED("queued", "等待下载"),
    DOWNLOADING("downloading", "下载中"),
    COMPLETED("completed", "已保存"),
    ALREADY_EXISTS("already_exists", "文件已存在"),
    FAILED("failed", "下载失败");

    companion object {
        fun fromWire(wire: String?): AttachmentDownloadState =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: IDLE
    }
}

@Immutable
data class AttachmentDownloadProgress(
    val attachmentId: String,
    val state: AttachmentDownloadState = AttachmentDownloadState.IDLE,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val message: String? = null,
    val localFileId: String? = null
) {
    val fraction: Float?
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

enum class LocalFileOrigin(val wire: String, val label: String) {
    HOMEWORK_PREVIEW("homework_preview", "作业预览图"),
    LOCAL_SAF("local_saf", "本地文件"),
    LEGACY_ATTACHMENT("legacy_attachment", "作业附件");

    companion object {
        fun fromWire(wire: String?): LocalFileOrigin =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: LEGACY_ATTACHMENT
    }
}

@Immutable
data class CourseAssociationOption(
    val courseId: String,
    val courseName: String,
    val subjectCode: String = ""
) {
    val matchKey: String get() = normalizeCourseLinkKey(courseName)
    val resolvedSubject: Subject?
        get() = subjectCode.takeIf { it.isNotBlank() }?.let { code ->
            Subject.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        }
}

fun normalizeCourseLinkKey(rawName: String?): String {
    if (rawName.isNullOrBlank()) return ""
    return rawName
        .trim()
        .replace(Regex("""\s+"""), "")
        .lowercase()
}

@Immutable
data class LocalSavedFile(
    val localFileId: String,
    val attachmentId: String,
    val objectId: String?,
    val sourceUrl: String,
    val resolvedDownloadUrl: String,
    val fileName: String,
    val localPath: String,
    val fileType: AttachmentFileType,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val taskKey: String,
    val taskTitle: String,
    val courseId: String,
    val courseName: String,
    val savedAt: Long,
    val downloadState: AttachmentDownloadState = AttachmentDownloadState.COMPLETED,
    val contentUri: String = "",
    val fileOrigin: LocalFileOrigin = LocalFileOrigin.LEGACY_ATTACHMENT,
    val originalFileName: String = "",
    val originalFileType: String = "",
    val previewPageIndex: Int = 0,
    val previewPageCount: Int = 0,
    val linkedCourseKey: String = "",
    val subjectCode: String = "",
    val collectionId: String = ""
) {
    val isSafDocument: Boolean
        get() = contentUri.isNotBlank() || fileOrigin == LocalFileOrigin.LOCAL_SAF

    val isPreviewImage: Boolean
        get() = fileOrigin == LocalFileOrigin.HOMEWORK_PREVIEW

    val effectiveCourseKey: String
        get() = linkedCourseKey.ifBlank { normalizeCourseLinkKey(courseName) }

    val hasCourseAssociation: Boolean
        get() = courseName.isNotBlank()

    val resolvedSubject: Subject?
        get() = subjectCode.takeIf { it.isNotBlank() }?.let { code ->
            Subject.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        }

    val hasSubjectAssociation: Boolean
        get() = resolvedSubject != null
}

@Immutable
data class CollectionPreviewPage(
    val pageId: String,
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
    val savedAt: Long = 0L
)

@Immutable
data class CollectionAttachmentItem(
    val collectionAttachmentId: String,
    val collectionId: String,
    val attachmentId: String,
    val objectId: String?,
    val originalFileName: String,
    val originalFileType: AttachmentFileType,
    val sourcePreviewUrl: String,
    val orderIndex: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<CollectionPreviewPage> = emptyList()
) {
    val pageCount: Int get() = pages.size
    val coverPage: CollectionPreviewPage? get() = pages.firstOrNull()
    val totalSizeBytes: Long get() = pages.sumOf { it.sizeBytes }
}

@Immutable
data class HomeworkCollection(
    val collectionId: String,
    val taskKey: String,
    val homeworkTitle: String,
    val courseId: String,
    val courseName: String,
    val linkedCourseKey: String,
    val subjectCode: String,
    val createdAt: Long,
    val updatedAt: Long,
    val attachments: List<CollectionAttachmentItem> = emptyList()
) {
    val attachmentCount: Int get() = attachments.size
    val totalPageCount: Int get() = attachments.sumOf { it.pageCount }
    val totalSizeBytes: Long get() = attachments.sumOf { it.totalSizeBytes }
    val coverPage: CollectionPreviewPage?
        get() = attachments.firstNotNullOfOrNull { it.coverPage }
    val effectiveCourseKey: String
        get() = linkedCourseKey.ifBlank { normalizeCourseLinkKey(courseName) }
    val resolvedSubject: Subject?
        get() = subjectCode.takeIf { it.isNotBlank() }?.let { code ->
            Subject.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        }
    val attachmentTypes: Set<AttachmentFileType>
        get() = attachments.map { it.originalFileType }.toSet()
}

@Immutable
data class HomeworkTaskWithDetails(
    val task: HomeworkTask,
    val questions: List<HomeworkQuestion> = emptyList(),
    val attachments: List<HomeworkAttachment> = emptyList()
)

@Immutable
data class HomeworkStatusChange(
    val taskKey: String,
    val fromStatus: TaskStatus,
    val toStatus: TaskStatus
)

@Immutable
data class HomeworkSyncResult(
    val courseCount: Int,
    val taskCount: Int,
    val workCount: Int = taskCount,
    val examCount: Int = 0,
    val failedCourses: List<String> = emptyList(),
    val failedWorkCourses: List<String> = failedCourses,
    val failedExamCourses: List<String> = emptyList(),
    val workSyncError: String? = null,
    val examSyncError: String? = null,
    val authExpired: Boolean = false,
    val message: String = "",
    val statusChanges: List<HomeworkStatusChange> = emptyList(),
    val hasDataChanged: Boolean = false,
    val elapsedMs: Long = 0L
)

@Immutable
data class ParsedTaskDetails(
    val requirementsSummary: String = "",
    val questions: List<HomeworkQuestion> = emptyList(),
    val attachments: List<HomeworkAttachment> = emptyList(),
    val iframeUrls: List<String> = emptyList(),
    val resolvedAnswerUrl: String? = null,
    val workParams: ChaoxingWorkUrlParams? = null,
    val dueAt: Long? = null,
    val startAt: Long? = null,
    val submittedAt: Long? = null,
    val score: String? = null
)

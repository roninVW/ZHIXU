package com.zhixu.app.feature.homework

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhixu.app.data.homework.AttachmentDownloadProgress
import com.zhixu.app.data.homework.AttachmentDownloadState
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.ChaoxingAuthExpiredException
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingPreviewImageSaver
import com.zhixu.app.data.homework.ChaoxingSource
import com.zhixu.app.data.homework.CollectionAttachmentItem
import com.zhixu.app.data.homework.CollectionPreviewPage
import com.zhixu.app.data.homework.CourseAssociationOption
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkCollection
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.HomeworkQuestion
import com.zhixu.app.data.homework.HomeworkSyncEngine
import com.zhixu.app.data.homework.HomeworkSyncScope
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskEntity
import com.zhixu.app.data.homework.HomeworkTaskWithDetails
import com.zhixu.app.data.homework.LocalFileOrigin
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.homework.PreviewImageSaveOutcome
import com.zhixu.app.data.homework.QuestionOption
import com.zhixu.app.data.homework.QuestionType
import com.zhixu.app.data.homework.ResolveOpenUrlOutcome
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.normalizeCourseLinkKey
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.homework.toEntity
import com.zhixu.app.feature.homework.geometric.HomeworkAnimationQueue
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyle
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyleStore
import com.zhixu.app.feature.homework.geometric.HomeworkRefreshController
import com.zhixu.app.feature.homework.geometric.HomeworkRefreshState
import com.zhixu.app.feature.homework.geometric.QueuedStatusTransition
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class HomeworkBoardUiState(
    val isLoggedIn: Boolean = false,
    val authSummary: String = "未登录学习通",
    val syncing: Boolean = false,
    val syncingWorks: Boolean = false,
    val syncingExams: Boolean = false,
    val syncStep: String = "",
    val statusMessage: String = "",
    val workSyncError: String? = null,
    val examSyncError: String? = null,
    val needLogin: Boolean = false,
    val isShowingPreviewDemo: Boolean = false,
    val detailLoadingKeys: Set<String> = emptySet(),
    val detailErrors: Map<String, String> = emptyMap(),
    val lastSyncedAt: Long = 0L,
    /** 0 = 作业 (default), 1 = 考试 */
    val selectedTypeTab: Int = 0,
    val selectedStatus: TaskStatus? = TaskStatus.TODO,
    val selectedSubject: Subject? = null,
    val showFilterSheet: Boolean = false,
    val showLoginSheet: Boolean = false,
    val expandedTaskKey: String? = null
)

class HomeworkViewModel(application: Application) : AndroidViewModel(application) {

    private val db = HomeworkDatabase.getInstance(application)
    private val dao = db.dao()
    private val vault = ChaoxingCookieVault(application)
    private val http = ChaoxingHttp(cookieProvider = { vault.getCookie() })
    private val source = ChaoxingSource(http)
    private val syncEngine = HomeworkSyncEngine(source, dao)
    private val previewImageSaver = ChaoxingPreviewImageSaver(
        storageDir = ChaoxingPreviewImageSaver.previewImagesDirectory(application),
        http = http,
        dao = dao,
        webViewFallback = ChaoxingPreviewImageSaver.createAndroidWebViewFallback(
            context = application,
            cookieProvider = { vault.getCookie() },
            http = http
        ),
        bitmapValidator = ChaoxingPreviewImageSaver::defaultAndroidBitmapValidator
    )

    val imageLoader = ChaoxingImageLoader(http)

    private val _uiState = MutableStateFlow(
        HomeworkBoardUiState(
            isLoggedIn = vault.hasCookie(),
            authSummary = ChaoxingCookieVault.redactedSummary(vault.getCookie()),
            needLogin = !vault.hasCookie()
        )
    )
    val uiState: StateFlow<HomeworkBoardUiState> = _uiState.asStateFlow()

    val tasks: StateFlow<List<HomeworkTaskWithDetails>> = combine(
        dao.observeTasks(),
        dao.observeAllQuestions(),
        dao.observeAllAttachments()
    ) { taskEntities, questionEntities, attachmentEntities ->
        val questionsByTask = questionEntities.groupBy { it.taskKey }
            .mapValues { (_, list) -> list.map { it.toDomain() } }
        val attachmentsByTask = attachmentEntities.groupBy { it.taskKey }
            .mapValues { (_, list) -> list.map { it.toDomain() } }

        val combined = taskEntities.map { entity ->
            HomeworkTaskWithDetails(
                task = entity.toDomain(),
                questions = questionsByTask[entity.key].orEmpty(),
                attachments = attachmentsByTask[entity.key].orEmpty()
            )
        }
        val hasDemo = combined.any { it.task.isPreviewDemo }
        if (_uiState.value.isShowingPreviewDemo != hasDemo) {
            _uiState.value = _uiState.value.copy(isShowingPreviewDemo = hasDemo)
        }
        combined
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    /** Persistent saved preview images & SAF local files shown in Files and Course Detail. */
    val localFiles: StateFlow<List<LocalSavedFile>> = dao.observeLocalFiles()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    /** Per-homework Collections grouping attachments & ordered preview pages. */
    val homeworkCollections: StateFlow<List<HomeworkCollection>> = combine(
        dao.observeHomeworkCollections(),
        dao.observeAllCollectionAttachments(),
        dao.observeAllCollectionPreviewPages()
    ) { colEntities, attEntities, pageEntities ->
        val pagesByAtt = pageEntities.groupBy { it.collectionAttachmentId }
            .mapValues { (_, list) -> list.map { it.toDomain() }.sortedBy { it.pageIndex } }
        val attsByCol = attEntities.groupBy { it.collectionId }
            .mapValues { (_, list) ->
                list.map { it.toDomain(pagesByAtt[it.collectionAttachmentId].orEmpty()) }
                    .sortedWith(compareBy<CollectionAttachmentItem> { it.orderIndex }.thenBy { it.createdAt })
            }
        colEntities.map { col ->
            col.toDomain(attsByCol[col.collectionId].orEmpty())
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    /** Chaoxing courses available for file-to-course association (merged with Schedule courses in UI). */
    val chaoxingCourseOptions: StateFlow<List<CourseAssociationOption>> = dao.observeCourses()
        .map { list ->
            list.filter { it.name.isNotBlank() }
                .map {
                    CourseAssociationOption(
                        courseId = it.id,
                        courseName = it.name,
                        subjectCode = it.subject.ifBlank { SubjectClassifier.classify(it.name).code }
                    )
                }
                .distinctBy { it.matchKey }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    private val _downloadStates = MutableStateFlow<Map<String, AttachmentDownloadProgress>>(emptyMap())
    val downloadStates: StateFlow<Map<String, AttachmentDownloadProgress>> = _downloadStates.asStateFlow()

    val animationQueue = HomeworkAnimationQueue()
    val refreshController = HomeworkRefreshController(viewModelScope, animationQueue)
    val refreshState: StateFlow<HomeworkRefreshState> = refreshController.state
    val activeStatusTransitions: StateFlow<Map<String, QueuedStatusTransition>> = animationQueue.activeTransitions
    val pinnedTransitionTaskKeys: StateFlow<Set<String>> = animationQueue.pinnedTaskKeys

    @Volatile
    private var latestVisibleTaskKeysOrder: List<String> = emptyList()

    // Deduplicates concurrent per-task detail fetches cleanly
    private val inflightDetails = ConcurrentHashMap<String, Deferred<Unit>>()
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private var skipNextEntryFilterReset = false

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val hasCookie = vault.hasCookie()
            val existing = dao.allTasks()
            if (hasCookie && existing.isEmpty()) {
                syncNow()
            } else if (!hasCookie && (existing.isEmpty() || (existing.all { it.isPreviewDemo != 0 } && existing.none { it.type == TaskType.EXAM.wire }))) {
                seedPreviewDemoTasksLocked()
            }
        }
    }

    /**
     * Called strictly on page-entry transitions into the Homework screen (never on recomposition or refresh).
     * Resets status filter to 「未完成」 ([TaskStatus.TODO]) unless bypassed by a direct deep-link from Files.
     */
    fun onEnterHomeworkPage() {
        if (skipNextEntryFilterReset) {
            skipNextEntryFilterReset = false
            return
        }
        _uiState.value = _uiState.value.copy(
            selectedStatus = TaskStatus.TODO,
            selectedSubject = null
        )
    }

    fun updateVisibleTaskKeysOrder(orderedKeys: List<String>) {
        latestVisibleTaskKeysOrder = orderedKeys
    }

    fun onStatusTransitionFinished(taskKey: String, eventId: Long) {
        animationQueue.markCompleted(taskKey, eventId)
    }

    fun cancelStatusTransitions() {
        animationQueue.cancelAll()
    }

    fun syncNow() = syncWithScope(HomeworkSyncScope.ALL, fromPullToRefresh = false)

    fun syncWorksNow() = syncWithScope(HomeworkSyncScope.WORKS_ONLY, fromPullToRefresh = false)

    fun syncExamsNow() = syncWithScope(HomeworkSyncScope.EXAMS_ONLY, fromPullToRefresh = false)

    /**
     * Pull-to-refresh entry point for the Homework screen.
     * Refreshes the currently active tab (作业 -> WORKS_ONLY, 考试 -> EXAMS_ONLY) for fast turnaround,
     * coalesces duplicate pulls, and triggers geometric status transition animations on verified diffs.
     */
    fun pullToRefreshActiveTab() {
        val targetScope = if (_uiState.value.selectedTypeTab == 1) {
            HomeworkSyncScope.EXAMS_ONLY
        } else {
            HomeworkSyncScope.WORKS_ONLY
        }
        syncWithScope(targetScope, fromPullToRefresh = true)
    }

    private fun syncWithScope(scope: HomeworkSyncScope, fromPullToRefresh: Boolean = false) {
        if (!vault.hasCookie()) {
            _uiState.value = _uiState.value.copy(
                needLogin = true,
                statusMessage = "请先登录学习通账号后再同步作业与考试"
            )
            return
        }

        val trackWorks = scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.WORKS_ONLY
        val trackExams = scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.EXAMS_ONLY

        viewModelScope.launch {
            val result = refreshController.refresh(
                syncScope = scope,
                fromPullToRefresh = fromPullToRefresh,
                orderedVisibleKeysProvider = {
                    if (HomeworkCardStyleStore.getStyle(getApplication()) == HomeworkCardStyle.GEOMETRIC) {
                        latestVisibleTaskKeysOrder
                    } else {
                        emptyList()
                    }
                },
                executeSync = { effectiveScope ->
                    val runWorks = effectiveScope == HomeworkSyncScope.ALL || effectiveScope == HomeworkSyncScope.WORKS_ONLY
                    val runExams = effectiveScope == HomeworkSyncScope.ALL || effectiveScope == HomeworkSyncScope.EXAMS_ONLY
                    _uiState.value = _uiState.value.copy(
                        syncing = true,
                        syncingWorks = if (runWorks) true else _uiState.value.syncingWorks,
                        syncingExams = if (runExams) true else _uiState.value.syncingExams,
                        syncStep = when (effectiveScope) {
                            HomeworkSyncScope.EXAMS_ONLY -> "正在同步学习通考试…"
                            HomeworkSyncScope.WORKS_ONLY -> "正在同步学习通作业…"
                            HomeworkSyncScope.ALL -> "正在连接学习通…"
                        },
                        statusMessage = "",
                        workSyncError = if (runWorks) null else _uiState.value.workSyncError,
                        examSyncError = if (runExams) null else _uiState.value.examSyncError,
                        needLogin = false
                    )
                    val syncOutcome = withContext(Dispatchers.IO) {
                        runCatching {
                            syncEngine.sync(
                                scope = effectiveScope,
                                onProgress = { step ->
                                    _uiState.value = _uiState.value.copy(syncStep = step)
                                }
                            )
                        }.getOrElse { err ->
                            val errMsg = err.message ?: "同步失败，请检查网络连接"
                            com.zhixu.app.data.homework.HomeworkSyncResult(
                                courseCount = 0,
                                taskCount = 0,
                                workCount = 0,
                                examCount = 0,
                                workSyncError = if (runWorks) errMsg else null,
                                examSyncError = if (runExams) errMsg else null,
                                authExpired = err is ChaoxingAuthExpiredException,
                                message = errMsg
                            )
                        }
                    }
                    // Only pass statusChanges to animationQueue when Geometric style is currently active
                    if (HomeworkCardStyleStore.getStyle(getApplication()) != HomeworkCardStyle.GEOMETRIC) {
                        syncOutcome.copy(statusChanges = emptyList())
                    } else {
                        syncOutcome
                    }
                }
            )
            val nextSyncingWorks = if (trackWorks) false else _uiState.value.syncingWorks
            val nextSyncingExams = if (trackExams) false else _uiState.value.syncingExams
            _uiState.value = _uiState.value.copy(
                syncing = nextSyncingWorks || nextSyncingExams,
                syncingWorks = nextSyncingWorks,
                syncingExams = nextSyncingExams,
                syncStep = "",
                needLogin = result.authExpired,
                statusMessage = result.message,
                workSyncError = if (trackWorks) result.workSyncError else _uiState.value.workSyncError,
                examSyncError = if (trackExams) result.examSyncError else _uiState.value.examSyncError,
                lastSyncedAt = if (!result.authExpired && result.courseCount > 0) System.currentTimeMillis() else _uiState.value.lastSyncedAt
            )
            if (!result.authExpired && result.hasDataChanged) {
                ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(getApplication())
            }
            if (!result.authExpired) {
                DeadlineReminderScheduler.rescheduleAsync(getApplication())
            }
        }
    }

    fun saveChaoxingCookieAndSync(rawCookie: String) {
        viewModelScope.launch(Dispatchers.IO) {
            vault.saveCookie(rawCookie)
            val stored = vault.getCookie()
            ChaoxingCookieVault.injectIntoWebView(stored)
            dao.deletePreviewDemoTasks()
            dao.pruneOrphanQuestions()
            dao.pruneOrphanAttachments()
            ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(getApplication())
            _uiState.value = _uiState.value.copy(
                isLoggedIn = stored.isNotBlank(),
                authSummary = ChaoxingCookieVault.redactedSummary(stored),
                needLogin = stored.isBlank(),
                isShowingPreviewDemo = false,
                statusMessage = if (stored.isNotBlank()) "已保存学习通凭据，开始同步作业…" else "凭据为空"
            )
            if (stored.isNotBlank()) {
                syncNow()
            }
        }
    }

    fun logoutChaoxing() {
        animationQueue.cancelAll()
        viewModelScope.launch(Dispatchers.IO) {
            vault.clear()
            // Clears remote homework cache ONLY — NEVER deletes user's saved files in `local_files`!
            dao.clearAllUserHomeworkData()
            DeadlineReminderScheduler.rescheduleAll(getApplication(), allowImmediateTrigger = false)
            ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(getApplication())
            _uiState.value = HomeworkBoardUiState(
                isLoggedIn = false,
                authSummary = "未登录学习通",
                needLogin = true,
                statusMessage = "已退出学习通（已保存到本地的文件不受影响）"
            )
        }
    }

    fun setTypeTab(tabIndex: Int) {
        _uiState.value = _uiState.value.copy(selectedTypeTab = tabIndex.coerceIn(0, 1))
    }

    fun setSelectedStatus(status: TaskStatus?) {
        _uiState.value = _uiState.value.copy(selectedStatus = status)
    }

    fun setSelectedSubject(subject: Subject?) {
        _uiState.value = _uiState.value.copy(selectedSubject = subject)
    }

    fun resetFilters() {
        _uiState.value = _uiState.value.copy(selectedStatus = null, selectedSubject = null)
    }

    fun setShowFilterSheet(show: Boolean) {
        _uiState.value = _uiState.value.copy(showFilterSheet = show)
    }

    fun setShowLoginSheet(show: Boolean) {
        _uiState.value = _uiState.value.copy(showLoginSheet = show)
    }

    fun toggleExpandedTask(taskKey: String) {
        val next = if (_uiState.value.expandedTaskKey == taskKey) null else taskKey
        _uiState.value = _uiState.value.copy(expandedTaskKey = next)
        if (next != null) {
            ensureTaskDetailsLoaded(next, forceRefresh = false)
        }
    }

    /** Called when user taps "返回对应作业详情" from the Files page. */
    fun focusTaskFromFiles(taskKey: String) {
        focusTaskFromDeepLink(taskKey)
    }

    /**
     * Opens a specific homework/exam task detail directly from the desktop Homework Widget or Files.
     * Cold-start safe: resolves the task from Room even if `tasks` StateFlow hasn't emitted yet.
     */
    fun focusTaskFromDeepLink(taskKey: String) {
        val cached = tasks.value.firstOrNull { it.task.key == taskKey }?.task
        skipNextEntryFilterReset = true
        _uiState.value = _uiState.value.copy(
            selectedTypeTab = if (cached?.type == TaskType.EXAM) 1 else 0,
            selectedStatus = null,
            selectedSubject = null,
            expandedTaskKey = taskKey
        )
        if (cached != null) {
            ensureTaskDetailsLoaded(taskKey, forceRefresh = false)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                val entity = dao.getTask(taskKey) ?: return@launch
                val domain = entity.toDomain()
                _uiState.value = _uiState.value.copy(
                    selectedTypeTab = if (domain.type == TaskType.EXAM) 1 else 0,
                    selectedStatus = null,
                    selectedSubject = null,
                    expandedTaskKey = taskKey
                )
                ensureTaskDetailsLoaded(taskKey, forceRefresh = false, preloadedTask = domain)
            }
        }
    }

    /** Opens the Homework List page cleanly from a widget blank-area tap. */
    fun openHomeworkListFromDeepLink() {
        skipNextEntryFilterReset = true
        _uiState.value = _uiState.value.copy(
            selectedTypeTab = 0,
            selectedStatus = TaskStatus.TODO,
            selectedSubject = null,
            expandedTaskKey = null
        )
    }

    fun loadPreviewDemo() {
        viewModelScope.launch(Dispatchers.IO) {
            seedPreviewDemoTasksLocked()
        }
    }

    /**
     * Triggered when a user expands a card (or taps retry/refresh inside the detail panel).
     * Supports both [TaskType.WORK] and [TaskType.EXAM].
     */
    fun ensureTaskDetailsLoaded(
        taskKey: String,
        forceRefresh: Boolean = false,
        preloadedTask: HomeworkTask? = null
    ) {
        val current = tasks.value.firstOrNull { it.task.key == taskKey }
        val task = current?.task ?: preloadedTask ?: return
        if (task.isPreviewDemo) return
        if (!forceRefresh && current != null && (current.questions.isNotEmpty() || (task.detailFetchedAt > 0L && task.requirementsSummary.isNotBlank()))) {
            return
        }
        if (inflightDetails.containsKey(taskKey)) return

        val deferred = viewModelScope.async(Dispatchers.IO) {
            updateDetailLoading(taskKey, loading = true)
            clearDetailError(taskKey)
            try {
                if (!vault.hasCookie()) {
                    throw ChaoxingAuthExpiredException("请先登录学习通后再获取题目详情")
                }
                val parsed = source.fetchTaskFullDetails(task)
                val existing = dao.getTask(taskKey)
                if (existing != null) {
                    val wp = parsed.workParams
                    val updated = existing.copy(
                        dueAt = parsed.dueAt ?: existing.dueAt,
                        startAt = parsed.startAt ?: existing.startAt,
                        submittedAt = parsed.submittedAt ?: existing.submittedAt,
                        score = parsed.score ?: existing.score,
                        answerUrl = parsed.resolvedAnswerUrl?.ifBlank { null } ?: existing.answerUrl,
                        requirementsSummary = parsed.requirementsSummary.ifBlank { existing.requirementsSummary },
                        questionCount = if (parsed.questions.isNotEmpty()) parsed.questions.size else existing.questionCount,
                        detailFetchedAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                        cpi = wp?.cpi?.ifBlank { null } ?: existing.cpi,
                        workId = wp?.workId?.ifBlank { null } ?: existing.workId,
                        workAnswerId = wp?.workAnswerId?.ifBlank { null } ?: existing.workAnswerId,
                        oldWorkId = wp?.oldWorkId?.ifBlank { null } ?: existing.oldWorkId,
                        workEnc = wp?.enc?.ifBlank { null } ?: existing.workEnc
                    )
                    dao.upsertTasks(listOf(updated))
                    ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(getApplication())
                    if (updated.dueAt != existing.dueAt) {
                        DeadlineReminderScheduler.rescheduleAsync(getApplication())
                    }
                }
                if (parsed.questions.isNotEmpty()) {
                    dao.replaceQuestionsIfNonEmpty(taskKey, parsed.questions.map { it.toEntity() })
                }
                if (parsed.attachments.isNotEmpty()) {
                    dao.mergeAttachmentsIfNonEmpty(parsed.attachments.map { it.toEntity() })
                }
            } catch (e: ChaoxingAuthExpiredException) {
                setDetailError(taskKey, e.message ?: "学习通登录已过期，请重新登录")
                _uiState.value = _uiState.value.copy(needLogin = true)
            } catch (e: Exception) {
                setDetailError(taskKey, e.message ?: "加载题目详情失败，请点击重试")
            } finally {
                updateDetailLoading(taskKey, loading = false)
                inflightDetails.remove(taskKey)
            }
        }
        inflightDetails[taskKey] = deferred
    }

    /**
     * Explicitly triggered by user tapping「保存预览图」on a single attachment.
     * Fetches real preview images from `ananas/modules/pub/preview.html?objectid=...` (never
     * downloading raw DOCX/PDF as preview images or saving HTML error pages), validates image
     * bytes, deduplicates by objectId, and saves into Files with course & homework linkage.
     */
    fun downloadAttachment(task: HomeworkTask, attachment: HomeworkAttachment) {
        if (task.isPreviewDemo) {
            updateDownloadState(
                AttachmentDownloadProgress(
                    attachmentId = attachment.id,
                    state = AttachmentDownloadState.FAILED,
                    message = "当前为离线示例，请先登录学习通后再保存真实附件预览图"
                )
            )
            return
        }
        if (!vault.hasCookie()) {
            _uiState.value = _uiState.value.copy(needLogin = true)
            updateDownloadState(
                AttachmentDownloadProgress(
                    attachmentId = attachment.id,
                    state = AttachmentDownloadState.FAILED,
                    message = "请先登录学习通后再保存预览图"
                )
            )
            return
        }
        if (activeDownloadJobs[attachment.id]?.isActive == true) return

        updateDownloadState(
            AttachmentDownloadProgress(
                attachmentId = attachment.id,
                state = AttachmentDownloadState.QUEUED,
                message = "正在准备获取附件预览图…"
            )
        )

        val job = viewModelScope.launch {
            try {
                val outcome = previewImageSaver.savePreviewImages(
                    task = task,
                    attachment = attachment,
                    onProgress = { stageText, donePages, totalPages ->
                        updateDownloadState(
                            AttachmentDownloadProgress(
                                attachmentId = attachment.id,
                                state = AttachmentDownloadState.DOWNLOADING,
                                downloadedBytes = donePages.toLong(),
                                totalBytes = totalPages.toLong().coerceAtLeast(1L),
                                message = stageText
                            )
                        )
                    }
                )
                when (outcome) {
                    is PreviewImageSaveOutcome.Saved -> {
                        val firstFile = outcome.files.first()
                        val pageCount = outcome.files.size
                        val totalSize = outcome.files.sumOf { it.sizeBytes }
                        val msg = when {
                            outcome.alreadyExisted && pageCount > 1 -> "预览图已保存在「文件」（共 $pageCount 页）"
                            outcome.alreadyExisted -> "预览图已保存在「文件」中"
                            pageCount > 1 -> "已保存全部 $pageCount 页预览图到「文件」"
                            else -> "已保存预览图到「文件」"
                        }
                        updateDownloadState(
                            AttachmentDownloadProgress(
                                attachmentId = attachment.id,
                                state = if (outcome.alreadyExisted) AttachmentDownloadState.ALREADY_EXISTS else AttachmentDownloadState.COMPLETED,
                                downloadedBytes = totalSize,
                                totalBytes = totalSize,
                                message = msg,
                                localFileId = firstFile.localFileId
                            )
                        )
                    }
                    is PreviewImageSaveOutcome.AuthRequired -> {
                        _uiState.value = _uiState.value.copy(needLogin = true)
                        updateDownloadState(
                            AttachmentDownloadProgress(
                                attachmentId = attachment.id,
                                state = AttachmentDownloadState.FAILED,
                                message = outcome.message
                            )
                        )
                    }
                    is PreviewImageSaveOutcome.Failed -> {
                        updateDownloadState(
                            AttachmentDownloadProgress(
                                attachmentId = attachment.id,
                                state = AttachmentDownloadState.FAILED,
                                message = outcome.message
                            )
                        )
                    }
                    PreviewImageSaveOutcome.Cancelled -> {
                        updateDownloadState(
                            AttachmentDownloadProgress(
                                attachmentId = attachment.id,
                                state = AttachmentDownloadState.IDLE,
                                message = "已取消保存预览图"
                            )
                        )
                    }
                }
            } catch (_: CancellationException) {
                updateDownloadState(
                    AttachmentDownloadProgress(
                        attachmentId = attachment.id,
                        state = AttachmentDownloadState.IDLE,
                        message = "已取消保存预览图"
                    )
                )
            } finally {
                activeDownloadJobs.remove(attachment.id)
            }
        }
        activeDownloadJobs[attachment.id] = job
    }

    /** Saves preview images for all currently unsaved attachments of a homework task. */
    fun downloadAllAttachments(task: HomeworkTask, attachments: List<HomeworkAttachment>) {
        val savedNow = localFiles.value
        attachments.forEach { att ->
            val alreadySaved = findMatchingSavedFile(att, savedNow) != null
            if (!alreadySaved) {
                downloadAttachment(task, att)
            } else {
                updateDownloadState(
                    AttachmentDownloadProgress(
                        attachmentId = att.id,
                        state = AttachmentDownloadState.ALREADY_EXISTS,
                        message = "预览图已存在"
                    )
                )
            }
        }
    }

    fun cancelAttachmentDownload(attachmentId: String) {
        previewImageSaver.cancel(attachmentId)
        activeDownloadJobs.remove(attachmentId)?.cancel()
        updateDownloadState(
            AttachmentDownloadProgress(
                attachmentId = attachmentId,
                state = AttachmentDownloadState.IDLE
            )
        )
    }

    /**
     * Imports a user-selected device document via Storage Access Framework (`ACTION_OPEN_DOCUMENT`),
     * persists URI read permission across restarts, deduplicates by URI, and stores course linkage.
     */
    suspend fun addLocalSafFile(
        context: Context,
        uri: Uri,
        course: CourseAssociationOption?,
        subjectCode: String = "",
        homeworkTaskKey: String = "",
        homeworkTaskTitle: String = ""
    ): Result<Pair<LocalSavedFile, Boolean>> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.applicationContext.contentResolver
            runCatching {
                cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val effectiveSubject = subjectCode.ifBlank {
                course?.subjectCode.orEmpty().ifBlank {
                    course?.courseName?.takeIf { it.isNotBlank() }?.let { SubjectClassifier.classify(it).code }.orEmpty()
                }
            }
            val uriStr = uri.toString()
            val existing = dao.findLocalFileByContentUri(uriStr)
            if (existing != null) {
                val targetCourseId = course?.courseId ?: existing.courseId
                val targetCourseName = course?.courseName ?: existing.courseName
                val targetKey = normalizeCourseLinkKey(targetCourseName)
                val targetSubj = effectiveSubject.ifBlank { existing.subjectCode }
                val targetTaskKey = homeworkTaskKey.ifBlank { existing.taskKey }
                val targetTaskTitle = homeworkTaskTitle.ifBlank { existing.taskTitle }
                dao.updateLocalFileAssociations(
                    localFileId = existing.localFileId,
                    courseId = targetCourseId,
                    courseName = targetCourseName,
                    linkedCourseKey = targetKey,
                    subjectCode = targetSubj,
                    taskKey = targetTaskKey,
                    taskTitle = targetTaskTitle
                )
                val updated = existing.copy(
                    courseId = targetCourseId,
                    courseName = targetCourseName,
                    linkedCourseKey = targetKey,
                    subjectCode = targetSubj,
                    taskKey = targetTaskKey,
                    taskTitle = targetTaskTitle
                )
                return@runCatching updated.toDomain() to true
            }

            var displayName = ""
            var sizeBytes = 0L
            runCatching {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) displayName = cursor.getString(nameIdx).orEmpty()
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
            val mimeType = cr.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
            if (displayName.isBlank()) {
                displayName = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty().ifBlank { "本地文件" }
            }
            val fileType = AttachmentFileType.fromFileNameOrMime(displayName, mimeType)
            val courseId = course?.courseId.orEmpty()
            val courseName = course?.courseName.orEmpty()
            val saved = LocalSavedFile(
                localFileId = "saf_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                attachmentId = "",
                objectId = null,
                sourceUrl = "",
                resolvedDownloadUrl = "",
                fileName = displayName,
                localPath = "",
                fileType = fileType,
                mimeType = mimeType,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                sha256 = "",
                taskKey = homeworkTaskKey,
                taskTitle = homeworkTaskTitle,
                courseId = courseId,
                courseName = courseName,
                savedAt = System.currentTimeMillis(),
                downloadState = AttachmentDownloadState.COMPLETED,
                contentUri = uriStr,
                fileOrigin = LocalFileOrigin.LOCAL_SAF,
                originalFileName = displayName,
                originalFileType = fileType.wire,
                previewPageIndex = 0,
                previewPageCount = 0,
                linkedCourseKey = normalizeCourseLinkKey(courseName),
                subjectCode = effectiveSubject,
                collectionId = ""
            )
            dao.upsertLocalFile(saved.toEntity())
            saved to false
        }
    }

    /** Updates course, subject, and optional homework linkage for a local file without duplicating files. */
    fun updateLocalFileAssociations(
        localFileId: String,
        course: CourseAssociationOption?,
        subjectCode: String = "",
        homeworkTaskKey: String = "",
        homeworkTaskTitle: String = ""
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val courseId = course?.courseId.orEmpty()
            val courseName = course?.courseName.orEmpty()
            val linkedKey = normalizeCourseLinkKey(courseName)
            val effectiveSubject = subjectCode.ifBlank {
                course?.subjectCode.orEmpty().ifBlank {
                    course?.courseName?.takeIf { it.isNotBlank() }?.let { SubjectClassifier.classify(it).code }.orEmpty()
                }
            }
            dao.updateLocalFileAssociations(
                localFileId = localFileId,
                courseId = courseId,
                courseName = courseName,
                linkedCourseKey = linkedKey,
                subjectCode = effectiveSubject,
                taskKey = homeworkTaskKey,
                taskTitle = homeworkTaskTitle
            )
        }
    }

    /** Updates or clears the course association of any file in Files (SAF local file or preview image). */
    fun updateLocalFileCourseAssociation(localFileId: String, course: CourseAssociationOption?) {
        updateLocalFileAssociations(localFileId = localFileId, course = course)
    }

    /**
     * Deletes a single preview page from its attachment, clearly distinguishing between:
     * - [deleteLocalDiskFile] = false: removes ONLY the in-app record.
     * - [deleteLocalDiskFile] = true: deletes BOTH the local disk image file AND the in-app record.
     */
    fun deletePreviewPage(
        page: CollectionPreviewPage,
        deleteLocalDiskFile: Boolean,
        onComplete: (String) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (deleteLocalDiskFile && page.localPath.isNotBlank()) {
                runCatching { File(page.localPath).takeIf { it.exists() }?.delete() }
            }
            dao.deleteCollectionPreviewPageById(page.pageId)
            if (page.localFileId.isNotBlank()) {
                dao.deleteLocalFileById(page.localFileId)
            }
            val remaining = dao.getPagesForCollectionAttachment(page.collectionAttachmentId)
            if (remaining.isEmpty()) {
                dao.deleteCollectionAttachmentById(page.collectionAttachmentId)
                val remainingAtts = dao.getCollectionAttachments(page.collectionId)
                if (remainingAtts.isEmpty()) {
                    dao.deleteHomeworkCollectionById(page.collectionId)
                }
            } else {
                // Re-index remaining pages cleanly 1..N
                val reindexed = remaining.mapIndexed { idx, p -> p.copy(pageIndex = idx + 1) }
                dao.upsertCollectionPreviewPages(reindexed)
                dao.getCollectionAttachmentById(page.collectionAttachmentId)?.let { att ->
                    dao.upsertCollectionAttachment(
                        att.copy(pageCount = reindexed.size, updatedAt = System.currentTimeMillis())
                    )
                }
            }
            val msg = if (deleteLocalDiskFile) "已删除该预览图记录及本地图片文件" else "已仅移除该预览图的应用内记录"
            withContext(Dispatchers.Main) { onComplete(msg) }
        }
    }

    /**
     * Deletes an entire attachment (and all its ordered preview pages) from a Collection.
     */
    fun deleteCollectionAttachment(
        attachment: CollectionAttachmentItem,
        deleteLocalDiskFiles: Boolean,
        onComplete: (String) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val pages = dao.getPagesForCollectionAttachment(attachment.collectionAttachmentId)
            if (deleteLocalDiskFiles) {
                pages.forEach { p ->
                    if (p.localPath.isNotBlank()) {
                        runCatching { File(p.localPath).takeIf { it.exists() }?.delete() }
                    }
                }
            }
            val localIds = pages.mapNotNull { it.localFileId.takeIf(String::isNotBlank) }
            if (localIds.isNotEmpty()) {
                dao.deleteLocalFilesByIds(localIds)
            }
            dao.deleteCollectionPreviewPagesForAttachment(attachment.collectionAttachmentId)
            dao.deleteCollectionAttachmentById(attachment.collectionAttachmentId)
            val remainingAtts = dao.getCollectionAttachments(attachment.collectionId)
            if (remainingAtts.isEmpty()) {
                dao.deleteHomeworkCollectionById(attachment.collectionId)
            }
            val cur = _downloadStates.value
            if (attachment.attachmentId in cur) {
                _downloadStates.value = cur - attachment.attachmentId
            }
            val msg = if (deleteLocalDiskFiles) {
                "已删除附件「${attachment.originalFileName}」及 ${pages.size} 张本地预览图"
            } else {
                "已仅移除附件「${attachment.originalFileName}」的应用内记录"
            }
            withContext(Dispatchers.Main) { onComplete(msg) }
        }
    }

    /**
     * Deletes an entire Homework Collection (all attachments & preview pages).
     */
    fun deleteHomeworkCollection(
        collection: HomeworkCollection,
        deleteLocalDiskFiles: Boolean,
        onComplete: (String) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val pages = dao.getPagesForCollection(collection.collectionId)
            if (deleteLocalDiskFiles) {
                pages.forEach { p ->
                    if (p.localPath.isNotBlank()) {
                        runCatching { File(p.localPath).takeIf { it.exists() }?.delete() }
                    }
                }
            }
            val localIds = pages.mapNotNull { it.localFileId.takeIf(String::isNotBlank) }
            if (localIds.isNotEmpty()) {
                dao.deleteLocalFilesByIds(localIds)
            }
            dao.deleteCollectionPreviewPagesForCollection(collection.collectionId)
            dao.deleteCollectionAttachmentsForCollection(collection.collectionId)
            dao.deleteHomeworkCollectionById(collection.collectionId)
            val attIds = collection.attachments.map { it.attachmentId }.toSet()
            if (attIds.isNotEmpty()) {
                _downloadStates.value = _downloadStates.value - attIds
            }
            val msg = if (deleteLocalDiskFiles) {
                "已删除合集「${collection.homeworkTitle}」及全部 ${pages.size} 张本地预览图"
            } else {
                "已仅移除合集「${collection.homeworkTitle}」的应用内记录（本地文件保留）"
            }
            withContext(Dispatchers.Main) { onComplete(msg) }
        }
    }

    /**
     * Removes ONLY the in-app record from Files without deleting the device's original file.
     * Releases persistable SAF URI permission when no remaining record references it.
     */
    fun removeLocalFileRecordOnly(context: Context, localFile: LocalSavedFile) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteLocalFileById(localFile.localFileId)
            if (localFile.contentUri.isNotBlank()) {
                val stillUsed = dao.findLocalFileByContentUri(localFile.contentUri) != null
                if (!stillUsed) {
                    runCatching {
                        context.applicationContext.contentResolver.releasePersistableUriPermission(
                            Uri.parse(localFile.contentUri),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
            }
            val cur = _downloadStates.value
            if (localFile.attachmentId in cur) {
                _downloadStates.value = cur - localFile.attachmentId
            }
        }
    }

    /**
     * Explicitly deletes BOTH the in-app record AND the underlying file ONLY after user confirmation:
     * - For app-internal preview images: deletes app-private file on disk + DB row.
     * - For SAF external documents: deletes via `DocumentsContract.deleteDocument` ONLY when
     *   explicitly confirmed by the user, then removes the DB row.
     */
    fun deleteLocalFileWithSource(
        context: Context,
        localFile: LocalSavedFile,
        onComplete: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var sourceDeleted = false
            var message = "已删除文件记录"
            if (localFile.contentUri.isNotBlank()) {
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(
                        context.applicationContext.contentResolver,
                        Uri.parse(localFile.contentUri)
                    )
                }.getOrDefault(false)
                sourceDeleted = deleted
                message = if (deleted) "已删除设备原始文件及应用记录" else "设备文件系统未允许删除原文件，已移除应用内记录"
            } else if (localFile.localPath.isNotBlank()) {
                val deleted = runCatching {
                    val f = File(localFile.localPath)
                    !f.exists() || f.delete()
                }.getOrDefault(false)
                sourceDeleted = deleted
                message = if (deleted) "已删除预览图缓存及记录" else "已移除应用内记录"
            }
            dao.deleteLocalFileById(localFile.localFileId)
            val cur = _downloadStates.value
            if (localFile.attachmentId in cur) {
                _downloadStates.value = cur - localFile.attachmentId
            }
            withContext(Dispatchers.Main) {
                onComplete(sourceDeleted, message)
            }
        }
    }

    /** Legacy wrapper preserved for compatibility (deletes app-internal file + record; never touches SAF source). */
    fun deleteLocalFile(localFile: LocalSavedFile) {
        viewModelScope.launch(Dispatchers.IO) {
            if (localFile.contentUri.isBlank() && localFile.localPath.isNotBlank()) {
                runCatching {
                    val f = File(localFile.localPath)
                    if (f.exists()) f.delete()
                }
            }
            dao.deleteLocalFileById(localFile.localFileId)
            val cur = _downloadStates.value
            if (localFile.attachmentId in cur) {
                _downloadStates.value = cur - localFile.attachmentId
            }
        }
    }

    fun findMatchingPreviewFiles(
        attachment: HomeworkAttachment,
        savedList: List<LocalSavedFile> = localFiles.value
    ): List<LocalSavedFile> {
        val oid = attachment.objectId?.takeIf { it.isNotBlank() }
        return savedList.filter { file ->
            val idMatch = (oid != null && file.objectId == oid) ||
                file.attachmentId == attachment.id ||
                (file.sourceUrl.isNotBlank() && file.sourceUrl == attachment.url)
            val isPreview = file.fileOrigin == LocalFileOrigin.HOMEWORK_PREVIEW
            val exists = file.localPath.isNotBlank() && File(file.localPath).exists()
            idMatch && isPreview && exists
        }.sortedBy { it.previewPageIndex }
    }

    fun findMatchingSavedFile(
        attachment: HomeworkAttachment,
        savedList: List<LocalSavedFile> = localFiles.value
    ): LocalSavedFile? {
        return findMatchingPreviewFiles(attachment, savedList).firstOrNull()
    }

    fun filesLinkedToCourse(
        courseName: String,
        courseId: String = "",
        savedList: List<LocalSavedFile> = localFiles.value
    ): List<LocalSavedFile> {
        val targetKey = normalizeCourseLinkKey(courseName)
        if (targetKey.isEmpty() && courseId.isBlank()) return emptyList()
        return savedList.filter { f ->
            (targetKey.isNotEmpty() && f.effectiveCourseKey == targetKey) ||
                (courseId.isNotBlank() && f.courseId == courseId)
        }
    }

    suspend fun resolveOpenUrlResult(taskKey: String): ResolveOpenUrlOutcome {
        val item = tasks.value.firstOrNull { it.task.key == taskKey }?.task
            ?: return ResolveOpenUrlOutcome.Incomplete(listOf("task"), "未找到该作业记录")
        if (item.isPreviewDemo) {
            return ResolveOpenUrlOutcome.Incomplete(listOf("login"), "当前为离线示例，请先登录学习通后再打开真实作业")
        }
        return withContext(Dispatchers.IO) {
            val outcome = source.resolveOpenUrlResult(item)
            if (outcome is ResolveOpenUrlOutcome.AuthRequired) {
                _uiState.value = _uiState.value.copy(needLogin = true)
            }
            if (outcome is ResolveOpenUrlOutcome.Ready) {
                val p = outcome.resolvedParams
                val refreshedUrl = outcome.refreshedEntryUrl?.takeIf { it.isNotBlank() }
                runCatching {
                    val existing = dao.getTask(item.key)
                    if (existing != null) {
                        dao.upsertTasks(
                            listOf(
                                existing.copy(
                                    url = refreshedUrl ?: existing.url,
                                    answerUrl = outcome.url,
                                    cpi = p?.cpi?.ifBlank { null } ?: existing.cpi,
                                    workId = p?.workId?.ifBlank { null } ?: existing.workId,
                                    workAnswerId = p?.workAnswerId?.ifBlank { null } ?: existing.workAnswerId,
                                    oldWorkId = p?.oldWorkId?.ifBlank { null } ?: existing.oldWorkId,
                                    workEnc = p?.enc?.ifBlank { null } ?: existing.workEnc,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        )
                    } else if (p != null) {
                        dao.updateTaskWorkParams(
                            key = item.key,
                            cpi = p.cpi,
                            workId = p.workId,
                            workAnswerId = p.workAnswerId,
                            oldWorkId = p.oldWorkId,
                            workEnc = p.enc,
                            answerUrl = outcome.url,
                            updatedAt = System.currentTimeMillis()
                        )
                    }
                }
            }
            outcome
        }
    }

    suspend fun resolveOpenUrl(taskKey: String): String {
        return when (val outcome = resolveOpenUrlResult(taskKey)) {
            is ResolveOpenUrlOutcome.Ready -> outcome.url
            else -> ""
        }
    }

    private fun updateDownloadState(progress: AttachmentDownloadProgress) {
        _downloadStates.value = _downloadStates.value + (progress.attachmentId to progress)
    }

    private fun updateDetailLoading(key: String, loading: Boolean) {
        val cur = _uiState.value.detailLoadingKeys
        val next = if (loading) cur + key else cur - key
        _uiState.value = _uiState.value.copy(detailLoadingKeys = next)
    }

    private fun setDetailError(key: String, message: String) {
        _uiState.value = _uiState.value.copy(detailErrors = _uiState.value.detailErrors + (key to message))
    }

    private fun clearDetailError(key: String) {
        if (key in _uiState.value.detailErrors) {
            _uiState.value = _uiState.value.copy(detailErrors = _uiState.value.detailErrors - key)
        }
    }

    private suspend fun seedPreviewDemoTasksLocked() {
        val now = System.currentTimeMillis()
        val hour = 3600_000L
        val day = 24L * hour

        // Offline preview demo tasks (both homework and exams; cleared automatically upon real login)
        val demoTasks = listOf(
            HomeworkTaskEntity(
                key = "DEMO|cs101|#1001",
                courseId = "cs101",
                courseName = "操作系统原理",
                clazzId = "cls101",
                subject = Subject.CS.code,
                type = TaskType.WORK.wire,
                title = "实验四：进程调度算法与死锁检测",
                status = TaskStatus.TODO.wire,
                statusText = "待完成",
                dueAt = now + 9 * hour,
                startAt = now - 3 * day,
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "请完成以下 4 道基础巩固题，并下载实验指导书与测试代码框架，按规范命名后在学习通提交压缩包。",
                questionCount = 4,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|math201|#1002",
                courseId = "math201",
                courseName = "高等数学 A（下）",
                clazzId = "cls201",
                subject = Subject.MATH.code,
                type = TaskType.WORK.wire,
                title = "第 9 章多元函数微分学习题作业",
                status = TaskStatus.TODO.wire,
                statusText = "未完成",
                dueAt = now + 2 * day + 4 * hour,
                startAt = now - day,
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "请结合公式速查表附件完成课后推导作业。",
                questionCount = 2,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|cs102|#1003",
                courseId = "cs102",
                courseName = "计算机图形学",
                clazzId = "cls102",
                subject = Subject.CS.code,
                type = TaskType.WORK.wire,
                title = "AGSL 光线折射与高斯模糊着色器作业",
                status = TaskStatus.TODO.wire,
                statusText = "待完成",
                dueAt = now + 6 * day,
                startAt = now - 2 * day,
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "结合课件推导双边滤波与渐进式多层遮罩权重。",
                questionCount = 2,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|eng301|#1004",
                courseId = "eng301",
                courseName = "大学学术英语",
                clazzId = "cls301",
                subject = Subject.ENGLISH.code,
                type = TaskType.WORK.wire,
                title = "Unit 6 Academic Abstract Writing",
                status = TaskStatus.GRADED.wire,
                statusText = "已完成",
                dueAt = now - 2 * day,
                submittedAt = now - 3 * day,
                score = "94.5",
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "根据提供的 IEEE 论文样本撰写 250 词以内的结构化摘要。",
                questionCount = 1,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|pol501|#1006",
                courseId = "pol501",
                courseName = "马克思主义基本原理",
                clazzId = "cls501",
                subject = Subject.POLITICS.code,
                type = TaskType.WORK.wire,
                title = "第 4 周课后思考与文献综述",
                status = TaskStatus.TODO.wire,
                statusText = "未完成",
                dueAt = now - 6 * hour,
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "已超过截止时间。",
                questionCount = 0,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|cs101|#exam2001",
                courseId = "cs101",
                courseName = "操作系统原理",
                clazzId = "cls101",
                subject = Subject.CS.code,
                type = TaskType.EXAM.wire,
                title = "阶段测验：进程同步与虚拟内存",
                status = TaskStatus.TODO.wire,
                statusText = "待考试",
                dueAt = now + 3 * day,
                startAt = now - 6 * hour,
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "限时 60 分钟，共 1 次作答机会，请在截止时间前前往学习通完成。",
                questionCount = 0,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            ),
            HomeworkTaskEntity(
                key = "DEMO|math201|#exam2002",
                courseId = "math201",
                courseName = "高等数学 A（下）",
                clazzId = "cls201",
                subject = Subject.MATH.code,
                type = TaskType.EXAM.wire,
                title = "期中在线考试",
                status = TaskStatus.GRADED.wire,
                statusText = "已完成",
                dueAt = now - 5 * day,
                submittedAt = now - 6 * day,
                score = "92",
                url = "https://mooc1.chaoxing.com",
                requirementsSummary = "期中闭卷测试已完成批阅。",
                questionCount = 0,
                detailFetchedAt = now,
                firstSeenAt = now,
                updatedAt = now,
                isPreviewDemo = 1
            )
        )

        val demoQuestions = listOf(
            HomeworkQuestion(
                taskKey = "DEMO|cs101|#1001",
                orderIndex = 1,
                questionType = QuestionType.SINGLE_CHOICE,
                typeLabel = "单选题",
                scoreText = "10分",
                stem = "在多级反馈队列调度算法（MLFQ）中，当一个进程在当前队列的时间片用完但尚未完成时，系统通常会将其如何处理？",
                options = listOf(
                    QuestionOption("A", "保持在原队列队首等待下次调度"),
                    QuestionOption("B", "降级至下一级优先级更低、时间片更长的队列末尾"),
                    QuestionOption("C", "直接提升至最高优先级实时队列"),
                    QuestionOption("D", "挂起并移入外存对换区")
                )
            ),
            HomeworkQuestion(
                taskKey = "DEMO|cs101|#1001",
                orderIndex = 2,
                questionType = QuestionType.MULTI_CHOICE,
                typeLabel = "多选题",
                scoreText = "15分",
                stem = "产生系统死锁（Deadlock）必须同时满足哪四个必要条件？",
                options = listOf(
                    QuestionOption("A", "互斥条件（Mutual Exclusion）"),
                    QuestionOption("B", "请求与保持条件（Hold and Wait）"),
                    QuestionOption("C", "不可剥夺条件（No Preemption）"),
                    QuestionOption("D", "循环等待条件（Circular Wait）")
                )
            ),
            HomeworkQuestion(
                taskKey = "DEMO|cs101|#1001",
                orderIndex = 3,
                questionType = QuestionType.FILL_BLANK,
                typeLabel = "填空题",
                scoreText = "10分",
                stem = "银行家算法在分配资源前会检查系统是否处于 ______ 状态，以避免系统进入死锁。",
                extraHint = "共 1 空"
            ),
            HomeworkQuestion(
                taskKey = "DEMO|cs101|#1001",
                orderIndex = 4,
                questionType = QuestionType.SHORT_ANSWER,
                typeLabel = "简答题",
                scoreText = "25分",
                stem = "对比短作业优先（SJF）与时间片轮转（RR）在平均周转时间和交互响应时间上的优缺点，并说明如何结合实际场景选择时间片长度。",
                extraHint = "主观作答（可前往学习通提交）"
            ),
            HomeworkQuestion(
                taskKey = "DEMO|math201|#1002",
                orderIndex = 1,
                questionType = QuestionType.TRUE_FALSE,
                typeLabel = "判断题",
                scoreText = "10分",
                stem = "若二元函数 f(x, y) 在点 (x_0, y_0) 处两个一阶偏导数都存在，则该函数在该点必定连续。",
                options = listOf(
                    QuestionOption("对", "正确"),
                    QuestionOption("错", "错误")
                )
            ),
            HomeworkQuestion(
                taskKey = "DEMO|math201|#1002",
                orderIndex = 2,
                questionType = QuestionType.SHORT_ANSWER,
                typeLabel = "计算题",
                scoreText = "20分",
                stem = "设 z = e^(x^2 + y^2) · sin(xy)，求全微分 dz 与二阶混合偏导数 ∂²z / ∂x∂y。",
                extraHint = "主观作答（可前往学习通提交）"
            ),
            HomeworkQuestion(
                taskKey = "DEMO|cs102|#1003",
                orderIndex = 1,
                questionType = QuestionType.SINGLE_CHOICE,
                typeLabel = "单选题",
                scoreText = "15分",
                stem = "在分层渐进式模糊（Progressive Blur）中，为什么相邻两层的遮罩权重需要相互重叠？",
                options = listOf(
                    QuestionOption("A", "为了减少 GPU 纹理采样带宽"),
                    QuestionOption("B", "避免层与层交界处出现断层条纹或模糊半径突变接缝"),
                    QuestionOption("C", "强制把高斯核降级为盒式滤波")
                )
            ),
            HomeworkQuestion(
                taskKey = "DEMO|cs102|#1003",
                orderIndex = 2,
                questionType = QuestionType.SHORT_ANSWER,
                typeLabel = "简答题",
                scoreText = "25分",
                stem = "推导分离式二维高斯模糊将时间复杂度从 O(r²) 降至 O(2r) 的数学依据。",
                extraHint = "主观作答（可前往学习通提交）"
            ),
            HomeworkQuestion(
                taskKey = "DEMO|eng301|#1004",
                orderIndex = 1,
                questionType = QuestionType.SHORT_ANSWER,
                typeLabel = "写作题",
                scoreText = "100分",
                stem = "Write a structured 200-250 word abstract covering Background, Method, Results, and Conclusion.",
                extraHint = "已批阅 · 得分 94.5"
            )
        )

        val demoAttachments = listOf(
            HomeworkAttachment(
                id = "demo_att_1",
                taskKey = "DEMO|cs101|#1001",
                name = "实验四_进程调度指导书.pdf",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.PDF,
                sizeText = "2.4 MB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_2",
                taskKey = "DEMO|cs101|#1001",
                name = "scheduler_template.zip",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.ARCHIVE,
                sizeText = "148 KB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_3",
                taskKey = "DEMO|cs101|#1001",
                name = "测试用例集_2026.csv",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.EXCEL,
                sizeText = "36 KB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_4",
                taskKey = "DEMO|cs101|#1001",
                name = "实验报告提交模板.docx",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.WORD,
                sizeText = "82 KB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_5",
                taskKey = "DEMO|math201|#1002",
                name = "第9章多元微分公式速查.pdf",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.PDF,
                sizeText = "1.1 MB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_6",
                taskKey = "DEMO|cs102|#1003",
                name = "AGSL_Refraction_Ref.png",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.IMAGE,
                sizeText = "640 KB",
                source = "demo"
            ),
            HomeworkAttachment(
                id = "demo_att_7",
                taskKey = "DEMO|eng301|#1004",
                name = "IEEE_Sample_Abstract.docx",
                url = "https://mooc1.chaoxing.com",
                fileType = AttachmentFileType.WORD,
                sizeText = "54 KB",
                source = "demo"
            )
        )

        dao.upsertTasks(demoTasks)
        demoQuestions.groupBy { it.taskKey }.forEach { (k, list) ->
            dao.replaceQuestionsIfNonEmpty(k, list.map { it.toEntity() })
        }
        dao.mergeAttachmentsIfNonEmpty(demoAttachments.map { it.toEntity() })
        ScheduleWidgetRefreshCoordinator.notifyHomeworkDataChanged(getApplication())
    }
}

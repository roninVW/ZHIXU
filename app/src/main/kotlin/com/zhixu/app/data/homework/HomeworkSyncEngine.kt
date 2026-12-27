/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bucketing & secondary expiration check ported directly from xuexitong-tool.
 *
 * Chaoxing's list status occasionally stays "未交" even after `dueAt` has passed;
 * [effectiveStatus] applies the secondary `dueAt <= nowMillis` expiration check consistently
 * everywhere (badges, filters, status counts, and grouping).
 */
object TaskBuckets {

    fun effectiveStatus(task: HomeworkTask, nowMillis: Long = System.currentTimeMillis()): TaskStatus =
        if (task.status == TaskStatus.TODO && task.dueAt != null && task.dueAt <= nowMillis) {
            TaskStatus.EXPIRED
        } else {
            task.status
        }

    fun sortForBoard(
        tasks: List<HomeworkTaskWithDetails>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTaskWithDetails> = tasks.sortedWith(
        compareBy<HomeworkTaskWithDetails>(
            { statusPriority(effectiveStatus(it.task, nowMillis)) },
            { it.task.dueAt == null },
            { it.task.dueAt ?: Long.MAX_VALUE },
            { it.task.title }
        )
    )

    private fun statusPriority(status: TaskStatus): Int = when (status) {
        TaskStatus.TODO -> 0
        TaskStatus.SUBMITTED -> 1
        TaskStatus.GRADED -> 2
        TaskStatus.EXPIRED -> 3
    }
}

enum class HomeworkSyncScope {
    ALL,
    WORKS_ONLY,
    EXAMS_ONLY
}

/**
 * High-throughput Chaoxing sync engine preserving:
 * - Bounded concurrent per-course fetching ([Semaphore]) reusing HTTP keep-alive connections
 *   instead of serial course-by-course loops with artificial sleeps
 * - Independent homework (`workList`) and exam (`examList`) pipelines: failure in either NEVER affects the other
 * - Partial course failure isolation (failed courses keep their cached tasks intact)
 * - Exam deduplication & non-destructive historical record preservation (merges updates without wiping history)
 * - Diff-before-write batched Room persistence (skips redundant writes & UI emissions when nothing changed)
 * - Accurate [HomeworkStatusChange] detection and `status_history` tracking
 * - Budgeted concurrent due-time & score detail enrichment (`DUE_BUDGET = 24`, `SCORE_BUDGET = 24`) with TTLs
 * - STRICT preservation of cached questions, attachments, requirements, and resolved `answerUrl`
 *   so background syncs NEVER overwrite previously parsed card details with empty data.
 */
class HomeworkSyncEngine(
    private val source: ChaoxingSource,
    private val dao: HomeworkDao,
    private val courseDelayMs: Long = 0L,
    private val detailDelayMs: Long = 0L,
    private val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY
) {

    private sealed class CourseFetchOutcome {
        data class Success(val course: ChaoxingCourse, val tasks: List<HomeworkTask>) : CourseFetchOutcome()
        data class Failed(val course: ChaoxingCourse) : CourseFetchOutcome()
        data class AuthExpired(val message: String) : CourseFetchOutcome()
    }

    private sealed class DetailFetchOutcome {
        data class Success(val entity: HomeworkTaskEntity, val parsed: ParsedTaskDetails?) : DetailFetchOutcome()
        data class AuthExpired(val message: String) : DetailFetchOutcome()
        data object Failed : DetailFetchOutcome()
    }

    suspend fun sync(
        scope: HomeworkSyncScope = HomeworkSyncScope.ALL,
        onProgress: (String) -> Unit = {},
        nowProvider: () -> Long = { System.currentTimeMillis() }
    ): HomeworkSyncResult {
        val startWallMs = System.currentTimeMillis()
        val now = nowProvider()
        onProgress("正在获取学习通课程列表…")
        val courses = try {
            source.fetchCourses()
        } catch (e: ChaoxingAuthExpiredException) {
            return HomeworkSyncResult(
                courseCount = 0,
                taskCount = 0,
                workCount = 0,
                examCount = 0,
                authExpired = true,
                message = e.message ?: "学习通登录已过期",
                elapsedMs = (System.currentTimeMillis() - startWallMs).coerceAtLeast(0L)
            )
        }

        if (courses.isEmpty()) {
            return HomeworkSyncResult(
                courseCount = 0,
                taskCount = 0,
                workCount = 0,
                examCount = 0,
                message = "未找到学习通课程（请确认账号已选课）",
                elapsedMs = (System.currentTimeMillis() - startWallMs).coerceAtLeast(0L)
            )
        }

        val existingTasksList = dao.allTasks()
        val hadPreviewDemo = existingTasksList.any { it.isPreviewDemo != 0 }
        var hasDataChanged = false
        if (hadPreviewDemo) {
            dao.deletePreviewDemoTasks()
            hasDataChanged = true
        }

        // Only write courses table when course metadata actually changed
        val existingCoursesById = dao.allCourses().associateBy { it.id }
        val changedCourses = courses.mapNotNull { c ->
            val prev = existingCoursesById[c.id]
            val candidate = ChaoxingCourseEntity(
                id = c.id,
                name = c.name,
                clazzId = c.clazzId,
                teacher = c.teacher,
                subject = c.subject.code,
                updatedAt = now,
                cpi = c.cpi
            )
            if (prev == null ||
                prev.name != candidate.name ||
                prev.clazzId != candidate.clazzId ||
                prev.teacher != candidate.teacher ||
                prev.subject != candidate.subject ||
                prev.cpi != candidate.cpi
            ) {
                candidate
            } else {
                null
            }
        }
        if (changedCourses.isNotEmpty()) {
            dao.upsertCourses(changedCourses)
            hasDataChanged = true
        }

        val existingByKey = existingTasksList
            .filter { it.isPreviewDemo == 0 }
            .associateBy { it.key }
            .toMutableMap()
        val initialStatusByKey = existingByKey.mapValues { (_, entity) ->
            TaskBuckets.effectiveStatus(entity.toDomain(), now)
        }

        val failedWorkCourses = mutableListOf<String>()
        val failedExamCourses = mutableListOf<String>()
        val freshWorks = mutableListOf<HomeworkTaskEntity>()
        val freshExams = mutableListOf<HomeworkTaskEntity>()
        val changedTasksBatch = LinkedHashMap<String, HomeworkTaskEntity>()
        val statusChangesByKey = LinkedHashMap<String, HomeworkStatusChange>()
        val discoveredAttachments = mutableListOf<HomeworkAttachmentEntity>()
        var prunedAnyCourse = false

        suspend fun mergeTask(task: HomeworkTask): HomeworkTaskEntity {
            val prev = existingByKey[task.key]
            val effectiveStatus = TaskBuckets.effectiveStatus(task, now)
            if (prev != null) {
                val prevEffective = initialStatusByKey[task.key] ?: TaskStatus.fromWire(prev.status)
                if (prev.status != effectiveStatus.wire) {
                    dao.addHistory(
                        StatusHistoryEntity(
                            taskKey = task.key,
                            fromStatus = prev.status,
                            toStatus = effectiveStatus.wire,
                            at = now
                        )
                    )
                }
                if (prevEffective != effectiveStatus) {
                    statusChangesByKey[task.key] = HomeworkStatusChange(
                        taskKey = task.key,
                        fromStatus = prevEffective,
                        toStatus = effectiveStatus
                    )
                }
            }
            val merged = HomeworkTaskEntity(
                key = task.key,
                courseId = task.courseId,
                courseName = task.courseName.ifBlank { prev?.courseName.orEmpty() },
                clazzId = task.clazzId.ifBlank { prev?.clazzId.orEmpty() },
                subject = task.subject.code,
                type = task.type.wire,
                title = task.title.ifBlank { prev?.title.orEmpty() },
                status = effectiveStatus.wire,
                statusText = task.statusText.ifBlank { prev?.statusText.orEmpty() },
                dueAt = task.dueAt ?: prev?.dueAt,
                startAt = task.startAt ?: prev?.startAt,
                submittedAt = task.submittedAt ?: prev?.submittedAt,
                score = task.score?.takeIf { it.isNotBlank() } ?: prev?.score,
                url = task.url.ifBlank { prev?.url.orEmpty() },
                // Preserve already-resolved answer URL, work URL parameters, requirements, and question count!
                answerUrl = task.answerUrl.ifBlank { prev?.answerUrl.orEmpty() },
                detailFetchedAt = prev?.detailFetchedAt ?: 0L,
                requirementsSummary = prev?.requirementsSummary.orEmpty(),
                questionCount = prev?.questionCount ?: 0,
                firstSeenAt = prev?.firstSeenAt ?: now,
                updatedAt = if (prev != null && !hasMeaningfulTaskDiff(prev, task, effectiveStatus)) prev.updatedAt else now,
                isPreviewDemo = 0,
                cpi = task.cpi.ifBlank { prev?.cpi.orEmpty() },
                workId = task.workId.ifBlank { prev?.workId.orEmpty() },
                workAnswerId = task.workAnswerId.ifBlank { prev?.workAnswerId.orEmpty() },
                oldWorkId = task.oldWorkId.ifBlank { prev?.oldWorkId.orEmpty() },
                workEnc = task.workEnc.ifBlank { prev?.workEnc.orEmpty() }
            )
            if (prev == null || hasMeaningfulEntityDiff(prev, merged)) {
                changedTasksBatch[merged.key] = merged
                hasDataChanged = true
            }
            existingByKey[merged.key] = merged
            return merged
        }

        val syncWorks = scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.WORKS_ONLY
        val syncExams = scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.EXAMS_ONLY
        val concurrency = maxConcurrency.coerceIn(1, 8)
        val semaphore = Semaphore(concurrency)
        val authExpiredFlag = AtomicBoolean(false)

        val totalFetches = (if (syncWorks) courses.size else 0) + (if (syncExams) courses.size else 0)
        val completedFetches = AtomicInteger(0)

        onProgress(
            when (scope) {
                HomeworkSyncScope.WORKS_ONLY -> "正在并发同步 ${courses.size} 门课程作业…"
                HomeworkSyncScope.EXAMS_ONLY -> "正在并发同步 ${courses.size} 门课程考试…"
                HomeworkSyncScope.ALL -> "正在并发同步 ${courses.size} 门课程作业与考试…"
            }
        )

        // 1 & 2. Run independent homework and exam course fetches concurrently under bounded semaphore
        val (workOutcomes, examOutcomes) = coroutineScope {
            val workDeferred = if (syncWorks) {
                courses.mapIndexed { idx, course ->
                    async {
                        if (authExpiredFlag.get()) return@async CourseFetchOutcome.Failed(course)
                        semaphore.withPermit {
                            if (authExpiredFlag.get()) return@withPermit CourseFetchOutcome.Failed(course)
                            if (idx > 0 && courseDelayMs > 0L) delay(courseDelayMs)
                            val outcome = try {
                                CourseFetchOutcome.Success(course, source.fetchCourseWorks(course, now))
                            } catch (e: ChaoxingAuthExpiredException) {
                                authExpiredFlag.set(true)
                                CourseFetchOutcome.AuthExpired(e.message ?: "学习通登录已过期")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                CourseFetchOutcome.Failed(course)
                            }
                            val done = completedFetches.incrementAndGet()
                            onProgress("正在同步 (${done}/${totalFetches})：${course.name}")
                            outcome
                        }
                    }
                }
            } else {
                emptyList()
            }

            val examDeferred = if (syncExams) {
                courses.mapIndexed { idx, course ->
                    async {
                        if (authExpiredFlag.get()) return@async CourseFetchOutcome.Failed(course)
                        semaphore.withPermit {
                            if (authExpiredFlag.get()) return@withPermit CourseFetchOutcome.Failed(course)
                            if (idx > 0 && courseDelayMs > 0L) delay(courseDelayMs)
                            val outcome = try {
                                CourseFetchOutcome.Success(course, source.fetchCourseExams(course, now))
                            } catch (e: ChaoxingAuthExpiredException) {
                                authExpiredFlag.set(true)
                                CourseFetchOutcome.AuthExpired(e.message ?: "学习通登录已过期")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                CourseFetchOutcome.Failed(course)
                            }
                            val done = completedFetches.incrementAndGet()
                            onProgress("正在同步 (${done}/${totalFetches})：${course.name}")
                            outcome
                        }
                    }
                }
            } else {
                emptyList()
            }

            workDeferred.awaitAll() to examDeferred.awaitAll()
        }

        // Check auth expiry immediately before touching local DB
        val authFailure = (workOutcomes + examOutcomes)
            .filterIsInstance<CourseFetchOutcome.AuthExpired>()
            .firstOrNull()
        if (authFailure != null) {
            return HomeworkSyncResult(
                courseCount = courses.size,
                taskCount = 0,
                workCount = 0,
                examCount = 0,
                failedCourses = (failedWorkCourses + failedExamCourses).distinct(),
                failedWorkCourses = failedWorkCourses,
                failedExamCourses = failedExamCourses,
                authExpired = true,
                message = authFailure.message,
                elapsedMs = (System.currentTimeMillis() - startWallMs).coerceAtLeast(0L)
            )
        }

        // Process work outcomes cleanly (preserving stale-task pruning per course)
        val existingWorkKeysByCourse = existingTasksList
            .filter { it.isPreviewDemo == 0 && it.type == TaskType.WORK.wire }
            .groupBy({ it.courseId }, { it.key })

        for (outcome in workOutcomes) {
            when (outcome) {
                is CourseFetchOutcome.Failed -> failedWorkCourses.add(outcome.course.name)
                is CourseFetchOutcome.AuthExpired -> Unit
                is CourseFetchOutcome.Success -> {
                    val course = outcome.course
                    val mergedWorks = outcome.tasks
                        .filter { it.type == TaskType.WORK }
                        .distinctBy { it.key }
                        .map { mergeTask(it) }
                    val existingCourseWorkKeys = existingWorkKeysByCourse[course.id].orEmpty().toSet()
                    val keepKeys = mergedWorks.map { it.key }.toSet()
                    if (mergedWorks.isNotEmpty()) {
                        if (existingCourseWorkKeys.any { it !in keepKeys }) {
                            dao.deleteStaleTasksInCourse(course.id, keepKeys.toList())
                            prunedAnyCourse = true
                            hasDataChanged = true
                        }
                        freshWorks.addAll(mergedWorks)
                    } else if (existingCourseWorkKeys.isNotEmpty()) {
                        dao.deleteAllTasksInCourse(course.id)
                        prunedAnyCourse = true
                        hasDataChanged = true
                    }
                }
            }
        }

        // Process exam outcomes cleanly (never deleting historical exam records)
        for (outcome in examOutcomes) {
            when (outcome) {
                is CourseFetchOutcome.Failed -> failedExamCourses.add(outcome.course.name)
                is CourseFetchOutcome.AuthExpired -> Unit
                is CourseFetchOutcome.Success -> {
                    val mergedExams = outcome.tasks
                        .filter { it.type == TaskType.EXAM }
                        .distinctBy { it.key }
                        .map { mergeTask(it) }
                    if (mergedExams.isNotEmpty()) {
                        freshExams.addAll(mergedExams)
                    }
                }
            }
        }

        // Single batched write for all new/changed work & exam rows
        if (changedTasksBatch.isNotEmpty()) {
            dao.upsertTasks(changedTasksBatch.values.toList())
        }

        // 3. Budgeted concurrent detail pass for newly synced works & exams missing dueAt or score
        val freshAll = freshWorks + freshExams
        val needDue = freshAll
            .filter {
                it.status == TaskStatus.TODO.wire &&
                    it.dueAt == null &&
                    (now - it.detailFetchedAt) > DUE_RETRY_TTL_MS
            }
            .take(DUE_BUDGET)

        val needScore = freshAll
            .filter {
                (it.status == TaskStatus.GRADED.wire || it.status == TaskStatus.SUBMITTED.wire) &&
                    it.score == null &&
                    (now - it.detailFetchedAt) > SCORE_RETRY_TTL_MS
            }
            .take(SCORE_BUDGET)

        val detailQueue = (needDue + needScore).distinctBy { it.key }
        if (detailQueue.isNotEmpty()) {
            val completedDetails = AtomicInteger(0)
            val detailAuthExpired = AtomicBoolean(false)
            val detailOutcomes = coroutineScope {
                detailQueue.mapIndexed { idx, entity ->
                    async {
                        if (detailAuthExpired.get()) return@async DetailFetchOutcome.Failed
                        semaphore.withPermit {
                            if (detailAuthExpired.get()) return@withPermit DetailFetchOutcome.Failed
                            if (idx > 0 && detailDelayMs > 0L) delay(detailDelayMs)
                            val outcome = try {
                                val parsed = source.fetchTaskDetailMeta(entity.toDomain(), now)
                                DetailFetchOutcome.Success(entity, parsed)
                            } catch (e: ChaoxingAuthExpiredException) {
                                detailAuthExpired.set(true)
                                DetailFetchOutcome.AuthExpired(e.message ?: "学习通登录已过期")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                DetailFetchOutcome.Failed
                            }
                            val done = completedDetails.incrementAndGet()
                            onProgress("正在补充截止时间与成绩 (${done}/${detailQueue.size})…")
                            outcome
                        }
                    }
                }.awaitAll()
            }

            val detailAuth = detailOutcomes.filterIsInstance<DetailFetchOutcome.AuthExpired>().firstOrNull()
            if (detailAuth != null) {
                return HomeworkSyncResult(
                    courseCount = courses.size,
                    taskCount = freshAll.size,
                    workCount = freshWorks.size,
                    examCount = freshExams.size,
                    failedCourses = (failedWorkCourses + failedExamCourses).distinct(),
                    failedWorkCourses = failedWorkCourses,
                    failedExamCourses = failedExamCourses,
                    authExpired = true,
                    message = detailAuth.message,
                    statusChanges = statusChangesByKey.values.toList(),
                    hasDataChanged = hasDataChanged,
                    elapsedMs = (System.currentTimeMillis() - startWallMs).coerceAtLeast(0L)
                )
            }

            val updatedDetailEntities = mutableListOf<HomeworkTaskEntity>()
            for (outcome in detailOutcomes) {
                if (outcome !is DetailFetchOutcome.Success) continue
                val parsed = outcome.parsed ?: continue
                val entity = outcome.entity
                val updatedDue = parsed.dueAt ?: entity.dueAt
                val tempTask = entity.toDomain().copy(dueAt = updatedDue)
                val updatedStatus = TaskBuckets.effectiveStatus(tempTask, now)
                val wp = parsed.workParams
                val updated = entity.copy(
                    dueAt = updatedDue,
                    startAt = parsed.startAt ?: entity.startAt,
                    submittedAt = parsed.submittedAt ?: entity.submittedAt,
                    score = parsed.score ?: entity.score,
                    status = updatedStatus.wire,
                    answerUrl = parsed.resolvedAnswerUrl?.ifBlank { null } ?: entity.answerUrl,
                    requirementsSummary = parsed.requirementsSummary.ifBlank { entity.requirementsSummary },
                    questionCount = if (parsed.questions.isNotEmpty()) parsed.questions.size else entity.questionCount,
                    detailFetchedAt = now,
                    updatedAt = now,
                    cpi = wp?.cpi?.ifBlank { null } ?: entity.cpi,
                    workId = wp?.workId?.ifBlank { null } ?: entity.workId,
                    workAnswerId = wp?.workAnswerId?.ifBlank { null } ?: entity.workAnswerId,
                    oldWorkId = wp?.oldWorkId?.ifBlank { null } ?: entity.oldWorkId,
                    workEnc = wp?.enc?.ifBlank { null } ?: entity.workEnc
                )
                val initialStatus = initialStatusByKey[entity.key]
                if (initialStatus != null && initialStatus != updatedStatus) {
                    statusChangesByKey[entity.key] = HomeworkStatusChange(
                        taskKey = entity.key,
                        fromStatus = initialStatus,
                        toStatus = updatedStatus
                    )
                }
                updatedDetailEntities.add(updated)
                hasDataChanged = true
                if (parsed.questions.isNotEmpty()) {
                    dao.replaceQuestionsIfNonEmpty(entity.key, parsed.questions.map { it.toEntity() })
                }
                if (parsed.attachments.isNotEmpty()) {
                    discoveredAttachments.addAll(parsed.attachments.map { it.toEntity() })
                }
            }
            if (updatedDetailEntities.isNotEmpty()) {
                dao.upsertTasks(updatedDetailEntities)
            }
        }

        if (discoveredAttachments.isNotEmpty()) {
            dao.mergeAttachmentsIfNonEmpty(discoveredAttachments)
            hasDataChanged = true
        }
        if (prunedAnyCourse || hadPreviewDemo) {
            dao.pruneOrphanQuestions()
            dao.pruneOrphanAttachments()
        }

        val workError = when {
            failedWorkCourses.isEmpty() -> null
            failedWorkCourses.size == courses.size -> "作业列表拉取失败（${failedWorkCourses.size} 门课程失败，已保留本地缓存）"
            else -> "部分课程作业拉取失败（${failedWorkCourses.size}/${courses.size} 门，已保留缓存）"
        }
        val examError = when {
            failedExamCourses.isEmpty() -> null
            failedExamCourses.size == courses.size -> "考试列表拉取失败（${failedExamCourses.size} 门课程失败，已保留历史记录）"
            else -> "部分课程考试拉取失败（${failedExamCourses.size}/${courses.size} 门，已保留历史记录）"
        }

        val summary = when (scope) {
            HomeworkSyncScope.WORKS_ONLY -> workError
                ?: "已同步 ${courses.size} 门课程作业（${freshWorks.size} 项）"
            HomeworkSyncScope.EXAMS_ONLY -> examError
                ?: "已同步 ${courses.size} 门课程考试（${freshExams.size} 项）"
            HomeworkSyncScope.ALL -> when {
                failedWorkCourses.isEmpty() && failedExamCourses.isEmpty() ->
                    "已同步 ${courses.size} 门课程：${freshWorks.size} 项作业 · ${freshExams.size} 项考试"
                failedWorkCourses.isEmpty() ->
                    "作业已同步（${freshWorks.size} 项）；${examError}"
                failedExamCourses.isEmpty() ->
                    "考试已同步（${freshExams.size} 项）；${workError}"
                else ->
                    "部分课程同步失败（作业失败 ${failedWorkCourses.size} 门，考试失败 ${failedExamCourses.size} 门，已保留缓存）"
            }
        }

        return HomeworkSyncResult(
            courseCount = courses.size,
            taskCount = freshAll.size,
            workCount = freshWorks.size,
            examCount = freshExams.size,
            failedCourses = (failedWorkCourses + failedExamCourses).distinct(),
            failedWorkCourses = failedWorkCourses,
            failedExamCourses = failedExamCourses,
            workSyncError = workError,
            examSyncError = examError,
            authExpired = false,
            message = summary,
            statusChanges = statusChangesByKey.values.toList(),
            hasDataChanged = hasDataChanged,
            elapsedMs = (System.currentTimeMillis() - startWallMs).coerceAtLeast(0L)
        )
    }

    private fun hasMeaningfulTaskDiff(
        prev: HomeworkTaskEntity,
        incoming: HomeworkTask,
        effectiveStatus: TaskStatus
    ): Boolean {
        val nextCourseName = incoming.courseName.ifBlank { prev.courseName }
        val nextClazzId = incoming.clazzId.ifBlank { prev.clazzId }
        val nextTitle = incoming.title.ifBlank { prev.title }
        val nextStatusText = incoming.statusText.ifBlank { prev.statusText }
        val nextDueAt = incoming.dueAt ?: prev.dueAt
        val nextStartAt = incoming.startAt ?: prev.startAt
        val nextSubmittedAt = incoming.submittedAt ?: prev.submittedAt
        val nextScore = incoming.score?.takeIf { it.isNotBlank() } ?: prev.score
        val nextUrl = incoming.url.ifBlank { prev.url }
        val nextAnswerUrl = incoming.answerUrl.ifBlank { prev.answerUrl }
        val nextCpi = incoming.cpi.ifBlank { prev.cpi }
        val nextWorkId = incoming.workId.ifBlank { prev.workId }
        val nextWorkAnswerId = incoming.workAnswerId.ifBlank { prev.workAnswerId }
        val nextOldWorkId = incoming.oldWorkId.ifBlank { prev.oldWorkId }
        val nextWorkEnc = incoming.workEnc.ifBlank { prev.workEnc }
        return prev.courseId != incoming.courseId ||
            prev.courseName != nextCourseName ||
            prev.clazzId != nextClazzId ||
            prev.subject != incoming.subject.code ||
            prev.type != incoming.type.wire ||
            prev.title != nextTitle ||
            prev.status != effectiveStatus.wire ||
            prev.statusText != nextStatusText ||
            prev.dueAt != nextDueAt ||
            prev.startAt != nextStartAt ||
            prev.submittedAt != nextSubmittedAt ||
            prev.score != nextScore ||
            prev.url != nextUrl ||
            prev.answerUrl != nextAnswerUrl ||
            prev.cpi != nextCpi ||
            prev.workId != nextWorkId ||
            prev.workAnswerId != nextWorkAnswerId ||
            prev.oldWorkId != nextOldWorkId ||
            prev.workEnc != nextWorkEnc
    }

    private fun hasMeaningfulEntityDiff(
        prev: HomeworkTaskEntity,
        next: HomeworkTaskEntity
    ): Boolean =
        prev.courseId != next.courseId ||
            prev.courseName != next.courseName ||
            prev.clazzId != next.clazzId ||
            prev.subject != next.subject ||
            prev.type != next.type ||
            prev.title != next.title ||
            prev.status != next.status ||
            prev.statusText != next.statusText ||
            prev.dueAt != next.dueAt ||
            prev.startAt != next.startAt ||
            prev.submittedAt != next.submittedAt ||
            prev.score != next.score ||
            prev.url != next.url ||
            prev.answerUrl != next.answerUrl ||
            prev.cpi != next.cpi ||
            prev.workId != next.workId ||
            prev.workAnswerId != next.workAnswerId ||
            prev.oldWorkId != next.oldWorkId ||
            prev.workEnc != next.workEnc ||
            prev.isPreviewDemo != next.isPreviewDemo

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 5
        const val DUE_BUDGET = 24
        const val SCORE_BUDGET = 24
        const val DUE_RETRY_TTL_MS = 6L * 3600_000L
        const val SCORE_RETRY_TTL_MS = 30L * 60_000L
    }
}

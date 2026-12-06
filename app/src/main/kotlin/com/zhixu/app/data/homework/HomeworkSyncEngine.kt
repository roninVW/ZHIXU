/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import kotlinx.coroutines.delay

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
 * Full Chaoxing sync engine preserving:
 * - Independent homework (`workList`) and exam (`examList`) pipelines: failure in either NEVER affects the other
 * - Polite spacing between per-course requests
 * - Partial course failure isolation (failed courses keep their cached tasks intact)
 * - Exam deduplication & non-destructive historical record preservation (merges updates without wiping history)
 * - Status transition history tracking in `status_history`
 * - Due-time & score detail fetch budgets (`DUE_BUDGET = 24`, `SCORE_BUDGET = 24`) with TTLs
 * - STRICT preservation of cached questions, attachments, requirements, and resolved `answerUrl`
 *   so background syncs NEVER overwrite previously parsed card details with empty data.
 */
class HomeworkSyncEngine(
    private val source: ChaoxingSource,
    private val dao: HomeworkDao,
    private val courseDelayMs: Long = 250L,
    private val detailDelayMs: Long = 180L
) {

    suspend fun sync(
        scope: HomeworkSyncScope = HomeworkSyncScope.ALL,
        onProgress: (String) -> Unit = {},
        nowProvider: () -> Long = { System.currentTimeMillis() }
    ): HomeworkSyncResult {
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
                message = e.message ?: "学习通登录已过期"
            )
        }

        if (courses.isEmpty()) {
            return HomeworkSyncResult(
                courseCount = 0,
                taskCount = 0,
                workCount = 0,
                examCount = 0,
                message = "未找到学习通课程（请确认账号已选课）"
            )
        }

        // Real account synced -> clear any offline preview demo tasks
        dao.deletePreviewDemoTasks()

        dao.upsertCourses(
            courses.map { c ->
                ChaoxingCourseEntity(
                    id = c.id,
                    name = c.name,
                    clazzId = c.clazzId,
                    teacher = c.teacher,
                    subject = c.subject.code,
                    updatedAt = now,
                    cpi = c.cpi
                )
            }
        )

        val existingByKey = dao.allTasks().associateBy { it.key }.toMutableMap()
        val failedWorkCourses = mutableListOf<String>()
        val failedExamCourses = mutableListOf<String>()
        val freshWorks = mutableListOf<HomeworkTaskEntity>()
        val freshExams = mutableListOf<HomeworkTaskEntity>()
        val discoveredAttachments = mutableListOf<HomeworkAttachmentEntity>()

        suspend fun mergeTask(task: HomeworkTask): HomeworkTaskEntity {
            val prev = existingByKey[task.key]
            val effectiveStatus = TaskBuckets.effectiveStatus(task, now)
            if (prev != null && prev.status != effectiveStatus.wire) {
                dao.addHistory(
                    StatusHistoryEntity(
                        taskKey = task.key,
                        fromStatus = prev.status,
                        toStatus = effectiveStatus.wire,
                        at = now
                    )
                )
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
                updatedAt = now,
                isPreviewDemo = 0,
                cpi = task.cpi.ifBlank { prev?.cpi.orEmpty() },
                workId = task.workId.ifBlank { prev?.workId.orEmpty() },
                workAnswerId = task.workAnswerId.ifBlank { prev?.workAnswerId.orEmpty() },
                oldWorkId = task.oldWorkId.ifBlank { prev?.oldWorkId.orEmpty() },
                workEnc = task.workEnc.ifBlank { prev?.workEnc.orEmpty() }
            )
            existingByKey[merged.key] = merged
            return merged
        }

        // 1. Independent Homework pipeline (never aborted by exam failures)
        if (scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.WORKS_ONLY) {
            courses.forEachIndexed { idx, course ->
                onProgress("正在同步作业 (${idx + 1}/${courses.size})：${course.name}")
                if (idx > 0 && courseDelayMs > 0L) delay(courseDelayMs)

                val fetchedWorks = try {
                    source.fetchCourseWorks(course, now)
                } catch (e: ChaoxingAuthExpiredException) {
                    return HomeworkSyncResult(
                        courseCount = courses.size,
                        taskCount = freshWorks.size + freshExams.size,
                        workCount = freshWorks.size,
                        examCount = freshExams.size,
                        failedCourses = failedWorkCourses,
                        failedWorkCourses = failedWorkCourses,
                        failedExamCourses = failedExamCourses,
                        authExpired = true,
                        message = e.message ?: "学习通登录已过期"
                    )
                } catch (_: Exception) {
                    failedWorkCourses.add(course.name)
                    return@forEachIndexed
                }

                val mergedWorks = fetchedWorks
                    .filter { it.type == TaskType.WORK }
                    .distinctBy { it.key }
                    .map { mergeTask(it) }

                if (mergedWorks.isNotEmpty()) {
                    dao.upsertTasks(mergedWorks)
                    dao.deleteStaleTasksInCourse(course.id, mergedWorks.map { it.key })
                    freshWorks.addAll(mergedWorks)
                } else {
                    dao.deleteAllTasksInCourse(course.id)
                }
            }
        }

        // 2. Independent Exam pipeline (never aborted by homework failures; preserves historical exams)
        if (scope == HomeworkSyncScope.ALL || scope == HomeworkSyncScope.EXAMS_ONLY) {
            courses.forEachIndexed { idx, course ->
                onProgress("正在同步考试 (${idx + 1}/${courses.size})：${course.name}")
                if (idx > 0 && courseDelayMs > 0L) delay(courseDelayMs)

                val fetchedExams = try {
                    source.fetchCourseExams(course, now)
                } catch (e: ChaoxingAuthExpiredException) {
                    return HomeworkSyncResult(
                        courseCount = courses.size,
                        taskCount = freshWorks.size + freshExams.size,
                        workCount = freshWorks.size,
                        examCount = freshExams.size,
                        failedCourses = (failedWorkCourses + failedExamCourses).distinct(),
                        failedWorkCourses = failedWorkCourses,
                        failedExamCourses = failedExamCourses,
                        authExpired = true,
                        message = e.message ?: "学习通登录已过期"
                    )
                } catch (_: Exception) {
                    // Isolated exam failure: keep all cached exams untouched and continue remaining courses
                    failedExamCourses.add(course.name)
                    return@forEachIndexed
                }

                val mergedExams = fetchedExams
                    .filter { it.type == TaskType.EXAM }
                    .distinctBy { it.key }
                    .map { mergeTask(it) }

                // Upsert & deduplicate without ever deleting historical exam records
                if (mergedExams.isNotEmpty()) {
                    dao.upsertTasks(mergedExams)
                    freshExams.addAll(mergedExams)
                }
            }
        }

        // 3. Budgeted detail pass for both newly synced works and exams (errors isolated per item)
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
        detailQueue.forEachIndexed { idx, entity ->
            onProgress("正在补充截止时间与成绩 (${idx + 1}/${detailQueue.size})…")
            if (idx > 0 && detailDelayMs > 0L) delay(detailDelayMs)
            val parsed = try {
                source.fetchTaskDetailMeta(entity.toDomain(), now)
            } catch (e: ChaoxingAuthExpiredException) {
                return HomeworkSyncResult(
                    courseCount = courses.size,
                    taskCount = freshAll.size,
                    workCount = freshWorks.size,
                    examCount = freshExams.size,
                    failedCourses = (failedWorkCourses + failedExamCourses).distinct(),
                    failedWorkCourses = failedWorkCourses,
                    failedExamCourses = failedExamCourses,
                    authExpired = true,
                    message = e.message ?: "学习通登录已过期"
                )
            } catch (_: Exception) {
                null
            } ?: return@forEachIndexed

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
            dao.upsertTasks(listOf(updated))
            if (parsed.questions.isNotEmpty()) {
                dao.replaceQuestionsIfNonEmpty(entity.key, parsed.questions.map { it.toEntity() })
            }
            if (parsed.attachments.isNotEmpty()) {
                discoveredAttachments.addAll(parsed.attachments.map { it.toEntity() })
            }
        }

        if (discoveredAttachments.isNotEmpty()) {
            dao.mergeAttachmentsIfNonEmpty(discoveredAttachments)
        }
        dao.pruneOrphanQuestions()
        dao.pruneOrphanAttachments()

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
            message = summary
        )
    }

    companion object {
        const val DUE_BUDGET = 24
        const val SCORE_BUDGET = 24
        const val DUE_RETRY_TTL_MS = 6L * 3600_000L
        const val SCORE_RETRY_TTL_MS = 30L * 60_000L
    }
}

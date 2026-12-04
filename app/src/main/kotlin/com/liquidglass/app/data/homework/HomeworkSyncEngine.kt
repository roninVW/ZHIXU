/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.data.homework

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

/**
 * Full Chaoxing sync engine preserving:
 * - Polite 250ms spacing between per-course requests
 * - Partial course failure isolation (failed courses keep their cached tasks intact)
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
                authExpired = true,
                message = e.message ?: "学习通登录已过期"
            )
        }

        if (courses.isEmpty()) {
            return HomeworkSyncResult(
                courseCount = 0,
                taskCount = 0,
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
                    updatedAt = now
                )
            }
        )

        val existingByKey = dao.allTasks().associateBy { it.key }
        val failedCourses = mutableListOf<String>()
        val freshEntities = mutableListOf<HomeworkTaskEntity>()
        val discoveredAttachments = mutableListOf<HomeworkAttachmentEntity>()

        courses.forEachIndexed { idx, course ->
            onProgress("正在同步课程 (${idx + 1}/${courses.size})：${course.name}")
            if (idx > 0 && courseDelayMs > 0L) delay(courseDelayMs)

            val fetched = try {
                source.fetchCourseTasks(course, now)
            } catch (e: ChaoxingAuthExpiredException) {
                return HomeworkSyncResult(
                    courseCount = courses.size,
                    taskCount = freshEntities.size,
                    failedCourses = failedCourses,
                    authExpired = true,
                    message = e.message ?: "学习通登录已过期"
                )
            } catch (_: Exception) {
                // Keep cached tasks for failed courses untouched!
                failedCourses.add(course.name)
                return@forEachIndexed
            }

            val mergedForCourse = fetched
                .filter { it.type == TaskType.WORK }
                .map { task ->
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
                HomeworkTaskEntity(
                    key = task.key,
                    courseId = task.courseId,
                    courseName = task.courseName,
                    clazzId = task.clazzId,
                    subject = task.subject.code,
                    type = task.type.wire,
                    title = task.title,
                    status = effectiveStatus.wire,
                    statusText = task.statusText,
                    dueAt = task.dueAt ?: prev?.dueAt,
                    startAt = task.startAt ?: prev?.startAt,
                    submittedAt = task.submittedAt ?: prev?.submittedAt,
                    score = task.score ?: prev?.score,
                    url = task.url.ifBlank { prev?.url.orEmpty() },
                    // Preserve already-resolved answer URL, requirements, and question count!
                    answerUrl = prev?.answerUrl.orEmpty(),
                    detailFetchedAt = prev?.detailFetchedAt ?: 0L,
                    requirementsSummary = prev?.requirementsSummary.orEmpty(),
                    questionCount = prev?.questionCount ?: 0,
                    firstSeenAt = prev?.firstSeenAt ?: now,
                    updatedAt = now,
                    isPreviewDemo = 0
                )
            }

            if (mergedForCourse.isNotEmpty()) {
                dao.upsertTasks(mergedForCourse)
                dao.deleteStaleTasksInCourse(course.id, mergedForCourse.map { it.key })
                freshEntities.addAll(mergedForCourse)
            } else {
                dao.deleteAllTasksInCourse(course.id)
            }
        }

        // Budgeted detail pass (works ONLY — exam endpoints are never requested):
        // fill missing dueAt (up to 24, 6h TTL) and missing scores (up to 24, 30m TTL)
        val needDue = freshEntities
            .filter {
                it.type == TaskType.WORK.wire &&
                    it.status == TaskStatus.TODO.wire &&
                    it.dueAt == null &&
                    (now - it.detailFetchedAt) > DUE_RETRY_TTL_MS
            }
            .take(DUE_BUDGET)

        val needScore = freshEntities
            .filter {
                it.type == TaskType.WORK.wire &&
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
                    taskCount = freshEntities.size,
                    failedCourses = failedCourses,
                    authExpired = true,
                    message = e.message ?: "学习通登录已过期"
                )
            } catch (_: Exception) {
                null
            } ?: return@forEachIndexed

            val updatedDue = parsed.dueAt ?: entity.dueAt
            val tempTask = entity.toDomain().copy(dueAt = updatedDue)
            val updatedStatus = TaskBuckets.effectiveStatus(tempTask, now)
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
                updatedAt = now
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

        val summary = if (failedCourses.isEmpty()) {
            "已同步 ${courses.size} 门课程，共 ${freshEntities.size} 项任务"
        } else {
            "已同步 ${courses.size - failedCourses.size}/${courses.size} 门课程（${failedCourses.size} 门拉取失败已保留缓存）"
        }

        return HomeworkSyncResult(
            courseCount = courses.size,
            taskCount = freshEntities.size,
            failedCourses = failedCourses,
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

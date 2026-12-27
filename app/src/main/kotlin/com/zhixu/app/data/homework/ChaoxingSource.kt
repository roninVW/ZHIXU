/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import com.zhixu.app.data.schedule.CourseSubjectClassifier
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

sealed class ResolveOpenUrlOutcome {
    data class Ready(
        val url: String,
        val resolvedParams: ChaoxingWorkUrlParams? = null,
        val refreshedEntryUrl: String? = null
    ) : ResolveOpenUrlOutcome()

    data class Incomplete(
        val missingFields: List<String>,
        val message: String
    ) : ResolveOpenUrlOutcome()

    data class AuthRequired(val message: String) : ResolveOpenUrlOutcome()
}

/**
 * High-level Chaoxing (学习通) data source wrapping:
 * - Course list JSON API (`/mycourse/backclazzdata?view=json&getTchClazzType=1&mcode=`)
 * - Work list H5 (`/phone/moocAnalysis/workList?courseId=...&classId=...`)
 * - Exam list H5 (`/phone/moocAnalysis/examList?courseId=...&classId=...`)
 * - Task detail metadata + attachment harvesting
 * - Full on-demand question & attachment fetching with automatic answer-page & nested-iframe resolution
 */
class ChaoxingSource(
    private val http: ChaoxingHttp,
    private val apiBaseUrl: String = ChaoxingParsers.MOOC_API_BASE
) {
    private val resolvedUrlCache = ConcurrentHashMap<String, String>()

    private fun coursesEndpoint(): String =
        "${apiBaseUrl.trimEnd('/')}/mycourse/backclazzdata?view=json&getTchClazzType=1&mcode="

    private fun workListEndpoint(courseId: String, classId: String): String =
        "${apiBaseUrl.trimEnd('/')}/phone/moocAnalysis/workList?courseId=$courseId&classId=$classId"

    private fun examListEndpoint(courseId: String, classId: String): String =
        "${apiBaseUrl.trimEnd('/')}/phone/moocAnalysis/examList?courseId=$courseId&classId=$classId"

    /**
     * Fetches the authenticated student's Chaoxing course list.
     * Throws [ChaoxingAuthExpiredException] if redirected to passport login or `result != 1`.
     */
    suspend fun fetchCourses(): List<ChaoxingCourse> {
        val resp = http.get(coursesEndpoint(), referer = "${apiBaseUrl.trimEnd('/')}/")
        if (isLoginRedirect(resp)) {
            throw ChaoxingAuthExpiredException("学习通会话已过期，请重新登录")
        }
        val body = resp.body.trim()
        if (!body.startsWith("{")) {
            if (looksLikeLoginHtml(body)) {
                throw ChaoxingAuthExpiredException("学习通会话已过期，请重新登录")
            }
            throw IllegalStateException("课程列表接口返回格式异常（HTTP ${resp.code}）")
        }
        val root = JSONObject(body)
        if (root.optInt("result", 1) == 0 && root.optString("msg").contains("登录")) {
            throw ChaoxingAuthExpiredException("学习通会话已过期，请重新登录")
        }
        val channels = root.optJSONArray("channelList") ?: return emptyList()
        val courses = LinkedHashMap<String, ChaoxingCourse>()
        for (i in 0 until channels.length()) {
            val ch = channels.optJSONObject(i) ?: continue
            val content = ch.optJSONObject("content") ?: continue
            // Skip teaching-only or archived non-student rows where course data is absent
            val cpi = ch.optString("cpi", "").trim()
            val clazzId = content.optString("id").ifEmpty { content.optString("clazzid") }
                .ifEmpty { ch.optString("key") }
            val courseObj = content.optJSONObject("course") ?: continue
            val dataArr = courseObj.optJSONArray("data") ?: continue
            if (dataArr.length() == 0) continue
            val c = dataArr.optJSONObject(0) ?: continue
            val courseId = c.optString("id").trim()
            val name = c.optString("name").trim()
            if (courseId.isEmpty() || name.isEmpty() || clazzId.isEmpty()) continue
            val teacher = c.optString("teacherfactor").trim()
            val remoteHint = CourseSubjectClassifier.extractRemoteSubjectHint(c, excludeSameAsTitle = name)
            val resolvedSubject = remoteHint
                ?.let { CourseSubjectClassifier.classifyTextToSubject(it) }
                ?.takeIf { it != Subject.OTHER }
                ?: SubjectClassifier.classify(name)
            val dedupKey = "$courseId|$clazzId"
            if (!courses.containsKey(dedupKey)) {
                courses[dedupKey] = ChaoxingCourse(
                    id = courseId,
                    name = name,
                    clazzId = clazzId,
                    teacher = teacher,
                    subject = resolvedSubject,
                    cpi = cpi
                )
            }
        }
        return courses.values.toList()
    }

    /**
     * Fetches homework tasks (`workList`) for a single course independently of exams.
     */
    suspend fun fetchCourseWorks(
        course: ChaoxingCourse,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTask> {
        val workResp = http.get(workListEndpoint(course.id, course.clazzId))
        if (isLoginRedirect(workResp)) throw ChaoxingAuthExpiredException()
        if (workResp.code >= 400) {
            throw java.io.IOException("拉取作业列表失败（HTTP ${workResp.code}）")
        }
        return ChaoxingParsers.workList(workResp.body, course, apiBaseUrl, nowMillis)
            .distinctBy { it.key }
    }

    /**
     * Fetches exam tasks (`examList`) for a single course independently of homework.
     */
    suspend fun fetchCourseExams(
        course: ChaoxingCourse,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTask> {
        val examResp = http.get(examListEndpoint(course.id, course.clazzId))
        if (isLoginRedirect(examResp)) throw ChaoxingAuthExpiredException()
        if (examResp.code >= 400) {
            throw java.io.IOException("拉取考试列表失败（HTTP ${examResp.code}）")
        }
        return ChaoxingParsers.examList(examResp.body, course, apiBaseUrl, nowMillis)
            .distinctBy { it.key }
    }

    /**
     * Convenience wrapper fetching homework tasks for a single course.
     */
    suspend fun fetchCourseTasks(
        course: ChaoxingCourse,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTask> = fetchCourseWorks(course, nowMillis)

    /**
     * Lightweight detail metadata + attachment pass used during background sync budget (works & exams).
     */
    suspend fun fetchTaskDetailMeta(
        task: HomeworkTask,
        nowMillis: Long = System.currentTimeMillis()
    ): ParsedTaskDetails? {
        if (task.url.isBlank()) return null
        val apiUrl = ChaoxingParsers.toApiHost(task.url)
        val resp = http.get(apiUrl)
        if (isLoginRedirect(resp)) throw ChaoxingAuthExpiredException()
        if (resp.code >= 400 || resp.body.isBlank()) return null
        val parsed = ChaoxingDetailParser.parse(task.key, resp.body, resp.finalUrl, nowMillis)
        val htmlParams = ChaoxingParsers.extractWorkParamsFromHtml(resp.body, resp.finalUrl)
            .mergeWith(paramsFromTask(task))
        val canonicalWorkUrl = if (task.type == TaskType.WORK) {
            ChaoxingParsers.buildDoHomeWorkUrl(htmlParams)
        } else {
            null
        }
        val effectiveAnswerUrl = canonicalWorkUrl ?: parsed.resolvedAnswerUrl
        effectiveAnswerUrl?.let { resolvedUrlCache[task.key] = it }
        return parsed.copy(
            resolvedAnswerUrl = effectiveAnswerUrl,
            workParams = htmlParams
        )
    }

    /**
     * Full on-demand detail fetch triggered when the user expands a [HomeworkTask] (work or exam) card.
     * Re-fetches a fresh entry URL from `workList`/`examList` when the stored URL is stale, invalid,
     * or returns no real questions.
     */
    suspend fun fetchTaskFullDetails(
        task: HomeworkTask,
        nowMillis: Long = System.currentTimeMillis()
    ): ParsedTaskDetails {
        val freshTask = fetchFreshListEntryForTask(task, nowMillis) ?: task
        val startUrl = freshTask.url.ifBlank { task.answerUrl }.ifBlank { resolvedUrlCache[task.key].orEmpty() }
        require(startUrl.isNotBlank()) { "该任务缺少学习通页面链接" }

        var firstResp = http.get(ChaoxingParsers.toApiHost(startUrl))
        if (isLoginRedirect(firstResp)) throw ChaoxingAuthExpiredException()
        if ((firstResp.code >= 400 || firstResp.body.isBlank() || looksLikeInvalidTaskPage(firstResp.body)) &&
            task.answerUrl.isNotBlank() && task.answerUrl != startUrl
        ) {
            val fallbackResp = http.get(ChaoxingParsers.toApiHost(task.answerUrl))
            if (isLoginRedirect(fallbackResp)) throw ChaoxingAuthExpiredException()
            if (fallbackResp.code in 200..299 && fallbackResp.body.isNotBlank()) {
                firstResp = fallbackResp
            }
        }
        if (firstResp.code >= 400) {
            throw IllegalStateException("请求学习通页面失败（HTTP ${firstResp.code}）")
        }
        if (firstResp.body.isBlank()) {
            throw IllegalStateException("学习通页面返回内容为空，请重试")
        }

        val firstParsed = ChaoxingDetailParser.parse(task.key, firstResp.body, firstResp.finalUrl, nowMillis)
        var mergedWorkParams = ChaoxingParsers.extractWorkParamsFromHtml(firstResp.body, firstResp.finalUrl)
            .mergeWith(paramsFromTask(freshTask))
        var bestAnswerUrl = (if (task.type == TaskType.WORK) ChaoxingParsers.buildDoHomeWorkUrl(mergedWorkParams) else null)
            ?: firstParsed.resolvedAnswerUrl?.takeIf {
                ChaoxingParsers.isValidChaoxingTaskUrl(it, task.type, task.courseId, mergedWorkParams.workId)
            }
            ?: firstResp.finalUrl.takeIf {
                ChaoxingParsers.isValidChaoxingTaskUrl(it, task.type, task.courseId, mergedWorkParams.workId)
            }
            ?: task.answerUrl.takeIf { it.isNotBlank() }
        var requirements = firstParsed.requirementsSummary
        var dueAt = firstParsed.dueAt
        var startAt = firstParsed.startAt
        var submittedAt = firstParsed.submittedAt
        var score = firstParsed.score

        val allQuestions = LinkedHashMap<String, HomeworkQuestion>()
        firstParsed.questions.forEach { allQuestions["${it.orderIndex}|${it.stem.take(40)}"] = it }

        val allAttachments = LinkedHashMap<String, HomeworkAttachment>()
        firstParsed.attachments.forEach { allAttachments[it.id] = it }

        val iframeQueue = LinkedHashSet<String>()
        iframeQueue.addAll(firstParsed.iframeUrls)

        // Step 2: If entry page had an answer URL distinct from the first page, fetch it
        val answerCandidate = firstParsed.resolvedAnswerUrl
        if (!answerCandidate.isNullOrBlank() &&
            answerCandidate != firstResp.finalUrl &&
            (allQuestions.isEmpty() || !ChaoxingParsers.isAnswerUrl(firstResp.finalUrl))
        ) {
            val ansResp = http.get(ChaoxingParsers.toApiHost(answerCandidate), referer = firstResp.finalUrl)
            if (isLoginRedirect(ansResp)) throw ChaoxingAuthExpiredException()
            if (ansResp.code in 200..299 && ansResp.body.isNotBlank()) {
                mergedWorkParams = ChaoxingParsers.extractWorkParamsFromHtml(ansResp.body, ansResp.finalUrl)
                    .mergeWith(mergedWorkParams)
                val nextBest = (if (task.type == TaskType.WORK) ChaoxingParsers.buildDoHomeWorkUrl(mergedWorkParams) else null)
                    ?: ansResp.finalUrl
                bestAnswerUrl = nextBest
                resolvedUrlCache[task.key] = nextBest
                val ansParsed = ChaoxingDetailParser.parse(task.key, ansResp.body, ansResp.finalUrl, nowMillis)
                if (requirements.isBlank()) requirements = ansParsed.requirementsSummary
                if (dueAt == null) dueAt = ansParsed.dueAt
                if (startAt == null) startAt = ansParsed.startAt
                if (submittedAt == null) submittedAt = ansParsed.submittedAt
                if (score == null) score = ansParsed.score
                if (ansParsed.questions.isNotEmpty()) {
                    allQuestions.clear()
                    ansParsed.questions.forEach { allQuestions["${it.orderIndex}|${it.stem.take(40)}"] = it }
                }
                ansParsed.attachments.forEach { allAttachments.putIfAbsent(it.id, it) }
                iframeQueue.addAll(ansParsed.iframeUrls)
            }
        }

        // Step 3: Follow inner question iframes when outer page is an iframe container
        if (allQuestions.isEmpty() && iframeQueue.isNotEmpty()) {
            for (iframeUrl in iframeQueue.take(2)) {
                val frameResp = runCatching {
                    http.get(ChaoxingParsers.toApiHost(iframeUrl), referer = bestAnswerUrl ?: firstResp.finalUrl)
                }.getOrNull() ?: continue
                if (isLoginRedirect(frameResp)) throw ChaoxingAuthExpiredException()
                if (frameResp.code !in 200..299 || frameResp.body.isBlank()) continue
                val frameParsed = ChaoxingDetailParser.parse(task.key, frameResp.body, frameResp.finalUrl, nowMillis)
                if (requirements.isBlank()) requirements = frameParsed.requirementsSummary
                if (dueAt == null) dueAt = frameParsed.dueAt
                if (score == null) score = frameParsed.score
                frameParsed.questions.forEach { q ->
                    allQuestions.putIfAbsent("${q.orderIndex}|${q.stem.take(40)}", q)
                }
                frameParsed.attachments.forEach { allAttachments.putIfAbsent(it.id, it) }
                if (allQuestions.isNotEmpty()) break
            }
        }

        val orderedQuestions = allQuestions.values.mapIndexed { i, q -> q.copy(orderIndex = i + 1) }

        return ParsedTaskDetails(
            requirementsSummary = requirements,
            questions = orderedQuestions,
            attachments = allAttachments.values.toList(),
            iframeUrls = iframeQueue.toList(),
            resolvedAnswerUrl = bestAnswerUrl,
            workParams = mergedWorkParams,
            dueAt = dueAt,
            startAt = startAt,
            submittedAt = submittedAt,
            score = score
        )
    }

    private fun paramsFromTask(task: HomeworkTask): ChaoxingWorkUrlParams {
        val fromAnswer = ChaoxingParsers.extractWorkParamsFromUrl(task.answerUrl)
        val fromUrl = ChaoxingParsers.extractWorkParamsFromUrl(task.url)
        val fromFields = ChaoxingWorkUrlParams(
            courseId = task.courseId,
            workId = task.workId,
            cpi = task.cpi,
            workAnswerId = task.workAnswerId,
            classId = task.clazzId,
            oldWorkId = task.oldWorkId,
            enc = task.workEnc
        )
        return fromFields.mergeWith(fromAnswer).mergeWith(fromUrl)
    }

    /**
     * Re-fetches the course's mobile H5 `workList` / `examList` (following `xuexitong-tool`) using
     * the task's authentic `courseId` & `clazzId`, and locates ONLY the matching task entry so stale
     * database URLs and expired `enc` tokens are freshly replaced without ever borrowing another task.
     */
    private suspend fun fetchFreshListEntryForTask(
        task: HomeworkTask,
        nowMillis: Long = System.currentTimeMillis()
    ): HomeworkTask? {
        if (task.courseId.isBlank() || task.clazzId.isBlank()) return null
        val course = ChaoxingCourse(
            id = task.courseId,
            name = task.courseName,
            clazzId = task.clazzId,
            subject = task.subject,
            cpi = task.cpi
        )
        val endpoint = if (task.type == TaskType.EXAM) {
            examListEndpoint(course.id, course.clazzId)
        } else {
            workListEndpoint(course.id, course.clazzId)
        }
        val resp = runCatching { http.get(endpoint, referer = "${apiBaseUrl.trimEnd('/')}/") }.getOrNull()
            ?: return null
        if (isLoginRedirect(resp)) throw ChaoxingAuthExpiredException("学习通登录已过期，请重新登录")
        if (resp.code !in 200..299 || resp.body.isBlank()) return null

        val list = if (task.type == TaskType.EXAM) {
            ChaoxingParsers.examList(resp.body, course, apiBaseUrl, nowMillis)
        } else {
            ChaoxingParsers.workList(resp.body, course, apiBaseUrl, nowMillis)
        }
        if (list.isEmpty()) return null

        val expectedWorkId = task.workId.ifBlank { ChaoxingParsers.idOf(task.url).orEmpty() }
            .ifBlank { ChaoxingParsers.idOf(task.answerUrl).orEmpty() }
        val normTitle = task.title.trim().replace(Regex("""\s+"""), " ").lowercase()

        // Strict single-task match: key -> workId -> exact normalized title inside same course
        return list.firstOrNull { it.key == task.key }
            ?: expectedWorkId.takeIf { it.isNotEmpty() }?.let { wid ->
                list.firstOrNull { cand ->
                    cand.workId == wid || ChaoxingParsers.idOf(cand.url) == wid
                }
            }
            ?: normTitle.takeIf { it.isNotEmpty() }?.let { t ->
                list.firstOrNull { cand ->
                    cand.title.trim().replace(Regex("""\s+"""), " ").lowercase() == t
                }
            }
    }

    /**
     * Resolves and validates a FRESH, live WebView URL for [task] following `xuexitong-tool`:
     * 1. Re-fetches the course's mobile H5 `workList`/`examList` using `courseId` & `clazzId` to
     *    obtain a fresh entry URL and fresh `enc`/`workAnswerId` (never blindly trusting stale DB URLs).
     * 2. Fetches the fresh entry page via OkHttp (following redirects) and parses the real answer/detail
     *    URL + fresh parameters from the live HTML & final redirect URL.
     * 3. Validates Host, Path, and task identifiers (`courseId`/`workId`) before returning `Ready`.
     * 4. Never uses another homework's URL or params as fallback; returns clear diagnostic on failure.
     */
    suspend fun resolveOpenUrlResult(task: HomeworkTask): ResolveOpenUrlOutcome {
        val expectedWorkId = task.workId.ifBlank { ChaoxingParsers.idOf(task.url).orEmpty() }
            .ifBlank { ChaoxingParsers.idOf(task.answerUrl).orEmpty() }

        // Step 1: Try refreshing the live list entry from `workList` / `examList` first
        val freshEntry = try {
            fetchFreshListEntryForTask(task)
        } catch (auth: ChaoxingAuthExpiredException) {
            return ResolveOpenUrlOutcome.AuthRequired(auth.message ?: "学习通登录已过期，请重新登录后再打开")
        }

        val freshEntryUrl = freshEntry?.url?.takeIf { it.isNotBlank() }

        if (task.type == TaskType.EXAM) {
            val probeList = listOfNotNull(
                freshEntryUrl,
                task.url.takeIf { it.isNotBlank() },
                task.answerUrl.takeIf { it.isNotBlank() }
            ).distinct()
            if (probeList.isEmpty()) {
                return ResolveOpenUrlOutcome.Incomplete(listOf("url"), "考试链接信息不完整，请同步列表后重试")
            }
            var lastHttpError: String? = null
            for (candidate in probeList) {
                val resp = runCatching { http.get(ChaoxingParsers.toApiHost(candidate)) }.getOrNull() ?: continue
                if (isLoginRedirect(resp)) {
                    return ResolveOpenUrlOutcome.AuthRequired("学习通登录已过期，请重新登录后再打开")
                }
                if (resp.code >= 400 || resp.body.isBlank()) {
                    lastHttpError = "获取考试入口失败（HTTP ${resp.code}）"
                    continue
                }
                val extracted = ChaoxingParsers.extractAnswerUrl(resp.body, apiBaseUrl)
                val target = extracted?.takeIf {
                    ChaoxingParsers.isValidChaoxingTaskUrl(it, TaskType.EXAM, task.courseId)
                } ?: resp.finalUrl.takeIf {
                    ChaoxingParsers.isValidChaoxingTaskUrl(it, TaskType.EXAM, task.courseId)
                } ?: continue
                val webUrl = ChaoxingParsers.toWebHost(target)
                resolvedUrlCache[task.key] = webUrl
                return ResolveOpenUrlOutcome.Ready(webUrl, refreshedEntryUrl = freshEntryUrl)
            }
            return ResolveOpenUrlOutcome.Incomplete(
                missingFields = listOf("url"),
                message = lastHttpError ?: "未能重新获取有效的考试页面链接，请重试"
            )
        }

        // TaskType.WORK: build prioritized fresh entry probes (fresh list entry FIRST, never blind stale cache)
        val freshListParams = freshEntry?.let { paramsFromTask(it) } ?: ChaoxingWorkUrlParams()
        val baseIdsOnly = ChaoxingWorkUrlParams(
            courseId = task.courseId,
            workId = expectedWorkId,
            cpi = task.cpi,
            classId = task.clazzId
        )
        var params = freshListParams.mergeWith(baseIdsOnly)

        val probeCandidates = listOfNotNull(
            freshEntryUrl,
            freshEntry?.answerUrl?.takeIf { it.isNotBlank() },
            task.url.takeIf { it.isNotBlank() },
            task.answerUrl.takeIf { it.isNotBlank() }
        ).distinct()

        var lastFailureReason: String? = null

        for (candidate in probeCandidates) {
            val resp = runCatching { http.get(ChaoxingParsers.toApiHost(candidate)) }.getOrNull()
            if (resp == null) {
                lastFailureReason = "网络请求失败，无法连接学习通获取作业入口"
                continue
            }
            if (isLoginRedirect(resp)) {
                return ResolveOpenUrlOutcome.AuthRequired("学习通登录已过期，请重新登录后再打开作业")
            }
            if (resp.code >= 400) {
                lastFailureReason = "学习通作业入口返回异常（HTTP ${resp.code}）"
                continue
            }
            if (resp.body.isBlank()) {
                lastFailureReason = "学习通作业入口返回空白页面，请重试"
                continue
            }
            if (looksLikeInvalidTaskPage(resp.body)) {
                lastFailureReason = "原作业链接已失效或参数过期"
                continue
            }

            val fromPage = ChaoxingParsers.extractWorkParamsFromHtml(resp.body, resp.finalUrl)
            params = fromPage.mergeWith(params)

            // 1. Canonical fresh `doHomeWork` URL when all verified fresh params are present
            ChaoxingParsers.buildDoHomeWorkUrl(params)?.let { readyUrl ->
                if (ChaoxingParsers.isValidChaoxingTaskUrl(readyUrl, TaskType.WORK, task.courseId, expectedWorkId)) {
                    resolvedUrlCache[task.key] = readyUrl
                    return ResolveOpenUrlOutcome.Ready(
                        url = readyUrl,
                        resolvedParams = params,
                        refreshedEntryUrl = freshEntryUrl ?: candidate
                    )
                }
            }

            // 2. Follow ONE discovered embedded answer/detail link from the fresh entry HTML
            val nextAnswer = ChaoxingParsers.extractAnswerUrl(resp.body, apiBaseUrl)
            if (!nextAnswer.isNullOrBlank() && nextAnswer != resp.finalUrl) {
                val resp2 = runCatching {
                    http.get(ChaoxingParsers.toApiHost(nextAnswer), referer = resp.finalUrl)
                }.getOrNull()
                if (resp2 != null) {
                    if (isLoginRedirect(resp2)) {
                        return ResolveOpenUrlOutcome.AuthRequired("学习通登录已过期，请重新登录后再打开作业")
                    }
                    if (resp2.code in 200..299 && resp2.body.isNotBlank() && !looksLikeInvalidTaskPage(resp2.body)) {
                        params = ChaoxingParsers.extractWorkParamsFromHtml(resp2.body, resp2.finalUrl)
                            .mergeWith(params)
                        ChaoxingParsers.buildDoHomeWorkUrl(params)?.let { readyUrl ->
                            if (ChaoxingParsers.isValidChaoxingTaskUrl(readyUrl, TaskType.WORK, task.courseId, expectedWorkId)) {
                                resolvedUrlCache[task.key] = readyUrl
                                return ResolveOpenUrlOutcome.Ready(
                                    url = readyUrl,
                                    resolvedParams = params,
                                    refreshedEntryUrl = freshEntryUrl ?: candidate
                                )
                            }
                        }
                        // Valid server-returned view/graded homework URL (e.g. mooc2/work/view, selectWorkQuestion)
                        val verifiedFinal = resp2.finalUrl.takeIf {
                            ChaoxingParsers.isValidChaoxingTaskUrl(it, TaskType.WORK, task.courseId, expectedWorkId)
                        } ?: nextAnswer.takeIf {
                            ChaoxingParsers.isValidChaoxingTaskUrl(it, TaskType.WORK, task.courseId, expectedWorkId)
                        }
                        if (verifiedFinal != null && hasRealHomeworkContent(resp2.body)) {
                            val webUrl = ChaoxingParsers.toWebHost(verifiedFinal)
                            resolvedUrlCache[task.key] = webUrl
                            return ResolveOpenUrlOutcome.Ready(
                                url = webUrl,
                                resolvedParams = params,
                                refreshedEntryUrl = freshEntryUrl ?: candidate
                            )
                        }
                    }
                }
            }

            // 3. Final redirected URL of the fresh entry itself is already a verified, real homework page
            if (ChaoxingParsers.isValidChaoxingTaskUrl(resp.finalUrl, TaskType.WORK, task.courseId, expectedWorkId) &&
                hasRealHomeworkContent(resp.body)
            ) {
                val webUrl = ChaoxingParsers.toWebHost(resp.finalUrl)
                resolvedUrlCache[task.key] = webUrl
                return ResolveOpenUrlOutcome.Ready(
                    url = webUrl,
                    resolvedParams = params,
                    refreshedEntryUrl = freshEntryUrl ?: candidate
                )
            }
        }

        // Fallback ONLY if local stored params were already complete AND network probes were all skipped/offline
        val storedParams = paramsFromTask(task)
        if (probeCandidates.isEmpty()) {
            ChaoxingParsers.buildDoHomeWorkUrl(storedParams)?.let { readyUrl ->
                resolvedUrlCache[task.key] = readyUrl
                return ResolveOpenUrlOutcome.Ready(readyUrl, storedParams)
            }
        }

        val missing = params.missingRequiredFields()
        val reason = when {
            !lastFailureReason.isNullOrBlank() && missing.isNotEmpty() ->
                "$lastFailureReason（缺少 ${missing.joinToString("、")}），请重试或先同步作业列表"
            !lastFailureReason.isNullOrBlank() ->
                "$lastFailureReason，请点击重试重新获取有效链接"
            else ->
                "作业链接信息不完整（缺少 ${missing.joinToString("、")}），请重新获取或同步作业列表后重试"
        }
        return ResolveOpenUrlOutcome.Incomplete(
            missingFields = missing,
            message = reason
        )
    }

    private fun looksLikeInvalidTaskPage(body: String): Boolean {
        if (body.length > 40_000) return false
        return body.contains("参数错误") ||
            body.contains("参数异常") ||
            body.contains("无权查看该作业") ||
            body.contains("作业不存在") ||
            body.contains("链接已失效") ||
            body.contains("非法请求")
    }

    private fun hasRealHomeworkContent(body: String): Boolean {
        return body.contains("form1", ignoreCase = true) ||
            body.contains("TiMu") ||
            body.contains("singleQuesId") ||
            body.contains("Zy_TItle") ||
            body.contains("questionLi") ||
            body.contains("mark_item") ||
            body.contains("doHomeWork", ignoreCase = true) ||
            body.contains("selectWorkQuestion", ignoreCase = true)
    }

    /**
     * Resolves the best web URL to open in [ChaoxingWebActivity] (switches to `mooc1.chaoxing.com`).
     */
    suspend fun resolveOpenUrl(task: HomeworkTask): String {
        return when (val outcome = resolveOpenUrlResult(task)) {
            is ResolveOpenUrlOutcome.Ready -> outcome.url
            else -> ""
        }
    }

    private fun isLoginRedirect(resp: ChaoxingHttpResponse): Boolean {
        val url = resp.finalUrl.lowercase()
        if (url.contains("passport2.chaoxing.com/login") || url.contains("/login?")) return true
        return looksLikeLoginHtml(resp.body)
    }

    private fun looksLikeLoginHtml(body: String): Boolean {
        if (body.length > 60_000) return false
        return body.contains("passport2.chaoxing.com/login", ignoreCase = true) &&
            (body.contains("手机号/超星号") || body.contains("登录学习通") || body.contains("pwdLogin"))
    }
}

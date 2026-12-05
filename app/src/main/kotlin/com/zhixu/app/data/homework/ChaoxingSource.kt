/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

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
            val cpi = ch.optString("cpi", "")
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
            val dedupKey = "$courseId|$clazzId"
            if (!courses.containsKey(dedupKey)) {
                courses[dedupKey] = ChaoxingCourse(
                    id = courseId,
                    name = name,
                    clazzId = clazzId,
                    teacher = teacher,
                    subject = SubjectClassifier.classify(name)
                )
            }
            // Keep cpi referenced cleanly if needed later
            cpi.length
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
        parsed.resolvedAnswerUrl?.let { resolvedUrlCache[task.key] = it }
        return parsed
    }

    /**
     * Full on-demand detail fetch triggered when the user expands a [HomeworkTask] (work or exam) card.
     */
    suspend fun fetchTaskFullDetails(
        task: HomeworkTask,
        nowMillis: Long = System.currentTimeMillis()
    ): ParsedTaskDetails {
        val startUrl = task.answerUrl.ifBlank { resolvedUrlCache[task.key].orEmpty() }.ifBlank { task.url }
        require(startUrl.isNotBlank()) { "该任务缺少学习通页面链接" }

        val firstResp = http.get(ChaoxingParsers.toApiHost(startUrl))
        if (isLoginRedirect(firstResp)) throw ChaoxingAuthExpiredException()
        if (firstResp.code >= 400) {
            throw IllegalStateException("请求学习通页面失败（HTTP ${firstResp.code}）")
        }

        val firstParsed = ChaoxingDetailParser.parse(task.key, firstResp.body, firstResp.finalUrl, nowMillis)
        var bestAnswerUrl = firstParsed.resolvedAnswerUrl ?: task.answerUrl.takeIf { it.isNotBlank() }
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
                bestAnswerUrl = ansResp.finalUrl
                resolvedUrlCache[task.key] = ansResp.finalUrl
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
            dueAt = dueAt,
            startAt = startAt,
            submittedAt = submittedAt,
            score = score
        )
    }

    /**
     * Resolves the best web URL to open in [ChaoxingWebActivity] (switches to `mooc1.chaoxing.com`).
     */
    suspend fun resolveOpenUrl(task: HomeworkTask): String {
        val cached = task.answerUrl.ifBlank { resolvedUrlCache[task.key].orEmpty() }
        if (cached.isNotBlank()) return ChaoxingParsers.toWebHost(cached)
        if (task.url.isBlank()) return "https://i.chaoxing.com"
        if (ChaoxingParsers.isAnswerUrl(task.url)) {
            return ChaoxingParsers.toWebHost(task.url)
        }
        val resolved = runCatching {
            val resp = http.get(ChaoxingParsers.toApiHost(task.url))
            ChaoxingParsers.extractAnswerUrl(resp.body, apiBaseUrl)?.also {
                resolvedUrlCache[task.key] = it
            }
        }.getOrNull()
        return ChaoxingParsers.toWebHost(resolved ?: task.url)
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

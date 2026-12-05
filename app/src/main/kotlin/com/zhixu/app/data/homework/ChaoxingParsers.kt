/*
 * Ported from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * Chaoxing (学习通) H5 list/detail HTML parser.
 * All selectors, status rules, score rules, date formats, and answer-page extraction rules
 * are centralized here so upstream page revisions only touch this file.
 */
object ChaoxingParsers {

    const val MOOC_API_BASE = "https://mooc1-api.chaoxing.com"
    const val MOOC_WEB_BASE = "https://mooc1.chaoxing.com"
    const val COURSES_API_URL = "$MOOC_API_BASE/mycourse/backclazzdata?view=json&getTchClazzType=1&mcode="

    // ---------------------------------------------------------------- List Parsing

    fun workList(
        html: String,
        course: ChaoxingCourse,
        baseHost: String = MOOC_API_BASE,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTask> =
        Jsoup.parse(html).select("dt[data]").mapNotNull { el ->
            val rawUrl = el.attr("data").trim()
            val title = el.selectFirst("h3")?.text()?.trim().orEmpty()
            if (rawUrl.isEmpty() || title.isEmpty()) return@mapNotNull null
            val action = el.selectFirst("b")?.text()?.trim().orEmpty()
            val itemText = el.text()
            val status = statusOf(el.attr("status").toIntOrNull(), action)
            val publishAt = parseTime(el.selectFirst("p")?.text(), nowMillis) ?: parseTime(itemText, nowMillis)
            val dueAt = grabTime(itemText, DUE_KEYS, nowMillis)
            HomeworkTask(
                key = keyOf(TaskType.WORK, course.id, title, rawUrl, publishAt, dueAt),
                courseId = course.id,
                courseName = course.name,
                clazzId = course.clazzId,
                subject = course.subject,
                type = TaskType.WORK,
                title = title,
                status = status,
                statusText = action.ifEmpty { status.label },
                dueAt = dueAt,
                startAt = publishAt,
                submittedAt = null,
                score = scoreFromElement(el, itemText),
                url = normalizeUrl(rawUrl, baseHost)
            )
        }.distinctBy { it.key }

    fun examList(
        html: String,
        course: ChaoxingCourse,
        baseHost: String = MOOC_API_BASE,
        nowMillis: Long = System.currentTimeMillis()
    ): List<HomeworkTask> =
        Jsoup.parse(html).select("tr[data]").mapNotNull { tr ->
            val rawUrl = tr.attr("data").trim()
            val cells = tr.select("td").map { it.text().trim() }
            val title = tr.attr("title").trim().ifEmpty { cells.firstOrNull().orEmpty() }
            if (rawUrl.isEmpty() || title.isEmpty()) return@mapNotNull null
            val statusText = cells.getOrElse(2) { "" }
            val code = tr.attr("status").toIntOrNull()
            val status = statusOf(code, statusText)
            val scoreCell = (
                cells.getOrNull(1)?.takeIf { SCORE_CELL.matches(it.trim()) }
                    ?: cells.drop(1).firstOrNull { SCORE_CELL.matches(it.trim()) }
                )
                ?.trim()
                ?.removeSuffix("分")
                ?.trim()
            val score = scoreCell ?: scoreFromElement(tr, tr.text())
            val dueAt = grabTime(tr.text(), DUE_KEYS, nowMillis)
            HomeworkTask(
                key = keyOf(TaskType.EXAM, course.id, title, rawUrl, publishAt = null, dueAt = dueAt),
                courseId = course.id,
                courseName = course.name,
                clazzId = course.clazzId,
                subject = course.subject,
                type = TaskType.EXAM,
                title = title,
                status = status,
                statusText = statusText.ifEmpty { status.label },
                dueAt = dueAt,
                startAt = null,
                submittedAt = null,
                score = if (status == TaskStatus.GRADED || status == TaskStatus.SUBMITTED) score else null,
                url = normalizeUrl(rawUrl, baseHost)
            )
        }.distinctBy { it.key }

    // ---------------------------------------------------------------- Detail Metadata

    data class DetailMeta(
        val startAt: Long?,
        val dueAt: Long?,
        val submitAt: Long?,
        val score: String?
    )

    fun detail(html: String, nowMillis: Long = System.currentTimeMillis()): DetailMeta {
        val doc = Jsoup.parse(html)
        val text = doc.text()
        val attrs = doc.select("[value], [data-end], [data-endtime], [data-deadline]")
            .joinToString(" ") {
                it.attr("value") + " " + it.attr("data-end") + " " +
                    it.attr("data-endtime") + " " + it.attr("data-deadline")
            }
        val haystack = "$text $attrs ${html.take(20000)}"

        return DetailMeta(
            startAt = grabTime(haystack, START_KEYS, nowMillis) ?: grabJsonTime(html, "start", nowMillis),
            dueAt = grabTime(haystack, DUE_KEYS, nowMillis) ?: grabJsonTime(html, "end", nowMillis),
            submitAt = grabTime(haystack, SUBMIT_KEYS, nowMillis) ?: grabJsonTime(html, "submit", nowMillis),
            score = scoreOf(text) ?: scoreFromJson(html)
        )
    }

    // ---------------------------------------------------------------- Score Parsing

    private val SCORE_TEXT = Regex(
        """(?:本次成绩|总成绩|考试成绩|卷面成绩|最终成绩|总评成绩|总评|课程成绩|成绩|得分|分数)""" +
            """\s*[:：]?\s*(\d{1,3}(?:\.\d{1,2})?)"""
    )

    private val SCORE_JSON = Regex(
        """"(?:score|grade|myScore|userScore|totalScore|examScore|finalScore)"\s*:\s*"?(\d{1,3}(?:\.\d{1,2})?)""",
        RegexOption.IGNORE_CASE
    )

    private val SCORE_CELL = Regex("""^\d{1,3}(?:\.\d{1,2})?\s*分?$""")

    private val SCORE_ATTRS = listOf("score", "data-score", "data-scorenum", "grade", "data-grade")

    fun scoreOf(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return SCORE_TEXT.find(text)?.groupValues?.get(1)
    }

    fun scoreFromElement(el: Element, text: String? = null): String? {
        for (key in SCORE_ATTRS) {
            val raw = el.attr(key).trim()
            if (raw.isEmpty()) continue
            if (SCORE_CELL.matches(raw)) return raw.removeSuffix("分").trim()
            scoreOf(raw)?.let { return it }
        }
        for (child in el.select("b, em, i, span")) {
            val t = child.text().trim()
            if (t.isEmpty()) continue
            if (SCORE_CELL.matches(t)) return t.removeSuffix("分").trim()
            scoreOf(t)?.let { return it }
        }
        return scoreOf(text ?: el.text())
    }

    fun scoreFromJson(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val value = SCORE_JSON.find(html)?.groupValues?.get(1) ?: return null
        return value.takeIf { it.toDoubleOrNull()?.let { n -> n > 0.0 } == true }
    }

    // ---------------------------------------------------------------- Time Parsing (API 24+ Calendar)

    private val START_KEYS = listOf("开始时间", "考试时间", "开始日期", "startTime", "start_time")
    private val DUE_KEYS = listOf(
        "截止时间", "结束时间", "提交截止", "作业截止", "答题截止", "有效期至", "截止日期",
        "endTime", "end_time", "deadline", "dueTime"
    )
    private val SUBMIT_KEYS = listOf("提交时间", "提交日期", "submitTime", "submit_time")

    private val FULL_DATE = Regex(
        """(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?""" +
            """(?:[ T]*(\d{1,2})\s*[:：]\s*(\d{1,2})(?:\s*[:：]\s*(\d{1,2}))?)?"""
    )

    private val SHORT_DATE = Regex(
        """(?<!\d)(\d{1,2})\s*[-/.月]\s*(\d{1,2})\s*日?""" +
            """(?:[ T]*(\d{1,2})\s*[:：]\s*(\d{1,2}))?"""
    )

    /**
     * Parses local Chaoxing timestamps across 4 formats:
     * `2026-11-15 23:59`, `2026/11/15`, `2026年11月15日`, `11-15 23:59` (year inferred).
     */
    fun parseTime(text: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
        if (text.isNullOrBlank()) return null

        FULL_DATE.find(text)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return@let
            val month = m.groupValues[2].toIntOrNull() ?: return@let
            val day = m.groupValues[3].toIntOrNull() ?: return@let
            return buildLocalMillis(year, month, day, m.groupValues[4], m.groupValues[5], m.groupValues[6])
                ?: return@let
        }

        SHORT_DATE.find(text)?.let { m ->
            val month = m.groupValues[1].toIntOrNull() ?: return@let
            val day = m.groupValues[2].toIntOrNull() ?: return@let
            val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            val currentYear = nowCal.get(Calendar.YEAR)
            val candidateMillis = buildLocalMillis(currentYear, month, day, m.groupValues[3], m.groupValues[4], "")
                ?: return@let
            val thirtyDaysAgo = nowMillis - 30L * 24L * 3600_000L
            return if (candidateMillis < thirtyDaysAgo) {
                buildLocalMillis(currentYear + 1, month, day, m.groupValues[3], m.groupValues[4], "")
                    ?: candidateMillis
            } else {
                candidateMillis
            }
        }
        return null
    }

    private fun buildLocalMillis(
        year: Int,
        month: Int,
        day: Int,
        h: String,
        m: String,
        s: String
    ): Long? {
        if (month !in 1..12 || day !in 1..31) return null
        val hour = h.toIntOrNull()?.takeIf { it in 0..23 } ?: 23
        val minute = m.toIntOrNull()?.takeIf { it in 0..59 } ?: 59
        val second = s.toIntOrNull()?.takeIf { it in 0..59 } ?: 0
        val cal = GregorianCalendar().apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
        }
        return runCatching { cal.timeInMillis }.getOrNull()
    }

    private fun grabTime(text: String, keywords: List<String>, nowMillis: Long): Long? {
        for (key in keywords) {
            var index = text.indexOf(key, ignoreCase = true)
            var guard = 0
            while (index >= 0 && guard < 3) {
                val window = text.substring(index, minOf(text.length, index + 60))
                parseTime(window, nowMillis)?.let { return it }
                index = text.indexOf(key, index + key.length, ignoreCase = true)
                guard++
            }
        }
        return null
    }

    private fun grabJsonTime(html: String, prefix: String, nowMillis: Long): Long? {
        val regex = Regex(
            """"(?:${prefix}Time|${prefix}_time|${prefix}Date)"\s*:\s*"?([0-9]{4}[-/]\d{1,2}[-/]\d{1,2}[^",}]*)"?""",
            RegexOption.IGNORE_CASE
        )
        return regex.find(html)?.groupValues?.get(1)?.let { parseTime(it, nowMillis) }
    }

    // ---------------------------------------------------------------- Status & Keys

    private fun statusOf(code: Int?, actionText: String): TaskStatus = when (code) {
        1 -> TaskStatus.TODO
        2 -> TaskStatus.EXPIRED
        3 -> TaskStatus.SUBMITTED
        4 -> TaskStatus.GRADED
        else -> inferStatus(actionText)
    }

    private fun inferStatus(text: String): TaskStatus = when {
        text.contains("已完成") || text.contains("已批阅") -> TaskStatus.GRADED
        text.contains("待批阅") || text.contains("已提交") || text.contains("已交") ||
            (text.contains("批阅") && text.contains("待")) -> TaskStatus.SUBMITTED
        text.contains("过期") || text.contains("已结束") -> TaskStatus.EXPIRED
        else -> TaskStatus.TODO
    }

    private val ID_PARAM = Regex(
        """[?&](?:workId|examId|jobId|activeId|courseWorkId)=(\d+)""",
        RegexOption.IGNORE_CASE
    )

    fun idOf(url: String): String? = ID_PARAM.find(url)?.groupValues?.get(1)

    fun keyOf(
        type: TaskType,
        courseId: String,
        title: String,
        url: String = "",
        publishAt: Long? = null,
        dueAt: Long? = null
    ): String {
        val id = idOf(url)
        if (id != null) return "${type.name}|$courseId|#$id"
        val identity = buildString {
            append(title.trim())
            publishAt?.let { append("|p=$it") }
            dueAt?.let { append("|d=$it") }
        }
        return "${type.name}|$courseId|$identity"
    }

    fun normalizeUrl(raw: String, baseHost: String = MOOC_API_BASE): String {
        val path = raw.trim()
        val host = baseHost.trimEnd('/')
        return when {
            path.isEmpty() -> ""
            path.startsWith("http://") || path.startsWith("https://") -> path
            path.startsWith("//") -> "https:$path"
            path.startsWith("/") -> "$host$path"
            else -> "$host/$path"
        }
    }

    // ---------------------------------------------------------------- Answer Page Resolution

    private const val ANSWER_PATH = "doHomeWorkNew|selectWorkQuestion|reVersionTestStartNew|work/dowork|exam/test"

    private val CP_URL = Regex(
        """(?:var|let|const)?\s*url\s*=\s*location\.origin\s*\+\s*_CP_\s*\+\s*['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CP_ONLY = Regex("""_CP_\s*\+\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
    private val HREF_ANSWER = Regex(
        """href\s*=\s*["']([^"']*(?:$ANSWER_PATH)[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val MOOC_ANS_HREF = Regex("""href\s*=\s*["']([^"']*mooc-ans[^"']*)["']""", RegexOption.IGNORE_CASE)
    private val GENERIC_ANSWER = Regex(
        """(?:url|href|src)\s*[=:]\s*['"]([^'"]*(?:$ANSWER_PATH)[^'"]*)['"]""",
        RegexOption.IGNORE_CASE
    )

    fun extractAnswerUrl(html: String, baseHost: String = MOOC_API_BASE): String? {
        val text = html.replace("&amp;", "&").replace("&#38;", "&")

        CP_URL.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return absoluteAnswer(it, baseHost)
        }
        CP_ONLY.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return absoluteAnswer(it, baseHost)
        }
        for (regex in listOf(HREF_ANSWER, MOOC_ANS_HREF, GENERIC_ANSWER)) {
            val raw = regex.find(text)?.groupValues?.get(1)?.trim().orEmpty()
            if (raw.isNotEmpty() && !raw.startsWith("javascript:", ignoreCase = true)) {
                return absoluteAnswer(raw, baseHost)
            }
        }
        return null
    }

    fun isAnswerUrl(url: String): Boolean =
        url.contains("/mooc-ans/") || Regex(ANSWER_PATH).containsMatchIn(url)

    private fun absoluteAnswer(raw: String, baseHost: String): String {
        val p = raw.trim()
        val host = baseHost.trimEnd('/')
        return when {
            p.startsWith("http://") || p.startsWith("https://") -> p
            p.startsWith("//") -> "https:$p"
            p.startsWith("/mooc-ans/") -> "$host$p"
            p.startsWith("/work/") || p.startsWith("/exam/") -> "$host/mooc-ans$p"
            p.startsWith("/") -> "$host$p"
            else -> "$host/mooc-ans/$p"
        }
    }

    fun toWebHost(url: String): String =
        url.replace("mooc1-api.chaoxing.com", "mooc1.chaoxing.com")

    fun toApiHost(url: String): String =
        url.replace("://mooc1.chaoxing.com", "://mooc1-api.chaoxing.com")
}

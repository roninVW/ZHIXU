package com.zhixu.app.data.schedule

import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.domain.auth.AuthErrorCategory
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SectionSlot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class ChaoxingSyncProgress(
    val phaseText: String,
    val currentWeek: Int,
    val completedWeeks: Int,
    val totalWeeks: Int,
    val succeededWeeks: Int,
    val failedWeeks: Int,
    val collectedLessonCount: Int
)

sealed class ChaoxingSingleWeekFetch {
    data class Success(
        val meta: ChaoxingCurriculumMeta,
        val lessons: List<CourseItem>,
        val warnings: List<String>
    ) : ChaoxingSingleWeekFetch()

    data class AuthExpired(val reason: String) : ChaoxingSingleWeekFetch()
    data class Failure(val reason: String) : ChaoxingSingleWeekFetch()
}

sealed class ChaoxingSemesterSyncOutcome {
    data class Success(
        val courses: List<CourseItem>,
        val maxWeek: Int,
        val firstWeekDateMillis: Long,
        val sysTimeMillis: Long,
        val resolvedCurrentWeek: Int?,
        val syncedSections: List<SectionSlot>,
        val succeededWeeks: Set<Int>,
        val failedWeeks: Map<Int, String>,
        val warnings: List<String>
    ) : ChaoxingSemesterSyncOutcome() {
        val isFullSemester: Boolean
            get() = failedWeeks.isEmpty() && succeededWeeks.size >= maxWeek
    }

    data class AuthExpired(val reason: String) : ChaoxingSemesterSyncOutcome()
    data class Failed(val reason: String, val failedWeeks: Map<Int, String> = emptyMap()) : ChaoxingSemesterSyncOutcome()
}

/**
 * OkHttp-based repository for Chaoxing (超星学习通) curriculum synchronization:
 *   `GET https://kb.chaoxing.com/pc/curriculum/getMyLessons?curTime=<ms>&week=<N>`
 *
 * Key guarantees:
 * - Directly reuses existing Chaoxing login Cookie from `ChaoxingCookieVault` (zero extra login flow).
 * - Dynamically attaches fresh `curTime` epoch millis and explicit `week=N` on every request.
 * - Full-semester flow: probes initial week -> reads `data.curriculum.maxWeek` -> iterates weeks `1..maxWeek`
 *   with polite pacing, bounded 1x retry per failed week, and clean coroutine cancellation support.
 * - Supports incremental week-range or failed-week retry sync without wiping previously fetched weeks.
 * - Deduplicates all lessons across weeks strictly by `lessonId` (`CourseItem.remoteId`).
 * - Returns parsed `lessonTimeConfigArray` so the caller can auto-apply & persist school bell times.
 */
class ChaoxingScheduleRepository(
    private val cookieProvider: () -> String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT_URL,
    private val client: OkHttpClient = defaultClient(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val interRequestDelayMs: Long = 160L
) {
    fun hasCookie(): Boolean = cookieProvider().trim().isNotEmpty()

    suspend fun fetchSingleWeek(
        week: Int,
        fallbackTimeConfig: ScheduleTimeConfigState
    ): ChaoxingSingleWeekFetch = withContext(Dispatchers.IO) {
        val cookie = cookieProvider().trim()
        if (cookie.isEmpty()) {
            return@withContext ChaoxingSingleWeekFetch.AuthExpired("尚未登录超星学习通，请先完成学习通登录")
        }

        val url = endpointBaseUrl.toHttpUrl().newBuilder()
            .setQueryParameter("curTime", clockMillis().toString())
            .setQueryParameter("week", week.toString())
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Cookie", cookie)
            .header("User-Agent", ChaoxingHttp.DESKTOP_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", REFERER_URL)
            .header("X-Requested-With", "XMLHttpRequest")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val status = response.code
                val location = response.header("Location").orEmpty()
                val body = response.body?.string().orEmpty()

                if (status in 300..399 && (
                        location.contains("passport2.chaoxing.com", ignoreCase = true) ||
                            location.contains("login", ignoreCase = true)
                    )
                ) {
                    return@use ChaoxingSingleWeekFetch.AuthExpired("学习通登录状态已过期，请重新登录学习通")
                }

                if (status == 401 || status == 403) {
                    return@use ChaoxingSingleWeekFetch.AuthExpired("学习通拒绝访问（HTTP $status），请重新登录学习通")
                }

                if (status !in 200..299) {
                    return@use ChaoxingSingleWeekFetch.Failure("第 $week 周请求失败（HTTP $status）")
                }

                when (val parsed = ChaoxingLessonParser.parseWeekResponse(body, week, fallbackTimeConfig)) {
                    is ChaoxingWeekParseOutcome.Success -> {
                        ChaoxingSingleWeekFetch.Success(
                            meta = parsed.meta,
                            lessons = parsed.lessons,
                            warnings = parsed.warnings
                        )
                    }

                    is ChaoxingWeekParseOutcome.ApiFailure -> {
                        if (parsed.isAuthFailure) {
                            ChaoxingSingleWeekFetch.AuthExpired(parsed.message)
                        } else {
                            ChaoxingSingleWeekFetch.Failure(parsed.message)
                        }
                    }

                    is ChaoxingWeekParseOutcome.ParseError -> {
                        ChaoxingSingleWeekFetch.Failure("第 $week 周数据解析异常：${parsed.reason}")
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: UnknownHostException) {
            ChaoxingSingleWeekFetch.Failure("无法解析域名 kb.chaoxing.com，请检查网络连接")
        } catch (_: SocketTimeoutException) {
            ChaoxingSingleWeekFetch.Failure("第 $week 周请求超时")
        } catch (e: IOException) {
            ChaoxingSingleWeekFetch.Failure("第 $week 周网络中断：${e.localizedMessage ?: "连接失败"}")
        } catch (e: Exception) {
            ChaoxingSingleWeekFetch.Failure("第 $week 周请求异常：${e.localizedMessage ?: "未知错误"}")
        }
    }

    /**
     * Synchronizes either the full semester (`1..maxWeek`) or an explicit list of weeks (incremental
     * range / failed-week retry).
     *
     * Full-semester flow:
     * 1. Probes [probeWeek] first to discover `data.curriculum.maxWeek`, `firstWeekDate`, `sysTime`,
     *    and `lessonTimeConfigArray`.
     * 2. Traverses weeks `1..maxWeek` sequentially (reusing the already-fetched probe week without
     *    re-requesting it), pacing requests and retrying transient failures at most once per week.
     * 3. Deduplicates all lessons across weeks strictly by `lessonId` (`CourseItem.remoteId`).
     * 4. Records failed weeks without discarding succeeded weeks.
     */
    suspend fun syncWeeks(
        fallbackTimeConfig: ScheduleTimeConfigState,
        explicitWeeks: List<Int>? = null,
        probeWeek: Int = 1,
        maxRetriesPerWeek: Int = 1,
        onProgress: (ChaoxingSyncProgress) -> Unit = {}
    ): ChaoxingSemesterSyncOutcome = withContext(Dispatchers.IO) {
        if (!hasCookie()) {
            return@withContext ChaoxingSemesterSyncOutcome.AuthExpired("尚未登录超星学习通，请先在学习通登录")
        }

        val safeRetries = maxRetriesPerWeek.coerceIn(0, 2)
        val safeProbeWeek = probeWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
        val mergedByLessonId = LinkedHashMap<String, CourseItem>()
        val succeededWeeks = LinkedHashSet<Int>()
        val failedWeeks = LinkedHashMap<Int, String>()
        val allWarnings = mutableListOf<String>()
        var latestMeta: ChaoxingCurriculumMeta? = null

        // Determine target week list (discovering maxWeek via initial probe when doing full-semester sync)
        val targetWeeks: List<Int> = if (explicitWeeks != null) {
            explicitWeeks.filter { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }.distinct().sorted()
        } else {
            onProgress(
                ChaoxingSyncProgress(
                    phaseText = "正在探测学期总周数与节次时间表（第 $safeProbeWeek 周）…",
                    currentWeek = safeProbeWeek,
                    completedWeeks = 0,
                    totalWeeks = 1,
                    succeededWeeks = 0,
                    failedWeeks = 0,
                    collectedLessonCount = 0
                )
            )
            val probeResult = fetchWeekWithBoundedRetry(safeProbeWeek, fallbackTimeConfig, safeRetries)
            when (probeResult) {
                is ChaoxingSingleWeekFetch.AuthExpired -> {
                    return@withContext ChaoxingSemesterSyncOutcome.AuthExpired(probeResult.reason)
                }

                is ChaoxingSingleWeekFetch.Failure -> {
                    // Fallback probe at week 1 if initial probeWeek wasn't 1
                    if (safeProbeWeek != 1) {
                        val w1 = fetchWeekWithBoundedRetry(1, fallbackTimeConfig, safeRetries)
                        when (w1) {
                            is ChaoxingSingleWeekFetch.AuthExpired -> {
                                return@withContext ChaoxingSemesterSyncOutcome.AuthExpired(w1.reason)
                            }
                            is ChaoxingSingleWeekFetch.Failure -> {
                                return@withContext ChaoxingSemesterSyncOutcome.Failed(
                                    reason = w1.reason,
                                    failedWeeks = mapOf(1 to w1.reason)
                                )
                            }
                            is ChaoxingSingleWeekFetch.Success -> {
                                latestMeta = w1.meta
                                succeededWeeks.add(1)
                                allWarnings.addAll(w1.warnings)
                                w1.lessons.forEach { lesson ->
                                    mergedByLessonId[lesson.remoteId ?: lesson.id] = lesson
                                }
                                (1..w1.meta.maxWeek).toList()
                            }
                        }
                    } else {
                        return@withContext ChaoxingSemesterSyncOutcome.Failed(
                            reason = probeResult.reason,
                            failedWeeks = mapOf(safeProbeWeek to probeResult.reason)
                        )
                    }
                }

                is ChaoxingSingleWeekFetch.Success -> {
                    latestMeta = probeResult.meta
                    succeededWeeks.add(safeProbeWeek)
                    allWarnings.addAll(probeResult.warnings)
                    probeResult.lessons.forEach { lesson ->
                        mergedByLessonId[lesson.remoteId ?: lesson.id] = lesson
                    }
                    (1..probeResult.meta.maxWeek).toList()
                }
            }
        }

        if (targetWeeks.isEmpty()) {
            return@withContext ChaoxingSemesterSyncOutcome.Failed("未指定有效的同步周次范围")
        }

        val totalWeeks = targetWeeks.size
        var completed = succeededWeeks.count { it in targetWeeks }

        onProgress(
            ChaoxingSyncProgress(
                phaseText = if (completed > 0) "已获取学期配置（共 $totalWeeks 周），开始同步其余周次…" else "正在同步第 ${targetWeeks.first()} / $totalWeeks 周…",
                currentWeek = targetWeeks.firstOrNull { it !in succeededWeeks } ?: targetWeeks.last(),
                completedWeeks = completed,
                totalWeeks = totalWeeks,
                succeededWeeks = succeededWeeks.size,
                failedWeeks = failedWeeks.size,
                collectedLessonCount = mergedByLessonId.size
            )
        )

        for (week in targetWeeks) {
            currentCoroutineContext().ensureActive()
            if (week in succeededWeeks) continue

            if (interRequestDelayMs > 0L && (completed > 0 || failedWeeks.isNotEmpty())) {
                delay(interRequestDelayMs)
            }
            currentCoroutineContext().ensureActive()

            onProgress(
                ChaoxingSyncProgress(
                    phaseText = "正在获取第 $week 周课表（已完成 $completed / $totalWeeks 周）…",
                    currentWeek = week,
                    completedWeeks = completed,
                    totalWeeks = totalWeeks,
                    succeededWeeks = succeededWeeks.size,
                    failedWeeks = failedWeeks.size,
                    collectedLessonCount = mergedByLessonId.size
                )
            )

            when (val res = fetchWeekWithBoundedRetry(week, fallbackTimeConfig, safeRetries)) {
                is ChaoxingSingleWeekFetch.AuthExpired -> {
                    return@withContext ChaoxingSemesterSyncOutcome.AuthExpired(res.reason)
                }

                is ChaoxingSingleWeekFetch.Failure -> {
                    failedWeeks[week] = res.reason
                    completed++
                }

                is ChaoxingSingleWeekFetch.Success -> {
                    if (latestMeta == null || (latestMeta.sectionSlots.isEmpty() && res.meta.sectionSlots.isNotEmpty())) {
                        latestMeta = res.meta
                    }
                    succeededWeeks.add(week)
                    allWarnings.addAll(res.warnings)
                    res.lessons.forEach { lesson ->
                        mergedByLessonId[lesson.remoteId ?: lesson.id] = lesson
                    }
                    completed++
                }
            }

            onProgress(
                ChaoxingSyncProgress(
                    phaseText = "已完成 $completed / $totalWeeks 周（已收集 ${mergedByLessonId.size} 节课程）",
                    currentWeek = week,
                    completedWeeks = completed,
                    totalWeeks = totalWeeks,
                    succeededWeeks = succeededWeeks.size,
                    failedWeeks = failedWeeks.size,
                    collectedLessonCount = mergedByLessonId.size
                )
            )
        }

        if (succeededWeeks.isEmpty()) {
            val firstErr = failedWeeks.values.firstOrNull() ?: "未能获取到任何周次的课表数据"
            return@withContext ChaoxingSemesterSyncOutcome.Failed(firstErr, failedWeeks)
        }

        val meta = latestMeta
        val maxWeek = meta?.maxWeek ?: targetWeeks.maxOrNull() ?: 20
        val sortedCourses = mergedByLessonId.values.sortedWith(
            compareBy<CourseItem> { it.startDate ?: "9999-99-99" }
                .thenBy { it.dayOfWeek }
                .thenBy { it.startMinute }
                .thenBy { it.title }
        )

        ChaoxingSemesterSyncOutcome.Success(
            courses = sortedCourses,
            maxWeek = maxWeek,
            firstWeekDateMillis = meta?.firstWeekDateMillis ?: 0L,
            sysTimeMillis = meta?.sysTimeMillis ?: 0L,
            resolvedCurrentWeek = meta?.resolveRealCurrentWeek(clockMillis()),
            syncedSections = meta?.sectionSlots.orEmpty(),
            succeededWeeks = succeededWeeks,
            failedWeeks = failedWeeks,
            warnings = allWarnings.distinct()
        )
    }

    private suspend fun fetchWeekWithBoundedRetry(
        week: Int,
        fallbackTimeConfig: ScheduleTimeConfigState,
        maxRetries: Int
    ): ChaoxingSingleWeekFetch {
        var attempt = 0
        var last: ChaoxingSingleWeekFetch = ChaoxingSingleWeekFetch.Failure("第 $week 周请求失败")
        while (attempt <= maxRetries) {
            currentCoroutineContext().ensureActive()
            when (val res = fetchSingleWeek(week, fallbackTimeConfig)) {
                is ChaoxingSingleWeekFetch.Success,
                is ChaoxingSingleWeekFetch.AuthExpired -> return res

                is ChaoxingSingleWeekFetch.Failure -> last = res
            }
            attempt++
            if (attempt <= maxRetries) {
                delay(350L * attempt)
            }
        }
        return last
    }

    companion object {
        const val DEFAULT_ENDPOINT_URL = "https://kb.chaoxing.com/pc/curriculum/getMyLessons"
        private const val REFERER_URL = "https://kb.chaoxing.com/pc/curriculum/index"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

/**
 * [ScheduleProvider] adapter for Chaoxing (超星学习通) curriculum API.
 */
class ChaoxingScheduleProvider(
    private val repository: ChaoxingScheduleRepository
) : ScheduleProvider {
    override val source: ScheduleSchoolSource = ScheduleSchoolSource.CHAOXING_KB

    override fun validateCredentials(
        credentials: PortalCredentials,
        nowMillis: Long
    ): CredentialValidationIssue? {
        if (!repository.hasCookie()) {
            return CredentialValidationIssue(
                statusMessage = "尚未登录超星学习通，请先完成学习通登录",
                errorCategory = AuthErrorCategory.MissingCredentials,
                errorDetail = "学习通课表直接复用已有的超星学习通登录状态，登录后即可自动获取整学期课表与时间表。"
            )
        }
        return null
    }

    override fun syncingStatusMessage(request: ScheduleSyncRequest): String =
        "正在同步超星学习通整学期课表…"

    override suspend fun fetchAndParse(request: ScheduleSyncRequest): ScheduleProviderOutcome {
        return when (val outcome = repository.syncWeeks(fallbackTimeConfig = request.timeConfig)) {
            is ChaoxingSemesterSyncOutcome.AuthExpired -> {
                ScheduleProviderOutcome.SessionExpired(outcome.reason)
            }

            is ChaoxingSemesterSyncOutcome.Failed -> {
                ScheduleProviderOutcome.NetworkError(outcome.reason)
            }

            is ChaoxingSemesterSyncOutcome.Success -> {
                if (outcome.courses.isEmpty()) {
                    ScheduleProviderOutcome.ParseError(
                        reason = "未获取到学习通课程数据，已保留原有课表",
                        detail = "接口返回成功（共 ${outcome.succeededWeeks.size} 周），但课程列表为空，未覆盖本地课表。"
                    )
                } else {
                    val partialNote = if (outcome.failedWeeks.isNotEmpty()) {
                        val failedList = outcome.failedWeeks.keys.sorted().joinToString("、") { "第${it}周" }
                        "失败周次：$failedList；已保留失败周次原有数据，成功更新 ${outcome.succeededWeeks.size} 周共 ${outcome.courses.size} 条课程。"
                    } else {
                        null
                    }
                    ScheduleProviderOutcome.Success(
                        courses = outcome.courses,
                        rangeLabel = "学习通整学期（共 ${outcome.maxWeek} 周）",
                        succeededMonthKeys = emptySet(),
                        fullRangeSucceeded = outcome.failedWeeks.isEmpty(),
                        replaceAllForProvider = false,
                        partialFailureDetail = partialNote
                    )
                }
            }
        }
    }
}

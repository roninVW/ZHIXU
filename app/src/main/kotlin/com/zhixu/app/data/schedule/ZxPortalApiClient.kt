package com.zhixu.app.data.schedule

import com.zhixu.app.data.auth.PortalCredentials
import kotlinx.coroutines.delay
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Calendar
import java.util.Locale

data class YearMonth(val year: Int, val month: Int) { // month: 1..12
    val key: String
        get() = String.format(Locale.US, "%04d-%02d", year, month)

    val displayLabel: String
        get() = "${year}年${month}月"
}

sealed class PortalFetchOutcome {
    data class Success(
        val rawMonthPayloads: List<Pair<YearMonth, String>>,
        val refreshedCredentials: PortalCredentials? = null
    ) : PortalFetchOutcome()
    data class SessionExpired(val reason: String, val statusCode: Int? = null) : PortalFetchOutcome()
    data class NetworkError(val reason: String) : PortalFetchOutcome()
    data class ServerError(val statusCode: Int, val reason: String) : PortalFetchOutcome()
}

sealed class PortalBatchFetchOutcome {
    data class SessionExpired(val reason: String, val statusCode: Int? = null) : PortalBatchFetchOutcome()
    data class BatchResult(
        val requestedMonths: List<YearMonth>,
        val succeededMonths: List<Pair<YearMonth, String>>,
        val failedMonths: List<Pair<YearMonth, String>>,
        val refreshedCredentials: PortalCredentials? = null,
        val hadServerError: Boolean = false
    ) : PortalBatchFetchOutcome() {
        val allSucceeded: Boolean get() = failedMonths.isEmpty() && succeededMonths.size == requestedMonths.size
        val isPartialFailure: Boolean get() = succeededMonths.isNotEmpty() && failedMonths.isNotEmpty()
        val allFailed: Boolean get() = succeededMonths.isEmpty()
    }
}

/**
 * Android HTTP client implementing the calendar scraping protocol for:
 *   `<portalBaseUrl>/api/Sch/GetMyEvents?year={year}&month={month}&showRejectEvent=false`
 *
 * - Reuses existing credentials (`Authorization: Bearer` + `Cookie` + WeCom UA + Referer).
 * - Resolves host dynamically from [PortalCredentials.host] or build-time `BuildConfig.DEFAULT_PORTAL_HOST`.
 * - Calculates natural calendar months accurately across year boundaries.
 * - Handles partial-month failures gracefully (continues remaining months, preserves old data).
 * - Fail-fast immediately on confirmed SessionExpired (401 / 3xx / HTML login page).
 */
class ZxPortalApiClient(
    private val baseUrl: String = "",
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 12_000,
    private val interRequestDelayMs: Long = 300L
) {
    /**
     * Computes the centered natural calendar month window of [count] months around [baseCalendar],
     * crossing year boundaries accurately via [Calendar].
     *
     * Default (`count = 5`): current month + 2 previous months + 2 following months
     * (e.g. for 2026-12 -> [2026-10, 2026-11, 2026-12, 2027-01, 2027-02]).
     */
    fun recentMonths(
        baseCalendar: Calendar = Calendar.getInstance(),
        count: Int = DEFAULT_SYNC_MONTH_COUNT
    ): List<YearMonth> {
        val safeCount = count.coerceIn(1, 12)
        val futureMonths = (safeCount - 1) / 2
        val pastMonths = safeCount - 1 - futureMonths
        val out = mutableListOf<YearMonth>()
        val baseYear = baseCalendar.get(Calendar.YEAR)
        val baseMonthZero = baseCalendar.get(Calendar.MONTH)
        for (offset in -pastMonths..futureMonths) {
            val c = Calendar.getInstance().apply {
                clear()
                set(baseYear, baseMonthZero + offset, 1)
            }
            out.add(YearMonth(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1))
        }
        return out
    }

    fun formatRangeSummary(
        count: Int,
        baseCalendar: Calendar = Calendar.getInstance()
    ): String {
        val months = recentMonths(baseCalendar, count)
        val first = months.first()
        val last = months.last()
        return if (first == last) {
            first.displayLabel
        } else {
            "${first.displayLabel} - ${last.displayLabel}"
        }
    }

    fun fetchSingleMonth(
        credentials: PortalCredentials,
        yearMonth: YearMonth
    ): PortalFetchOutcome {
        if (!credentials.hasBearer) {
            return PortalFetchOutcome.SessionExpired("缺少 Bearer 授权令牌，/api/ 接口需要 Bearer Token")
        }

        val resolvedBase = resolveBaseUrl(credentials)
        if (resolvedBase.isEmpty()) {
            return PortalFetchOutcome.NetworkError("未配置有效的校园门户域名，请通过临时 VPN 自动捕获或在授权页填写门户域名")
        }
        val endpoint = "$resolvedBase/api/Sch/GetMyEvents?year=${yearMonth.year}&month=${yearMonth.month}&showRejectEvent=false"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Authorization", "${credentials.authScheme.ifBlank { "Bearer" }} ${credentials.bearerToken}")
                if (credentials.hasCookie) {
                    setRequestProperty("Cookie", credentials.cookieHeader)
                }
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Referer", "$resolvedBase/Schedule/Schedule/MyCalendar")
                setRequestProperty("User-Agent", ANDROID_WECOM_UA)
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
            }

            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty()
            val location = conn.getHeaderField("Location").orEmpty()

            when {
                status == 401 -> {
                    PortalFetchOutcome.SessionExpired(
                        reason = "服务端返回 401：Bearer 令牌已失效，请在企业微信重新授权",
                        statusCode = 401
                    )
                }

                status == 403 -> {
                    PortalFetchOutcome.SessionExpired(
                        reason = "服务端返回 403：访问权限或登录凭证已失效，请重新授权",
                        statusCode = 403
                    )
                }

                status in 300..399 -> {
                    val locHint = if (location.contains("/Login/", ignoreCase = true)) {
                        "会话被重定向至登录页，Cookie 已失效"
                    } else {
                        "请求被重定向 ($status)，凭据可能已失效"
                    }
                    PortalFetchOutcome.SessionExpired(locHint, statusCode = status)
                }

                status in 200..299 -> {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val looksJson = contentType.contains("json", ignoreCase = true) ||
                        body.trimStart().startsWith("{") ||
                        body.trimStart().startsWith("[")
                    if (!looksJson || body.contains("请在企业微信", ignoreCase = true)) {
                        PortalFetchOutcome.SessionExpired("服务端返回非 JSON 登录页面，授权状态已失效")
                    } else {
                        val renewed = extractRenewedCredentials(credentials, conn)
                        PortalFetchOutcome.Success(
                            rawMonthPayloads = listOf(yearMonth to body),
                            refreshedCredentials = renewed
                        )
                    }
                }

                else -> {
                    PortalFetchOutcome.ServerError(status, "服务端异常 (HTTP $status)")
                }
            }
        } catch (_: UnknownHostException) {
            val hostHint = PortalCredentials.normalizeHost(credentials.host).ifBlank { "未配置" }
            PortalFetchOutcome.NetworkError("无法解析门户域名（$hostHint），请检查网络连接或确认门户域名")
        } catch (_: SocketTimeoutException) {
            PortalFetchOutcome.NetworkError("请求超时")
        } catch (e: IOException) {
            PortalFetchOutcome.NetworkError("连接中断：${e.localizedMessage ?: "网络异常"}")
        } catch (e: Exception) {
            PortalFetchOutcome.NetworkError("请求异常：${e.localizedMessage ?: "未知错误"}")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Resilient multi-month fetcher:
     * - Fetches each month in [recentMonths(baseCalendar, monthCount)] serially with polite spacing.
     * - Retries transient network/5xx errors per month up to [perMonthRetries].
     * - Immediately stops on confirmed [PortalFetchOutcome.SessionExpired].
     * - Preserves succeeded months even if one or more other months fail (partial failure support).
     */
    suspend fun fetchRecentMonthsResilient(
        credentials: PortalCredentials,
        monthCount: Int = DEFAULT_SYNC_MONTH_COUNT,
        perMonthRetries: Int = 1,
        baseCalendar: Calendar = Calendar.getInstance()
    ): PortalBatchFetchOutcome {
        val months = recentMonths(baseCalendar = baseCalendar, count = monthCount)
        val succeeded = mutableListOf<Pair<YearMonth, String>>()
        val failed = mutableListOf<Pair<YearMonth, String>>()
        var activeCreds = credentials
        var latestRefreshed: PortalCredentials? = null
        var hadServerError = false

        for ((index, ym) in months.withIndex()) {
            var attempt = 0
            var resolved = false
            var lastErrorReason = "请求失败"

            while (attempt <= perMonthRetries && !resolved) {
                when (val outcome = fetchSingleMonth(activeCreds, ym)) {
                    is PortalFetchOutcome.Success -> {
                        succeeded.addAll(outcome.rawMonthPayloads)
                        outcome.refreshedCredentials?.let { renewed ->
                            activeCreds = renewed
                            latestRefreshed = renewed
                        }
                        resolved = true
                    }

                    is PortalFetchOutcome.SessionExpired -> {
                        return PortalBatchFetchOutcome.SessionExpired(outcome.reason, outcome.statusCode)
                    }

                    is PortalFetchOutcome.NetworkError -> {
                        lastErrorReason = outcome.reason
                    }

                    is PortalFetchOutcome.ServerError -> {
                        hadServerError = true
                        lastErrorReason = outcome.reason
                    }
                }

                if (!resolved) {
                    attempt++
                    if (attempt <= perMonthRetries) {
                        delay(700L * attempt)
                    }
                }
            }

            if (!resolved) {
                failed.add(ym to lastErrorReason)
            }

            if (index < months.lastIndex && interRequestDelayMs > 0L) {
                delay(interRequestDelayMs)
            }
        }

        return PortalBatchFetchOutcome.BatchResult(
            requestedMonths = months,
            succeededMonths = succeeded,
            failedMonths = failed,
            refreshedCredentials = latestRefreshed,
            hadServerError = hadServerError
        )
    }

    /** Legacy convenience wrapper kept for backward compatibility. */
    suspend fun fetchRecentMonths(
        credentials: PortalCredentials,
        monthCount: Int = DEFAULT_SYNC_MONTH_COUNT
    ): PortalFetchOutcome {
        return when (val batch = fetchRecentMonthsResilient(credentials, monthCount, perMonthRetries = 0)) {
            is PortalBatchFetchOutcome.SessionExpired -> PortalFetchOutcome.SessionExpired(batch.reason)
            is PortalBatchFetchOutcome.BatchResult -> {
                if (batch.allSucceeded) {
                    PortalFetchOutcome.Success(batch.succeededMonths)
                } else {
                    val firstErr = batch.failedMonths.firstOrNull()?.second ?: "同步失败"
                    PortalFetchOutcome.NetworkError(firstErr)
                }
            }
        }
    }

    private fun extractRenewedCredentials(
        current: PortalCredentials,
        conn: HttpURLConnection
    ): PortalCredentials? {
        val setCookieHeaders = conn.headerFields
            ?.entries
            ?.filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            ?.flatMap { it.value.orEmpty() }
            .orEmpty()
        val rawAuthHeader = conn.getHeaderField("Authorization")
            ?: conn.getHeaderField("X-New-Token")
            ?: conn.getHeaderField("X-Access-Token")
            ?: ""
        return mergeRenewedCredentials(current, setCookieHeaders, rawAuthHeader)
    }

    private fun resolveBaseUrl(credentials: PortalCredentials): String {
        val explicitBase = baseUrl.trim().trimEnd('/')
        if (explicitBase.isNotEmpty()) return explicitBase

        val rawHost = credentials.host.trim()
        if (rawHost.startsWith("https://", ignoreCase = true) || rawHost.startsWith("http://", ignoreCase = true)) {
            val normalized = PortalCredentials.normalizeHost(rawHost)
            if (!PortalCredentials.isUsableHost(normalized)) return ""
            val scheme = if (rawHost.startsWith("https://", ignoreCase = true)) "https" else "http"
            return "$scheme://$normalized"
        }

        val normalized = PortalCredentials.normalizeHost(rawHost)
        if (PortalCredentials.isUsableHost(normalized)) {
            return "http://$normalized"
        }

        val defaultHost = PortalCredentials.DEFAULT_HOST
        if (PortalCredentials.isUsableHost(defaultHost)) {
            return "http://$defaultHost"
        }
        return ""
    }

    companion object {
        /**
         * Pure helper that merges legitimate server-returned `Set-Cookie` or rotated Bearer headers
         * into [current] credentials. Returns `null` when nothing actually changed.
         */
        fun mergeRenewedCredentials(
            current: PortalCredentials,
            setCookieHeaders: List<String>,
            rotatedAuthHeader: String
        ): PortalCredentials? {
            var changed = false

            // 1. Merge updated cookies (preserving existing cookies not overwritten by Set-Cookie)
            val cookieMap = LinkedHashMap<String, String>()
            current.cookieHeader.split(";").forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val k = part.substring(0, idx).trim()
                    val v = part.substring(idx + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) cookieMap[k] = v
                }
            }
            for (rawHeader in setCookieHeaders) {
                val firstPair = rawHeader.substringBefore(";").trim()
                val idx = firstPair.indexOf('=')
                if (idx <= 0) continue
                val name = firstPair.substring(0, idx).trim()
                val value = firstPair.substring(idx + 1).trim()
                if (name.isEmpty() || value.isEmpty() || value.equals("deleted", ignoreCase = true)) continue
                if (cookieMap[name] != value) {
                    cookieMap[name] = value
                    changed = true
                }
            }
            val mergedCookie = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }

            // 2. Check optional rotated Bearer token
            var nextBearer = current.bearerToken
            var nextScheme = current.authScheme
            val cleanAuth = rotatedAuthHeader.trim()
            if (cleanAuth.isNotEmpty()) {
                val parts = cleanAuth.split(" ", limit = 2)
                val candidateScheme = if (parts.size == 2) parts[0].trim() else current.authScheme.ifBlank { "Bearer" }
                val candidateToken = if (parts.size == 2) parts[1].trim() else cleanAuth
                if (candidateToken.length >= 16 && candidateToken != current.bearerToken) {
                    nextBearer = candidateToken
                    nextScheme = candidateScheme
                    changed = true
                }
            }

            if (!changed) return null
            return current.copy(
                cookieHeader = mergedCookie,
                bearerToken = nextBearer,
                authScheme = nextScheme,
                capturedAt = PortalCredentials.currentTimestampString()
            )
        }

        val DEFAULT_BASE_URL: String
            get() = if (PortalCredentials.DEFAULT_HOST.isNotBlank()) {
                "http://${PortalCredentials.DEFAULT_HOST}"
            } else {
                ""
            }
        const val DEFAULT_SYNC_MONTH_COUNT = 5
        const val ANDROID_WECOM_UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/107.0.5304.110 Mobile Safari/537.36 wxwork/5.0.13 MicroMessenger/6.2 Language/zh"
    }
}

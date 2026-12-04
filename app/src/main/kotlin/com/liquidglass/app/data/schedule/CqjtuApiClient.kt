package com.liquidglass.app.data.schedule

import com.liquidglass.app.data.auth.PortalCredentials
import kotlinx.coroutines.delay
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

sealed class CqjtuFetchOutcome {
    data class Success(val rawJson: String) : CqjtuFetchOutcome()
    data class SessionExpired(val reason: String) : CqjtuFetchOutcome()
    data class NetworkError(val reason: String) : CqjtuFetchOutcome()
    data class ServerError(val statusCode: Int, val reason: String) : CqjtuFetchOutcome()
}

/**
 * HTTP client for Chongqing Jiaotong University (重庆交通大学) curriculum API:
 *   `https://jwgln.cqjtu.edu.cn/njwhd/student/curriculum?week=&kbjcmsid=`
 *
 * - Strictly reuses existing WeCom [PortalCredentials] (`Authorization`, `token`, `Cookie`, WeCom UA).
 * - Never logs raw credentials or tokens.
 * - Handles CQJTU's real error contract: e.g. HTTP 500 or 200 carrying JSON
 *   `{"code":"401","Msg":"非法访问：/student/curriculum","data":""}` is cleanly classified as [CqjtuFetchOutcome.SessionExpired].
 * - Retries transient network / 5xx errors with bounded backoff; fails fast on confirmed auth expiry.
 */
class CqjtuApiClient(
    private val endpointUrl: String = DEFAULT_CURRICULUM_URL,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000
) {
    fun fetchCurriculumOnce(
        credentials: PortalCredentials,
        method: String = "GET"
    ): CqjtuFetchOutcome {
        if (!credentials.hasBearer && !credentials.hasCookie) {
            return CqjtuFetchOutcome.SessionExpired("缺少有效企业微信授权凭据，请先完成授权")
        }

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                if (credentials.hasBearer) {
                    val scheme = credentials.authScheme.ifBlank { "Bearer" }
                    setRequestProperty("Authorization", "$scheme ${credentials.bearerToken}")
                    // Qiangzhi njwhd gateways commonly accept either Authorization or token header
                    setRequestProperty("token", credentials.bearerToken)
                }
                if (credentials.hasCookie) {
                    setRequestProperty("Cookie", credentials.cookieHeader)
                }
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Referer", REFERER_URL)
                setRequestProperty("User-Agent", ZxPortalApiClient.ANDROID_WECOM_UA)
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
                if (method.equals("POST", ignoreCase = true)) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    outputStream.use { it.write(ByteArray(0)) }
                }
            }

            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty()
            val location = conn.getHeaderField("Location").orEmpty()
            val body = readResponseBody(conn, status)

            // Inspect JSON error envelope BEFORE generic status handling (real CQJTU server returns
            // HTTP 500 + {"code":"401","Msg":"非法访问：/student/curriculum","data":""} when unauthenticated!)
            inspectJsonAuthOrError(body)?.let { envelopeIssue ->
                return envelopeIssue
            }

            when {
                status == 401 || status == 403 -> {
                    CqjtuFetchOutcome.SessionExpired("服务端返回 $status：企业微信凭据已失效或无访问权限，请重新授权")
                }

                status in 300..399 -> {
                    val locHint = if (location.contains("login", ignoreCase = true) || location.contains("auth", ignoreCase = true)) {
                        "请求被重定向至登录页，会话凭据已失效"
                    } else {
                        "请求被重定向 ($status)，凭据可能已失效"
                    }
                    CqjtuFetchOutcome.SessionExpired(locHint)
                }

                status == 405 && method.equals("GET", ignoreCase = true) -> {
                    conn.disconnect()
                    conn = null
                    fetchCurriculumOnce(credentials, method = "POST")
                }

                status in 200..299 -> {
                    val trimmed = body.trimStart()
                    val looksJson = contentType.contains("json", ignoreCase = true) ||
                        trimmed.startsWith("{") ||
                        trimmed.startsWith("[")
                    if (!looksJson || isHtmlLoginPage(trimmed)) {
                        CqjtuFetchOutcome.SessionExpired("服务端返回非 JSON 登录页面，授权状态已失效")
                    } else {
                        CqjtuFetchOutcome.Success(body)
                    }
                }

                else -> {
                    CqjtuFetchOutcome.ServerError(status, "重交大教务接口异常 (HTTP $status)")
                }
            }
        } catch (_: UnknownHostException) {
            CqjtuFetchOutcome.NetworkError("无法解析域名 jwgln.cqjtu.edu.cn，请检查网络连接")
        } catch (_: SocketTimeoutException) {
            CqjtuFetchOutcome.NetworkError("连接重交大教务接口超时")
        } catch (e: IOException) {
            CqjtuFetchOutcome.NetworkError("连接中断：${e.localizedMessage ?: "网络异常"}")
        } catch (e: Exception) {
            CqjtuFetchOutcome.NetworkError("请求异常：${e.localizedMessage ?: "未知错误"}")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchCurriculumResilient(
        credentials: PortalCredentials,
        maxRetries: Int = 1
    ): CqjtuFetchOutcome {
        val safeRetries = maxRetries.coerceIn(0, 2)
        var attempt = 0
        var lastOutcome: CqjtuFetchOutcome = CqjtuFetchOutcome.NetworkError("请求失败")
        while (attempt <= safeRetries) {
            when (val outcome = fetchCurriculumOnce(credentials)) {
                is CqjtuFetchOutcome.Success,
                is CqjtuFetchOutcome.SessionExpired -> return outcome

                is CqjtuFetchOutcome.NetworkError,
                is CqjtuFetchOutcome.ServerError -> {
                    lastOutcome = outcome
                }
            }
            attempt++
            if (attempt <= safeRetries) {
                delay(700L * attempt)
            }
        }
        return lastOutcome
    }

    private fun readResponseBody(conn: HttpURLConnection, status: Int): String {
        val stream = runCatching {
            if (status in 200..399) conn.inputStream else conn.errorStream
        }.getOrNull() ?: return ""
        return runCatching {
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    private fun isHtmlLoginPage(trimmedBody: String): Boolean {
        val lower = trimmedBody.take(512).lowercase()
        return lower.startsWith("<!doctype") ||
            lower.startsWith("<html") ||
            lower.contains("请在企业微信") ||
            lower.contains("统一身份认证")
    }

    private fun inspectJsonAuthOrError(rawBody: String): CqjtuFetchOutcome? {
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { JSONTokener(trimmed).nextValue() as? JSONObject }.getOrNull() ?: return null

        val code = obj.optString("code").trim().ifEmpty { obj.optString("Code").trim() }
        val msg = obj.optString("Msg").trim()
            .ifEmpty { obj.optString("msg").trim() }
            .ifEmpty { obj.optString("message").trim() }

        val authKeywords = listOf("非法访问", "未登录", "请登录", "失效", "过期", "token", "unauthorized", "session")
        val msgIndicatesAuth = authKeywords.any { msg.contains(it, ignoreCase = true) }

        if (code == "401" || code == "403" || (msgIndicatesAuth && !hasAnyCourseData(obj))) {
            val detail = msg.ifBlank { "服务端拒绝访问 (code=$code)" }
            return CqjtuFetchOutcome.SessionExpired("重交大教务认证失效：$detail")
        }
        return null
    }

    private fun hasAnyCourseData(obj: JSONObject): Boolean {
        if (obj.optJSONArray("courses") != null) return true
        val data = obj.opt("data") ?: return false
        return when (data) {
            is org.json.JSONArray -> data.length() > 0
            is JSONObject -> data.length() > 0
            else -> false
        }
    }

    companion object {
        const val DEFAULT_CURRICULUM_URL =
            "https://jwgln.cqjtu.edu.cn/njwhd/student/curriculum?week=&kbjcmsid="
        private const val REFERER_URL = "https://jwgln.cqjtu.edu.cn/njwhd/"
    }
}

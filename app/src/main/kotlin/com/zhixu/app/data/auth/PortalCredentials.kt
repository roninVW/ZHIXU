package com.zhixu.app.data.auth

import androidx.compose.runtime.Immutable
import com.zhixu.app.BuildConfig
import com.zhixu.app.domain.auth.JwtInspector
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sensitive campus portal credentials captured from WeCom OAuth flow.
 * NEVER log raw [cookieHeader] or [bearerToken], and NEVER render them in UI!
 */
data class PortalCredentials(
    val cookieHeader: String,
    val bearerToken: String,
    val capturedAt: String = currentTimestampString(),
    val host: String = DEFAULT_HOST,
    val authScheme: String = "Bearer",
    val authSeenOn: String = ""
) {
    val hasCookie: Boolean get() = cookieHeader.isNotBlank()
    val hasBearer: Boolean get() = bearerToken.isNotBlank()
    val isUsableForApi: Boolean get() = hasBearer

    fun toSafeMetadata(nowMillis: Long = System.currentTimeMillis()): CredentialMetadata {
        val cookieNames = cookieHeader
            .split(";")
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx > 0) part.substring(0, idx).trim().takeIf { it.isNotEmpty() } else null
            }
        val jwt = if (hasBearer) JwtInspector.inspect(bearerToken, nowMillis) else null
        return CredentialMetadata(
            host = host.ifBlank { DEFAULT_HOST },
            capturedAt = capturedAt,
            hasCookie = hasCookie,
            hasBearer = hasBearer,
            cookieCount = cookieNames.size,
            hasAspxAuthCookie = cookieNames.any { it.equals(".ASPXAUTH", ignoreCase = true) },
            hasSessionIdCookie = cookieNames.any { it.equals("ASP.NET_SessionId", ignoreCase = true) },
            bearerLength = bearerToken.length,
            isJwtBearer = jwt != null,
            jwtAlgorithm = jwt?.algorithm,
            jwtExpiresAtMillis = jwt?.expiresAtMillis,
            jwtIssuedAtMillis = jwt?.issuedAtMillis,
            isLocallyExpired = jwt?.isExpired == true,
            remainingSummary = jwt?.remainingText
        )
    }

    fun toEncryptedJsonString(): String {
        return JSONObject().apply {
            put("captured_at", capturedAt)
            put("host", host)
            put("header", cookieHeader)
            put("authorization", bearerToken)
            put("auth_scheme", authScheme)
            put("auth_seen_on", authSeenOn)
        }.toString()
    }

    override fun toString(): String {
        // Redacted toString() prevents accidental secret leakage in crash reports or debug logs
        return "PortalCredentials(host=$host, hasCookie=$hasCookie, hasBearer=$hasBearer, capturedAt=$capturedAt)"
    }

    companion object {
        val DEFAULT_HOST: String = BuildConfig.DEFAULT_PORTAL_HOST.ifBlank { "portal.example.edu.cn" }

        fun currentTimestampString(): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())

        /**
         * Parses zx-portal-auth `cookies.json` format, browser Cookie-Editor array format,
         * or simple JSON key-value map. Mirrors calendar.mjs & pull.mjs loadCredentials().
         */
        fun parseFromJson(rawJson: String): Result<PortalCredentials> = runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.isNotEmpty()) { "导入内容为空" }

            if (trimmed.startsWith("[")) {
                val arr = JSONArray(trimmed)
                val pairs = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val value = obj.optString("value").trim()
                    if (name.isNotEmpty()) pairs.add("$name=$value")
                }
                require(pairs.isNotEmpty()) { "Cookie 数组中未找到有效条目" }
                return@runCatching PortalCredentials(
                    cookieHeader = pairs.joinToString("; "),
                    bearerToken = "",
                    capturedAt = currentTimestampString()
                )
            }

            val obj = JSONObject(trimmed)
            val rawAuth = obj.optString("authorization")
                .ifBlank { obj.optString("token") }
                .ifBlank { obj.optString("bearer") }
                .trim()
                .removePrefix("Bearer ")
                .removePrefix("bearer ")
                .trim()

            val cookieFromHeader = obj.optString("header")
                .ifBlank { obj.optString("cookie") }
                .trim()

            val cookieHeader = if (cookieFromHeader.isNotBlank()) {
                cookieFromHeader
            } else {
                val cookiesObj = obj.optJSONObject("cookies")
                if (cookiesObj != null) {
                    val pairs = mutableListOf<String>()
                    val keys = cookiesObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = cookiesObj.optString(k).trim()
                        if (k.isNotBlank() && v.isNotBlank()) pairs.add("$k=$v")
                    }
                    pairs.joinToString("; ")
                } else {
                    // Fallback: treat top-level non-meta keys as cookie map
                    val metaKeys = setOf("captured_at", "host", "auth_scheme", "auth_seen_on", "authorization", "token", "bearer")
                    val pairs = mutableListOf<String>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k !in metaKeys) {
                            val v = obj.optString(k).trim()
                            if (v.isNotBlank()) pairs.add("$k=$v")
                        }
                    }
                    pairs.joinToString("; ")
                }
            }

            require(cookieHeader.isNotBlank() || rawAuth.isNotBlank()) {
                "JSON 中未找到 Cookie (header/cookies) 或 Bearer Token (authorization)"
            }

            PortalCredentials(
                cookieHeader = cookieHeader,
                bearerToken = rawAuth,
                capturedAt = obj.optString("captured_at").ifBlank { currentTimestampString() },
                host = obj.optString("host").ifBlank { DEFAULT_HOST },
                authScheme = obj.optString("auth_scheme").ifBlank { "Bearer" },
                authSeenOn = obj.optString("auth_seen_on")
            )
        }
    }
}

/**
 * UI-safe, non-sensitive summary of stored credentials.
 * Contains ZERO secret values so credentials can never leak into Compose trees or logs.
 */
@Immutable
data class CredentialMetadata(
    val host: String = PortalCredentials.DEFAULT_HOST,
    val capturedAt: String = "",
    val hasCookie: Boolean = false,
    val hasBearer: Boolean = false,
    val cookieCount: Int = 0,
    val hasAspxAuthCookie: Boolean = false,
    val hasSessionIdCookie: Boolean = false,
    val bearerLength: Int = 0,
    val isJwtBearer: Boolean = false,
    val jwtAlgorithm: String? = null,
    val jwtExpiresAtMillis: Long? = null,
    val jwtIssuedAtMillis: Long? = null,
    val isLocallyExpired: Boolean = false,
    val remainingSummary: String? = null
)

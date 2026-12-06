package com.zhixu.app.data.vpn

import com.zhixu.app.data.auth.PortalCredentials
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Result of inspecting a plaintext HTTP request header block.
 */
data class HttpRequestInspection(
    val hostMatched: Boolean,
    val observedHost: String,
    val credentials: PortalCredentials?
)

/**
 * Strict target traffic filter for [PortalCaptureVpnService].
 *
 * Security & privacy rules:
 * - NEVER inspects HTTPS/TLS (port 443), UDP, DNS, or any non-HTTP traffic; all encrypted and
 *   unrelated traffic bypasses this filter completely and is forwarded transparently.
 * - Supports TWO safe matching modes:
 *   1. **Explicit host mode** (when a target host is provided): only inspects plaintext HTTP
 *      matching that host (and resolved target IPs when known).
 *   2. **Dynamic auto-discovery mode** (when no host is configured in open-source builds):
 *      only locks onto a plaintext HTTP host exhibiting the campus portal protocol signature
 *      (`.ASPXAUTH` / `ASP.NET_SessionId` or `/api/Sch/` & `/Schedule/Schedule/` + `Bearer`),
 *      then captures ONLY that discovered host's minimal credentials for the rest of the session.
 * - Extracts ONLY minimal `Authorization: Bearer ...`, `Cookie:` (portal session cookies), and
 *   `Set-Cookie:` headers, discarding bodies and never logging raw secret values.
 */
class TargetTrafficFilter(
    targetHost: String = PortalCredentials.DEFAULT_HOST,
    private val targetPort: Int = 80
) {
    private val configuredHost: String = PortalCredentials.normalizeHost(targetHost)
    private val configuredBareHost: String = configuredHost.substringBefore(":")
    private val configuredPort: Int = configuredHost.substringAfter(":", "").toIntOrNull() ?: targetPort
    private val isExplicitMode: Boolean = configuredHost.isNotEmpty()

    @Volatile
    private var discoveredHost: String = ""

    private val targetIps = ConcurrentHashMap.newKeySet<String>()

    fun currentMatchedHost(): String = configuredHost.ifEmpty { discoveredHost }

    fun reset() {
        discoveredHost = ""
        if (!isExplicitMode) {
            targetIps.clear()
        }
    }

    fun refreshTargetIps() {
        if (configuredBareHost.isEmpty()) return
        runCatching {
            val resolved = InetAddress.getAllByName(configuredBareHost)
            resolved.forEach { addr ->
                addr.hostAddress?.let { targetIps.add(it) }
            }
        }
    }

    fun registerKnownTargetIp(ip: String) {
        if (ip.isNotBlank()) targetIps.add(ip)
    }

    /**
     * Fast-path pre-filter: returns false immediately for HTTPS (443) or non-HTTP ports so
     * unrelated/encrypted traffic never enters HTTP header inspection.
     */
    fun isCandidatePlaintextHttp(dstIp: String, dstPort: Int): Boolean {
        if (dstPort == 443) return false
        return if (isExplicitMode) {
            dstPort == configuredPort && (targetIps.isEmpty() || dstIp in targetIps)
        } else {
            dstPort == 80 || dstPort == 8080
        }
    }

    /**
     * Backward-compatible wrapper returning `(hostMatched, extractedCredentials)`.
     */
    fun inspectHttpRequest(payload: ByteArray, length: Int = payload.size): Pair<Boolean, PortalCredentials?> {
        val result = inspectHttpRequestDetailed(payload, length)
        return result.hostMatched to result.credentials
    }

    /**
     * Inspects an outbound plaintext HTTP request header block.
     * Returns [HttpRequestInspection] with the observed host (if any), whether it matched the
     * target campus portal, and any extracted minimal [PortalCredentials].
     */
    fun inspectHttpRequestDetailed(payload: ByteArray, length: Int = payload.size): HttpRequestInspection {
        val headerText = extractHttpHeaderBlock(payload, length)
            ?: return HttpRequestInspection(false, "", null)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return HttpRequestInspection(false, "", null)

        val firstLine = lines[0]
        if (!HTTP_METHODS.any { firstLine.startsWith(it) }) {
            return HttpRequestInspection(false, "", null)
        }

        var observedHost = ""
        var authScheme = "Bearer"
        var bearerToken = ""
        var requestCookies = ""
        val requestPath = firstLine.split(" ").getOrNull(1).orEmpty()

        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf(':')
            if (sep <= 0) continue
            val name = line.substring(0, sep).trim()
            val value = line.substring(sep + 1).trim()

            when {
                name.equals("Host", ignoreCase = true) -> {
                    observedHost = PortalCredentials.normalizeHost(value)
                }

                name.equals("Authorization", ignoreCase = true) -> {
                    val parts = value.split(" ", limit = 2)
                    if (parts.size == 2 && parts[1].isNotBlank()) {
                        authScheme = parts[0].trim().ifBlank { "Bearer" }
                        bearerToken = parts[1].trim()
                    }
                }

                name.equals("Cookie", ignoreCase = true) -> {
                    if (value.isNotBlank()) {
                        requestCookies = value
                    }
                }
            }
        }

        if (observedHost.isEmpty()) {
            return HttpRequestInspection(false, "", null)
        }

        val observedBare = observedHost.substringBefore(":")
        val hostMatched = if (isExplicitMode) {
            observedHost.equals(configuredHost, ignoreCase = true) ||
                observedBare.equals(configuredBareHost, ignoreCase = true)
        } else {
            val locked = discoveredHost
            when {
                locked.isNotEmpty() && observedHost.equals(locked, ignoreCase = true) -> true
                matchesPortalRequestSignature(requestPath, requestCookies, bearerToken) -> {
                    discoveredHost = observedHost
                    true
                }
                else -> false
            }
        }

        if (!hostMatched) {
            return HttpRequestInspection(false, observedHost, null)
        }
        if (bearerToken.isEmpty() && requestCookies.isEmpty()) {
            return HttpRequestInspection(true, observedHost, null)
        }

        val resolvedHost = if (isExplicitMode) configuredHost else observedHost
        return HttpRequestInspection(
            hostMatched = true,
            observedHost = resolvedHost,
            credentials = PortalCredentials(
                cookieHeader = requestCookies,
                bearerToken = bearerToken,
                host = resolvedHost,
                authScheme = authScheme,
                authSeenOn = requestPath
            )
        )
    }

    /**
     * Inspects an inbound plaintext HTTP response header block and extracts `Set-Cookie` pairs.
     * In explicit mode, only call for confirmed target sessions. In auto-discovery mode, if
     * `Set-Cookie` carries `.ASPXAUTH=`, dynamically locks onto [sessionHost].
     */
    fun inspectHttpResponse(
        payload: ByteArray,
        length: Int = payload.size,
        sessionHost: String = "",
        alreadyConfirmedTarget: Boolean = true
    ): PortalCredentials? {
        val headerText = extractHttpHeaderBlock(payload, length) ?: return null
        val lines = headerText.split("\r\n")
        if (lines.isEmpty() || !lines[0].startsWith("HTTP/")) return null

        val cookiePairs = mutableListOf<String>()
        var hasAspxAuth = false
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf(':')
            if (sep <= 0) continue
            val name = line.substring(0, sep).trim()
            if (!name.equals("Set-Cookie", ignoreCase = true)) continue
            val pair = line.substring(sep + 1).substringBefore(";").trim()
            if (pair.contains("=")) {
                cookiePairs.add(pair)
                val cookieName = pair.substringBefore("=").trim()
                if (cookieName.equals(".ASPXAUTH", ignoreCase = true)) {
                    hasAspxAuth = true
                }
            }
        }

        if (cookiePairs.isEmpty()) return null

        val normalizedSessionHost = PortalCredentials.normalizeHost(sessionHost)
        val matched = when {
            alreadyConfirmedTarget -> true
            !isExplicitMode && hasAspxAuth && normalizedSessionHost.isNotEmpty() -> {
                discoveredHost = normalizedSessionHost
                true
            }
            else -> false
        }
        if (!matched) return null

        val resolvedHost = when {
            isExplicitMode -> configuredHost
            normalizedSessionHost.isNotEmpty() -> normalizedSessionHost
            else -> discoveredHost
        }

        return PortalCredentials(
            cookieHeader = cookiePairs.joinToString("; "),
            bearerToken = "",
            host = resolvedHost
        )
    }

    private fun extractHttpHeaderBlock(payload: ByteArray, length: Int): String? {
        val limit = length.coerceAtMost(payload.size).coerceAtMost(MAX_HEADER_SCAN_BYTES)
        if (limit < 12) return null
        var end = limit
        for (i in 0..(limit - 4)) {
            if (payload[i] == 13.toByte() && payload[i + 1] == 10.toByte() &&
                payload[i + 2] == 13.toByte() && payload[i + 3] == 10.toByte()
            ) {
                end = i
                break
            }
        }
        return String(payload, 0, end, Charsets.ISO_8859_1)
    }

    companion object {
        private const val MAX_HEADER_SCAN_BYTES = 8192
        private val HTTP_METHODS = listOf("GET ", "POST ", "PUT ", "HEAD ", "OPTIONS ", "DELETE ", "PATCH ")

        fun hasPortalPathSignature(path: String): Boolean {
            if (path.isBlank()) return false
            return path.contains("/api/Sch/", ignoreCase = true) ||
                path.contains("GetMyEvents", ignoreCase = true) ||
                path.contains("/Schedule/Schedule/", ignoreCase = true) ||
                path.contains("MyCalendar", ignoreCase = true)
        }

        fun hasAspxAuthCookie(cookieHeader: String): Boolean {
            if (cookieHeader.isBlank()) return false
            return cookieHeader.split(";").any { part ->
                part.substringBefore("=", "").trim().equals(".ASPXAUTH", ignoreCase = true)
            }
        }

        fun matchesPortalRequestSignature(
            path: String,
            cookieHeader: String,
            bearerToken: String
        ): Boolean {
            if (hasAspxAuthCookie(cookieHeader)) return true
            if (hasPortalPathSignature(path) && (bearerToken.isNotBlank() || cookieHeader.isNotBlank())) {
                return true
            }
            return false
        }
    }
}

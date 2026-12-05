package com.zhixu.app.data.vpn

import com.zhixu.app.data.auth.PortalCredentials
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Strict target traffic filter for [PortalCaptureVpnService].
 *
 * Security & privacy rules:
 * - ONLY inspects plaintext HTTP (port 80) destined for `portal.example.edu.cn` (matched by dynamically
 *   resolved host IPs AND/OR HTTP `Host: portal.example.edu.cn` request header).
 * - NEVER inspects HTTPS/TLS (port 443), UDP, DNS, or any unrelated third-party traffic; all
 *   non-target traffic bypasses this filter completely and is forwarded transparently.
 * - Extracts ONLY the minimal `Authorization: Bearer ...` and `Set-Cookie:` headers needed by
 *   `PacketCaptureManager`, discarding request/response bodies and never logging raw values.
 */
class TargetTrafficFilter(
    private val targetHost: String = PortalCredentials.DEFAULT_HOST,
    private val targetPort: Int = 80
) {
    private val targetIps = ConcurrentHashMap.newKeySet<String>()

    fun refreshTargetIps() {
        runCatching {
            val resolved = InetAddress.getAllByName(targetHost)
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
        if (dstPort != targetPort) return false
        return targetIps.isEmpty() || dstIp in targetIps
    }

    /**
     * Inspects an outbound plaintext HTTP request header block.
     * Returns a minimal [PortalCredentials] if this request targets [targetHost] and carries an
     * `Authorization` header (or `Cookie` header); returns null for any non-target host.
     */
    fun inspectHttpRequest(payload: ByteArray, length: Int = payload.size): Pair<Boolean, PortalCredentials?> {
        val headerText = extractHttpHeaderBlock(payload, length) ?: return false to null
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return false to null

        val firstLine = lines[0]
        if (!HTTP_METHODS.any { firstLine.startsWith(it) }) return false to null

        var hostMatched = false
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
                    val bareHost = value.substringBefore(":").trim()
                    if (bareHost.equals(targetHost, ignoreCase = true)) {
                        hostMatched = true
                    }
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

        if (!hostMatched) return false to null
        if (bearerToken.isEmpty() && requestCookies.isEmpty()) return true to null

        return true to PortalCredentials(
            cookieHeader = requestCookies,
            bearerToken = bearerToken,
            host = targetHost,
            authScheme = authScheme,
            authSeenOn = requestPath
        )
    }

    /**
     * Inspects an inbound plaintext HTTP response header block belonging to a confirmed
     * [targetHost] TCP session and extracts `Set-Cookie` pairs only.
     */
    fun inspectHttpResponse(payload: ByteArray, length: Int = payload.size): PortalCredentials? {
        val headerText = extractHttpHeaderBlock(payload, length) ?: return null
        val lines = headerText.split("\r\n")
        if (lines.isEmpty() || !lines[0].startsWith("HTTP/")) return null

        val cookiePairs = mutableListOf<String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf(':')
            if (sep <= 0) continue
            val name = line.substring(0, sep).trim()
            if (!name.equals("Set-Cookie", ignoreCase = true)) continue
            val pair = line.substring(sep + 1).substringBefore(";").trim()
            if (pair.contains("=")) {
                cookiePairs.add(pair)
            }
        }

        if (cookiePairs.isEmpty()) return null
        return PortalCredentials(
            cookieHeader = cookiePairs.joinToString("; "),
            bearerToken = "",
            host = targetHost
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
    }
}

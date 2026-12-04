package com.liquidglass.app.domain.auth

import org.json.JSONObject

data class JwtInfo(
    val algorithm: String?,
    val issuedAtMillis: Long?,
    val notBeforeMillis: Long?,
    val expiresAtMillis: Long?,
    val isExpired: Boolean,
    val remainingText: String?
)

/**
 * Pure Kotlin port of zx-portal-auth `cred-info.mjs` JWT lifecycle inspector.
 * Pure Kotlin Base64URL decoder ensures compatibility with both Android API 24+ and JVM tests.
 */
object JwtInspector {
    private val B64_LOOKUP = IntArray(128) { -1 }.apply {
        for (i in 0..25) {
            this['A'.code + i] = i
            this['a'.code + i] = i + 26
        }
        for (i in 0..9) {
            this['0'.code + i] = i + 52
        }
        this['+'.code] = 62
        this['-'.code] = 62
        this['/'.code] = 63
        this['_'.code] = 63
    }

    fun inspect(token: String, nowMillis: Long = System.currentTimeMillis()): JwtInfo? {
        val clean = token.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
        val parts = clean.split(".")
        if (parts.size != 3) return null

        return runCatching {
            val headerJson = JSONObject(decodeBase64Url(parts[0]))
            val payloadJson = JSONObject(decodeBase64Url(parts[1]))

            val alg = headerJson.optString("alg").takeIf { it.isNotBlank() }
            val iat = payloadJson.optLong("iat", -1L).takeIf { it > 0 }?.times(1000L)
            val nbf = payloadJson.optLong("nbf", -1L).takeIf { it > 0 }?.times(1000L)
            val exp = payloadJson.optLong("exp", -1L).takeIf { it > 0 }?.times(1000L)

            val expired = exp != null && exp <= nowMillis
            val remaining = exp?.let { formatRemaining(it - nowMillis) }

            JwtInfo(
                algorithm = alg,
                issuedAtMillis = iat,
                notBeforeMillis = nbf,
                expiresAtMillis = exp,
                isExpired = expired,
                remainingText = remaining
            )
        }.getOrNull()
    }

    internal fun decodeBase64Url(input: String): String {
        val s = input.trim().trimEnd('=')
        val out = ByteArray((s.length * 3) / 4)
        var outPos = 0
        var buffer = 0
        var bits = 0
        for (ch in s) {
            val code = ch.code
            if (code >= 128) continue
            val v = B64_LOOKUP[code]
            if (v < 0) continue
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (outPos < out.size) {
                    out[outPos++] = ((buffer shr bits) and 0xFF).toByte()
                }
            }
        }
        return String(out, 0, outPos, Charsets.UTF_8)
    }

    fun formatRemaining(deltaMillis: Long): String {
        if (deltaMillis <= 0L) return "已过期"
        var sec = deltaMillis / 1000L
        val days = sec / 86400L
        sec %= 86400L
        val hours = sec / 3600L
        sec %= 3600L
        val minutes = sec / 60L

        val parts = mutableListOf<String>()
        if (days > 0) parts.add("${days}天")
        if (hours > 0) parts.add("${hours}小时")
        if (minutes > 0 && days == 0L) parts.add("${minutes}分")
        if (parts.isEmpty()) parts.add("${sec}秒")
        return "剩余 ${parts.joinToString(" ")}"
    }
}

package com.zhixu.app.data.auth

import androidx.compose.runtime.Immutable
import com.zhixu.app.domain.auth.JwtInspector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class CaptureProgressSnapshot(
    val cookieCount: Int = 0,
    val hasAspxAuth: Boolean = false,
    val hasSessionId: Boolean = false,
    val hasBearerToken: Boolean = false,
    val isComplete: Boolean = false,
    val isLocallyExpired: Boolean = false,
    val detectedHost: String = ""
)

/**
 * Dedicated credential extraction & packet-data parser decoupled from both UI and socket transport.
 *
 * Security & privacy boundaries:
 * - Extracts ONLY the minimal portal session cookies (`.ASPXAUTH`, `ASP.NET_SessionId`) and
 *   `Authorization: Bearer` token belonging to the configured or dynamically discovered portal host.
 * - Ignores passwords, form bodies, and unrelated third-party traffic.
 * - Never writes captured values to logs; exposes only redacted [CaptureProgressSnapshot] to UI.
 * - Strictly separates packet capture completeness from server-side credential validity.
 */
class PacketCaptureManager(
    targetHost: String = PortalCredentials.DEFAULT_HOST
) {
    private val configuredHost: String = PortalCredentials.normalizeHost(targetHost)
    private val configuredBareHost: String = configuredHost.substringBefore(":")
    private val allowedCookieNames = setOf(".ASPXAUTH", "ASP.NET_SessionId")
    private val capturedCookies = ConcurrentHashMap<String, String>()
    @Volatile private var activeHost: String = configuredHost
    @Volatile private var capturedBearer: String = ""
    @Volatile private var capturedScheme: String = "Bearer"
    @Volatile private var capturedSeenOn: String = ""

    private val _snapshot = MutableStateFlow(CaptureProgressSnapshot(detectedHost = activeHost))
    val snapshot: StateFlow<CaptureProgressSnapshot> = _snapshot.asStateFlow()

    fun reset(overrideHost: String? = null) {
        capturedCookies.clear()
        capturedBearer = ""
        capturedScheme = "Bearer"
        capturedSeenOn = ""
        activeHost = PortalCredentials.normalizeHost(overrideHost ?: configuredHost)
        _snapshot.value = CaptureProgressSnapshot(detectedHost = activeHost)
    }

    /**
     * Ingests a captured [PortalCredentials] packet update emitted by the temporary loopback proxy
     * or TUN traffic filter, filters strictly to minimal required portal cookies & bearer token,
     * preserves the real observed host, updates the redacted UI snapshot, and returns a normalized
     * [PortalCredentials] plus completeness flag.
     */
    fun ingestProxyPacket(raw: PortalCredentials): Pair<PortalCredentials, Boolean>? {
        val incomingHost = PortalCredentials.normalizeHost(raw.host)
        if (configuredHost.isNotEmpty() && incomingHost.isNotEmpty()) {
            val incomingBare = incomingHost.substringBefore(":")
            val matchesConfigured = incomingHost.equals(configuredHost, ignoreCase = true) ||
                incomingBare.equals(configuredBareHost, ignoreCase = true)
            if (!matchesConfigured) {
                return null
            }
        }

        if (incomingHost.isNotEmpty()) {
            if (activeHost.isEmpty()) {
                activeHost = incomingHost
            } else if (!incomingHost.equals(activeHost, ignoreCase = true) &&
                !incomingHost.substringBefore(":").equals(activeHost.substringBefore(":"), ignoreCase = true)
            ) {
                // Once locked to a real campus portal host in this session, ignore unrelated hosts
                return null
            }
        }

        var changed = false

        // Parse & retain only required portal session cookies
        if (raw.cookieHeader.isNotBlank()) {
            raw.cookieHeader.split(";").forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val name = part.substring(0, idx).trim()
                    val value = part.substring(idx + 1).trim()
                    val isEssential = allowedCookieNames.any { it.equals(name, ignoreCase = true) }
                    if (isEssential && value.isNotEmpty() && capturedCookies[name] != value) {
                        capturedCookies[name] = value
                        changed = true
                    }
                }
            }
        }

        val cleanBearer = raw.bearerToken
            .trim()
            .removePrefix("Bearer ")
            .removePrefix("bearer ")
            .trim()
        if (cleanBearer.isNotEmpty() && cleanBearer != capturedBearer) {
            capturedBearer = cleanBearer
            capturedScheme = raw.authScheme.ifBlank { "Bearer" }
            capturedSeenOn = raw.authSeenOn
            changed = true
        }

        if (!changed) return null

        val resolvedHost = incomingHost.ifBlank { activeHost }
        val hasAspx = capturedCookies.keys.any { it.equals(".ASPXAUTH", ignoreCase = true) }
        val hasSess = capturedCookies.keys.any { it.equals("ASP.NET_SessionId", ignoreCase = true) }
        val hasBearer = capturedBearer.isNotBlank()
        val isComplete = hasBearer && (hasAspx || capturedCookies.isNotEmpty())
        val jwtExpired = if (hasBearer) JwtInspector.inspect(capturedBearer)?.isExpired == true else false

        _snapshot.value = CaptureProgressSnapshot(
            cookieCount = capturedCookies.size,
            hasAspxAuth = hasAspx,
            hasSessionId = hasSess,
            hasBearerToken = hasBearer,
            isComplete = isComplete,
            isLocallyExpired = jwtExpired,
            detectedHost = resolvedHost
        )

        val filteredCookieHeader = capturedCookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val normalized = PortalCredentials(
            cookieHeader = filteredCookieHeader,
            bearerToken = capturedBearer,
            host = resolvedHost,
            authScheme = capturedScheme,
            authSeenOn = capturedSeenOn
        )
        return normalized to isComplete
    }

    /**
     * Parses a fallback `cookies.json` payload without relying on the temporary proxy.
     */
    fun parseImportedJson(rawJson: String, fallbackHost: String = activeHost): Result<PortalCredentials> =
        PortalCredentials.parseFromJson(rawJson, fallbackHost = fallbackHost)

    /**
     * Builds a sanitized [PortalCredentials] from fallback manual host + Cookie + Bearer inputs.
     */
    fun buildManualCredentials(
        cookieHeader: String,
        bearerToken: String,
        host: String = activeHost
    ): Result<PortalCredentials> =
        runCatching {
            val cleanCookie = cookieHeader.trim()
            val cleanBearer = bearerToken.trim()
                .removePrefix("Bearer ")
                .removePrefix("bearer ")
                .trim()
            val cleanHost = PortalCredentials.normalizeHost(host).ifBlank { activeHost }
            require(cleanCookie.isNotEmpty() || cleanBearer.isNotEmpty()) {
                "请至少填写 Bearer Token 与 Cookie"
            }
            require(PortalCredentials.isUsableHost(cleanHost)) {
                "请填写有效的校园门户域名（不要使用示例占位域名）"
            }
            PortalCredentials(
                cookieHeader = cleanCookie,
                bearerToken = cleanBearer,
                host = cleanHost
            )
        }
}

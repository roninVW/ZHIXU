/*
 * Chaoxing encrypted credential vault reusing KeystoreCrypto (AES-256-GCM).
 * Cookie harvesting domains adapted from xuexitong-tool (Copyright (c) 2026 roninVW, MIT License).
 */
package com.zhixu.app.data.homework

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.WebView
import com.zhixu.app.data.auth.KeystoreCrypto
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

/**
 * Encrypts and persists the Chaoxing (学习通) session Cookie at rest using the app's existing
 * Android Keystore AES-256-GCM helper ([KeystoreCrypto]).
 *
 * Security invariants:
 * - Raw cookie values are NEVER written in plaintext to disk or logged.
 * - Cookies are strictly scoped to Chaoxing domains (`chaoxing.com` and subdomains) and NEVER
 *   injected into or sent to unrelated third-party domains.
 * - Supports synchronous/callback-barrier injection into Android [CookieManager] before
 *   [WebView.loadUrl] so WebView pages never race ahead of cookie persistence.
 */
class ChaoxingCookieVault(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveCookie(rawCookie: String) {
        val cleaned = normalizeCookie(rawCookie)
        if (cleaned.isBlank()) {
            clear()
            return
        }
        sharedCachedCookie = cleaned
        val encrypted = KeystoreCrypto.encrypt(cleaned.toByteArray(Charsets.UTF_8))
        val b64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit()
            .putString(KEY_COOKIE_ENC, b64)
            .putLong(KEY_SAVED_AT, System.currentTimeMillis())
            .apply()
    }

    /**
     * Merges updated cookie pairs harvested from WebView back into the encrypted vault without
     * losing previously valid auth keys.
     */
    fun mergeFromWebViewIfAuthenticated(): Boolean {
        val harvested = runCatching { harvestFromWebView() }.getOrDefault("")
        if (harvested.isBlank() || !hasAuthCookieKeys(harvested)) return false
        val merged = mergeCookieStrings(getCookie(), harvested)
        if (merged != getCookie()) {
            saveCookie(merged)
            return true
        }
        return false
    }

    fun getCookie(): String {
        sharedCachedCookie?.let { return it }
        val b64 = prefs.getString(KEY_COOKIE_ENC, null) ?: return ""
        return runCatching {
            val raw = Base64.decode(b64, Base64.NO_WRAP)
            val decrypted = String(KeystoreCrypto.decrypt(raw), Charsets.UTF_8)
            sharedCachedCookie = decrypted
            decrypted
        }.getOrElse {
            clear()
            ""
        }
    }

    fun hasCookie(): Boolean = getCookie().isNotBlank()

    fun savedAtMillis(): Long = prefs.getLong(KEY_SAVED_AT, 0L)

    fun clear() {
        sharedCachedCookie = null
        prefs.edit().clear().apply()
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }

    companion object {
        private const val PREFS_NAME = "chaoxing_cookie_vault_v1"
        private const val KEY_COOKIE_ENC = "cookie_enc"
        private const val KEY_SAVED_AT = "saved_at"
        private const val COOKIE_MAX_AGE_SECONDS = 30 * 24 * 3600 // 30 days

        @Volatile
        private var sharedCachedCookie: String? = null

        const val LOGIN_URL =
            "https://passport2.chaoxing.com/login?fid=&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com"

        /**
         * Complete set of Chaoxing origins across passport, portal, homework, preview, and schedule.
         * Explicitly covers `mooc1.chaoxing.com`, `mooc.chaoxing.com`, and `chaoxing.com`.
         */
        val CHAOXING_HOSTS = listOf(
            "https://chaoxing.com",
            "https://mooc.chaoxing.com",
            "https://mooc1.chaoxing.com",
            "https://mooc1-1.chaoxing.com",
            "https://mooc1-2.chaoxing.com",
            "https://mooc1-api.chaoxing.com",
            "https://mooc2-ans.chaoxing.com",
            "https://cs-ans.chaoxing.com",
            "https://pan-yz.chaoxing.com",
            "https://p.ananas.chaoxing.com",
            "https://s3.ananas.chaoxing.com",
            "https://d0.ananas.chaoxing.com",
            "https://fanya.chaoxing.com",
            "https://i.chaoxing.com",
            "https://kb.chaoxing.com",
            "https://passport2.chaoxing.com",
            "https://mobilelearn.chaoxing.com"
        )

        /**
         * Strict domain guard: returns true ONLY for `chaoxing.com` and its subdomains.
         * Ensures Chaoxing cookies are NEVER attached to or injected for unrelated domains.
         */
        fun isChaoxingUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val host = runCatching { URI(url.trim()).host?.lowercase() }.getOrNull().orEmpty()
            return host == "chaoxing.com" || host.endsWith(".chaoxing.com")
        }

        /**
         * Returns true when an HTTP client may attach Chaoxing cookies to [url]:
         * strictly Chaoxing domains (plus loopback 127.0.0.1/localhost for local unit tests).
         */
        fun isAllowedCookieTarget(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val host = runCatching { URI(url.trim()).host?.lowercase() }.getOrNull().orEmpty()
            if (host == "chaoxing.com" || host.endsWith(".chaoxing.com")) return true
            return host == "127.0.0.1" || host == "localhost"
        }

        /**
         * Builds the list of `(originUrl, setCookieHeader)` directives to inject into [CookieManager]
         * for [cookie]. Includes both wildcard `Domain=.chaoxing.com` and host-scoped entries
         * with `Path=/; Secure; Max-Age=...` so redirects across `mooc1.chaoxing.com`,
         * `mooc.chaoxing.com`, `chaoxing.com`, `mooc2-ans.chaoxing.com`, etc. preserve auth.
         */
        fun buildWebViewCookieDirectives(
            cookie: String,
            extraTargetUrl: String? = null
        ): List<Pair<String, String>> {
            val normalized = normalizeCookie(cookie)
            if (normalized.isBlank()) return emptyList()
            val pairs = normalized.split(";")
                .map { it.trim() }
                .filter { part ->
                    val eq = part.indexOf('=')
                    eq > 0 && part.substring(0, eq).trim().isNotEmpty()
                }
            if (pairs.isEmpty()) return emptyList()

            val targetOrigins = LinkedHashSet<String>(CHAOXING_HOSTS)
            if (!extraTargetUrl.isNullOrBlank() && isChaoxingUrl(extraTargetUrl)) {
                runCatching {
                    val uri = URI(extraTargetUrl)
                    val host = uri.host
                    if (!host.isNullOrBlank()) {
                        targetOrigins.add("https://$host")
                    }
                }
            }

            val directives = ArrayList<Pair<String, String>>(pairs.size * (targetOrigins.size + 1))
            // 1. Wildcard `.chaoxing.com` cookie with SameSite=None; Secure so cross-subdomain
            //    preview iframes (mooc1 -> cs-ans / s3.ananas / pan-yz) always send auth cookies!
            for (pair in pairs) {
                directives.add(
                    "https://chaoxing.com" to "$pair; Domain=.chaoxing.com; Path=/; Secure; SameSite=None; Max-Age=$COOKIE_MAX_AGE_SECONDS"
                )
            }
            // 2. Host-scoped cookies on every primary Chaoxing origin for strict host-only lookups
            for (origin in targetOrigins) {
                for (pair in pairs) {
                    directives.add(
                        origin to "$pair; Path=/; Secure; SameSite=None; Max-Age=$COOKIE_MAX_AGE_SECONDS"
                    )
                }
            }
            return directives
        }

        /**
         * Harvests and merges non-duplicate cookie pairs across all Chaoxing subdomains from WebView.
         */
        fun harvestFromWebView(): String {
            val cm = CookieManager.getInstance()
            cm.flush()
            val merged = LinkedHashMap<String, String>()
            for (host in CHAOXING_HOSTS) {
                val raw = cm.getCookie(host) ?: continue
                for (part in raw.split(";")) {
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    val k = part.substring(0, eq).trim()
                    val v = part.substring(eq + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        merged[k] = v
                    }
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun hasAuthCookieKeys(cookie: String): Boolean {
            val lower = cookie.lowercase()
            return lower.contains("_uid=") ||
                lower.contains("uid=") ||
                (lower.contains("fid=") && lower.contains("uf=")) ||
                lower.contains("vc3=")
        }

        /**
         * Best-effort fire-and-forget injection (e.g. immediately after login capture).
         */
        fun injectIntoWebView(cookie: String, extraTargetUrl: String? = null) {
            injectIntoWebViewAndThen(
                webView = null,
                cookie = cookie,
                extraTargetUrl = extraTargetUrl,
                onComplete = {}
            )
        }

        /**
         * Injects stored Chaoxing cookies into Android [CookieManager] with proper Domain/Path/Secure
         * attributes, waits for EVERY asynchronous `setCookie` callback to finish, flushes to disk,
         * and ONLY THEN invokes [onComplete] on the main thread before calling `WebView.loadUrl()`.
         */
        fun injectIntoWebViewAndThen(
            webView: WebView?,
            cookie: String,
            extraTargetUrl: String? = null,
            onComplete: () -> Unit
        ) {
            val mainHandler = Handler(Looper.getMainLooper())
            fun finishOnMain() {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    onComplete()
                } else {
                    mainHandler.post(onComplete)
                }
            }

            val directives = buildWebViewCookieDirectives(cookie, extraTargetUrl)
            if (directives.isEmpty()) {
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    if (webView != null) cm.setAcceptThirdPartyCookies(webView, true)
                }
                finishOnMain()
                return
            }

            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                if (webView != null) {
                    cm.setAcceptThirdPartyCookies(webView, true)
                }
                val remaining = AtomicInteger(directives.size)
                for ((origin, header) in directives) {
                    cm.setCookie(origin, header) {
                        if (remaining.decrementAndGet() == 0) {
                            runCatching { cm.flush() }
                            finishOnMain()
                        }
                    }
                }
            }.onFailure {
                finishOnMain()
            }
        }

        fun mergeCookieStrings(base: String, updates: String): String {
            val merged = LinkedHashMap<String, String>()
            fun ingest(raw: String) {
                val cleaned = normalizeCookie(raw)
                for (part in cleaned.split(";")) {
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    val k = part.substring(0, eq).trim()
                    val v = part.substring(eq + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        merged[k] = v
                    }
                }
            }
            ingest(base)
            ingest(updates)
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun normalizeCookie(raw: String): String {
            val cleaned = raw.trim()
                .removePrefix("Cookie:")
                .removePrefix("cookie:")
                .replace("\r", "")
                .replace("\n", "; ")
                .trim()
            val merged = LinkedHashMap<String, String>()
            for (part in cleaned.split(";")) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty() && !k.equals("path", ignoreCase = true) &&
                    !k.equals("domain", ignoreCase = true) &&
                    !k.equals("expires", ignoreCase = true) &&
                    !k.equals("max-age", ignoreCase = true) &&
                    !k.equals("samesite", ignoreCase = true)
                ) {
                    merged[k] = v
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /** Safe redacted summary for UI display or diagnostics (never exposes raw secrets). */
        fun redactedSummary(cookie: String): String {
            if (cookie.isBlank()) return "未登录"
            val keys = cookie.split(";")
                .mapNotNull { it.substringBefore('=', "").trim().takeIf(String::isNotEmpty) }
                .distinct()
            val hasUid = keys.any { it.equals("_uid", ignoreCase = true) || it.equals("UID", ignoreCase = true) }
            return if (hasUid) "已授权（${keys.size} 项会话凭据）" else "已保存 ${keys.size} 项 Cookie"
        }
    }
}

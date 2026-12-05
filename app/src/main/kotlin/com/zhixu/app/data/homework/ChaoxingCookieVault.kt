/*
 * Chaoxing encrypted credential vault reusing KeystoreCrypto (AES-256-GCM).
 * Cookie harvesting domains adapted from xuexitong-tool (Copyright (c) 2026 roninVW, MIT License).
 */
package com.zhixu.app.data.homework

import android.content.Context
import android.util.Base64
import android.webkit.CookieManager
import com.zhixu.app.data.auth.KeystoreCrypto

/**
 * Encrypts and persists the Chaoxing (学习通) session Cookie at rest using the app's existing
 * Android Keystore AES-256-GCM helper ([KeystoreCrypto]).
 *
 * Security invariants:
 * - Raw cookie values are NEVER written in plaintext to disk or logged.
 * - Supports harvesting cookies across all 7 Chaoxing subdomains after in-app WebView login
 *   and re-injecting them into [CookieManager] before opening detail/answer pages.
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

        @Volatile
        private var sharedCachedCookie: String? = null

        const val LOGIN_URL =
            "https://passport2.chaoxing.com/login?fid=&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com"

        val CHAOXING_HOSTS = listOf(
            "https://chaoxing.com",
            "https://i.chaoxing.com",
            "https://kb.chaoxing.com",
            "https://mooc1-1.chaoxing.com",
            "https://mooc1.chaoxing.com",
            "https://mooc1-api.chaoxing.com",
            "https://mooc2-ans.chaoxing.com",
            "https://passport2.chaoxing.com",
            "https://mobilelearn.chaoxing.com"
        )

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
                lower.contains("fid=") && lower.contains("uf=") ||
                lower.contains("vc3=")
        }

        /**
         * Injects stored session cookie pairs into Android's [CookieManager] for all Chaoxing domains
         * so in-app WebView pages open directly in the authenticated session.
         */
        fun injectIntoWebView(cookie: String) {
            if (cookie.isBlank()) return
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                val pairs = cookie.split(";").map { it.trim() }.filter { it.contains('=') }
                for (host in CHAOXING_HOSTS) {
                    for (pair in pairs) {
                        cm.setCookie(host, "$pair; Path=/")
                    }
                }
                cm.flush()
            }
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
                if (k.isNotEmpty()) {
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

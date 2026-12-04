package com.liquidglass.app.data.hitokoto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

/**
 * Official Hitokoto (一言) JSON API client & cache repository.
 * Reference: https://developer.hitokoto.cn/sentence/
 *
 * Guarantees:
 * - Strictly asynchronous on [Dispatchers.IO] with bounded timeouts.
 * - Parses `hitokoto`, `from`, `from_who`, `id`, `type` cleanly and guards against null/malformed payloads.
 * - Maintains an in-memory prefetch queue + persisted last-valid quote so network failures never
 *   leave the top area blank or flickering, and page switches never trigger redundant API calls.
 */
class HitokotoRepository(
    private val settingsStore: HitokotoSettingsStore? = null,
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = defaultClient(),
    private val minNetworkIntervalMs: Long = 1_200L
) {
    private val mutex = Mutex()
    private val prefetchedQueue = ArrayDeque<HitokotoQuote>()
    private val recentHistory = ArrayDeque<HitokotoQuote>()
    private var lastFetchTimeMs: Long = 0L

    fun cachedInitialQuote(): HitokotoQuote? =
        settingsStore?.loadLastQuote() ?: FALLBACK_QUOTES.firstOrNull()

    /**
     * Fetches one quote from the official Hitokoto JSON API on [Dispatchers.IO].
     * Returns null on timeout, non-2xx status, or empty/invalid payload.
     */
    suspend fun fetchFromNetwork(): HitokotoQuote? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(endpointUrl)
                .header("Accept", "application/json")
                .header("User-Agent", "ZHIXU-Android/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                parseQuoteJson(body)
            }
        }.getOrNull()
    }

    /**
     * Returns the next quote for initial display or manual click switching:
     * - Consumes from prefetch cache first when available for zero-latency switch feel.
     * - Enforces [minNetworkIntervalMs] cooldown to prevent request pile-up on rapid taps.
     * - Falls back gracefully to history/cache if network is unavailable (never returning blank!).
     */
    suspend fun nextQuote(currentQuote: HitokotoQuote?): HitokotoQuote? = mutex.withLock {
        // 1. Try buffered prefetch queue first (skipping identical quote)
        while (prefetchedQueue.isNotEmpty()) {
            val candidate = prefetchedQueue.removeFirst()
            if (candidate.text != currentQuote?.text) {
                rememberQuoteLocked(candidate)
                return@withLock candidate
            }
        }

        // 2. Fetch fresh quote from official API if cooldown permits
        val now = System.currentTimeMillis()
        if (now - lastFetchTimeMs >= minNetworkIntervalMs) {
            lastFetchTimeMs = now
            val fetched = fetchFromNetwork()
            if (fetched != null && fetched.text.isNotBlank()) {
                if (fetched.text != currentQuote?.text) {
                    rememberQuoteLocked(fetched)
                    return@withLock fetched
                }
            }
        }

        // 3. Offline / cooldown fallback: rotate cached history or curated fallback (never blank)
        val pool = (recentHistory.toList() + FALLBACK_QUOTES).distinctBy { it.text }
        val nextFallback = pool.firstOrNull { it.text != currentQuote?.text } ?: currentQuote ?: FALLBACK_QUOTES.first()
        rememberQuoteLocked(nextFallback)
        nextFallback
    }

    /** Quietly prefetches up to 2 quotes in the background so the next manual tap is instantaneous. */
    suspend fun prefetchIfNeeded() {
        val needPrefetch = mutex.withLock {
            prefetchedQueue.size < 2 && (System.currentTimeMillis() - lastFetchTimeMs) >= minNetworkIntervalMs
        }
        if (!needPrefetch) return
        val fetched = fetchFromNetwork() ?: return
        mutex.withLock {
            lastFetchTimeMs = System.currentTimeMillis()
            if (prefetchedQueue.none { it.text == fetched.text }) {
                prefetchedQueue.addLast(fetched)
            }
        }
    }

    private fun rememberQuoteLocked(quote: HitokotoQuote) {
        settingsStore?.saveLastQuote(quote)
        if (recentHistory.none { it.text == quote.text }) {
            recentHistory.addLast(quote)
            while (recentHistory.size > 12) recentHistory.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://v1.hitokoto.cn/?encode=json"

        val FALLBACK_QUOTES = listOf(
            HitokotoQuote(
                id = "fallback_1",
                text = "凡是过往，皆为序章。",
                from = "暴风雨",
                fromWho = "莎士比亚",
                type = "d"
            ),
            HitokotoQuote(
                id = "fallback_2",
                text = "山有木兮木有枝，心悦君兮君不知。",
                from = "越人歌",
                fromWho = "",
                type = "i"
            ),
            HitokotoQuote(
                id = "fallback_3",
                text = "星光不问赶路人，时光不负有心人。",
                from = "大冰",
                fromWho = "",
                type = "k"
            )
        )

        fun parseQuoteJson(rawJson: String): HitokotoQuote? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = JSONObject(trimmed)
                val text = obj.optString("hitokoto", "")
                    .replace(Regex("""[\r\n]+"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (text.isEmpty()) return@runCatching null
                val from = obj.optString("from", "").takeUnless { it.equals("null", ignoreCase = true) }.orEmpty().trim()
                val fromWho = obj.optString("from_who", "").takeUnless { it.equals("null", ignoreCase = true) }.orEmpty().trim()
                val id = obj.optString("uuid", "").ifBlank { obj.optString("id", "") }
                val type = obj.optString("type", "")
                HitokotoQuote(
                    id = id,
                    text = text,
                    from = from,
                    fromWho = fromWho,
                    type = type
                )
            }.getOrNull()
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}

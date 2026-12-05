package com.zhixu.app.data.hitokoto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit

sealed class HitokotoFetchResult {
    data class Success(val quote: HitokotoQuote) : HitokotoFetchResult()
    data class Failure(val reason: String) : HitokotoFetchResult()
}

/**
 * Official Hitokoto (一言) JSON API client & cache repository.
 * Reference: https://developer.hitokoto.cn/sentence/
 *
 * Guarantees:
 * - Strictly asynchronous on [Dispatchers.IO] with bounded timeouts.
 * - Parses `hitokoto`, `from`, `from_who`, `id`, `type` cleanly and guards against null/malformed payloads.
 * - Supports explicit two-phase quote switching via [fetchForSwitch]: returns [HitokotoFetchResult.Success]
 *   on valid fresh/prefetched quote and [HitokotoFetchResult.Failure] on real network failure so the
 *   state machine can restore the previous valid quote with a clear hint instead of hanging blank.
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
     * Fetches the next quote for an explicit manual or automatic two-phase switch:
     * 1. Uses a buffered pre-fetched real API quote if one differs from [currentQuote].
     * 2. Otherwise requests the official Hitokoto API on [Dispatchers.IO].
     * 3. On network/parse failure, returns [HitokotoFetchResult.Failure] (never silently fabricating
     *    a duplicate or returning blank) so the caller can gracefully restore [currentQuote] & inform user.
     */
    suspend fun fetchForSwitch(currentQuote: HitokotoQuote?): HitokotoFetchResult = mutex.withLock {
        while (prefetchedQueue.isNotEmpty()) {
            val candidate = prefetchedQueue.removeFirst()
            if (candidate.text != currentQuote?.text) {
                rememberQuoteLocked(candidate)
                return@withLock HitokotoFetchResult.Success(candidate)
            }
        }

        lastFetchTimeMs = System.currentTimeMillis()
        val fetched = fetchFromNetwork()
        if (fetched != null && fetched.text.isNotBlank()) {
            rememberQuoteLocked(fetched)
            return@withLock HitokotoFetchResult.Success(fetched)
        }

        HitokotoFetchResult.Failure("网络暂不可用，已保留当前一言")
    }

    /**
     * Backward-compatible quote fetcher with offline history/fallback rotation (used on cold startup
     * when no quote exists yet so the strip is never blank).
     */
    suspend fun nextQuote(currentQuote: HitokotoQuote?): HitokotoQuote? = mutex.withLock {
        while (prefetchedQueue.isNotEmpty()) {
            val candidate = prefetchedQueue.removeFirst()
            if (candidate.text != currentQuote?.text) {
                rememberQuoteLocked(candidate)
                return@withLock candidate
            }
        }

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

        val pool = (recentHistory.toList() + FALLBACK_QUOTES).distinctBy { it.text }
        val nextFallback = pool.firstOrNull { it.text != currentQuote?.text } ?: currentQuote ?: FALLBACK_QUOTES.first()
        rememberQuoteLocked(nextFallback)
        nextFallback
    }

    /** Quietly prefetches 1 quote in the background so the next switch is responsive without burst load. */
    suspend fun prefetchIfNeeded() {
        val needPrefetch = mutex.withLock {
            prefetchedQueue.size < 1 && (System.currentTimeMillis() - lastFetchTimeMs) >= minNetworkIntervalMs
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
                fromWho = "佚名",
                type = "i"
            ),
            HitokotoQuote(
                id = "fallback_3",
                text = "星光不问赶路人，时光不负有心人。",
                from = "大冰",
                fromWho = "大冰",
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

/*
 * Ported and extended from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.data.homework

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ChaoxingHttpResponse(
    val code: Int,
    val finalUrl: String,
    val body: String,
    val contentType: String = "",
    val contentDisposition: String = "",
    val contentLength: Long = -1L
)

class ChaoxingAuthExpiredException(message: String = "学习通登录已过期") : IOException(message)

/**
 * Dedicated OkHttp client for Chaoxing (学习通) requests.
 * Runs strictly off the main thread on [Dispatchers.IO], supports authenticated HTML/JSON fetches
 * and authenticated binary image downloads (for question stems containing protected Chaoxing images).
 */
class ChaoxingHttp(
    private val cookieProvider: () -> String,
    private val client: OkHttpClient = defaultClient()
) {

    suspend fun get(
        url: String,
        referer: String = DEFAULT_REFERER,
        mobileUa: Boolean = true
    ): ChaoxingHttpResponse = withContext(Dispatchers.IO) {
        val cookie = cookieProvider().trim()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", if (mobileUa) MOBILE_UA else DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/json,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", referer)
        if (cookie.isNotEmpty() && ChaoxingCookieVault.isAllowedCookieTarget(url)) {
            builder.header("Cookie", cookie)
        }
        client.newCall(builder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            ChaoxingHttpResponse(
                code = resp.code,
                finalUrl = resp.request.url.toString(),
                body = body,
                contentType = resp.header("Content-Type").orEmpty(),
                contentDisposition = resp.header("Content-Disposition").orEmpty(),
                contentLength = resp.body?.contentLength() ?: -1L
            )
        }
    }

    /**
     * Creates a cancellable OkHttp [Call] carrying current Chaoxing Cookie and Referer headers
     * for streaming binary downloads (never logs Cookie/Authorization headers).
     */
    fun newDownloadCall(
        url: String,
        referer: String = DEFAULT_REFERER,
        mobileUa: Boolean = false
    ): Call {
        val cookie = cookieProvider().trim()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", if (mobileUa) MOBILE_UA else DESKTOP_UA)
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .header("Referer", referer)
        if (cookie.isNotEmpty() && ChaoxingCookieVault.isAllowedCookieTarget(url)) {
            builder.header("Cookie", cookie)
        }
        return client.newCall(builder.build())
    }

    /**
     * Executes a lightweight HEAD request (falling back to ranged GET if HEAD is unsupported)
     * to inspect response metadata without downloading large binaries into memory.
     */
    suspend fun probe(
        url: String,
        referer: String = DEFAULT_REFERER
    ): ChaoxingHttpResponse = withContext(Dispatchers.IO) {
        val cookie = cookieProvider().trim()
        val headBuilder = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", referer)
        if (cookie.isNotEmpty() && ChaoxingCookieVault.isAllowedCookieTarget(url)) {
            headBuilder.header("Cookie", cookie)
        }
        runCatching {
            client.newCall(headBuilder.build()).execute().use { resp ->
                if (resp.code in 200..399) {
                    return@withContext ChaoxingHttpResponse(
                        code = resp.code,
                        finalUrl = resp.request.url.toString(),
                        body = "",
                        contentType = resp.header("Content-Type").orEmpty(),
                        contentDisposition = resp.header("Content-Disposition").orEmpty(),
                        contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    )
                }
            }
        }
        // Fallback: small GET inspect (HTML pages or servers disallowing HEAD)
        get(url, referer = referer, mobileUa = false)
    }

    fun isHtmlContentType(contentType: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        return ct.contains("text/html") || ct.contains("application/xhtml")
    }

    suspend fun getBytes(
        url: String,
        referer: String = DEFAULT_REFERER,
        maxBytes: Int = 8 * 1024 * 1024
    ): ByteArray? = withContext(Dispatchers.IO) {
        val cookie = cookieProvider().trim()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_UA)
            .header("Accept", "image/*,*/*;q=0.8")
            .header("Referer", referer)
        if (cookie.isNotEmpty() && ChaoxingCookieVault.isAllowedCookieTarget(url)) {
            builder.header("Cookie", cookie)
        }
        runCatching {
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val len = resp.body?.contentLength() ?: -1L
                if (len > maxBytes) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.size > maxBytes) null else bytes
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_REFERER = "https://mooc1-api.chaoxing.com/"
        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun defaultClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 6
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(32, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addNetworkInterceptor { chain ->
                    val req = chain.request()
                    val sanitized = if (req.header("Cookie") != null &&
                        !ChaoxingCookieVault.isAllowedCookieTarget(req.url.toString())
                    ) {
                        req.newBuilder().removeHeader("Cookie").build()
                    } else {
                        req
                    }
                    chain.proceed(sanitized)
                }
                .build()
        }
    }
}

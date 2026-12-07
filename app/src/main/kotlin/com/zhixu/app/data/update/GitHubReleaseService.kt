package com.zhixu.app.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class GitHubReleaseFetchResult {
    data class Success(
        val release: GitHubRelease,
        val rawJson: String,
        val etag: String?
    ) : GitHubReleaseFetchResult()

    data object NotModified : GitHubReleaseFetchResult()
    data object NoRelease : GitHubReleaseFetchResult()
    data class RateLimited(val message: String) : GitHubReleaseFetchResult()
    data class NetworkError(val message: String) : GitHubReleaseFetchResult()
    data class InvalidResponse(val message: String) : GitHubReleaseFetchResult()
}

/**
 * Dedicated OkHttp client for GitHub Releases REST API (`roninVW/ZHIXU`).
 * - Public repository: NEVER embeds any GitHub token or secret inside the APK.
 * - Supports HTTP `ETag` / `If-None-Match` conditional caching to conserve GitHub API rate limits.
 * - Runs strictly on [Dispatchers.IO] with bounded connect/read/call timeouts.
 */
class GitHubReleaseService(
    private val latestReleaseApiUrl: String = UpdateChannel.GITHUB.latestReleaseApiUrl,
    private val client: OkHttpClient = defaultClient(),
    private val requireHttps: Boolean = true
) : ReleaseFetchService {

    override val channel: UpdateChannel = UpdateChannel.GITHUB

    override suspend fun fetchLatestRelease(cachedEtag: String?): GitHubReleaseFetchResult =
        withContext(Dispatchers.IO) {
            if (requireHttps && !latestReleaseApiUrl.startsWith("https://", ignoreCase = true)) {
                return@withContext GitHubReleaseFetchResult.InvalidResponse("GitHub 更新地址必须使用 HTTPS")
            }
            val reqBuilder = Request.Builder()
                .url(latestReleaseApiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "ZHIXU-Android-Updater")
            if (!cachedEtag.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", cachedEtag)
            }

            try {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    when {
                        resp.code == 304 -> GitHubReleaseFetchResult.NotModified
                        resp.code == 404 -> GitHubReleaseFetchResult.NoRelease
                        resp.code == 403 || resp.code == 429 -> {
                            val remaining = resp.header("X-RateLimit-Remaining")
                            val msg = if (remaining == "0" || resp.code == 429) {
                                "GitHub API 请求受限，请稍后再试或直接前往 Release 页面查看"
                            } else {
                                "GitHub API 拒绝访问（HTTP ${resp.code}）"
                            }
                            GitHubReleaseFetchResult.RateLimited(msg)
                        }
                        !resp.isSuccessful -> {
                            GitHubReleaseFetchResult.NetworkError("检查更新失败（HTTP ${resp.code}）")
                        }
                        else -> {
                            val raw = resp.body?.string().orEmpty()
                            val parsed = parseReleaseJson(raw)
                                ?: return@use GitHubReleaseFetchResult.InvalidResponse("GitHub Release 返回数据格式异常")
                            GitHubReleaseFetchResult.Success(
                                release = parsed,
                                rawJson = raw,
                                etag = resp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                            )
                        }
                    }
                }
            } catch (_: IOException) {
                GitHubReleaseFetchResult.NetworkError("网络连接失败，请检查网络后重试")
            } catch (e: Exception) {
                GitHubReleaseFetchResult.InvalidResponse(e.message ?: "解析版本信息失败")
            }
        }

    override suspend fun fetchTextAsset(downloadUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = downloadUrl.trim()
            if (requireHttps && !cleanUrl.startsWith("https://", ignoreCase = true)) {
                throw IOException("GitHub 清单地址必须使用 HTTPS")
            }
            val req = Request.Builder()
                .url(cleanUrl)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", "ZHIXU-Android-Updater")
                .build()
            client.newCall(req).execute().use { resp ->
                if (requireHttps && !resp.request.url.isHttps) {
                    throw IOException("GitHub 清单重定向地址非 HTTPS，已拒绝访问")
                }
                if (!resp.isSuccessful) {
                    throw IOException("获取版本元数据失败（HTTP ${resp.code}）")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    throw IOException("版本元数据地址返回了网页而非 JSON 文件")
                }
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) throw IOException("版本元数据文件为空")
                body
            }
        }
    }

    override fun parseCachedReleaseJson(rawJson: String): GitHubRelease? = parseReleaseJson(rawJson)

    companion object {
        const val OWNER = "roninVW"
        const val REPO = "ZHIXU"
        val REPO_PAGE_URL: String get() = UpdateChannel.GITHUB.repoPageUrl
        val RELEASES_PAGE_URL: String get() = UpdateChannel.GITHUB.releasesPageUrl
        val LATEST_RELEASE_API: String get() = UpdateChannel.GITHUB.latestReleaseApiUrl

        fun parseReleaseJson(rawJson: String): GitHubRelease? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = JSONObject(trimmed)
                val tagName = obj.optString("tag_name", "").trim()
                val htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL).trim()
                    .ifBlank { RELEASES_PAGE_URL }
                val name = obj.optString("name", "").trim().ifBlank { tagName }
                val body = obj.optString("body", "").trim()
                val publishedAt = obj.optString("published_at", "").trim()
                val prerelease = obj.optBoolean("prerelease", false)
                val draft = obj.optBoolean("draft", false)

                val assetsArr = obj.optJSONArray("assets")
                val assets = buildList {
                    if (assetsArr != null) {
                        for (i in 0 until assetsArr.length()) {
                            val a = assetsArr.optJSONObject(i) ?: continue
                            val aName = a.optString("name", "").trim()
                            val aUrl = a.optString("browser_download_url", "").trim()
                            val aSize = a.optLong("size", -1L)
                            val aType = a.optString("content_type", "").trim()
                            val aDigest = a.optString("digest", "").trim().takeIf {
                                it.isNotEmpty() && !it.equals("null", ignoreCase = true)
                            }
                            if (aName.isNotEmpty() && aUrl.isNotEmpty()) {
                                add(
                                    GitHubReleaseAsset(
                                        name = aName,
                                        browserDownloadUrl = aUrl,
                                        size = aSize,
                                        contentType = aType,
                                        digest = aDigest
                                    )
                                )
                            }
                        }
                    }
                }
                GitHubRelease(
                    tagName = tagName,
                    name = name,
                    body = body,
                    htmlUrl = htmlUrl,
                    publishedAt = publishedAt,
                    prerelease = prerelease,
                    draft = draft,
                    assets = assets
                )
            }.getOrNull()
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

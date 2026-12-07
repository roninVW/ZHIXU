package com.zhixu.app.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Dedicated OkHttp client for Gitee Releases API v5 (`Okia114/ZHIXU`).
 * - Public repository: NEVER embeds any token or credential.
 * - Adapts Gitee's exact API v5 schema (`created_at`, synthesized `html_url`, optional asset `size`,
 *   redirect to `foruda.gitee.com`, `text/plain` JSON manifest content type).
 * - Supports HTTP `ETag` / `If-None-Match` conditional caching independently from GitHub.
 */
class GiteeReleaseService(
    private val latestReleaseApiUrl: String = UpdateChannel.GITEE.latestReleaseApiUrl,
    private val client: OkHttpClient = defaultClient(),
    private val requireHttps: Boolean = true
) : ReleaseFetchService {

    override val channel: UpdateChannel = UpdateChannel.GITEE

    override suspend fun fetchLatestRelease(cachedEtag: String?): GitHubReleaseFetchResult =
        withContext(Dispatchers.IO) {
            if (requireHttps && !latestReleaseApiUrl.startsWith("https://", ignoreCase = true)) {
                return@withContext GitHubReleaseFetchResult.InvalidResponse("Gitee 更新地址必须使用 HTTPS")
            }
            val reqBuilder = Request.Builder()
                .url(latestReleaseApiUrl)
                .header("Accept", "application/json")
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
                            GitHubReleaseFetchResult.RateLimited(
                                "Gitee 请求受限（HTTP ${resp.code}），请稍后再试或切换至 GitHub 渠道"
                            )
                        }
                        !resp.isSuccessful -> {
                            GitHubReleaseFetchResult.NetworkError(
                                "Gitee 检查更新失败（HTTP ${resp.code}），可稍后重试或切换至 GitHub 渠道"
                            )
                        }
                        else -> {
                            val raw = resp.body?.string().orEmpty()
                            val trimmed = raw.trim()
                            if (trimmed.isEmpty() || trimmed == "{}" || trimmed == "[]") {
                                return@use GitHubReleaseFetchResult.NoRelease
                            }
                            val parsed = parseReleaseJson(trimmed)
                                ?: return@use GitHubReleaseFetchResult.InvalidResponse("Gitee Release 返回数据格式异常")
                            if (parsed.tagName.isBlank()) {
                                return@use GitHubReleaseFetchResult.NoRelease
                            }
                            GitHubReleaseFetchResult.Success(
                                release = parsed,
                                rawJson = trimmed,
                                etag = resp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                            )
                        }
                    }
                }
            } catch (_: IOException) {
                GitHubReleaseFetchResult.NetworkError("Gitee 网络连接失败，请检查网络或切换至 GitHub 渠道")
            } catch (e: Exception) {
                GitHubReleaseFetchResult.InvalidResponse(e.message ?: "解析 Gitee 版本信息失败")
            }
        }

    override suspend fun fetchTextAsset(downloadUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = downloadUrl.trim()
            if (requireHttps && !cleanUrl.startsWith("https://", ignoreCase = true)) {
                throw IOException("Gitee 清单地址必须使用 HTTPS")
            }
            val req = Request.Builder()
                .url(cleanUrl)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", "ZHIXU-Android-Updater")
                .build()
            client.newCall(req).execute().use { resp ->
                if (requireHttps && !resp.request.url.isHttps) {
                    throw IOException("Gitee 清单重定向地址非 HTTPS，已拒绝访问")
                }
                if (resp.code == 404) {
                    throw IOException("Gitee Release 中未找到更新清单文件（HTTP 404）")
                }
                if (!resp.isSuccessful) {
                    throw IOException("获取 Gitee 更新清单失败（HTTP ${resp.code}）")
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    throw IOException("Gitee 清单地址返回了网页而非 JSON 清单")
                }
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) throw IOException("Gitee 更新清单文件为空")
                body
            }
        }
    }

    override fun parseCachedReleaseJson(rawJson: String): GitHubRelease? = parseReleaseJson(rawJson)

    companion object {
        fun parseReleaseJson(rawJson: String): GitHubRelease? {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) return null
            return runCatching {
                val obj = JSONObject(trimmed)
                val tagName = obj.optString("tag_name", "").trim()
                val htmlUrl = obj.optString("html_url", "").trim().ifBlank {
                    UpdateChannel.GITEE.releaseTagPageUrl(tagName)
                }
                val name = obj.optString("name", "").trim().ifBlank { tagName }
                val body = obj.optString("body", "").trim()
                // Gitee API v5 returns `created_at` (with timezone offset) instead of `published_at`
                val publishedAt = obj.optString("published_at", "").trim().ifBlank {
                    obj.optString("created_at", "").trim()
                }
                val prerelease = obj.optBoolean("prerelease", false)
                val draft = obj.optBoolean("draft", false)

                val assetsArr = obj.optJSONArray("assets")
                val assets = buildList {
                    if (assetsArr != null) {
                        for (i in 0 until assetsArr.length()) {
                            val a = assetsArr.optJSONObject(i) ?: continue
                            val aName = a.optString("name", "").trim()
                            val aUrl = a.optString("browser_download_url", "").trim()
                            val aSize = if (a.has("size") && !a.isNull("size")) a.optLong("size", -1L) else -1L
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

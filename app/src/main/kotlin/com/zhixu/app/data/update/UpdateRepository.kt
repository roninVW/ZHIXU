package com.zhixu.app.data.update

import android.content.Context

interface UpdateCacheStore {
    fun getLastCheckedAt(): Long
    fun setLastCheckedAt(epochMillis: Long)
    fun getEtag(): String?
    fun getCachedReleaseJson(): String?
    fun getCachedMetadataJson(): String?
    fun saveCachedRelease(etag: String?, releaseJson: String, metadataJson: String?)
}

class SharedPrefsUpdateCacheStore(
    context: Context,
    channel: UpdateChannel = UpdateChannel.GITHUB
) : UpdateCacheStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        prefsNameFor(channel),
        Context.MODE_PRIVATE
    )

    override fun getLastCheckedAt(): Long = prefs.getLong(KEY_LAST_CHECKED_AT, 0L)
    override fun setLastCheckedAt(epochMillis: Long) {
        prefs.edit().putLong(KEY_LAST_CHECKED_AT, epochMillis).apply()
    }

    override fun getEtag(): String? = prefs.getString(KEY_ETAG, null)
    override fun getCachedReleaseJson(): String? = prefs.getString(KEY_RELEASE_JSON, null)
    override fun getCachedMetadataJson(): String? = prefs.getString(KEY_METADATA_JSON, null)

    override fun saveCachedRelease(etag: String?, releaseJson: String, metadataJson: String?) {
        prefs.edit()
            .putString(KEY_ETAG, etag)
            .putString(KEY_RELEASE_JSON, releaseJson)
            .apply {
                if (metadataJson != null) putString(KEY_METADATA_JSON, metadataJson)
                else remove(KEY_METADATA_JSON)
            }
            .apply()
    }

    companion object {
        private const val GITHUB_PREFS_NAME = "zhixu_github_update_cache_v1"
        private const val GITEE_PREFS_NAME = "zhixu_gitee_update_cache_v1"
        private const val KEY_LAST_CHECKED_AT = "last_checked_at"
        private const val KEY_ETAG = "etag"
        private const val KEY_RELEASE_JSON = "release_json"
        private const val KEY_METADATA_JSON = "metadata_json"

        fun prefsNameFor(channel: UpdateChannel): String = when (channel) {
            UpdateChannel.GITHUB -> GITHUB_PREFS_NAME
            UpdateChannel.GITEE -> GITEE_PREFS_NAME
        }
    }
}

/**
 * Coordinates a channel's [ReleaseFetchService] ([GiteeReleaseService] or [GitHubReleaseService]),
 * per-channel ETag/JSON cache persistence, 24h auto-check throttling, and [UpdateChecker]
 * evaluation. Network failures NEVER erase previously cached valid update data and NEVER touch
 * any other channel's cache.
 */
class UpdateRepository(
    private val service: ReleaseFetchService,
    private val cache: UpdateCacheStore,
    private val localApplicationId: String,
    private val localVersionCode: Int,
    private val autoCheckIntervalMs: Long = DEFAULT_AUTO_CHECK_INTERVAL_MS,
    private val requireHttpsDownloadUrl: Boolean = true
) {
    val channel: UpdateChannel get() = service.channel

    fun lastCheckedAt(): Long = cache.getLastCheckedAt()

    fun shouldRunAutoCheck(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val last = cache.getLastCheckedAt()
        return last <= 0L || (nowMillis - last) >= autoCheckIntervalMs
    }

    /** Re-evaluates the last cached release offline (useful on cold start before next auto-check). */
    fun loadCachedEvaluation(): UpdateUiState? {
        val rawRel = cache.getCachedReleaseJson() ?: return null
        val release = service.parseCachedReleaseJson(rawRel) ?: return null
        return UpdateChecker.evaluate(
            release = release,
            rawMetadataJson = cache.getCachedMetadataJson(),
            localApplicationId = localApplicationId,
            localVersionCode = localVersionCode,
            channel = service.channel,
            requireHttpsDownloadUrl = requireHttpsDownloadUrl
        )
    }

    suspend fun checkForUpdates(
        nowMillis: Long = System.currentTimeMillis()
    ): UpdateUiState {
        val cachedEtag = cache.getEtag()
        val fetched = service.fetchLatestRelease(cachedEtag)

        return when (fetched) {
            is GitHubReleaseFetchResult.NotModified -> {
                cache.setLastCheckedAt(nowMillis)
                val cachedRelJson = cache.getCachedReleaseJson()
                val cachedRel = cachedRelJson?.let { service.parseCachedReleaseJson(it) }
                if (cachedRel != null) {
                    var metaJson = cache.getCachedMetadataJson()
                    if (metaJson == null) {
                        val metaAsset = UpdateChecker.findMetadataAsset(cachedRel)
                        if (metaAsset != null) {
                            metaJson = service.fetchTextAsset(metaAsset.browserDownloadUrl).getOrNull()
                            if (metaJson != null) {
                                cache.saveCachedRelease(cachedEtag, cachedRelJson, metaJson)
                            }
                        }
                    }
                    UpdateChecker.evaluate(
                        release = cachedRel,
                        rawMetadataJson = metaJson,
                        localApplicationId = localApplicationId,
                        localVersionCode = localVersionCode,
                        channel = service.channel,
                        requireHttpsDownloadUrl = requireHttpsDownloadUrl
                    )
                } else {
                    // Cache missing despite 304 -> refetch unconditionally
                    fetchFreshWithoutEtag(nowMillis)
                }
            }

            is GitHubReleaseFetchResult.Success -> {
                cache.setLastCheckedAt(nowMillis)
                val release = fetched.release
                if (release.draft || release.prerelease) {
                    cache.saveCachedRelease(fetched.etag, fetched.rawJson, null)
                    return UpdateUiState.NoRelease
                }
                val metaAsset = UpdateChecker.findMetadataAsset(release)
                val metaJson = if (metaAsset != null) {
                    service.fetchTextAsset(metaAsset.browserDownloadUrl).getOrElse { err ->
                        return UpdateUiState.Error(
                            kind = UpdateUiState.ErrorKind.NETWORK,
                            message = err.message ?: "下载版本元数据失败",
                            releasePageUrl = release.htmlUrl,
                            channel = service.channel
                        )
                    }
                } else {
                    null
                }
                cache.saveCachedRelease(fetched.etag, fetched.rawJson, metaJson)
                UpdateChecker.evaluate(
                    release = release,
                    rawMetadataJson = metaJson,
                    localApplicationId = localApplicationId,
                    localVersionCode = localVersionCode,
                    channel = service.channel,
                    requireHttpsDownloadUrl = requireHttpsDownloadUrl
                )
            }

            is GitHubReleaseFetchResult.NoRelease -> {
                cache.setLastCheckedAt(nowMillis)
                UpdateUiState.NoRelease
            }

            is GitHubReleaseFetchResult.RateLimited -> {
                // Never wipe previously cached valid update data on error!
                UpdateUiState.Error(
                    kind = UpdateUiState.ErrorKind.RATE_LIMITED,
                    message = fetched.message,
                    releasePageUrl = service.channel.releasesPageUrl,
                    channel = service.channel
                )
            }

            is GitHubReleaseFetchResult.NetworkError -> {
                UpdateUiState.Error(
                    kind = UpdateUiState.ErrorKind.NETWORK,
                    message = fetched.message,
                    releasePageUrl = service.channel.releasesPageUrl,
                    channel = service.channel
                )
            }

            is GitHubReleaseFetchResult.InvalidResponse -> {
                UpdateUiState.Error(
                    kind = UpdateUiState.ErrorKind.INVALID_RESPONSE,
                    message = fetched.message,
                    releasePageUrl = service.channel.releasesPageUrl,
                    channel = service.channel
                )
            }
        }
    }

    private suspend fun fetchFreshWithoutEtag(nowMillis: Long): UpdateUiState {
        return when (val fetched = service.fetchLatestRelease(cachedEtag = null)) {
            is GitHubReleaseFetchResult.Success -> {
                cache.setLastCheckedAt(nowMillis)
                val metaAsset = UpdateChecker.findMetadataAsset(fetched.release)
                val metaJson = metaAsset?.let { service.fetchTextAsset(it.browserDownloadUrl).getOrNull() }
                cache.saveCachedRelease(fetched.etag, fetched.rawJson, metaJson)
                UpdateChecker.evaluate(
                    release = fetched.release,
                    rawMetadataJson = metaJson,
                    localApplicationId = localApplicationId,
                    localVersionCode = localVersionCode,
                    channel = service.channel,
                    requireHttpsDownloadUrl = requireHttpsDownloadUrl
                )
            }
            is GitHubReleaseFetchResult.NoRelease -> {
                cache.setLastCheckedAt(nowMillis)
                UpdateUiState.NoRelease
            }
            is GitHubReleaseFetchResult.RateLimited -> UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.RATE_LIMITED,
                message = fetched.message,
                releasePageUrl = service.channel.releasesPageUrl,
                channel = service.channel
            )
            is GitHubReleaseFetchResult.NetworkError -> UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.NETWORK,
                message = fetched.message,
                releasePageUrl = service.channel.releasesPageUrl,
                channel = service.channel
            )
            else -> UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INVALID_RESPONSE,
                message = "无法读取最新版本信息",
                releasePageUrl = service.channel.releasesPageUrl,
                channel = service.channel
            )
        }
    }

    companion object {
        const val DEFAULT_AUTO_CHECK_INTERVAL_MS = 24L * 3600_000L
    }
}

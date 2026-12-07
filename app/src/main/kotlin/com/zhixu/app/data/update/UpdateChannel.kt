package com.zhixu.app.data.update

import android.content.Context

/**
 * Supported in-app update distribution channels.
 * All repository, release page, and API endpoints are centralized here (zero scattered URLs,
 * zero embedded tokens or credentials).
 */
enum class UpdateChannel(
    val id: String,
    val displayName: String,
    val owner: String,
    val repo: String,
    val repoPageUrl: String,
    val releasesPageUrl: String,
    val latestReleaseApiUrl: String
) {
    GITEE(
        id = "gitee",
        displayName = "Gitee",
        owner = "Okia114",
        repo = "ZHIXU",
        repoPageUrl = "https://gitee.com/Okia114/ZHIXU",
        releasesPageUrl = "https://gitee.com/Okia114/ZHIXU/releases",
        latestReleaseApiUrl = "https://gitee.com/api/v5/repos/Okia114/ZHIXU/releases/latest"
    ),
    GITHUB(
        id = "github",
        displayName = "GitHub",
        owner = "roninVW",
        repo = "ZHIXU",
        repoPageUrl = "https://github.com/roninVW/ZHIXU",
        releasesPageUrl = "https://github.com/roninVW/ZHIXU/releases",
        latestReleaseApiUrl = "https://api.github.com/repos/roninVW/ZHIXU/releases/latest"
    );

    fun releaseTagPageUrl(tagName: String): String {
        val clean = tagName.trim()
        if (clean.isEmpty()) return releasesPageUrl
        return "$releasesPageUrl/tag/$clean"
    }

    fun opposite(): UpdateChannel = when (this) {
        GITEE -> GITHUB
        GITHUB -> GITEE
    }

    companion object {
        val DEFAULT: UpdateChannel = GITEE

        fun fromId(raw: String?): UpdateChannel =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

interface UpdateChannelStore {
    fun getSelectedChannel(): UpdateChannel
    fun setSelectedChannel(channel: UpdateChannel)
}

class SharedPrefsUpdateChannelStore(context: Context) : UpdateChannelStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getSelectedChannel(): UpdateChannel =
        UpdateChannel.fromId(prefs.getString(KEY_SELECTED_CHANNEL, null))

    override fun setSelectedChannel(channel: UpdateChannel) {
        prefs.edit().putString(KEY_SELECTED_CHANNEL, channel.id).apply()
    }

    companion object {
        private const val PREFS_NAME = "zhixu_update_channel_prefs_v1"
        private const val KEY_SELECTED_CHANNEL = "selected_channel"
    }
}

/**
 * Common abstraction for channel-specific Release API clients ([GiteeReleaseService] &
 * [GitHubReleaseService]) so [UpdateRepository], [UpdateChecker], [ApkDownloader], and
 * [ApkVerifier] share one unified update pipeline.
 */
interface ReleaseFetchService {
    val channel: UpdateChannel
    suspend fun fetchLatestRelease(cachedEtag: String? = null): GitHubReleaseFetchResult
    suspend fun fetchTextAsset(downloadUrl: String): Result<String>
    fun parseCachedReleaseJson(rawJson: String): GitHubRelease?
}

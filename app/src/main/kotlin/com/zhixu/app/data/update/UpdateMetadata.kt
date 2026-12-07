package com.zhixu.app.data.update

import androidx.compose.runtime.Immutable
import org.json.JSONObject

@Immutable
data class GitHubReleaseAsset(
    val name: String,
    val browserDownloadUrl: String,
    val size: Long,
    val contentType: String = "",
    val digest: String? = null
)

@Immutable
data class GitHubRelease(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val publishedAt: String,
    val prerelease: Boolean,
    val draft: Boolean,
    val assets: List<GitHubReleaseAsset>
)

/**
 * Standardized `zhixu-update.json` metadata schema uploaded alongside each GitHub Release APK.
 */
@Immutable
data class UpdateMetadata(
    val schemaVersion: Int,
    val applicationId: String,
    val versionName: String,
    val versionCode: Int,
    val minSupportedVersionCode: Int,
    val apkAssetName: String,
    val sha256: String,
    val forceUpdate: Boolean,
    val apkDownloadUrl: String? = null
) {
    companion object {
        const val METADATA_ASSET_NAME = "zhixu-update.json"
        const val SUPPORTED_SCHEMA_VERSION = 1
        private val SHA256_HEX_REGEX = Regex("^[a-fA-F0-9]{64}$")

        fun parse(rawJson: String): Result<UpdateMetadata> {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{")) {
                return Result.failure(IllegalArgumentException("更新元数据不是有效的 JSON 格式"))
            }
            return runCatching {
                val obj = JSONObject(trimmed)
                val schemaVersion = obj.optInt("schemaVersion", -1)
                require(schemaVersion == SUPPORTED_SCHEMA_VERSION) {
                    "不支持的更新元数据版本（schemaVersion=$schemaVersion）"
                }
                val applicationId = obj.optString("applicationId", "").trim()
                require(applicationId.isNotEmpty()) { "更新元数据缺少 applicationId" }

                val versionName = obj.optString("versionName", "").trim()
                require(versionName.isNotEmpty()) { "更新元数据缺少 versionName" }

                val versionCode = obj.optInt("versionCode", -1)
                require(versionCode > 0) { "更新元数据 versionCode 无效（$versionCode）" }

                val minSupported = obj.optInt("minSupportedVersionCode", 1).coerceAtLeast(1)

                val apkAssetName = obj.optString("apkAssetName", "").trim()
                require(apkAssetName.isNotEmpty() && apkAssetName.endsWith(".apk", ignoreCase = true)) {
                    "更新元数据 apkAssetName 无效"
                }

                val sha256 = obj.optString("sha256", "").trim().removePrefix("sha256:").lowercase()
                require(SHA256_HEX_REGEX.matches(sha256)) {
                    "更新元数据 sha256 格式不合法"
                }

                val forceUpdate = obj.optBoolean("forceUpdate", false)
                val apkDownloadUrl = obj.optString("apkDownloadUrl", "").trim().takeIf {
                    it.isNotEmpty() && !it.equals("null", ignoreCase = true)
                }

                UpdateMetadata(
                    schemaVersion = schemaVersion,
                    applicationId = applicationId,
                    versionName = versionName,
                    versionCode = versionCode,
                    minSupportedVersionCode = minSupported,
                    apkAssetName = apkAssetName,
                    sha256 = sha256,
                    forceUpdate = forceUpdate,
                    apkDownloadUrl = apkDownloadUrl
                )
            }
        }
    }
}

@Immutable
data class VerifiedUpdatePackage(
    val release: GitHubRelease,
    val metadata: UpdateMetadata,
    val apkAsset: GitHubReleaseAsset,
    val isMandatory: Boolean,
    val belowMinSupported: Boolean,
    val channel: UpdateChannel = UpdateChannel.GITHUB
)

/**
 * Full finite state machine for GitHub update checking, downloading, integrity verification,
 * and Android system installation.
 */
sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val latestVersionName: String? = null) : UpdateUiState()
    data class UpdateAvailable(val update: VerifiedUpdatePackage) : UpdateUiState()
    data object NoRelease : UpdateUiState()

    enum class ErrorKind {
        NETWORK,
        RATE_LIMITED,
        INCOMPLETE_METADATA,
        INVALID_RESPONSE
    }

    data class Error(
        val kind: ErrorKind,
        val message: String,
        val releasePageUrl: String = UpdateChannel.DEFAULT.releasesPageUrl,
        val channel: UpdateChannel = UpdateChannel.DEFAULT
    ) : UpdateUiState()

    data class Downloading(
        val update: VerifiedUpdatePackage,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long = 0L
    ) : UpdateUiState() {
        val fraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
        val percent: Int
            get() = (fraction * 100f).toInt().coerceIn(0, 100)
    }

    data class Downloaded(
        val update: VerifiedUpdatePackage,
        val apkPath: String
    ) : UpdateUiState()

    data class Verifying(
        val update: VerifiedUpdatePackage,
        val apkPath: String
    ) : UpdateUiState()

    data class Verified(
        val update: VerifiedUpdatePackage,
        val apkPath: String
    ) : UpdateUiState()

    data class Installing(
        val update: VerifiedUpdatePackage,
        val apkPath: String,
        val waitingForUnknownSourcesPermission: Boolean = false
    ) : UpdateUiState()

    data class InstallFailed(
        val update: VerifiedUpdatePackage,
        val message: String,
        val canRetryInstallOnly: Boolean = false,
        val apkPath: String? = null
    ) : UpdateUiState()
}

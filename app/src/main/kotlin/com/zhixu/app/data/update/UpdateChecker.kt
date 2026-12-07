package com.zhixu.app.data.update

/**
 * Pure deterministic version comparison and release validation engine.
 *
 * Rules:
 * - Strictly ignores `draft` and `prerelease` releases.
 * - Locates `zhixu-update.json` by exact asset name (never guesses asset #0 is APK).
 * - Validates `applicationId`, `apkAssetName` match, and valid SHA-256 metadata.
 * - Compares strictly by integer `versionCode` (NEVER string comparison on `versionName` or tag).
 *   - `remoteVersionCode > localVersionCode` -> `UpdateAvailable`
 *   - `remoteVersionCode <= localVersionCode` -> `UpToDate` (never prompts downgrade!)
 */
object UpdateChecker {

    fun findMetadataAsset(release: GitHubRelease): GitHubReleaseAsset? =
        release.assets.firstOrNull {
            it.name.equals(UpdateMetadata.METADATA_ASSET_NAME, ignoreCase = true)
        }

    fun evaluate(
        release: GitHubRelease,
        rawMetadataJson: String?,
        localApplicationId: String,
        localVersionCode: Int,
        channel: UpdateChannel = UpdateChannel.GITHUB,
        requireHttpsDownloadUrl: Boolean = true
    ): UpdateUiState {
        // 1. Draft and prerelease versions are never offered as official updates
        if (release.draft || release.prerelease) {
            return UpdateUiState.NoRelease
        }

        // 2. Require `zhixu-update.json` metadata
        if (rawMetadataJson.isNullOrBlank()) {
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "${channel.displayName} 更新信息不完整：该 Release 缺少 ${UpdateMetadata.METADATA_ASSET_NAME}",
                releasePageUrl = release.htmlUrl,
                channel = channel
            )
        }

        val metadata = UpdateMetadata.parse(rawMetadataJson).getOrElse { err ->
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "${channel.displayName} 更新信息不完整：${err.message ?: "元数据解析失败"}",
                releasePageUrl = release.htmlUrl,
                channel = channel
            )
        }

        // 3. Verify package applicationId matches the installed app
        if (metadata.applicationId != localApplicationId) {
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "更新信息不匹配：发布包名（${metadata.applicationId}）与当前应用不一致",
                releasePageUrl = release.htmlUrl,
                channel = channel
            )
        }

        // 4. Match exact APK asset referenced by `apkAssetName` (or explicit manifest `apkDownloadUrl` if declared; NEVER synthesize unverified URLs)
        val apkAsset = release.assets.firstOrNull { it.name == metadata.apkAssetName }
            ?: metadata.apkDownloadUrl?.takeIf { it.isNotBlank() }?.let { explicitUrl ->
                GitHubReleaseAsset(
                    name = metadata.apkAssetName,
                    browserDownloadUrl = explicitUrl,
                    size = -1L
                )
            }
            ?: return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "${channel.displayName} 更新资源不完整：未在 Release 附件中找到 ${metadata.apkAssetName}",
                releasePageUrl = release.htmlUrl,
                channel = channel
            )

        // 5. Enforce HTTPS download URL before proceeding
        val cleanDownloadUrl = apkAsset.browserDownloadUrl.trim()
        if (requireHttpsDownloadUrl && !cleanDownloadUrl.startsWith("https://", ignoreCase = true)) {
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "${channel.displayName} 安装包地址非安全 HTTPS 链接，已禁止下载",
                releasePageUrl = release.htmlUrl,
                channel = channel
            )
        }

        // 6. Strict integer versionCode comparison (never string comparison; never downgrade)
        return when {
            metadata.versionCode > localVersionCode -> {
                val belowMin = localVersionCode < metadata.minSupportedVersionCode
                UpdateUiState.UpdateAvailable(
                    VerifiedUpdatePackage(
                        release = release,
                        metadata = metadata,
                        apkAsset = apkAsset,
                        isMandatory = metadata.forceUpdate || belowMin,
                        belowMinSupported = belowMin,
                        channel = channel
                    )
                )
            }
            else -> UpdateUiState.UpToDate(latestVersionName = metadata.versionName)
        }
    }
}

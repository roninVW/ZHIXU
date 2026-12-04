package com.liquidglass.app.data.update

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
        localVersionCode: Int
    ): UpdateUiState {
        // 1. Draft and prerelease versions are never offered as official updates
        if (release.draft || release.prerelease) {
            return UpdateUiState.NoRelease
        }

        // 2. Require `zhixu-update.json` metadata
        if (rawMetadataJson.isNullOrBlank()) {
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "更新信息不完整：该 Release 缺少 ${UpdateMetadata.METADATA_ASSET_NAME}",
                releasePageUrl = release.htmlUrl
            )
        }

        val metadata = UpdateMetadata.parse(rawMetadataJson).getOrElse { err ->
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "更新信息不完整：${err.message ?: "元数据解析失败"}",
                releasePageUrl = release.htmlUrl
            )
        }

        // 3. Verify package applicationId matches the installed app
        if (metadata.applicationId != localApplicationId) {
            return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "更新信息不匹配：发布包名（${metadata.applicationId}）与当前应用不一致",
                releasePageUrl = release.htmlUrl
            )
        }

        // 4. Match exact APK asset referenced by `apkAssetName`
        val apkAsset = release.assets.firstOrNull { it.name == metadata.apkAssetName }
            ?: return UpdateUiState.Error(
                kind = UpdateUiState.ErrorKind.INCOMPLETE_METADATA,
                message = "更新信息不完整：未在 Release 附件中找到 ${metadata.apkAssetName}",
                releasePageUrl = release.htmlUrl
            )

        // 5. Strict integer versionCode comparison (never string comparison; never downgrade)
        return when {
            metadata.versionCode > localVersionCode -> {
                val belowMin = localVersionCode < metadata.minSupportedVersionCode
                UpdateUiState.UpdateAvailable(
                    VerifiedUpdatePackage(
                        release = release,
                        metadata = metadata,
                        apkAsset = apkAsset,
                        isMandatory = metadata.forceUpdate || belowMin,
                        belowMinSupported = belowMin
                    )
                )
            }
            else -> UpdateUiState.UpToDate(latestVersionName = metadata.versionName)
        }
    }
}

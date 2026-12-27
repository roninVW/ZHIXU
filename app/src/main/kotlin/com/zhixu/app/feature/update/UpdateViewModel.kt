package com.zhixu.app.feature.update

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhixu.app.BuildConfig
import com.zhixu.app.data.update.AndroidApkArchiveInspector
import com.zhixu.app.data.update.ApkDownloadOutcome
import com.zhixu.app.data.update.ApkDownloader
import com.zhixu.app.data.update.ApkInstallLaunchResult
import com.zhixu.app.data.update.ApkInstaller
import com.zhixu.app.data.update.ApkVerifier
import com.zhixu.app.data.update.ApkVerifyResult
import com.zhixu.app.data.update.GitHubReleaseService
import com.zhixu.app.data.update.GiteeReleaseService
import com.zhixu.app.data.update.SharedPrefsUpdateCacheStore
import com.zhixu.app.data.update.SharedPrefsUpdateChannelStore
import com.zhixu.app.data.update.UpdateChannel
import com.zhixu.app.data.update.UpdateRepository
import com.zhixu.app.data.update.UpdateUiState
import com.zhixu.app.data.update.VerifiedUpdatePackage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

@Immutable
data class UpdateScreenState(
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val selectedChannel: UpdateChannel = UpdateChannel.DEFAULT,
    val status: UpdateUiState = UpdateUiState.Idle,
    val lastCheckedAt: Long = 0L,
    val cachedAvailableUpdate: VerifiedUpdatePackage? = null,
    val showStrongUpdatePrompt: Boolean = false,
    val showUpdateSheet: Boolean = false,
    val showSubtleUpdateBanner: Boolean = false
)

/**
 * Activity-scoped ViewModel managing dual-channel (Gitee default + GitHub optional) Release
 * update checks, streaming APK downloads, SHA-256 & package verification, and Android system
 * installer handoff. Each channel maintains strictly isolated ETag, cache, and request state.
 */
class UpdateViewModel(application: Application) : AndroidViewModel(application) {

    private val channelStore = SharedPrefsUpdateChannelStore(application)
    private val repositories: Map<UpdateChannel, UpdateRepository> = mapOf(
        UpdateChannel.GITEE to UpdateRepository(
            service = GiteeReleaseService(),
            cache = SharedPrefsUpdateCacheStore(application, UpdateChannel.GITEE),
            localApplicationId = BuildConfig.APPLICATION_ID,
            localVersionCode = BuildConfig.VERSION_CODE
        ),
        UpdateChannel.GITHUB to UpdateRepository(
            service = GitHubReleaseService(),
            cache = SharedPrefsUpdateCacheStore(application, UpdateChannel.GITHUB),
            localApplicationId = BuildConfig.APPLICATION_ID,
            localVersionCode = BuildConfig.VERSION_CODE
        )
    )
    private val downloader = ApkDownloader(ApkDownloader.updatesDirectory(application))
    private val verifier = ApkVerifier(AndroidApkArchiveInspector(application))

    private val initialChannel: UpdateChannel = channelStore.getSelectedChannel()

    private val _state = MutableStateFlow(
        UpdateScreenState(
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            selectedChannel = initialChannel,
            lastCheckedAt = repositories.getValue(initialChannel).lastCheckedAt()
        )
    )
    val state: StateFlow<UpdateScreenState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var autoCheckStarted = false
    private var promptedVersionCodeInSession: Int? = null

    init {
        hydrateCachedStateFor(initialChannel, triggerStrongPromptIfAvailable = true)
        autoCheckIfDue()
    }

    private fun activeRepository(channel: UpdateChannel = _state.value.selectedChannel): UpdateRepository =
        repositories.getValue(channel)

    private fun isTransferBusy(): Boolean = when (_state.value.status) {
        is UpdateUiState.Downloading,
        is UpdateUiState.Downloaded,
        is UpdateUiState.Verifying,
        is UpdateUiState.Installing -> true
        else -> false
    }

    private fun hydrateCachedStateFor(channel: UpdateChannel, triggerStrongPromptIfAvailable: Boolean) {
        val repo = activeRepository(channel)
        val cached = repo.loadCachedEvaluation()
        val lastChecked = repo.lastCheckedAt()
        when (cached) {
            is UpdateUiState.UpdateAvailable -> {
                val versionCode = cached.update.metadata.versionCode
                val shouldPrompt = triggerStrongPromptIfAvailable &&
                    promptedVersionCodeInSession != versionCode &&
                    !_state.value.showUpdateSheet
                if (shouldPrompt) {
                    promptedVersionCodeInSession = versionCode
                }
                _state.value = _state.value.copy(
                    selectedChannel = channel,
                    status = cached,
                    lastCheckedAt = lastChecked,
                    cachedAvailableUpdate = cached.update,
                    showStrongUpdatePrompt = shouldPrompt,
                    showUpdateSheet = false,
                    showSubtleUpdateBanner = false
                )
            }
            is UpdateUiState.UpToDate -> {
                _state.value = _state.value.copy(
                    selectedChannel = channel,
                    status = cached,
                    lastCheckedAt = lastChecked,
                    cachedAvailableUpdate = null,
                    showStrongUpdatePrompt = false,
                    showUpdateSheet = false,
                    showSubtleUpdateBanner = false
                )
            }
            else -> {
                _state.value = _state.value.copy(
                    selectedChannel = channel,
                    status = UpdateUiState.Idle,
                    lastCheckedAt = lastChecked,
                    cachedAvailableUpdate = null,
                    showStrongUpdatePrompt = false,
                    showUpdateSheet = false,
                    showSubtleUpdateBanner = false
                )
            }
        }
    }

    /**
     * Manually switches the active update channel (persisted across launches).
     * Never shares cache or errors across channels; optionally starts a fresh check immediately.
     */
    fun selectUpdateChannel(channel: UpdateChannel, checkImmediately: Boolean = false) {
        if (isTransferBusy()) return
        val changed = channel != _state.value.selectedChannel
        if (changed) {
            checkJob?.cancel()
            channelStore.setSelectedChannel(channel)
            hydrateCachedStateFor(channel, triggerStrongPromptIfAvailable = false)
        }
        if (checkImmediately) {
            manualCheckForUpdates()
        }
    }

    /**
     * Background startup auto-check respecting the 24-hour interval on the user's selected channel.
     * Never pops up modal dialogs if up-to-date or on error; never silently switches channels.
     */
    fun autoCheckIfDue() {
        if (autoCheckStarted) return
        autoCheckStarted = true
        val channel = _state.value.selectedChannel
        if (!activeRepository(channel).shouldRunAutoCheck()) return
        runCheck(targetChannel = channel, isManual = false)
    }

    /** User-triggered manual check in Settings (ignores 24h interval, prevents duplicate in-flight checks). */
    fun manualCheckForUpdates() {
        if (isTransferBusy()) return
        if (checkJob?.isActive == true || _state.value.status is UpdateUiState.Checking) return
        runCheck(targetChannel = _state.value.selectedChannel, isManual = true)
    }

    private fun runCheck(targetChannel: UpdateChannel, isManual: Boolean) {
        checkJob?.cancel()
        val repo = activeRepository(targetChannel)
        checkJob = viewModelScope.launch {
            val prevStatus = _state.value.status.takeUnless { it is UpdateUiState.Checking } ?: UpdateUiState.Idle
            val prevAvailable = _state.value.cachedAvailableUpdate
            if (isManual) {
                _state.value = _state.value.copy(status = UpdateUiState.Checking)
            }
            try {
                val result = repo.checkForUpdates()
                // Ignore stale result if the user switched channels while the request was in flight
                if (_state.value.selectedChannel != targetChannel) return@launch
                val checkedAt = repo.lastCheckedAt()

                when (result) {
                    is UpdateUiState.UpdateAvailable -> {
                        val versionCode = result.update.metadata.versionCode
                        val shouldPrompt = !_state.value.showUpdateSheet &&
                            (isManual || promptedVersionCodeInSession != versionCode)
                        if (shouldPrompt) {
                            promptedVersionCodeInSession = versionCode
                        }
                        _state.value = _state.value.copy(
                            status = result,
                            lastCheckedAt = checkedAt,
                            cachedAvailableUpdate = result.update,
                            showStrongUpdatePrompt = shouldPrompt,
                            showUpdateSheet = false,
                            showSubtleUpdateBanner = false
                        )
                    }

                    is UpdateUiState.UpToDate,
                    is UpdateUiState.NoRelease -> {
                        _state.value = _state.value.copy(
                            status = result,
                            lastCheckedAt = checkedAt,
                            cachedAvailableUpdate = null,
                            showStrongUpdatePrompt = false,
                            showSubtleUpdateBanner = false
                        )
                    }

                    is UpdateUiState.Error -> {
                        // On background auto-check error, keep previous valid cached state quietly
                        if (!isManual && prevAvailable != null) {
                            _state.value = _state.value.copy(status = prevStatus)
                        } else if (isManual) {
                            _state.value = _state.value.copy(
                                status = result,
                                lastCheckedAt = checkedAt
                            )
                        }
                    }

                    else -> {
                        if (_state.value.status is UpdateUiState.Checking) {
                            _state.value = _state.value.copy(status = prevStatus)
                        }
                    }
                }
            } catch (e: CancellationException) {
                if (_state.value.selectedChannel == targetChannel && _state.value.status is UpdateUiState.Checking) {
                    _state.value = _state.value.copy(status = prevStatus)
                }
                throw e
            } catch (e: Exception) {
                if (_state.value.selectedChannel != targetChannel) return@launch
                if (isManual) {
                    _state.value = _state.value.copy(
                        status = UpdateUiState.Error(
                            kind = UpdateUiState.ErrorKind.NETWORK,
                            message = e.message?.takeIf { it.isNotBlank() } ?: "${targetChannel.displayName} 检查更新失败，请稍后重试",
                            releasePageUrl = targetChannel.releasesPageUrl,
                            channel = targetChannel
                        ),
                        lastCheckedAt = repo.lastCheckedAt()
                    )
                } else if (_state.value.status is UpdateUiState.Checking) {
                    _state.value = _state.value.copy(status = prevStatus)
                }
            }
        }
    }

    fun openUpdateSheet() {
        val pkg = activeUpdatePackage() ?: return
        val curStatus = _state.value.status
        val nextStatus = if (curStatus is UpdateUiState.Idle || curStatus is UpdateUiState.UpToDate) {
            UpdateUiState.UpdateAvailable(pkg)
        } else {
            curStatus
        }
        _state.value = _state.value.copy(
            status = nextStatus,
            showStrongUpdatePrompt = false,
            showUpdateSheet = true,
            showSubtleUpdateBanner = false
        )
    }

    fun dismissStrongUpdatePrompt() {
        _state.value = _state.value.copy(showStrongUpdatePrompt = false)
    }

    fun startUpdateFromStrongPrompt() {
        val pkg = activeUpdatePackage() ?: return
        _state.value = _state.value.copy(
            status = UpdateUiState.UpdateAvailable(pkg),
            showStrongUpdatePrompt = false,
            showUpdateSheet = true,
            showSubtleUpdateBanner = false
        )
        startDownloadAndVerify()
    }

    fun dismissUpdateSheet() {
        _state.value = _state.value.copy(showUpdateSheet = false)
    }

    fun dismissSubtleBanner() {
        _state.value = _state.value.copy(showSubtleUpdateBanner = false)
    }

    /** Starts streaming APK download & 7-point integrity verification ONLY after user taps "立即更新". */
    fun startDownloadAndVerify() {
        val update = activeUpdatePackage() ?: return
        if (downloadJob?.isActive == true) return

        downloadJob = viewModelScope.launch {
            _state.value = _state.value.copy(
                status = UpdateUiState.Downloading(
                    update = update,
                    downloadedBytes = 0L,
                    totalBytes = update.apkAsset.size,
                    speedBytesPerSec = 0L
                )
            )
            try {
                val dlOutcome = downloader.download(update) { downloaded, total, speed ->
                    _state.value = _state.value.copy(
                        status = UpdateUiState.Downloading(
                            update = update,
                            downloadedBytes = downloaded,
                            totalBytes = total,
                            speedBytesPerSec = speed
                        )
                    )
                }

                when (dlOutcome) {
                    is ApkDownloadOutcome.Cancelled -> {
                        _state.value = _state.value.copy(status = UpdateUiState.UpdateAvailable(update))
                    }
                    is ApkDownloadOutcome.Failed -> {
                        _state.value = _state.value.copy(
                            status = UpdateUiState.InstallFailed(
                                update = update,
                                message = dlOutcome.message,
                                canRetryInstallOnly = false
                            )
                        )
                    }
                    is ApkDownloadOutcome.Success -> {
                        val apkPath = dlOutcome.apkFile.absolutePath
                        _state.value = _state.value.copy(
                            status = UpdateUiState.Downloaded(update, apkPath)
                        )
                        _state.value = _state.value.copy(
                            status = UpdateUiState.Verifying(update, apkPath)
                        )
                        val verifyRes = verifier.verify(
                            apkFile = dlOutcome.apkFile,
                            update = update,
                            currentApplicationId = BuildConfig.APPLICATION_ID,
                            currentVersionCode = BuildConfig.VERSION_CODE
                        )
                        when (verifyRes) {
                            is ApkVerifyResult.Valid -> {
                                _state.value = _state.value.copy(
                                    status = UpdateUiState.Verified(update, apkPath)
                                )
                            }
                            is ApkVerifyResult.Failed -> {
                                _state.value = _state.value.copy(
                                    status = UpdateUiState.InstallFailed(
                                        update = update,
                                        message = verifyRes.reason,
                                        canRetryInstallOnly = false
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                _state.value = _state.value.copy(status = UpdateUiState.UpdateAvailable(update))
            }
        }
    }

    fun cancelDownload() {
        downloader.cancel()
        downloadJob?.cancel()
        downloadJob = null
        activeUpdatePackage()?.let { pkg ->
            _state.value = _state.value.copy(status = UpdateUiState.UpdateAvailable(pkg))
        }
    }

    /** Launches Android system installer for an already-verified APK (or requests unknown-sources permission first). */
    fun installVerifiedApk(context: Context) {
        val current = _state.value.status
        val (update, apkPath) = when (current) {
            is UpdateUiState.Verified -> current.update to current.apkPath
            is UpdateUiState.Installing -> current.update to current.apkPath
            is UpdateUiState.InstallFailed -> {
                if (current.canRetryInstallOnly && !current.apkPath.isNullOrBlank()) {
                    current.update to current.apkPath
                } else {
                    return
                }
            }
            else -> return
        }

        val apkFile = File(apkPath)
        when (val launch = ApkInstaller.launchInstall(context, apkFile)) {
            is ApkInstallLaunchResult.LaunchedSystemInstaller -> {
                _state.value = _state.value.copy(
                    status = UpdateUiState.Installing(
                        update = update,
                        apkPath = apkPath,
                        waitingForUnknownSourcesPermission = false
                    )
                )
            }
            is ApkInstallLaunchResult.NeedsUnknownSourcesPermission -> {
                _state.value = _state.value.copy(
                    status = UpdateUiState.Installing(
                        update = update,
                        apkPath = apkPath,
                        waitingForUnknownSourcesPermission = true
                    )
                )
                runCatching { context.startActivity(launch.settingsIntent) }.onFailure { err ->
                    _state.value = _state.value.copy(
                        status = UpdateUiState.InstallFailed(
                            update = update,
                            message = err.message ?: "无法打开「允许安装未知应用」系统设置",
                            canRetryInstallOnly = true,
                            apkPath = apkPath
                        )
                    )
                }
            }
            is ApkInstallLaunchResult.Failed -> {
                _state.value = _state.value.copy(
                    status = UpdateUiState.InstallFailed(
                        update = update,
                        message = launch.message,
                        canRetryInstallOnly = apkFile.exists(),
                        apkPath = apkPath.takeIf { apkFile.exists() }
                    )
                )
            }
        }
    }

    /**
     * Called from `MainActivity.onResume`:
     * - If returning from Android 8+ "Install unknown apps" settings with permission granted, resumes installation.
     * - If returning from the system installer without upgrading (e.g. user cancelled or signature conflict),
     *   restores a clear actionable state instead of staying stuck on "Installing".
     */
    fun onAppResumed(context: Context) {
        val current = _state.value.status
        if (current is UpdateUiState.Installing) {
            if (current.waitingForUnknownSourcesPermission) {
                if (ApkInstaller.canRequestPackageInstalls(context)) {
                    installVerifiedApk(context)
                } else {
                    _state.value = _state.value.copy(
                        status = UpdateUiState.InstallFailed(
                            update = current.update,
                            message = "尚未授予「允许安装未知应用」权限，请开启后重试安装",
                            canRetryInstallOnly = true,
                            apkPath = current.apkPath
                        )
                    )
                }
            } else {
                // Returned from system installer while still running old process -> user cancelled or install failed
                _state.value = _state.value.copy(
                    status = UpdateUiState.Verified(current.update, current.apkPath)
                )
            }
        }
    }

    private fun activeUpdatePackage(): VerifiedUpdatePackage? {
        return when (val st = _state.value.status) {
            is UpdateUiState.UpdateAvailable -> st.update
            is UpdateUiState.Downloading -> st.update
            is UpdateUiState.Downloaded -> st.update
            is UpdateUiState.Verifying -> st.update
            is UpdateUiState.Verified -> st.update
            is UpdateUiState.Installing -> st.update
            is UpdateUiState.InstallFailed -> st.update
            else -> _state.value.cachedAvailableUpdate
        }
    }
}

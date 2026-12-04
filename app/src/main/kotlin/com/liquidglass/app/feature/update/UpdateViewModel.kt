package com.liquidglass.app.feature.update

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.liquidglass.app.BuildConfig
import com.liquidglass.app.data.update.AndroidApkArchiveInspector
import com.liquidglass.app.data.update.ApkDownloadOutcome
import com.liquidglass.app.data.update.ApkDownloader
import com.liquidglass.app.data.update.ApkInstallLaunchResult
import com.liquidglass.app.data.update.ApkInstaller
import com.liquidglass.app.data.update.ApkVerifier
import com.liquidglass.app.data.update.ApkVerifyResult
import com.liquidglass.app.data.update.GitHubReleaseService
import com.liquidglass.app.data.update.SharedPrefsUpdateCacheStore
import com.liquidglass.app.data.update.UpdateRepository
import com.liquidglass.app.data.update.UpdateUiState
import com.liquidglass.app.data.update.VerifiedUpdatePackage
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
    val status: UpdateUiState = UpdateUiState.Idle,
    val lastCheckedAt: Long = 0L,
    val cachedAvailableUpdate: VerifiedUpdatePackage? = null,
    val showUpdateSheet: Boolean = false,
    val showSubtleUpdateBanner: Boolean = false
)

/**
 * Activity-scoped ViewModel managing GitHub Release update checks, streaming APK downloads,
 * SHA-256 & package verification, and Android system installer handoff.
 */
class UpdateViewModel(application: Application) : AndroidViewModel(application) {

    private val cacheStore = SharedPrefsUpdateCacheStore(application)
    private val service = GitHubReleaseService()
    private val repository = UpdateRepository(
        service = service,
        cache = cacheStore,
        localApplicationId = BuildConfig.APPLICATION_ID,
        localVersionCode = BuildConfig.VERSION_CODE
    )
    private val downloader = ApkDownloader(ApkDownloader.updatesDirectory(application))
    private val verifier = ApkVerifier(AndroidApkArchiveInspector(application))

    private val _state = MutableStateFlow(
        UpdateScreenState(
            currentVersionName = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            lastCheckedAt = repository.lastCheckedAt()
        )
    )
    val state: StateFlow<UpdateScreenState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var autoCheckStarted = false

    init {
        // Hydrate cached evaluation offline (e.g. if user upgraded already, cached stale update clears cleanly)
        val cached = repository.loadCachedEvaluation()
        if (cached is UpdateUiState.UpdateAvailable) {
            _state.value = _state.value.copy(
                status = cached,
                cachedAvailableUpdate = cached.update,
                showSubtleUpdateBanner = true
            )
        } else if (cached is UpdateUiState.UpToDate) {
            _state.value = _state.value.copy(status = cached)
        }
        autoCheckIfDue()
    }

    /**
     * Background startup auto-check respecting the 24-hour interval.
     * Never pops up modal dialogs if up-to-date or on error; never repeats on recomposition.
     */
    fun autoCheckIfDue() {
        if (autoCheckStarted) return
        autoCheckStarted = true
        if (!repository.shouldRunAutoCheck()) return
        runCheck(isManual = false)
    }

    /** User-triggered manual check in Settings (ignores 24h interval, prevents duplicate in-flight checks). */
    fun manualCheckForUpdates() {
        if (checkJob?.isActive == true || _state.value.status is UpdateUiState.Checking) return
        runCheck(isManual = true)
    }

    private fun runCheck(isManual: Boolean) {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            val prevStatus = _state.value.status
            val prevAvailable = _state.value.cachedAvailableUpdate
            if (isManual) {
                _state.value = _state.value.copy(status = UpdateUiState.Checking)
            }
            val result = repository.checkForUpdates()
            val checkedAt = repository.lastCheckedAt()

            when (result) {
                is UpdateUiState.UpdateAvailable -> {
                    _state.value = _state.value.copy(
                        status = result,
                        lastCheckedAt = checkedAt,
                        cachedAvailableUpdate = result.update,
                        showUpdateSheet = isManual,
                        showSubtleUpdateBanner = !isManual
                    )
                }

                is UpdateUiState.UpToDate,
                is UpdateUiState.NoRelease -> {
                    _state.value = _state.value.copy(
                        status = result,
                        lastCheckedAt = checkedAt,
                        cachedAvailableUpdate = null,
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

                else -> Unit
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
            showUpdateSheet = true,
            showSubtleUpdateBanner = false
        )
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

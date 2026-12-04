package com.liquidglass.app.feature.schedule.sync

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.liquidglass.app.data.auth.CredentialMetadata
import com.liquidglass.app.data.auth.CredentialStore
import com.liquidglass.app.data.auth.PacketCaptureManager
import com.liquidglass.app.data.auth.PortalCredentials
import com.liquidglass.app.data.network.TemporaryProxyManager
import com.liquidglass.app.data.network.TemporaryProxyState
import com.liquidglass.app.data.schedule.CqjtuApiClient
import com.liquidglass.app.data.schedule.CqjtuScheduleProvider
import com.liquidglass.app.data.schedule.PzhZhixingScheduleProvider
import com.liquidglass.app.data.schedule.ScheduleLocalStore
import com.liquidglass.app.data.schedule.ScheduleProvider
import com.liquidglass.app.data.schedule.ScheduleProviderOutcome
import com.liquidglass.app.data.schedule.ScheduleSyncRequest
import com.liquidglass.app.data.schedule.ZxPortalApiClient
import com.liquidglass.app.data.vpn.PortalCaptureVpnService
import com.liquidglass.app.data.vpn.VpnCaptureBridge
import com.liquidglass.app.data.vpn.VpnCaptureState
import com.liquidglass.app.domain.auth.AuthErrorCategory
import com.liquidglass.app.domain.auth.AuthStatus
import com.liquidglass.app.feature.schedule.model.ScheduleSchoolSource
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfig
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import com.liquidglass.app.feature.schedule.model.ScheduleUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class ScheduleSyncUiState(
    val authStatus: AuthStatus = AuthStatus.Unauthorized,
    val metadata: CredentialMetadata? = null,
    val lastSyncTimeMillis: Long = 0L,
    val lastSyncedEventCount: Int = 0,
    val statusMessage: String = "尚未配置智行门户授权凭据",
    val errorCategory: AuthErrorCategory = AuthErrorCategory.None,
    val errorDetail: String? = null,
    val isBusy: Boolean = false
)

/**
 * Lifecycle-aware ViewModel owning:
 * - Encrypted credential persistence (Android Keystore AES-256-GCM)
 * - Single-shot app-startup background verification & schedule sync (never re-triggered by recomposition or rotation)
 * - Local schedule & custom time-config persistence
 * - Local HTTP capture proxy (`proxy_capture.py` Android port)
 *
 * All network I/O runs strictly on Dispatchers.IO with bounded retries and safe fallback to local cache.
 */
class ScheduleSyncViewModel(application: Application) : AndroidViewModel(application) {
    private val credentialStore = CredentialStore(application)
    private val localStore = ScheduleLocalStore(application)
    private val apiClient = ZxPortalApiClient()
    private val cqjtuApiClient = CqjtuApiClient()
    private val providers: Map<ScheduleSchoolSource, ScheduleProvider> = mapOf(
        ScheduleSchoolSource.PZHU_ZHIXING to PzhZhixingScheduleProvider(apiClient),
        ScheduleSchoolSource.CQJTU to CqjtuScheduleProvider(cqjtuApiClient)
    )
    private val packetCaptureManager = PacketCaptureManager()
    private val temporaryProxyManager = TemporaryProxyManager(application, packetCaptureManager)

    val timeConfigState = ScheduleTimeConfigState()
    val scheduleState = ScheduleUiState(
        timeConfig = timeConfigState,
        onCoursesMutated = { persistAllAsync() }
    )

    private val _syncState = MutableStateFlow(ScheduleSyncUiState())
    val syncState: StateFlow<ScheduleSyncUiState> = _syncState.asStateFlow()

    private val _syncMonthCount = MutableStateFlow(ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT)
    val syncMonthCount: StateFlow<Int> = _syncMonthCount.asStateFlow()
    private var syncMonthCountCustomized: Boolean = false

    private val _activeSchoolSource = MutableStateFlow(ScheduleSchoolSource.PZHU_ZHIXING)
    val activeSchoolSource: StateFlow<ScheduleSchoolSource> = _activeSchoolSource.asStateFlow()

    private val _baseTeachingWeek = MutableStateFlow(ScheduleTimeConfig.BASE_CURRENT_WEEK)
    val baseTeachingWeek: StateFlow<Int> = _baseTeachingWeek.asStateFlow()

    val proxyState: StateFlow<TemporaryProxyState> = temporaryProxyManager.state
    val vpnState: StateFlow<VpnCaptureState> = VpnCaptureBridge.state

    private val startupSyncTriggered = AtomicBoolean(false)
    private var activeSyncJob: Job? = null

    init {
        restoreLocalData()
        observeVpnCapturedCredentials()
        triggerStartupSyncOnce()
    }

    private fun observeVpnCapturedCredentials() {
        viewModelScope.launch {
            VpnCaptureBridge.capturedEvents.collect { event ->
                if (event.isComplete) {
                    saveAndVerify(event.credentials)
                } else if (event.credentials.hasCookie || event.credentials.hasBearer) {
                    withContext(Dispatchers.IO) {
                        credentialStore.save(event.credentials)
                    }
                    _syncState.value = _syncState.value.copy(
                        metadata = event.credentials.toSafeMetadata()
                    )
                }
            }
        }
    }

    private fun restoreLocalData() {
        val saved = localStore.load()
        if (saved != null) {
            if (saved.sections.isNotEmpty()) {
                timeConfigState.sections.clear()
                timeConfigState.sections.addAll(saved.sections)
            }
            timeConfigState.defaultBreakMinutes = saved.defaultBreakMinutes
            timeConfigState.updateBoundaries(saved.afternoonBoundaryMinute, saved.eveningBoundaryMinute)
            _activeSchoolSource.value = saved.activeSchoolSource
            _baseTeachingWeek.value = saved.baseTeachingWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
            scheduleState.replaceFromPersistence(
                saved = saved.courses,
                demoCleared = saved.demoCoursesCleared,
                savedUserColors = saved.userTitleColors,
                savedAutoColors = saved.autoTitleColors,
                savedSchoolSource = saved.activeSchoolSource,
                savedBaseTeachingWeek = saved.baseTeachingWeek
            )
            _syncMonthCount.value = saved.syncMonthCount.coerceIn(1, 12)
            syncMonthCountCustomized = saved.syncMonthCountCustomized
            _syncState.value = _syncState.value.copy(lastSyncTimeMillis = saved.lastSyncTimeMillis)
        }
    }

    fun formatSyncRangeSummary(monthCount: Int = _syncMonthCount.value): String =
        apiClient.formatRangeSummary(monthCount)

    /**
     * Switches the active school schedule source without overwriting or clearing any other
     * school's synced courses or user-added manual courses.
     */
    fun updateSchoolSource(source: ScheduleSchoolSource) {
        if (_activeSchoolSource.value == source && scheduleState.activeSchoolSource == source) return
        _activeSchoolSource.value = source
        scheduleState.selectSchoolSource(source)
        _syncState.value = _syncState.value.copy(
            statusMessage = "已切换课表获取方式：${source.displayName}（已有本地与手动课程均已保留）",
            errorCategory = AuthErrorCategory.None,
            errorDetail = null
        )
        persistAllAsync()
    }

    /**
     * Updates the user-specified current teaching week (1..30) and refreshes the schedule display
     * immediately without triggering any network request.
     */
    fun updateBaseTeachingWeek(week: Int) {
        val safe = week.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
        _baseTeachingWeek.value = safe
        scheduleState.applyBaseTeachingWeek(safe)
        persistAllAsync()
    }

    /**
     * Updates user-configured sync month range without clearing any existing courses.
     * Takes effect automatically on the next sync.
     */
    fun updateSyncMonthCount(monthCount: Int) {
        val safe = monthCount.coerceIn(1, 12)
        if (_syncMonthCount.value == safe && syncMonthCountCustomized) return
        _syncMonthCount.value = safe
        syncMonthCountCustomized = true
        persistAllAsync()
    }

    fun persistScheduleAndTimeConfig() {
        persistAllAsync()
    }

    private fun saveAllSnapshot(lastSyncMillis: Long) {
        val coursesCopy = scheduleState.courses.toList()
        val demoCleared = scheduleState.demoCoursesCleared
        val monthCount = _syncMonthCount.value
        val customized = syncMonthCountCustomized
        val userColorsCopy = scheduleState.userTitleColors.toMap()
        val autoColorsCopy = scheduleState.autoTitleColors.toMap()
        val schoolSource = _activeSchoolSource.value
        val teachingWeek = _baseTeachingWeek.value
        localStore.save(
            courses = coursesCopy,
            timeConfig = timeConfigState,
            lastSyncTimeMillis = lastSyncMillis,
            demoCoursesCleared = demoCleared,
            syncMonthCount = monthCount,
            syncMonthCountCustomized = customized,
            userTitleColors = userColorsCopy,
            autoTitleColors = autoColorsCopy,
            activeSchoolSource = schoolSource,
            baseTeachingWeek = teachingWeek
        )
    }

    private fun persistAllAsync() {
        val lastSync = _syncState.value.lastSyncTimeMillis
        viewModelScope.launch(Dispatchers.IO) {
            saveAllSnapshot(lastSync)
        }
    }

    /**
     * Triggered strictly ONCE per ViewModel / app launch lifecycle.
     * Recomposition, tab switches, or configuration changes will never re-trigger this task.
     */
    fun triggerStartupSyncOnce() {
        if (!startupSyncTriggered.compareAndSet(false, true)) return
        launchVerifyAndSync(maxRetries = 2)
    }

    fun verifyAndSyncNow() {
        launchVerifyAndSync(maxRetries = 1)
    }

    private fun launchVerifyAndSync(maxRetries: Int) {
        if (activeSyncJob?.isActive == true) return
        activeSyncJob = viewModelScope.launch {
            _syncState.value = _syncState.value.copy(
                authStatus = AuthStatus.Checking,
                statusMessage = "正在检查授权凭据有效性…",
                errorCategory = AuthErrorCategory.None,
                errorDetail = null,
                isBusy = true
            )

            val cred = withContext(Dispatchers.IO) { credentialStore.load() }
            if (cred == null) {
                _syncState.value = _syncState.value.copy(
                    authStatus = AuthStatus.Unauthorized,
                    metadata = null,
                    statusMessage = "未授权，点击配置智行门户凭据",
                    errorCategory = AuthErrorCategory.MissingCredentials,
                    errorDetail = "请通过导入 cookies.json、本机抓包代理或手动填写完成首次授权。",
                    isBusy = false
                )
                return@launch
            }

            val selectedSource = _activeSchoolSource.value
            val provider = providers[selectedSource] ?: providers.getValue(ScheduleSchoolSource.PZHU_ZHIXING)

            val meta = cred.toSafeMetadata()
            val validationIssue = provider.validateCredentials(cred)
            if (validationIssue != null) {
                _syncState.value = _syncState.value.copy(
                    authStatus = if (validationIssue.errorCategory == AuthErrorCategory.MissingCredentials) {
                        AuthStatus.Unauthorized
                    } else {
                        AuthStatus.Expired
                    },
                    metadata = meta,
                    statusMessage = validationIssue.statusMessage,
                    errorCategory = validationIssue.errorCategory,
                    errorDetail = validationIssue.errorDetail,
                    isBusy = false
                )
                return@launch
            }

            // Credentials present & locally valid -> enter Syncing state on Dispatchers.IO via active provider
            val targetMonths = _syncMonthCount.value.coerceIn(1, 12)
            val request = ScheduleSyncRequest(
                credentials = cred,
                timeConfig = timeConfigState,
                monthCount = targetMonths,
                maxRetries = maxRetries.coerceAtMost(2)
            )
            _syncState.value = _syncState.value.copy(
                authStatus = AuthStatus.Syncing,
                metadata = meta,
                statusMessage = provider.syncingStatusMessage(request),
                isBusy = true
            )

            when (val outcome = provider.fetchAndParse(request)) {
                is ScheduleProviderOutcome.SessionExpired -> {
                    _syncState.value = _syncState.value.copy(
                        authStatus = AuthStatus.Expired,
                        metadata = meta,
                        statusMessage = "授权凭据已过期，请重新授权",
                        errorCategory = AuthErrorCategory.CredentialsExpired,
                        errorDetail = "${outcome.reason}（已保留本地课表数据）",
                        isBusy = false
                    )
                }

                is ScheduleProviderOutcome.NetworkError -> {
                    _syncState.value = _syncState.value.copy(
                        authStatus = AuthStatus.SyncFailed,
                        metadata = meta,
                        statusMessage = "课表同步失败，已保留本地课表",
                        errorCategory = AuthErrorCategory.NetworkUnavailable,
                        errorDetail = "${outcome.reason}（未修改已有课表，网络恢复后可重试）",
                        isBusy = false
                    )
                }

                is ScheduleProviderOutcome.ParseError -> {
                    _syncState.value = _syncState.value.copy(
                        authStatus = AuthStatus.SyncFailed,
                        metadata = meta,
                        statusMessage = outcome.reason,
                        errorCategory = AuthErrorCategory.ParseError,
                        errorDetail = outcome.detail,
                        isBusy = false
                    )
                }

                is ScheduleProviderOutcome.Success -> {
                    val hadDemoBeforeSync = !scheduleState.demoCoursesCleared
                    val mergedCount = scheduleState.mergeSyncedCourses(
                        incoming = outcome.courses,
                        succeededMonthKeys = outcome.succeededMonthKeys,
                        fullRangeSucceeded = outcome.fullRangeSucceeded,
                        providerId = provider.source.id,
                        replaceAllForProvider = outcome.replaceAllForProvider
                    )
                    if (mergedCount <= 0) {
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.SyncFailed,
                            metadata = meta,
                            statusMessage = "未获取到有效课表数据，已保留原有课表",
                            errorCategory = AuthErrorCategory.ParseError,
                            errorDetail = "同步返回的数据均不完整，未修改本地课表。",
                            isBusy = false
                        )
                        return@launch
                    }

                    val now = System.currentTimeMillis()
                    withContext(Dispatchers.IO) {
                        saveAllSnapshot(now)
                    }

                    if (!outcome.partialFailureDetail.isNullOrBlank()) {
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.SyncFailed,
                            metadata = cred.toSafeMetadata(now),
                            lastSyncTimeMillis = now,
                            lastSyncedEventCount = mergedCount,
                            statusMessage = "部分月份同步失败，已更新成功月份并保留旧数据",
                            errorCategory = AuthErrorCategory.NetworkUnavailable,
                            errorDetail = outcome.partialFailureDetail,
                            isBusy = false
                        )
                    } else {
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.Valid,
                            metadata = cred.toSafeMetadata(now),
                            lastSyncTimeMillis = now,
                            lastSyncedEventCount = mergedCount,
                            statusMessage = if (hadDemoBeforeSync) {
                                "首次同步成功（${outcome.rangeLabel}），已写入 $mergedCount 条课程并清理全部示例课程"
                            } else {
                                "同步成功（${outcome.rangeLabel}），已更新 $mergedCount 条课程"
                            },
                            errorCategory = AuthErrorCategory.None,
                            errorDetail = null,
                            isBusy = false
                        )
                    }
                }
            }
        }
    }

    fun importCredentialsFromJson(rawJson: String): Result<Unit> {
        val parsed = packetCaptureManager.parseImportedJson(rawJson)
        val cred = parsed.getOrElse { err ->
            _syncState.value = _syncState.value.copy(
                errorCategory = AuthErrorCategory.ParseError,
                errorDetail = err.message ?: "无法解析导入的 JSON 凭据"
            )
            return Result.failure(err)
        }
        saveAndVerify(cred)
        return Result.success(Unit)
    }

    fun saveManualCredentials(cookieHeader: String, bearerToken: String): Result<Unit> {
        val cred = packetCaptureManager.buildManualCredentials(cookieHeader, bearerToken).getOrElse { err ->
            _syncState.value = _syncState.value.copy(
                errorCategory = AuthErrorCategory.MissingCredentials,
                errorDetail = err.message
            )
            return Result.failure(err)
        }
        saveAndVerify(cred)
        return Result.success(Unit)
    }

    private fun saveAndVerify(cred: PortalCredentials) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(cred)
            }
            _syncState.value = _syncState.value.copy(
                metadata = cred.toSafeMetadata(),
                statusMessage = "凭据已加密保存，正在验证并同步课表…",
                errorCategory = AuthErrorCategory.None,
                errorDetail = null
            )
            activeSyncJob?.cancel()
            activeSyncJob = null
            verifyAndSyncNow()
        }
    }

    fun clearCredentials() {
        stopVpnCapture()
        temporaryProxyManager.stopTemporaryCapture()
        packetCaptureManager.reset()
        activeSyncJob?.cancel()
        activeSyncJob = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.clear()
            }
            _syncState.value = _syncState.value.copy(
                authStatus = AuthStatus.Unauthorized,
                metadata = null,
                statusMessage = "已清除本地授权凭据（本地课表仍保留）",
                errorCategory = AuthErrorCategory.None,
                errorDetail = null,
                isBusy = false
            )
        }
    }

    fun refreshProxyEnvironment() {
        temporaryProxyManager.detectEnvironment(viewModelScope)
    }

    fun startVpnCapture() {
        PortalCaptureVpnService.start(getApplication())
    }

    fun stopVpnCapture() {
        if (VpnCaptureBridge.state.value.isRunning) {
            PortalCaptureVpnService.stop(getApplication())
        }
    }

    fun onVpnPermissionDenied() {
        VpnCaptureBridge.reportPermissionDenied()
    }

    fun startAutoCapture() {
        temporaryProxyManager.startTemporaryCapture(viewModelScope) { captured, isComplete ->
            if (isComplete) {
                saveAndVerify(captured)
            } else if (captured.hasCookie || captured.hasBearer) {
                viewModelScope.launch(Dispatchers.IO) {
                    credentialStore.save(captured)
                }
                _syncState.value = _syncState.value.copy(
                    metadata = captured.toSafeMetadata()
                )
            }
        }
    }

    fun stopAutoCapture() {
        temporaryProxyManager.stopTemporaryCapture()
    }

    override fun onCleared() {
        super.onCleared()
        stopVpnCapture()
        temporaryProxyManager.release()
    }
}

package com.zhixu.app.feature.schedule.sync

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhixu.app.data.auth.CredentialMetadata
import com.zhixu.app.data.auth.CredentialStore
import com.zhixu.app.data.auth.PacketCaptureManager
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.homework.CalendarExportEventEntity
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.network.TemporaryProxyManager
import com.zhixu.app.data.network.TemporaryProxyState
import com.zhixu.app.data.schedule.ChaoxingScheduleProvider
import com.zhixu.app.data.schedule.ChaoxingScheduleRepository
import com.zhixu.app.data.schedule.ChaoxingSemesterSyncOutcome
import com.zhixu.app.data.schedule.PortalTimeConfigMapper
import com.zhixu.app.data.schedule.PzhZhixingScheduleProvider
import com.zhixu.app.data.schedule.ScheduleLocalStore
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.data.schedule.ScheduleProvider
import com.zhixu.app.data.schedule.ScheduleProviderOutcome
import com.zhixu.app.data.schedule.ScheduleSyncRequest
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.schedule.calendar.DeviceCalendarInfo
import com.zhixu.app.data.schedule.calendar.SystemCalendarSyncManager
import com.zhixu.app.data.schedule.maintenance.CredentialHealthState
import com.zhixu.app.data.schedule.maintenance.MaintenanceTrigger
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceEngine
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceScheduler
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceSnapshot
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceStore
import com.zhixu.app.data.schedule.maintenance.SyncOutcomeCategory
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import com.zhixu.app.data.schedule.reminder.ReminderScheduleSummary
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.data.vpn.PortalCaptureVpnService
import com.zhixu.app.data.vpn.VpnCaptureBridge
import com.zhixu.app.data.vpn.VpnCaptureState
import com.zhixu.app.domain.auth.AuthErrorCategory
import com.zhixu.app.domain.auth.AuthStatus
import com.zhixu.app.feature.schedule.model.PendingRemoteTimeConfigUpdate
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.SectionSlot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class ScheduleSyncUiState(
    val authStatus: AuthStatus = AuthStatus.Unauthorized,
    val metadata: CredentialMetadata? = null,
    val lastSyncTimeMillis: Long = 0L,
    val lastSyncedEventCount: Int = 0,
    val statusMessage: String = "尚未配置校园门户授权凭据",
    val errorCategory: AuthErrorCategory = AuthErrorCategory.None,
    val errorDetail: String? = null,
    val isBusy: Boolean = false
)

@Immutable
data class ChaoxingScheduleSyncUiState(
    val isLoggedIn: Boolean = false,
    val cookieSummary: String = "未登录学习通",
    val isSyncing: Boolean = false,
    val phaseText: String = "复用已有超星学习通登录态获取整学期课表",
    val currentWeek: Int = 0,
    val completedWeeks: Int = 0,
    val totalWeeks: Int = 0,
    val succeededWeeksCount: Int = 0,
    val failedWeeks: Map<Int, String> = emptyMap(),
    val totalSyncedCourses: Int = 0,
    val semesterMaxWeek: Int = 20,
    val timeConfigAutoSyncedCount: Int = 0,
    val errorMessage: String? = null,
    val warnings: List<String> = emptyList(),
    val lastSyncMillis: Long = 0L,
    val needsRelogin: Boolean = false
) {
    val progressFraction: Float
        get() = if (totalWeeks > 0) (completedWeeks.toFloat() / totalWeeks.toFloat()).coerceIn(0f, 1f) else 0f
}

@Immutable
data class CalendarSyncUiState(
    val isBusy: Boolean = false,
    val progressText: String = "",
    val calendars: List<DeviceCalendarInfo> = emptyList(),
    val statusMessage: String? = null
)

/**
 * Lifecycle-aware ViewModel owning:
 * - Campus Portal (企业微信门户) Enterprise WeChat encrypted credential persistence & monthly schedule sync
 * - Chaoxing (超星学习通) full-semester / incremental-week OkHttp schedule sync & automatic time-table sync
 * - Single-shot app-startup background verification & sync (never re-triggered by recomposition or rotation)
 * - Local schedule & custom time-config persistence
 */
class ScheduleSyncViewModel(application: Application) : AndroidViewModel(application) {
    private val credentialStore = CredentialStore(application)
    private val portalPrefs = application.getSharedPreferences("zx_portal_prefs", android.content.Context.MODE_PRIVATE)
    private val chaoxingCookieVault = ChaoxingCookieVault(application)
    private val localStore = ScheduleLocalStore(application)
    private val homeworkDao = HomeworkDatabase.getInstance(application).dao()
    private val apiClient = ZxPortalApiClient()
    private val chaoxingScheduleRepository = ChaoxingScheduleRepository(
        cookieProvider = { chaoxingCookieVault.getCookie() }
    )
    private val providers: Map<ScheduleSchoolSource, ScheduleProvider> = mapOf(
        ScheduleSchoolSource.CAMPUS_PORTAL to PzhZhixingScheduleProvider(apiClient),
        ScheduleSchoolSource.CHAOXING_KB to ChaoxingScheduleProvider(chaoxingScheduleRepository)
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

    private val _chaoxingSyncState = MutableStateFlow(ChaoxingScheduleSyncUiState())
    val chaoxingSyncState: StateFlow<ChaoxingScheduleSyncUiState> = _chaoxingSyncState.asStateFlow()

    private val _syncMonthCount = MutableStateFlow(ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT)
    val syncMonthCount: StateFlow<Int> = _syncMonthCount.asStateFlow()
    private var syncMonthCountCustomized: Boolean = false

    private val _activeSchoolSource = MutableStateFlow(ScheduleSchoolSource.CAMPUS_PORTAL)
    val activeSchoolSource: StateFlow<ScheduleSchoolSource> = _activeSchoolSource.asStateFlow()

    private val _baseTeachingWeek = MutableStateFlow(ScheduleTimeConfig.BASE_CURRENT_WEEK)
    val baseTeachingWeek: StateFlow<Int> = _baseTeachingWeek.asStateFlow()

    private val _portalHost = MutableStateFlow(loadPersistedPortalHost())
    val portalHost: StateFlow<String> = _portalHost.asStateFlow()

    private val _schoolTimeConfigs = MutableStateFlow(
        ScheduleSchoolSource.entries.associateWith { SchoolTimeConfigSnapshot.defaultFor(it) }
    )
    val schoolTimeConfigs: StateFlow<Map<ScheduleSchoolSource, SchoolTimeConfigSnapshot>> =
        _schoolTimeConfigs.asStateFlow()

    private val _pendingTimeConfigUpdates = MutableStateFlow<Map<ScheduleSchoolSource, PendingRemoteTimeConfigUpdate>>(emptyMap())
    val pendingTimeConfigUpdates: StateFlow<Map<ScheduleSchoolSource, PendingRemoteTimeConfigUpdate>> =
        _pendingTimeConfigUpdates.asStateFlow()

    private var semesterFirstWeekDateMillis: Long = 0L
    private var semesterMaxWeek: Int = 20
    private var baseTeachingWeekAnchoredMondayIso: String = ScheduleOccurrenceResolver.mondayIsoForMillis(System.currentTimeMillis())

    val reminderConfig: StateFlow<CourseReminderConfigEntity> = homeworkDao.observeReminderConfig()
        .map { it ?: CourseReminderConfigEntity(id = 1, enabled = false, leadMinutes = 15) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = CourseReminderConfigEntity(id = 1, enabled = false, leadMinutes = 15)
        )

    private val _lastReminderSummary = MutableStateFlow<ReminderScheduleSummary?>(null)
    val lastReminderSummary: StateFlow<ReminderScheduleSummary?> = _lastReminderSummary.asStateFlow()

    val exportedCalendarEvents: StateFlow<List<CalendarExportEventEntity>> =
        homeworkDao.observeCalendarExportEvents()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )

    private val _calendarSyncState = MutableStateFlow(CalendarSyncUiState())
    val calendarSyncState: StateFlow<CalendarSyncUiState> = _calendarSyncState.asStateFlow()

    val proxyState: StateFlow<TemporaryProxyState> = temporaryProxyManager.state
    val vpnState: StateFlow<VpnCaptureState> = VpnCaptureBridge.state
    val maintenanceState: StateFlow<ScheduleMaintenanceSnapshot> = ScheduleMaintenanceStore.snapshot

    private val startupSyncTriggered = AtomicBoolean(false)
    private var activeSyncJob: Job? = null
    @Volatile private var lastCapturedSignature: String = ""
    @Volatile private var lastCapturedTimestampMs: Long = 0L

    init {
        cleanupRemovedLegacyFiles(application)
        ScheduleMaintenanceStore.ensureLoaded(application)
        restoreLocalData()
        temporaryProxyManager.updateTargetHost(_portalHost.value)
        packetCaptureManager.reset(_portalHost.value)
        observeVpnCapturedCredentials()
        observeBackgroundMaintenanceUpdates()
        refreshChaoxingLoginStatus()
        viewModelScope.launch(Dispatchers.IO) {
            ScheduleMaintenanceEngine.refreshLocalCredentialHealthSnapshot(application, _activeSchoolSource.value)
        }
        triggerStartupSyncOnce()
        viewModelScope.launch(Dispatchers.IO) {
            CourseReminderScheduler.ensureNotificationChannel(application)
            val summary = CourseReminderScheduler.rescheduleAll(application)
            _lastReminderSummary.value = summary
            ScheduleWidgetProvider.refreshAllWidgets(application)
        }
    }

    private fun loadPersistedPortalHost(): String {
        val storedPref = PortalCredentials.normalizeHost(portalPrefs.getString(KEY_PORTAL_HOST, ""))
        if (PortalCredentials.isUsableHost(storedPref)) return storedPref
        val storedCredHost = runCatching {
            PortalCredentials.normalizeHost(credentialStore.load()?.host)
        }.getOrDefault("")
        if (PortalCredentials.isUsableHost(storedCredHost)) {
            portalPrefs.edit().putString(KEY_PORTAL_HOST, storedCredHost).apply()
            return storedCredHost
        }
        return PortalCredentials.DEFAULT_HOST
    }

    fun updatePortalHost(rawHost: String) {
        val normalized = PortalCredentials.normalizeHost(rawHost)
        val effective = if (PortalCredentials.isUsableHost(normalized)) normalized else ""
        _portalHost.value = effective
        portalPrefs.edit().putString(KEY_PORTAL_HOST, effective).apply()
        temporaryProxyManager.updateTargetHost(effective)
        packetCaptureManager.reset(effective)
    }

    private fun rememberPortalHostIfValid(rawHost: String) {
        val normalized = PortalCredentials.normalizeHost(rawHost)
        if (!PortalCredentials.isUsableHost(normalized)) return
        if (_portalHost.value != normalized) {
            _portalHost.value = normalized
            portalPrefs.edit().putString(KEY_PORTAL_HOST, normalized).apply()
            temporaryProxyManager.updateTargetHost(normalized)
        }
    }

    private fun cleanupRemovedLegacyFiles(application: Application) {
        viewModelScope.launch(Dispatchers.IO) {
            listOf("chaoxing_jw_token.enc", "chaoxing_jw_token.enc.tmp", "chaoxing_temp_ca.enc", "chaoxing_temp_ca.enc.tmp")
                .forEach { name -> runCatching { File(application.filesDir, name).delete() } }
        }
    }

    private fun observeBackgroundMaintenanceUpdates() {
        viewModelScope.launch {
            var lastSeenRevision = ScheduleMaintenanceEngine.dataRevision.value
            ScheduleMaintenanceEngine.dataRevision.collect { rev ->
                if (rev > lastSeenRevision) {
                    lastSeenRevision = rev
                    withContext(Dispatchers.IO) {
                        val updated = localStore.load()
                        if (updated != null) {
                            withContext(Dispatchers.Main) {
                                applyRestoredBundle(updated)
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            ScheduleMaintenanceStore.snapshot.collect { snap ->
                if (snap.activeSourceId != _activeSchoolSource.value.id) return@collect
                if (activeSyncJob?.isActive == true) return@collect
                val mappedAuth = when (snap.credentialHealth) {
                    CredentialHealthState.VALID, CredentialHealthState.EXPIRING_SOON -> AuthStatus.Valid
                    CredentialHealthState.EXPIRED -> AuthStatus.Expired
                    CredentialHealthState.VERIFY_FAILED -> AuthStatus.SyncFailed
                    CredentialHealthState.UNKNOWN -> AuthStatus.Unauthorized
                }
                val current = _syncState.value
                val nextStatusMsg = snap.lastSyncSummary.takeIf { it.isNotBlank() } ?: current.statusMessage
                if (current.authStatus != mappedAuth || current.lastSyncTimeMillis < snap.lastSyncAtMillis) {
                    val freshMeta = if (_activeSchoolSource.value == ScheduleSchoolSource.CAMPUS_PORTAL) {
                        withContext(Dispatchers.IO) { credentialStore.load()?.toSafeMetadata() }
                    } else {
                        current.metadata
                    }
                    _syncState.value = current.copy(
                        authStatus = mappedAuth,
                        metadata = freshMeta,
                        lastSyncTimeMillis = maxOf(current.lastSyncTimeMillis, snap.lastSyncAtMillis),
                        statusMessage = nextStatusMsg,
                        errorCategory = when (snap.lastSyncOutcome) {
                            SyncOutcomeCategory.CREDENTIAL_EXPIRED -> AuthErrorCategory.CredentialsExpired
                            SyncOutcomeCategory.NETWORK_ERROR, SyncOutcomeCategory.SERVER_ERROR -> AuthErrorCategory.NetworkUnavailable
                            SyncOutcomeCategory.PARSE_ERROR -> AuthErrorCategory.ParseError
                            SyncOutcomeCategory.UNAUTHORIZED -> AuthErrorCategory.MissingCredentials
                            else -> AuthErrorCategory.None
                        },
                        isBusy = snap.isRunning
                    )
                }
            }
        }
    }

    private fun observeVpnCapturedCredentials() {
        viewModelScope.launch {
            VpnCaptureBridge.capturedEvents.collect { event ->
                rememberPortalHostIfValid(event.credentials.host)
                if (event.isComplete) {
                    val signature = "${event.credentials.host}|${event.credentials.bearerToken.hashCode()}|${event.credentials.cookieHeader.hashCode()}"
                    val now = System.currentTimeMillis()
                    if (signature == lastCapturedSignature && (now - lastCapturedTimestampMs) < 3_000L) {
                        return@collect
                    }
                    lastCapturedSignature = signature
                    lastCapturedTimestampMs = now
                    // Verification, secure save, notification & sync are executed once in
                    // PortalCaptureVpnService -> ScheduleMaintenanceEngine (zero duplicate requests).
                    _syncState.value = _syncState.value.copy(
                        authStatus = AuthStatus.Checking,
                        metadata = event.credentials.toSafeMetadata(),
                        statusMessage = "已捕获完整凭据，正在验证并同步课表…",
                        errorCategory = AuthErrorCategory.None,
                        errorDetail = null,
                        isBusy = true
                    )
                } else if (event.credentials.hasCookie || event.credentials.hasBearer) {
                    // Never clobber an already-stored valid credential with a partial capture packet
                    val hasExistingComplete = withContext(Dispatchers.IO) {
                        credentialStore.load()?.isUsableForApi == true
                    }
                    if (!hasExistingComplete) {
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
    }

    private fun restoreLocalData() {
        val saved = localStore.load()
        if (saved != null) {
            applyRestoredBundle(saved)
        }
    }

    private fun applyRestoredBundle(saved: com.zhixu.app.data.schedule.PersistedScheduleBundle) {
            val restoredMap = LinkedHashMap<ScheduleSchoolSource, SchoolTimeConfigSnapshot>()
            ScheduleSchoolSource.entries.forEach { src ->
                restoredMap[src] = saved.schoolTimeConfigs[src] ?: SchoolTimeConfigSnapshot.defaultFor(src)
            }
            _schoolTimeConfigs.value = restoredMap

            val activeSnap = restoredMap[saved.activeSchoolSource]
                ?: SchoolTimeConfigSnapshot.defaultFor(saved.activeSchoolSource)
            timeConfigState.applySnapshot(activeSnap)

            _activeSchoolSource.value = saved.activeSchoolSource
            _baseTeachingWeek.value = saved.baseTeachingWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
            baseTeachingWeekAnchoredMondayIso = saved.baseTeachingWeekAnchoredMondayIso
                .takeIf { ScheduleOccurrenceResolver.parseIsoDate(it) != null }
                ?: ScheduleOccurrenceResolver.mondayIsoForMillis(System.currentTimeMillis())
            semesterFirstWeekDateMillis = saved.semesterFirstWeekDateMillis
            semesterMaxWeek = saved.semesterMaxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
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
            val cachedChaoxingCount = saved.courses.count {
                it.providerId == ScheduleSchoolSource.CHAOXING_KB.id
            }
            _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                semesterMaxWeek = semesterMaxWeek,
                totalSyncedCourses = cachedChaoxingCount,
                lastSyncMillis = if (saved.activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB) saved.lastSyncTimeMillis else 0L
            )
    }

    fun formatSyncRangeSummary(monthCount: Int = _syncMonthCount.value): String =
        apiClient.formatRangeSummary(monthCount)

    /**
     * Switches the active schedule source and immediately switches [timeConfigState] to that
     * school's independent timetable without overwriting or clearing any other school's data.
     */
    fun updateSchoolSource(source: ScheduleSchoolSource) {
        if (_activeSchoolSource.value == source && scheduleState.activeSchoolSource == source) return
        _activeSchoolSource.value = source
        val targetConfig = _schoolTimeConfigs.value[source] ?: SchoolTimeConfigSnapshot.defaultFor(source)
        timeConfigState.applySnapshot(targetConfig)
        scheduleState.selectSchoolSource(source)
        _syncState.value = _syncState.value.copy(
            statusMessage = "已切换课表来源：${source.displayName}（已自动切换至该校独立时间配置）",
            errorCategory = AuthErrorCategory.None,
            errorDetail = null
        )
        if (source == ScheduleSchoolSource.CHAOXING_KB) {
            refreshChaoxingLoginStatus()
        }
        viewModelScope.launch(Dispatchers.IO) {
            ScheduleMaintenanceEngine.refreshLocalCredentialHealthSnapshot(getApplication(), source)
        }
        persistAllAsync()
    }

    /**
     * Updates the user-specified current teaching week (1..30) and refreshes the schedule display
     * immediately without triggering any network request.
     */
    fun updateBaseTeachingWeek(week: Int) {
        val safe = week.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
        _baseTeachingWeek.value = safe
        baseTeachingWeekAnchoredMondayIso = ScheduleOccurrenceResolver.mondayIsoForMillis(System.currentTimeMillis())
        scheduleState.applyBaseTeachingWeek(safe)
        persistAllAsync()
    }

    /**
     * Updates user-configured Portal sync month range without clearing any existing courses.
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
            baseTeachingWeek = teachingWeek,
            baseTeachingWeekAnchoredMondayIso = baseTeachingWeekAnchoredMondayIso,
            semesterFirstWeekDateMillis = semesterFirstWeekDateMillis,
            semesterMaxWeek = semesterMaxWeek,
            schoolTimeConfigs = _schoolTimeConfigs.value
        )
        // Event-driven sync to desktop widgets & course reminder alarms (zero polling)
        val app = getApplication<Application>()
        ScheduleWidgetProvider.refreshAllWidgets(app)
        viewModelScope.launch(Dispatchers.IO) {
            _lastReminderSummary.value = CourseReminderScheduler.rescheduleAll(app)
        }
    }

    // =========================================================================
    // Course Class Reminder & Android System Calendar Integration
    // =========================================================================

    fun saveReminderSettings(enabled: Boolean, leadMinutes: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = CourseReminderScheduler.saveConfigAndReschedule(
                context = getApplication(),
                enabled = enabled,
                leadMinutes = leadMinutes
            )
            _lastReminderSummary.value = summary
        }
    }

    fun toggleReminderEnabled(enabled: Boolean) {
        saveReminderSettings(enabled = enabled, leadMinutes = reminderConfig.value.leadMinutes)
    }

    fun refreshWritableCalendars() {
        viewModelScope.launch {
            val list = SystemCalendarSyncManager.listWritableCalendars(getApplication())
            _calendarSyncState.value = _calendarSyncState.value.copy(calendars = list)
        }
    }

    fun exportScheduleToCalendar(targetCalendar: DeviceCalendarInfo) {
        if (_calendarSyncState.value.isBusy) return
        viewModelScope.launch {
            _calendarSyncState.value = _calendarSyncState.value.copy(
                isBusy = true,
                progressText = "正在准备课程数据…",
                statusMessage = null
            )
            withContext(Dispatchers.IO) {
                saveAllSnapshot(_syncState.value.lastSyncTimeMillis)
            }
            val result = SystemCalendarSyncManager.exportScheduleToCalendar(
                context = getApplication(),
                targetCalendar = targetCalendar,
                onProgress = { done, total ->
                    _calendarSyncState.value = _calendarSyncState.value.copy(
                        progressText = "正在写入 $done / $total…"
                    )
                }
            )
            val summaryText = when {
                result.errorMessage != null && result.totalOccurrences == 0 ->
                    "写入失败：${result.errorMessage}"
                result.totalOccurrences == 0 ->
                    "当前课表没有可写入的课程安排。"
                result.failedCount > 0 ->
                    "写入「${result.targetCalendarName}」完成：新增 ${result.insertedCount} 条 · 更新 ${result.updatedCount} 条 · 跳过重复 ${result.skippedCount} 条 · 失败 ${result.failedCount} 条（${result.errorMessage.orEmpty()}）"
                else ->
                    "已同步至「${result.targetCalendarName}」：新增 ${result.insertedCount} 条 · 更新 ${result.updatedCount} 条 · 跳过无变化 ${result.skippedCount} 条。"
            }
            _calendarSyncState.value = _calendarSyncState.value.copy(
                isBusy = false,
                progressText = "",
                statusMessage = summaryText
            )
        }
    }

    fun deleteAllExportedCalendarEvents() {
        if (_calendarSyncState.value.isBusy) return
        viewModelScope.launch {
            _calendarSyncState.value = _calendarSyncState.value.copy(
                isBusy = true,
                progressText = "正在按记录 ID 精准删除…",
                statusMessage = null
            )
            val result = SystemCalendarSyncManager.deleteAllExportedEvents(
                context = getApplication(),
                onProgress = { done, total ->
                    _calendarSyncState.value = _calendarSyncState.value.copy(
                        progressText = "正在删除 $done / $total…"
                    )
                }
            )
            val msg = when {
                result.errorMessage != null && result.deletedCount == 0 && result.alreadyGoneCount == 0 ->
                    "删除失败：${result.errorMessage}"
                result.failedCount > 0 ->
                    "删除完成：已删除 ${result.deletedCount} 条 · 已清理失效记录 ${result.alreadyGoneCount} 条 · 失败 ${result.failedCount} 条（已保留失败记录，可稍后重试）"
                else ->
                    "已精准删除 ${result.deletedCount} 条知序写入的日程（另清理 ${result.alreadyGoneCount} 条已手动移除的记录），您的其他系统日程未受影响。"
            }
            _calendarSyncState.value = _calendarSyncState.value.copy(
                isBusy = false,
                progressText = "",
                statusMessage = msg
            )
        }
    }

    // =========================================================================
    // Dual-School Independent Time Configuration & Priority Management
    // =========================================================================

    fun saveManualTimeConfigForSchool(
        school: ScheduleSchoolSource,
        sections: List<SectionSlot>
    ) {
        val cleaned = sections
            .filter { it.startMinute in 0 until 24 * 60 && it.endMinute > it.startMinute && it.endMinute <= 24 * 60 }
            .sortedBy { it.startMinute }
            .mapIndexed { idx, slot -> SectionSlot(section = idx + 1, startMinute = slot.startMinute, endMinute = slot.endMinute) }
        if (cleaned.isEmpty()) return

        val (afternoon, evening) = ScheduleTimeConfigState.inferPeriodBoundaries(cleaned)
        val shortBreaks = cleaned.zipWithNext().map { (a, b) -> b.startMinute - a.endMinute }.filter { it in 0..30 }
        val breakMin = if (shortBreaks.isNotEmpty()) shortBreaks.sorted()[shortBreaks.size / 2] else 10

        val now = System.currentTimeMillis()
        val updated = SchoolTimeConfigSnapshot(
            schoolSource = school,
            sections = cleaned,
            defaultBreakMinutes = breakMin,
            afternoonBoundaryMinute = afternoon,
            eveningBoundaryMinute = evening,
            origin = TimeConfigOrigin.USER_MANUAL,
            lastSyncedAtMillis = now,
            mappingSummary = "用户手动配置（共 ${cleaned.size} 节）"
        )
        _schoolTimeConfigs.value = _schoolTimeConfigs.value + (school to updated)
        _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value - school
        if (_activeSchoolSource.value == school) {
            timeConfigState.applySnapshot(updated)
        }
        persistAllAsync()
    }

    fun acceptPendingRemoteTimeConfig(school: ScheduleSchoolSource) {
        val pending = _pendingTimeConfigUpdates.value[school] ?: return
        val (afternoon, evening) = ScheduleTimeConfigState.inferPeriodBoundaries(pending.sections)
        val shortBreaks = pending.sections.zipWithNext().map { (a, b) -> b.startMinute - a.endMinute }.filter { it in 0..30 }
        val breakMin = if (shortBreaks.isNotEmpty()) shortBreaks.sorted()[shortBreaks.size / 2] else 10

        val updated = SchoolTimeConfigSnapshot(
            schoolSource = school,
            sections = pending.sections,
            defaultBreakMinutes = breakMin,
            afternoonBoundaryMinute = afternoon,
            eveningBoundaryMinute = evening,
            origin = TimeConfigOrigin.AUTO_MAPPED,
            lastSyncedAtMillis = pending.detectedAtMillis,
            mappingSummary = pending.summary
        )
        _schoolTimeConfigs.value = _schoolTimeConfigs.value + (school to updated)
        _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value - school
        if (_activeSchoolSource.value == school) {
            timeConfigState.applySnapshot(updated)
        }
        persistAllAsync()
    }

    fun dismissPendingRemoteTimeConfig(school: ScheduleSchoolSource) {
        _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value - school
    }

    fun resetTimeConfigToDefault(school: ScheduleSchoolSource) {
        val def = SchoolTimeConfigSnapshot.defaultFor(school)
        _schoolTimeConfigs.value = _schoolTimeConfigs.value + (school to def)
        _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value - school
        if (_activeSchoolSource.value == school) {
            timeConfigState.applySnapshot(def)
        }
        persistAllAsync()
    }

    /**
     * Applies an auto-derived remote timetable for [school] while strictly respecting user manual edits:
     * - If current config is DEFAULT or AUTO_MAPPED -> applies & persists immediately.
     * - If current config is USER_MANUAL and incoming timetable differs -> NEVER silently overwrites;
     *   records a [PendingRemoteTimeConfigUpdate] so the UI can prompt the user cleanly.
     * Returns the count of sections applied (or 0 if deferred to user confirmation).
     */
    private fun applyAutoMappedTimeConfigWithPriority(
        school: ScheduleSchoolSource,
        incomingSections: List<SectionSlot>,
        summary: String,
        nowMillis: Long
    ): Int {
        val cleaned = incomingSections
            .filter { it.section in 1..20 && it.startMinute in 0 until 24 * 60 && it.endMinute > it.startMinute && it.endMinute <= 24 * 60 }
            .distinctBy { it.section }
            .sortedBy { it.section }
        if (cleaned.size < 2) return 0

        val existing = _schoolTimeConfigs.value[school] ?: SchoolTimeConfigSnapshot.defaultFor(school)
        val sameAsExisting = existing.sections.size == cleaned.size &&
            existing.sections.zip(cleaned).all { (a, b) ->
                a.section == b.section && a.startMinute == b.startMinute && a.endMinute == b.endMinute
            }

        if (existing.origin == TimeConfigOrigin.USER_MANUAL) {
            if (!sameAsExisting) {
                _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value + (
                    school to PendingRemoteTimeConfigUpdate(
                        schoolSource = school,
                        sections = cleaned,
                        summary = summary,
                        detectedAtMillis = nowMillis
                    )
                )
            }
            return 0
        }

        val (afternoon, evening) = ScheduleTimeConfigState.inferPeriodBoundaries(cleaned)
        val shortBreaks = cleaned.zipWithNext().map { (a, b) -> b.startMinute - a.endMinute }.filter { it in 0..30 }
        val breakMin = if (shortBreaks.isNotEmpty()) shortBreaks.sorted()[shortBreaks.size / 2] else 10

        val updated = SchoolTimeConfigSnapshot(
            schoolSource = school,
            sections = cleaned,
            defaultBreakMinutes = breakMin,
            afternoonBoundaryMinute = afternoon,
            eveningBoundaryMinute = evening,
            origin = TimeConfigOrigin.AUTO_MAPPED,
            lastSyncedAtMillis = nowMillis,
            mappingSummary = summary
        )
        _schoolTimeConfigs.value = _schoolTimeConfigs.value + (school to updated)
        _pendingTimeConfigUpdates.value = _pendingTimeConfigUpdates.value - school
        if (_activeSchoolSource.value == school) {
            timeConfigState.applySnapshot(updated)
        }
        return cleaned.size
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
        val selectedSource = _activeSchoolSource.value
        if (selectedSource == ScheduleSchoolSource.CHAOXING_KB) {
            launchChaoxingSyncInternal(explicitWeeks = null, maxRetriesPerWeek = maxRetries.coerceAtMost(1))
            return
        }

        // Existing Campus Portal (企业微信门户) Enterprise WeChat sync flow — 100% preserved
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
                    statusMessage = "未授权，点击配置校园门户凭据",
                    errorCategory = AuthErrorCategory.MissingCredentials,
                    errorDetail = "请通过临时 VPN 自动捕获、导入 cookies.json 或手动填写完成首次授权。",
                    isBusy = false
                )
                return@launch
            }
            rememberPortalHostIfValid(cred.host)

            val provider = providers.getValue(ScheduleSchoolSource.CAMPUS_PORTAL)
            val meta = cred.toSafeMetadata()
            val validationIssue = provider.validateCredentials(cred)
            if (validationIssue != null) {
                val isExpiredIssue = validationIssue.errorCategory != AuthErrorCategory.MissingCredentials
                _syncState.value = _syncState.value.copy(
                    authStatus = if (!isExpiredIssue) {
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
                ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                    context = getApplication(),
                    source = ScheduleSchoolSource.CAMPUS_PORTAL,
                    outcome = if (isExpiredIssue) SyncOutcomeCategory.CREDENTIAL_EXPIRED else SyncOutcomeCategory.UNAUTHORIZED,
                    detailMessage = validationIssue.statusMessage
                )
                return@launch
            }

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
                    ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                        context = getApplication(),
                        source = ScheduleSchoolSource.CAMPUS_PORTAL,
                        outcome = SyncOutcomeCategory.CREDENTIAL_EXPIRED,
                        detailMessage = outcome.reason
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
                    ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                        context = getApplication(),
                        source = ScheduleSchoolSource.CAMPUS_PORTAL,
                        outcome = if (outcome.isServerError) SyncOutcomeCategory.SERVER_ERROR else SyncOutcomeCategory.NETWORK_ERROR,
                        detailMessage = outcome.reason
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
                    ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                        context = getApplication(),
                        source = ScheduleSchoolSource.CAMPUS_PORTAL,
                        outcome = SyncOutcomeCategory.PARSE_ERROR,
                        detailMessage = outcome.reason
                    )
                }

                is ScheduleProviderOutcome.Success -> {
                    val activeCreds = outcome.refreshedCredentials?.also { renewed ->
                        withContext(Dispatchers.IO) { credentialStore.save(renewed) }
                    } ?: cred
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
                        ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                            context = getApplication(),
                            source = ScheduleSchoolSource.CAMPUS_PORTAL,
                            outcome = SyncOutcomeCategory.PARSE_ERROR,
                            detailMessage = "未获取到有效课表数据"
                        )
                        return@launch
                    }

                    val now = System.currentTimeMillis()
                    // Auto-infer Campus Portal's independent 45+10+45 timetable from 课务类 courses ONLY
                    val portalCourses = scheduleState.courses.filter {
                        it.effectiveProviderId == ScheduleSchoolSource.CAMPUS_PORTAL.id
                    }
                    PortalTimeConfigMapper.inferFromCourses(portalCourses)?.let { mapped ->
                        applyAutoMappedTimeConfigWithPriority(
                            school = ScheduleSchoolSource.CAMPUS_PORTAL,
                            incomingSections = mapped.sections,
                            summary = mapped.summary,
                            nowMillis = now
                        )
                    }
                    withContext(Dispatchers.IO) {
                        saveAllSnapshot(now)
                    }

                    if (!outcome.partialFailureDetail.isNullOrBlank()) {
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.SyncFailed,
                            metadata = activeCreds.toSafeMetadata(now),
                            lastSyncTimeMillis = now,
                            lastSyncedEventCount = mergedCount,
                            statusMessage = "部分月份同步失败，已更新成功月份并保留旧数据",
                            errorCategory = AuthErrorCategory.NetworkUnavailable,
                            errorDetail = outcome.partialFailureDetail,
                            isBusy = false
                        )
                        ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                            context = getApplication(),
                            source = ScheduleSchoolSource.CAMPUS_PORTAL,
                            outcome = SyncOutcomeCategory.NETWORK_ERROR,
                            detailMessage = outcome.partialFailureDetail
                        )
                    } else {
                        val okMessage = if (hadDemoBeforeSync) {
                            "首次同步成功（${outcome.rangeLabel}），已写入 $mergedCount 条课程并清理全部示例课程"
                        } else {
                            "同步成功（${outcome.rangeLabel}），已更新 $mergedCount 条课程"
                        }
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.Valid,
                            metadata = activeCreds.toSafeMetadata(now),
                            lastSyncTimeMillis = now,
                            lastSyncedEventCount = mergedCount,
                            statusMessage = okMessage,
                            errorCategory = AuthErrorCategory.None,
                            errorDetail = null,
                            isBusy = false
                        )
                        ScheduleMaintenanceEngine.recordForegroundSyncSuccess(
                            context = getApplication(),
                            source = ScheduleSchoolSource.CAMPUS_PORTAL,
                            courses = scheduleState.courses.toList(),
                            summary = okMessage,
                            credentials = activeCreds,
                            tokenRenewed = outcome.refreshedCredentials != null
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // Chaoxing (超星学习通) Full-Semester & Incremental Schedule Sync
    // Reuses existing ChaoxingCookieVault login session without extra login flow.
    // =========================================================================

    fun refreshChaoxingLoginStatus() {
        val cookie = chaoxingCookieVault.getCookie()
        val loggedIn = cookie.isNotBlank()
        val summary = ChaoxingCookieVault.redactedSummary(cookie)
        val cur = _chaoxingSyncState.value
        _chaoxingSyncState.value = cur.copy(
            isLoggedIn = loggedIn,
            cookieSummary = summary,
            needsRelogin = if (loggedIn) false else cur.needsRelogin,
            phaseText = if (!cur.isSyncing && cur.errorMessage == null && cur.totalSyncedCourses == 0) {
                if (loggedIn) "已复用学习通登录状态，点击下方按钮获取整学期课表" else "尚未登录学习通，请先登录学习通账号"
            } else {
                cur.phaseText
            }
        )
        if (_activeSchoolSource.value == ScheduleSchoolSource.CHAOXING_KB && !cur.isSyncing) {
            if (!loggedIn && _syncState.value.authStatus != AuthStatus.Unauthorized) {
                _syncState.value = _syncState.value.copy(
                    authStatus = AuthStatus.Unauthorized,
                    statusMessage = "尚未登录学习通，请先登录学习通账号"
                )
            }
        }
    }

    fun syncChaoxingFullSemester() {
        if (activeSyncJob?.isActive == true) return
        if (_activeSchoolSource.value != ScheduleSchoolSource.CHAOXING_KB) {
            updateSchoolSource(ScheduleSchoolSource.CHAOXING_KB)
        }
        launchChaoxingSyncInternal(explicitWeeks = null, maxRetriesPerWeek = 1)
    }

    fun syncChaoxingWeekRange(startWeek: Int, endWeek: Int) {
        if (activeSyncJob?.isActive == true) return
        val s = startWeek.coerceIn(1, semesterMaxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
        val e = endWeek.coerceIn(s, semesterMaxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
        if (_activeSchoolSource.value != ScheduleSchoolSource.CHAOXING_KB) {
            updateSchoolSource(ScheduleSchoolSource.CHAOXING_KB)
        }
        launchChaoxingSyncInternal(explicitWeeks = (s..e).toList(), maxRetriesPerWeek = 1)
    }

    fun retryFailedChaoxingWeeks() {
        if (activeSyncJob?.isActive == true) return
        val retryList = _chaoxingSyncState.value.failedWeeks.keys.sorted()
        if (retryList.isEmpty()) {
            syncChaoxingFullSemester()
            return
        }
        launchChaoxingSyncInternal(explicitWeeks = retryList, maxRetriesPerWeek = 1)
    }

    fun cancelChaoxingSync() {
        val job = activeSyncJob ?: return
        if (job.isActive && _chaoxingSyncState.value.isSyncing) {
            job.cancel(CancellationException("用户取消获取"))
            activeSyncJob = null
            _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                isSyncing = false,
                phaseText = "已取消课表获取（原有课表未受影响）",
                errorMessage = null
            )
            _syncState.value = _syncState.value.copy(
                authStatus = if (chaoxingCookieVault.hasCookie()) AuthStatus.Valid else AuthStatus.Unauthorized,
                statusMessage = "已取消学习通课表获取",
                isBusy = false
            )
        }
    }

    private fun launchChaoxingSyncInternal(explicitWeeks: List<Int>?, maxRetriesPerWeek: Int) {
        val cookie = chaoxingCookieVault.getCookie()
        val loggedIn = cookie.isNotBlank()
        val summary = ChaoxingCookieVault.redactedSummary(cookie)
        if (!loggedIn) {
            _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                isLoggedIn = false,
                cookieSummary = summary,
                isSyncing = false,
                needsRelogin = false,
                phaseText = "直接复用作业页的学习通登录态，登录后即可获取整学期课表与学校时间表",
                errorMessage = null
            )
            _syncState.value = _syncState.value.copy(
                authStatus = AuthStatus.Unauthorized,
                statusMessage = "尚未登录学习通，请先完成学习通登录",
                errorCategory = AuthErrorCategory.MissingCredentials,
                errorDetail = "学习通课表直接复用已有的学习通登录态，无需单独授权。",
                isBusy = false
            )
            return
        }

        val probeWeek = _baseTeachingWeek.value.coerceIn(1, semesterMaxWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))

        activeSyncJob = viewModelScope.launch {
            _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                isLoggedIn = true,
                cookieSummary = summary,
                isSyncing = true,
                needsRelogin = false,
                phaseText = if (explicitWeeks != null) {
                    "正在同步指定周次（共 ${explicitWeeks.size} 周）…"
                } else {
                    "正在连接学习通课表接口，读取学期总周数与时间表…"
                },
                currentWeek = explicitWeeks?.firstOrNull() ?: probeWeek,
                completedWeeks = 0,
                totalWeeks = explicitWeeks?.size ?: semesterMaxWeek,
                succeededWeeksCount = 0,
                failedWeeks = emptyMap(),
                errorMessage = null,
                warnings = emptyList()
            )
            _syncState.value = _syncState.value.copy(
                authStatus = AuthStatus.Syncing,
                statusMessage = "正在通过学习通接口获取课表…",
                errorCategory = AuthErrorCategory.None,
                errorDetail = null,
                isBusy = true
            )

            try {
                val outcome = chaoxingScheduleRepository.syncWeeks(
                    fallbackTimeConfig = timeConfigState,
                    explicitWeeks = explicitWeeks,
                    probeWeek = probeWeek,
                    maxRetriesPerWeek = maxRetriesPerWeek,
                    onProgress = { progress ->
                        _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                            isSyncing = true,
                            phaseText = progress.phaseText,
                            currentWeek = progress.currentWeek,
                            completedWeeks = progress.completedWeeks,
                            totalWeeks = progress.totalWeeks,
                            succeededWeeksCount = progress.succeededWeeks,
                            totalSyncedCourses = progress.collectedLessonCount
                        )
                        _syncState.value = _syncState.value.copy(
                            statusMessage = progress.phaseText
                        )
                    }
                )

                when (outcome) {
                    is ChaoxingSemesterSyncOutcome.AuthExpired -> {
                        _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                            isSyncing = false,
                            needsRelogin = true,
                            phaseText = "学习通登录已过期，请重新登录学习通",
                            errorMessage = outcome.reason
                        )
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.Expired,
                            statusMessage = "学习通登录已过期，请重新登录",
                            errorCategory = AuthErrorCategory.CredentialsExpired,
                            errorDetail = "${outcome.reason}（原有课表数据均已保留）",
                            isBusy = false
                        )
                        ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                            context = getApplication(),
                            source = ScheduleSchoolSource.CHAOXING_KB,
                            outcome = SyncOutcomeCategory.CREDENTIAL_EXPIRED,
                            detailMessage = outcome.reason
                        )
                    }

                    is ChaoxingSemesterSyncOutcome.Failed -> {
                        _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                            isSyncing = false,
                            failedWeeks = outcome.failedWeeks,
                            phaseText = "课表获取失败，已保留原有课表",
                            errorMessage = outcome.reason
                        )
                        _syncState.value = _syncState.value.copy(
                            authStatus = AuthStatus.SyncFailed,
                            statusMessage = "学习通课表同步失败，已保留本地课表",
                            errorCategory = AuthErrorCategory.NetworkUnavailable,
                            errorDetail = outcome.reason,
                            isBusy = false
                        )
                        ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                            context = getApplication(),
                            source = ScheduleSchoolSource.CHAOXING_KB,
                            outcome = if (outcome.reason.contains("HTTP 5")) SyncOutcomeCategory.SERVER_ERROR else SyncOutcomeCategory.NETWORK_ERROR,
                            detailMessage = outcome.reason
                        )
                    }

                    is ChaoxingSemesterSyncOutcome.Success -> {
                        val now = System.currentTimeMillis()
                        // 1. Auto-apply Chaoxing's independent school bell timetable respecting user manual edits
                        val appliedSectionsCount = if (outcome.syncedSections.isNotEmpty()) {
                            applyAutoMappedTimeConfigWithPriority(
                                school = ScheduleSchoolSource.CHAOXING_KB,
                                incomingSections = outcome.syncedSections,
                                summary = "已同步学习通 ${outcome.syncedSections.size} 节学校时间表",
                                nowMillis = now
                            )
                        } else {
                            0
                        }

                        // 2. Update semester metadata & calibrate current teaching week in UTC+8
                        if (outcome.maxWeek in 1..ScheduleUiState.MAX_TEACHING_WEEK) {
                            semesterMaxWeek = outcome.maxWeek
                        }
                        if (outcome.firstWeekDateMillis > 0L) {
                            semesterFirstWeekDateMillis = outcome.firstWeekDateMillis
                        }
                        outcome.resolvedCurrentWeek?.let { realWeek ->
                            _baseTeachingWeek.value = realWeek
                            scheduleState.applyBaseTeachingWeek(realWeek)
                        }

                        // 3. Commit valid courses atomically AFTER all weeks complete (never wiping failed weeks or empty semester!)
                        val hadDemoBefore = !scheduleState.demoCoursesCleared
                        val mergedCount = if (outcome.courses.isNotEmpty()) {
                            scheduleState.mergeSyncedCourses(
                                incoming = outcome.courses,
                                succeededWeeks = outcome.succeededWeeks,
                                fullRangeSucceeded = outcome.isFullSemester,
                                providerId = ScheduleSchoolSource.CHAOXING_KB.id,
                                replaceAllForProvider = outcome.isFullSemester
                            )
                        } else {
                            0
                        }

                        withContext(Dispatchers.IO) { saveAllSnapshot(now) }

                        val totalStoredChaoxing = scheduleState.courses.count {
                            it.providerId == ScheduleSchoolSource.CHAOXING_KB.id
                        }
                        val hasFailedWeeks = outcome.failedWeeks.isNotEmpty()
                        val summaryLine = buildString {
                            if (mergedCount > 0) {
                                append("同步完成：共 $totalStoredChaoxing 节课程，成功 ${outcome.succeededWeeks.size} 周")
                                if (hasFailedWeeks) append("，失败 ${outcome.failedWeeks.size} 周")
                                if (appliedSectionsCount > 0) append(" · 已自动应用 $appliedSectionsCount 节时间表")
                            } else {
                                append("接口成功返回 ${outcome.succeededWeeks.size} 周，但未发现课程安排（未清空原有课表）")
                            }
                        }

                        _chaoxingSyncState.value = _chaoxingSyncState.value.copy(
                            isSyncing = false,
                            phaseText = summaryLine,
                            completedWeeks = outcome.succeededWeeks.size + outcome.failedWeeks.size,
                            totalWeeks = outcome.succeededWeeks.size + outcome.failedWeeks.size,
                            succeededWeeksCount = outcome.succeededWeeks.size,
                            failedWeeks = outcome.failedWeeks,
                            totalSyncedCourses = totalStoredChaoxing,
                            semesterMaxWeek = semesterMaxWeek,
                            timeConfigAutoSyncedCount = appliedSectionsCount,
                            errorMessage = if (hasFailedWeeks) {
                                "以下周次获取失败：${outcome.failedWeeks.keys.sorted().joinToString("、") { "第${it}周" }}（已保留原有数据，可单独重试）"
                            } else {
                                null
                            },
                            warnings = outcome.warnings,
                            lastSyncMillis = now
                        )

                        val statusMsg = when {
                            mergedCount == 0 -> "未获取到有效学习通课程，已保留原有课表"
                            hasFailedWeeks -> "部分周次同步失败，已更新成功周次并保留旧数据"
                            hadDemoBefore -> "首次同步成功（学习通整学期），已写入 $mergedCount 条课程并清理示例课程"
                            else -> "同步成功（学习通课表），共 $totalStoredChaoxing 条课程"
                        }
                        _syncState.value = _syncState.value.copy(
                            authStatus = if (hasFailedWeeks || mergedCount == 0) AuthStatus.SyncFailed else AuthStatus.Valid,
                            lastSyncTimeMillis = now,
                            lastSyncedEventCount = totalStoredChaoxing,
                            statusMessage = statusMsg,
                            errorCategory = if (hasFailedWeeks) AuthErrorCategory.NetworkUnavailable else AuthErrorCategory.None,
                            errorDetail = if (hasFailedWeeks) _chaoxingSyncState.value.errorMessage else null,
                            isBusy = false
                        )
                        if (hasFailedWeeks || mergedCount == 0) {
                            ScheduleMaintenanceEngine.recordForegroundSyncIssue(
                                context = getApplication(),
                                source = ScheduleSchoolSource.CHAOXING_KB,
                                outcome = if (hasFailedWeeks) SyncOutcomeCategory.NETWORK_ERROR else SyncOutcomeCategory.PARSE_ERROR,
                                detailMessage = statusMsg
                            )
                        } else {
                            ScheduleMaintenanceEngine.recordForegroundSyncSuccess(
                                context = getApplication(),
                                source = ScheduleSchoolSource.CHAOXING_KB,
                                courses = scheduleState.courses.toList(),
                                summary = statusMsg
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                // Clean cancellation already handled in cancelChaoxingSync()
            }
        }
    }

    // =========================================================================
    // Existing Campus Portal (企业微信门户) Enterprise WeChat Credential Methods
    // Preserved 100% unchanged!
    // =========================================================================

    fun importCredentialsFromJson(rawJson: String): Result<Unit> {
        val parsed = packetCaptureManager.parseImportedJson(rawJson, fallbackHost = _portalHost.value)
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

    fun saveManualCredentials(
        cookieHeader: String,
        bearerToken: String,
        host: String = _portalHost.value
    ): Result<Unit> {
        val cred = packetCaptureManager.buildManualCredentials(
            cookieHeader = cookieHeader,
            bearerToken = bearerToken,
            host = host
        ).getOrElse { err ->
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
        rememberPortalHostIfValid(cred.host)
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                credentialStore.save(cred)
                ScheduleMaintenanceEngine.onCredentialsRecovered(
                    context = getApplication(),
                    source = ScheduleSchoolSource.CAMPUS_PORTAL,
                    credentials = cred
                )
            }
            val isPortalActive = _activeSchoolSource.value == ScheduleSchoolSource.CAMPUS_PORTAL
            _syncState.value = _syncState.value.copy(
                metadata = cred.toSafeMetadata(),
                statusMessage = if (isPortalActive) {
                    "凭据已加密保存，正在验证并同步课表…"
                } else {
                    "企业微信门户凭据已加密保存"
                },
                errorCategory = AuthErrorCategory.None,
                errorDetail = null
            )
            if (isPortalActive) {
                activeSyncJob?.cancel()
                activeSyncJob = null
                verifyAndSyncNow()
            }
        }
    }

    // =========================================================================
    // Background Periodic Sync & Credential Maintenance Controls (Settings UI)
    // =========================================================================

    fun setBackgroundAutoSyncEnabled(enabled: Boolean) {
        ScheduleMaintenanceScheduler.updateConfig(
            context = getApplication(),
            autoSyncEnabled = enabled
        )
    }

    fun setBackgroundSyncIntervalHours(hours: Int) {
        ScheduleMaintenanceScheduler.updateConfig(
            context = getApplication(),
            intervalHours = hours
        )
    }

    fun triggerImmediateMaintenanceSync() {
        if (activeSyncJob?.isActive == true || maintenanceState.value.isRunning) return
        viewModelScope.launch {
            ScheduleMaintenanceEngine.runMaintenance(
                context = getApplication(),
                trigger = MaintenanceTrigger.IMMEDIATE_MANUAL
            )
        }
    }

    fun acknowledgeForegroundExpiryPrompt() {
        ScheduleMaintenanceEngine.acknowledgeForegroundExpiryPrompt(getApplication())
    }

    fun onChaoxingCredentialsRecovered() {
        refreshChaoxingLoginStatus()
        viewModelScope.launch(Dispatchers.IO) {
            ScheduleMaintenanceEngine.onCredentialsRecovered(
                context = getApplication(),
                source = ScheduleSchoolSource.CHAOXING_KB
            )
        }
        if (_activeSchoolSource.value == ScheduleSchoolSource.CHAOXING_KB) {
            syncChaoxingFullSemester()
        }
    }

    fun clearCredentials() {
        stopVpnCapture()
        temporaryProxyManager.stopTemporaryCapture()
        packetCaptureManager.reset(_portalHost.value)
        activeSyncJob?.cancel()
        activeSyncJob = null
        lastCapturedSignature = ""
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
        temporaryProxyManager.updateTargetHost(_portalHost.value)
        temporaryProxyManager.detectEnvironment(viewModelScope)
    }

    fun startVpnCapture() {
        PortalCaptureVpnService.start(getApplication(), targetHost = _portalHost.value)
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
        temporaryProxyManager.updateTargetHost(_portalHost.value)
        temporaryProxyManager.startTemporaryCapture(viewModelScope) { captured, isComplete ->
            rememberPortalHostIfValid(captured.host)
            if (isComplete) {
                saveAndVerify(captured)
            } else if (captured.hasCookie || captured.hasBearer) {
                viewModelScope.launch(Dispatchers.IO) {
                    if (credentialStore.load()?.isUsableForApi != true) {
                        credentialStore.save(captured)
                    }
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
        activeSyncJob?.cancel()
        temporaryProxyManager.release()
    }

    companion object {
        private const val KEY_PORTAL_HOST = "portal_host"
    }
}

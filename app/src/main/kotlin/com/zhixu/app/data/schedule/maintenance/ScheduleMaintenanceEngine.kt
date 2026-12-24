package com.zhixu.app.data.schedule.maintenance

import android.content.Context
import com.zhixu.app.AppForegroundTracker
import com.zhixu.app.data.auth.CredentialStore
import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.schedule.ChaoxingScheduleRepository
import com.zhixu.app.data.schedule.ChaoxingSemesterSyncOutcome
import com.zhixu.app.data.schedule.PortalBatchFetchOutcome
import com.zhixu.app.data.schedule.PortalFetchOutcome
import com.zhixu.app.data.schedule.PortalTimeConfigMapper
import com.zhixu.app.data.schedule.ScheduleLocalStore
import com.zhixu.app.data.schedule.ScheduleOccurrenceResolver
import com.zhixu.app.data.schedule.YearMonth
import com.zhixu.app.data.schedule.ZxEventParser
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.schedule.reminder.CourseReminderScheduler
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SchoolTimeConfigSnapshot
import com.zhixu.app.feature.schedule.model.TimeConfigOrigin
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

data class MaintenanceRunResult(
    val outcome: SyncOutcomeCategory,
    val health: CredentialHealthState,
    val summary: String,
    val dataChanged: Boolean = false
)

data class VpnVerificationResult(
    val verified: Boolean,
    val summary: String,
    val notifiedInBackground: Boolean
)

/**
 * Shared, mutex-protected background & foreground schedule maintenance engine.
 *
 * Architectural guarantees:
 * - Reuses existing [CredentialStore], [ChaoxingCookieVault], [ZxPortalApiClient],
 *   [ChaoxingScheduleRepository], and [ScheduleLocalStore] — zero parallel request stack.
 * - All network, parsing, and persistence work executes strictly on [Dispatchers.IO].
 * - Global [syncMutex] guarantees at most ONE sync/maintenance operation runs at any time.
 * - Course fingerprint diffing avoids redundant disk writes, widget redraws, and UI recompositions
 *   when remote data has not changed.
 * - Confirmed credential expiry pauses periodic background sync and triggers a deduplicated
 *   background notification or foreground prompt until credentials recover.
 */
object ScheduleMaintenanceEngine {
    private val syncMutex = Mutex()

    private val _dataRevision = MutableStateFlow(0L)
    /** Incremented ONLY when background maintenance persists actual course/timetable changes. */
    val dataRevision: StateFlow<Long> = _dataRevision.asStateFlow()

    private val _inAppNoticeEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Lightweight foreground toast/banner messages (e.g., VPN verified while app is foreground). */
    val inAppNoticeEvents: SharedFlow<String> = _inAppNoticeEvents.asSharedFlow()

    private val vpnNotifiedLock = Any()
    @Volatile private var lastVpnSuccessSignature: String = ""
    @Volatile private var lastVpnSuccessAtMillis: Long = 0L

    /**
     * Executes a single mutually-exclusive credential check + incremental schedule sync.
     */
    suspend fun runMaintenance(
        context: Context,
        trigger: MaintenanceTrigger
    ): MaintenanceRunResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val initialSnap = ScheduleMaintenanceStore.ensureLoaded(appContext)
        val now = System.currentTimeMillis()

        // Skip periodic background runs when disabled or paused due to confirmed expiry
        if (trigger == MaintenanceTrigger.PERIODIC_WORKER) {
            if (!initialSnap.config.autoSyncEnabled) {
                return@withContext MaintenanceRunResult(
                    outcome = SyncOutcomeCategory.IDLE,
                    health = initialSnap.credentialHealth,
                    summary = "后台自动同步已关闭"
                )
            }
            if (initialSnap.config.pausedDueToExpiry) {
                return@withContext MaintenanceRunResult(
                    outcome = SyncOutcomeCategory.SKIPPED_EXPIRED_PAUSED,
                    health = CredentialHealthState.EXPIRED,
                    summary = "凭证已过期，已暂停后台自动同步"
                )
            }
        }

        // Coalesce duplicate non-manual triggers that fire right after an already completed sync
        if (ScheduleMaintenancePolicy.shouldCoalesceTrigger(trigger, initialSnap.lastSyncAtMillis, now)) {
            return@withContext MaintenanceRunResult(
                outcome = initialSnap.lastSyncOutcome,
                health = initialSnap.credentialHealth,
                summary = "刚刚已完成同步，跳过重复触发"
            )
        }

        syncMutex.withLock {
            ScheduleMaintenanceStore.setRunning(appContext, true)
            try {
                val localStore = ScheduleLocalStore(appContext)
                val persisted = localStore.load()
                val activeSource = persisted?.activeSchoolSource ?: ScheduleSchoolSource.CAMPUS_PORTAL
                when (activeSource) {
                    ScheduleSchoolSource.CAMPUS_PORTAL -> runPortalMaintenance(appContext, localStore, persisted, trigger)
                    ScheduleSchoolSource.CHAOXING_KB -> runChaoxingMaintenance(appContext, localStore, persisted, trigger)
                }
            } finally {
                ScheduleMaintenanceStore.setRunning(appContext, false)
            }
        }
    }

    /**
     * Verifies VPN-captured complete credentials against the portal server on IO, updates encrypted
     * storage, clears expiry state, resumes background sync, and sends a deduplicated notification
     * (or foreground light prompt) ONLY when verification succeeds.
     */
    suspend fun verifyAndCommitVpnCapture(
        context: Context,
        credentials: PortalCredentials
    ): VpnVerificationResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!credentials.isUsableForApi) {
            return@withContext VpnVerificationResult(
                verified = false,
                summary = "捕获的凭证尚不完整，未发送成功通知",
                notifiedInBackground = false
            )
        }

        val sig = "${credentials.host}|${credentials.bearerToken.hashCode()}|${credentials.cookieHeader.hashCode()}"
        val now = System.currentTimeMillis()
        val apiClient = ZxPortalApiClient()
        val cal = Calendar.getInstance()
        val currentMonth = YearMonth(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)

        // Verify with a real single-month portal API request before declaring success
        when (val probe = apiClient.fetchSingleMonth(credentials, currentMonth)) {
            is PortalFetchOutcome.Success -> {
                val finalCreds = probe.refreshedCredentials ?: credentials
                CredentialStore(appContext).save(finalCreds)
                onCredentialsRecovered(
                    context = appContext,
                    source = ScheduleSchoolSource.CAMPUS_PORTAL,
                    credentials = finalCreds
                )

                val shouldNotifyThisCapture = synchronized(vpnNotifiedLock) {
                    if (sig == lastVpnSuccessSignature && (now - lastVpnSuccessAtMillis) < 30_000L) {
                        false
                    } else {
                        lastVpnSuccessSignature = sig
                        lastVpnSuccessAtMillis = now
                        true
                    }
                }

                var notifiedInBg = false
                if (shouldNotifyThisCapture) {
                    if (AppForegroundTracker.isForeground) {
                        _inAppNoticeEvents.tryEmit("凭证获取并验证成功，已恢复自动同步")
                    } else {
                        notifiedInBg = ScheduleAuthNotificationHelper.notifyVpnCaptureVerifiedSuccess(
                            context = appContext,
                            syncedSummary = "校园门户凭证已验证有效，点击快速返回知序查看课程"
                        )
                    }
                }

                VpnVerificationResult(
                    verified = true,
                    summary = "VPN 凭证已验证有效",
                    notifiedInBackground = notifiedInBg
                )
            }

            is PortalFetchOutcome.SessionExpired -> {
                VpnVerificationResult(
                    verified = false,
                    summary = "捕获到的凭证已失效，未通过验证：${probe.reason}",
                    notifiedInBackground = false
                )
            }

            is PortalFetchOutcome.NetworkError -> {
                VpnVerificationResult(
                    verified = false,
                    summary = "凭证校验网络失败：${probe.reason}",
                    notifiedInBackground = false
                )
            }

            is PortalFetchOutcome.ServerError -> {
                VpnVerificationResult(
                    verified = false,
                    summary = "凭证校验服务端异常：${probe.reason}",
                    notifiedInBackground = false
                )
            }
        }
    }

    /**
     * Records a successful foreground sync performed by [ScheduleSyncViewModel] so the maintenance
     * snapshot, fingerprint, credential health, and WorkManager schedule stay 100% consistent.
     */
    fun recordForegroundSyncSuccess(
        context: Context,
        source: ScheduleSchoolSource,
        courses: List<CourseItem>,
        summary: String,
        credentials: PortalCredentials? = null,
        tokenRenewed: Boolean = false
    ) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val fingerprint = ScheduleMaintenancePolicy.computeCoursesFingerprint(courses)
        val hasChaoxing = ChaoxingCookieVault(appContext).hasCookie()
        val health = ScheduleMaintenancePolicy.evaluateCredentialHealth(
            source = source,
            portalCredentials = credentials,
            hasChaoxingCookie = hasChaoxing,
            confirmedExpired = false,
            lastVerifyFailed = false,
            nowMillis = now
        )
        val meta = credentials?.toSafeMetadata(now)
        val detail = buildCredentialDetail(source, health, meta?.remainingSummary, meta?.jwtExpiresAtMillis)

        val prev = ScheduleMaintenanceStore.ensureLoaded(appContext)
        val wasPaused = prev.config.pausedDueToExpiry
        ScheduleAuthNotificationHelper.cancelCredentialExpiredNotification(appContext)

        val updated = ScheduleMaintenanceStore.update(appContext) { cur ->
            cur.copy(
                config = cur.config.copy(pausedDueToExpiry = false),
                activeSourceId = source.id,
                credentialHealth = health,
                credentialDetail = detail,
                tokenExpiresAtMillis = meta?.jwtExpiresAtMillis ?: 0L,
                lastSyncAtMillis = now,
                lastSyncOutcome = when {
                    tokenRenewed -> SyncOutcomeCategory.TOKEN_RENEWED
                    fingerprint == cur.lastCourseFingerprint -> SyncOutcomeCategory.SUCCESS_UNCHANGED
                    else -> SyncOutcomeCategory.SUCCESS_UPDATED
                },
                lastSyncSummary = summary,
                lastCourseFingerprint = fingerprint,
                expiryAlertPending = false,
                expiryNotificationSentAtMillis = 0L
            )
        }
        if (wasPaused && updated.config.autoSyncEnabled) {
            ScheduleMaintenanceScheduler.syncScheduleWithConfig(appContext, updated.config)
        }
    }

    /**
     * Records a foreground auth/network/server failure so settings & expiry alerts reflect truth.
     */
    fun recordForegroundSyncIssue(
        context: Context,
        source: ScheduleSchoolSource,
        outcome: SyncOutcomeCategory,
        detailMessage: String
    ) {
        val appContext = context.applicationContext
        if (outcome == SyncOutcomeCategory.CREDENTIAL_EXPIRED) {
            handleConfirmedExpiry(appContext, source, detailMessage)
        } else {
            val now = System.currentTimeMillis()
            val health = if (outcome == SyncOutcomeCategory.UNAUTHORIZED) {
                CredentialHealthState.UNKNOWN
            } else {
                CredentialHealthState.VERIFY_FAILED
            }
            ScheduleMaintenanceStore.update(appContext) { cur ->
                cur.copy(
                    activeSourceId = source.id,
                    credentialHealth = health,
                    credentialDetail = detailMessage.ifBlank { outcome.label },
                    lastSyncAtMillis = now,
                    lastSyncOutcome = outcome,
                    lastSyncSummary = detailMessage.ifBlank { outcome.label }
                )
            }
        }
    }

    /**
     * Called when user recovers credentials via VPN, JSON import, manual input, or Chaoxing login.
     * Clears expiry flags, cancels notifications, and resumes periodic WorkManager scheduling.
     */
    fun onCredentialsRecovered(
        context: Context,
        source: ScheduleSchoolSource,
        credentials: PortalCredentials? = null
    ) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val hasChaoxing = ChaoxingCookieVault(appContext).hasCookie()
        val health = ScheduleMaintenancePolicy.evaluateCredentialHealth(
            source = source,
            portalCredentials = credentials,
            hasChaoxingCookie = hasChaoxing,
            confirmedExpired = false,
            lastVerifyFailed = false,
            nowMillis = now
        )
        val meta = credentials?.toSafeMetadata(now)
        val detail = buildCredentialDetail(source, health, meta?.remainingSummary, meta?.jwtExpiresAtMillis)

        ScheduleAuthNotificationHelper.cancelCredentialExpiredNotification(appContext)
        val updated = ScheduleMaintenanceStore.update(appContext) { cur ->
            cur.copy(
                config = cur.config.copy(pausedDueToExpiry = false),
                activeSourceId = source.id,
                credentialHealth = health,
                credentialDetail = detail,
                tokenExpiresAtMillis = meta?.jwtExpiresAtMillis ?: 0L,
                expiryAlertPending = false,
                expiryNotificationSentAtMillis = 0L
            )
        }
        ScheduleMaintenanceScheduler.syncScheduleWithConfig(appContext, updated.config)
    }

    fun acknowledgeForegroundExpiryPrompt(context: Context) {
        ScheduleMaintenanceStore.update(context.applicationContext) { cur ->
            cur.copy(expiryAlertPending = false)
        }
    }

    fun refreshLocalCredentialHealthSnapshot(context: Context, activeSource: ScheduleSchoolSource) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val creds = CredentialStore(appContext).load()
        val hasChaoxing = ChaoxingCookieVault(appContext).hasCookie()
        val curSnap = ScheduleMaintenanceStore.ensureLoaded(appContext)
        val wasConfirmedExpired = curSnap.credentialHealth == CredentialHealthState.EXPIRED &&
            curSnap.activeSourceId == activeSource.id
        val wasVerifyFailed = curSnap.credentialHealth == CredentialHealthState.VERIFY_FAILED &&
            curSnap.activeSourceId == activeSource.id
        val health = ScheduleMaintenancePolicy.evaluateCredentialHealth(
            source = activeSource,
            portalCredentials = creds,
            hasChaoxingCookie = hasChaoxing,
            confirmedExpired = wasConfirmedExpired,
            lastVerifyFailed = wasVerifyFailed,
            nowMillis = now
        )
        val meta = creds?.toSafeMetadata(now)
        val detail = buildCredentialDetail(activeSource, health, meta?.remainingSummary, meta?.jwtExpiresAtMillis)
        ScheduleMaintenanceStore.update(appContext) { cur ->
            cur.copy(
                activeSourceId = activeSource.id,
                credentialHealth = health,
                credentialDetail = detail,
                tokenExpiresAtMillis = if (activeSource == ScheduleSchoolSource.CAMPUS_PORTAL) {
                    meta?.jwtExpiresAtMillis ?: 0L
                } else {
                    0L
                }
            )
        }
        if (health == CredentialHealthState.EXPIRED && !curSnap.config.pausedDueToExpiry) {
            handleConfirmedExpiry(appContext, activeSource, "本地检测到令牌有效期已过")
        }
    }

    // =========================================================================
    // Internal Source-Specific Maintenance Implementations (IO only)
    // =========================================================================

    private suspend fun runPortalMaintenance(
        appContext: Context,
        localStore: ScheduleLocalStore,
        persisted: com.zhixu.app.data.schedule.PersistedScheduleBundle?,
        trigger: MaintenanceTrigger
    ): MaintenanceRunResult {
        val now = System.currentTimeMillis()
        val credStore = CredentialStore(appContext)
        val creds = credStore.load()
        if (creds == null || !creds.isUsableForApi) {
            val summary = "尚未配置有效的校园门户凭证"
            ScheduleMaintenanceStore.update(appContext) { cur ->
                cur.copy(
                    activeSourceId = ScheduleSchoolSource.CAMPUS_PORTAL.id,
                    credentialHealth = CredentialHealthState.UNKNOWN,
                    credentialDetail = summary,
                    tokenExpiresAtMillis = 0L,
                    lastSyncAtMillis = now,
                    lastSyncOutcome = SyncOutcomeCategory.UNAUTHORIZED,
                    lastSyncSummary = summary
                )
            }
            return MaintenanceRunResult(SyncOutcomeCategory.UNAUTHORIZED, CredentialHealthState.UNKNOWN, summary)
        }

        // Pre-check JWT expiry locally before making doomed requests
        val meta = creds.toSafeMetadata(now)
        if (meta.isLocallyExpired) {
            return handleConfirmedExpiry(
                appContext = appContext,
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                reason = "本地检测到门户访问令牌已过期，请重新授权"
            )
        }

        val timeConfig = ScheduleTimeConfigState().apply {
            val snap = persisted?.schoolTimeConfigs?.get(ScheduleSchoolSource.CAMPUS_PORTAL)
                ?: SchoolTimeConfigSnapshot.defaultFor(ScheduleSchoolSource.CAMPUS_PORTAL)
            applySnapshot(snap)
        }
        val monthCount = (persisted?.syncMonthCount ?: ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT).coerceIn(1, 12)
        val apiClient = ZxPortalApiClient()
        val batchOutcome = apiClient.fetchRecentMonthsResilient(
            credentials = creds,
            monthCount = monthCount,
            perMonthRetries = if (trigger == MaintenanceTrigger.PERIODIC_WORKER) 1 else 2
        )

        return when (batchOutcome) {
            is PortalBatchFetchOutcome.SessionExpired -> {
                handleConfirmedExpiry(
                    appContext = appContext,
                    source = ScheduleSchoolSource.CAMPUS_PORTAL,
                    reason = batchOutcome.reason
                )
            }

            is PortalBatchFetchOutcome.BatchResult -> {
                // Save legitimately rotated session cookies / bearer token if portal returned any
                val renewedCreds = batchOutcome.refreshedCredentials
                if (renewedCreds != null) {
                    credStore.save(renewedCreds)
                }
                val latestCreds = renewedCreds ?: creds

                if (batchOutcome.allFailed) {
                    val outcomeCat = if (batchOutcome.hadServerError) {
                        SyncOutcomeCategory.SERVER_ERROR
                    } else {
                        SyncOutcomeCategory.NETWORK_ERROR
                    }
                    val reason = batchOutcome.failedMonths.firstOrNull()?.second ?: outcomeCat.label
                    return recordTransientFailure(appContext, ScheduleSchoolSource.CAMPUS_PORTAL, latestCreds, outcomeCat, reason)
                }

                val parsedResult = ZxEventParser.parseMonthPayloadsWithSource(
                    monthPayloads = batchOutcome.succeededMonths,
                    timeConfig = timeConfig
                )
                val parsedCourses = parsedResult.getOrElse { err ->
                    return recordTransientFailure(
                        appContext = appContext,
                        source = ScheduleSchoolSource.CAMPUS_PORTAL,
                        portalCreds = latestCreds,
                        outcome = SyncOutcomeCategory.PARSE_ERROR,
                        reason = "课表解析失败：${err.message ?: "数据结构异常"}"
                    )
                }
                if (parsedCourses.isEmpty()) {
                    val rangeLabel = apiClient.formatRangeSummary(monthCount)
                    return recordTransientFailure(
                        appContext = appContext,
                        source = ScheduleSchoolSource.CAMPUS_PORTAL,
                        portalCreds = latestCreds,
                        outcome = SyncOutcomeCategory.PARSE_ERROR,
                        reason = "未获取到有效课程（$rangeLabel），已保留本地课表"
                    )
                }

                val succeededKeys = batchOutcome.succeededMonths.map { it.first.key }.toSet()
                val existingCourses = persisted?.courses.orEmpty()
                val mergedCourses = mergePortalCourses(
                    existing = existingCourses,
                    incoming = parsedCourses,
                    succeededMonthKeys = succeededKeys,
                    fullRangeSucceeded = batchOutcome.allSucceeded
                )

                val prevFingerprint = persisted?.let { ScheduleMaintenancePolicy.computeCoursesFingerprint(it.courses) }
                    ?: ScheduleMaintenanceStore.current(appContext).lastCourseFingerprint
                val nextFingerprint = ScheduleMaintenancePolicy.computeCoursesFingerprint(mergedCourses)
                val dataChanged = nextFingerprint != prevFingerprint

                val nowDone = System.currentTimeMillis()
                if (dataChanged) {
                    persistMergedBundle(
                        appContext = appContext,
                        localStore = localStore,
                        persisted = persisted,
                        mergedCourses = mergedCourses,
                        timeConfig = timeConfig,
                        activeSource = ScheduleSchoolSource.CAMPUS_PORTAL,
                        nowMillis = nowDone
                    )
                    _dataRevision.value = _dataRevision.value + 1L
                }

                val newMeta = latestCreds.toSafeMetadata(nowDone)
                val health = ScheduleMaintenancePolicy.evaluateCredentialHealth(
                    source = ScheduleSchoolSource.CAMPUS_PORTAL,
                    portalCredentials = latestCreds,
                    hasChaoxingCookie = false,
                    confirmedExpired = false,
                    lastVerifyFailed = false,
                    nowMillis = nowDone
                )
                val outcomeCat = when {
                    renewedCreds != null -> SyncOutcomeCategory.TOKEN_RENEWED
                    dataChanged -> SyncOutcomeCategory.SUCCESS_UPDATED
                    else -> SyncOutcomeCategory.SUCCESS_UNCHANGED
                }
                val summary = when (outcomeCat) {
                    SyncOutcomeCategory.TOKEN_RENEWED ->
                        if (dataChanged) "凭证已自动续期，课表已更新（${mergedCourses.size} 节）" else "凭证已自动续期，课表无变化"
                    SyncOutcomeCategory.SUCCESS_UPDATED ->
                        "同步完成，已更新课表（共 ${mergedCourses.size} 节）"
                    else ->
                        "检查完成，凭证有效且课表无变化"
                }

                ScheduleAuthNotificationHelper.cancelCredentialExpiredNotification(appContext)
                ScheduleMaintenanceStore.update(appContext) { cur ->
                    cur.copy(
                        config = cur.config.copy(pausedDueToExpiry = false),
                        activeSourceId = ScheduleSchoolSource.CAMPUS_PORTAL.id,
                        credentialHealth = health,
                        credentialDetail = buildCredentialDetail(
                            ScheduleSchoolSource.CAMPUS_PORTAL,
                            health,
                            newMeta.remainingSummary,
                            newMeta.jwtExpiresAtMillis
                        ),
                        tokenExpiresAtMillis = newMeta.jwtExpiresAtMillis ?: 0L,
                        lastSyncAtMillis = nowDone,
                        lastSyncOutcome = outcomeCat,
                        lastSyncSummary = summary,
                        lastCourseFingerprint = nextFingerprint,
                        expiryAlertPending = false,
                        expiryNotificationSentAtMillis = 0L
                    )
                }

                MaintenanceRunResult(
                    outcome = outcomeCat,
                    health = health,
                    summary = summary,
                    dataChanged = dataChanged
                )
            }
        }
    }

    private suspend fun runChaoxingMaintenance(
        appContext: Context,
        localStore: ScheduleLocalStore,
        persisted: com.zhixu.app.data.schedule.PersistedScheduleBundle?,
        trigger: MaintenanceTrigger
    ): MaintenanceRunResult {
        val now = System.currentTimeMillis()
        val vault = ChaoxingCookieVault(appContext)
        if (!vault.hasCookie()) {
            val summary = "尚未登录超星学习通"
            ScheduleMaintenanceStore.update(appContext) { cur ->
                cur.copy(
                    activeSourceId = ScheduleSchoolSource.CHAOXING_KB.id,
                    credentialHealth = CredentialHealthState.UNKNOWN,
                    credentialDetail = summary,
                    tokenExpiresAtMillis = 0L,
                    lastSyncAtMillis = now,
                    lastSyncOutcome = SyncOutcomeCategory.UNAUTHORIZED,
                    lastSyncSummary = summary
                )
            }
            return MaintenanceRunResult(SyncOutcomeCategory.UNAUTHORIZED, CredentialHealthState.UNKNOWN, summary)
        }

        val timeConfig = ScheduleTimeConfigState().apply {
            val snap = persisted?.schoolTimeConfigs?.get(ScheduleSchoolSource.CHAOXING_KB)
                ?: SchoolTimeConfigSnapshot.defaultFor(ScheduleSchoolSource.CHAOXING_KB)
            applySnapshot(snap)
        }
        val maxWeek = (persisted?.semesterMaxWeek ?: 20).coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
        val currentWeek = (persisted?.baseTeachingWeek ?: ScheduleTimeConfig.BASE_CURRENT_WEEK).coerceIn(1, maxWeek)
        // Lightweight incremental probe: sync current week + next week during background maintenance
        val targetWeeks = if (trigger == MaintenanceTrigger.PERIODIC_WORKER) {
            listOfNotNull(currentWeek, (currentWeek + 1).takeIf { it <= maxWeek }).distinct()
        } else {
            null
        }

        val repo = ChaoxingScheduleRepository(cookieProvider = { vault.getCookie() })
        return when (
            val outcome = repo.syncWeeks(
                fallbackTimeConfig = timeConfig,
                explicitWeeks = targetWeeks,
                probeWeek = currentWeek,
                maxRetriesPerWeek = 1
            )
        ) {
            is ChaoxingSemesterSyncOutcome.AuthExpired -> {
                handleConfirmedExpiry(
                    appContext = appContext,
                    source = ScheduleSchoolSource.CHAOXING_KB,
                    reason = outcome.reason
                )
            }

            is ChaoxingSemesterSyncOutcome.Failed -> {
                val isServer = outcome.reason.contains("HTTP 5", ignoreCase = true)
                recordTransientFailure(
                    appContext = appContext,
                    source = ScheduleSchoolSource.CHAOXING_KB,
                    portalCreds = null,
                    outcome = if (isServer) SyncOutcomeCategory.SERVER_ERROR else SyncOutcomeCategory.NETWORK_ERROR,
                    reason = outcome.reason
                )
            }

            is ChaoxingSemesterSyncOutcome.Success -> {
                val existingCourses = persisted?.courses.orEmpty()
                val mergedCourses = if (outcome.courses.isNotEmpty()) {
                    mergeChaoxingCourses(
                        existing = existingCourses,
                        incoming = outcome.courses,
                        succeededWeeks = outcome.succeededWeeks,
                        replaceAllForProvider = outcome.isFullSemester
                    )
                } else {
                    existingCourses
                }

                val prevFingerprint = persisted?.let { ScheduleMaintenancePolicy.computeCoursesFingerprint(it.courses) }
                    ?: ScheduleMaintenanceStore.current(appContext).lastCourseFingerprint
                val nextFingerprint = ScheduleMaintenancePolicy.computeCoursesFingerprint(mergedCourses)
                val dataChanged = outcome.courses.isNotEmpty() && nextFingerprint != prevFingerprint
                val nowDone = System.currentTimeMillis()

                if (dataChanged) {
                    persistMergedBundle(
                        appContext = appContext,
                        localStore = localStore,
                        persisted = persisted,
                        mergedCourses = mergedCourses,
                        timeConfig = timeConfig,
                        activeSource = ScheduleSchoolSource.CHAOXING_KB,
                        nowMillis = nowDone
                    )
                    _dataRevision.value = _dataRevision.value + 1L
                }

                val outcomeCat = if (dataChanged) {
                    SyncOutcomeCategory.SUCCESS_UPDATED
                } else {
                    SyncOutcomeCategory.SUCCESS_UNCHANGED
                }
                val summary = if (dataChanged) {
                    "学习通课表已更新（检查 ${outcome.succeededWeeks.size} 周）"
                } else {
                    "检查完成，学习通登录有效且课表无变化"
                }

                ScheduleAuthNotificationHelper.cancelCredentialExpiredNotification(appContext)
                ScheduleMaintenanceStore.update(appContext) { cur ->
                    cur.copy(
                        config = cur.config.copy(pausedDueToExpiry = false),
                        activeSourceId = ScheduleSchoolSource.CHAOXING_KB.id,
                        credentialHealth = CredentialHealthState.VALID,
                        credentialDetail = "学习通登录态有效",
                        tokenExpiresAtMillis = 0L,
                        lastSyncAtMillis = nowDone,
                        lastSyncOutcome = outcomeCat,
                        lastSyncSummary = summary,
                        lastCourseFingerprint = nextFingerprint,
                        expiryAlertPending = false,
                        expiryNotificationSentAtMillis = 0L
                    )
                }

                MaintenanceRunResult(
                    outcome = outcomeCat,
                    health = CredentialHealthState.VALID,
                    summary = summary,
                    dataChanged = dataChanged
                )
            }
        }
    }

    private fun handleConfirmedExpiry(
        appContext: Context,
        source: ScheduleSchoolSource,
        reason: String
    ): MaintenanceRunResult {
        val now = System.currentTimeMillis()
        val prev = ScheduleMaintenanceStore.ensureLoaded(appContext)
        val shouldNotifyBg = !AppForegroundTracker.isForeground &&
            ScheduleMaintenancePolicy.shouldSendExpiryNotification(prev.expiryNotificationSentAtMillis, now)

        var notifiedAt = prev.expiryNotificationSentAtMillis
        if (shouldNotifyBg) {
            val posted = ScheduleAuthNotificationHelper.notifyCredentialExpired(
                context = appContext,
                source = source,
                detailHint = reason
            )
            if (posted) {
                notifiedAt = now
            }
        }

        val updated = ScheduleMaintenanceStore.update(appContext) { cur ->
            cur.copy(
                config = cur.config.copy(pausedDueToExpiry = true),
                activeSourceId = source.id,
                credentialHealth = CredentialHealthState.EXPIRED,
                credentialDetail = reason.ifBlank { "${source.shortName}凭证已过期，请重新获取" },
                lastSyncAtMillis = now,
                lastSyncOutcome = SyncOutcomeCategory.CREDENTIAL_EXPIRED,
                lastSyncSummary = "凭证已过期，已暂停自动同步",
                nextScheduledAtMillis = 0L,
                expiryAlertPending = true,
                expiryNotificationSentAtMillis = notifiedAt
            )
        }
        // Cancel periodic WorkManager job until user recovers credentials
        ScheduleMaintenanceScheduler.syncScheduleWithConfig(appContext, updated.config)

        return MaintenanceRunResult(
            outcome = SyncOutcomeCategory.CREDENTIAL_EXPIRED,
            health = CredentialHealthState.EXPIRED,
            summary = updated.lastSyncSummary,
            dataChanged = false
        )
    }

    private fun recordTransientFailure(
        appContext: Context,
        source: ScheduleSchoolSource,
        portalCreds: PortalCredentials?,
        outcome: SyncOutcomeCategory,
        reason: String
    ): MaintenanceRunResult {
        val now = System.currentTimeMillis()
        val meta = portalCreds?.toSafeMetadata(now)
        ScheduleMaintenanceStore.update(appContext) { cur ->
            cur.copy(
                activeSourceId = source.id,
                credentialHealth = CredentialHealthState.VERIFY_FAILED,
                credentialDetail = reason.ifBlank { outcome.label },
                tokenExpiresAtMillis = meta?.jwtExpiresAtMillis ?: cur.tokenExpiresAtMillis,
                lastSyncAtMillis = now,
                lastSyncOutcome = outcome,
                lastSyncSummary = reason.ifBlank { outcome.label }
            )
        }
        return MaintenanceRunResult(
            outcome = outcome,
            health = CredentialHealthState.VERIFY_FAILED,
            summary = reason.ifBlank { outcome.label },
            dataChanged = false
        )
    }

    private suspend fun persistMergedBundle(
        appContext: Context,
        localStore: ScheduleLocalStore,
        persisted: com.zhixu.app.data.schedule.PersistedScheduleBundle?,
        mergedCourses: List<CourseItem>,
        timeConfig: ScheduleTimeConfigState,
        activeSource: ScheduleSchoolSource,
        nowMillis: Long
    ) {
        val schoolConfigs = LinkedHashMap<ScheduleSchoolSource, SchoolTimeConfigSnapshot>()
        ScheduleSchoolSource.entries.forEach { src ->
            schoolConfigs[src] = persisted?.schoolTimeConfigs?.get(src) ?: SchoolTimeConfigSnapshot.defaultFor(src)
        }
        if (activeSource == ScheduleSchoolSource.CAMPUS_PORTAL) {
            val portalCourses = mergedCourses.filter { it.effectiveProviderId == ScheduleSchoolSource.CAMPUS_PORTAL.id }
            val currentSnap = schoolConfigs[ScheduleSchoolSource.CAMPUS_PORTAL]
            if (currentSnap != null && currentSnap.origin != TimeConfigOrigin.USER_MANUAL) {
                PortalTimeConfigMapper.inferFromCourses(portalCourses)?.let { mapped ->
                    val (afternoon, evening) = ScheduleTimeConfigState.inferPeriodBoundaries(mapped.sections)
                    val updatedSnap = currentSnap.copy(
                        sections = mapped.sections,
                        afternoonBoundaryMinute = afternoon,
                        eveningBoundaryMinute = evening,
                        origin = TimeConfigOrigin.AUTO_MAPPED,
                        lastSyncedAtMillis = nowMillis,
                        mappingSummary = mapped.summary
                    )
                    schoolConfigs[ScheduleSchoolSource.CAMPUS_PORTAL] = updatedSnap
                    timeConfig.applySnapshot(updatedSnap)
                }
            }
        }

        localStore.save(
            courses = mergedCourses,
            timeConfig = timeConfig,
            lastSyncTimeMillis = nowMillis,
            demoCoursesCleared = true,
            syncMonthCount = persisted?.syncMonthCount ?: ZxPortalApiClient.DEFAULT_SYNC_MONTH_COUNT,
            syncMonthCountCustomized = persisted?.syncMonthCountCustomized ?: false,
            userTitleColors = persisted?.userTitleColors.orEmpty(),
            autoTitleColors = persisted?.autoTitleColors.orEmpty(),
            activeSchoolSource = activeSource,
            baseTeachingWeek = persisted?.baseTeachingWeek ?: ScheduleTimeConfig.BASE_CURRENT_WEEK,
            baseTeachingWeekAnchoredMondayIso = persisted?.baseTeachingWeekAnchoredMondayIso
                ?.takeIf { ScheduleOccurrenceResolver.parseIsoDate(it) != null }
                ?: ScheduleOccurrenceResolver.mondayIsoForMillis(nowMillis),
            semesterFirstWeekDateMillis = persisted?.semesterFirstWeekDateMillis ?: 0L,
            semesterMaxWeek = persisted?.semesterMaxWeek ?: 20,
            schoolTimeConfigs = schoolConfigs
        )

        ScheduleWidgetProvider.refreshAllWidgets(appContext)
        CourseReminderScheduler.rescheduleAll(appContext)
    }

    private fun mergePortalCourses(
        existing: List<CourseItem>,
        incoming: List<CourseItem>,
        succeededMonthKeys: Set<String>,
        fullRangeSucceeded: Boolean
    ): List<CourseItem> {
        val providerId = ScheduleSchoolSource.CAMPUS_PORTAL.id
        val preserved = existing.filter { item ->
            when {
                item.source == CourseSource.MANUAL -> true
                item.source == CourseSource.DEMO -> false
                item.effectiveProviderId != providerId -> true
                fullRangeSucceeded -> false
                else -> item.sourceMonthKey == null || item.sourceMonthKey !in succeededMonthKeys
            }
        }
        val byKey = LinkedHashMap<String, CourseItem>()
        preserved.forEach { byKey[it.remoteId ?: it.id] = it }
        incoming.forEach { byKey[it.remoteId ?: it.id] = it }
        return byKey.values.toList()
    }

    private fun mergeChaoxingCourses(
        existing: List<CourseItem>,
        incoming: List<CourseItem>,
        succeededWeeks: Set<Int>,
        replaceAllForProvider: Boolean
    ): List<CourseItem> {
        val providerId = ScheduleSchoolSource.CHAOXING_KB.id
        val preserved = existing.filter { item ->
            when {
                item.source == CourseSource.MANUAL -> true
                item.source == CourseSource.DEMO -> false
                item.effectiveProviderId != providerId -> true
                replaceAllForProvider -> false
                succeededWeeks.isEmpty() -> true
                else -> item.sourceWeekNumber == null || item.sourceWeekNumber !in succeededWeeks
            }
        }
        val byKey = LinkedHashMap<String, CourseItem>()
        preserved.forEach { byKey[it.remoteId ?: it.id] = it }
        incoming.forEach { byKey[it.remoteId ?: it.id] = it }
        return byKey.values.toList()
    }

    private fun buildCredentialDetail(
        source: ScheduleSchoolSource,
        health: CredentialHealthState,
        remainingSummary: String?,
        expiresAtMillis: Long?
    ): String = when (health) {
        CredentialHealthState.VALID -> when {
            source == ScheduleSchoolSource.CHAOXING_KB -> "学习通登录态正常"
            !remainingSummary.isNullOrBlank() -> "令牌有效（$remainingSummary）"
            else -> "校园门户凭证有效"
        }
        CredentialHealthState.EXPIRING_SOON -> {
            val remain = remainingSummary ?: expiresAtMillis?.let { "即将于 ${ScheduleMaintenancePolicy.formatTimestamp(it)} 到期" } ?: "即将过期"
            "令牌即将过期（$remain），建议尽快刷新授权"
        }
        CredentialHealthState.EXPIRED -> "${source.shortName}凭证已过期，点击重新获取"
        CredentialHealthState.VERIFY_FAILED -> "最近一次校验失败（网络或服务端异常，凭证未必过期）"
        CredentialHealthState.UNKNOWN -> "尚未配置或检查${source.shortName}凭证"
    }
}

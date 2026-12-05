package com.zhixu.app.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.zhixu.app.core.AppState
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.feature.files.FilesScreen
import com.zhixu.app.feature.hitokoto.HitokotoAmbientState
import com.zhixu.app.feature.hitokoto.HitokotoAutoRefreshSheet
import com.zhixu.app.feature.hitokoto.HitokotoMotionMath
import com.zhixu.app.feature.hitokoto.HitokotoViewModel
import com.zhixu.app.feature.hitokoto.LocalHitokotoAmbient
import com.zhixu.app.feature.homework.ChaoxingLoginSheet
import com.zhixu.app.feature.homework.HomeworkFilterHalfSheet
import com.zhixu.app.feature.homework.HomeworkScreen
import com.zhixu.app.feature.homework.HomeworkViewModel
import com.zhixu.app.feature.homework.rememberHomeworkBoardTokens
import com.zhixu.app.feature.schedule.ScheduleScreen
import com.zhixu.app.feature.schedule.auth.ScheduleAuthHalfSheet
import com.zhixu.app.feature.schedule.components.CourseDetailSheet
import com.zhixu.app.feature.schedule.components.CourseEditorDraft
import com.zhixu.app.feature.schedule.components.CourseEditorSheet
import com.zhixu.app.feature.schedule.components.ScheduleTimeConfigSheet
import com.zhixu.app.feature.schedule.components.TeachingWeekPickerSheet
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.sync.ScheduleSyncViewModel
import com.zhixu.app.feature.settings.SettingsScreen
import com.zhixu.app.feature.update.SubtleUpdateAvailableBanner
import com.zhixu.app.feature.update.UpdateDialog
import com.zhixu.app.feature.update.UpdateViewModel
import com.zhixu.app.ui.miuix.HybridAppTheme
import com.zhixu.app.ui.theme.LiquidGlassTheme
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Master Hybrid Liquid Glass Dock + MIUIX Scaffold:
 *
 * - TIER 1: [MainPageTrack] — The 4 primary pages (Schedule, Homework, Files, Settings) on ONE
 *   continuous horizontal track driven by [PageMotionController] with natural cubic Bézier motion.
 * - TIER 2: [LiquidGlassDock] — Preserved floating 3-layer Backdrop Liquid Glass Dock.
 * - TIER 3: Root Half-Sheet Overlays — [CourseDetailSheet] and [ScheduleAuthHalfSheet] both share
 *   the unified [com.zhixu.app.ui.components.MiuixHalfSheet] component (identical corners,
 *   scrim, and complete enter/exit trajectories) with strictly independent business state.
 */
@Composable
fun LiquidGlassScaffold(
    appState: AppState,
    syncViewModel: ScheduleSyncViewModel,
    homeworkViewModel: HomeworkViewModel,
    hitokotoViewModel: HitokotoViewModel,
    updateViewModel: UpdateViewModel
) {
    val context = LocalContext.current
    val syncState by syncViewModel.syncState.collectAsState()
    val chaoxingSyncState by syncViewModel.chaoxingSyncState.collectAsState()
    val schoolTimeConfigs by syncViewModel.schoolTimeConfigs.collectAsState()
    val pendingTimeConfigUpdates by syncViewModel.pendingTimeConfigUpdates.collectAsState()
    val syncMonthCount by syncViewModel.syncMonthCount.collectAsState()
    val activeSchoolSource by syncViewModel.activeSchoolSource.collectAsState()
    val baseTeachingWeek by syncViewModel.baseTeachingWeek.collectAsState()
    val homeworkUiState by homeworkViewModel.uiState.collectAsState()
    val homeworkTasks by homeworkViewModel.tasks.collectAsState()
    val hitokotoUiState by hitokotoViewModel.uiState.collectAsState()
    val updateScreenState by updateViewModel.state.collectAsState()

    val syncRangeSummary = remember(syncMonthCount) {
        syncViewModel.formatSyncRangeSummary(syncMonthCount)
    }
    val motionController = rememberPageMotionController(initialDestination = appState.currentDestination)

    // Unified TIER 3 Half-Sheet states (all floating above Liquid Glass Dock with swipe-to-dismiss)
    var inspectingCourse by remember { mutableStateOf<CourseItem?>(null) }
    var editingCourseDraft by remember { mutableStateOf<CourseEditorDraft?>(null) }
    var showTimeConfigSheet by rememberSaveable { mutableStateOf(false) }
    var showTeachingWeekSheet by rememberSaveable { mutableStateOf(false) }
    var showHitokotoIntervalSheet by rememberSaveable { mutableStateOf(false) }
    var showAuthHalfSheet by rememberSaveable { mutableStateOf(false) }

    // Track app foreground state cleanly so Hitokoto floating animation & idle timer pause in background
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppForeground by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isAppForeground = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isAppForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Coordinated 10-second idle Hitokoto title-takeover state
    var interactionToken by remember { mutableIntStateOf(0) }
    var activePageCollapse by remember { mutableFloatStateOf(0f) }
    val idleTakeoverAnim = remember { Animatable(0f) }

    val anySheetOpen = inspectingCourse != null ||
        editingCourseDraft != null ||
        showTimeConfigSheet ||
        showTeachingWeekSheet ||
        showHitokotoIntervalSheet ||
        showAuthHalfSheet ||
        homeworkUiState.showFilterSheet ||
        homeworkUiState.showLoginSheet ||
        updateScreenState.showUpdateSheet
    val titleIsScrolled = activePageCollapse > 0.08f
    val canEnterIdleTakeover = isAppForeground &&
        hitokotoUiState.settings.effectiveIdleTakeover &&
        hitokotoUiState.currentQuote != null &&
        !motionController.isMoving &&
        !anySheetOpen &&
        !titleIsScrolled

    // Single authoritative timer + animation: never reset by Compose recomposition; never triggers mid-transition
    LaunchedEffect(
        motionController.targetIndex,
        interactionToken,
        canEnterIdleTakeover
    ) {
        if (idleTakeoverAnim.value > 0.001f) {
            idleTakeoverAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = 320,
                    easing = HitokotoMotionMath.EmergeEasing
                )
            )
        }
        if (canEnterIdleTakeover) {
            delay(HitokotoMotionMath.IDLE_TAKEOVER_DELAY_MS)
            idleTakeoverAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 680,
                    easing = HitokotoMotionMath.EmergeEasing
                )
            )
        }
    }

    val hitokotoAmbient = HitokotoAmbientState(
        uiState = hitokotoUiState,
        idleTakeoverProgress = idleTakeoverAnim.value,
        isAppForeground = isAppForeground,
        onRequestNextQuote = { hitokotoViewModel.requestNextQuote() },
        onExitAnimationCompleted = { token -> hitokotoViewModel.onExitAnimationCompleted(token) },
        onEnterAnimationCompleted = { token -> hitokotoViewModel.onEnterAnimationCompleted(token) },
        onPageScrollCollapseChanged = { collapse ->
            activePageCollapse = collapse
        },
        onUserInteraction = { interactionToken++ }
    )

    HybridAppTheme(appState = appState) {
        val miuixSurface = MiuixTheme.colorScheme.surface
        val glassTokens = LiquidGlassTheme.tokens
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val dockBottomPadding = navBarBottom + glassTokens.dockHeight + glassTokens.dockBottomMargin + 16.dp

        val rootBackdrop = rememberLayerBackdrop(onDraw = {
            drawRect(miuixSurface)
            drawContent()
        })

        CompositionLocalProvider(
            LocalAppState provides appState,
            LocalHitokotoAmbient provides hitokotoAmbient
        ) {
            Scaffold(
                containerColor = miuixSurface,
                contentWindowInsets = WindowInsets(0, 0, 0, 0)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // Passive touch observer resets 10s idle timer & exits idle takeover on any new user interaction
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val anyDown = event.changes.any { it.pressed && !it.previousPressed }
                                    if (anyDown) {
                                        interactionToken++
                                    }
                                }
                            }
                        }
                ) {
                    // TIER 1: Unified 4-page Continuous Horizontal Motion Track
                    MainPageTrack(
                        controller = motionController,
                        modifier = Modifier
                            .fillMaxSize()
                            .layerBackdrop(rootBackdrop)
                    ) { destination, _ ->
                        when (destination) {
                            AppDestination.Schedule -> ScheduleScreen(
                                scheduleState = syncViewModel.scheduleState,
                                authStatus = syncState.authStatus,
                                onOpenAuthSheet = { showAuthHalfSheet = true },
                                onInspectCourse = { inspectingCourse = it },
                                onOpenCourseEditor = { editingCourseDraft = it },
                                onOpenTimeConfig = { showTimeConfigSheet = true },
                                onOpenTeachingWeekPicker = { showTeachingWeekSheet = true },
                                onPersistTimeConfig = { syncViewModel.persistScheduleAndTimeConfig() },
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Homework -> HomeworkScreen(
                                viewModel = homeworkViewModel,
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Files -> FilesScreen(
                                homeworkViewModel = homeworkViewModel,
                                onNavigateToHomeworkTask = { taskKey ->
                                    homeworkViewModel.focusTaskFromFiles(taskKey)
                                    motionController.navigateTo(AppDestination.Homework) { synced ->
                                        appState.currentDestination = synced
                                    }
                                },
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Settings -> SettingsScreen(
                                timeConfig = syncViewModel.timeConfigState,
                                onOpenTimeConfig = { showTimeConfigSheet = true },
                                hitokotoSettings = hitokotoUiState.settings,
                                onHitokotoMasterChange = { hitokotoViewModel.setMasterEnabled(it) },
                                onHitokotoFloatingChange = { hitokotoViewModel.setFloatingEnabled(it) },
                                onHitokotoWaterTransitionChange = { hitokotoViewModel.setWaterTransitionEnabled(it) },
                                onHitokotoIdleTakeoverChange = { hitokotoViewModel.setIdleTitleTakeoverEnabled(it) },
                                onHitokotoAutoRefreshChange = { hitokotoViewModel.setAutoRefreshEnabled(it) },
                                onOpenHitokotoAutoRefreshInterval = { showHitokotoIntervalSheet = true },
                                updateState = updateScreenState,
                                onManualCheckUpdate = { updateViewModel.manualCheckForUpdates() },
                                onOpenUpdateDetails = { updateViewModel.openUpdateSheet() },
                                activeSchoolSource = activeSchoolSource,
                                onSchoolSourceChange = { syncViewModel.updateSchoolSource(it) },
                                chaoxingSyncState = chaoxingSyncState,
                                activeTimeConfigSnapshot = schoolTimeConfigs[activeSchoolSource],
                                hasPendingTimeConfigUpdate = pendingTimeConfigUpdates.containsKey(activeSchoolSource),
                                onOpenScheduleAuth = { showAuthHalfSheet = true },
                                baseTeachingWeek = baseTeachingWeek,
                                onOpenTeachingWeekPicker = { showTeachingWeekSheet = true },
                                syncMonthCount = syncMonthCount,
                                syncRangeSummary = syncRangeSummary,
                                onSyncMonthCountChange = { syncViewModel.updateSyncMonthCount(it) },
                                dockBottomPadding = dockBottomPadding
                            )
                        }
                    }

                    // TIER 2B: Subtle non-intrusive update-available banner above Dock (only when auto-check finds a newer release)
                    val bannerUpdate = updateScreenState.cachedAvailableUpdate
                    if (updateScreenState.showSubtleUpdateBanner && bannerUpdate != null && !anySheetOpen) {
                        SubtleUpdateAvailableBanner(
                            update = bannerUpdate,
                            onOpenDetails = { updateViewModel.openUpdateSheet() },
                            onDismiss = { updateViewModel.dismissSubtleBanner() },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = dockBottomPadding)
                        )
                    }

                    // TIER 2: Preserved Floating 3-Layer Liquid Glass Dock
                    LiquidGlassDock(
                        backdrop = rootBackdrop,
                        selectedDestination = appState.currentDestination,
                        onSelectDestination = { dest ->
                            interactionToken++
                            motionController.navigateTo(dest) { synced ->
                                appState.currentDestination = synced
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )

                    // TIER 3A: Course Detail Half-Sheet (unified swipe-to-dismiss above Dock)
                    CourseDetailSheet(
                        course = inspectingCourse,
                        timeConfig = syncViewModel.timeConfigState,
                        resolvedColorHex = inspectingCourse?.let { syncViewModel.scheduleState.resolveColorHexFor(it) },
                        isCustomColor = inspectingCourse?.let { syncViewModel.scheduleState.hasUserCustomColor(it.title) } ?: false,
                        onSelectColorForTitle = { title, hex ->
                            syncViewModel.scheduleState.setUserColorForTitle(title, hex)
                        },
                        onResetColorForTitle = { title ->
                            syncViewModel.scheduleState.clearUserColorForTitle(title)
                        },
                        onDismiss = { inspectingCourse = null },
                        onEdit = { course ->
                            inspectingCourse = null
                            editingCourseDraft = CourseEditorDraft(existingCourse = course)
                        },
                        onDelete = { course ->
                            syncViewModel.scheduleState.deleteCourse(course.id)
                            inspectingCourse = null
                        }
                    )

                    // TIER 3A2: Course Editor Half-Sheet (unified swipe-to-dismiss above Dock)
                    CourseEditorSheet(
                        draft = editingCourseDraft,
                        timeConfig = syncViewModel.timeConfigState,
                        onDismiss = { editingCourseDraft = null },
                        onSave = { saved ->
                            if (editingCourseDraft?.existingCourse != null) {
                                syncViewModel.scheduleState.updateCourse(saved)
                            } else {
                                syncViewModel.scheduleState.addCourse(saved)
                            }
                            CoursePalette.swatchHexes.getOrNull(saved.colorIndex)?.let { hex ->
                                syncViewModel.scheduleState.setUserColorForTitle(saved.title, hex)
                            }
                            syncViewModel.persistScheduleAndTimeConfig()
                            editingCourseDraft = null
                        }
                    )

                    // TIER 3A3: Dual-School Schedule Time Config Half-Sheet (MIUIX direct HH:mm inputs)
                    ScheduleTimeConfigSheet(
                        show = showTimeConfigSheet,
                        activeSchoolSource = activeSchoolSource,
                        schoolTimeConfigs = schoolTimeConfigs,
                        pendingRemoteUpdates = pendingTimeConfigUpdates,
                        onSaveSchoolTimeConfig = { school, sections ->
                            syncViewModel.saveManualTimeConfigForSchool(school, sections)
                        },
                        onAcceptPendingRemoteUpdate = { school ->
                            syncViewModel.acceptPendingRemoteTimeConfig(school)
                        },
                        onDismissPendingRemoteUpdate = { school ->
                            syncViewModel.dismissPendingRemoteTimeConfig(school)
                        },
                        onResetSchoolTimeConfig = { school ->
                            syncViewModel.resetTimeConfigToDefault(school)
                        },
                        onDismiss = {
                            showTimeConfigSheet = false
                        }
                    )

                    // TIER 3A4: User-Customizable Teaching Week Picker Half-Sheet (above Dock)
                    TeachingWeekPickerSheet(
                        show = showTeachingWeekSheet,
                        currentBaseWeek = baseTeachingWeek,
                        onDismiss = { showTeachingWeekSheet = false },
                        onConfirmWeek = { newWeek ->
                            syncViewModel.updateBaseTeachingWeek(newWeek)
                        }
                    )

                    // TIER 3A5: Hitokoto Auto-Refresh Interval Half-Sheet (above Dock)
                    HitokotoAutoRefreshSheet(
                        show = showHitokotoIntervalSheet,
                        currentIntervalMinutes = hitokotoUiState.settings.safeAutoRefreshIntervalMinutes,
                        onDismiss = { showHitokotoIntervalSheet = false },
                        onConfirmInterval = { minutes ->
                            hitokotoViewModel.setAutoRefreshIntervalMinutes(minutes)
                        }
                    )

                    // TIER 3B: Unified Schedule Fetch & Authorization Half-Sheet (Chaoxing + Portal WeCom)
                    ScheduleAuthHalfSheet(
                        show = showAuthHalfSheet,
                        viewModel = syncViewModel,
                        onOpenChaoxingLogin = {
                            showAuthHalfSheet = false
                            homeworkViewModel.setShowLoginSheet(true)
                        },
                        onDismiss = { showAuthHalfSheet = false }
                    )

                    // TIER 3C: Homework Filter Half-Sheet (strictly above Liquid Glass Dock)
                    val hwTokens = rememberHomeworkBoardTokens(dark = appState.isDarkTheme)
                    val hwTypeFiltered = remember(homeworkTasks, homeworkUiState.selectedTypeTab) {
                        when (homeworkUiState.selectedTypeTab) {
                            1 -> homeworkTasks.filter { it.task.type == TaskType.EXAM }
                            else -> homeworkTasks.filter { it.task.type == TaskType.WORK }
                        }
                    }
                    val hwNow = System.currentTimeMillis()
                    HomeworkFilterHalfSheet(
                        show = homeworkUiState.showFilterSheet,
                        selectedStatus = homeworkUiState.selectedStatus,
                        selectedSubject = homeworkUiState.selectedSubject,
                        statusCounts = hwTypeFiltered.groupingBy { TaskBuckets.effectiveStatus(it.task, hwNow) }.eachCount(),
                        subjectCounts = hwTypeFiltered.groupingBy { it.task.subject }.eachCount(),
                        tokens = hwTokens,
                        onSelectStatus = { homeworkViewModel.setSelectedStatus(it) },
                        onSelectSubject = { homeworkViewModel.setSelectedSubject(it) },
                        onReset = { homeworkViewModel.resetFilters() },
                        onDismiss = { homeworkViewModel.setShowFilterSheet(false) }
                    )

                    // TIER 3D: Chaoxing Login Half-Sheet (strictly above Liquid Glass Dock)
                    ChaoxingLoginSheet(
                        show = homeworkUiState.showLoginSheet,
                        authSummary = homeworkUiState.authSummary,
                        isLoggedIn = homeworkUiState.isLoggedIn,
                        onDismiss = { homeworkViewModel.setShowLoginSheet(false) },
                        onCookieCaptured = { cookie ->
                            homeworkViewModel.saveChaoxingCookieAndSync(cookie)
                            syncViewModel.refreshChaoxingLoginStatus()
                            homeworkViewModel.setShowLoginSheet(false)
                        },
                        onLogout = {
                            homeworkViewModel.logoutChaoxing()
                            syncViewModel.refreshChaoxingLoginStatus()
                        }
                    )

                    // TIER 3E: GitHub Update Details, Changelog & Download Half-Sheet (strictly above Liquid Glass Dock)
                    UpdateDialog(
                        screenState = updateScreenState,
                        onDismiss = { updateViewModel.dismissUpdateSheet() },
                        onStartDownload = { updateViewModel.startDownloadAndVerify() },
                        onCancelDownload = { updateViewModel.cancelDownload() },
                        onInstallVerified = { updateViewModel.installVerifiedApk(context) }
                    )
                }
            }
        }
    }
}

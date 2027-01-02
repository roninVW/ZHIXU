package com.zhixu.app.navigation

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.zhixu.app.MainActivity
import com.zhixu.app.ScheduleDeepLink
import com.zhixu.app.core.AppState
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.homework.CollectionAttachmentItem
import com.zhixu.app.data.homework.CourseAssociationOption
import com.zhixu.app.data.homework.HomeworkCollection
import com.zhixu.app.data.homework.LocalFileOpener
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.normalizeCourseLinkKey
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundRepository
import com.zhixu.app.data.schedule.maintenance.CredentialHealthState
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceEngine
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.files.DocumentPreviewReaderOverlay
import com.zhixu.app.feature.files.FilesScreen
import com.zhixu.app.feature.files.HomeworkCollectionDetailSheet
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
import com.zhixu.app.feature.homework.reminder.DeadlineReminderSheet
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.reminder.DeadlineReminderStore
import com.zhixu.app.feature.schedule.ScheduleScreen
import com.zhixu.app.feature.schedule.auth.ScheduleAuthHalfSheet
import com.zhixu.app.feature.schedule.components.CourseBackgroundConfigSheet
import com.zhixu.app.feature.schedule.components.CourseBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.CourseDetailSheet
import com.zhixu.app.feature.schedule.components.CourseEditorDraft
import com.zhixu.app.feature.schedule.components.CourseEditorSheet
import com.zhixu.app.feature.schedule.components.CourseReminderSheet
import com.zhixu.app.feature.schedule.components.ScheduleTimeConfigSheet
import com.zhixu.app.feature.schedule.components.SystemCalendarSheet
import com.zhixu.app.feature.schedule.components.TeachingWeekPickerSheet
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.sync.ScheduleSyncViewModel
import com.zhixu.app.feature.settings.SettingsScreen
import com.zhixu.app.feature.update.SubtleUpdateAvailableBanner
import com.zhixu.app.feature.update.UpdateDialog
import com.zhixu.app.feature.update.UpdateStrongPromptDialog
import com.zhixu.app.feature.update.UpdateViewModel
import com.zhixu.app.ui.adaptive.OverlayDialog
import com.zhixu.app.ui.adaptive.TextButton
import com.zhixu.app.ui.adaptive.isLiquidGlassTheme
import com.zhixu.app.ui.miuix.HybridAppTheme
import com.zhixu.app.ui.submenu.LiquidSubmenuHost
import com.zhixu.app.ui.theme.LiquidGlassTheme
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.glassBackdropSource
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop as rememberGlasmioLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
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
    updateViewModel: UpdateViewModel,
    pendingDeepLink: ScheduleDeepLink? = null,
    onConsumeDeepLink: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncState by syncViewModel.syncState.collectAsState()
    val chaoxingSyncState by syncViewModel.chaoxingSyncState.collectAsState()
    val schoolTimeConfigs by syncViewModel.schoolTimeConfigs.collectAsState()
    val pendingTimeConfigUpdates by syncViewModel.pendingTimeConfigUpdates.collectAsState()
    val syncMonthCount by syncViewModel.syncMonthCount.collectAsState()
    val activeSchoolSource by syncViewModel.activeSchoolSource.collectAsState()
    val baseTeachingWeek by syncViewModel.baseTeachingWeek.collectAsState()
    val reminderConfig by syncViewModel.reminderConfig.collectAsState()
    val lastReminderSummary by syncViewModel.lastReminderSummary.collectAsState()
    remember(context) { DeadlineReminderStore.ensureLoaded(context) }
    val deadlineReminderConfig by DeadlineReminderStore.configState.collectAsState()
    val deadlineReminderSummary by DeadlineReminderStore.lastSummary.collectAsState()
    val exportedCalendarEvents by syncViewModel.exportedCalendarEvents.collectAsState()
    val calendarSyncState by syncViewModel.calendarSyncState.collectAsState()
    val maintenanceState by syncViewModel.maintenanceState.collectAsState()
    val homeworkUiState by homeworkViewModel.uiState.collectAsState()
    val homeworkTasks by homeworkViewModel.tasks.collectAsState()
    val savedLocalFiles by homeworkViewModel.localFiles.collectAsState()
    val homeworkCollections by homeworkViewModel.homeworkCollections.collectAsState()
    val chaoxingCourseOptions by homeworkViewModel.chaoxingCourseOptions.collectAsState()
    val hitokotoUiState by hitokotoViewModel.uiState.collectAsState()
    val updateScreenState by updateViewModel.state.collectAsState()
    val courseBackgroundRepo = remember(context) { CourseBackgroundRepository.getInstance(context) }
    val courseBackgroundsMap by courseBackgroundRepo.backgrounds.collectAsState()
    val courseSubjectMap by courseBackgroundRepo.subjectCategories.collectAsState()
    val courseSubjectManualKeys by courseBackgroundRepo.manualSubjectOverrideKeys.collectAsState()
    var activeBackgroundTransition by remember { mutableStateOf<CourseBackgroundTransitionEvent?>(null) }

    // Automatically release one-shot blur transition & pre-save snapshots once all blocks finish
    LaunchedEffect(activeBackgroundTransition?.eventId) {
        val currentId = activeBackgroundTransition?.eventId ?: return@LaunchedEffect
        delay(1_650L)
        if (activeBackgroundTransition?.eventId == currentId) {
            activeBackgroundTransition = null
        }
    }

    val syncRangeSummary = remember(syncMonthCount) {
        syncViewModel.formatSyncRangeSummary(syncMonthCount)
    }
    val motionController = rememberPageMotionController(initialDestination = appState.currentDestination)

    // Unified TIER 3 Half-Sheet states (all floating above Liquid Glass Dock with swipe-to-dismiss)
    var inspectingCourse by remember { mutableStateOf<CourseItem?>(null) }
    var configuringBackgroundCourse by remember { mutableStateOf<CourseItem?>(null) }
    var editingCourseDraft by remember { mutableStateOf<CourseEditorDraft?>(null) }
    var showTimeConfigSheet by rememberSaveable { mutableStateOf(false) }
    var showTeachingWeekSheet by rememberSaveable { mutableStateOf(false) }
    var showReminderSheet by rememberSaveable { mutableStateOf(false) }
    var showDeadlineReminderSheet by rememberSaveable { mutableStateOf(false) }
    var showSystemCalendarSheet by rememberSaveable { mutableStateOf(false) }
    var showHitokotoIntervalSheet by rememberSaveable { mutableStateOf(false) }
    var showAuthHalfSheet by rememberSaveable { mutableStateOf(false) }
    var inspectingCollectionId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeReaderState by remember { mutableStateOf<Triple<String, String, Int>?>(null) } // (collectionId, collectionAttachmentId, initialPageIdx)

    val inspectingCollection: HomeworkCollection? = remember(inspectingCollectionId, homeworkCollections) {
        inspectingCollectionId?.let { id -> homeworkCollections.firstOrNull { it.collectionId == id } }
    }
    val activeReaderCollection: HomeworkCollection? = remember(activeReaderState, homeworkCollections) {
        activeReaderState?.first?.let { cid -> homeworkCollections.firstOrNull { it.collectionId == cid } }
    }
    val activeReaderAttachment: CollectionAttachmentItem? = remember(activeReaderState, activeReaderCollection) {
        val attId = activeReaderState?.second ?: return@remember null
        activeReaderCollection?.attachments?.firstOrNull { it.collectionAttachmentId == attId }
    }

    // Foreground lightweight toast for VPN capture verification (no intrusive notification while foreground)
    LaunchedEffect(Unit) {
        ScheduleMaintenanceEngine.inAppNoticeEvents.collect { notice ->
            Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
        }
    }

    // Deep-link handler for desktop schedule/homework widgets, course reminders, expiry alerts & VPN capture
    LaunchedEffect(pendingDeepLink?.token) {
        val link = pendingDeepLink ?: return@LaunchedEffect
        showTimeConfigSheet = false
        showTeachingWeekSheet = false
        showReminderSheet = false
        showDeadlineReminderSheet = false
        showSystemCalendarSheet = false
        showAuthHalfSheet = false
        inspectingCourse = null
        configuringBackgroundCourse = null
        inspectingCollectionId = null
        activeReaderState = null

        when {
            link.destination == MainActivity.DESTINATION_SCHEDULE_AUTH -> {
                motionController.navigateTo(AppDestination.Schedule) { synced ->
                    appState.currentDestination = synced
                }
                syncViewModel.acknowledgeForegroundExpiryPrompt()
                val requestedSource = link.authSourceId?.let { ScheduleSchoolSource.fromId(it) } ?: activeSchoolSource
                if (requestedSource == ScheduleSchoolSource.CHAOXING_KB) {
                    homeworkViewModel.setShowLoginSheet(true)
                } else {
                    showAuthHalfSheet = true
                }
            }
            link.destination == MainActivity.DESTINATION_VPN_CAPTURE_SUCCESS -> {
                motionController.navigateTo(AppDestination.Schedule) { synced ->
                    appState.currentDestination = synced
                }
                Toast.makeText(context, "凭证已获取并验证有效，已为您恢复同步", Toast.LENGTH_SHORT).show()
            }
            link.destination == MainActivity.DESTINATION_HOMEWORK || !link.taskKey.isNullOrBlank() -> {
                val taskKey = link.taskKey
                if (!taskKey.isNullOrBlank()) {
                    homeworkViewModel.focusTaskFromDeepLink(taskKey)
                } else {
                    homeworkViewModel.openHomeworkListFromDeepLink()
                }
                motionController.navigateTo(AppDestination.Homework) { synced ->
                    appState.currentDestination = synced
                }
            }
            else -> {
                motionController.navigateTo(AppDestination.Schedule) { synced ->
                    appState.currentDestination = synced
                }
                val cid = link.courseId
                if (!cid.isNullOrBlank()) {
                    val matched = syncViewModel.scheduleState.courses.firstOrNull {
                        it.id == cid || it.remoteId == cid
                    }
                    if (matched != null) {
                        inspectingCourse = matched
                    }
                }
            }
        }
        onConsumeDeepLink()
    }

    // Cross-module course <-> Files navigation & direct SAF attachment from Course Detail
    var filesInitialCourseFilter by remember { mutableStateOf<String?>(null) }
    var returnCourseFromFiles by remember { mutableStateOf<CourseItem?>(null) }
    var pendingSafTargetCourse by remember { mutableStateOf<CourseItem?>(null) }

    val courseSafPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val target = pendingSafTargetCourse
        pendingSafTargetCourse = null
        if (result.resultCode == Activity.RESULT_OK && target != null) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            scope.launch {
                val option = CourseAssociationOption(
                    courseId = target.courseNo.ifBlank { target.id },
                    courseName = target.title
                )
                homeworkViewModel.addLocalSafFile(context, uri, option)
                    .onSuccess { (_, existed) ->
                        val msg = if (existed) "文件已关联至「${target.title}」" else "已添加文件并关联至「${target.title}」"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    .onFailure { err ->
                        Toast.makeText(context, err.message ?: "添加文件失败", Toast.LENGTH_SHORT).show()
                    }
            }
        }
    }

    val scheduleCoursesSnapshot = syncViewModel.scheduleState.courses.toList()
    LaunchedEffect(scheduleCoursesSnapshot) {
        if (scheduleCoursesSnapshot.isNotEmpty()) {
            courseBackgroundRepo.syncAutoSubjectCategories(scheduleCoursesSnapshot)
        }
    }
    val unifiedCourseOptions = remember(scheduleCoursesSnapshot, chaoxingCourseOptions) {
        val byKey = LinkedHashMap<String, CourseAssociationOption>()
        scheduleCoursesSnapshot.forEach { c ->
            val key = normalizeCourseLinkKey(c.title)
            if (key.isNotEmpty() && !byKey.containsKey(key)) {
                byKey[key] = CourseAssociationOption(
                    courseId = c.courseNo.ifBlank { c.id },
                    courseName = c.title.trim(),
                    subjectCode = SubjectClassifier.classify(c.title).code
                )
            }
        }
        chaoxingCourseOptions.forEach { opt ->
            if (opt.matchKey.isNotEmpty() && !byKey.containsKey(opt.matchKey)) {
                byKey[opt.matchKey] = opt
            }
        }
        byKey.values.sortedBy { it.courseName }
    }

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
        configuringBackgroundCourse != null ||
        editingCourseDraft != null ||
        showTimeConfigSheet ||
        showTeachingWeekSheet ||
        showReminderSheet ||
        showDeadlineReminderSheet ||
        showSystemCalendarSheet ||
        showHitokotoIntervalSheet ||
        showAuthHalfSheet ||
        inspectingCollection != null ||
        activeReaderAttachment != null ||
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
        val useGlasmio = isLiquidGlassTheme
        val miuixSurface = if (useGlasmio) {
            GlasmioTheme.colors.groupedBackground
        } else {
            MiuixTheme.colorScheme.surface
        }
        val glassTokens = LiquidGlassTheme.tokens
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val dockBottomPadding = navBarBottom + glassTokens.dockHeight + glassTokens.dockBottomMargin + 16.dp

        val rootBackdrop = rememberLayerBackdrop(onDraw = {
            drawRect(miuixSurface)
            drawContent()
        })

        @Composable
        fun ScaffoldBody() {
            val glasmioBlurBackdrop = if (useGlasmio) rememberGlasmioLayerBackdrop() else null
            val modalProviders = if (glasmioBlurBackdrop != null) {
                arrayOf(
                    LocalAppState provides appState,
                    LocalHitokotoAmbient provides hitokotoAmbient,
                    LocalBlurBackdrop provides glasmioBlurBackdrop
                )
            } else {
                arrayOf(
                    LocalAppState provides appState,
                    LocalHitokotoAmbient provides hitokotoAmbient
                )
            }

            CompositionLocalProvider(*modalProviders) {
                Scaffold(
                    containerColor = miuixSurface,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0)
                ) {
                    LiquidSubmenuHost(
                        backdrop = rootBackdrop,
                        modifier = Modifier.fillMaxSize()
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
                        val pageBackdropModifier = if (glasmioBlurBackdrop != null) {
                            Modifier
                                .fillMaxSize()
                                .glassBackdropSource(glasmioBlurBackdrop)
                                .trackBackdropPosition(glasmioBlurBackdrop)
                                .layerBackdrop(rootBackdrop)
                        } else {
                            Modifier
                                .fillMaxSize()
                                .layerBackdrop(rootBackdrop)
                        }
                        MainPageTrack(
                            controller = motionController,
                            modifier = pageBackdropModifier
                        ) { destination, _ ->
                        when (destination) {
                            AppDestination.Schedule -> ScheduleScreen(
                                scheduleState = syncViewModel.scheduleState,
                                authStatus = syncState.authStatus,
                                courseBackgrounds = courseBackgroundsMap,
                                subjectCategories = courseSubjectMap,
                                manualSubjectOverrideKeys = courseSubjectManualKeys,
                                backgroundTransitionEvent = activeBackgroundTransition,
                                isAppForeground = isAppForeground && !motionController.isMoving,
                                onOpenAuthSheet = { showAuthHalfSheet = true },
                                onInspectCourse = { inspectingCourse = it },
                                onOpenCourseEditor = { editingCourseDraft = it },
                                onOpenTimeConfig = { showTimeConfigSheet = true },
                                onOpenTeachingWeekPicker = { showTeachingWeekSheet = true },
                                onOpenReminderSheet = { showReminderSheet = true },
                                onOpenSystemCalendarSheet = { showSystemCalendarSheet = true },
                                onPersistTimeConfig = { syncViewModel.persistScheduleAndTimeConfig() },
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Homework -> HomeworkScreen(
                                viewModel = homeworkViewModel,
                                onOpenAttachmentDocumentReader = { col, att ->
                                    activeReaderState = Triple(col.collectionId, att.collectionAttachmentId, 0)
                                },
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Files -> FilesScreen(
                                homeworkViewModel = homeworkViewModel,
                                courseOptions = unifiedCourseOptions,
                                initialCourseFilter = filesInitialCourseFilter,
                                returnCourseTitle = returnCourseFromFiles?.title,
                                onConsumeInitialCourseFilter = { filesInitialCourseFilter = null },
                                onReturnToCourseDetail = returnCourseFromFiles?.let { originCourse ->
                                    {
                                        returnCourseFromFiles = null
                                        motionController.navigateTo(AppDestination.Schedule) { synced ->
                                            appState.currentDestination = synced
                                        }
                                        inspectingCourse = originCourse
                                    }
                                },
                                onNavigateToHomeworkTask = { taskKey ->
                                    returnCourseFromFiles = null
                                    homeworkViewModel.focusTaskFromFiles(taskKey)
                                    motionController.navigateTo(AppDestination.Homework) { synced ->
                                        appState.currentDestination = synced
                                    }
                                },
                                onOpenCollectionDetail = { col ->
                                    inspectingCollectionId = col.collectionId
                                },
                                dockBottomPadding = dockBottomPadding
                            )

                            AppDestination.Settings -> SettingsScreen(
                                timeConfig = syncViewModel.timeConfigState,
                                onOpenTimeConfig = { showTimeConfigSheet = true },
                                hitokotoSettings = hitokotoUiState.settings,
                                onHitokotoMasterChange = { hitokotoViewModel.setMasterEnabled(it) },
                                onHitokotoFloatingChange = { hitokotoViewModel.setFloatingEnabled(it) },
                                onHitokotoTransitionModeChange = { enabled, style ->
                                    hitokotoViewModel.setTransitionMode(enabled, style)
                                },
                                onHitokotoIdleTakeoverChange = { hitokotoViewModel.setIdleTitleTakeoverEnabled(it) },
                                onHitokotoAutoRefreshChange = { hitokotoViewModel.setAutoRefreshEnabled(it) },
                                onOpenHitokotoAutoRefreshInterval = { showHitokotoIntervalSheet = true },
                                updateState = updateScreenState,
                                onManualCheckUpdate = { updateViewModel.manualCheckForUpdates() },
                                onOpenUpdateDetails = { updateViewModel.openUpdateSheet() },
                                onSelectUpdateChannel = { channel, checkNow ->
                                    updateViewModel.selectUpdateChannel(channel, checkImmediately = checkNow)
                                },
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
                                reminderConfig = reminderConfig,
                                onReminderToggleChange = { syncViewModel.toggleReminderEnabled(it) },
                                onOpenReminderSheet = { showReminderSheet = true },
                                deadlineReminderConfig = deadlineReminderConfig,
                                deadlineReminderSummary = deadlineReminderSummary,
                                onDeadlineReminderToggleChange = { enabled ->
                                    scope.launch {
                                        DeadlineReminderScheduler.saveConfigAndReschedule(
                                            context = context,
                                            config = deadlineReminderConfig.copy(enabled = enabled)
                                        )
                                    }
                                },
                                onOpenDeadlineReminderSheet = { showDeadlineReminderSheet = true },
                                exportedCalendarCount = exportedCalendarEvents.size,
                                lastCalendarExportMillis = exportedCalendarEvents.maxOfOrNull { it.exportedAt } ?: 0L,
                                onOpenSystemCalendarSheet = { showSystemCalendarSheet = true },
                                maintenanceState = maintenanceState,
                                onSetBackgroundAutoSyncEnabled = { syncViewModel.setBackgroundAutoSyncEnabled(it) },
                                onSetBackgroundSyncIntervalHours = { syncViewModel.setBackgroundSyncIntervalHours(it) },
                                onTriggerImmediateMaintenanceSync = { syncViewModel.triggerImmediateMaintenanceSync() },
                                onOpenCredentialRecovery = {
                                    if (activeSchoolSource == ScheduleSchoolSource.CHAOXING_KB) {
                                        homeworkViewModel.setShowLoginSheet(true)
                                    } else {
                                        showAuthHalfSheet = true
                                    }
                                },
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
                    val linkedFilesForInspecting = remember(inspectingCourse, savedLocalFiles) {
                        val c = inspectingCourse ?: return@remember emptyList()
                        homeworkViewModel.filesLinkedToCourse(
                            courseName = c.title,
                            courseId = c.courseNo.ifBlank { c.id },
                            savedList = savedLocalFiles
                        )
                    }
                    val availableCourseSubjects = remember(scheduleCoursesSnapshot, courseSubjectMap, courseSubjectManualKeys) {
                        CourseSubjectClassifier.summarizeSubjects(
                            courses = scheduleCoursesSnapshot,
                            persistedOverrides = courseSubjectMap,
                            manualOverrideKeys = courseSubjectManualKeys
                        ).map { it.first }
                    }
                    CourseDetailSheet(
                        course = inspectingCourse,
                        timeConfig = syncViewModel.timeConfigState,
                        resolvedColorHex = inspectingCourse?.let { syncViewModel.scheduleState.resolveColorHexFor(it) },
                        isCustomColor = inspectingCourse?.let { syncViewModel.scheduleState.hasUserCustomColor(it.title) } ?: false,
                        resolvedBackground = inspectingCourse?.let {
                            CourseBackgroundIdentity.resolve(it, courseBackgroundsMap, courseSubjectMap)
                        },
                        resolvedSubjectCategory = inspectingCourse?.let {
                            CourseSubjectClassifier.resolveCategory(it, courseSubjectMap, courseSubjectManualKeys)
                        },
                        resolvedSubjectDetail = inspectingCourse?.let {
                            CourseSubjectClassifier.resolveDetailed(it, courseSubjectMap, courseSubjectManualKeys)
                        },
                        availableSubjects = availableCourseSubjects,
                        onUpdateSubjectCategory = { targetCourse, newSubject ->
                            scope.launch {
                                courseBackgroundRepo.updateSubjectCategory(targetCourse, newSubject)
                                Toast.makeText(context, "已将科目修改为「$newSubject」", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onResetSubjectCategory = { targetCourse ->
                            scope.launch {
                                courseBackgroundRepo.resetSubjectCategoryToAuto(targetCourse)
                                    .onSuccess { restored ->
                                        Toast.makeText(context, "已恢复自动识别科目「$restored」", Toast.LENGTH_SHORT).show()
                                    }
                            }
                        },
                        linkedFiles = linkedFilesForInspecting,
                        imageLoader = homeworkViewModel.imageLoader,
                        onOpenLinkedFile = { file ->
                            LocalFileOpener.open(context, file).onFailure { err ->
                                Toast.makeText(
                                    context,
                                    err.message ?: "无法打开该文件",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onViewAllLinkedFiles = { course ->
                            returnCourseFromFiles = course
                            filesInitialCourseFilter = course.title
                            inspectingCourse = null
                            motionController.navigateTo(AppDestination.Files) { synced ->
                                appState.currentDestination = synced
                            }
                        },
                        onAddLocalFileForCourse = { course ->
                            pendingSafTargetCourse = course
                            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                            }
                            runCatching {
                                courseSafPickerLauncher.launch(intent)
                            }.onFailure {
                                pendingSafTargetCourse = null
                                Toast.makeText(context, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onOpenBackgroundConfig = { course ->
                            inspectingCourse = null
                            configuringBackgroundCourse = course
                        },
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

                    // TIER 3A1: Single-Course Custom Background Half-Sheet (color wheel + inline free-rotation cropper)
                    CourseBackgroundConfigSheet(
                        course = configuringBackgroundCourse,
                        allCourses = scheduleCoursesSnapshot,
                        timeConfig = syncViewModel.timeConfigState,
                        defaultResolvedHex = configuringBackgroundCourse?.let { syncViewModel.scheduleState.resolveColorHexFor(it) },
                        resolveDefaultFillForCourse = { target ->
                            syncViewModel.scheduleState.resolveColorStyleFor(target, appState.isDarkTheme).solidFill
                        },
                        backgroundsMap = courseBackgroundsMap,
                        subjectCategories = courseSubjectMap,
                        repository = courseBackgroundRepo,
                        onBackgroundTransitionTriggered = { event ->
                            activeBackgroundTransition = event
                        },
                        onDismiss = { configuringBackgroundCourse = null }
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

                    // TIER 3A4b: Course Class Reminder Half-Sheet (above Dock)
                    CourseReminderSheet(
                        show = showReminderSheet,
                        config = reminderConfig,
                        lastSummary = lastReminderSummary,
                        onSaveSettings = { enabled, leadMinutes ->
                            syncViewModel.saveReminderSettings(enabled, leadMinutes)
                        },
                        onDismiss = { showReminderSheet = false }
                    )

                    // TIER 3A4b2: Homework & Exam Deadline Reminder Half-Sheet (above Dock)
                    DeadlineReminderSheet(
                        show = showDeadlineReminderSheet,
                        config = deadlineReminderConfig,
                        lastSummary = deadlineReminderSummary,
                        onSaveConfig = { updatedCfg ->
                            scope.launch {
                                DeadlineReminderScheduler.saveConfigAndReschedule(context, updatedCfg)
                            }
                        },
                        onDismiss = { showDeadlineReminderSheet = false }
                    )

                    // TIER 3A4c: Android System Calendar Export & Exact Delete Half-Sheet (above Dock)
                    SystemCalendarSheet(
                        show = showSystemCalendarSheet,
                        opState = calendarSyncState,
                        exportedEvents = exportedCalendarEvents,
                        onRefreshCalendars = { syncViewModel.refreshWritableCalendars() },
                        onExportToCalendar = { cal -> syncViewModel.exportScheduleToCalendar(cal) },
                        onDeleteAllExported = { syncViewModel.deleteAllExportedCalendarEvents() },
                        onDismiss = { showSystemCalendarSheet = false }
                    )

                    // TIER 3A5: Hitokoto Auto-Refresh Interval Half-Sheet (above Dock)
                    HitokotoAutoRefreshSheet(
                        show = showHitokotoIntervalSheet,
                        currentIntervalSeconds = hitokotoUiState.settings.safeAutoRefreshIntervalSeconds,
                        onDismiss = { showHitokotoIntervalSheet = false },
                        onConfirmIntervalSeconds = { seconds ->
                            hitokotoViewModel.setAutoRefreshIntervalSeconds(seconds)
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
                            syncViewModel.onChaoxingCredentialsRecovered()
                            homeworkViewModel.setShowLoginSheet(false)
                        },
                        onLogout = {
                            homeworkViewModel.logoutChaoxing()
                            syncViewModel.refreshChaoxingLoginStatus()
                        }
                    )

                    // TIER 3E: Update Strong Modal Prompt + Details/Download Half-Sheet (strictly above Dock)
                    UpdateStrongPromptDialog(
                        screenState = updateScreenState,
                        onUpdateNow = { updateViewModel.startUpdateFromStrongPrompt() },
                        onDismiss = { updateViewModel.dismissStrongUpdatePrompt() }
                    )
                    UpdateDialog(
                        screenState = updateScreenState,
                        onDismiss = { updateViewModel.dismissUpdateSheet() },
                        onStartDownload = { updateViewModel.startDownloadAndVerify() },
                        onCancelDownload = { updateViewModel.cancelDownload() },
                        onInstallVerified = { updateViewModel.installVerifiedApk(context) }
                    )

                    // TIER 3F: Homework Collection Detail Half-Sheet (strictly above Liquid Glass Dock)
                    HomeworkCollectionDetailSheet(
                        collection = inspectingCollection,
                        imageLoader = homeworkViewModel.imageLoader,
                        onOpenAttachmentReader = { att, initialPage ->
                            val cid = inspectingCollection?.collectionId ?: return@HomeworkCollectionDetailSheet
                            activeReaderState = Triple(cid, att.collectionAttachmentId, initialPage)
                        },
                        onNavigateToHomeworkTask = { taskKey ->
                            inspectingCollectionId = null
                            homeworkViewModel.focusTaskFromFiles(taskKey)
                            motionController.navigateTo(AppDestination.Homework) { synced ->
                                appState.currentDestination = synced
                            }
                        },
                        onDeletePage = { page, deleteLocal ->
                            homeworkViewModel.deletePreviewPage(page, deleteLocal) { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDeleteAttachment = { att, deleteLocal ->
                            homeworkViewModel.deleteCollectionAttachment(att, deleteLocal) { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDeleteCollection = { col, deleteLocal ->
                            inspectingCollectionId = null
                            homeworkViewModel.deleteHomeworkCollection(col, deleteLocal) { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onDismiss = { inspectingCollectionId = null }
                    )

                    // Foreground strong prompt whenever credentials are confirmed expired
                    val showForegroundExpiryDialog = isAppForeground &&
                        maintenanceState.credentialHealth == CredentialHealthState.EXPIRED &&
                        maintenanceState.expiryAlertPending &&
                        !showAuthHalfSheet &&
                        !homeworkUiState.showLoginSheet
                    OverlayDialog(
                        show = showForegroundExpiryDialog,
                        title = "登录凭证已过期",
                        summary = "${maintenanceState.activeSource.shortName}的登录凭证或访问令牌已失效，后台定时同步已暂停，本地已有课表仍安全保留。",
                        onDismissRequest = { syncViewModel.acknowledgeForegroundExpiryPrompt() }
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = maintenanceState.credentialDetail,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TextButton(
                                    text = "稍后处理",
                                    onClick = { syncViewModel.acknowledgeForegroundExpiryPrompt() },
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    text = "重新获取凭证",
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = {
                                        syncViewModel.acknowledgeForegroundExpiryPrompt()
                                        if (maintenanceState.activeSource == ScheduleSchoolSource.CHAOXING_KB) {
                                            homeworkViewModel.setShowLoginSheet(true)
                                        } else {
                                            showAuthHalfSheet = true
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // TIER 4: Full-screen Continuous PDF-like Document Preview Reader
                    if (activeReaderCollection != null && activeReaderAttachment != null) {
                        DocumentPreviewReaderOverlay(
                            homeworkTitle = activeReaderCollection.homeworkTitle,
                            attachment = activeReaderAttachment,
                            siblingAttachments = activeReaderCollection.attachments,
                            initialPageIndex = activeReaderState?.third ?: 0,
                            onSwitchAttachment = { nextAtt ->
                                activeReaderState = Triple(
                                    activeReaderCollection.collectionId,
                                    nextAtt.collectionAttachmentId,
                                    0
                                )
                            },
                            onDeletePage = { page, deleteLocal ->
                                homeworkViewModel.deletePreviewPage(page, deleteLocal) { msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDismiss = { activeReaderState = null }
                        )
                    }
                }
                }
            }
            }
        }

        if (useGlasmio) {
            GlasmioBackdropHost(
                sampledColor = miuixSurface,
                modifier = Modifier.fillMaxSize()
            ) {
                ScaffoldBody()
            }
        } else {
            ScaffoldBody()
        }
    }
}

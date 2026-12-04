package com.liquidglass.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.liquidglass.app.core.AppState
import com.liquidglass.app.core.LocalAppState
import com.liquidglass.app.data.homework.TaskBuckets
import com.liquidglass.app.data.homework.TaskType
import com.liquidglass.app.feature.files.FilesScreen
import com.liquidglass.app.feature.homework.ChaoxingLoginSheet
import com.liquidglass.app.feature.homework.HomeworkFilterHalfSheet
import com.liquidglass.app.feature.homework.HomeworkScreen
import com.liquidglass.app.feature.homework.HomeworkViewModel
import com.liquidglass.app.feature.homework.rememberHomeworkBoardTokens
import com.liquidglass.app.feature.schedule.ScheduleScreen
import com.liquidglass.app.feature.schedule.auth.ScheduleAuthHalfSheet
import com.liquidglass.app.feature.schedule.components.CourseDetailSheet
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.sync.ScheduleSyncViewModel
import com.liquidglass.app.feature.settings.SettingsScreen
import com.liquidglass.app.ui.miuix.HybridAppTheme
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Master Hybrid Liquid Glass Dock + MIUIX Scaffold:
 *
 * - TIER 1: [MainPageTrack] — The 4 primary pages (Schedule, Homework, Files, Settings) on ONE
 *   continuous horizontal track driven by [PageMotionController] with natural cubic Bézier motion.
 * - TIER 2: [LiquidGlassDock] — Preserved floating 3-layer Backdrop Liquid Glass Dock.
 * - TIER 3: Root Half-Sheet Overlays — [CourseDetailSheet] and [ScheduleAuthHalfSheet] both share
 *   the unified [com.liquidglass.app.ui.components.MiuixHalfSheet] component (identical corners,
 *   scrim, and complete enter/exit trajectories) with strictly independent business state.
 */
@Composable
fun LiquidGlassScaffold(
    appState: AppState,
    syncViewModel: ScheduleSyncViewModel,
    homeworkViewModel: HomeworkViewModel
) {
    val syncState by syncViewModel.syncState.collectAsState()
    val syncMonthCount by syncViewModel.syncMonthCount.collectAsState()
    val homeworkUiState by homeworkViewModel.uiState.collectAsState()
    val homeworkTasks by homeworkViewModel.tasks.collectAsState()
    val syncRangeSummary = remember(syncMonthCount) {
        syncViewModel.formatSyncRangeSummary(syncMonthCount)
    }
    val motionController = rememberPageMotionController(initialDestination = appState.currentDestination)

    // Strictly separate states for CourseDetailSheet and ScheduleAuthHalfSheet
    var inspectingCourse by remember { mutableStateOf<CourseItem?>(null) }
    var pendingEditCourse by remember { mutableStateOf<CourseItem?>(null) }
    var showAuthHalfSheet by rememberSaveable { mutableStateOf(false) }

    HybridAppTheme(appState = appState) {
        val miuixSurface = MiuixTheme.colorScheme.surface
        val glassTokens = LiquidGlassTheme.tokens
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val dockBottomPadding = navBarBottom + glassTokens.dockHeight + glassTokens.dockBottomMargin + 16.dp

        val rootBackdrop = rememberLayerBackdrop(onDraw = {
            drawRect(miuixSurface)
            drawContent()
        })

        CompositionLocalProvider(LocalAppState provides appState) {
            Scaffold(
                containerColor = miuixSurface,
                contentWindowInsets = WindowInsets(0, 0, 0, 0)
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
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
                                pendingEditCourse = pendingEditCourse,
                                onPendingEditConsumed = { pendingEditCourse = null },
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
                                onPersistTimeConfig = { syncViewModel.persistScheduleAndTimeConfig() },
                                syncMonthCount = syncMonthCount,
                                syncRangeSummary = syncRangeSummary,
                                onSyncMonthCountChange = { syncViewModel.updateSyncMonthCount(it) },
                                dockBottomPadding = dockBottomPadding
                            )
                        }
                    }

                    // TIER 2: Preserved Floating 3-Layer Liquid Glass Dock
                    LiquidGlassDock(
                        backdrop = rootBackdrop,
                        selectedDestination = appState.currentDestination,
                        onSelectDestination = { dest ->
                            motionController.navigateTo(dest) { synced ->
                                appState.currentDestination = synced
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )

                    // TIER 3A: Course Detail Half-Sheet (complete enter/exit flight above Dock)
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
                            pendingEditCourse = course
                        },
                        onDelete = { course ->
                            syncViewModel.scheduleState.deleteCourse(course.id)
                            inspectingCourse = null
                        }
                    )

                    // TIER 3B: Authorization & VPN Capture Half-Sheet (reusing identical MiuixHalfSheet)
                    ScheduleAuthHalfSheet(
                        show = showAuthHalfSheet,
                        viewModel = syncViewModel,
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
                            homeworkViewModel.setShowLoginSheet(false)
                        },
                        onLogout = { homeworkViewModel.logoutChaoxing() }
                    )
                }
            }
        }
    }
}

package com.zhixu.app.feature.schedule

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.core.ScheduleViewMode
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.domain.auth.AuthStatus
import com.zhixu.app.navigation.AppDestination
import com.zhixu.app.feature.schedule.auth.authStatusAccentColor
import com.zhixu.app.feature.schedule.components.CourseBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.CourseEditorDraft
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggSettings
import com.zhixu.app.feature.schedule.easteregg.rememberEasterEggSoundPlayer
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.ScheduleDateUtils
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.view.TraditionalScheduleView
import com.zhixu.app.feature.schedule.view.WeeklyCalendarView
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetSettings
import com.zhixu.app.ui.components.ContinuousRelayText
import com.zhixu.app.ui.components.ProgressivePageScaffold
import com.zhixu.app.ui.components.TopBarBlurStyle
import com.zhixu.app.ui.components.rememberLazyListCollapseProgress
import com.zhixu.app.ui.components.rememberScrollCollapseProgress
import com.zhixu.app.ui.submenu.LiquidIconSubmenu
import com.zhixu.app.ui.submenu.LiquidSubmenuGroup
import com.zhixu.app.ui.submenu.LiquidSubmenuItem
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Schedule screen with transparent Progressive Blur Top Bar, 1.5x Large Title folding continuously
 * into the left-aligned compact bar title on scroll, and clickable credential status pill.
 */
@Composable
fun ScheduleScreen(
    scheduleState: ScheduleUiState,
    authStatus: AuthStatus,
    courseBackgrounds: Map<String, CourseBlockBackground> = emptyMap(),
    subjectCategories: Map<String, String> = emptyMap(),
    manualSubjectOverrideKeys: Set<String> = emptySet(),
    backgroundTransitionEvent: CourseBackgroundTransitionEvent? = null,
    isAppForeground: Boolean = true,
    onOpenAuthSheet: () -> Unit,
    onInspectCourse: (CourseItem) -> Unit,
    onOpenCourseEditor: (CourseEditorDraft) -> Unit = {},
    onOpenTimeConfig: () -> Unit = {},
    onOpenTeachingWeekPicker: () -> Unit = {},
    onOpenReminderSheet: () -> Unit = {},
    onOpenSystemCalendarSheet: () -> Unit = {},
    onPersistTimeConfig: () -> Unit,
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appState = LocalAppState.current
    val timeConfig = scheduleState.timeConfig
    val weekDays = scheduleState.weekDays

    remember(context) { ScheduleEasterEggSettings.ensureInitialized(context) }
    val easterEggPrefs by ScheduleEasterEggSettings.state.collectAsState()
    val easterEggSoundPlayer = rememberEasterEggSoundPlayer(enabled = easterEggPrefs.enabled)

    remember(context) { ScheduleWidgetSettings.ensureInitialized(context) }
    val hideEmptyWeekend by ScheduleWidgetSettings.hideEmptyWeekendState.collectAsState()

    // Recompute schedule easter eggs once on every genuine Schedule screen refresh
    // (returning to Schedule tab, resuming from background, switching week/view, or updating/syncing courses),
    // while keeping results completely stable during scrolling, animations, and unrelated recompositions.
    val isScheduleActive = appState.currentDestination == AppDestination.Schedule
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentIsScheduleActive by rememberUpdatedState(isScheduleActive)

    var wasScheduleActive by remember { mutableStateOf(isScheduleActive) }
    LaunchedEffect(isScheduleActive) {
        if (isScheduleActive && !wasScheduleActive) {
            ScheduleEasterEggSettings.reroll()
        }
        wasScheduleActive = isScheduleActive
    }

    DisposableEffect(lifecycleOwner) {
        var skippedInitialResume = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (skippedInitialResume && currentIsScheduleActive) {
                    ScheduleEasterEggSettings.reroll()
                }
                skippedInitialResume = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val coursesSnapshot = scheduleState.courses.toList()
    var lastScheduleRefreshKey by remember {
        mutableStateOf(Triple(scheduleState.weekOffset, appState.scheduleViewMode, coursesSnapshot))
    }
    LaunchedEffect(scheduleState.weekOffset, appState.scheduleViewMode, coursesSnapshot) {
        val nextKey = Triple(scheduleState.weekOffset, appState.scheduleViewMode, coursesSnapshot)
        if (nextKey != lastScheduleRefreshKey) {
            lastScheduleRefreshKey = nextKey
            ScheduleEasterEggSettings.reroll()
        }
    }

    var wasSyncingSchedule by remember { mutableStateOf(authStatus == AuthStatus.Syncing) }
    LaunchedEffect(authStatus) {
        val syncingNow = authStatus == AuthStatus.Syncing
        if (wasSyncingSchedule && !syncingNow) {
            ScheduleEasterEggSettings.reroll()
        }
        wasSyncingSchedule = syncingNow
    }

    val weeklyScrollState = rememberScrollState()
    val traditionalListState = rememberLazyListState()
    val weeklyCollapse = rememberScrollCollapseProgress(weeklyScrollState)
    val traditionalCollapse = rememberLazyListCollapseProgress(traditionalListState)
    val collapseProgress = if (appState.scheduleViewMode == ScheduleViewMode.WeeklyCalendar) {
        weeklyCollapse
    } else {
        traditionalCollapse
    }

    var showMoreMenu by remember { mutableStateOf(false) }
    var showTeacherOnCards by rememberSaveable { mutableStateOf(false) }
    var selectedSubjectFilter by rememberSaveable { mutableStateOf<String?>(null) }

    val titleText = ScheduleDateUtils.formatMonthYear(weekDays)
    val subtitleText = ScheduleDateUtils.formatWeekRange(weekDays)

    ProgressivePageScaffold(
        title = titleText,
        subtitle = subtitleText,
        collapseProgress = collapseProgress,
        blurStyle = TopBarBlurStyle.UniformFrostedGlass,
        titleChangeDirection = scheduleState.lastWeekChangeDirection,
        subtitleLeading = {
            WeekBadge(
                weekNumber = scheduleState.currentWeekNumber,
                direction = scheduleState.lastWeekChangeDirection,
                onClick = onOpenTeachingWeekPicker
            )
        },
        subtitleTrailing = {
            CredentialStatusPill(
                status = authStatus,
                enabled = true,
                compact = true,
                onClick = onOpenAuthSheet
            )
        },
        actions = {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (scheduleState.isCurrentWeek) MiuixTheme.colorScheme.secondaryContainer
                        else MiuixTheme.colorScheme.primary
                    )
                    .clickable {
                        val wasCurrentWeek = scheduleState.weekOffset == 0
                        scheduleState.jumpToToday()
                        if (wasCurrentWeek) {
                            ScheduleEasterEggSettings.reroll()
                        }
                    }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "今天",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (scheduleState.isCurrentWeek) {
                        MiuixTheme.colorScheme.onSurface
                    } else {
                        MiuixTheme.colorScheme.onPrimary
                    }
                )
            }

            IconButton(
                onClick = { scheduleState.goToPreviousWeek() },
                minWidth = 28.dp,
                minHeight = 30.dp
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronLeft,
                    contentDescription = "上一周",
                    tint = MiuixTheme.colorScheme.onSurface
                )
            }

            IconButton(
                onClick = { scheduleState.goToNextWeek() },
                minWidth = 28.dp,
                minHeight = 30.dp
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "下一周",
                    tint = MiuixTheme.colorScheme.onSurface
                )
            }

            val menuGroups = remember(
                appState.scheduleViewMode,
                showTeacherOnCards,
                hideEmptyWeekend,
                scheduleState.selectedDayOfWeek,
                timeConfig
            ) {
                listOf(
                    LiquidSubmenuGroup(
                        items = listOf(
                            LiquidSubmenuItem(
                                id = "view_weekly",
                                text = "日历周视图",
                                icon = Icons.Rounded.CalendarViewWeek,
                                selected = appState.scheduleViewMode == ScheduleViewMode.WeeklyCalendar,
                                onClick = { appState.scheduleViewMode = ScheduleViewMode.WeeklyCalendar }
                            ),
                            LiquidSubmenuItem(
                                id = "view_traditional",
                                text = "传统课表视图",
                                icon = Icons.Rounded.GridView,
                                selected = appState.scheduleViewMode == ScheduleViewMode.Traditional,
                                onClick = { appState.scheduleViewMode = ScheduleViewMode.Traditional }
                            )
                        )
                    ),
                    LiquidSubmenuGroup(
                        items = listOf(
                            LiquidSubmenuItem(
                                id = "add_course",
                                text = "添加课程",
                                icon = Icons.Rounded.Add,
                                onClick = {
                                    val defaultSlot = timeConfig.sections.getOrNull(2) ?: timeConfig.sections.firstOrNull()
                                    val startSec = defaultSlot?.section ?: 1
                                    val endSec = (startSec + 1).coerceAtMost(timeConfig.sectionCount)
                                    val mapped = timeConfig.timeForSectionRange(startSec, endSec)
                                    onOpenCourseEditor(
                                        CourseEditorDraft(
                                            initialDayOfWeek = scheduleState.selectedDayOfWeek,
                                            initialStartSection = startSec,
                                            initialEndSection = endSec,
                                            initialStartMinute = mapped?.first ?: (10 * 60 + 10),
                                            initialEndMinute = mapped?.second ?: (11 * 60 + 50)
                                        )
                                    )
                                }
                            ),
                            LiquidSubmenuItem(
                                id = "teaching_week",
                                text = "设置当前教学周",
                                icon = Icons.AutoMirrored.Rounded.EventNote,
                                onClick = onOpenTeachingWeekPicker
                            ),
                            LiquidSubmenuItem(
                                id = "time_config",
                                text = "课程时间配置",
                                icon = Icons.Rounded.Schedule,
                                onClick = onOpenTimeConfig
                            ),
                            LiquidSubmenuItem(
                                id = "auth_sync",
                                text = "授权与课表同步",
                                icon = Icons.Rounded.CloudSync,
                                onClick = onOpenAuthSheet
                            ),
                            LiquidSubmenuItem(
                                id = "class_reminder",
                                text = "课前上课提醒",
                                icon = Icons.Rounded.NotificationsActive,
                                onClick = onOpenReminderSheet
                            ),
                            LiquidSubmenuItem(
                                id = "system_calendar",
                                text = "写入系统日历",
                                icon = Icons.Rounded.CalendarMonth,
                                onClick = onOpenSystemCalendarSheet
                            )
                        )
                    ),
                    LiquidSubmenuGroup(
                        items = listOf(
                            LiquidSubmenuItem(
                                id = "toggle_teacher",
                                text = if (showTeacherOnCards) "周视图隐藏教师名" else "周视图显示教师名",
                                icon = Icons.Rounded.PersonOutline,
                                selected = showTeacherOnCards,
                                onClick = { showTeacherOnCards = !showTeacherOnCards }
                            ),
                            LiquidSubmenuItem(
                                id = "toggle_weekend",
                                text = "无课时隐藏周末",
                                icon = Icons.Rounded.EventBusy,
                                selected = hideEmptyWeekend,
                                onClick = {
                                    val next = !hideEmptyWeekend
                                    ScheduleWidgetSettings.setHideEmptyWeekendEnabled(context, next)
                                    ScheduleWidgetProvider.clearRenderFingerprints()
                                    ScheduleWidgetProvider.refreshAllWidgets(context)
                                }
                            )
                        )
                    )
                )
            }
            LiquidIconSubmenu(
                expanded = showMoreMenu,
                onExpandedChange = { showMoreMenu = it },
                icon = Icons.Rounded.MoreVert,
                contentDescription = "更多选项",
                groups = menuGroups,
                buttonWidth = 28.dp,
                buttonHeight = 30.dp
            )
        },
        modifier = modifier
    ) { topBarInset ->
        AnimatedContent(
            targetState = appState.scheduleViewMode,
            transitionSpec = {
                fadeIn(tween(240, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(180, easing = FastOutSlowInEasing))
            },
            label = "ScheduleViewModeTransition",
            modifier = Modifier.fillMaxSize()
        ) { mode ->
            when (mode) {
                ScheduleViewMode.Traditional -> TraditionalScheduleView(
                    state = scheduleState,
                    listState = traditionalListState,
                    topBarInset = topBarInset,
                    dockBottomPadding = dockBottomPadding,
                    hideEmptyWeekend = hideEmptyWeekend,
                    courseBackgrounds = courseBackgrounds,
                    subjectCategories = subjectCategories,
                    manualSubjectOverrideKeys = manualSubjectOverrideKeys,
                    selectedSubjectFilter = selectedSubjectFilter,
                    onSelectSubjectFilter = { selectedSubjectFilter = it },
                    backgroundTransitionEvent = backgroundTransitionEvent,
                    isPageVisible = isScheduleActive && isAppForeground,
                    easterEggPrefs = easterEggPrefs,
                    onPlayEasterEggSound = { easterEggSoundPlayer?.play(it) },
                    onCourseClick = onInspectCourse,
                    onAddCourseForDay = { dayOfWeek ->
                        val startSec = 3.coerceAtMost(timeConfig.sectionCount)
                        val endSec = (startSec + 1).coerceAtMost(timeConfig.sectionCount)
                        val mapped = timeConfig.timeForSectionRange(startSec, endSec)
                        onOpenCourseEditor(
                            CourseEditorDraft(
                                initialDayOfWeek = dayOfWeek,
                                initialStartSection = startSec,
                                initialEndSection = endSec,
                                initialStartMinute = mapped?.first ?: (10 * 60 + 10),
                                initialEndMinute = mapped?.second ?: (11 * 60 + 50)
                            )
                        )
                    }
                )

                ScheduleViewMode.WeeklyCalendar -> WeeklyCalendarView(
                    state = scheduleState,
                    verticalScrollState = weeklyScrollState,
                    topBarInset = topBarInset,
                    collapseProgress = collapseProgress,
                    dockBottomPadding = dockBottomPadding,
                    showTeacherOnCards = showTeacherOnCards,
                    hideEmptyWeekend = hideEmptyWeekend,
                    courseBackgrounds = courseBackgrounds,
                    subjectCategories = subjectCategories,
                    manualSubjectOverrideKeys = manualSubjectOverrideKeys,
                    selectedSubjectFilter = selectedSubjectFilter,
                    onSelectSubjectFilter = { selectedSubjectFilter = it },
                    backgroundTransitionEvent = backgroundTransitionEvent,
                    isPageVisible = isScheduleActive && isAppForeground,
                    easterEggPrefs = easterEggPrefs,
                    onPlayEasterEggSound = { easterEggSoundPlayer?.play(it) },
                    onCourseClick = onInspectCourse,
                    onEmptySlotClick = { dayOfWeek, startSec, endSec, startMin, endMin ->
                        onOpenCourseEditor(
                            CourseEditorDraft(
                                initialDayOfWeek = dayOfWeek,
                                initialStartSection = startSec,
                                initialEndSection = endSec,
                                initialStartMinute = startMin,
                                initialEndMinute = endMin
                            )
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun WeekBadge(
    weekNumber: Int,
    direction: Int = 0,
    onClick: () -> Unit = {}
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(MiuixTheme.colorScheme.tertiaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        ContinuousRelayText(
            text = "第${weekNumber}周",
            direction = direction,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onTertiaryContainer,
            travelDp = 9f
        )
    }
}

/**
 * Compact, fully clickable MIUIX credential status pill with continuous nonlinear vertical relay.
 */
@Composable
private fun CredentialStatusPill(
    status: AuthStatus,
    enabled: Boolean = true,
    compact: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = authStatusAccentColor(status)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (compact) 5.dp else 6.dp))
            .background(accent.copy(alpha = 0.13f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(
                horizontal = if (compact) 5.dp else 7.dp,
                vertical = if (compact) 1.dp else 3.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = status,
            transitionSpec = {
                (slideInVertically(tween(240, easing = FastOutSlowInEasing)) { -it / 2 } +
                    fadeIn(tween(220, easing = FastOutSlowInEasing))) togetherWith
                    (slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { it / 2 } +
                        fadeOut(tween(180, easing = FastOutSlowInEasing)))
            },
            label = "TopCredentialStatusPill"
        ) { current ->
            val currentAccent = authStatusAccentColor(current)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(if (compact) 5.dp else 6.dp)
                        .clip(CircleShape)
                        .background(currentAccent)
                )
                Text(
                    text = current.label,
                    fontSize = if (compact) 9.5.sp else 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = currentAccent,
                    maxLines = 1
                )
            }
        }
    }
}

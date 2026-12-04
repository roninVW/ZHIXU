package com.liquidglass.app.feature.schedule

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
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liquidglass.app.core.LocalAppState
import com.liquidglass.app.core.ScheduleViewMode
import com.liquidglass.app.domain.auth.AuthStatus
import com.liquidglass.app.feature.schedule.auth.authStatusAccentColor
import com.liquidglass.app.feature.schedule.components.CourseEditorDraft
import com.liquidglass.app.feature.schedule.components.CourseEditorSheet
import com.liquidglass.app.feature.schedule.components.ScheduleTimeConfigSheet
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.model.CoursePalette
import com.liquidglass.app.feature.schedule.model.ScheduleDateUtils
import com.liquidglass.app.feature.schedule.model.ScheduleUiState
import com.liquidglass.app.feature.schedule.view.TraditionalScheduleView
import com.liquidglass.app.feature.schedule.view.WeeklyCalendarView
import com.liquidglass.app.ui.components.ContinuousRelayText
import com.liquidglass.app.ui.components.ProgressivePageScaffold
import com.liquidglass.app.ui.components.TopBarBlurStyle
import com.liquidglass.app.ui.components.rememberLazyListCollapseProgress
import com.liquidglass.app.ui.components.rememberScrollCollapseProgress
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Schedule screen with transparent Progressive Blur Top Bar, 1.5x Large Title folding continuously
 * into the left-aligned compact bar title on scroll, and clickable credential status pill.
 */
@Composable
fun ScheduleScreen(
    scheduleState: ScheduleUiState,
    authStatus: AuthStatus,
    onOpenAuthSheet: () -> Unit,
    onInspectCourse: (CourseItem) -> Unit,
    pendingEditCourse: CourseItem? = null,
    onPendingEditConsumed: () -> Unit = {},
    onPersistTimeConfig: () -> Unit,
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val appState = LocalAppState.current
    val timeConfig = scheduleState.timeConfig
    val weekDays = scheduleState.weekDays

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
    var showTimeConfigSheet by remember { mutableStateOf(false) }
    var editorDraft by remember { mutableStateOf<CourseEditorDraft?>(null) }

    LaunchedEffect(pendingEditCourse) {
        if (pendingEditCourse != null) {
            editorDraft = CourseEditorDraft(existingCourse = pendingEditCourse)
            onPendingEditConsumed()
        }
    }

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
                direction = scheduleState.lastWeekChangeDirection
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
                    .clickable { scheduleState.jumpToToday() }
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

            Box {
                IconButton(
                    onClick = { showMoreMenu = true },
                    holdDownState = showMoreMenu,
                    minWidth = 28.dp,
                    minHeight = 30.dp
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多选项",
                        tint = MiuixTheme.colorScheme.onSurface
                    )
                }

                val menuItems = listOf(
                    "日历周视图",
                    "传统课表视图",
                    "添加课程",
                    "课程时间配置",
                    "授权与课表同步",
                    if (showTeacherOnCards) "周视图隐藏教师名" else "周视图显示教师名"
                )
                OverlayListPopup(
                    show = showMoreMenu,
                    alignment = PopupPositionProvider.Align.TopEnd,
                    onDismissRequest = { showMoreMenu = false }
                ) {
                    ListPopupColumn {
                        menuItems.forEachIndexed { idx, label ->
                            val isSelected = when (idx) {
                                0 -> appState.scheduleViewMode == ScheduleViewMode.WeeklyCalendar
                                1 -> appState.scheduleViewMode == ScheduleViewMode.Traditional
                                5 -> showTeacherOnCards
                                else -> false
                            }
                            DropdownImpl(
                                text = label,
                                optionSize = menuItems.size,
                                isSelected = isSelected,
                                index = idx,
                                onSelectedIndexChange = {
                                    showMoreMenu = false
                                    when (idx) {
                                        0 -> appState.scheduleViewMode = ScheduleViewMode.WeeklyCalendar
                                        1 -> appState.scheduleViewMode = ScheduleViewMode.Traditional
                                        2 -> {
                                            val defaultSlot = timeConfig.sections.getOrNull(2) ?: timeConfig.sections.firstOrNull()
                                            val startSec = defaultSlot?.section ?: 1
                                            val endSec = (startSec + 1).coerceAtMost(timeConfig.sectionCount)
                                            val mapped = timeConfig.timeForSectionRange(startSec, endSec)
                                            editorDraft = CourseEditorDraft(
                                                initialDayOfWeek = scheduleState.selectedDayOfWeek,
                                                initialStartSection = startSec,
                                                initialEndSection = endSec,
                                                initialStartMinute = mapped?.first ?: (10 * 60 + 10),
                                                initialEndMinute = mapped?.second ?: (11 * 60 + 50)
                                            )
                                        }
                                        3 -> showTimeConfigSheet = true
                                        4 -> onOpenAuthSheet()
                                        5 -> showTeacherOnCards = !showTeacherOnCards
                                    }
                                }
                            )
                        }
                    }
                }
            }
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
                    onCourseClick = onInspectCourse,
                    onAddCourseForDay = { dayOfWeek ->
                        val startSec = 3.coerceAtMost(timeConfig.sectionCount)
                        val endSec = (startSec + 1).coerceAtMost(timeConfig.sectionCount)
                        val mapped = timeConfig.timeForSectionRange(startSec, endSec)
                        editorDraft = CourseEditorDraft(
                            initialDayOfWeek = dayOfWeek,
                            initialStartSection = startSec,
                            initialEndSection = endSec,
                            initialStartMinute = mapped?.first ?: (10 * 60 + 10),
                            initialEndMinute = mapped?.second ?: (11 * 60 + 50)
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
                    onCourseClick = onInspectCourse,
                    onEmptySlotClick = { dayOfWeek, startSec, endSec, startMin, endMin ->
                        editorDraft = CourseEditorDraft(
                            initialDayOfWeek = dayOfWeek,
                            initialStartSection = startSec,
                            initialEndSection = endSec,
                            initialStartMinute = startMin,
                            initialEndMinute = endMin
                        )
                    }
                )
            }
        }
    }

    CourseEditorSheet(
        draft = editorDraft,
        timeConfig = timeConfig,
        onDismiss = { editorDraft = null },
        onSave = { saved ->
            if (editorDraft?.existingCourse != null) {
                scheduleState.updateCourse(saved)
            } else {
                scheduleState.addCourse(saved)
            }
            CoursePalette.swatchHexes.getOrNull(saved.colorIndex)?.let { hex ->
                scheduleState.setUserColorForTitle(saved.title, hex)
            }
            editorDraft = null
        }
    )

    ScheduleTimeConfigSheet(
        show = showTimeConfigSheet,
        timeConfig = timeConfig,
        onDismiss = {
            showTimeConfigSheet = false
            onPersistTimeConfig()
        }
    )
}

@Composable
private fun WeekBadge(
    weekNumber: Int,
    direction: Int = 0
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(MiuixTheme.colorScheme.tertiaryContainer)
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

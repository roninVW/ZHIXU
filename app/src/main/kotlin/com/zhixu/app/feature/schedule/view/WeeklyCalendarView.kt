package com.zhixu.app.feature.schedule.view

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.background.CourseBackgroundGifEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundImageStore
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.data.schedule.background.CourseBlockGifBackdrop
import com.zhixu.app.data.schedule.background.ResolvedCourseBackground
import com.zhixu.app.feature.schedule.components.CourseBackgroundBlurTransitionMath
import com.zhixu.app.feature.schedule.components.CourseBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.CourseBlockBlurTransitionSurface
import com.zhixu.app.feature.schedule.components.CourseBlockImageBackdrop
import com.zhixu.app.feature.schedule.components.ScheduleSubjectFilterBar
import com.zhixu.app.feature.schedule.components.buildWeekSwitchBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.shouldTriggerWeekSwitchBackgroundBlur
import com.zhixu.app.feature.schedule.easteregg.PlushEasterEggButton
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggCharacter
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggGenerator
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggPrefs
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseColorStyle
import com.zhixu.app.feature.schedule.model.CourseIdentityMatcher
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.ScheduleDateUtils
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleTimelineLayout
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.SectionLayoutBand
import com.zhixu.app.feature.schedule.model.TrackedWeekCourseSlot
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.components.ContinuousRelayText
import com.zhixu.app.ui.components.ProgressiveTopBarDefaults
import com.zhixu.app.ui.components.uniformFrostedGlassBackdrop
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val MinEmergencyColumnWidth = 42.dp

/**
 * Optimized 7-day Weekly Calendar View:
 *
 * - Sticky 7-day weekday header strip uses the EXACT SAME Backdrop Gaussian frosted glass
 *   (`uniformFrostedGlassBackdrop`) as the Schedule top bar, sampling ONLY the scrolling timeline
 *   grid below (`gridBackdrop`) with zero recursive self-sampling and zero white edge lines.
 * - Switching weeks keeps the top bar, weekday strip, left time axis, grid lines, and separator bands
 *   100% STATIC.
 * - Courses are matched across weeks by `title + location + teacher` via [CourseIdentityMatcher]:
 *   - Identical courses at the same slot remain rock-steady (zero animation).
 *   - Identical courses moving to a new day/time glide continuously across `(x, y, height)`.
 *   - Truly added/removed courses perform coupled sink/float-up + Gaussian blur continuous transitions.
 */
@Composable
fun WeeklyCalendarView(
    state: ScheduleUiState,
    verticalScrollState: ScrollState,
    topBarInset: Dp,
    collapseProgress: Float,
    dockBottomPadding: Dp,
    showTeacherOnCards: Boolean,
    hideEmptyWeekend: Boolean = false,
    courseBackgrounds: Map<String, CourseBlockBackground> = emptyMap(),
    subjectCategories: Map<String, String> = emptyMap(),
    manualSubjectOverrideKeys: Set<String> = emptySet(),
    selectedSubjectFilter: String? = null,
    onSelectSubjectFilter: (String?) -> Unit = {},
    backgroundTransitionEvent: CourseBackgroundTransitionEvent? = null,
    isPageVisible: Boolean = true,
    easterEggPrefs: ScheduleEasterEggPrefs = ScheduleEasterEggPrefs(enabled = false),
    onPlayEasterEggSound: (ScheduleEasterEggCharacter) -> Unit = {},
    onCourseClick: (CourseItem) -> Unit,
    onEmptySlotClick: (dayOfWeek: Int, startSection: Int, endSection: Int, startMinute: Int, endMinute: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppState.current.isDarkTheme
    val timeConfig = state.timeConfig
    val density = LocalDensity.current
    val surfaceColor = MiuixTheme.colorScheme.surface

    val horizontalScrollState = rememberScrollState()

    var nowMinutes by remember { mutableIntStateOf(ScheduleDateUtils.currentTimeMinutes()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMinutes = ScheduleDateUtils.currentTimeMinutes()
            delay(60_000L)
        }
    }

    val sectionsSnapshot = timeConfig.sections.toList()
    val timeline = remember(
        sectionsSnapshot,
        timeConfig.afternoonBoundaryMinute,
        timeConfig.eveningBoundaryMinute
    ) {
        ScheduleTimelineLayout.build(
            sections = sectionsSnapshot,
            afternoonBoundaryMinute = timeConfig.afternoonBoundaryMinute,
            eveningBoundaryMinute = timeConfig.eveningBoundaryMinute
        )
    }

    val weekNumber = state.currentWeekNumber
    val weekDays = state.weekDays
    val weekDirection = state.lastWeekChangeDirection

    val occurrencesByDay = weekDays.map { day ->
        state.occurrencesForDay(day, weekNumber)
    }
    val saturdayHasCourses = occurrencesByDay.getOrNull(5)?.isNotEmpty() == true
    val sundayHasCourses = occurrencesByDay.getOrNull(6)?.isNotEmpty() == true
    val visibleDayNumbers = remember(hideEmptyWeekend, saturdayHasCourses, sundayHasCourses) {
        ScheduleWidgetProvider.resolveVisibleDaysOfWeek(
            hideEmptyWeekend = hideEmptyWeekend,
            saturdayHasCourses = saturdayHasCourses,
            sundayHasCourses = sundayHasCourses
        )
    }
    val visibleDays = remember(weekDays, visibleDayNumbers) {
        visibleDayNumbers.mapNotNull { dow -> weekDays.getOrNull(dow - 1) }
    }
    val visibleColumnIndexByDay = remember(visibleDays) {
        visibleDays.withIndex().associate { (index, day) -> day.dayOfWeek to index }
    }
    val effectiveSelectedDay = ScheduleWidgetProvider.resolveEffectiveSelectedDay(
        requestedDay = state.selectedDayOfWeek,
        visibleDays = visibleDayNumbers
    )

    val allDayByDay = occurrencesByDay.map { list -> list.filter { it.renderAsAllDay } }
    val timedByDay = occurrencesByDay.map { list -> list.filterNot { it.renderAsAllDay } }
    val allTimedOccurrences = visibleDays.flatMap { day -> timedByDay[day.dayOfWeek - 1] }
    val allWeekVisibleCourses = remember(visibleDays, occurrencesByDay) {
        visibleDays.flatMap { day -> occurrencesByDay[day.dayOfWeek - 1].map { it.course } }
    }
    val weekSubjectSummary = remember(allWeekVisibleCourses, subjectCategories, manualSubjectOverrideKeys) {
        CourseSubjectClassifier.summarizeSubjects(
            courses = allWeekVisibleCourses,
            persistedOverrides = subjectCategories,
            manualOverrideKeys = manualSubjectOverrideKeys
        )
    }
    val effectiveSubjectFilter = selectedSubjectFilter?.takeIf { sel ->
        weekSubjectSummary.any { it.first == sel }
    }

    // Pure deterministic 15% blank-slot easter eggs (never persisted, never overlaps real courses,
    // stable across Compose recompositions and identical week/date revisits).
    val occupiedSlotSignature = remember(weekDays, timedByDay) {
        buildString {
            weekDays.forEachIndexed { idx, day ->
                append(day.isoDate).append(':')
                timedByDay[idx].forEach { occ ->
                    append(occ.startMinuteOnDay).append('-').append(occ.endMinuteOnDay).append(',')
                }
                append('|')
            }
        }
    }
    val weekEasterEggs = remember(
        occupiedSlotSignature,
        sectionsSnapshot,
        timeConfig.afternoonBoundaryMinute,
        timeConfig.eveningBoundaryMinute,
        easterEggPrefs
    ) {
        ScheduleEasterEggGenerator.generateForWeek(
            weekDays = weekDays,
            sections = sectionsSnapshot,
            periodForMinute = { min -> timeConfig.periodForMinute(min).ordinal },
            timedOccurrencesByDay = timedByDay,
            enabled = easterEggPrefs.enabled,
            seed = easterEggPrefs.seed
        )
    }
    val visibleWeekEasterEggs = remember(weekEasterEggs, visibleColumnIndexByDay) {
        weekEasterEggs.filter { it.dayOfWeek in visibleColumnIndexByDay }
    }
    val maxAllDayRows = (visibleDays.maxOfOrNull { day -> allDayByDay[day.dayOfWeek - 1].size } ?: 0).coerceAtMost(3)
    val hasAllDayEvents = maxAllDayRows > 0
    val targetAllDayStripHeight = if (hasAllDayEvents) (maxAllDayRows * 22 + 10).dp else 0.dp
    val allDayStripHeight by animateDpAsState(
        targetValue = targetAllDayStripHeight,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "AllDayStripHeight"
    )

    // Dedicated Backdrop sampling ONLY the scrolling course grid below the sticky weekday bar
    val gridBackdrop = rememberLayerBackdrop(onDraw = {
        drawRect(surfaceColor)
        drawContent()
    })

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor)
    ) {
        val visibleDayCount = visibleDays.size.coerceAtLeast(1)
        val isWideScreen = maxWidth >= 560.dp
        val timeAxisWidth = if (isWideScreen) 46.dp else 36.dp
        val availableGridWidth = (maxWidth - timeAxisWidth).coerceAtLeast(240.dp)
        val rawColumnWidth = availableGridWidth / visibleDayCount
        val fitsAllVisibleDays = rawColumnWidth >= MinEmergencyColumnWidth
        val dayColumnWidth = if (fitsAllVisibleDays) rawColumnWidth else MinEmergencyColumnWidth
        val totalGridWidth = dayColumnWidth * visibleDayCount

        val colWidthPx = with(density) { dayColumnWidth.toPx() }
        val viewportWidthPx = with(density) { availableGridWidth.toPx() }

        LaunchedEffect(effectiveSelectedDay, state.weekOffset, fitsAllVisibleDays, visibleDayCount) {
            if (!fitsAllVisibleDays) {
                val colIdx = visibleColumnIndexByDay[effectiveSelectedDay] ?: 0
                val targetCenter = (colIdx + 0.5f) * colWidthPx
                val targetScroll = (targetCenter - viewportWidthPx / 2f)
                    .fastRoundToInt()
                    .coerceIn(0, horizontalScrollState.maxValue.coerceAtLeast(0))
                horizontalScrollState.animateScrollTo(targetScroll)
            }
        }

        val weekSwipeModifier = if (fitsAllVisibleDays) {
            Modifier.weekSwipeGesture(
                onSwipePrev = { state.goToPreviousWeek() },
                onSwipeNext = { state.goToNextWeek() }
            )
        } else {
            Modifier
        }

        val largeTitleBlockHeight = CollapsingTitleDefaults.LargeTitleSlotHeight
        val weekdayStripHeight = 46.dp
        val subjectFilterStripHeight = if (weekSubjectSummary.size >= 2) 34.dp else 0.dp
        val pinnedStripOffsetY = topBarInset + lerp(largeTitleBlockHeight.value, 0f, collapseProgress.coerceIn(0f, 1f)).dp
        val gridTotalHeight = timeline.totalHeightDp.coerceAtLeast(360.dp)
        val dividerColor = MiuixTheme.colorScheme.dividerLine
        val separatorBg = MiuixTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.55f else 0.72f)
        val todayColumnTint = MiuixTheme.colorScheme.primary.copy(alpha = if (isDark) 0.08f else 0.04f)
        val nowLineColor = MiuixTheme.colorScheme.primary

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(weekSwipeModifier)
        ) {
            // LAYER A (Sampled by gridBackdrop): Full-bleed scrolling timeline body
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(gridBackdrop)
                    .verticalScroll(verticalScrollState)
            ) {
                Spacer(
                    modifier = Modifier.height(
                        topBarInset + largeTitleBlockHeight + weekdayStripHeight + subjectFilterStripHeight + allDayStripHeight
                    )
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(gridTotalHeight)
                ) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        // STATIC LEFT COMPACT SECTION TIME AXIS
                        Box(
                            modifier = Modifier
                                .width(timeAxisWidth)
                                .fillMaxHeight()
                                .background(surfaceColor)
                        ) {
                            timeline.sectionBands.forEach { band ->
                                SectionAxisCell(
                                    band = band,
                                    width = timeAxisWidth
                                )
                            }

                            timeline.separatorBands.forEach { sep ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(sep.heightDp)
                                        .offset(y = sep.topDp)
                                        .background(separatorBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = sep.label,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .width(0.5.dp)
                                    .fillMaxHeight()
                                    .background(dividerColor)
                            )
                        }

                        // STATIC VISIBLE-DAY GRID WITH CROSS-WEEK IDENTITY-MATCHED COURSE OVERLAY
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clipToBounds()
                                .then(
                                    if (!fitsAllVisibleDays) Modifier.horizontalScroll(horizontalScrollState)
                                    else Modifier
                                )
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(totalGridWidth)
                                    .fillMaxHeight()
                            ) {
                                // Static grid hairlines, today tint, and Morning/Afternoon/Evening separators
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val colW = size.width / visibleDayCount.toFloat()

                                    visibleDays.forEachIndexed { idx, day ->
                                        if (day.isToday) {
                                            drawRect(
                                                color = todayColumnTint,
                                                topLeft = Offset(idx * colW, 0f),
                                                size = androidx.compose.ui.geometry.Size(colW, size.height)
                                            )
                                        }
                                    }

                                    for (col in 1 until visibleDayCount) {
                                        val x = col * colW
                                        drawLine(
                                            color = dividerColor.copy(alpha = 0.50f),
                                            start = Offset(x, 0f),
                                            end = Offset(x, size.height),
                                            strokeWidth = 0.8f
                                        )
                                    }

                                    timeline.sectionBands.forEach { band ->
                                        val bottomY = with(density) { band.bottomDp.toPx() }
                                        drawLine(
                                            color = dividerColor.copy(alpha = 0.55f),
                                            start = Offset(0f, bottomY),
                                            end = Offset(size.width, bottomY),
                                            strokeWidth = 0.8f
                                        )
                                    }

                                    timeline.separatorBands.forEach { sep ->
                                        val topY = with(density) { sep.topDp.toPx() }
                                        val hPx = with(density) { sep.heightDp.toPx() }
                                        drawRect(
                                            color = separatorBg,
                                            topLeft = Offset(0f, topY),
                                            size = androidx.compose.ui.geometry.Size(size.width, hPx)
                                        )
                                        drawLine(
                                            color = dividerColor.copy(alpha = 0.75f),
                                            start = Offset(0f, topY),
                                            end = Offset(size.width, topY),
                                            strokeWidth = 1f
                                        )
                                        drawLine(
                                            color = dividerColor.copy(alpha = 0.75f),
                                            start = Offset(0f, topY + hPx),
                                            end = Offset(size.width, topY + hPx),
                                            strokeWidth = 1f
                                        )
                                    }
                                }

                                // Empty-slot tap catcher across all visible columns
                                Row(modifier = Modifier.fillMaxSize()) {
                                    visibleDays.forEach { day ->
                                        Box(
                                            modifier = Modifier
                                                .width(dayColumnWidth)
                                                .fillMaxHeight()
                                                .pointerInput(day.dayOfWeek, timeline) {
                                                    detectTapGestures { tapOffset ->
                                                        state.selectDay(day.dayOfWeek)
                                                        val tapDp = with(density) { tapOffset.y.toDp() }
                                                        val tappedSlot = timeline.sectionAtY(tapDp) ?: return@detectTapGestures
                                                        val nextSlot = timeConfig.sections
                                                            .firstOrNull {
                                                                it.section == tappedSlot.section + 1 &&
                                                                    timeConfig.periodForMinute(it.startMinute) ==
                                                                    timeConfig.periodForMinute(tappedSlot.startMinute)
                                                            }
                                                        val endSec = nextSlot?.section ?: tappedSlot.section
                                                        val endMin = nextSlot?.endMinute ?: tappedSlot.endMinute
                                                        onEmptySlotClick(
                                                            day.dayOfWeek,
                                                            tappedSlot.section,
                                                            endSec,
                                                            tappedSlot.startMinute,
                                                            endMin
                                                        )
                                                    }
                                                }
                                        )
                                    }
                                }

                                // Playful visual-only easter egg plush buttons in unoccupied blank cells
                                // (sits above empty-slot tap catcher and strictly below real courses).
                                if (visibleWeekEasterEggs.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(0.5f)
                                    ) {
                                        visibleWeekEasterEggs.forEach { egg ->
                                            val eggColIndex = visibleColumnIndexByDay[egg.dayOfWeek]
                                            if (eggColIndex != null) {
                                                key(egg.id) {
                                                    val eggX = dayColumnWidth * eggColIndex
                                                    val eggTop = timeline.yForMinute(egg.startMinute) + 1.dp
                                                    val eggHeight = (
                                                        timeline.yForMinute(egg.endMinute) -
                                                            timeline.yForMinute(egg.startMinute) -
                                                            2.dp
                                                        ).coerceAtLeast(24.dp)
                                                    PlushEasterEggButton(
                                                        placement = egg,
                                                        isDark = isDark,
                                                        onPlaySound = onPlayEasterEggSound,
                                                        modifier = Modifier
                                                            .offset(x = eggX, y = eggTop)
                                                            .width(dayColumnWidth)
                                                            .height(eggHeight)
                                                            .padding(horizontal = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Unified Cross-Grid Course Overlay: ONLY changed courses animate!
                                AnimatedWeekCourseOverlay(
                                    occurrences = allTimedOccurrences,
                                    visibleColumnIndexByDay = visibleColumnIndexByDay,
                                    timeline = timeline,
                                    dayColumnWidth = dayColumnWidth,
                                    state = state,
                                    isDark = isDark,
                                    isWideScreen = isWideScreen,
                                    showTeacher = showTeacherOnCards,
                                    courseBackgrounds = courseBackgrounds,
                                    subjectCategories = subjectCategories,
                                    manualSubjectOverrideKeys = manualSubjectOverrideKeys,
                                    selectedSubjectFilter = effectiveSubjectFilter,
                                    backgroundTransitionEvent = backgroundTransitionEvent,
                                    isPageVisible = isPageVisible,
                                    onCourseClick = { occ ->
                                        state.selectDay(occ.day.dayOfWeek)
                                        onCourseClick(occ.course)
                                    }
                                )

                                // Current Time Horizontal Indicator Line
                                val todayIndex = visibleDays.indexOfFirst { it.isToday }
                                if (todayIndex >= 0 && nowMinutes in timeline.firstMinute..timeline.lastMinute) {
                                    val nowYDp = timeline.yForMinute(nowMinutes)
                                    val dotX = dayColumnWidth * todayIndex
                                    Canvas(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(10.dp)
                                            .offset(y = nowYDp - 5.dp)
                                    ) {
                                        val cy = size.height / 2f
                                        val startX = with(density) { dotX.toPx() }
                                        val endX = startX + with(density) { dayColumnWidth.toPx() }

                                        drawLine(
                                            color = nowLineColor.copy(alpha = 0.25f),
                                            start = Offset(0f, cy),
                                            end = Offset(size.width, cy),
                                            strokeWidth = 1.8f
                                        )
                                        drawLine(
                                            color = nowLineColor,
                                            start = Offset(startX, cy),
                                            end = Offset(endX, cy),
                                            strokeWidth = 3.5f
                                        )
                                        drawCircle(
                                            color = nowLineColor,
                                            radius = 7f,
                                            center = Offset(startX, cy)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(dockBottomPadding + 160.dp))
            }

            // LAYER B (Above Grid, Below Top Bar): Sticky 7-day Weekday Date Strip with IDENTICAL
            // Uniform Frosted Glass Backdrop Blur (zero white edge, live scrolling background sampling)
            val totalHeaderStripHeight = weekdayStripHeight + subjectFilterStripHeight + allDayStripHeight
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset(y = pinnedStripOffsetY)
                    .height(totalHeaderStripHeight)
                    .zIndex(1f)
            ) {
                // Background: Identical uniform frosted glass Backdrop blur as Schedule top bar
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .uniformFrostedGlassBackdrop(
                            backdrop = gridBackdrop,
                            surfaceColor = surfaceColor,
                            blurRadius = ProgressiveTopBarDefaults.UniformFrostedBlurRadius
                        )
                )

                // Foreground: Crisp weekday text, dates, selection circles, and optional All-Day pills
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(weekdayStripHeight)
                            .padding(top = 2.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.width(timeAxisWidth),
                            contentAlignment = Alignment.Center
                        ) {
                            ContinuousRelayText(
                                text = "${weekDays.first().month}月",
                                direction = weekDirection,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .then(
                                    if (!fitsAllVisibleDays) Modifier.horizontalScroll(horizontalScrollState)
                                    else Modifier
                                )
                        ) {
                            visibleDays.forEach { day ->
                                CompactDayHeaderCell(
                                    day = day,
                                    isSelected = effectiveSelectedDay == day.dayOfWeek,
                                    width = dayColumnWidth,
                                    compact = !isWideScreen,
                                    onClick = { state.selectDay(day.dayOfWeek) }
                                )
                            }
                        }
                    }

                    if (weekSubjectSummary.size >= 2) {
                        ScheduleSubjectFilterBar(
                            subjects = weekSubjectSummary,
                            totalCount = allWeekVisibleCourses.size,
                            selectedSubject = effectiveSubjectFilter,
                            onSelectSubject = onSelectSubjectFilter,
                            isDark = isDark,
                            modifier = Modifier
                                .height(subjectFilterStripHeight)
                                .padding(bottom = 4.dp)
                        )
                    }

                    if (hasAllDayEvents) {
                        HorizontalDivider(color = dividerColor.copy(alpha = 0.35f))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(allDayStripHeight)
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(timeAxisWidth)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "全天",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .then(
                                        if (!fitsAllVisibleDays) Modifier.horizontalScroll(horizontalScrollState)
                                        else Modifier
                                    )
                            ) {
                                visibleDays.forEach { day ->
                                    val dayIdx = day.dayOfWeek - 1
                                    val dayAllDays = allDayByDay[dayIdx]
                                    Column(
                                        modifier = Modifier
                                            .width(dayColumnWidth)
                                            .padding(horizontal = 1.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        dayAllDays.take(3).forEach { occ ->
                                            key(occ.course.courseIdentityKey + "_" + dayIdx) {
                                                AllDayEventPill(
                                                    occurrence = occ,
                                                    palette = state.resolveColorStyleFor(occ.course, isDark),
                                                    customBackground = CourseBackgroundIdentity.resolve(
                                                        occ.course,
                                                        courseBackgrounds,
                                                        subjectCategories
                                                    ),
                                                    backgroundTransitionEvent = backgroundTransitionEvent,
                                                    isPageVisible = isPageVisible,
                                                    onClick = {
                                                        state.selectDay(day.dayOfWeek)
                                                        onCourseClick(occ.course)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unified 7-day course layer performing cross-week reconciliation strictly by `title + location + teacher`:
 * - Unchanged courses keep their exact slotKey and stay 100% motionless.
 * - Same-identity courses that change day or time smoothly glide across `(x, y, height)`.
 * - Truly added/removed courses animate with coupled vertical sink/float-up + Gaussian blur.
 */
@Composable
private fun AnimatedWeekCourseOverlay(
    occurrences: List<DayCourseOccurrence>,
    visibleColumnIndexByDay: Map<Int, Int>,
    timeline: ScheduleTimelineLayout,
    dayColumnWidth: Dp,
    state: ScheduleUiState,
    isDark: Boolean,
    isWideScreen: Boolean,
    showTeacher: Boolean,
    courseBackgrounds: Map<String, CourseBlockBackground>,
    subjectCategories: Map<String, String> = emptyMap(),
    manualSubjectOverrideKeys: Set<String> = emptySet(),
    selectedSubjectFilter: String? = null,
    backgroundTransitionEvent: CourseBackgroundTransitionEvent?,
    isPageVisible: Boolean,
    onCourseClick: (DayCourseOccurrence) -> Unit
) {
    var nextSlotCounter by remember { mutableIntStateOf(0) }
    var trackedSlots by remember {
        mutableStateOf(
            occurrences.map { occ ->
                TrackedWeekCourseSlot(
                    slotKey = "slot_${nextSlotCounter++}",
                    occurrence = occ,
                    isVisible = true,
                    movedFromPrevious = false
                )
            }
        )
    }
    var initialized by remember { mutableStateOf(false) }
    var weekBackgroundTransition by remember { mutableStateOf<CourseBackgroundTransitionEvent?>(null) }
    val latestCourseBackgrounds by rememberUpdatedState(courseBackgrounds)
    val latestSubjectCategories by rememberUpdatedState(subjectCategories)
    val latestIsDark by rememberUpdatedState(isDark)

    // Clear week-switch transition automatically once finished so temporary snapshots release promptly
    LaunchedEffect(weekBackgroundTransition?.eventId) {
        val activeId = weekBackgroundTransition?.eventId ?: return@LaunchedEffect
        delay(
            CourseBackgroundBlurTransitionMath.TOTAL_DURATION_MS +
                CourseBackgroundBlurTransitionMath.MAX_STAGGER_MS +
                200L
        )
        if (weekBackgroundTransition?.eventId == activeId) {
            weekBackgroundTransition = null
        }
    }

    // Explicit save transition from CourseBackgroundConfigSheet always takes priority
    LaunchedEffect(backgroundTransitionEvent?.eventId) {
        if (backgroundTransitionEvent != null) {
            weekBackgroundTransition = null
        }
    }

    // Synchronously reconcile whenever the active week's occurrences change
    val occurrencesSignature = remember(occurrences) {
        occurrences.map {
            "${it.course.id}|${it.course.courseIdentityKey}|${it.day.dayOfWeek}|${it.startMinuteOnDay}|${it.endMinuteOnDay}"
        }
    }
    LaunchedEffect(occurrencesSignature) {
        if (!initialized) {
            initialized = true
            return@LaunchedEffect
        }
        val previousSlots = trackedSlots
        val bgMap = latestCourseBackgrounds
        val subjMap = latestSubjectCategories
        val reconciled = CourseIdentityMatcher.reconcileWeekSlots(
            previousActiveSlots = previousSlots,
            nextOccurrences = occurrences,
            allocateSlotKey = { "slot_${nextSlotCounter++}" },
            canReuseSlotOnOverlap = { prevOcc, nextOcc ->
                val prevBg = CourseBackgroundIdentity.resolve(prevOcc.course, bgMap, subjMap).effectiveConfig
                val nextBg = CourseBackgroundIdentity.resolve(nextOcc.course, bgMap, subjMap).effectiveConfig
                shouldTriggerWeekSwitchBackgroundBlur(prevBg, nextBg)
            }
        )
        val weekEvent = buildWeekSwitchBackgroundTransitionEvent(
            eventId = System.nanoTime(),
            previousSlots = previousSlots,
            reconciledSlots = reconciled,
            courseBackgrounds = bgMap,
            resolveDefaultFill = { target -> state.resolveColorStyleFor(target, latestIsDark).solidFill },
            subjectOverrides = subjMap
        )
        trackedSlots = reconciled
        if (weekEvent != null) {
            weekBackgroundTransition = weekEvent
        }
    }

    // Compute per-day horizontal overlap lanes so long exams or overlapping courses
    // never truncate or squeeze each other while keeping non-overlapping courses full width!
    val overlapLanes = remember(trackedSlots) {
        computeDailyOverlapLanes(trackedSlots.filter { it.isVisible })
    }

    Box(modifier = Modifier.fillMaxSize()) {
        trackedSlots.forEach { slot ->
            key(slot.slotKey) {
                val (laneIndex, laneCount) = overlapLanes[slot.slotKey] ?: (0 to 1)
                val slotInstanceKey = CourseBackgroundIdentity.instanceKey(slot.occurrence.course)
                val activeSlotTransition = when {
                    backgroundTransitionEvent != null && slotInstanceKey in backgroundTransitionEvent.affectedInstanceKeys ->
                        backgroundTransitionEvent
                    weekBackgroundTransition != null && slotInstanceKey in weekBackgroundTransition!!.affectedInstanceKeys ->
                        weekBackgroundTransition
                    else -> null
                }
                val slotSubject = CourseSubjectClassifier.resolveCategory(
                    slot.occurrence.course,
                    subjectCategories,
                    manualSubjectOverrideKeys
                )
                val isSubjectDimmed = selectedSubjectFilter != null && slotSubject != selectedSubjectFilter
                val isSubjectHighlighted = selectedSubjectFilter != null && slotSubject == selectedSubjectFilter
                AnimatedIdentityCourseBlock(
                    slot = slot,
                    visibleColumnIndexByDay = visibleColumnIndexByDay,
                    animateInitialEnter = initialized,
                    timeline = timeline,
                    dayColumnWidth = dayColumnWidth,
                    laneIndex = laneIndex,
                    laneCount = laneCount,
                    palette = state.resolveColorStyleFor(slot.occurrence.course, isDark),
                    customBackground = CourseBackgroundIdentity.resolve(
                        slot.occurrence.course,
                        courseBackgrounds,
                        subjectCategories
                    ),
                    subjectLabel = slotSubject,
                    isSubjectDimmed = isSubjectDimmed,
                    isSubjectHighlighted = isSubjectHighlighted,
                    backgroundTransitionEvent = activeSlotTransition,
                    isPageVisible = isPageVisible,
                    isWideScreen = isWideScreen,
                    showTeacher = showTeacher,
                    onClick = { onCourseClick(slot.occurrence) },
                    onExitFinished = { finishedKey ->
                        trackedSlots = trackedSlots.filterNot { !it.isVisible && it.slotKey == finishedKey }
                    }
                )
            }
        }
    }
}

/**
 * Partitions overlapping timed events within the same day into clean side-by-side lanes
 * `(laneIndex, laneCount)` using greedy interval coloring. Non-overlapping courses get `(0, 1)`.
 */
private fun computeDailyOverlapLanes(
    visibleSlots: List<TrackedWeekCourseSlot>
): Map<String, Pair<Int, Int>> {
    val result = HashMap<String, Pair<Int, Int>>(visibleSlots.size)
    val byDay = visibleSlots.groupBy { it.occurrence.day.dayOfWeek }
    for ((_, daySlots) in byDay) {
        val sorted = daySlots.sortedWith(
            compareBy<TrackedWeekCourseSlot> { it.occurrence.startMinuteOnDay }
                .thenByDescending { it.occurrence.endMinuteOnDay }
        )
        // Group into connected overlapping clusters
        val clusters = mutableListOf<MutableList<TrackedWeekCourseSlot>>()
        var clusterEnd = -1
        for (slot in sorted) {
            val s = slot.occurrence.startMinuteOnDay
            val e = slot.occurrence.endMinuteOnDay
            if (clusters.isEmpty() || s >= clusterEnd) {
                clusters.add(mutableListOf(slot))
                clusterEnd = e
            } else {
                clusters.last().add(slot)
                if (e > clusterEnd) clusterEnd = e
            }
        }
        for (cluster in clusters) {
            if (cluster.size == 1) {
                result[cluster.first().slotKey] = 0 to 1
                continue
            }
            val laneEnds = mutableListOf<Int>()
            val assigned = mutableListOf<Pair<String, Int>>()
            for (slot in cluster) {
                val s = slot.occurrence.startMinuteOnDay
                val e = slot.occurrence.endMinuteOnDay
                val freeLane = laneEnds.indexOfFirst { it <= s }
                val lane = if (freeLane >= 0) {
                    laneEnds[freeLane] = e
                    freeLane
                } else {
                    laneEnds.add(e)
                    laneEnds.lastIndex
                }
                assigned.add(slot.slotKey to lane)
            }
            val totalLanes = laneEnds.size.coerceAtLeast(1)
            assigned.forEach { (key, lane) -> result[key] = lane to totalLanes }
        }
    }
    return result
}

/**
 * Single course block with unified sink/float-up + Gaussian blur continuous transition:
 * - Exiting course (`isVisible -> false`): sinks downward (+14dp) while blur ramps 0dp -> 7dp and alpha -> 0.
 * - Entering course (`isVisible -> true`, new): floats upward (+14dp -> 0dp) while blur clears 7dp -> 0dp and alpha -> 1.
 * - Moved same-identity course: smoothly animates `(x, y, height)` continuously with FastOutSlowInEasing.
 * - Unchanged course: zero animation, zero blur, zero layout churn.
 */
@Composable
private fun AnimatedIdentityCourseBlock(
    slot: TrackedWeekCourseSlot,
    visibleColumnIndexByDay: Map<Int, Int>,
    animateInitialEnter: Boolean,
    timeline: ScheduleTimelineLayout,
    dayColumnWidth: Dp,
    laneIndex: Int,
    laneCount: Int,
    palette: CourseColorStyle,
    customBackground: ResolvedCourseBackground,
    subjectLabel: String = "",
    isSubjectDimmed: Boolean = false,
    isSubjectHighlighted: Boolean = false,
    backgroundTransitionEvent: CourseBackgroundTransitionEvent?,
    isPageVisible: Boolean,
    isWideScreen: Boolean,
    showTeacher: Boolean,
    onClick: () -> Unit,
    onExitFinished: (String) -> Unit
) {
    val density = LocalDensity.current
    val occ = slot.occurrence
    val safeLaneCount = laneCount.coerceAtLeast(1)
    val laneWidthDp = dayColumnWidth / safeLaneCount.toFloat()
    var lastColIndex by remember {
        mutableIntStateOf(visibleColumnIndexByDay[occ.day.dayOfWeek] ?: (occ.day.dayOfWeek - 1))
    }
    visibleColumnIndexByDay[occ.day.dayOfWeek]?.let { resolvedCol ->
        lastColIndex = resolvedCol
    }
    val targetXDp = dayColumnWidth * lastColIndex + laneWidthDp * laneIndex
    val targetTopDp = timeline.yForMinute(occ.startMinuteOnDay) + 1.dp
    val targetHeightDp = (timeline.yForMinute(occ.endMinuteOnDay) - timeline.yForMinute(occ.startMinuteOnDay) - 2.dp)
        .coerceAtLeast(24.dp)

    val animatedXDp by animateDpAsState(
        targetValue = targetXDp,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "CourseX"
    )
    val animatedWidthDp by animateDpAsState(
        targetValue = laneWidthDp,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "CourseW"
    )
    val animatedTopDp by animateDpAsState(
        targetValue = targetTopDp,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "CourseY"
    )
    val animatedHeightDp by animateDpAsState(
        targetValue = targetHeightDp,
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "CourseH"
    )

    val presence = remember {
        Animatable(if (slot.isVisible && !animateInitialEnter) 1f else 0f)
    }

    LaunchedEffect(slot.isVisible) {
        if (slot.isVisible) {
            if (presence.value < 0.999f) {
                presence.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(320, easing = FastOutSlowInEasing)
                )
            }
        } else {
            presence.animateTo(
                targetValue = 0f,
                animationSpec = tween(260, easing = FastOutSlowInEasing)
            )
            onExitFinished(slot.slotKey)
        }
    }

    val filterAlpha by animateFloatAsState(
        targetValue = if (isSubjectDimmed) 0.24f else 1f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "subjectFilterDimAlpha"
    )
    val p = presence.value.coerceIn(0f, 1f)
    // Coupled sink-and-float + Gaussian blur driven by ONE unified progress `p`
    val verticalSinkPx = with(density) { ((1f - p) * 14f).dp.toPx() }
    val blurDp = (1f - p) * 7f

    SolidCourseBlock(
        course = occ.course,
        palette = palette,
        customBackground = customBackground,
        subjectLabel = subjectLabel,
        isSubjectHighlighted = isSubjectHighlighted,
        backgroundTransitionEvent = backgroundTransitionEvent,
        isPageVisible = isPageVisible,
        spanLabel = occ.spanPositionLabel,
        height = animatedHeightDp,
        isWideScreen = isWideScreen,
        showTeacher = showTeacher,
        onClick = { if (slot.isVisible) onClick() },
        modifier = Modifier
            .width(animatedWidthDp)
            .offset(x = animatedXDp, y = animatedTopDp)
            .padding(horizontal = 1.dp)
            .zIndex(if (isSubjectHighlighted) 2f else if (slot.isVisible) 1f else 0f)
            .graphicsLayer {
                alpha = p * filterAlpha
                val s = lerp(0.94f, 1f, p)
                scaleX = s
                scaleY = s
                translationY = verticalSinkPx
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurDp > 0.25f) {
                    val blurPx = with(density) { blurDp.dp.toPx() }
                    renderEffect = BlurEffect(blurPx, blurPx, TileMode.Decal)
                } else {
                    renderEffect = null
                }
            }
    )
}

@Composable
private fun CompactDayHeaderCell(
    day: CalendarDayInfo,
    isSelected: Boolean,
    width: Dp,
    compact: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = if (compact) day.weekdaySingle else day.weekdayShort,
            fontSize = 10.5.sp,
            fontWeight = if (day.isToday || isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = when {
                day.isToday -> MiuixTheme.colorScheme.primary
                isSelected -> MiuixTheme.colorScheme.onSurface
                else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    when {
                        day.isToday -> MiuixTheme.colorScheme.primary
                        isSelected -> MiuixTheme.colorScheme.tertiaryContainer
                        else -> Color.Transparent
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = day.dayOfMonth.toString(),
                fontSize = 11.5.sp,
                fontWeight = if (day.isToday || isSelected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    day.isToday -> MiuixTheme.colorScheme.onPrimary
                    isSelected -> MiuixTheme.colorScheme.onTertiaryContainer
                    else -> MiuixTheme.colorScheme.onSurface
                },
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SectionAxisCell(
    band: SectionLayoutBand,
    width: Dp
) {
    Column(
        modifier = Modifier
            .width(width)
            .height(band.heightDp)
            .offset(y = band.topDp)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = band.slot.section.toString(),
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Text(
            text = band.slot.formattedStart,
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = band.slot.formattedEnd,
            fontSize = 8.5.sp,
            lineHeight = 10.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun AllDayEventPill(
    occurrence: DayCourseOccurrence,
    palette: CourseColorStyle,
    customBackground: ResolvedCourseBackground? = null,
    backgroundTransitionEvent: CourseBackgroundTransitionEvent? = null,
    isPageVisible: Boolean = true,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val course = occurrence.course
    val instanceKey = remember(course) { CourseBackgroundIdentity.instanceKey(course) }
    val eff = customBackground?.effectiveConfig
    val solidArgb = if (eff?.mode == CourseBackgroundMode.SOLID) {
        CourseBackgroundMath.parseHexToArgb(eff.colorHex)
    } else {
        null
    }
    val imgConfig = eff?.takeIf { it.mode == CourseBackgroundMode.IMAGE }
    val imgCacheKey = CourseBackgroundImageStore.cacheKeyFor(imgConfig)
    val gifFile = if (eff?.mode == CourseBackgroundMode.GIF) eff.imageFileName else null
    var cachedImg by remember(imgCacheKey) { mutableStateOf(CourseBackgroundImageStore.getCachedForConfig(imgConfig)) }
    var cachedGif by remember(gifFile) { mutableStateOf(CourseBackgroundGifEngine.getCached(gifFile)) }
    LaunchedEffect(imgCacheKey) {
        if (imgConfig != null && cachedImg == null) {
            cachedImg = CourseBackgroundImageStore.loadImageBitmapForConfig(context, imgConfig)
        }
    }
    LaunchedEffect(gifFile) {
        if (!gifFile.isNullOrBlank() && cachedGif == null) {
            cachedGif = CourseBackgroundGifEngine.loadGifAsset(context, gifFile)
        }
    }
    val hasMediaBackdrop = (eff?.mode == CourseBackgroundMode.IMAGE && cachedImg != null) ||
        (eff?.mode == CourseBackgroundMode.GIF && cachedGif?.firstFrame != null)
    val adaptive = when {
        hasMediaBackdrop ->
            CourseBackgroundMath.adaptiveTextStyleForImage(
                eff.imageLuminance,
                eff.imageHighVariance
            )
        solidArgb != null -> CourseBackgroundMath.adaptiveTextStyleForSolid(solidArgb)
        else -> null
    }
    val fillColor = solidArgb?.let { Color(it) } ?: palette.solidFill

    val prefix = when (course.eventType) {
        ScheduleEventType.EXAM -> "[考]"
        ScheduleEventType.OTHER -> "[${course.displayTypeName.take(1)}]"
        ScheduleEventType.COURSE -> ""
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.CenterStart
    ) {
        CourseBlockBlurTransitionSurface(
            instanceKey = instanceKey,
            transitionEvent = backgroundTransitionEvent,
            isPageVisible = isPageVisible,
            modifier = Modifier.matchParentSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(fillColor)
            )
            if (eff?.mode == CourseBackgroundMode.IMAGE && cachedImg != null && adaptive != null) {
                CourseBlockImageBackdrop(
                    imageBitmap = cachedImg!!,
                    adaptiveStyle = adaptive,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (eff?.mode == CourseBackgroundMode.GIF && cachedGif != null && adaptive != null) {
                CourseBlockGifBackdrop(
                    slotKey = "allday_${instanceKey}_${occurrence.day.isoDate}",
                    gifAsset = cachedGif!!,
                    adaptiveStyle = adaptive,
                    isPageVisible = isPageVisible,
                    cropParams = eff.cropParams,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            text = if (prefix.isNotEmpty()) "$prefix${course.title}" else course.title,
            style = TextStyle(
                fontSize = 9.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = adaptive?.titleColor ?: palette.solidTitle,
                shadow = if (hasMediaBackdrop && adaptive != null) {
                    Shadow(adaptive.shadowColor, Offset(0f, 1f), 2.5f)
                } else {
                    null
                }
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 3.dp)
        )
    }
}

@Composable
private fun SolidCourseBlock(
    course: CourseItem,
    palette: CourseColorStyle,
    customBackground: ResolvedCourseBackground? = null,
    subjectLabel: String = "",
    isSubjectHighlighted: Boolean = false,
    backgroundTransitionEvent: CourseBackgroundTransitionEvent? = null,
    isPageVisible: Boolean = true,
    spanLabel: String?,
    height: Dp,
    isWideScreen: Boolean,
    showTeacher: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val instanceKey = remember(course) { CourseBackgroundIdentity.instanceKey(course) }
    val effBg = customBackground?.effectiveConfig
    val customSolidArgb = if (effBg?.mode == CourseBackgroundMode.SOLID) {
        CourseBackgroundMath.parseHexToArgb(effBg.colorHex)
    } else {
        null
    }
    val customImageConfig = effBg?.takeIf { it.mode == CourseBackgroundMode.IMAGE }
    val customImageCacheKey = CourseBackgroundImageStore.cacheKeyFor(customImageConfig)
    val customGifFile = if (effBg?.mode == CourseBackgroundMode.GIF) effBg.imageFileName else null
    var customImageBitmap by remember(customImageCacheKey) {
        mutableStateOf(CourseBackgroundImageStore.getCachedForConfig(customImageConfig))
    }
    var customGifAsset by remember(customGifFile) {
        mutableStateOf(CourseBackgroundGifEngine.getCached(customGifFile))
    }
    LaunchedEffect(customImageCacheKey) {
        if (customImageConfig != null && customImageBitmap == null) {
            customImageBitmap = CourseBackgroundImageStore.loadImageBitmapForConfig(context, customImageConfig)
        }
    }
    LaunchedEffect(customGifFile) {
        if (!customGifFile.isNullOrBlank() && customGifAsset == null) {
            customGifAsset = CourseBackgroundGifEngine.loadGifAsset(context, customGifFile)
        }
    }

    val usingCustomImage = effBg?.mode == CourseBackgroundMode.IMAGE && customImageBitmap != null
    val usingCustomGif = effBg?.mode == CourseBackgroundMode.GIF && customGifAsset?.firstFrame != null
    val usingMediaBackdrop = usingCustomImage || usingCustomGif
    val adaptiveStyle = when {
        usingMediaBackdrop -> CourseBackgroundMath.adaptiveTextStyleForImage(
            meanLuminance = effBg.imageLuminance,
            isHighVariance = effBg.imageHighVariance
        )
        customSolidArgb != null -> CourseBackgroundMath.adaptiveTextStyleForSolid(customSolidArgb)
        else -> null
    }
    val blockFillColor = when {
        customSolidArgb != null -> Color(customSolidArgb)
        else -> palette.solidFill
    }
    val titleColor = adaptiveStyle?.titleColor ?: palette.solidTitle
    val subtitleColor = adaptiveStyle?.subtitleColor ?: palette.solidSubtitle
    val teacherColor = adaptiveStyle?.teacherColor ?: palette.solidSubtitle.copy(alpha = 0.85f)
    val badgeBgColor = adaptiveStyle?.badgeBgColor ?: Color.White.copy(alpha = if (course.eventType == ScheduleEventType.EXAM) 0.28f else 0.20f)
    val examBarColor = adaptiveStyle?.examBarColor ?: Color.White.copy(alpha = 0.85f)
    val textShadow = if (usingMediaBackdrop && adaptiveStyle != null) {
        Shadow(
            color = adaptiveStyle.shadowColor,
            offset = Offset(0f, 1f),
            blurRadius = 3f
        )
    } else {
        null
    }

    val isExam = course.eventType == ScheduleEventType.EXAM
    val isOtherType = course.eventType == ScheduleEventType.OTHER
    val showSubjectBadge = !isExam && !isOtherType && subjectLabel.isNotBlank() && subjectLabel != "其他" && height >= 58.dp
    val showTypeBadge = isExam || isOtherType || showSubjectBadge
    val badgeText = when {
        isExam -> if (isWideScreen) "考务" else "考"
        isOtherType -> course.displayTypeName.take(if (isWideScreen) 2 else 1)
        showSubjectBadge -> CourseSubjectClassifier.shortBadgeLabel(subjectLabel, wide = isWideScreen)
        else -> ""
    }

    val hasLocation = course.location.isNotBlank()
    val isLongLocation = course.location.length >= 8
    val showLocation = hasLocation && height >= 28.dp
    val showTeacherLine = showTeacher && height >= 112.dp && course.teacher.isNotBlank()

    val titleFontSize = when {
        isWideScreen -> 11.sp
        height < 46.dp -> 9.sp
        isLongLocation && height < 96.dp -> 9.5.sp
        else -> 10.sp
    }
    val titleLineHeight = when {
        isWideScreen -> 13.sp
        height < 46.dp -> 10.5.sp
        isLongLocation && height < 96.dp -> 11.2.sp
        else -> 12.sp
    }
    val titleMaxLines = when {
        height < 46.dp -> 1
        height < 76.dp -> if (showLocation && isLongLocation) 2 else if (showTypeBadge) 1 else 2
        height < 110.dp -> if (showLocation && isLongLocation) 2 else 3
        else -> 3
    }

    val locationFontSize = when {
        isWideScreen -> 9.5.sp
        course.location.length >= 12 -> 7.8.sp
        course.location.length >= 7 -> 8.2.sp
        else -> 8.8.sp
    }
    val locationLineHeight = when {
        isWideScreen -> 11.2.sp
        course.location.length >= 12 -> 9.4.sp
        else -> 10.2.sp
    }

    val verticalPadDp = if (height < 52.dp) 2.dp else 2.5.dp
    val badgeHeightDp = if (showTypeBadge) 12.5f else 0f
    val estTitleLines = ((course.title.length + 3) / 4).coerceIn(1, titleMaxLines)
    val estTitleHeightDp = estTitleLines * titleLineHeight.value
    val teacherHeightDp = if (showTeacherLine) 12f else 0f
    val remainingForLocationDp = (height.value - verticalPadDp.value * 2f - badgeHeightDp - estTitleHeightDp - teacherHeightDp - 4f)
        .coerceAtLeast(locationLineHeight.value)
    val locationMaxLines = (remainingForLocationDp / locationLineHeight.value)
        .toInt()
        .coerceIn(if (height >= 44.dp) 2 else 1, 6)

    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(4.dp))
            .then(
                if (isSubjectHighlighted) {
                    Modifier.border(1.2.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onClick)
    ) {
        // Lightweight 3-phase 20px Gaussian blur crossfade surface (zero overhead when idle)
        CourseBlockBlurTransitionSurface(
            instanceKey = instanceKey,
            transitionEvent = backgroundTransitionEvent,
            isPageVisible = isPageVisible,
            modifier = Modifier.matchParentSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(blockFillColor)
            )
            if (usingCustomImage && customImageBitmap != null && adaptiveStyle != null) {
                CourseBlockImageBackdrop(
                    imageBitmap = customImageBitmap!!,
                    adaptiveStyle = adaptiveStyle,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (usingCustomGif && customGifAsset != null && adaptiveStyle != null) {
                CourseBlockGifBackdrop(
                    slotKey = "grid_${instanceKey}_${course.dayOfWeek}_${course.startMinute}",
                    gifAsset = customGifAsset!!,
                    adaptiveStyle = adaptiveStyle,
                    isPageVisible = isPageVisible,
                    cropParams = effBg.cropParams,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Row(modifier = Modifier.fillMaxSize()) {
            if (isExam) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(examBarColor)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(
                        horizontal = if (isWideScreen) 4.5.dp else 2.5.dp,
                        vertical = verticalPadDp
                    ),
                verticalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                if (showTypeBadge || !spanLabel.isNullOrBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showTypeBadge) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(badgeBgColor)
                                    .padding(horizontal = 3.dp, vertical = 0.5.dp)
                            ) {
                                Text(
                                    text = badgeText,
                                    style = TextStyle(
                                        fontSize = 8.sp,
                                        lineHeight = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = titleColor,
                                        shadow = textShadow
                                    ),
                                    maxLines = 1
                                )
                            }
                        }
                        if (!spanLabel.isNullOrBlank() && isWideScreen) {
                            Text(
                                text = spanLabel,
                                style = TextStyle(
                                    fontSize = 8.sp,
                                    lineHeight = 9.5.sp,
                                    color = subtitleColor,
                                    shadow = textShadow
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Text(
                    text = course.title,
                    style = TextStyle(
                        fontSize = titleFontSize,
                        lineHeight = titleLineHeight,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        shadow = textShadow
                    ),
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis
                )

                if (showLocation) {
                    Text(
                        text = course.location,
                        style = TextStyle(
                            fontSize = locationFontSize,
                            lineHeight = locationLineHeight,
                            color = subtitleColor,
                            shadow = textShadow
                        ),
                        softWrap = true,
                        maxLines = locationMaxLines,
                        overflow = TextOverflow.Clip
                    )
                }

                if (showTeacherLine) {
                    Text(
                        text = course.teacher,
                        style = TextStyle(
                            fontSize = if (isWideScreen) 9.sp else 8.sp,
                            lineHeight = 10.sp,
                            color = teacherColor,
                            shadow = textShadow
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.weekSwipeGesture(
    onSwipePrev: () -> Unit,
    onSwipeNext: () -> Unit
): Modifier {
    var totalDrag by remember { mutableFloatStateOf(0f) }
    return this.pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { totalDrag = 0f },
            onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
            onDragEnd = {
                when {
                    totalDrag > 90f -> onSwipePrev()
                    totalDrag < -90f -> onSwipeNext()
                }
                totalDrag = 0f
            },
            onDragCancel = { totalDrag = 0f }
        )
    }
}

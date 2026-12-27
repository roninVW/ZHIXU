package com.zhixu.app.feature.schedule.view

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.zhixu.app.feature.schedule.components.CourseBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.CourseBlockBlurTransitionSurface
import com.zhixu.app.feature.schedule.components.ScheduleSubjectFilterBar
import com.zhixu.app.feature.schedule.easteregg.PlushEasterEggButton
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggCharacter
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggGenerator
import com.zhixu.app.feature.schedule.easteregg.ScheduleEasterEggPrefs
import com.zhixu.app.feature.schedule.model.CourseColorStyle
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * Traditional day-focused schedule view sharing the exact same ScheduleUiState and
 * live ScheduleTimeConfigState as WeeklyCalendarView.
 */
@Composable
fun TraditionalScheduleView(
    state: ScheduleUiState,
    listState: LazyListState,
    topBarInset: Dp,
    dockBottomPadding: Dp,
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
    onAddCourseForDay: (dayOfWeek: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalAppState.current.isDarkTheme
    val timeConfig = state.timeConfig
    val weekDays = state.weekDays
    val weekNumber = state.currentWeekNumber
    val occurrencesByDay = weekDays.map { day -> state.occurrencesForDay(day, weekNumber) }
    val visibleDayNumbers = remember(
        hideEmptyWeekend,
        occurrencesByDay.getOrNull(5)?.isNotEmpty() == true,
        occurrencesByDay.getOrNull(6)?.isNotEmpty() == true
    ) {
        ScheduleWidgetProvider.resolveVisibleDaysOfWeek(
            hideEmptyWeekend = hideEmptyWeekend,
            saturdayHasCourses = occurrencesByDay.getOrNull(5)?.isNotEmpty() == true,
            sundayHasCourses = occurrencesByDay.getOrNull(6)?.isNotEmpty() == true
        )
    }
    val visibleDays = remember(weekDays, visibleDayNumbers) {
        visibleDayNumbers.mapNotNull { dow -> weekDays.getOrNull(dow - 1) }
    }
    val selectedDay = ScheduleWidgetProvider.resolveEffectiveSelectedDay(
        requestedDay = state.selectedDayOfWeek,
        visibleDays = visibleDayNumbers
    )
    val selectedDayInfo = weekDays[(selectedDay - 1).coerceIn(0, 6)]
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
    val unfilteredDayOccurrences = occurrencesByDay[(selectedDay - 1).coerceIn(0, 6)]
    val dayOccurrences = remember(unfilteredDayOccurrences, effectiveSubjectFilter, subjectCategories, manualSubjectOverrideKeys) {
        if (effectiveSubjectFilter == null) {
            unfilteredDayOccurrences
        } else {
            unfilteredDayOccurrences.filter { occ ->
                CourseSubjectClassifier.resolveCategory(
                    occ.course,
                    subjectCategories,
                    manualSubjectOverrideKeys
                ) == effectiveSubjectFilter
            }
        }
    }
    val allDayOccurrences = dayOccurrences.filter { it.renderAsAllDay }
    val timedOccurrences = dayOccurrences.filterNot { it.renderAsAllDay }
    val sectionsSnapshot = timeConfig.sections.toList()
    val emptyDayEasterEgg = remember(
        selectedDayInfo.isoDate,
        dayOccurrences.isEmpty(),
        sectionsSnapshot,
        timeConfig.afternoonBoundaryMinute,
        timeConfig.eveningBoundaryMinute,
        easterEggPrefs
    ) {
        if (!easterEggPrefs.enabled || dayOccurrences.isNotEmpty()) {
            null
        } else {
            ScheduleEasterEggGenerator.generateForDay(
                day = selectedDayInfo,
                sections = sectionsSnapshot,
                periodForMinute = { min -> timeConfig.periodForMinute(min).ordinal },
                dayTimedOccurrences = emptyList(),
                enabled = true,
                seed = easterEggPrefs.seed
            ).firstOrNull()
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = topBarInset,
            bottom = dockBottomPadding
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "traditional_large_title_spacer") {
            Spacer(modifier = Modifier.height(CollapsingTitleDefaults.LargeTitleSlotHeight))
        }
        // Day selector synchronized with WeeklyCalendarView
        item(key = "traditional_day_tabs") {
            val selectedTabIdx = visibleDays.indexOfFirst { it.dayOfWeek == selectedDay }.coerceAtLeast(0)
            TabRowWithContour(
                tabs = visibleDays.map { "${it.weekdayShort} ${it.dayOfMonth}" },
                selectedTabIndex = selectedTabIdx,
                onTabSelected = { idx ->
                    visibleDays.getOrNull(idx)?.let { state.selectDay(it.dayOfWeek) }
                },
                minWidth = 68.dp
            )
        }

        if (weekSubjectSummary.size >= 2) {
            item(key = "traditional_subject_filter") {
                ScheduleSubjectFilterBar(
                    subjects = weekSubjectSummary,
                    totalCount = allWeekVisibleCourses.size,
                    selectedSubject = effectiveSubjectFilter,
                    onSelectSubject = onSelectSubjectFilter,
                    isDark = isDark,
                    contentPadding = PaddingValues(horizontal = 2.dp)
                )
            }
        }

        item(key = "traditional_day_header") {
            val headerText = if (effectiveSubjectFilter != null) {
                "${selectedDayInfo.month}月${selectedDayInfo.dayOfMonth}日 ${selectedDayInfo.weekdayShort} · 「$effectiveSubjectFilter」${dayOccurrences.size} 项"
            } else {
                "${selectedDayInfo.month}月${selectedDayInfo.dayOfMonth}日 ${selectedDayInfo.weekdayShort} · 共 ${dayOccurrences.size} 项安排"
            }
            SmallTitle(
                text = headerText,
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            )
        }

        if (dayOccurrences.isEmpty()) {
            item(key = "traditional_empty") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (effectiveSubjectFilter != null && unfilteredDayOccurrences.isNotEmpty()) {
                            Text(
                                text = "${selectedDayInfo.weekdayShort}暂无「$effectiveSubjectFilter」课程",
                                style = MiuixTheme.textStyles.headline2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            TextButton(
                                text = "查看全部科目（${unfilteredDayOccurrences.size}）",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = { onSelectSubjectFilter(null) }
                            )
                        } else {
                            if (emptyDayEasterEgg != null) {
                                PlushEasterEggButton(
                                    placement = emptyDayEasterEgg,
                                    isDark = isDark,
                                    onPlaySound = onPlayEasterEggSound,
                                    modifier = Modifier.size(92.dp)
                                )
                            }
                            Text(
                                text = "${selectedDayInfo.weekdayShort}暂无安排",
                                style = MiuixTheme.textStyles.headline2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            TextButton(
                                text = "添加${selectedDayInfo.weekdayShort}课程",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = { onAddCourseForDay(selectedDay) }
                            )
                        }
                    }
                }
            }
        } else {
            if (allDayOccurrences.isNotEmpty()) {
                item(key = "traditional_allday_title") {
                    SmallTitle(
                        text = "全天事件 (${allDayOccurrences.size})",
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                items(
                    items = allDayOccurrences,
                    key = { "allday_${it.course.id}_${it.day.isoDate}" }
                ) { occurrence ->
                    TraditionalScheduleItemCard(
                        occurrence = occurrence,
                        palette = state.resolveColorStyleFor(occurrence.course, isDark),
                        customBackground = CourseBackgroundIdentity.resolve(
                            occurrence.course,
                            courseBackgrounds,
                            subjectCategories
                        ),
                        subjectCategory = CourseSubjectClassifier.resolveCategory(
                            occurrence.course,
                            subjectCategories,
                            manualSubjectOverrideKeys
                        ),
                        backgroundTransitionEvent = backgroundTransitionEvent,
                        isPageVisible = isPageVisible,
                        timeConfig = timeConfig,
                        onClick = { onCourseClick(occurrence.course) }
                    )
                }
            }

            if (timedOccurrences.isNotEmpty()) {
                if (allDayOccurrences.isNotEmpty()) {
                    item(key = "traditional_timed_title") {
                        SmallTitle(
                            text = "时段课程与安排 (${timedOccurrences.size})",
                            insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                items(
                    items = timedOccurrences,
                    key = { "timed_${it.course.id}_${it.day.isoDate}" }
                ) { occurrence ->
                    TraditionalScheduleItemCard(
                        occurrence = occurrence,
                        palette = state.resolveColorStyleFor(occurrence.course, isDark),
                        customBackground = CourseBackgroundIdentity.resolve(
                            occurrence.course,
                            courseBackgrounds,
                            subjectCategories
                        ),
                        subjectCategory = CourseSubjectClassifier.resolveCategory(
                            occurrence.course,
                            subjectCategories,
                            manualSubjectOverrideKeys
                        ),
                        backgroundTransitionEvent = backgroundTransitionEvent,
                        isPageVisible = isPageVisible,
                        timeConfig = timeConfig,
                        onClick = { onCourseClick(occurrence.course) }
                    )
                }
            }

            item(key = "traditional_quick_add") {
                TextButton(
                    text = "+ 添加${selectedDayInfo.weekdayShort}课程",
                    onClick = { onAddCourseForDay(selectedDay) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun TraditionalScheduleItemCard(
    occurrence: DayCourseOccurrence,
    palette: CourseColorStyle,
    customBackground: ResolvedCourseBackground? = null,
    subjectCategory: String = "",
    backgroundTransitionEvent: CourseBackgroundTransitionEvent? = null,
    isPageVisible: Boolean = true,
    timeConfig: ScheduleTimeConfigState,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val course = occurrence.course
    val instanceKey = remember(course) { CourseBackgroundIdentity.instanceKey(course) }
    val effBg = customBackground?.effectiveConfig
    val customSolidColor = if (effBg?.mode == CourseBackgroundMode.SOLID) {
        CourseBackgroundMath.parseHexToArgb(effBg.colorHex)?.let { Color(it) }
    } else {
        null
    }
    val customImgConfig = effBg?.takeIf { it.mode == CourseBackgroundMode.IMAGE }
    val customImgCacheKey = CourseBackgroundImageStore.cacheKeyFor(customImgConfig)
    val customGifFile = if (effBg?.mode == CourseBackgroundMode.GIF) effBg.imageFileName else null
    var customImgBitmap by remember(customImgCacheKey) {
        mutableStateOf(CourseBackgroundImageStore.getCachedForConfig(customImgConfig))
    }
    var customGifAsset by remember(customGifFile) {
        mutableStateOf(CourseBackgroundGifEngine.getCached(customGifFile))
    }
    LaunchedEffect(customImgCacheKey) {
        if (customImgConfig != null && customImgBitmap == null) {
            customImgBitmap = CourseBackgroundImageStore.loadImageBitmapForConfig(context, customImgConfig)
        }
    }
    LaunchedEffect(customGifFile) {
        if (!customGifFile.isNullOrBlank() && customGifAsset == null) {
            customGifAsset = CourseBackgroundGifEngine.loadGifAsset(context, customGifFile)
        }
    }
    val accentColor = customSolidColor ?: palette.accent
    val timeSummary = if (occurrence.renderAsAllDay) {
        buildString {
            append(course.formattedDateTimeSummary(timeConfig))
            if (!occurrence.spanPositionLabel.isNullOrBlank()) {
                append(" · ")
                append(occurrence.spanPositionLabel)
            }
        }
    } else {
        val secLabel = course.sectionLabel(timeConfig)
        val base = course.formattedDateTimeSummary(timeConfig)
        if (secLabel.isNotBlank() && secLabel != "全天") "$base ($secLabel)" else base
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (effBg?.mode == CourseBackgroundMode.IMAGE && customImgBitmap != null) {
                CourseBlockBlurTransitionSurface(
                    instanceKey = instanceKey,
                    transitionEvent = backgroundTransitionEvent,
                    isPageVisible = isPageVisible,
                    modifier = Modifier
                        .width(42.dp)
                        .height(58.dp)
                        .clip(RoundedCornerShape(8.dp))
                ) {
                    Image(
                        bitmap = customImgBitmap!!,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else if (effBg?.mode == CourseBackgroundMode.GIF && customGifAsset?.firstFrame != null) {
                val gifAdaptive = remember(effBg.imageLuminance, effBg.imageHighVariance) {
                    CourseBackgroundMath.adaptiveTextStyleForImage(effBg.imageLuminance, effBg.imageHighVariance)
                }
                CourseBlockBlurTransitionSurface(
                    instanceKey = instanceKey,
                    transitionEvent = backgroundTransitionEvent,
                    isPageVisible = isPageVisible,
                    modifier = Modifier
                        .width(42.dp)
                        .height(58.dp)
                        .clip(RoundedCornerShape(8.dp))
                ) {
                    CourseBlockGifBackdrop(
                        slotKey = "trad_${instanceKey}_${occurrence.day.isoDate}",
                        gifAsset = customGifAsset!!,
                        adaptiveStyle = gifAdaptive,
                        isPageVisible = isPageVisible,
                        cropParams = effBg.cropParams,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                CourseBlockBlurTransitionSurface(
                    instanceKey = instanceKey,
                    transitionEvent = backgroundTransitionEvent,
                    isPageVisible = isPageVisible,
                    modifier = Modifier
                        .width(4.dp)
                        .height(58.dp)
                        .clip(RoundedCornerShape(2.dp))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(customSolidColor ?: palette.solidFill)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = course.title,
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    val effectiveSubject = subjectCategory.ifBlank { CourseSubjectClassifier.resolveCategory(course) }
                    val subjectAccent = CourseSubjectClassifier.accentColorFor(
                        effectiveSubject,
                        isDark = LocalAppState.current.isDarkTheme
                    )
                    val showSeparateType = course.displayTypeName != "课程" && course.displayTypeName != "课务类"
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (effectiveSubject.isNotBlank()) {
                            MiuixTagBadge(text = effectiveSubject, accent = subjectAccent)
                        }
                        if (showSeparateType || effectiveSubject.isBlank()) {
                            MiuixTagBadge(
                                text = course.displayTypeName,
                                accent = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AccessTime,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = timeSummary,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .padding(top = 1.dp)
                                .size(14.dp)
                        )
                        Text(
                            text = course.location.ifBlank { "未填写地点" },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    if (course.teacher.isNotBlank()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = course.teacher,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.liquidglass.app.feature.schedule.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.liquidglass.app.core.LocalAppState
import com.liquidglass.app.feature.schedule.model.CourseItem
import com.liquidglass.app.feature.schedule.model.CoursePalette
import com.liquidglass.app.feature.schedule.model.CourseSource
import com.liquidglass.app.feature.schedule.model.ScheduleEventType
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfig
import com.liquidglass.app.feature.schedule.model.ScheduleTimeConfigState
import com.liquidglass.app.feature.schedule.model.WeekdayShortNames
import com.liquidglass.app.ui.components.MiuixHalfSheet
import com.liquidglass.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Shared Course Detail Half-Sheet built on [MiuixHalfSheet] so the entire panel stays rendered
 * and flies cleanly off the bottom edge on dismiss without premature disappearance or clipping.
 */
@Composable
fun CourseDetailSheet(
    course: CourseItem?,
    timeConfig: ScheduleTimeConfigState,
    resolvedColorHex: String? = null,
    isCustomColor: Boolean = false,
    onSelectColorForTitle: ((title: String, hex: String) -> Unit)? = null,
    onResetColorForTitle: ((title: String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onEdit: (CourseItem) -> Unit,
    onDelete: (CourseItem) -> Unit
) {
    val isDark = LocalAppState.current.isDarkTheme

    // Retain last displayed course while the exit animation slides the full panel off-screen
    var retainedCourse by remember { mutableStateOf(course) }
    if (course != null) {
        retainedCourse = course
    }
    val displayCourse = course ?: retainedCourse

    MiuixHalfSheet(
        show = course != null,
        title = displayCourse?.title.orEmpty(),
        onDismissRequest = onDismiss
    ) { _ ->
        if (displayCourse != null) {
            val palette = CoursePalette.styleForCourse(displayCourse, isDark, resolvedColorHex)
            val timeRange = displayCourse.formattedTimeRange(timeConfig)
            val duration = displayCourse.durationMinutes(timeConfig)
            val sectionText = displayCourse.sectionLabel(timeConfig)
            val dayLabel = WeekdayShortNames[(displayCourse.dayOfWeek - 1).coerceIn(0, 6)]

            val dateDisplayText = when {
                !displayCourse.startDate.isNullOrBlank() && displayCourse.isMultiDay ->
                    "${displayCourse.startDate} 至 ${displayCourse.endDate}"
                !displayCourse.startDate.isNullOrBlank() ->
                    "${displayCourse.startDate} ($dayLabel)"
                else -> "第 ${displayCourse.startWeek} - ${displayCourse.endWeek} 周 · $dayLabel"
            }

            val timeDisplayText = when {
                displayCourse.isAllDay && displayCourse.isMultiDay -> "全天事件（跨天）"
                displayCourse.isAllDay -> "全天事件"
                displayCourse.isMultiDay -> {
                    val sText = displayCourse.startTimeRaw?.takeIf { it.isNotBlank() }
                        ?: ScheduleTimeConfig.formatMinute(displayCourse.startMinute)
                    val eText = displayCourse.endTimeRaw?.takeIf { it.isNotBlank() }
                        ?: ScheduleTimeConfig.formatMinute(displayCourse.endMinute)
                    "${displayCourse.startDate} $sText 至 ${displayCourse.endDate} $eText"
                }
                else -> "$timeRange ($duration 分钟)"
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MiuixTagBadge(text = displayCourse.displayTypeName, accent = palette.accent)
                    if (displayCourse.isAllDay) {
                        MiuixTagBadge(
                            text = "全天事件",
                            accent = MiuixTheme.colorScheme.primary
                        )
                    } else if (displayCourse.isMultiDay) {
                        MiuixTagBadge(
                            text = "跨天安排",
                            accent = MiuixTheme.colorScheme.primary
                        )
                    } else {
                        MiuixTagBadge(
                            text = "$dayLabel · $sectionText",
                            accent = MiuixTheme.colorScheme.primary
                        )
                    }
                    if (displayCourse.source == CourseSource.SYNCED) {
                        MiuixTagBadge(
                            text = "门户同步",
                            accent = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    } else if (displayCourse.usesCustomTime) {
                        MiuixTagBadge(
                            text = "自定义时段",
                            accent = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    ),
                    insideMargin = PaddingValues(14.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DetailInfoRow(
                            icon = Icons.Rounded.Category,
                            label = "事件类型",
                            value = if (displayCourse.eventType == ScheduleEventType.EXAM) {
                                "${displayCourse.displayTypeName}（考试安排）"
                            } else {
                                displayCourse.displayTypeName
                            }
                        )
                        HorizontalDivider()
                        DetailInfoRow(
                            icon = Icons.Rounded.CalendarMonth,
                            label = "日期范围",
                            value = dateDisplayText
                        )
                        HorizontalDivider()
                        DetailInfoRow(
                            icon = Icons.Rounded.AccessTime,
                            label = "起止时间",
                            value = timeDisplayText
                        )
                        HorizontalDivider()
                        DetailInfoRow(
                            icon = Icons.Rounded.LocationOn,
                            label = "活动地点",
                            value = displayCourse.location.ifBlank { "未填写地点" }
                        )
                        if (displayCourse.teacher.isNotBlank() || displayCourse.source != CourseSource.SYNCED) {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.Rounded.Person,
                                label = "授课教师",
                                value = displayCourse.teacher.ifBlank { "未填写教师" }
                            )
                        }
                        HorizontalDivider()
                        DetailMultilineRow(
                            icon = Icons.AutoMirrored.Rounded.EventNote,
                            label = "详细备注",
                            value = displayCourse.notes.ifBlank { "无备注信息" }
                        )
                    }
                }

                if (onSelectColorForTitle != null) {
                    val activeSwatchIdx = CoursePalette.swatchIndexForHex(resolvedColorHex)
                    val activeColorLabel = if (activeSwatchIdx >= 0) {
                        CoursePalette.swatchNames[activeSwatchIdx]
                    } else {
                        resolvedColorHex ?: "自动配色"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(
                            color = MiuixTheme.colorScheme.secondaryContainer
                        ),
                        insideMargin = PaddingValues(14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "课程颜色 · $activeColorLabel",
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "同名课程同步更新，重启或课表同步后永久保留",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                                if (isCustomColor && onResetColorForTitle != null) {
                                    SmallStepPill("恢复默认") {
                                        onResetColorForTitle(displayCourse.title)
                                    }
                                }
                            }

                            CourseColorSwatchGrid(
                                selectedIndex = activeSwatchIdx,
                                isDark = isDark,
                                onSelectIndex = { idx ->
                                    onSelectColorForTitle(displayCourse.title, CoursePalette.swatchHexes[idx])
                                }
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TextButton(
                        text = "删除课程",
                        colors = ButtonDefaults.textButtonColors(
                            color = MiuixTheme.colorScheme.errorContainer,
                            textColor = MiuixTheme.colorScheme.error
                        ),
                        onClick = { onDelete(displayCourse) },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "编辑课程",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { onEdit(displayCourse) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailInfoRow(
    icon: ImageVector,
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(68.dp)
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DetailMultilineRow(
    icon: ImageVector,
    label: String,
    value: String
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 30.dp)
        )
    }
}

data class CourseEditorDraft(
    val existingCourse: CourseItem? = null,
    val initialDayOfWeek: Int = 1,
    val initialStartSection: Int = 1,
    val initialEndSection: Int = 2,
    val initialStartMinute: Int = 8 * 60,
    val initialEndMinute: Int = 9 * 60 + 40
)

/**
 * Shared Add/Edit Course BottomSheet supporting BOTH section-bound courses (auto-synced with
 * general time config) and explicit custom-timed courses (preserved across config changes).
 */
@Composable
fun CourseEditorSheet(
    draft: CourseEditorDraft?,
    timeConfig: ScheduleTimeConfigState,
    onDismiss: () -> Unit,
    onSave: (CourseItem) -> Unit
) {
    val isDark = LocalAppState.current.isDarkTheme
    val existing = draft?.existingCourse

    var title by remember { mutableStateOf("") }
    var location by remember { mutableStateOf("") }
    var teacher by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf("必修") }
    var dayOfWeek by remember { mutableIntStateOf(1) }
    var usesCustomTime by remember { mutableStateOf(false) }
    var startSection by remember { mutableIntStateOf(1) }
    var endSection by remember { mutableIntStateOf(2) }
    var startMinute by remember { mutableIntStateOf(8 * 60) }
    var endMinute by remember { mutableIntStateOf(9 * 60 + 40) }
    var startWeek by remember { mutableIntStateOf(1) }
    var endWeek by remember { mutableIntStateOf(18) }
    var colorIndex by remember { mutableIntStateOf(0) }

    val maxSection = timeConfig.sectionCount.coerceAtLeast(1)

    LaunchedEffect(draft) {
        if (draft != null) {
            if (draft.existingCourse != null) {
                val c = draft.existingCourse
                val (rs, re) = c.resolvedTimeRange(timeConfig)
                title = c.title
                location = c.location
                teacher = c.teacher
                tag = c.tag
                dayOfWeek = c.dayOfWeek
                usesCustomTime = c.usesCustomTime
                startSection = (c.startSection ?: 1).coerceIn(1, maxSection)
                endSection = (c.endSection ?: startSection).coerceIn(startSection, maxSection)
                startMinute = rs
                endMinute = re
                startWeek = c.startWeek
                endWeek = c.endWeek
                colorIndex = c.colorIndex
            } else {
                title = ""
                location = ""
                teacher = ""
                tag = "必修"
                dayOfWeek = draft.initialDayOfWeek.coerceIn(1, 7)
                usesCustomTime = false
                startSection = draft.initialStartSection.coerceIn(1, maxSection)
                endSection = draft.initialEndSection.coerceIn(startSection, maxSection)
                val mapped = timeConfig.timeForSectionRange(startSection, endSection)
                startMinute = mapped?.first ?: draft.initialStartMinute
                endMinute = mapped?.second ?: draft.initialEndMinute
                startWeek = 1
                endWeek = 18
                colorIndex = (dayOfWeek - 1) % CoursePalette.swatchNames.size
            }
        }
    }

    val presets = timeConfig.sectionPresets()
    val presetLabels = presets.map { it.first }
    val matchedPresetIndex = presets.indexOfFirst {
        it.second.first == startSection && it.second.second == endSection
    }.coerceAtLeast(0)

    OverlayBottomSheet(
        show = draft != null,
        title = if (existing == null) "添加课程" else "编辑课程",
        onDismissRequest = onDismiss
    ) {
        if (draft != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextField(
                    value = title,
                    onValueChange = { title = it },
                    label = "课程名称",
                    singleLine = true
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextField(
                        value = location,
                        onValueChange = { location = it },
                        label = "上课地点",
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    TextField(
                        value = teacher,
                        onValueChange = { teacher = it },
                        label = "教师姓名",
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                SmallTitle(
                    text = "上课星期",
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                )
                TabRowWithContour(
                    tabs = WeekdayShortNames,
                    selectedTabIndex = (dayOfWeek - 1).coerceIn(0, 6),
                    onTabSelected = { dayOfWeek = it + 1 },
                    minWidth = 44.dp
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    )
                ) {
                    SwitchPreference(
                        title = "使用自定义起止时间",
                        summary = if (usesCustomTime) "独立保留具体时间，不受通用节次变更影响" else "跟随全局课程时间配置自动同步",
                        checked = usesCustomTime,
                        onCheckedChange = { usesCustomTime = it }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                    if (!usesCustomTime) {
                        if (presetLabels.isNotEmpty()) {
                            OverlayDropdownPreference(
                                title = "快速选择节次",
                                summary = "第 $startSection - $endSection 节",
                                items = presetLabels,
                                selectedIndex = matchedPresetIndex,
                                onSelectedIndexChange = { idx ->
                                    val range = presets[idx].second
                                    startSection = range.first
                                    endSection = range.second
                                    timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
                                        startMinute = s
                                        endMinute = e
                                    }
                                }
                            )
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CompactStepper(
                                label = "开始节",
                                valueText = "第$startSection 节",
                                onMinus = {
                                    startSection = (startSection - 1).coerceAtLeast(1)
                                    if (endSection < startSection) endSection = startSection
                                    timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
                                        startMinute = s; endMinute = e
                                    }
                                },
                                onPlus = {
                                    startSection = (startSection + 1).coerceAtMost(maxSection)
                                    if (endSection < startSection) endSection = startSection
                                    timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
                                        startMinute = s; endMinute = e
                                    }
                                }
                            )
                            CompactStepper(
                                label = "结束节",
                                valueText = "第$endSection 节",
                                onMinus = {
                                    endSection = (endSection - 1).coerceAtLeast(startSection)
                                    timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
                                        startMinute = s; endMinute = e
                                    }
                                },
                                onPlus = {
                                    endSection = (endSection + 1).coerceAtMost(maxSection)
                                    timeConfig.timeForSectionRange(startSection, endSection)?.let { (s, e) ->
                                        startMinute = s; endMinute = e
                                    }
                                }
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CompactStepper(
                                label = "开始",
                                valueText = ScheduleTimeConfig.formatMinute(startMinute),
                                onMinus = {
                                    startMinute = (startMinute - 10).coerceAtLeast(6 * 60)
                                    if (endMinute < startMinute + 20) endMinute = (startMinute + 45).coerceAtMost(23 * 60 + 50)
                                },
                                onPlus = {
                                    startMinute = (startMinute + 10).coerceAtMost(23 * 60)
                                    if (endMinute < startMinute + 20) endMinute = (startMinute + 45).coerceAtMost(23 * 60 + 50)
                                }
                            )
                            CompactStepper(
                                label = "结束",
                                valueText = ScheduleTimeConfig.formatMinute(endMinute),
                                onMinus = {
                                    endMinute = (endMinute - 10).coerceAtLeast(startMinute + 20)
                                },
                                onPlus = {
                                    endMinute = (endMinute + 10).coerceAtMost(23 * 60 + 50)
                                }
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "教学周：第 $startWeek - $endWeek 周",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallStepPill("-周") { if (endWeek > startWeek) endWeek -= 1 }
                            SmallStepPill("+周") { if (endWeek < 24) endWeek += 1 }
                        }
                    }
                }

                SmallTitle(
                    text = "课程纯色配色（同名课程同步生效）",
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                )
                CourseColorSwatchGrid(
                    selectedIndex = colorIndex,
                    isDark = isDark,
                    onSelectIndex = { colorIndex = it }
                )

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TextButton(
                        text = "取消",
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = if (existing == null) "保存添加" else "保存修改",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = title.isNotBlank(),
                        onClick = {
                            val resolved = if (!usesCustomTime) {
                                timeConfig.timeForSectionRange(startSection, endSection)
                                    ?: (startMinute to endMinute)
                            } else {
                                startMinute to endMinute.coerceAtLeast(startMinute + 15)
                            }
                            val savedItem = (existing ?: CourseItem(
                                id = "course_${System.currentTimeMillis()}",
                                title = "",
                                location = "",
                                teacher = "",
                                dayOfWeek = dayOfWeek,
                                startMinute = resolved.first,
                                endMinute = resolved.second
                            )).copy(
                                title = title.trim(),
                                location = location.trim().ifBlank { "待定教室" },
                                teacher = teacher.trim(),
                                dayOfWeek = dayOfWeek,
                                startMinute = resolved.first,
                                endMinute = resolved.second,
                                startSection = if (usesCustomTime) null else startSection,
                                endSection = if (usesCustomTime) null else endSection,
                                usesCustomTime = usesCustomTime,
                                startWeek = startWeek,
                                endWeek = endWeek,
                                tag = tag.trim().ifBlank { "课程" },
                                colorIndex = colorIndex,
                                startTimeRaw = ScheduleTimeConfig.formatMinute(resolved.first),
                                endTimeRaw = ScheduleTimeConfig.formatMinute(resolved.second)
                            )
                            onSave(savedItem)
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactStepper(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        SmallStepPill("-") { onMinus() }
        Text(
            text = valueText,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface
        )
        SmallStepPill("+") { onPlus() }
    }
}

@Composable
private fun CourseColorSwatchGrid(
    selectedIndex: Int,
    isDark: Boolean,
    onSelectIndex: (Int) -> Unit
) {
    val rows = CoursePalette.swatchNames.indices.chunked(6)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        rows.forEach { rowIndices ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                rowIndices.forEach { idx ->
                    val style = CoursePalette.styleFor(idx, isDark)
                    val selected = selectedIndex == idx
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(style.solidFill)
                            .then(
                                if (selected) {
                                    Modifier.border(2.5.dp, MiuixTheme.colorScheme.onSurface, CircleShape)
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSelectIndex(idx) },
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = CoursePalette.swatchNames[idx],
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SmallStepPill(
    text: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.primary
        )
    }
}

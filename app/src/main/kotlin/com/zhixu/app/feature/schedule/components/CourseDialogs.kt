package com.zhixu.app.feature.schedule.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.automirrored.rounded.EventNote
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apartment
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import org.json.JSONTokener
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.ResolvedCourseSubject
import com.zhixu.app.data.schedule.SubjectCategorySource
import com.zhixu.app.data.schedule.background.CourseBackgroundGifEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundImageStore
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBackgroundScope
import com.zhixu.app.data.schedule.background.ResolvedCourseBackground
import com.zhixu.app.feature.homework.ChaoxingImageLoader
import com.zhixu.app.feature.homework.LocalFileImageThumbnail
import com.zhixu.app.feature.homework.attachmentIconFor
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.model.ScheduleUiState
import com.zhixu.app.feature.schedule.model.WeekdayShortNames
import com.zhixu.app.ui.components.MiuixHalfSheet
import com.zhixu.app.ui.miuix.MiuixTagBadge
import com.zhixu.app.ui.submenu.LiquidDropdownPreference
import top.yukonga.miuix.kmp.basic.Button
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
    resolvedBackground: ResolvedCourseBackground? = null,
    resolvedSubjectCategory: String? = null,
    resolvedSubjectDetail: ResolvedCourseSubject? = null,
    availableSubjects: List<String> = emptyList(),
    onUpdateSubjectCategory: ((CourseItem, String) -> Unit)? = null,
    onResetSubjectCategory: ((CourseItem) -> Unit)? = null,
    linkedFiles: List<LocalSavedFile> = emptyList(),
    imageLoader: ChaoxingImageLoader? = null,
    onOpenLinkedFile: ((LocalSavedFile) -> Unit)? = null,
    onViewAllLinkedFiles: ((CourseItem) -> Unit)? = null,
    onAddLocalFileForCourse: ((CourseItem) -> Unit)? = null,
    onOpenBackgroundConfig: ((CourseItem) -> Unit)? = null,
    onSelectColorForTitle: ((title: String, hex: String) -> Unit)? = null,
    onResetColorForTitle: ((title: String) -> Unit)? = null,
    onDismiss: () -> Unit,
    onEdit: (CourseItem) -> Unit,
    onDelete: (CourseItem) -> Unit
) {
    val isDark = LocalAppState.current.isDarkTheme
    val context = LocalContext.current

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
                else -> "${displayCourse.formattedWeekSummary()} · $dayLabel"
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
                displayCourse.startSection != null && displayCourse.endSection != null ->
                    "$timeRange · $sectionText ($duration 分钟)"
                else -> "$timeRange ($duration 分钟)"
            }

            val hasBuildingOrRoom = displayCourse.buildingName.isNotBlank() || displayCourse.classroomName.isNotBlank()
            val sourceBadgeText = if (displayCourse.source == CourseSource.SYNCED) {
                ScheduleSchoolSource.fromId(displayCourse.effectiveProviderId).shortName
            } else {
                null
            }
            val effectiveSubjectDetail = resolvedSubjectDetail ?: run {
                val base = CourseSubjectClassifier.resolveDetailed(displayCourse)
                val overrideCat = resolvedSubjectCategory?.takeIf { it.isNotBlank() }
                if (overrideCat != null && overrideCat != base.category) {
                    base.copy(category = overrideCat)
                } else {
                    base
                }
            }
            val effectiveSubject = effectiveSubjectDetail.category
            val subjectAccent = CourseSubjectClassifier.accentColorFor(effectiveSubject, isDark)
            var showSubjectEditDialog by remember(displayCourse.id) { mutableStateOf(false) }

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
                    MiuixTagBadge(text = "科目 · $effectiveSubject", accent = subjectAccent)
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
                    if (sourceBadgeText != null) {
                        MiuixTagBadge(
                            text = sourceBadgeText,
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tag,
                                contentDescription = null,
                                tint = subjectAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "所属科目",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = effectiveSubject,
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                    MiuixTagBadge(
                                        text = effectiveSubjectDetail.source.label,
                                        accent = when (effectiveSubjectDetail.source) {
                                            SubjectCategorySource.REMOTE_METADATA -> MiuixTheme.colorScheme.primary
                                            SubjectCategorySource.MANUAL_OVERRIDE -> subjectAccent
                                            SubjectCategorySource.AUTO_INFERRED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        }
                                    )
                                }
                                val rawHint = effectiveSubjectDetail.rawRemoteHint
                                if (!rawHint.isNullOrBlank() && rawHint != effectiveSubject) {
                                    Text(
                                        text = "教务原始字段：$rawHint",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (onUpdateSubjectCategory != null) {
                                SmallStepPill("修改科目") {
                                    showSubjectEditDialog = true
                                }
                            }
                        }
                        HorizontalDivider()
                        DetailInfoRow(
                            icon = Icons.Rounded.CalendarMonth,
                            label = if (displayCourse.startDate.isNullOrBlank()) "上课周次" else "课程日期",
                            value = dateDisplayText
                        )
                        if (!displayCourse.startDate.isNullOrBlank() &&
                            (displayCourse.activeWeeks.isNotEmpty() || !displayCourse.classWeek.isNullOrBlank())
                        ) {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.Rounded.CalendarMonth,
                                label = "上课周次",
                                value = displayCourse.formattedWeekSummary()
                            )
                        }
                        HorizontalDivider()
                        DetailInfoRow(
                            icon = Icons.Rounded.AccessTime,
                            label = "节次时间",
                            value = timeDisplayText
                        )
                        if (hasBuildingOrRoom) {
                            if (displayCourse.buildingName.isNotBlank()) {
                                HorizontalDivider()
                                DetailInfoRow(
                                    icon = Icons.Rounded.Apartment,
                                    label = "教学楼",
                                    value = displayCourse.buildingName
                                )
                            }
                            if (displayCourse.classroomName.isNotBlank()) {
                                HorizontalDivider()
                                DetailInfoRow(
                                    icon = Icons.Rounded.MeetingRoom,
                                    label = "教室",
                                    value = displayCourse.classroomName
                                )
                            }
                        } else {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.Rounded.LocationOn,
                                label = "上课地点",
                                value = displayCourse.location.ifBlank { "未填写地点" }
                            )
                        }
                        if (displayCourse.teacher.isNotBlank() || displayCourse.source != CourseSource.SYNCED) {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.Rounded.Person,
                                label = "任课教师",
                                value = displayCourse.teacher.ifBlank { "未填写教师" }
                            )
                        }
                        if (displayCourse.classGroup.isNotBlank()) {
                            HorizontalDivider()
                            DetailMultilineRow(
                                icon = Icons.Rounded.Groups,
                                label = "上课班级",
                                value = displayCourse.classGroup
                            )
                        }
                        if (displayCourse.courseNo.isNotBlank()) {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.Rounded.Tag,
                                label = "课程编号",
                                value = displayCourse.courseNo
                            )
                        }
                        if (displayCourse.assessmentMethod.isNotBlank()) {
                            HorizontalDivider()
                            DetailInfoRow(
                                icon = Icons.AutoMirrored.Rounded.Assignment,
                                label = "考核方式",
                                value = displayCourse.assessmentMethod
                            )
                        }
                        if (displayCourse.notes.isNotBlank() || displayCourse.source != CourseSource.SYNCED) {
                            HorizontalDivider()
                            DetailMultilineRow(
                                icon = Icons.AutoMirrored.Rounded.EventNote,
                                label = "详细备注",
                                value = displayCourse.notes.ifBlank { "无备注信息" }
                            )
                        }
                    }
                }

                if (onViewAllLinkedFiles != null || onAddLocalFileForCourse != null) {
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.FolderOpen,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Text(
                                        text = "关联文件（${linkedFiles.size}）",
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                }
                                if (onViewAllLinkedFiles != null && linkedFiles.isNotEmpty()) {
                                    SmallStepPill("在文件页查看") {
                                        onViewAllLinkedFiles(displayCourse)
                                    }
                                }
                            }

                            if (linkedFiles.isEmpty()) {
                                Text(
                                    text = "暂无关联的本地文件或作业预览图，可点击下方按钮添加或前往「文件」页关联。",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    linkedFiles.take(4).forEach { file ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MiuixTheme.colorScheme.surface)
                                                .clickable { onOpenLinkedFile?.invoke(file) }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (file.fileType == AttachmentFileType.IMAGE && imageLoader != null) {
                                                    LocalFileImageThumbnail(
                                                        localPath = file.localPath,
                                                        contentUri = file.contentUri,
                                                        loader = imageLoader,
                                                        size = 34.dp
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = attachmentIconFor(file.fileType),
                                                        contentDescription = file.fileName,
                                                        tint = MiuixTheme.colorScheme.primary,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = file.fileName,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MiuixTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val sub = buildString {
                                                    append(file.fileOrigin.label)
                                                    if (file.isPreviewImage && file.previewPageCount > 1) {
                                                        append(" · 第 ${file.previewPageIndex}/${file.previewPageCount} 页")
                                                    } else if (file.taskTitle.isNotBlank()) {
                                                        append(" · ${file.taskTitle}")
                                                    }
                                                }
                                                Text(
                                                    text = sub,
                                                    fontSize = 11.sp,
                                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            MiuixTagBadge(
                                                text = if (file.isPreviewImage) "预览图" else file.fileType.badge,
                                                accent = MiuixTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    if (linkedFiles.size > 4 && onViewAllLinkedFiles != null) {
                                        Text(
                                            text = "还有 ${linkedFiles.size - 4} 份文件，点击「在文件页查看」浏览全部",
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .clickable { onViewAllLinkedFiles(displayCourse) }
                                                .padding(top = 2.dp)
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (onAddLocalFileForCourse != null) {
                                    Button(
                                        onClick = { onAddLocalFileForCourse(displayCourse) },
                                        minHeight = 40.dp,
                                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "添加文件",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (onViewAllLinkedFiles != null) {
                                    Button(
                                        onClick = { onViewAllLinkedFiles(displayCourse) },
                                        minHeight = 40.dp,
                                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.FolderOpen,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "管理文件",
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (onOpenBackgroundConfig != null) {
                    val effBg = resolvedBackground?.effectiveConfig
                    val thumbMode = effBg?.mode ?: CourseBackgroundMode.DEFAULT
                    val thumbSolidArgb = CourseBackgroundMath.parseHexToArgb(effBg?.colorHex)
                        ?: CourseBackgroundMath.parseHexToArgb(resolvedColorHex)
                        ?: 0xFF3A82F6.toInt()
                    val thumbImageConfig = effBg?.takeIf { it.mode == CourseBackgroundMode.IMAGE }
                    val thumbCacheKey = CourseBackgroundImageStore.cacheKeyFor(thumbImageConfig)
                    val thumbGifFile = effBg?.takeIf { it.mode == CourseBackgroundMode.GIF }?.imageFileName
                    var thumbImage by remember(thumbCacheKey) {
                        mutableStateOf(CourseBackgroundImageStore.getCachedForConfig(thumbImageConfig))
                    }
                    var thumbGifAsset by remember(thumbGifFile) {
                        mutableStateOf(CourseBackgroundGifEngine.getCached(thumbGifFile))
                    }
                    LaunchedEffect(thumbCacheKey) {
                        if (thumbImageConfig != null && thumbImage == null) {
                            thumbImage = CourseBackgroundImageStore.loadImageBitmapForConfig(context, thumbImageConfig)
                        }
                    }
                    LaunchedEffect(thumbGifFile) {
                        if (!thumbGifFile.isNullOrBlank() && thumbGifAsset == null) {
                            thumbGifAsset = CourseBackgroundGifEngine.loadGifAsset(context, thumbGifFile)
                        }
                    }
                    val widgetBadge = if (effBg?.syncToWidget == true) " · 同步桌面组件" else ""
                    val scopeTxt = when (effBg?.scope) {
                        CourseBackgroundScope.SUBJECT -> "同科目所有课程（$effectiveSubject）"
                        CourseBackgroundScope.GROUP -> "整个同类课程"
                        else -> "仅当前方块"
                    }
                    val statusSummary = when {
                        effBg == null -> "默认配色 · 支持纯色色轮、静态图片与 GIF 动图"
                        effBg.mode == CourseBackgroundMode.SOLID ->
                            "自定义纯色（${effBg.colorHex ?: ""}）· $scopeTxt$widgetBadge"
                        effBg.mode == CourseBackgroundMode.GIF ->
                            "自定义 GIF 动图 · $scopeTxt$widgetBadge"
                        else ->
                            "自定义图片背景 · $scopeTxt$widgetBadge"
                    }

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onOpenBackgroundConfig(displayCourse) },
                        colors = CardDefaults.defaultColors(
                            color = MiuixTheme.colorScheme.secondaryContainer
                        ),
                        insideMargin = PaddingValues(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CourseBlockBackgroundPreview(
                                course = displayCourse,
                                mode = thumbMode,
                                defaultPalette = palette,
                                solidArgb = thumbSolidArgb,
                                imageBitmap = thumbImage,
                                gifAsset = thumbGifAsset,
                                imageLuminance = effBg?.imageLuminance ?: 0.35f,
                                imageHighVariance = effBg?.imageHighVariance ?: false,
                                modifier = Modifier
                                    .width(38.dp)
                                    .height(48.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Palette,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "课程方块背景",
                                        style = MiuixTheme.textStyles.body1,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = statusSummary,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            SmallStepPill("自定义背景") {
                                onOpenBackgroundConfig(displayCourse)
                            }
                        }
                    }
                } else if (onSelectColorForTitle != null) {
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

                val advancedEntries = remember(displayCourse.id, displayCourse.extraRawJson) {
                    extractAdvancedDataEntries(displayCourse)
                }
                if (advancedEntries.isNotEmpty()) {
                    var advancedExpanded by remember(displayCourse.id) { mutableStateOf(false) }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(
                            color = MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f)
                        ),
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { advancedExpanded = !advancedExpanded }
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Code,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "高级数据（${advancedEntries.size} 项原始字段）",
                                        style = MiuixTheme.textStyles.footnote1,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                                Icon(
                                    imageVector = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (advancedExpanded) "收起高级数据" else "展开高级数据",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            AnimatedVisibility(visible = advancedExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    HorizontalDivider()
                                    advancedEntries.forEach { (key, value) ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(
                                                text = key,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                modifier = Modifier.width(126.dp)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = value,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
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

            CourseSubjectEditDialog(
                show = showSubjectEditDialog,
                courseTitle = displayCourse.title,
                currentResolved = effectiveSubjectDetail,
                availableSubjects = availableSubjects,
                isDark = isDark,
                onConfirmSubject = { chosen ->
                    onUpdateSubjectCategory?.invoke(displayCourse, chosen)
                },
                onResetToAuto = {
                    onResetSubjectCategory?.invoke(displayCourse)
                },
                onDismiss = { showSubjectEditDialog = false }
            )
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

    var retainedDraft by remember { mutableStateOf<CourseEditorDraft?>(null) }
    if (draft != null) retainedDraft = draft

    MiuixHalfSheet(
        show = draft != null,
        title = if (retainedDraft?.existingCourse == null) "添加课程" else "编辑课程",
        subtitle = "下滑或点击空白区域可关闭",
        onDismissRequest = onDismiss
    ) {
        if (retainedDraft != null) {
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
                            LiquidDropdownPreference(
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

/**
 * Unified MIUIX Half-Sheet allowing users to manually specify or pick the current teaching week
 * (1..30) without relying on calendar week estimation. Changes refresh the schedule immediately
 * without triggering any network request.
 */
@Composable
fun TeachingWeekPickerSheet(
    show: Boolean,
    currentBaseWeek: Int,
    onDismiss: () -> Unit,
    onConfirmWeek: (Int) -> Unit
) {
    var inputText by remember { mutableStateOf(currentBaseWeek.toString()) }
    var selectedWeek by remember { mutableIntStateOf(currentBaseWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)) }

    LaunchedEffect(show, currentBaseWeek) {
        if (show) {
            val clamped = currentBaseWeek.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK)
            selectedWeek = clamped
            inputText = clamped.toString()
        }
    }

    val parsedInput = inputText.trim().toIntOrNull()
    val inputValid = parsedInput != null && parsedInput in 1..ScheduleUiState.MAX_TEACHING_WEEK

    MiuixHalfSheet(
        show = show,
        title = "设置当前教学周",
        subtitle = "手动指定当前所在教学周，修改后立即刷新课表",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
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
                        Text(
                            text = "当前教学周",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SmallStepPill("-") {
                                val next = (selectedWeek - 1).coerceAtLeast(1)
                                selectedWeek = next
                                inputText = next.toString()
                            }
                            Text(
                                text = "第 $selectedWeek 周",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.primary
                            )
                            SmallStepPill("+") {
                                val next = (selectedWeek + 1).coerceAtMost(ScheduleUiState.MAX_TEACHING_WEEK)
                                selectedWeek = next
                                inputText = next.toString()
                            }
                        }
                    }

                    TextField(
                        value = inputText,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it.isDigit() }.take(2)
                            inputText = filtered
                            filtered.toIntOrNull()?.takeIf { it in 1..ScheduleUiState.MAX_TEACHING_WEEK }?.let {
                                selectedWeek = it
                            }
                        },
                        label = "直接输入周次数字（1 - ${ScheduleUiState.MAX_TEACHING_WEEK}）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            }

            SmallTitle(
                text = "快捷选择教学周",
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
            )

            val quickWeeks = (1..20).toList().chunked(5)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quickWeeks.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        row.forEach { week ->
                            val isSelected = selectedWeek == week
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) MiuixTheme.colorScheme.primary
                                        else MiuixTheme.colorScheme.secondaryContainer
                                    )
                                    .clickable {
                                        selectedWeek = week
                                        inputText = week.toString()
                                    }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "第${week}周",
                                    style = MiuixTheme.textStyles.body2,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        MiuixTheme.colorScheme.onPrimary
                                    } else {
                                        MiuixTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "教学周独立于自然日历周保存，重启应用不丢失，并与课程周次明细精准匹配。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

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
                    text = "保存并应用",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = inputValid,
                    onClick = {
                        val target = parsedInput ?: selectedWeek
                        onConfirmWeek(target.coerceIn(1, ScheduleUiState.MAX_TEACHING_WEEK))
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

internal fun extractAdvancedDataEntries(course: CourseItem): List<Pair<String, String>> {
    val ordered = LinkedHashMap<String, String>()
    val rawJson = course.extraRawJson?.trim().orEmpty()
    if (rawJson.startsWith("{")) {
        runCatching {
            val obj = JSONTokener(rawJson).nextValue() as? JSONObject
            if (obj != null) {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.opt(k)
                    val display = when {
                        v == null || v == JSONObject.NULL -> "null"
                        else -> v.toString()
                    }
                    ordered[k] = display
                }
            }
        }
    }
    // Ensure key identifiers are present if not already captured in extraRawJson
    if (course.source == CourseSource.SYNCED) {
        course.remoteId?.takeIf { it.isNotBlank() }?.let { ordered.putIfAbsent("lessonId", it) }
        course.remoteCourseId.takeIf { it.isNotBlank() }?.let { ordered.putIfAbsent("courseId", it) }
        course.lessonConfigId.takeIf { it.isNotBlank() }?.let { ordered.putIfAbsent("lessonConfigId", it) }
        course.courseNo.takeIf { it.isNotBlank() }?.let { ordered.putIfAbsent("courseNo", it) }
    }
    return ordered.entries.map { it.key to it.value }
}

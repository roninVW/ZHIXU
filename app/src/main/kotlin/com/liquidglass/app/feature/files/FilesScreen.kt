package com.liquidglass.app.feature.files

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.liquidglass.app.data.homework.AttachmentFileType
import com.liquidglass.app.data.homework.ChaoxingDetailParser
import com.liquidglass.app.data.homework.LocalFileOpener
import com.liquidglass.app.data.homework.LocalSavedFile
import com.liquidglass.app.feature.homework.HomeworkViewModel
import com.liquidglass.app.feature.homework.LocalFileImageThumbnail
import com.liquidglass.app.feature.homework.attachmentIconFor
import com.liquidglass.app.ui.components.CollapsingTitleDefaults
import com.liquidglass.app.ui.components.ProgressivePageScaffold
import com.liquidglass.app.ui.components.rememberLazyListCollapseProgress
import com.liquidglass.app.ui.miuix.MiuixTagBadge
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val FileSortModes = listOf("按保存时间排序", "按文件名称排序", "按文件类型排序", "按所属课程排序")

@Composable
fun FilesScreen(
    homeworkViewModel: HomeworkViewModel,
    onNavigateToHomeworkTask: (taskKey: String) -> Unit,
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)

    val savedFiles by homeworkViewModel.localFiles.collectAsState()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var sortIndex by rememberSaveable { mutableIntStateOf(0) }
    var showSortPopup by remember { mutableStateOf(false) }

    var selectedCourseFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTaskFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTypeWire by rememberSaveable { mutableStateOf<String?>(null) }
    var inspectingFile by remember { mutableStateOf<LocalSavedFile?>(null) }

    val selectedType = selectedTypeWire?.let { AttachmentFileType.fromWire(it) }

    val availableCourses = remember(savedFiles) {
        savedFiles.map { it.courseName }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val availableTasks = remember(savedFiles, selectedCourseFilter) {
        savedFiles
            .filter { selectedCourseFilter == null || it.courseName == selectedCourseFilter }
            .map { it.taskKey to it.taskTitle }
            .distinctBy { it.first }
    }
    val availableTypes = remember(savedFiles) {
        savedFiles.map { it.fileType }.distinct().sortedBy { it.ordinal }
    }

    val filteredFiles = remember(
        savedFiles,
        searchQuery,
        sortIndex,
        selectedCourseFilter,
        selectedTaskFilter,
        selectedType
    ) {
        savedFiles
            .filter { f ->
                val matchCourse = selectedCourseFilter == null || f.courseName == selectedCourseFilter
                val matchTask = selectedTaskFilter == null || f.taskKey == selectedTaskFilter
                val matchType = selectedType == null || f.fileType == selectedType
                val matchQuery = searchQuery.isBlank() ||
                    f.fileName.contains(searchQuery, ignoreCase = true) ||
                    f.courseName.contains(searchQuery, ignoreCase = true) ||
                    f.taskTitle.contains(searchQuery, ignoreCase = true) ||
                    f.fileType.badge.contains(searchQuery, ignoreCase = true)
                matchCourse && matchTask && matchType && matchQuery
            }
            .let { list ->
                when (sortIndex) {
                    1 -> list.sortedBy { it.fileName.lowercase() }
                    2 -> list.sortedBy { it.fileType.ordinal }
                    3 -> list.sortedWith(compareBy({ it.courseName }, { -it.savedAt }))
                    else -> list.sortedByDescending { it.savedAt }
                }
            }
    }

    val totalBytes = remember(savedFiles) { savedFiles.sumOf { it.sizeBytes } }
    val subtitleText = if (savedFiles.isEmpty()) {
        "尚未保存作业附件"
    } else {
        "已保存 ${savedFiles.size} 份附件 · ${ChaoxingDetailParser.formatFileSize(totalBytes)}"
    }

    ProgressivePageScaffold(
        title = "文件",
        subtitle = subtitleText,
        collapseProgress = collapseProgress,
        actions = {
            Box {
                IconButton(
                    onClick = { showSortPopup = true },
                    holdDownState = showSortPopup,
                    minWidth = 34.dp,
                    minHeight = 34.dp
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Sort,
                        contentDescription = "排序",
                        tint = MiuixTheme.colorScheme.onSurface
                    )
                }
                OverlayListPopup(
                    show = showSortPopup,
                    alignment = PopupPositionProvider.Align.TopEnd,
                    onDismissRequest = { showSortPopup = false }
                ) {
                    ListPopupColumn {
                        FileSortModes.forEachIndexed { idx, label ->
                            DropdownImpl(
                                text = label,
                                optionSize = FileSortModes.size,
                                isSelected = sortIndex == idx,
                                index = idx,
                                onSelectedIndexChange = {
                                    sortIndex = idx
                                    showSortPopup = false
                                }
                            )
                        }
                    }
                }
            }
        },
        modifier = modifier
    ) { topBarInset ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp,
                end = 12.dp,
                top = topBarInset,
                bottom = dockBottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "files_large_title_spacer") {
                Spacer(modifier = Modifier.height(CollapsingTitleDefaults.LargeTitleSlotHeight))
            }

            item(key = "files_search") {
                SearchBar(
                    inputField = {
                        InputField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onSearch = { searchExpanded = false },
                            expanded = searchExpanded,
                            onExpandedChange = { searchExpanded = it },
                            label = "搜索文件名、所属课程或作业名称",
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "搜索",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(start = 14.dp, end = 8.dp)
                                )
                            }
                        )
                    },
                    expanded = false,
                    onExpandedChange = { searchExpanded = it }
                ) {}
            }

            // Storage & Saved Attachments Summary Card
            item(key = "storage_card") {
                val capacityCap = 1024L * 1024L * 1024L // 1 GB visual scale
                val ratio = (totalBytes.toFloat() / capacityCap.toFloat()).coerceIn(
                    if (totalBytes > 0L) 0.03f else 0f,
                    1f
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(15.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "本地作业附件库",
                                    style = MiuixTheme.textStyles.headline1,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "已保存 ${savedFiles.size} 份文件 · 覆盖 ${availableCourses.size} 门课程 · 离线可用",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                            Text(
                                text = ChaoxingDetailParser.formatFileSize(totalBytes),
                                style = MiuixTheme.textStyles.headline2,
                                color = MiuixTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MiuixTheme.colorScheme.secondaryContainer)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(ratio)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(MiuixTheme.colorScheme.primary)
                            )
                        }
                    }
                }
            }

            // Type Filter Chips (PDF / DOC / IMG / ZIP ...)
            if (availableTypes.isNotEmpty()) {
                item(key = "files_type_filters") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        FileFilterChip(
                            label = "全部类型 (${savedFiles.size})",
                            selected = selectedType == null,
                            onClick = { selectedTypeWire = null }
                        )
                        availableTypes.forEach { t ->
                            val cnt = savedFiles.count { it.fileType == t }
                            FileFilterChip(
                                label = "${typeDisplayName(t)} ($cnt)",
                                selected = selectedType == t,
                                onClick = { selectedTypeWire = if (selectedType == t) null else t.wire }
                            )
                        }
                    }
                }
            }

            // Course & Task Filter Chips
            if (availableCourses.isNotEmpty()) {
                item(key = "files_course_filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            FileFilterChip(
                                label = "全部课程",
                                selected = selectedCourseFilter == null,
                                onClick = {
                                    selectedCourseFilter = null
                                    selectedTaskFilter = null
                                }
                            )
                            availableCourses.forEach { course ->
                                FileFilterChip(
                                    label = course,
                                    selected = selectedCourseFilter == course,
                                    onClick = {
                                        selectedCourseFilter = if (selectedCourseFilter == course) null else course
                                        selectedTaskFilter = null
                                    }
                                )
                            }
                        }

                        if (availableTasks.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                FileFilterChip(
                                    label = "全部作业",
                                    selected = selectedTaskFilter == null,
                                    onClick = { selectedTaskFilter = null }
                                )
                                availableTasks.forEach { (taskKey, taskTitle) ->
                                    FileFilterChip(
                                        label = taskTitle,
                                        selected = selectedTaskFilter == taskKey,
                                        onClick = {
                                            selectedTaskFilter = if (selectedTaskFilter == taskKey) null else taskKey
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "files_list_title") {
                SmallTitle(
                    text = "作业附件 (${filteredFiles.size})",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            if (filteredFiles.isEmpty()) {
                item(key = "files_empty_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(22.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (savedFiles.isEmpty()) "暂未保存任何作业附件" else "当前筛选条件下没有匹配的文件",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (savedFiles.isEmpty()) {
                                    "在「作业」页展开任意包含附件的作业，点击附件右侧「保存到文件」或「保存全部」，文件将持久保存于此并支持离线打开。"
                                } else {
                                    "请尝试调整搜索词或清除课程 / 类型筛选。"
                                },
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            } else {
                item(key = "files_list_card") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        filteredFiles.forEachIndexed { index, file ->
                            val accent = fileTypeAccent(file.fileType)
                            val exists = File(file.localPath).exists()
                            val summary = buildString {
                                append(file.courseName)
                                if (file.taskTitle.isNotBlank()) {
                                    append(" · ")
                                    append(file.taskTitle)
                                }
                                append("\n")
                                append(ChaoxingDetailParser.formatFileSize(file.sizeBytes))
                                append(" · ")
                                append(formatSavedDate(file.savedAt))
                                if (!exists) append(" · 文件已丢失")
                            }

                            ArrowPreference(
                                title = file.fileName,
                                summary = summary,
                                startAction = {
                                    Box(
                                        modifier = Modifier
                                            .padding(end = 12.dp)
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(accent.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (file.fileType == AttachmentFileType.IMAGE && exists) {
                                            LocalFileImageThumbnail(
                                                localPath = file.localPath,
                                                loader = homeworkViewModel.imageLoader,
                                                size = 40.dp
                                            )
                                        } else {
                                            Icon(
                                                imageVector = attachmentIconFor(file.fileType),
                                                contentDescription = file.fileName,
                                                tint = accent,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                },
                                endActions = {
                                    MiuixTagBadge(
                                        text = file.fileType.badge,
                                        accent = accent,
                                        modifier = Modifier.padding(end = 4.dp)
                                    )
                                },
                                onClick = { inspectingFile = file }
                            )
                            if (index < filteredFiles.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // Local File Detail & Actions Dialog (floats above Dock; supports Open Local, Jump to Homework Task, Delete)
    val selected = inspectingFile
    OverlayDialog(
        title = selected?.fileName ?: "文件详情",
        summary = selected?.let {
            "${typeDisplayName(it.fileType)} · ${ChaoxingDetailParser.formatFileSize(it.sizeBytes)}"
        },
        show = selected != null,
        onDismissRequest = { inspectingFile = null }
    ) {
        if (selected != null) {
            val fileExists = File(selected.localPath).exists()
            var previewBitmap by remember(selected.localPath) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(selected.localPath, selected.fileType) {
                if (selected.fileType == AttachmentFileType.IMAGE && fileExists) {
                    previewBitmap = homeworkViewModel.imageLoader.loadLocalFile(selected.localPath, maxDimLimit = 960)
                } else {
                    previewBitmap = null
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                previewBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = selected.fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f))
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    FileMetaRow("所属课程", selected.courseName.ifBlank { "未知课程" })
                    FileMetaRow("所属作业", selected.taskTitle.ifBlank { "未关联作业" })
                    FileMetaRow("保存时间", formatSavedDate(selected.savedAt))
                    FileMetaRow("本地状态", if (fileExists) "已持久化（离线可用）" else "本地文件不存在")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selected.taskKey.isNotBlank()) {
                        TextButton(
                            text = "返回对应作业",
                            onClick = {
                                val targetKey = selected.taskKey
                                inspectingFile = null
                                onNavigateToHomeworkTask(targetKey)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    TextButton(
                        text = "打开文件",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = fileExists,
                        onClick = {
                            inspectingFile = null
                            LocalFileOpener.open(context, selected).onFailure { err ->
                                Toast.makeText(
                                    context,
                                    err.message ?: "未找到可打开此文件的应用",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            inspectingFile = null
                            homeworkViewModel.deleteLocalFile(selected)
                            Toast.makeText(context, "已删除本地文件", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除本地文件",
                        tint = MiuixTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = "从本地删除此文件",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun FileFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val primary = MiuixTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) primary.copy(alpha = 0.16f)
                else MiuixTheme.colorScheme.surfaceContainer
            )
            .border(
                1.dp,
                if (selected) primary else MiuixTheme.colorScheme.dividerLine,
                RoundedCornerShape(50)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.5.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FileMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(modifier = Modifier.size(10.dp))
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatSavedDate(epochMillis: Long): String =
    SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(epochMillis))

private fun typeDisplayName(type: AttachmentFileType): String = when (type) {
    AttachmentFileType.PDF -> "PDF 文档"
    AttachmentFileType.WORD -> "Word 文档"
    AttachmentFileType.EXCEL -> "表格"
    AttachmentFileType.PPT -> "演示文稿"
    AttachmentFileType.IMAGE -> "图像"
    AttachmentFileType.ARCHIVE -> "压缩包"
    AttachmentFileType.AUDIO -> "音频"
    AttachmentFileType.VIDEO -> "视频"
    AttachmentFileType.CODE -> "源码"
    AttachmentFileType.TEXT -> "文本"
    AttachmentFileType.OTHER -> "附件"
}

private fun fileTypeAccent(type: AttachmentFileType): Color = when (type) {
    AttachmentFileType.PDF -> Color(0xFFE53E51)
    AttachmentFileType.WORD -> Color(0xFF3482FF)
    AttachmentFileType.EXCEL -> Color(0xFF24B35B)
    AttachmentFileType.PPT -> Color(0xFFF07C19)
    AttachmentFileType.IMAGE -> Color(0xFF6B5CE7)
    AttachmentFileType.ARCHIVE -> Color(0xFFB56E2E)
    AttachmentFileType.CODE -> Color(0xFF00A39B)
    AttachmentFileType.AUDIO -> Color(0xFFD946EF)
    AttachmentFileType.VIDEO -> Color(0xFFE11D48)
    else -> Color(0xFF64748B)
}

package com.zhixu.app.feature.files

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.CourseAssociationOption
import com.zhixu.app.data.homework.HomeworkCollection
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.LocalFileOpener
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.normalizeCourseLinkKey
import com.zhixu.app.feature.hitokoto.HitokotoTypography
import com.zhixu.app.feature.homework.HomeworkViewModel
import com.zhixu.app.feature.homework.LocalFileImageThumbnail
import com.zhixu.app.feature.homework.attachmentIconFor
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.components.ProgressivePageScaffold
import com.zhixu.app.ui.components.rememberLazyListCollapseProgress
import com.zhixu.app.ui.miuix.MiuixTagBadge
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val FileSortModes = listOf("按更新时间排序", "按名称排序", "按类型排序", "按所属课程排序")
private const val UNLINKED_COURSE_FILTER = "__UNLINKED_COURSE__"
private const val UNLINKED_SUBJECT_FILTER = "__UNLINKED_SUBJECT__"

@Composable
fun FilesScreen(
    homeworkViewModel: HomeworkViewModel,
    courseOptions: List<CourseAssociationOption> = emptyList(),
    initialCourseFilter: String? = null,
    returnCourseTitle: String? = null,
    onConsumeInitialCourseFilter: () -> Unit = {},
    onReturnToCourseDetail: (() -> Unit)? = null,
    onNavigateToHomeworkTask: (taskKey: String) -> Unit,
    onOpenCollectionDetail: (HomeworkCollection) -> Unit = {},
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hitokotoSerifFont by HitokotoTypography.activeFontFamily.collectAsState()
    LaunchedEffect(context) {
        HitokotoTypography.ensureLoaded(context)
    }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)

    val allSavedFiles by homeworkViewModel.localFiles.collectAsState()
    val collections by homeworkViewModel.homeworkCollections.collectAsState()
    val allTasks by homeworkViewModel.tasks.collectAsState()

    // Files inside a Homework Collection are displayed inside their Collection card (never scattered loosely)
    val standaloneFiles = remember(allSavedFiles) {
        allSavedFiles.filter { it.collectionId.isBlank() }
    }
    val homeworkOptions = remember(allTasks) {
        allTasks.map { it.task }.filter { !it.isPreviewDemo && it.title.isNotBlank() }
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var sortIndex by rememberSaveable { mutableIntStateOf(0) }
    var showSortPopup by remember { mutableStateOf(false) }

    var selectedSubjectFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCourseFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTypeWire by rememberSaveable { mutableStateOf<String?>(null) }
    var inspectingFile by remember { mutableStateOf<LocalSavedFile?>(null) }
    var pendingSafUri by remember { mutableStateOf<Uri?>(null) }
    var pendingSafDisplayName by remember { mutableStateOf("") }
    var editingAssocForFile by remember { mutableStateOf<LocalSavedFile?>(null) }
    var deletingFile by remember { mutableStateOf<LocalSavedFile?>(null) }
    var isImportingSaf by remember { mutableStateOf(false) }

    LaunchedEffect(initialCourseFilter) {
        if (!initialCourseFilter.isNullOrBlank()) {
            selectedCourseFilter = initialCourseFilter
            selectedSubjectFilter = null
            onConsumeInitialCourseFilter()
        }
    }

    BackHandler(enabled = returnCourseTitle != null && onReturnToCourseDetail != null) {
        onReturnToCourseDetail?.invoke()
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull().orEmpty().ifBlank {
                uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty().ifBlank { "本地文件" }
            }
            pendingSafUri = uri
            pendingSafDisplayName = displayName
        }
    }

    fun launchSafDocumentPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        runCatching {
            openDocumentLauncher.launch(intent)
        }.onFailure {
            Toast.makeText(context, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    fun resolvedSubjectForFile(file: LocalSavedFile): Subject? {
        file.resolvedSubject?.let { return it }
        if (file.courseName.isNotBlank()) {
            val inferred = SubjectClassifier.classify(file.courseName)
            if (inferred != Subject.OTHER) return inferred
        }
        return null
    }

    fun resolvedSubjectForCollection(col: HomeworkCollection): Subject? {
        col.resolvedSubject?.let { return it }
        if (col.courseName.isNotBlank()) {
            val inferred = SubjectClassifier.classify(col.courseName)
            if (inferred != Subject.OTHER) return inferred
        }
        return null
    }

    val selectedType = selectedTypeWire?.let { AttachmentFileType.fromWire(it) }

    // Available Subjects directly reused from existing Subject taxonomy
    val subjectCounts = remember(collections, standaloneFiles) {
        val counts = LinkedHashMap<Subject, Int>()
        collections.forEach { col ->
            resolvedSubjectForCollection(col)?.let { s -> counts[s] = (counts[s] ?: 0) + 1 }
        }
        standaloneFiles.forEach { f ->
            resolvedSubjectForFile(f)?.let { s -> counts[s] = (counts[s] ?: 0) + 1 }
        }
        counts
    }
    val unlinkedSubjectCount = remember(collections, standaloneFiles) {
        collections.count { resolvedSubjectForCollection(it) == null } +
            standaloneFiles.count { resolvedSubjectForFile(it) == null }
    }

    val availableCourses = remember(collections, standaloneFiles, selectedSubjectFilter) {
        val courses = LinkedHashSet<String>()
        collections.forEach { col ->
            val subj = resolvedSubjectForCollection(col)
            val subjOk = when (selectedSubjectFilter) {
                null -> true
                UNLINKED_SUBJECT_FILTER -> subj == null
                else -> subj?.code == selectedSubjectFilter
            }
            if (subjOk && col.courseName.isNotBlank()) courses.add(col.courseName)
        }
        standaloneFiles.forEach { f ->
            val subj = resolvedSubjectForFile(f)
            val subjOk = when (selectedSubjectFilter) {
                null -> true
                UNLINKED_SUBJECT_FILTER -> subj == null
                else -> subj?.code == selectedSubjectFilter
            }
            if (subjOk && f.courseName.isNotBlank()) courses.add(f.courseName)
        }
        courses.sorted()
    }

    val hasUnlinkedCourse = remember(collections, standaloneFiles) {
        collections.any { it.courseName.isBlank() } || standaloneFiles.any { it.courseName.isBlank() }
    }

    val availableTypes = remember(collections, standaloneFiles) {
        val types = LinkedHashSet<AttachmentFileType>()
        collections.forEach { col ->
            col.attachmentTypes.forEach { types.add(it) }
            if (col.totalPageCount > 0) types.add(AttachmentFileType.IMAGE)
        }
        standaloneFiles.forEach { types.add(it.fileType) }
        types.sortedBy { it.ordinal }
    }

    val filteredCollections = remember(
        collections,
        searchQuery,
        sortIndex,
        selectedSubjectFilter,
        selectedCourseFilter,
        selectedType
    ) {
        val filterCourseKey = if (selectedCourseFilter != null && selectedCourseFilter != UNLINKED_COURSE_FILTER) {
            normalizeCourseLinkKey(selectedCourseFilter)
        } else {
            ""
        }
        collections.filter { col ->
            val subj = resolvedSubjectForCollection(col)
            val matchSubject = when (selectedSubjectFilter) {
                null -> true
                UNLINKED_SUBJECT_FILTER -> subj == null
                else -> subj?.code == selectedSubjectFilter
            }
            val matchCourse = when (selectedCourseFilter) {
                null -> true
                UNLINKED_COURSE_FILTER -> col.courseName.isBlank()
                else -> col.courseName == selectedCourseFilter ||
                    (filterCourseKey.isNotEmpty() && col.effectiveCourseKey == filterCourseKey)
            }
            val matchType = selectedType == null ||
                selectedType in col.attachmentTypes ||
                (selectedType == AttachmentFileType.IMAGE && col.totalPageCount > 0)
            val matchQuery = searchQuery.isBlank() ||
                col.homeworkTitle.contains(searchQuery, ignoreCase = true) ||
                col.courseName.contains(searchQuery, ignoreCase = true) ||
                (subj?.label?.contains(searchQuery, ignoreCase = true) == true) ||
                col.attachments.any { it.originalFileName.contains(searchQuery, ignoreCase = true) }
            matchSubject && matchCourse && matchType && matchQuery
        }.let { list ->
            when (sortIndex) {
                1 -> list.sortedBy { it.homeworkTitle.lowercase() }
                3 -> list.sortedWith(compareBy({ it.courseName.ifBlank { "\uFFFF" } }, { -it.updatedAt }))
                else -> list.sortedByDescending { it.updatedAt }
            }
        }
    }

    val filteredStandaloneFiles = remember(
        standaloneFiles,
        searchQuery,
        sortIndex,
        selectedSubjectFilter,
        selectedCourseFilter,
        selectedType
    ) {
        val filterCourseKey = if (selectedCourseFilter != null && selectedCourseFilter != UNLINKED_COURSE_FILTER) {
            normalizeCourseLinkKey(selectedCourseFilter)
        } else {
            ""
        }
        standaloneFiles.filter { f ->
            val subj = resolvedSubjectForFile(f)
            val matchSubject = when (selectedSubjectFilter) {
                null -> true
                UNLINKED_SUBJECT_FILTER -> subj == null
                else -> subj?.code == selectedSubjectFilter
            }
            val matchCourse = when (selectedCourseFilter) {
                null -> true
                UNLINKED_COURSE_FILTER -> f.courseName.isBlank()
                else -> f.courseName == selectedCourseFilter ||
                    (filterCourseKey.isNotEmpty() && f.effectiveCourseKey == filterCourseKey)
            }
            val matchType = selectedType == null || f.fileType == selectedType
            val matchQuery = searchQuery.isBlank() ||
                f.fileName.contains(searchQuery, ignoreCase = true) ||
                f.originalFileName.contains(searchQuery, ignoreCase = true) ||
                f.courseName.contains(searchQuery, ignoreCase = true) ||
                f.taskTitle.contains(searchQuery, ignoreCase = true) ||
                (subj?.label?.contains(searchQuery, ignoreCase = true) == true) ||
                f.fileType.badge.contains(searchQuery, ignoreCase = true)
            matchSubject && matchCourse && matchType && matchQuery
        }.let { list ->
            when (sortIndex) {
                1 -> list.sortedBy { it.fileName.lowercase() }
                2 -> list.sortedBy { it.fileType.ordinal }
                3 -> list.sortedWith(compareBy({ it.courseName.ifBlank { "\uFFFF" } }, { -it.savedAt }))
                else -> list.sortedByDescending { it.savedAt }
            }
        }
    }

    val totalBytes = remember(collections, standaloneFiles) {
        collections.sumOf { it.totalSizeBytes } + standaloneFiles.sumOf { it.sizeBytes }
    }
    val subtitleText = if (collections.isEmpty() && standaloneFiles.isEmpty()) {
        "支持作业合集归档、按科目分类与本地文件关联"
    } else {
        "作业合集 ${collections.size} · 本地/其他文件 ${standaloneFiles.size}"
    }

    ProgressivePageScaffold(
        title = "文件",
        subtitle = subtitleText,
        collapseProgress = collapseProgress,
        actions = {
            IconButton(
                onClick = { launchSafDocumentPicker() },
                minWidth = 34.dp,
                minHeight = 34.dp
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "添加本地文件",
                    tint = MiuixTheme.colorScheme.primary
                )
            }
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

            if (returnCourseTitle != null && onReturnToCourseDetail != null) {
                item(key = "files_return_course_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .border(
                                0.75.dp,
                                MiuixTheme.colorScheme.primary.copy(alpha = 0.35f),
                                RoundedCornerShape(12.dp)
                            )
                            .clickable(onClick = onReturnToCourseDetail)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回原课程",
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "返回课程「$returnCourseTitle」详情",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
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
                            label = "搜索作业合集、文件名、科目或课程",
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

            // Storage summary & quick add local file
            item(key = "storage_card") {
                val capacityCap = 1024L * 1024L * 1024L
                val ratio = (totalBytes.toFloat() / capacityCap.toFloat()).coerceIn(
                    if (totalBytes > 0L) 0.03f else 0f,
                    1f
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(15.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "科目资料库与作业合集",
                                    style = MiuixTheme.textStyles.headline1,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${collections.size} 个作业合集 · ${standaloneFiles.size} 份本地文件 · ${subjectCounts.size} 个科目",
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
                        Button(
                            onClick = { launchSafDocumentPicker() },
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            minHeight = 42.dp,
                            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "添加本地文件",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Subject Classification Strip (directly reuses existing Subject taxonomy!)
            if (subjectCounts.isNotEmpty() || unlinkedSubjectCount > 0) {
                item(key = "files_subject_filters") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            FileFilterChip(
                                label = "全部科目",
                                selected = selectedSubjectFilter == null,
                                onClick = {
                                    selectedSubjectFilter = null
                                    selectedCourseFilter = null
                                }
                            )
                            subjectCounts.entries.sortedBy { it.key.ordinal }.forEach { (subj, cnt) ->
                                FileFilterChip(
                                    label = "${subj.label} ($cnt)",
                                    selected = selectedSubjectFilter == subj.code,
                                    onClick = {
                                        selectedSubjectFilter = if (selectedSubjectFilter == subj.code) null else subj.code
                                        selectedCourseFilter = null
                                    }
                                )
                            }
                            if (unlinkedSubjectCount > 0) {
                                FileFilterChip(
                                    label = "未关联科目 ($unlinkedSubjectCount)",
                                    selected = selectedSubjectFilter == UNLINKED_SUBJECT_FILTER,
                                    onClick = {
                                        selectedSubjectFilter = if (selectedSubjectFilter == UNLINKED_SUBJECT_FILTER) null else UNLINKED_SUBJECT_FILTER
                                        selectedCourseFilter = null
                                    }
                                )
                            }
                        }

                        // Course chips contextual to selected Subject
                        if (availableCourses.isNotEmpty() || hasUnlinkedCourse) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                FileFilterChip(
                                    label = "全部课程",
                                    selected = selectedCourseFilter == null,
                                    onClick = { selectedCourseFilter = null }
                                )
                                availableCourses.forEach { course ->
                                    FileFilterChip(
                                        label = course,
                                        selected = selectedCourseFilter == course,
                                        onClick = {
                                            selectedCourseFilter = if (selectedCourseFilter == course) null else course
                                        }
                                    )
                                }
                                if (hasUnlinkedCourse) {
                                    FileFilterChip(
                                        label = "未关联课程",
                                        selected = selectedCourseFilter == UNLINKED_COURSE_FILTER,
                                        onClick = {
                                            selectedCourseFilter = if (selectedCourseFilter == UNLINKED_COURSE_FILTER) null else UNLINKED_COURSE_FILTER
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // File Type Filter Chips
            if (availableTypes.isNotEmpty()) {
                item(key = "files_type_filters") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        FileFilterChip(
                            label = "全部类型",
                            selected = selectedType == null,
                            onClick = { selectedTypeWire = null }
                        )
                        availableTypes.forEach { t ->
                            FileFilterChip(
                                label = typeDisplayName(t),
                                selected = selectedType == t,
                                onClick = { selectedTypeWire = if (selectedType == t) null else t.wire }
                            )
                        }
                    }
                }
            }

            // Section 1: Homework Collections
            if (filteredCollections.isNotEmpty()) {
                item(key = "collections_section_title") {
                    SmallTitle(
                        text = "作业附件合集 (${filteredCollections.size})",
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    )
                }

                item(key = "collections_card_list") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        filteredCollections.forEachIndexed { idx, col ->
                            val subj = resolvedSubjectForCollection(col)
                            val coverPath = col.coverPage?.localPath.orEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenCollectionDetail(col) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (coverPath.isNotBlank()) {
                                        LocalFileImageThumbnail(
                                            localPath = coverPath,
                                            contentUri = "",
                                            loader = homeworkViewModel.imageLoader,
                                            size = 50.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.CollectionsBookmark,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = col.homeworkTitle,
                                        fontFamily = hitokotoSerifFont,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        MiuixTagBadge(
                                            text = subj?.label ?: "未关联科目",
                                            accent = MiuixTheme.colorScheme.primary
                                        )
                                        if (col.courseName.isNotBlank()) {
                                            Text(
                                                text = col.courseName,
                                                fontSize = 11.5.sp,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${col.attachmentCount} 个附件 · 共 ${col.totalPageCount} 页预览图 · ${formatSavedDate(col.updatedAt)}",
                                        fontSize = 11.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                MiuixTagBadge(
                                    text = "合集",
                                    accent = Color(0xFF6E5CE6)
                                )
                            }
                            if (idx < filteredCollections.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                }
            }

            // Section 2: Standalone Local Files & Uncategorized Files
            item(key = "files_list_title") {
                SmallTitle(
                    text = "本地与其他文件 (${filteredStandaloneFiles.size})",
                    insideMargin = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                )
            }

            if (filteredCollections.isEmpty() && filteredStandaloneFiles.isEmpty()) {
                item(key = "files_empty_card") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(22.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (collections.isEmpty() && standaloneFiles.isEmpty()) "暂未添加或保存任何文件" else "当前筛选条件下没有匹配的文件或合集",
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (collections.isEmpty() && standaloneFiles.isEmpty()) {
                                    "在「作业」页保存附件预览图时会自动按作业归入独立合集；点击上方按钮也可导入本地文件并关联科目、课程或作业。"
                                } else {
                                    "请尝试调整搜索词或清除科目 / 课程 / 类型筛选。"
                                },
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }
            } else if (filteredStandaloneFiles.isEmpty()) {
                item(key = "files_standalone_empty") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp)
                    ) {
                        Text(
                            text = "当前筛选下暂无独立本地文件（已保存的作业预览图均已归入上方作业合集）。",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }
            } else {
                item(key = "files_list_card") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        filteredStandaloneFiles.forEachIndexed { index, file ->
                            val accent = fileTypeAccent(file.fileType)
                            val subj = resolvedSubjectForFile(file)
                            val accessible = remember(file.localFileId, file.localPath, file.contentUri) {
                                LocalFileOpener.isAccessible(context, file)
                            }
                            val summary = buildString {
                                append(subj?.label ?: "未关联科目")
                                append(" · ")
                                append(file.courseName.ifBlank { "未关联课程" })
                                if (file.taskTitle.isNotBlank()) {
                                    append(" · ")
                                    append(file.taskTitle)
                                }
                                append("\n")
                                if (file.sizeBytes > 0L) {
                                    append(ChaoxingDetailParser.formatFileSize(file.sizeBytes))
                                    append(" · ")
                                }
                                append(formatSavedDate(file.savedAt))
                                if (!accessible) append(" · 无法访问")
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
                                        if (file.fileType == AttachmentFileType.IMAGE && accessible) {
                                            LocalFileImageThumbnail(
                                                localPath = file.localPath,
                                                contentUri = file.contentUri,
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
                                        text = if (file.isPreviewImage) "预览图" else file.fileType.badge,
                                        accent = accent,
                                        modifier = Modifier.padding(end = 4.dp)
                                    )
                                },
                                onClick = { inspectingFile = file }
                            )
                            if (index < filteredStandaloneFiles.lastIndex) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // 1. Add Local SAF File -> Subject / Course / Homework Association Picker Dialog
    val activeSafUri = pendingSafUri
    if (activeSafUri != null) {
        FileAssociationPickerDialog(
            title = "添加本地文件",
            subtitle = pendingSafDisplayName.ifBlank { "可关联科目、课程或具体作业（不复制原文件）" },
            courseOptions = courseOptions,
            homeworkOptions = homeworkOptions,
            initialSubjectCode = "",
            initialCourseName = returnCourseTitle.orEmpty(),
            initialTaskKey = "",
            busy = isImportingSaf,
            onDismiss = {
                if (!isImportingSaf) {
                    pendingSafUri = null
                    pendingSafDisplayName = ""
                }
            },
            onConfirm = { chosenSubject, chosenCourse, chosenTask ->
                if (isImportingSaf) return@FileAssociationPickerDialog
                isImportingSaf = true
                scope.launch {
                    val res = homeworkViewModel.addLocalSafFile(
                        context = context,
                        uri = activeSafUri,
                        course = chosenCourse,
                        subjectCode = chosenSubject,
                        homeworkTaskKey = chosenTask?.key.orEmpty(),
                        homeworkTaskTitle = chosenTask?.title.orEmpty()
                    )
                    isImportingSaf = false
                    pendingSafUri = null
                    pendingSafDisplayName = ""
                    res.onSuccess { (_, existed) ->
                        val msg = if (existed) "文件已存在，已更新关联信息" else "已添加本地文件（未重复复制原文件）"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "添加本地文件失败", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    // 2. Edit Subject / Course / Homework Association Dialog for Existing File
    val editingTarget = editingAssocForFile
    if (editingTarget != null) {
        FileAssociationPickerDialog(
            title = "修改文件关联",
            subtitle = editingTarget.fileName,
            courseOptions = courseOptions,
            homeworkOptions = homeworkOptions,
            initialSubjectCode = editingTarget.subjectCode,
            initialCourseName = editingTarget.courseName,
            initialTaskKey = editingTarget.taskKey,
            busy = false,
            onDismiss = { editingAssocForFile = null },
            onConfirm = { chosenSubject, chosenCourse, chosenTask ->
                homeworkViewModel.updateLocalFileAssociations(
                    localFileId = editingTarget.localFileId,
                    course = chosenCourse,
                    subjectCode = chosenSubject,
                    homeworkTaskKey = chosenTask?.key.orEmpty(),
                    homeworkTaskTitle = chosenTask?.title.orEmpty()
                )
                editingAssocForFile = null
                inspectingFile = inspectingFile?.takeIf { it.localFileId == editingTarget.localFileId }?.copy(
                    courseId = chosenCourse?.courseId.orEmpty(),
                    courseName = chosenCourse?.courseName.orEmpty(),
                    linkedCourseKey = normalizeCourseLinkKey(chosenCourse?.courseName),
                    subjectCode = chosenSubject,
                    taskKey = chosenTask?.key.orEmpty(),
                    taskTitle = chosenTask?.title.orEmpty()
                )
                Toast.makeText(context, "已更新科目与课程关联", Toast.LENGTH_SHORT).show()
            }
        )
    }

    // 3. File Detail & Actions Dialog
    val selected = inspectingFile
    OverlayDialog(
        title = selected?.fileName ?: "文件详情",
        summary = selected?.let {
            listOfNotNull(
                it.fileOrigin.label,
                typeDisplayName(it.fileType),
                it.sizeBytes.takeIf { s -> s > 0L }?.let { s -> ChaoxingDetailParser.formatFileSize(s) }
            ).joinToString(" · ")
        },
        show = selected != null,
        onDismissRequest = { inspectingFile = null }
    ) {
        if (selected != null) {
            val fileAccessible = remember(selected.localFileId, selected.localPath, selected.contentUri) {
                LocalFileOpener.isAccessible(context, selected)
            }
            val fileSubj = resolvedSubjectForFile(selected)
            var previewBitmap by remember(selected.localFileId, selected.localPath, selected.contentUri) {
                mutableStateOf<ImageBitmap?>(null)
            }
            LaunchedEffect(selected.localFileId, selected.localPath, selected.contentUri, selected.fileType) {
                if (selected.fileType == AttachmentFileType.IMAGE && fileAccessible) {
                    previewBitmap = homeworkViewModel.imageLoader.loadSavedFile(context, selected, maxDimLimit = 960)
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
                    FileMetaRow("所属科目", fileSubj?.label ?: "未关联科目")
                    FileMetaRow("所属课程", selected.courseName.ifBlank { "未关联课程" })
                    FileMetaRow("来源作业", selected.taskTitle.ifBlank { "未关联具体作业" })
                    FileMetaRow("文件来源", selected.fileOrigin.label)
                    FileMetaRow("添加时间", formatSavedDate(selected.savedAt))
                    FileMetaRow(
                        "访问状态",
                        when {
                            fileAccessible && selected.isSafDocument -> "已持久授权（不复制原文件）"
                            fileAccessible -> "已保存在应用内（离线可用）"
                            selected.isSafDocument -> "URI 授权已失效或原文件被移动"
                            else -> "本地文件不存在"
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        text = "修改关联",
                        onClick = { editingAssocForFile = selected },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "打开文件",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = fileAccessible,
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

                if (selected.taskKey.isNotBlank()) {
                    TextButton(
                        text = "返回对应作业详情",
                        onClick = {
                            val targetKey = selected.taskKey
                            inspectingFile = null
                            onNavigateToHomeworkTask(targetKey)
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            deletingFile = selected
                            inspectingFile = null
                        }
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除文件",
                        tint = MiuixTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = "移除 / 删除此文件",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.error
                    )
                }
            }
        }
    }

    // 4. Explicit Delete Confirmation Dialog (strictly distinguishes app record vs device source file)
    val delTarget = deletingFile
    OverlayDialog(
        title = "移除或删除文件",
        summary = delTarget?.fileName.orEmpty(),
        show = delTarget != null,
        onDismissRequest = { deletingFile = null }
    ) {
        if (delTarget != null) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (delTarget.isSafDocument) {
                        "此文件来自设备本地存储。推荐选择「仅移除应用内记录」，不会删除您设备中的原始文件；仅在您明确确认时才会尝试删除设备原文件。"
                    } else {
                        "此文件保存在应用私有目录中。您可以仅移除列表记录，或同时删除本地文件。"
                    },
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )

                TextButton(
                    text = if (delTarget.isSafDocument) "仅移除应用内记录（保留原文件）" else "仅移除列表记录",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        deletingFile = null
                        homeworkViewModel.removeLocalFileRecordOnly(context, delTarget)
                        Toast.makeText(context, "已移除应用内记录（未删除原文件）", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                TextButton(
                    text = if (delTarget.isSafDocument) "同时删除设备原始文件（不可恢复）" else "删除记录及应用内文件",
                    colors = ButtonDefaults.textButtonColors(
                        color = MiuixTheme.colorScheme.errorContainer,
                        textColor = MiuixTheme.colorScheme.error
                    ),
                    onClick = {
                        deletingFile = null
                        homeworkViewModel.deleteLocalFileWithSource(context, delTarget) { _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun FileAssociationPickerDialog(
    title: String,
    subtitle: String,
    courseOptions: List<CourseAssociationOption>,
    homeworkOptions: List<HomeworkTask>,
    initialSubjectCode: String,
    initialCourseName: String,
    initialTaskKey: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (subjectCode: String, course: CourseAssociationOption?, task: HomeworkTask?) -> Unit
) {
    var selectedSubjectCode by remember(initialSubjectCode) { mutableStateOf(initialSubjectCode) }
    var selectedCourse by remember(initialCourseName, courseOptions) {
        val k = normalizeCourseLinkKey(initialCourseName)
        mutableStateOf(if (k.isNotEmpty()) courseOptions.firstOrNull { it.matchKey == k } else null)
    }
    var selectedTask by remember(initialTaskKey, homeworkOptions) {
        mutableStateOf(if (initialTaskKey.isNotBlank()) homeworkOptions.firstOrNull { it.key == initialTaskKey } else null)
    }

    OverlayDialog(
        title = title,
        summary = subtitle,
        show = true,
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "1. 所属科目（可选）",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FileFilterChip(
                    label = "未关联科目",
                    selected = selectedSubjectCode.isBlank(),
                    onClick = { selectedSubjectCode = "" }
                )
                Subject.entries.forEach { subj ->
                    FileFilterChip(
                        label = subj.label,
                        selected = selectedSubjectCode == subj.code,
                        onClick = { selectedSubjectCode = subj.code }
                    )
                }
            }

            Text(
                text = "2. 所属课程（可选）",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                CourseChoiceRow(
                    title = "暂不关联课程",
                    selected = selectedCourse == null,
                    enabled = !busy,
                    onClick = { selectedCourse = null }
                )
                courseOptions.take(20).forEach { opt ->
                    CourseChoiceRow(
                        title = opt.courseName,
                        selected = selectedCourse?.matchKey == opt.matchKey,
                        enabled = !busy,
                        onClick = {
                            selectedCourse = opt
                            if (selectedSubjectCode.isBlank()) {
                                selectedSubjectCode = opt.subjectCode.ifBlank {
                                    SubjectClassifier.classify(opt.courseName).code
                                }
                            }
                        }
                    )
                }
            }

            if (homeworkOptions.isNotEmpty()) {
                Text(
                    text = "3. 关联作业（可选）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    CourseChoiceRow(
                        title = "暂不关联具体作业",
                        selected = selectedTask == null,
                        enabled = !busy,
                        onClick = { selectedTask = null }
                    )
                    val matchingTasks = if (selectedCourse != null) {
                        homeworkOptions.filter {
                            normalizeCourseLinkKey(it.courseName) == selectedCourse?.matchKey
                        }.ifEmpty { homeworkOptions.take(10) }
                    } else {
                        homeworkOptions.take(10)
                    }
                    matchingTasks.forEach { task ->
                        CourseChoiceRow(
                            title = "${task.title}（${task.courseName.ifBlank { task.subject.label }}）",
                            selected = selectedTask?.key == task.key,
                            enabled = !busy,
                            onClick = {
                                selectedTask = task
                                if (selectedSubjectCode.isBlank()) {
                                    selectedSubjectCode = task.subject.code
                                }
                                if (selectedCourse == null && task.courseName.isNotBlank()) {
                                    selectedCourse = courseOptions.firstOrNull {
                                        it.matchKey == normalizeCourseLinkKey(task.courseName)
                                    } ?: CourseAssociationOption(task.courseId, task.courseName, task.subject.code)
                                }
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    text = "取消",
                    enabled = !busy,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    text = if (busy) "保存中…" else "确认保存",
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onConfirm(selectedSubjectCode, selectedCourse, selectedTask) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun CourseChoiceRow(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = Icons.Rounded.Link,
                contentDescription = null,
                tint = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = title,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已选中",
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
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

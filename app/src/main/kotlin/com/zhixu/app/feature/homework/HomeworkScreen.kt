/*
 * Chaoxing (学习通) Homework Board adapted from xuexitong-tool
 * (https://github.com/roninVW/xuexitong-tool, Copyright (c) 2026 roninVW, MIT License).
 * Exam fetching is strictly disabled; supports work-only sync, attachment capsules,
 * active download to Files, and smooth in-card expandable question/attachment details.
 */
package com.zhixu.app.feature.homework

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.homework.CollectionAttachmentItem
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkCollection
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.LocalFileOpener
import com.zhixu.app.data.homework.ResolveOpenUrlOutcome
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.feature.hitokoto.LocalIsActivePage
import com.zhixu.app.feature.homework.geometric.GeometricHomeworkCard
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyle
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyleStore
import com.zhixu.app.ui.components.CollapsingTitleDefaults
import com.zhixu.app.ui.components.ProgressivePageScaffold
import com.zhixu.app.ui.components.rememberLazyListCollapseProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val BoardTypeTabs = listOf("作业", "考试")
private val HomeworkStyleSwitchEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
private val HomeworkPullRefreshTexts = listOf("下拉刷新", "松手立即刷新", "正在刷新…", "已刷新")

@Composable
fun HomeworkScreen(
    viewModel: HomeworkViewModel,
    onOpenAttachmentDocumentReader: ((HomeworkCollection, CollectionAttachmentItem) -> Unit)? = null,
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState = LocalAppState.current
    val isActivePage = LocalIsActivePage.current
    val tokens = rememberHomeworkBoardTokens(dark = appState.isDarkTheme)

    val allTasks by viewModel.tasks.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val localFiles by viewModel.localFiles.collectAsState()
    val homeworkCollections by viewModel.homeworkCollections.collectAsState()
    val downloadStates by viewModel.downloadStates.collectAsState()
    val refreshState by viewModel.refreshState.collectAsState()
    val activeStatusTransitions by viewModel.activeStatusTransitions.collectAsState()
    val pinnedTransitionKeys by viewModel.pinnedTransitionTaskKeys.collectAsState()

    remember(context) { HomeworkCardStyleStore.ensureInitialized(context) }
    val cardStyle by HomeworkCardStyleStore.styleState.collectAsState()

    // Reset filter to 「未完成」 strictly on every entry into the Homework page; cancel queued transitions on exit
    var wasActivePage by remember { mutableStateOf(false) }
    LaunchedEffect(isActivePage) {
        if (isActivePage && !wasActivePage) {
            viewModel.onEnterHomeworkPage()
        } else if (!isActivePage && wasActivePage) {
            viewModel.cancelStatusTransitions()
        }
        wasActivePage = isActivePage
    }

    LaunchedEffect(cardStyle) {
        if (cardStyle != HomeworkCardStyle.GEOMETRIC) {
            viewModel.cancelStatusTransitions()
        }
    }

    val listState = rememberLazyListState()
    val collapseProgress = rememberLazyListCollapseProgress(listState)

    // Live 30s clock so countdown highlighters and secondary expiration stay accurate
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val selectedTypeTab = uiState.selectedTypeTab
    val selectedStatus = uiState.selectedStatus
    val selectedSubject = uiState.selectedSubject
    val expandedTaskKey = uiState.expandedTaskKey
    val hasActiveFilter = selectedStatus != null || selectedSubject != null

    var previewAttachmentPair by remember { mutableStateOf<Pair<HomeworkTask, HomeworkAttachment>?>(null) }
    var openingTaskKey by remember { mutableStateOf<String?>(null) }
    var openUrlFailureState by remember { mutableStateOf<Pair<HomeworkTask, String>?>(null) }

    fun launchFreshHomeworkPage(task: HomeworkTask) {
        if (openingTaskKey == task.key) return
        openingTaskKey = task.key
        openUrlFailureState = null
        scope.launch {
            try {
                when (val outcome = viewModel.resolveOpenUrlResult(task.key)) {
                    is ResolveOpenUrlOutcome.Ready -> {
                        ChaoxingWebActivity.open(
                            context = context,
                            url = outcome.url,
                            title = task.title,
                            taskKey = task.key,
                            taskTitle = task.title,
                            courseId = task.courseId,
                            courseName = task.courseName,
                            subjectCode = task.subject.code
                        )
                    }
                    is ResolveOpenUrlOutcome.AuthRequired -> {
                        Toast.makeText(context, outcome.message, Toast.LENGTH_SHORT).show()
                        viewModel.setShowLoginSheet(true)
                    }
                    is ResolveOpenUrlOutcome.Incomplete -> {
                        openUrlFailureState = task to outcome.message
                    }
                }
            } finally {
                openingTaskKey = null
            }
        }
    }

    val workTasks = remember(allTasks) { allTasks.filter { it.task.type == TaskType.WORK } }
    val examTasks = remember(allTasks) { allTasks.filter { it.task.type == TaskType.EXAM } }
    val activeTypeList = if (selectedTypeTab == 0) workTasks else examTasks
    val isExamTab = selectedTypeTab == 1
    val activeSyncError = if (isExamTab) uiState.examSyncError else uiState.workSyncError
    val activeTabSyncing = if (isExamTab) uiState.syncingExams else uiState.syncingWorks

    val activeStatusCounts = remember(activeTypeList, nowMillis) {
        activeTypeList.groupingBy { TaskBuckets.effectiveStatus(it.task, nowMillis) }.eachCount()
    }

    val filteredSorted = remember(activeTypeList, selectedStatus, selectedSubject, nowMillis, pinnedTransitionKeys) {
        TaskBuckets.sortForBoard(
            activeTypeList.filter { entry ->
                val effStatus = TaskBuckets.effectiveStatus(entry.task, nowMillis)
                val statusOk = selectedStatus == null ||
                    effStatus == selectedStatus ||
                    entry.task.key in pinnedTransitionKeys
                val subjectOk = selectedSubject == null || entry.task.subject == selectedSubject
                statusOk && subjectOk
            },
            nowMillis = nowMillis
        )
    }

    val groupedBySubject = remember(filteredSorted) {
        filteredSorted
            .groupBy { it.task.subject }
            .entries
            .sortedBy { it.key.ordinal }
    }

    val orderedVisibleKeys = remember(groupedBySubject) {
        groupedBySubject.flatMap { it.value }.map { it.task.key }
    }
    LaunchedEffect(orderedVisibleKeys) {
        viewModel.updateVisibleTaskKeysOrder(orderedVisibleKeys)
    }

    // When navigated from Files page to a specific taskKey, smoothly scroll to it
    LaunchedEffect(expandedTaskKey, groupedBySubject) {
        if (expandedTaskKey != null) {
            val flatKeys = buildList {
                add("hw_title_slot_spacer")
                add("hw_type_switcher")
                if (hasActiveFilter) add("hw_active_filters")
                if (uiState.needLogin || !activeSyncError.isNullOrBlank() || uiState.statusMessage.isNotBlank() || uiState.isShowingPreviewDemo) {
                    add("hw_status_banner")
                }
                groupedBySubject.forEach { (subject, items) ->
                    add("subj_header_${subject.code}")
                    items.forEach { add(it.task.key) }
                }
            }
            val targetIdx = flatKeys.indexOf(expandedTaskKey)
            if (targetIdx >= 0) {
                listState.animateScrollToItem(targetIdx)
            }
        }
    }

    val todoCount = activeStatusCounts[TaskStatus.TODO] ?: 0
    val subtitleText = when {
        uiState.syncing && uiState.syncStep.isNotBlank() -> uiState.syncStep
        isExamTab && examTasks.isEmpty() -> if (uiState.isLoggedIn) "暂无学习通考试" else "点击右上角登录学习通"
        isExamTab && uiState.isShowingPreviewDemo -> "待考 $todoCount 项 · 离线示例（登录后同步）"
        isExamTab -> "待考 $todoCount 项 · 共 ${examTasks.size} 项考试"
        workTasks.isEmpty() -> if (uiState.isLoggedIn) "暂无学习通作业" else "点击右上角登录学习通"
        uiState.isShowingPreviewDemo -> "待办 $todoCount 项 · 离线示例（登录后同步）"
        else -> "待办 $todoCount 项 · 共 ${workTasks.size} 项作业"
    }

    val syncTransition = rememberInfiniteTransition(label = "SyncSpin")
    val syncAngle by syncTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "SyncAngle"
    )

    Box(modifier = modifier.fillMaxSize()) {
        ProgressivePageScaffold(
            title = "作业",
            subtitle = subtitleText,
            collapseProgress = collapseProgress,
            actions = {
                Box {
                    IconButton(
                        onClick = { viewModel.setShowFilterSheet(true) },
                        holdDownState = uiState.showFilterSheet,
                        minWidth = 34.dp,
                        minHeight = 34.dp
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FilterList,
                            contentDescription = "筛选",
                            tint = if (hasActiveFilter) tokens.accent else MiuixTheme.colorScheme.onSurface
                        )
                    }
                    if (hasActiveFilter) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 6.dp, end = 6.dp)
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(tokens.accent)
                        )
                    }
                }

                IconButton(
                    onClick = {
                        if (uiState.isLoggedIn) viewModel.syncNow() else viewModel.setShowLoginSheet(true)
                    },
                    minWidth = 34.dp,
                    minHeight = 34.dp
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sync,
                        contentDescription = "同步学习通作业",
                        tint = if (uiState.syncing) tokens.accent else MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.graphicsLayer {
                            if (uiState.syncing) rotationZ = syncAngle
                        }
                    )
                }

                IconButton(
                    onClick = { viewModel.setShowLoginSheet(true) },
                    holdDownState = uiState.showLoginSheet,
                    minWidth = 34.dp,
                    minHeight = 34.dp
                ) {
                    Icon(
                        imageVector = if (uiState.isLoggedIn) Icons.Rounded.AccountCircle else Icons.AutoMirrored.Rounded.Login,
                        contentDescription = "学习通账号",
                        tint = if (uiState.isLoggedIn) tokens.statusGraded else MiuixTheme.colorScheme.onSurface
                    )
                }
            }
        ) { topBarInset ->
            val pullToRefreshState = rememberPullToRefreshState()
            PullToRefresh(
                isRefreshing = refreshState.isPullRefreshing,
                onRefresh = {
                    if (uiState.isLoggedIn) {
                        viewModel.pullToRefreshActiveTab()
                    } else {
                        viewModel.setShowLoginSheet(true)
                    }
                },
                pullToRefreshState = pullToRefreshState,
                contentPadding = PaddingValues(top = topBarInset),
                refreshTexts = HomeworkPullRefreshTexts,
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = topBarInset,
                        bottom = dockBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                item(key = "hw_title_slot_spacer") {
                    Spacer(modifier = Modifier.height(CollapsingTitleDefaults.LargeTitleSlotHeight))
                }

                // Compact Type Switcher (作业 / 考试) — both pipelines sync and retry independently
                item(key = "hw_type_switcher") {
                    TabRowWithContour(
                        tabs = BoardTypeTabs,
                        selectedTabIndex = selectedTypeTab,
                        onTabSelected = { viewModel.setTypeTab(it) }
                    )
                }

                // Active filter pills bar (works & exams)
                if (hasActiveFilter) {
                    item(key = "hw_active_filters") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            selectedStatus?.let { st ->
                                ActiveFilterChip(
                                    text = statusDisplayLabel(st),
                                    tokens = tokens,
                                    onClear = { viewModel.setSelectedStatus(null) }
                                )
                            }
                            selectedSubject?.let { sub ->
                                ActiveFilterChip(
                                    text = sub.label,
                                    tokens = tokens,
                                    onClear = { viewModel.setSelectedSubject(null) }
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "查看全部",
                                fontSize = 11.5.sp,
                                color = tokens.accent,
                                modifier = Modifier
                                    .clickable { viewModel.resetFilters() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                // Contextual auth / independent work or exam error / preview banner
                val showStatusBanner = uiState.needLogin ||
                    !activeSyncError.isNullOrBlank() ||
                    uiState.statusMessage.isNotBlank() ||
                    uiState.isShowingPreviewDemo
                if (showStatusBanner) {
                    item(key = "hw_status_banner") {
                        val isErrorBanner = !activeSyncError.isNullOrBlank()
                        val bannerBg = if (isErrorBanner) {
                            tokens.statusExpired.copy(alpha = if (tokens.dark) 0.18f else 0.11f)
                        } else {
                            tokens.accentSoft
                        }
                        val bannerBorder = if (isErrorBanner) {
                            tokens.statusExpired.copy(alpha = 0.35f)
                        } else {
                            tokens.accent.copy(alpha = 0.25f)
                        }
                        val bannerActionColor = if (isErrorBanner) tokens.statusExpired else tokens.accent
                        val bannerText = when {
                            isErrorBanner -> activeSyncError.orEmpty()
                            uiState.statusMessage.isNotBlank() -> uiState.statusMessage
                            uiState.isShowingPreviewDemo -> if (isExamTab) {
                                "当前展示离线示例考试，登录学习通后将自动同步全部课程考试"
                            } else {
                                "当前展示离线演示数据，登录学习通后将自动同步全部课程作业与考试"
                            }
                            else -> "请登录学习通账号以同步真实作业与考试"
                        }
                        val bannerActionLabel = when {
                            !uiState.isLoggedIn || uiState.needLogin -> "去登录"
                            activeTabSyncing -> "同步中…"
                            isErrorBanner -> "重试"
                            else -> "立即同步"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(bannerBg)
                                .border(0.75.dp, bannerBorder, RoundedCornerShape(10.dp))
                                .clickable(enabled = !activeTabSyncing) {
                                    when {
                                        !uiState.isLoggedIn || uiState.needLogin -> viewModel.setShowLoginSheet(true)
                                        isErrorBanner && isExamTab -> viewModel.syncExamsNow()
                                        isErrorBanner -> viewModel.syncWorksNow()
                                        else -> viewModel.syncNow()
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = bannerText,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = tokens.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = bannerActionLabel,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = bannerActionColor
                            )
                        }
                    }
                }

                // Subject-grouped Cards
                if (groupedBySubject.isEmpty()) {
                    item(key = "hw_empty_state") {
                        val kindName = if (isExamTab) "考试" else "作业"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(tokens.card)
                                .border(1.dp, tokens.cardBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 20.dp, vertical = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = when {
                                    activeTabSyncing -> "正在获取学习通${kindName}…"
                                    !activeSyncError.isNullOrBlank() -> "${kindName}获取失败"
                                    hasActiveFilter -> "当前筛选条件下没有${kindName}"
                                    else -> "还没有同步到学习通${kindName}"
                                },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.ink
                            )
                            Text(
                                text = when {
                                    activeTabSyncing -> uiState.syncStep.ifBlank { "正在拉取各门课程的${kindName}列表，请稍候" }
                                    !activeSyncError.isNullOrBlank() -> activeSyncError.orEmpty()
                                    hasActiveFilter -> "当前默认仅显示未完成项，可点击下方查看全部${kindName}"
                                    isExamTab -> "登录学习通账号即可同步全部课程考试、状态与成绩记录"
                                    else -> "登录学习通账号即可自动拉取全部课程作业、截止倒计时、题目和附件"
                                },
                                fontSize = 12.sp,
                                color = tokens.muted
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (!activeSyncError.isNullOrBlank() && uiState.isLoggedIn) {
                                    TextButton(
                                        text = "重新获取",
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                        onClick = {
                                            if (isExamTab) viewModel.syncExamsNow() else viewModel.syncWorksNow()
                                        }
                                    )
                                } else if (hasActiveFilter) {
                                    TextButton(
                                        text = "查看全部${kindName}",
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                        onClick = { viewModel.resetFilters() }
                                    )
                                } else if (!activeTabSyncing) {
                                    TextButton(
                                        text = if (uiState.isLoggedIn) "立即同步" else "登录学习通",
                                        colors = ButtonDefaults.textButtonColorsPrimary(),
                                        onClick = {
                                            if (uiState.isLoggedIn) {
                                                if (isExamTab) viewModel.syncExamsNow() else viewModel.syncNow()
                                            } else {
                                                viewModel.setShowLoginSheet(true)
                                            }
                                        }
                                    )
                                    if (!uiState.isLoggedIn) {
                                        TextButton(
                                            text = "查看示例",
                                            onClick = { viewModel.loadPreviewDemo() }
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    groupedBySubject.forEach { (subject, itemsInSubject) ->
                        item(key = "subj_header_${subject.code}") {
                            SubjectGroupHeader(
                                subject = subject,
                                count = itemsInSubject.size,
                                tokens = tokens
                            )
                        }

                        items(
                            items = itemsInSubject,
                            key = { it.task.key }
                        ) { entry ->
                            val key = entry.task.key
                            val isExpanded = expandedTaskKey == key
                            val isLoadingDetail = key in uiState.detailLoadingKeys
                            val detailError = uiState.detailErrors[key]
                            val activeTransition = activeStatusTransitions[key]

                            AnimatedContent(
                                targetState = cardStyle,
                                transitionSpec = {
                                    (fadeIn(
                                        animationSpec = tween(durationMillis = 280, easing = HomeworkStyleSwitchEasing)
                                    ) + scaleIn(
                                        initialScale = 0.985f,
                                        animationSpec = tween(durationMillis = 280, easing = HomeworkStyleSwitchEasing)
                                    )) togetherWith (fadeOut(
                                        animationSpec = tween(durationMillis = 200, easing = HomeworkStyleSwitchEasing)
                                    ) + scaleOut(
                                        targetScale = 0.985f,
                                        animationSpec = tween(durationMillis = 200, easing = HomeworkStyleSwitchEasing)
                                    ))
                                },
                                label = "HomeworkCardStyleSwitch_$key",
                                modifier = Modifier.animateItem()
                            ) { styleMode ->
                                when (styleMode) {
                                    HomeworkCardStyle.DEFAULT -> HomeworkTaskCard(
                                        item = entry,
                                        nowMillis = nowMillis,
                                        expanded = isExpanded,
                                        loadingDetail = isLoadingDetail,
                                        detailError = detailError,
                                        tokens = tokens,
                                        imageLoader = viewModel.imageLoader,
                                        downloadStates = downloadStates,
                                        findSavedFile = { att -> viewModel.findMatchingSavedFile(att, localFiles) },
                                        onToggleExpand = { viewModel.toggleExpandedTask(key) },
                                        onRefreshDetail = {
                                            viewModel.ensureTaskDetailsLoaded(key, forceRefresh = true)
                                        },
                                        onJumpChaoxing = {
                                            launchFreshHomeworkPage(entry.task)
                                        },
                                        onAttachmentClick = { att ->
                                            previewAttachmentPair = entry.task to att
                                        },
                                        onPreviewAttachment = { att ->
                                            ChaoxingWebActivity.open(
                                                context = context,
                                                url = att.url,
                                                title = att.name,
                                                taskKey = entry.task.key,
                                                taskTitle = entry.task.title,
                                                courseId = entry.task.courseId,
                                                courseName = entry.task.courseName,
                                                subjectCode = entry.task.subject.code
                                            )
                                        },
                                        onDownloadAttachment = { att ->
                                            viewModel.downloadAttachment(entry.task, att)
                                        },
                                        onDownloadAllAttachments = {
                                            viewModel.downloadAllAttachments(entry.task, entry.attachments)
                                        },
                                        onCancelDownload = { attId ->
                                            viewModel.cancelAttachmentDownload(attId)
                                        },
                                        onOpenLocalFile = { savedFile ->
                                            LocalFileOpener.open(context, savedFile).onFailure { err ->
                                                Toast.makeText(
                                                    context,
                                                    err.message ?: "未找到可打开此文件的应用",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    )

                                    HomeworkCardStyle.GEOMETRIC -> GeometricHomeworkCard(
                                        item = entry,
                                        nowMillis = nowMillis,
                                        expanded = isExpanded,
                                        loadingDetail = isLoadingDetail,
                                        detailError = detailError,
                                        tokens = tokens,
                                        imageLoader = viewModel.imageLoader,
                                        downloadStates = downloadStates,
                                        findSavedFile = { att -> viewModel.findMatchingSavedFile(att, localFiles) },
                                        activeTransition = activeTransition,
                                        isPageVisible = isActivePage,
                                        onTransitionFinished = { finishedKey, eventId ->
                                            viewModel.onStatusTransitionFinished(finishedKey, eventId)
                                        },
                                        onToggleExpand = { viewModel.toggleExpandedTask(key) },
                                        onRefreshDetail = {
                                            viewModel.ensureTaskDetailsLoaded(key, forceRefresh = true)
                                        },
                                        onJumpChaoxing = {
                                            launchFreshHomeworkPage(entry.task)
                                        },
                                        onAttachmentClick = { att ->
                                            previewAttachmentPair = entry.task to att
                                        },
                                        onPreviewAttachment = { att ->
                                            ChaoxingWebActivity.open(
                                                context = context,
                                                url = att.url,
                                                title = att.name,
                                                taskKey = entry.task.key,
                                                taskTitle = entry.task.title,
                                                courseId = entry.task.courseId,
                                                courseName = entry.task.courseName,
                                                subjectCode = entry.task.subject.code
                                            )
                                        },
                                        onDownloadAttachment = { att ->
                                            viewModel.downloadAttachment(entry.task, att)
                                        },
                                        onDownloadAllAttachments = {
                                            viewModel.downloadAllAttachments(entry.task, entry.attachments)
                                        },
                                        onCancelDownload = { attId ->
                                            viewModel.cancelAttachmentDownload(attId)
                                        },
                                        onOpenLocalFile = { savedFile ->
                                            LocalFileOpener.open(context, savedFile).onFailure { err ->
                                                Toast.makeText(
                                                    context,
                                                    err.message ?: "未找到可打开此文件的应用",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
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

        // Attachment Capsule Dialog (supports Open Preview Image / Save Preview Image / Online Preview)
        val activePair = previewAttachmentPair
        val activeTask = activePair?.first
        val activeAttachment = activePair?.second
        val savedPreviewFiles = activeAttachment?.let { viewModel.findMatchingPreviewFiles(it, localFiles) }.orEmpty()
        val savedMatch = savedPreviewFiles.firstOrNull()

        OverlayDialog(
            title = activeAttachment?.name ?: "附件详情",
            summary = listOfNotNull(
                activeAttachment?.fileType?.badge,
                activeAttachment?.sizeText,
                when {
                    savedPreviewFiles.size > 1 -> "已保存 ${savedPreviewFiles.size} 页预览图"
                    savedMatch != null -> "已保存预览图"
                    else -> null
                }
            ).joinToString(" · ").ifBlank { "学习通作业附件" },
            show = activeAttachment != null,
            onDismissRequest = { previewAttachmentPair = null }
        ) {
            if (activeTask != null && activeAttachment != null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (savedMatch != null) {
                            "该附件的预览图已保存到「文件」中（关联课程：${activeTask.courseName.ifBlank { "未分组" }}），可直接离线查看，也可在学习通中在线预览。"
                        } else {
                            "点击「保存预览图」将通过附件预览地址获取真实预览图片并保存至「文件」模块，自动关联当前课程与作业。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val u = activeAttachment.url
                                val n = activeAttachment.name
                                previewAttachmentPair = null
                                ChaoxingWebActivity.open(
                                    context = context,
                                    url = u,
                                    title = n,
                                    taskKey = activeTask.key,
                                    taskTitle = activeTask.title,
                                    courseId = activeTask.courseId,
                                    courseName = activeTask.courseName,
                                    subjectCode = activeTask.subject.code
                                )
                            },
                            minHeight = 42.dp,
                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "在线预览",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (savedMatch != null) {
                            Button(
                                colors = ButtonDefaults.buttonColorsPrimary(),
                                onClick = {
                                    previewAttachmentPair = null
                                    val matchingCol = homeworkCollections.firstOrNull { it.taskKey == activeTask.key }
                                    val matchingColAtt = matchingCol?.attachments?.firstOrNull { colAtt ->
                                        (!activeAttachment.objectId.isNullOrBlank() && colAtt.objectId == activeAttachment.objectId) ||
                                            colAtt.attachmentId == activeAttachment.id
                                    }
                                    if (matchingCol != null && matchingColAtt != null && matchingColAtt.pages.isNotEmpty() && onOpenAttachmentDocumentReader != null) {
                                        onOpenAttachmentDocumentReader(matchingCol, matchingColAtt)
                                    } else {
                                        LocalFileOpener.open(context, savedMatch).onFailure { err ->
                                            Toast.makeText(
                                                context,
                                                err.message ?: "未找到可打开此预览图的应用",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                },
                                minHeight = 42.dp,
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (savedPreviewFiles.size > 1) "连续阅读(${savedPreviewFiles.size}页)" else "查看预览图",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Button(
                                colors = ButtonDefaults.buttonColorsPrimary(),
                                onClick = {
                                    previewAttachmentPair = null
                                    viewModel.downloadAttachment(activeTask, activeAttachment)
                                    Toast.makeText(context, "正在获取并保存附件预览图…", Toast.LENGTH_SHORT).show()
                                },
                                minHeight = 42.dp,
                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "保存预览图",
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
            }
        }
        // URL Re-Fetch Failure & Retry Dialog (never silently fails or infinitely loops)
        val failedOpen = openUrlFailureState
        OverlayDialog(
            title = "未能获取作业有效链接",
            summary = failedOpen?.first?.title.orEmpty(),
            show = failedOpen != null,
            onDismissRequest = { openUrlFailureState = null }
        ) {
            if (failedOpen != null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = failedOpen.second,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            text = "取消",
                            onClick = { openUrlFailureState = null },
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            text = "重新获取并重试",
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                val retryTask = failedOpen.first
                                openUrlFailureState = null
                                launchFreshHomeworkPage(retryTask)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveFilterChip(
    text: String,
    tokens: HomeworkBoardTokens,
    onClear: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(tokens.accentSoft)
            .border(0.75.dp, tokens.accent.copy(alpha = 0.4f), RoundedCornerShape(50))
            .clickable(onClick = onClear)
            .padding(horizontal = 9.dp, vertical = 3.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = tokens.accent
        )
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "清除此筛选",
            tint = tokens.accent,
            modifier = Modifier.size(12.dp)
        )
    }
}

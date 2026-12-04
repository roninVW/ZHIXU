/*
 * Chaoxing (学习通) Homework Board adapted from xuexitong-tool
 * (https://github.com/roninVW/xuexitong-tool, Copyright (c) 2026 roninVW, MIT License).
 * Exam fetching is strictly disabled; supports work-only sync, attachment capsules,
 * active download to Files, and smooth in-card expandable question/attachment details.
 */
package com.liquidglass.app.feature.homework

import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.Info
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
import com.liquidglass.app.core.LocalAppState
import com.liquidglass.app.data.homework.HomeworkAttachment
import com.liquidglass.app.data.homework.HomeworkTask
import com.liquidglass.app.data.homework.LocalFileOpener
import com.liquidglass.app.data.homework.TaskBuckets
import com.liquidglass.app.data.homework.TaskStatus
import com.liquidglass.app.data.homework.TaskType
import com.liquidglass.app.ui.components.CollapsingTitleDefaults
import com.liquidglass.app.ui.components.ProgressivePageScaffold
import com.liquidglass.app.ui.components.rememberLazyListCollapseProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val BoardTypeTabs = listOf("作业", "考试")

@Composable
fun HomeworkScreen(
    viewModel: HomeworkViewModel,
    dockBottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appState = LocalAppState.current
    val tokens = rememberHomeworkBoardTokens(dark = appState.isDarkTheme)

    val allTasks by viewModel.tasks.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val localFiles by viewModel.localFiles.collectAsState()
    val downloadStates by viewModel.downloadStates.collectAsState()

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

    val workTasks = remember(allTasks) { allTasks.filter { it.task.type == TaskType.WORK } }
    val historicalExamTasks = remember(allTasks) { allTasks.filter { it.task.type == TaskType.EXAM } }
    val activeTypeList = if (selectedTypeTab == 0) workTasks else historicalExamTasks

    val statusCounts = remember(workTasks, nowMillis) {
        workTasks.groupingBy { TaskBuckets.effectiveStatus(it.task, nowMillis) }.eachCount()
    }

    val filteredSorted = remember(activeTypeList, selectedStatus, selectedSubject, nowMillis) {
        TaskBuckets.sortForBoard(
            activeTypeList.filter { entry ->
                val effStatus = TaskBuckets.effectiveStatus(entry.task, nowMillis)
                val statusOk = selectedStatus == null || effStatus == selectedStatus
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

    // When navigated from Files page to a specific taskKey, smoothly scroll to it
    LaunchedEffect(expandedTaskKey, groupedBySubject) {
        if (expandedTaskKey != null && selectedTypeTab == 0) {
            val flatKeys = buildList {
                add("hw_title_slot_spacer")
                add("hw_type_switcher")
                if (hasActiveFilter) add("hw_active_filters")
                if (uiState.needLogin || uiState.statusMessage.isNotBlank() || uiState.isShowingPreviewDemo) {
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

    val todoCount = statusCounts[TaskStatus.TODO] ?: 0
    val subtitleText = when {
        uiState.syncing && uiState.syncStep.isNotBlank() -> uiState.syncStep
        selectedTypeTab == 1 -> "暂不支持考试同步"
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

                // Compact Type Switcher (作业 / 考试) — Exam tab displays explicit unsupported state with zero network calls
                item(key = "hw_type_switcher") {
                    TabRowWithContour(
                        tabs = BoardTypeTabs,
                        selectedTabIndex = selectedTypeTab,
                        onTabSelected = { viewModel.setTypeTab(it) }
                    )
                }

                if (selectedTypeTab == 1) {
                    item(key = "hw_exam_unsupported_notice") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(tokens.card)
                                .border(1.dp, tokens.cardBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 16.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = tokens.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "暂不支持考试同步",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.ink
                                )
                            }
                            Text(
                                text = "学习通考试接口会触发风控拦截，当前版本已完全停止请求考试列表与考试详情，以确保作业同步稳定可用。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = tokens.muted
                            )
                            if (historicalExamTasks.isNotEmpty()) {
                                Text(
                                    text = "下方保留升级前已缓存在本地的 ${historicalExamTasks.size} 条历史考试记录（只读，不再联网刷新）。",
                                    fontSize = 11.5.sp,
                                    color = tokens.accent
                                )
                            }
                        }
                    }
                } else {
                    // Active filter pills bar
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
                                    text = "清除",
                                    fontSize = 11.5.sp,
                                    color = tokens.accent,
                                    modifier = Modifier
                                        .clickable { viewModel.resetFilters() }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    // Contextual auth / sync / preview banner
                    if (uiState.needLogin || uiState.statusMessage.isNotBlank() || uiState.isShowingPreviewDemo) {
                        item(key = "hw_status_banner") {
                            val bannerText = when {
                                uiState.statusMessage.isNotBlank() -> uiState.statusMessage
                                uiState.isShowingPreviewDemo -> "当前展示离线演示数据，登录学习通后将自动同步你的全部课程作业"
                                else -> "请登录学习通账号以同步真实作业"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(tokens.accentSoft)
                                    .border(0.75.dp, tokens.accent.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                                    .clickable {
                                        if (!uiState.isLoggedIn || uiState.needLogin) viewModel.setShowLoginSheet(true)
                                        else viewModel.syncNow()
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
                                    text = if (!uiState.isLoggedIn || uiState.needLogin) "去登录" else "立即同步",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.accent
                                )
                            }
                        }
                    }
                }

                // Subject-grouped Cards
                if (groupedBySubject.isEmpty()) {
                    if (selectedTypeTab == 0) {
                        item(key = "hw_empty_state") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(tokens.card)
                                    .border(1.dp, tokens.cardBorder, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 20.dp, vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = if (hasActiveFilter) "当前筛选条件下没有作业" else "还没有同步到学习通作业",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.ink
                                )
                                Text(
                                    text = if (hasActiveFilter) {
                                        "可点击下方清除筛选条件，查看全部课程作业"
                                    } else {
                                        "登录学习通账号即可自动拉取全部课程作业、截止倒计时、题目和附件"
                                    },
                                    fontSize = 12.sp,
                                    color = tokens.muted
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (hasActiveFilter) {
                                        TextButton(
                                            text = "重置筛选",
                                            colors = ButtonDefaults.textButtonColorsPrimary(),
                                            onClick = { viewModel.resetFilters() }
                                        )
                                    } else {
                                        TextButton(
                                            text = if (uiState.isLoggedIn) "立即同步" else "登录学习通",
                                            colors = ButtonDefaults.textButtonColorsPrimary(),
                                            onClick = {
                                                if (uiState.isLoggedIn) viewModel.syncNow() else viewModel.setShowLoginSheet(true)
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

                            HomeworkTaskCard(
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
                                    scope.launch {
                                        val openUrl = viewModel.resolveOpenUrl(key)
                                        ChaoxingWebActivity.open(context, openUrl, entry.task.title)
                                    }
                                },
                                onAttachmentClick = { att ->
                                    previewAttachmentPair = entry.task to att
                                },
                                onPreviewAttachment = { att ->
                                    ChaoxingWebActivity.open(context, att.url, att.name)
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
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            }
        }

        // Attachment Capsule Dialog (supports Open Local File / Save to Files / Online Preview)
        val activePair = previewAttachmentPair
        val activeTask = activePair?.first
        val activeAttachment = activePair?.second
        val savedMatch = activeAttachment?.let { viewModel.findMatchingSavedFile(it, localFiles) }

        OverlayDialog(
            title = activeAttachment?.name ?: "附件详情",
            summary = listOfNotNull(
                activeAttachment?.fileType?.badge,
                activeAttachment?.sizeText,
                if (savedMatch != null) "已保存到文件" else null
            ).joinToString(" · ").ifBlank { "学习通作业附件" },
            show = activeAttachment != null,
            onDismissRequest = { previewAttachmentPair = null }
        ) {
            if (activeTask != null && activeAttachment != null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (savedMatch != null) {
                            "该附件已保存到本地「文件」中，可直接离线打开，也可在学习通中在线预览。"
                        } else {
                            "可将附件主动解析并下载保存到应用「文件」管理页，或在应用内学习通页面在线预览。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TextButton(
                            text = "在线预览",
                            onClick = {
                                val u = activeAttachment.url
                                val n = activeAttachment.name
                                previewAttachmentPair = null
                                ChaoxingWebActivity.open(context, u, n)
                            },
                            modifier = Modifier.weight(1f)
                        )
                        if (savedMatch != null) {
                            TextButton(
                                text = "打开本地文件",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    previewAttachmentPair = null
                                    LocalFileOpener.open(context, savedMatch).onFailure { err ->
                                        Toast.makeText(
                                            context,
                                            err.message ?: "未找到可打开此文件的应用",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        } else if (activeTask.type == TaskType.WORK) {
                            TextButton(
                                text = "保存到文件",
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    previewAttachmentPair = null
                                    viewModel.downloadAttachment(activeTask, activeAttachment)
                                    Toast.makeText(context, "开始解析并保存附件…", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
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

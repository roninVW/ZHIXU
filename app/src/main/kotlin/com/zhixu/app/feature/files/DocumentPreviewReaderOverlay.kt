package com.zhixu.app.feature.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.CollectionAttachmentItem
import com.zhixu.app.data.homework.CollectionPreviewPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Persists per-attachment reading scroll position & zoom state in memory so returning to a
 * document resumes cleanly at the exact page and magnification level.
 */
data class DocumentReadingSnapshot(
    val firstVisibleIndex: Int = 0,
    val firstVisibleOffset: Int = 0,
    val scale: Float = 1f,
    val panX: Float = 0f
)

object DocumentReaderStateStore {
    private val states = ConcurrentHashMap<String, DocumentReadingSnapshot>()

    fun get(attachmentId: String): DocumentReadingSnapshot? = states[attachmentId]

    fun save(attachmentId: String, snapshot: DocumentReadingSnapshot) {
        if (attachmentId.isNotBlank()) {
            states[attachmentId] = snapshot
        }
    }
}

/**
 * Memory-bounded LRU cache for lazily decoded document pages (1/8th of max JVM heap) so long
 * multi-page homework previews scroll smoothly without OOM or recomposition re-decodes.
 */
object DocumentPageBitmapCache {
    private val maxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L).toInt().coerceIn(8 * 1024, 64 * 1024)

    private val cache = object : LruCache<String, Pair<ImageBitmap, Float>>(maxKb) {
        override fun sizeOf(key: String, value: Pair<ImageBitmap, Float>): Int {
            val bmp = value.first
            return ((bmp.width * bmp.height * 4) / 1024).coerceAtLeast(1)
        }
    }

    private val aspectRatios = ConcurrentHashMap<String, Float>()

    fun cachedAspectRatio(localPath: String, widthPx: Int, heightPx: Int): Float {
        if (widthPx > 0 && heightPx > 0) return widthPx.toFloat() / heightPx.toFloat()
        aspectRatios[localPath]?.let { return it }
        return 0.707f // Standard A4 default until bounds decode finishes
    }

    suspend fun loadPageBitmap(localPath: String, targetWidthPx: Int): Pair<ImageBitmap, Float>? {
        if (localPath.isBlank()) return null
        val key = "$localPath@$targetWidthPx"
        cache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val file = File(localPath)
            if (!file.exists() || !file.canRead()) return@withContext null
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(localPath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                val aspect = bounds.outWidth.toFloat() / bounds.outHeight.toFloat()
                aspectRatios[localPath] = aspect

                var sampleSize = 1
                val desiredW = targetWidthPx.coerceIn(720, 2160)
                while (bounds.outWidth / (sampleSize * 2) >= desiredW) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeFile(localPath, decodeOpts) ?: return@runCatching null
                val result = bmp.asImageBitmap() to aspect
                cache.put(key, result)
                result
            }.getOrNull()
        }
    }
}

/**
 * Full-screen continuous PDF-like document viewer for a single [CollectionAttachmentItem]:
 * - Displays pages 1..N vertically in original page order with tight seamless spacing.
 * - Preserves exact aspect ratio across full screen width (never stretches or distorts).
 * - Supports 2-finger pinch zoom (1x..4x), double-tap zoom toggle, horizontal pan when zoomed
 *   (NEVER forces snap-back to 1x), and smooth single-finger vertical scrolling.
 * - Uses [LazyColumn] + [DocumentPageBitmapCache] LRU cache for memory-safe long documents.
 * - Shows live `current / total` page indicator + quick jump slider & page buttons.
 * - Explicitly separates distinct attachments (switching attachments opens each independently).
 * - Saves & restores scroll and zoom state cleanly via [DocumentReaderStateStore].
 */
@Composable
fun DocumentPreviewReaderOverlay(
    homeworkTitle: String,
    attachment: CollectionAttachmentItem,
    siblingAttachments: List<CollectionAttachmentItem> = emptyList(),
    initialPageIndex: Int = 0,
    onSwitchAttachment: (CollectionAttachmentItem) -> Unit = {},
    onDeletePage: ((page: CollectionPreviewPage, deleteLocalFile: Boolean) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    BackHandler(enabled = true, onBack = onDismiss)

    val pages = remember(attachment.collectionAttachmentId, attachment.pages) {
        attachment.pages.sortedBy { it.pageIndex }
    }
    val savedSnap = remember(attachment.collectionAttachmentId) {
        DocumentReaderStateStore.get(attachment.collectionAttachmentId)
    }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (savedSnap?.firstVisibleIndex ?: initialPageIndex)
            .coerceIn(0, (pages.size - 1).coerceAtLeast(0)),
        initialFirstVisibleItemScrollOffset = savedSnap?.firstVisibleOffset ?: 0
    )

    var scale by remember(attachment.collectionAttachmentId) {
        mutableFloatStateOf(savedSnap?.scale?.coerceIn(1f, 4f) ?: 1f)
    }
    var panX by remember(attachment.collectionAttachmentId) {
        mutableFloatStateOf(savedSnap?.panX ?: 0f)
    }
    var chromeVisible by remember { mutableStateOf(true) }
    var showJumpPanel by remember { mutableStateOf(false) }
    var deletingPage by remember { mutableStateOf<CollectionPreviewPage?>(null) }

    // Save reading position & zoom state whenever leaving or switching attachments
    DisposableEffect(attachment.collectionAttachmentId) {
        onDispose {
            DocumentReaderStateStore.save(
                attachment.collectionAttachmentId,
                DocumentReadingSnapshot(
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    firstVisibleOffset = listState.firstVisibleItemScrollOffset,
                    scale = scale,
                    panX = panX
                )
            )
        }
    }

    val currentPageNumber by remember(pages.size) {
        derivedStateOf {
            if (pages.isEmpty()) 0 else (listState.firstVisibleItemIndex + 1).coerceIn(1, pages.size)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101216))
    ) {
        val viewportWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val targetDecodeWidthPx = (viewportWidthPx * 1.5f).roundToInt().coerceIn(900, 2048)

        fun clampPan(rawPanX: Float, currentScale: Float): Float {
            if (currentScale <= 1.01f) return 0f
            val maxOffset = (viewportWidthPx * (currentScale - 1f)) / 2f
            return rawPanX.coerceIn(-maxOffset, maxOffset)
        }

        // Document viewport supporting pinch-zoom, horizontal pan when zoomed, double-tap zoom, and vertical LazyColumn scroll
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(attachment.collectionAttachmentId) {
                    detectTapGestures(
                        onTap = {
                            if (showJumpPanel) {
                                showJumpPanel = false
                            } else {
                                chromeVisible = !chromeVisible
                            }
                        },
                        onDoubleTap = { tapOffset ->
                            if (scale > 1.25f) {
                                scale = 1f
                                panX = 0f
                            } else {
                                val nextScale = 2.35f
                                val centerX = viewportWidthPx / 2f
                                val desiredPan = (centerX - tapOffset.x) * (nextScale - 1f)
                                scale = nextScale
                                panX = clampPan(desiredPan, nextScale)
                            }
                        }
                    )
                }
                .pointerInput(attachment.collectionAttachmentId) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
                                scale = nextScale
                                panX = clampPan(panX + panChange.x, nextScale)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressedCount == 1 && scale > 1.03f) {
                                val panChange = event.calculatePan()
                                // Consume primarily horizontal pan when zoomed while keeping vertical scroll smooth!
                                if (abs(panChange.x) > abs(panChange.y) * 0.85f) {
                                    panX = clampPan(panX + panChange.x, scale)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
        ) {
            if (pages.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "当前附件暂无可预览页面",
                        color = Color(0xFFB6BECE),
                        fontSize = 14.sp
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = panX
                        },
                    contentPadding = PaddingValues(
                        top = 74.dp,
                        bottom = 112.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(
                        items = pages,
                        key = { _, p -> p.pageId }
                    ) { index, page ->
                        ContinuousDocumentPageItem(
                            page = page,
                            pageNumber = index + 1,
                            totalPages = pages.size,
                            targetDecodeWidthPx = targetDecodeWidthPx
                        )
                    }
                }
            }
        }

        // Top floating reader bar
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xE614171F))
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onDismiss,
                        minWidth = 36.dp,
                        minHeight = 36.dp
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "关闭文档阅读器",
                            tint = Color.White
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp)
                    ) {
                        Text(
                            text = attachment.originalFileName,
                            color = Color.White,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = listOfNotNull(
                                homeworkTitle.takeIf { it.isNotBlank() },
                                attachment.originalFileType.badge,
                                "${pages.size} 页"
                            ).joinToString(" · "),
                            color = Color(0xFFA7B1C4),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (onDeletePage != null && pages.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val target = pages.getOrNull(currentPageNumber - 1)
                                if (target != null) deletingPage = target
                            },
                            minWidth = 36.dp,
                            minHeight = 36.dp
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除当前页",
                                tint = Color(0xFFFF8A8A)
                            )
                        }
                    }
                }

                // Clear attachment separator switcher when the homework has multiple distinct attachments
                if (siblingAttachments.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        siblingAttachments.forEach { sibling ->
                            val isCurrent = sibling.collectionAttachmentId == attachment.collectionAttachmentId
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isCurrent) Color(0xFF3A82F6) else Color(0xFF252A36))
                                    .clickable(enabled = !isCurrent) { onSwitchAttachment(sibling) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = sibling.originalFileType.badge,
                                    color = if (isCurrent) Color.White else Color(0xFF93C5FD),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = sibling.originalFileName,
                                    color = Color.White,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${sibling.pageCount}P",
                                    color = Color(0xFFD0DCF5),
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom floating HUD: Page indicator (e.g. 1/3), zoom readout/reset, and Quick Page Jump
        AnimatedVisibility(
            visible = chromeVisible && pages.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showJumpPanel && pages.size > 1) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xEE1A1E28))
                            .border(0.75.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "快速跳转页面",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "第 $currentPageNumber / ${pages.size} 页",
                                color = Color(0xFF93C5FD),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Slider(
                            value = (currentPageNumber - 1).toFloat(),
                            onValueChange = { raw ->
                                val idx = raw.roundToInt().coerceIn(0, pages.lastIndex)
                                scope.launch { listState.scrollToItem(idx) }
                            },
                            valueRange = 0f..pages.lastIndex.toFloat().coerceAtLeast(1f)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            pages.forEachIndexed { idx, _ ->
                                val pageNo = idx + 1
                                val active = pageNo == currentPageNumber
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) Color(0xFF3A82F6) else Color(0xFF2B3140))
                                        .clickable {
                                            scope.launch { listState.animateScrollToItem(idx) }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "$pageNo",
                                        color = Color.White,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE81C212D))
                        .border(0.75.dp, Color(0x33FFFFFF), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "$currentPageNumber / ${pages.size}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x28FFFFFF))
                            .clickable {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    panX = 0f
                                } else {
                                    scale = 2.0f
                                    panX = 0f
                                }
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (scale > 1.05f) Icons.Rounded.ZoomOutMap else Icons.Rounded.ZoomIn,
                            contentDescription = "缩放倍率",
                            tint = Color(0xFF93C5FD),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "${(scale * 100).roundToInt()}%",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    if (pages.size > 1) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (showJumpPanel) Color(0xFF3A82F6) else Color(0x28FFFFFF))
                                .clickable { showJumpPanel = !showJumpPanel }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FormatListNumbered,
                                contentDescription = "跳转页码",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "跳页",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }

    // Explicit deletion dialog distinguishing in-app record vs actual local file
    val targetDeletePage = deletingPage
    OverlayDialog(
        title = "删除第 ${targetDeletePage?.pageIndex ?: 1} 页预览图",
        summary = "请选择仅移除应用内记录，还是同时删除本地磁盘上的预览图文件。",
        show = targetDeletePage != null,
        onDismissRequest = { deletingPage = null }
    ) {
        if (targetDeletePage != null && onDeletePage != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    text = "仅移除应用内记录（保留本地文件）",
                    onClick = {
                        val p = targetDeletePage
                        deletingPage = null
                        onDeletePage(p, false)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    text = "同时删除记录与本地图片文件",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val p = targetDeletePage
                        deletingPage = null
                        onDeletePage(p, true)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    text = "取消",
                    onClick = { deletingPage = null },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun ContinuousDocumentPageItem(
    page: CollectionPreviewPage,
    pageNumber: Int,
    totalPages: Int,
    targetDecodeWidthPx: Int
) {
    val loaded by produceState<Pair<ImageBitmap, Float>?>(
        initialValue = null,
        key1 = page.localPath,
        key2 = targetDecodeWidthPx
    ) {
        value = DocumentPageBitmapCache.loadPageBitmap(page.localPath, targetDecodeWidthPx)
    }

    val aspect = loaded?.second
        ?: DocumentPageBitmapCache.cachedAspectRatio(page.localPath, page.widthPx, page.heightPx)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect.coerceIn(0.35f, 3.0f))
            .background(Color(0xFFF6F7FA)),
        contentAlignment = Alignment.Center
    ) {
        val bmp = loaded?.first
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = "第 $pageNumber 页（共 $totalPages 页）",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val fileExists = remember(page.localPath) {
                page.localPath.isNotBlank() && File(page.localPath).exists()
            }
            Text(
                text = if (fileExists) "正在加载第 $pageNumber 页…" else "本地图片文件不存在",
                color = Color(0xFF64748B),
                fontSize = 12.sp
            )
        }
    }
}

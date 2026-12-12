package com.zhixu.app.data.schedule.background

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.zhixu.app.feature.schedule.components.CourseBlockImageBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

@Immutable
data class DecodedGifAsset(
    val fileName: String,
    val frames: List<ImageBitmap>,
    val durationsMs: IntArray,
    val widthPx: Int,
    val heightPx: Int,
    val sourceWidthPx: Int,
    val sourceHeightPx: Int,
    val sourceFrameCount: Int,
    val wasDownscaled: Boolean,
    val wasFrameCapped: Boolean,
    val wasFrameRateThrottled: Boolean,
    val edgeBlurBackdrop: ExtendedBlurBackdrop? = null,
    val firstFrameBitmap: Bitmap? = null
) {
    val firstFrame: ImageBitmap?
        get() = frames.firstOrNull()

    val isAnimated: Boolean
        get() = frames.size > 1

    val optimizationNotice: String?
        get() = when {
            wasDownscaled && wasFrameCapped -> "动图尺寸与帧数较大，已自动缩放并优化帧率"
            wasFrameCapped -> "动图帧数较多，已自动精简帧率以保持流畅"
            wasDownscaled -> "动图分辨率较高，已按课程方块尺寸优化缩放"
            wasFrameRateThrottled -> "动图帧率较高，已自动限频以降低功耗"
            else -> null
        }
}

data class GifPreviewDraft(
    val sourceUri: Uri,
    val rawBytes: ByteArray,
    val decoded: DecodedGifAsset,
    val luminance: SampledImageLuminance
)

data class GifSaveResult(
    val fileName: String,
    val meanLuminance: Float,
    val isHighVariance: Boolean,
    val asset: DecodedGifAsset
)

/**
 * Coordinates concurrently playing visible GIF course blocks so multiple simultaneous animations
 * stay silky smooth on mid/low-end devices:
 * - 1..3 visible GIFs: full native cadence (`delayMultiplier = 1.0f`).
 * - 4..6 visible GIFs: gentle throttle (`delayMultiplier = 1.45f`).
 * - > 6 visible GIFs: caps actively animating slots to [MAX_CONCURRENT_ANIMATING]; overflow slots
 *   cleanly display static frame 0 until scrolled into priority.
 */
object GifPlaybackCoordinator {

    const val MAX_CONCURRENT_ANIMATING = 6
    private val activeSlots = CopyOnWriteArrayList<String>()

    fun registerVisible(slotId: String) {
        if (!activeSlots.contains(slotId)) {
            activeSlots.add(slotId)
        }
    }

    fun unregister(slotId: String) {
        activeSlots.remove(slotId)
    }

    fun activeCount(): Int = activeSlots.size

    fun computeDelayMultiplier(activeVisibleCount: Int): Float = when {
        activeVisibleCount <= 3 -> 1.0f
        activeVisibleCount <= 6 -> 1.45f
        else -> 1.75f
    }

    fun shouldSlotAnimate(slotId: String): Boolean {
        val idx = activeSlots.indexOf(slotId)
        return idx in 0 until MAX_CONCURRENT_ANIMATING
    }

    fun currentDelayMultiplier(): Float = computeDelayMultiplier(activeSlots.size)

    internal fun clearAllForTest() {
        activeSlots.clear()
    }
}

/**
 * Shared decoded GIF frame cache (bounded 18 MB LRU) & persistence store under
 * `filesDir/course_backgrounds/`. Multiple course blocks using the same GIF decode it ONCE and
 * share the exact same [ImageBitmap] frames in memory.
 */
object CourseBackgroundGifEngine {

    private const val TAG = "CourseBackgroundGif"
    const val MAX_GIF_FILE_BYTES: Int = 15 * 1024 * 1024 // 15 MB safety ceiling

    private val decodeLocks = ConcurrentHashMap<String, Mutex>()

    // 18 MB shared decoded GIF frame cache (measured in KB)
    private val gifCache = object : LruCache<String, DecodedGifAsset>(18 * 1024) {
        override fun sizeOf(key: String, value: DecodedGifAsset): Int {
            val perFrameBytes = value.widthPx.toLong() * value.heightPx.toLong() * 4L
            val totalKb = ((perFrameBytes * value.frames.size.coerceAtLeast(1)) / 1024L).toInt()
            return totalKb.coerceAtLeast(1)
        }
    }

    fun getCached(fileName: String?): DecodedGifAsset? {
        if (fileName.isNullOrBlank()) return null
        return gifCache.get(fileName)
    }

    fun getCachedFirstFrame(fileName: String?): ImageBitmap? =
        getCached(fileName)?.firstFrame

    fun evict(fileName: String?) {
        if (!fileName.isNullOrBlank()) {
            gifCache.remove(fileName)
        }
    }

    /** Checks whether a gallery [Uri] points to a GIF file by MIME type or GIF87a/89a magic bytes. */
    suspend fun isGifUri(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val mime = runCatching { context.applicationContext.contentResolver.getType(uri) }.getOrNull()
        if (mime != null && mime.equals("image/gif", ignoreCase = true)) return@withContext true
        runCatching {
            context.applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                val header = ByteArray(6)
                val read = stream.read(header)
                read == 6 && GifFrameDecoder.isGifHeader(header)
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * Reads & validates a gallery GIF [Uri] on [Dispatchers.IO] for instant in-sheet preview without
     * persisting it to disk yet (so Cancel leaves zero stray files).
     */
    suspend fun decodeGifDraftFromUri(
        context: Context,
        uri: Uri
    ): Result<GifPreviewDraft> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.applicationContext.contentResolver
            val rawBytes = resolver.openInputStream(uri)?.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = stream.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_GIF_FILE_BYTES) {
                        throw IllegalArgumentException("GIF 文件超过 15 MB 限制，请选择更小的动图")
                    }
                    buffer.write(chunk, 0, n)
                }
                buffer.toByteArray()
            } ?: throw IllegalStateException("无法读取所选 GIF 文件")

            if (!GifFrameDecoder.isGifHeader(rawBytes)) {
                throw IllegalArgumentException("所选文件不是有效的 GIF 动图")
            }

            val rawDecoded = GifFrameDecoder.decode(rawBytes)
                ?: throw IllegalStateException("GIF 解码失败，请更换其他动图")

            val (asset, firstBmp) = buildAssetFromRaw("draft_${System.nanoTime()}.gif", rawDecoded)
            val sampled = CourseBackgroundImageStore.sampleBitmapLuminance(firstBmp)

            GifPreviewDraft(
                sourceUri = uri,
                rawBytes = rawBytes,
                decoded = asset,
                luminance = sampled
            )
        }
    }

    /**
     * Persists a validated [GifPreviewDraft] atomically into `filesDir/course_backgrounds/` and
     * pre-warms the shared [gifCache] so the schedule grid plays immediately with zero flash.
     */
    suspend fun persistGifDraft(
        context: Context,
        draft: GifPreviewDraft
    ): GifSaveResult = withContext(Dispatchers.IO) {
        val dir = CourseBackgroundImageStore.backgroundDir(context)
        val fileName = "gif_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.gif"
        val tmpFile = File(dir, "$fileName.tmp")
        val targetFile = File(dir, fileName)

        FileOutputStream(tmpFile).use { fos ->
            fos.write(draft.rawBytes)
            fos.flush()
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }

        val cachedAsset = draft.decoded.copy(fileName = fileName)
        gifCache.put(fileName, cachedAsset)

        GifSaveResult(
            fileName = fileName,
            meanLuminance = draft.luminance.meanLuminance,
            isHighVariance = draft.luminance.isHighVariance,
            asset = cachedAsset
        )
    }

    /**
     * Loads a persisted GIF file into the shared [gifCache] with per-filename lock deduplication
     * so multiple blocks referencing the same GIF never decode it twice in parallel.
     */
    suspend fun loadGifAsset(context: Context, fileName: String?): DecodedGifAsset? {
        if (fileName.isNullOrBlank()) return null
        gifCache.get(fileName)?.let { return it }
        val lock = decodeLocks.computeIfAbsent(fileName) { Mutex() }
        return lock.withLock {
            gifCache.get(fileName)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                val file = CourseBackgroundImageStore.fileForName(context, fileName)
                if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > MAX_GIF_FILE_BYTES) {
                    return@withContext null
                }
                try {
                    val bytes = file.readBytes()
                    val raw = GifFrameDecoder.decode(bytes) ?: return@withContext null
                    val (asset, _) = buildAssetFromRaw(fileName, raw)
                    gifCache.put(fileName, asset)
                    asset
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to decode persisted GIF: $fileName", e)
                    null
                }
            }
        }
    }

    /**
     * Extracts static frame 0 as an Android [Bitmap] from raw GIF bytes (used for independent
     * desktop-widget cropping right after selecting a new GIF).
     */
    fun decodeStaticFirstFrameFromBytes(bytes: ByteArray, maxEdgePx: Int = 640): Bitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_GIF_FILE_BYTES) return null
        return try {
            val raw = GifFrameDecoder.decode(bytes, maxEdgePx = maxEdgePx, maxFrames = 1) ?: return null
            val firstPixels = raw.framesArgb.firstOrNull() ?: return null
            Bitmap.createBitmap(firstPixels, raw.width, raw.height, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to decode GIF first frame from bytes", e)
            null
        }
    }

    /**
     * Extracts static frame 0 as an Android [Bitmap] for desktop widget fallback rendering.
     */
    fun decodeStaticFirstFrameForWidget(context: Context, fileName: String?): Bitmap? {
        if (fileName.isNullOrBlank()) return null
        val file = CourseBackgroundImageStore.fileForName(context, fileName)
        if (!file.exists() || !file.isFile || file.length() <= 0L || file.length() > MAX_GIF_FILE_BYTES) {
            return null
        }
        return try {
            val bytes = file.readBytes()
            decodeStaticFirstFrameFromBytes(bytes, maxEdgePx = 640)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to decode GIF first frame for widget: $fileName", e)
            null
        }
    }

    private fun buildAssetFromRaw(
        fileName: String,
        raw: DecodedGifRaw
    ): Pair<DecodedGifAsset, Bitmap> {
        val imageBitmaps = ArrayList<ImageBitmap>(raw.framesArgb.size)
        lateinit var firstAndroidBmp: Bitmap
        raw.framesArgb.forEachIndexed { idx, pixels ->
            val bmp = Bitmap.createBitmap(pixels, raw.width, raw.height, Bitmap.Config.ARGB_8888)
            if (idx == 0) firstAndroidBmp = bmp
            imageBitmaps.add(bmp.asImageBitmap())
        }
        // Build ONE shared edge-blur backdrop from frame 0 (reused across all blocks & frames with zero per-frame blur cost)
        val firstPixels = raw.framesArgb.firstOrNull()
        val sharedEdgeBlur = if (firstPixels != null) {
            CourseBackgroundEdgeBlurEngine.buildBackdropFromRawPixels(
                cacheKey = fileName.takeIf { it.isNotBlank() },
                pixelsArgb = firstPixels,
                width = raw.width,
                height = raw.height
            )
        } else {
            null
        }
        val asset = DecodedGifAsset(
            fileName = fileName,
            frames = imageBitmaps,
            durationsMs = raw.durationsMs,
            widthPx = raw.width,
            heightPx = raw.height,
            sourceWidthPx = raw.sourceWidth,
            sourceHeightPx = raw.sourceHeight,
            sourceFrameCount = raw.sourceFrameCount,
            wasDownscaled = raw.wasDownscaled,
            wasFrameCapped = raw.wasFrameCapped,
            wasFrameRateThrottled = raw.wasFrameRateThrottled,
            edgeBlurBackdrop = sharedEdgeBlur,
            firstFrameBitmap = firstAndroidBmp
        )
        return asset to firstAndroidBmp
    }
}

/**
 * Visibility-aware animated GIF course block backdrop:
 * - Mounted ONLY for blocks with `CourseBackgroundMode.GIF` (zero cost for solid / static image blocks).
 * - Automatically pauses frame updates when the schedule tab is hidden, the app is backgrounded,
 *   the block is scrolled outside viewport bounds, or system animator duration scale is 0.
 * - Coordinates with [GifPlaybackCoordinator] to throttle/cap concurrent playback smoothly.
 * - Supports out-of-bounds crop, free rotation, and zoom-out via the shared cached
 *   [DecodedGifAsset.edgeBlurBackdrop] with ZERO per-frame Gaussian blur or Bitmap allocations.
 */
@Composable
fun CourseBlockGifBackdrop(
    slotKey: String,
    gifAsset: DecodedGifAsset,
    adaptiveStyle: AdaptiveBlockTextStyle,
    isPageVisible: Boolean,
    cropParams: CourseBackgroundCropParams = CourseBackgroundCropParams(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    var isBlockVisible by remember(slotKey) { mutableStateOf(true) }
    var frameIndex by remember(gifAsset.fileName) { mutableIntStateOf(0) }

    val shouldRun = isPageVisible && isBlockVisible && animationsEnabled && gifAsset.isAnimated

    DisposableEffect(slotKey, shouldRun) {
        if (shouldRun) {
            GifPlaybackCoordinator.registerVisible(slotKey)
        }
        onDispose {
            GifPlaybackCoordinator.unregister(slotKey)
        }
    }

    LaunchedEffect(slotKey, gifAsset.fileName, shouldRun) {
        if (!shouldRun) return@LaunchedEffect
        val frameCount = gifAsset.frames.size
        if (frameCount <= 1) return@LaunchedEffect
        while (isActive) {
            val allowed = GifPlaybackCoordinator.shouldSlotAnimate(slotKey)
            if (!allowed) {
                frameIndex = 0
                delay(320L)
                continue
            }
            val safeIdx = frameIndex.coerceIn(0, frameCount - 1)
            val baseDelay = gifAsset.durationsMs.getOrElse(safeIdx) { GifFrameDecoder.DEFAULT_FRAME_DELAY_MS }
            val throttle = GifPlaybackCoordinator.currentDelayMultiplier()
            delay((baseDelay * throttle).toLong().coerceAtLeast(48L))
            frameIndex = (safeIdx + 1) % frameCount
        }
    }

    val currentFrame = gifAsset.frames.getOrNull(frameIndex.coerceIn(0, (gifAsset.frames.size - 1).coerceAtLeast(0)))
    val safeCrop = cropParams.normalized()
    var activeFillBackdrop by remember(gifAsset.fileName, safeCrop.fillMode, safeCrop.progressiveBlur) {
        mutableStateOf(
            if (safeCrop.progressiveBlur) {
                CourseBackgroundEdgeBlurEngine.getCachedBackdrop(
                    cacheKey = gifAsset.fileName,
                    fillMode = safeCrop.fillMode,
                    progressiveBlur = true
                ) ?: gifAsset.edgeBlurBackdrop?.takeIf { it.fillMode == safeCrop.fillMode }
            } else {
                null
            }
        )
    }
    LaunchedEffect(gifAsset.fileName, safeCrop.fillMode, safeCrop.progressiveBlur, safeCrop.isDefaultIdentity) {
        if (
            !safeCrop.isDefaultIdentity &&
            safeCrop.progressiveBlur &&
            activeFillBackdrop?.fillMode != safeCrop.fillMode
        ) {
            val firstBmp = gifAsset.firstFrameBitmap
            if (firstBmp != null && !firstBmp.isRecycled) {
                activeFillBackdrop = CourseBackgroundEdgeBlurEngine.getOrBuildBackdrop(
                    cacheKey = gifAsset.fileName.takeIf { it.isNotBlank() },
                    sourceBitmap = firstBmp,
                    fillMode = safeCrop.fillMode,
                    progressiveBlur = true
                )
            }
        }
    }

    Box(
        modifier = modifier.onGloballyPositioned { coords ->
            if (!coords.isAttached) {
                isBlockVisible = false
            } else {
                val bounds = coords.boundsInWindow()
                isBlockVisible = bounds.width > 1f && bounds.height > 1f && bounds.bottom > 0f
            }
        }
    ) {
        if (currentFrame != null) {
            if (safeCrop.isDefaultIdentity) {
                CourseBlockImageBackdrop(
                    imageBitmap = currentFrame,
                    adaptiveStyle = adaptiveStyle,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val edgeFill = activeFillBackdrop ?: gifAsset.edgeBlurBackdrop
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val geom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
                        sourceWidth = currentFrame.width,
                        sourceHeight = currentFrame.height,
                        viewportWidth = size.width,
                        viewportHeight = size.height,
                        rotationDeg = safeCrop.rotationDeg,
                        userScale = safeCrop.scale,
                        offsetX = safeCrop.offsetX,
                        offsetY = safeCrop.offsetY
                    )
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.5f
                    val dispWInt = geom.displayWidth.roundToInt().coerceAtLeast(1)
                    val dispHInt = geom.displayHeight.roundToInt().coerceAtLeast(1)

                    if (geom.hasOutOfBoundsArea && !safeCrop.progressiveBlur) {
                        // Crisp live GIF tiling in REPEAT (1234-1234-1234) or MIRROR (4321-1234-4321) order
                        val halfDiag = hypot(size.width, size.height) * 0.5f
                        val dw = geom.displayWidth.coerceAtLeast(1f)
                        val dh = geom.displayHeight.coerceAtLeast(1f)
                        val minTx = floor((-halfDiag - geom.localShiftX + dw * 0.5f) / dw).toInt().coerceIn(-5, 0)
                        val maxTx = ceil((halfDiag - geom.localShiftX - dw * 0.5f) / dw).toInt().coerceIn(0, 5)
                        val minTy = floor((-halfDiag - geom.localShiftY + dh * 0.5f) / dh).toInt().coerceIn(-5, 0)
                        val maxTy = ceil((halfDiag - geom.localShiftY - dh * 0.5f) / dh).toInt().coerceIn(0, 5)
                        val useMirror = safeCrop.fillMode == CourseBackgroundFillMode.MIRROR
                        withTransform({
                            translate(left = cx, top = cy)
                            rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                            translate(
                                left = geom.localShiftX - dw * 0.5f,
                                top = geom.localShiftY - dh * 0.5f
                            )
                        }) {
                            for (ty in minTy..maxTy) {
                                val oy = (ty * dh).roundToInt()
                                val flipY = useMirror && ((ty and 1) != 0)
                                for (tx in minTx..maxTx) {
                                    val ox = (tx * dw).roundToInt()
                                    val flipX = useMirror && ((tx and 1) != 0)
                                    if (flipX || flipY) {
                                        withTransform({
                                            scale(
                                                scaleX = if (flipX) -1f else 1f,
                                                scaleY = if (flipY) -1f else 1f,
                                                pivot = Offset(ox + dw * 0.5f, oy + dh * 0.5f)
                                            )
                                        }) {
                                            drawImage(
                                                image = currentFrame,
                                                dstOffset = IntOffset(ox, oy),
                                                dstSize = IntSize(dispWInt, dispHInt)
                                            )
                                        }
                                    } else {
                                        drawImage(
                                            image = currentFrame,
                                            dstOffset = IntOffset(ox, oy),
                                            dstSize = IntSize(dispWInt, dispHInt)
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val safeEdgeFill = edgeFill?.takeIf { !it.androidBitmap.isRecycled }
                        if (geom.hasOutOfBoundsArea && safeEdgeFill != null) {
                            val extImg = safeEdgeFill.composeImage
                            val coverScale = maxOf(
                                size.width / extImg.width.coerceAtLeast(1).toFloat(),
                                size.height / extImg.height.coerceAtLeast(1).toFloat()
                            ) * 1.15f
                            val bgW = (extImg.width * coverScale).roundToInt().coerceAtLeast(1)
                            val bgH = (extImg.height * coverScale).roundToInt().coerceAtLeast(1)
                            drawImage(
                                image = extImg,
                                dstOffset = IntOffset(((size.width - bgW) * 0.5f).roundToInt(), ((size.height - bgH) * 0.5f).roundToInt()),
                                dstSize = IntSize(bgW, bgH)
                            )
                            val extW = (geom.displayWidth * (1f + 2f * safeEdgeFill.padFractionX)).roundToInt().coerceAtLeast(1)
                            val extH = (geom.displayHeight * (1f + 2f * safeEdgeFill.padFractionY)).roundToInt().coerceAtLeast(1)
                            withTransform({
                                translate(left = cx, top = cy)
                                rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                                translate(
                                    left = geom.localShiftX - extW * 0.5f,
                                    top = geom.localShiftY - extH * 0.5f
                                )
                            }) {
                                drawImage(
                                    image = extImg,
                                    dstOffset = IntOffset.Zero,
                                    dstSize = IntSize(extW, extH)
                                )
                            }
                        }
                        // Crisp animated GIF frame on top
                        withTransform({
                            translate(left = cx, top = cy)
                            rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                            translate(
                                left = geom.localShiftX - geom.displayWidth * 0.5f,
                                top = geom.localShiftY - geom.displayHeight * 0.5f
                            )
                        }) {
                            drawImage(
                                image = currentFrame,
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(dispWInt, dispHInt)
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to adaptiveStyle.topScrimColor,
                                    0.62f to adaptiveStyle.bottomScrimColor,
                                    1.0f to adaptiveStyle.bottomScrimColor.copy(
                                        alpha = adaptiveStyle.bottomScrimColor.alpha * 0.7f
                                    )
                                )
                            )
                        )
                )
            }
        }
    }
}

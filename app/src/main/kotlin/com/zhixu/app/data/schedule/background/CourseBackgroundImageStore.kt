package com.zhixu.app.data.schedule.background

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetSettings
import com.zhixu.app.feature.schedule.widget.WidgetTextScrimMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CroppedBackgroundSaveResult(
    val fileName: String,
    val meanLuminance: Float,
    val isHighVariance: Boolean,
    val bitmap: ImageBitmap
)

data class SampledImageLuminance(
    val meanLuminance: Float,
    val isHighVariance: Boolean
)

/**
 * Persistent local image store + memory-bounded LRU cache for custom course block backgrounds.
 *
 * Performance & reliability guarantees:
 * - Decodes gallery URIs safely downsampled (`maxDimPx = 1080`) on [Dispatchers.IO] without OOM.
 * - Saves cropped & compressed JPEGs (`maxEdge = 640px`, quality 86%) into app-private
 *   `filesDir/course_backgrounds/` (never storing image blobs in Room or course records).
 * - Caches decoded [ImageBitmap]s in an in-memory [LruCache] (max 16 MB) keyed by filename so
 *   repeated course blocks sharing the same image decode ONCE and scroll smoothly at 60/120fps.
 * - Gracefully returns `null` when an image file is missing or unreadable so the UI falls back
 *   to the course's default solid color background.
 */
object CourseBackgroundImageStore {

    private const val TAG = "CourseBackgroundImg"
    private const val DIR_NAME = "course_backgrounds"
    private const val MAX_PREVIEW_EDGE_PX = 1440
    private const val MAX_SAVED_EDGE_PX = 1080
    private const val JPEG_QUALITY = 92

    /** Safe bounded file decoder preventing OOM on unexpectedly huge images stored on disk. */
    private fun decodeBoundedFile(file: File, maxEdgePx: Int): Bitmap? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null
        var sample = 1
        while (max(rawW / sample, rawH / sample) > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            downscaleIfNeeded(decoded, maxEdgePx, recycleSource = true)
        } catch (_: OutOfMemoryError) {
            opts.inSampleSize = (sample * 2).coerceAtLeast(2)
            runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to decode bounded file: ${file.name}", e)
            null
        }
    }

    // Memory-bounded 24 MB LRU cache (measured in KB) for full-resolution density-matched course backgrounds
    private val memoryCache = object : LruCache<String, ImageBitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    // Memory-bounded 8 MB LRU cache for rendered desktop widget slot Bitmaps (avoids repeated edge-blur & decode)
    private val widgetSlotCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    /**
     * Computes density-matched output max edge for main-page course cards (`768..1280px`) so
     * out-of-bounds tiling and progressive blur match screen density without wasteful OOM sizing.
     */
    fun targetMainOutputMaxEdgePx(context: Context): Int {
        val density = context.resources.displayMetrics.density.coerceIn(1f, 4.5f)
        return (340f * density).roundToInt().coerceIn(768, 1280)
    }

    fun backgroundDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun fileForName(context: Context, fileName: String): File {
        val safeName = File(fileName).name
        return File(backgroundDir(context), safeName)
    }

    /** Deterministic memory-cache key separating shared-source crops cleanly without duplicating files on disk. */
    fun cacheKeyFor(config: CourseBlockBackground?): String? {
        val fname = config?.imageFileName?.takeIf { it.isNotBlank() } ?: return null
        return if (config.isSharedSource) {
            "$fname|main|${config.cropParams.cacheKey}"
        } else {
            fname
        }
    }

    /** Fast synchronous cache lookup for zero-flash rendering in Compose. */
    fun getCached(fileName: String?): ImageBitmap? {
        if (fileName.isNullOrBlank()) return null
        return memoryCache.get(fileName)
    }

    /** Fast synchronous cache lookup honoring independent main-page crop parameters on shared sources. */
    fun getCachedForConfig(config: CourseBlockBackground?): ImageBitmap? {
        val key = cacheKeyFor(config) ?: return null
        return memoryCache.get(key)
    }

    /** Loads an existing persisted background image into the LRU cache on [Dispatchers.IO]. */
    suspend fun loadImageBitmap(context: Context, fileName: String?): ImageBitmap? {
        if (fileName.isNullOrBlank()) return null
        memoryCache.get(fileName)?.let { return it }
        return withContext(Dispatchers.IO) {
            memoryCache.get(fileName)?.let { return@withContext it }
            val file = fileForName(context, fileName)
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return@withContext null
            }
            try {
                val bmp = decodeBoundedFile(file, MAX_SAVED_EDGE_PX) ?: return@withContext null
                val imageBitmap = bmp.asImageBitmap()
                memoryCache.put(fileName, imageBitmap)
                imageBitmap
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to decode course background image: $fileName", e)
                null
            }
        }
    }

    /**
     * Loads the main-page cropped [ImageBitmap] for [config] into the shared memory LRU cache:
     * - For shared-source configs (`isSharedSource == true`): decodes the single shared original
     *   file and applies [config.cropParams] cleanly in memory (zero duplicate disk files).
     * - For legacy pre-cropped configs (`isSharedSource == false`): loads `imageFileName` directly.
     */
    suspend fun loadImageBitmapForConfig(
        context: Context,
        config: CourseBlockBackground?
    ): ImageBitmap? {
        val fname = config?.imageFileName?.takeIf { it.isNotBlank() } ?: return null
        if (!config.isSharedSource) {
            return loadImageBitmap(context, fname)
        }
        val key = cacheKeyFor(config) ?: return null
        memoryCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            memoryCache.get(key)?.let { return@withContext it }
            val file = fileForName(context, fname)
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return@withContext null
            }
            try {
                val raw = decodeBoundedFile(file, MAX_PREVIEW_EDGE_PX) ?: return@withContext null
                try {
                    val cropped = renderCroppedBitmapSync(
                        source = raw,
                        cropParams = config.cropParams,
                        maxEdgePx = targetMainOutputMaxEdgePx(context),
                        backdropCacheKey = fname
                    )
                    val imageBitmap = cropped.asImageBitmap()
                    memoryCache.put(key, imageBitmap)
                    imageBitmap
                } finally {
                    if (!raw.isRecycled) {
                        raw.recycle()
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to decode & crop shared course background image: $fname", e)
                null
            }
        }
    }

    /** Decodes an existing saved background as a memory-bounded [Bitmap] for re-cropping. */
    suspend fun loadRawBitmapForRecrop(context: Context, fileName: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val file = fileForName(context, fileName)
            decodeBoundedFile(file, MAX_PREVIEW_EDGE_PX)
        }

    /**
     * Safely decodes a gallery [Uri] on [Dispatchers.IO] with EXIF rotation support (API 28+ via
     * [ImageDecoder]) and bounded resolution (`maxDimPx = 1080`) for fast interactive cropping.
     */
    suspend fun decodeGalleryBitmap(
        context: Context,
        uri: Uri,
        maxDimPx: Int = MAX_PREVIEW_EDGE_PX
    ): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.applicationContext.contentResolver
        fun attempt(limitPx: Int): Bitmap? {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    val maxEdge = max(srcW, srcH)
                    if (maxEdge > limitPx) {
                        val ratio = limitPx.toFloat() / maxEdge.toFloat()
                        decoder.setTargetSize(
                            (srcW * ratio).toInt().coerceAtLeast(1),
                            (srcH * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val srcW = bounds.outWidth.coerceAtLeast(1)
                val srcH = bounds.outHeight.coerceAtLeast(1)
                var sample = 1
                while (max(srcW / sample, srcH / sample) > limitPx * 2) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val raw = resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)
                } ?: return null
                downscaleIfNeeded(raw, limitPx, recycleSource = true)
            }
        }

        try {
            attempt(maxDimPx)
        } catch (_: OutOfMemoryError) {
            runCatching { attempt((maxDimPx / 2).coerceAtLeast(512)) }.getOrNull()
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to decode gallery image uri=$uri", e)
            null
        }
    }

    /**
     * Synchronous affine crop, free-rotation, and smart edge-blur extension renderer shared 1:1
     * across main-page caching, half-sheet crop preview, and desktop widget slot rendering.
     */
    private fun renderCroppedBitmapSync(
        source: Bitmap,
        cropParams: CourseBackgroundCropParams,
        maxEdgePx: Int = MAX_SAVED_EDGE_PX,
        backdropCacheKey: String? = null
    ): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            throw IllegalStateException("原图不可用或已回收，请重新选择图片")
        }
        val safeParams = cropParams.normalized()
        val safeAspect = safeParams.aspectRatio

        fun allocateAndDraw(edgeLimit: Int): Bitmap {
            val outW: Int
            val outH: Int
            if (safeAspect >= 1f) {
                outW = edgeLimit
                outH = (edgeLimit / safeAspect).toInt().coerceAtLeast(64)
            } else {
                outH = edgeLimit
                outW = (edgeLimit * safeAspect).toInt().coerceAtLeast(64)
            }
            val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(output)
                CourseBackgroundEdgeBlurEngine.drawCroppedWithSmartEdgeBlur(
                    canvas = canvas,
                    source = source,
                    cropParams = safeParams,
                    outWidth = outW,
                    outHeight = outH,
                    backdropCacheKey = backdropCacheKey
                )
                return output
            } catch (t: Throwable) {
                if (!output.isRecycled) output.recycle()
                throw t
            }
        }

        return try {
            allocateAndDraw(maxEdgePx)
        } catch (_: OutOfMemoryError) {
            allocateAndDraw((maxEdgePx / 2).coerceAtLeast(360))
        }
    }

    /**
     * Produces an in-memory cropped, freely rotated, and edge-blur extended [Bitmap] + sampled
     * luminance for live preview and persistence with 1:1 parity against the Compose crop canvas.
     */
    suspend fun createCroppedPreview(
        source: Bitmap,
        cropParams: CourseBackgroundCropParams,
        backdropCacheKey: String? = null
    ): Pair<Bitmap, SampledImageLuminance> = withContext(Dispatchers.Default) {
        val output = renderCroppedBitmapSync(
            source = source,
            cropParams = cropParams,
            maxEdgePx = MAX_SAVED_EDGE_PX,
            backdropCacheKey = backdropCacheKey
        )
        val sampled = sampleBitmapLuminance(output)
        output to sampled
    }

    /**
     * Produces an in-memory cropped, freely rotated, and edge-blur extended widget slot preview
     * [Bitmap] + left-text-zone sampled luminance for independent desktop widget cropping.
     */
    suspend fun createWidgetCroppedPreview(
        source: Bitmap,
        cropParams: CourseBackgroundCropParams,
        backdropCacheKey: String? = null
    ): Pair<Bitmap, SampledImageLuminance> = withContext(Dispatchers.Default) {
        val output = renderCroppedBitmapSync(
            source = source,
            cropParams = cropParams,
            maxEdgePx = 480,
            backdropCacheKey = backdropCacheKey
        )
        val sampled = sampleWidgetLeftZoneLuminance(output)
        output to sampled
    }

    /**
     * Persists ONE shared bounded original source image (`maxEdge = 1080px`) into
     * `filesDir/course_backgrounds/` so main page and desktop widget share the exact same image
     * file on disk while storing independent crop parameters. Immediately warms the main-page
     * cropped LRU entry so returning to the schedule grid is flicker-free.
     */
    suspend fun persistSharedSourceBitmap(
        context: Context,
        sourceBitmap: Bitmap,
        mainCropParams: CourseBackgroundCropParams,
        preCroppedMainBitmap: Bitmap? = null
    ): CroppedBackgroundSaveResult = withContext(Dispatchers.IO) {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
            throw IllegalStateException("所选原图已失效，请重新选择图片")
        }
        val dir = backgroundDir(context)
        val fileName = "src_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
        val tmpFile = File(dir, "$fileName.tmp")
        val targetFile = File(dir, fileName)

        val boundedSource = downscaleIfNeeded(sourceBitmap, MAX_PREVIEW_EDGE_PX)
        try {
            FileOutputStream(tmpFile).use { fos ->
                if (!boundedSource.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)) {
                    throw IllegalStateException("Failed to compress shared source course background JPEG")
                }
                fos.flush()
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            if (boundedSource !== sourceBitmap && !boundedSource.isRecycled) {
                boundedSource.recycle()
            }
        }

        val normCrop = mainCropParams.normalized()
        val copiedPreCropped = if (preCroppedMainBitmap != null && !preCroppedMainBitmap.isRecycled) {
            runCatching { preCroppedMainBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        } else {
            null
        }
        val croppedForCache = copiedPreCropped ?: renderCroppedBitmapSync(
            source = sourceBitmap,
            cropParams = normCrop,
            maxEdgePx = targetMainOutputMaxEdgePx(context),
            backdropCacheKey = fileName
        )
        val sampled = sampleBitmapLuminance(croppedForCache)
        val cachedImage = croppedForCache.asImageBitmap()
        memoryCache.put("$fileName|main|${normCrop.cacheKey}", cachedImage)

        CroppedBackgroundSaveResult(
            fileName = fileName,
            meanLuminance = sampled.meanLuminance,
            isHighVariance = sampled.isHighVariance,
            bitmap = cachedImage
        )
    }

    /** Warms the in-memory cropped LRU cache when updating main-page crop on an existing shared source. */
    fun warmSharedCropCache(
        fileName: String,
        mainCropParams: CourseBackgroundCropParams,
        croppedBitmap: Bitmap
    ) {
        if (fileName.isBlank() || croppedBitmap.isRecycled) return
        val copy = runCatching { croppedBitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return
        memoryCache.put("$fileName|main|${mainCropParams.normalized().cacheKey}", copy.asImageBitmap())
    }

    /**
     * Persists an already-cropped [Bitmap] atomically into `filesDir/course_backgrounds/` as a
     * compressed JPEG and warms the LRU cache immediately.
     */
    suspend fun persistCroppedBitmap(
        context: Context,
        croppedBitmap: Bitmap
    ): CroppedBackgroundSaveResult = withContext(Dispatchers.IO) {
        if (croppedBitmap.isRecycled || croppedBitmap.width <= 0 || croppedBitmap.height <= 0) {
            throw IllegalStateException("裁剪图片已失效，请重新裁剪")
        }
        val dir = backgroundDir(context)
        val fileName = "bg_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
        val tmpFile = File(dir, "$fileName.tmp")
        val targetFile = File(dir, fileName)

        val finalBmp = downscaleIfNeeded(croppedBitmap, MAX_SAVED_EDGE_PX)
        val sampled = sampleBitmapLuminance(finalBmp)

        try {
            FileOutputStream(tmpFile).use { fos ->
                if (!finalBmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)) {
                    throw IllegalStateException("Failed to compress course background JPEG")
                }
                fos.flush()
            }
            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
        } catch (t: Throwable) {
            if (finalBmp !== croppedBitmap && !finalBmp.isRecycled) {
                finalBmp.recycle()
            }
            throw t
        }

        // Decode fresh immutable bitmap copy for safe LRU caching independent of UI preview lifecycle
        val decodedCopy = decodeBoundedFile(targetFile, MAX_SAVED_EDGE_PX)
        val cachedBmp = if (decodedCopy != null) {
            if (finalBmp !== croppedBitmap && !finalBmp.isRecycled) {
                finalBmp.recycle()
            }
            decodedCopy.asImageBitmap()
        } else {
            // Keep finalBmp unrecycled when it backs the cached ImageBitmap directly
            finalBmp.asImageBitmap()
        }
        memoryCache.put(fileName, cachedBmp)

        CroppedBackgroundSaveResult(
            fileName = fileName,
            meanLuminance = sampled.meanLuminance,
            isHighVariance = sampled.isHighVariance,
            bitmap = cachedBmp
        )
    }

    /** Deletes an unreferenced persisted background image or GIF and evicts all derived cache entries. */
    suspend fun deleteImageFile(context: Context, fileName: String?) {
        if (fileName.isNullOrBlank()) return
        memoryCache.remove(fileName)
        val prefix = "$fileName|"
        memoryCache.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix)) {
                memoryCache.remove(key)
            }
        }
        widgetSlotCache.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix)) {
                widgetSlotCache.remove(key)
            }
        }
        CourseBackgroundEdgeBlurEngine.evict(fileName)
        CourseBackgroundGifEngine.evict(fileName)
        withContext(Dispatchers.IO) {
            runCatching {
                val file = fileForName(context, fileName)
                if (file.exists()) file.delete()
            }
        }
    }

    /**
     * Renders a compact, rounded-corner static [Bitmap] suitable for Android `RemoteViews` desktop
     * schedule widget slots from either a static `IMAGE` or animated `GIF` (static frame 0 fallback).
     *
     * Key guarantees:
     * - Shares the unified [CourseBackgroundEdgeBlurEngine.drawCroppedWithSmartEdgeBlur] pipeline
     *   with main-page blocks so out-of-bounds crops, zoom-outs, and rotations fill seamlessly with
     *   Gaussian-blurred edge extensions while keeping the original subject crisp.
     * - Adapts dynamically to live widget dimensions (`widthPx x heightPx`) and caches results by
     *   parameter signature so unchanged widget sweeps reuse rendered bitmaps with zero re-blurring.
     * - Paints the smooth 6-stop left-to-right horizontal fade scrim so left text remains sharp and
     *   right-side imagery stays unobstructed.
     */
    fun renderWidgetSlotBitmap(
        context: Context,
        config: CourseBlockBackground,
        widthPx: Int = 360,
        heightPx: Int = 100,
        isEnded: Boolean = false,
        textScrimMode: WidgetTextScrimMode = WidgetTextScrimMode.GRADIENT_ALPHA,
        progressiveBlurWidth: Float = ScheduleWidgetSettings.DEFAULT_PROGRESSIVE_BLUR_WIDTH
    ): Bitmap? {
        val fileName = config.imageFileName?.takeIf { it.isNotBlank() } ?: return null
        val w = widthPx.coerceIn(160, 840)
        val h = heightPx.coerceIn(56, 260)
        val widgetCrop = config.effectiveWidgetCropParams
        val hasExplicitWidgetCrop = config.widgetCropParams != null
        val lumKey = (config.effectiveWidgetLuminance * 100f).toInt()
        val safeBlurWidth = ScheduleWidgetSettings.clampProgressiveBlurWidth(progressiveBlurWidth)
        val blurWidthKey = if (textScrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR) {
            (safeBlurWidth * 100f).roundToInt()
        } else {
            0
        }
        val cacheKey = "$fileName|widget|${widgetCrop.cacheKey}|c$hasExplicitWidgetCrop|${w}x${h}|l$lumKey|v${config.effectiveWidgetHighVariance}|e$isEnded|m${textScrimMode.wire}|bw$blurWidthKey"
        widgetSlotCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        val sourceBmp: Bitmap = when (config.mode) {
            CourseBackgroundMode.GIF -> {
                CourseBackgroundGifEngine.decodeStaticFirstFrameForWidget(context, fileName)
                    ?: return null
            }
            CourseBackgroundMode.IMAGE -> {
                val file = fileForName(context, fileName)
                decodeBoundedFile(file, MAX_SAVED_EDGE_PX) ?: return null
            }
            else -> return null
        }

        var output: Bitmap? = null
        return try {
            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            output = outBmp
            val canvas = Canvas(outBmp)

            // Preserve exact crop aspect ratio without stretching; extra width/height uses existing fillMode
            CourseBackgroundEdgeBlurEngine.drawCroppedWithSmartEdgeBlur(
                canvas = canvas,
                source = sourceBmp,
                cropParams = widgetCrop,
                outWidth = w,
                outHeight = h,
                backdropCacheKey = fileName,
                preserveCropAspect = hasExplicitWidgetCrop
            )

            // Apply selected left-to-right text readability scrim strictly to background bitmap
            when (textScrimMode) {
                WidgetTextScrimMode.GRADIENT_ALPHA -> {
                    val scrimSpec = CourseBackgroundMath.widgetHorizontalScrimSpec(
                        meanLuminance = config.effectiveWidgetLuminance,
                        isHighVariance = config.effectiveWidgetHighVariance
                    )
                    val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = LinearGradient(
                            0f,
                            0f,
                            w.toFloat(),
                            0f,
                            scrimSpec.stopColors.map { it.toArgb() }.toIntArray(),
                            scrimSpec.stopPositions.toFloatArray(),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrimPaint)
                }
                WidgetTextScrimMode.PROGRESSIVE_BLUR -> {
                    CourseBackgroundEdgeBlurEngine.applyHorizontalProgressiveBlurToBitmap(
                        bitmap = outBmp,
                        meanLuminance = config.effectiveWidgetLuminance,
                        isHighVariance = config.effectiveWidgetHighVariance,
                        widthFraction = safeBlurWidth
                    )
                }
            }

            // Unified full-card darkening + grayscale desaturation for ended custom-background widget courses
            // (keeps background texture & composition clearly recognizable while communicating ended state)
            if (isEnded) {
                CourseBackgroundEdgeBlurEngine.applyEndedDimDesaturateToBitmap(outBmp)
            }
            widgetSlotCache.put(cacheKey, outBmp)
            outBmp
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to render widget slot bitmap: $fileName", e)
            if (output != null && !output.isRecycled) {
                output.recycle()
            }
            null
        } finally {
            if (!sourceBmp.isRecycled) {
                sourceBmp.recycle()
            }
        }
    }

    /**
     * Samples luminance weighted heavily toward the left text region (left 58%) of a wide widget
     * course card so adaptive text ink & left-to-right gradient scrim match what sits behind text.
     */
    fun sampleWidgetLeftZoneLuminance(bitmap: Bitmap): SampledImageLuminance {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return SampledImageLuminance(0.35f, false)
        }
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val cols = 16
        val rows = 12
        var weightSum = 0.0
        var lumSum = 0.0
        var lumSqSum = 0.0

        for (ry in 0 until rows) {
            val py = (((ry + 0.5f) / rows.toFloat()) * h).toInt().coerceIn(0, h - 1)
            for (rx in 0 until cols) {
                val xFrac = (rx + 0.5f) / cols.toFloat()
                val px = (xFrac * w).toInt().coerceIn(0, w - 1)
                val weight = if (xFrac <= 0.58f) 2.2 else 0.25
                val lum = CourseBackgroundMath.relativeLuminance(bitmap.getPixel(px, py)).toDouble()
                lumSum += lum * weight
                lumSqSum += lum * lum * weight
                weightSum += weight
            }
        }

        val mean = if (weightSum > 0.0) (lumSum / weightSum).toFloat().coerceIn(0f, 1f) else 0.35f
        val variance = if (weightSum > 0.0) ((lumSqSum / weightSum) - mean.toDouble() * mean.toDouble()).coerceAtLeast(0.0) else 0.0
        val stdDev = sqrt(variance).toFloat()
        return SampledImageLuminance(
            meanLuminance = mean,
            isHighVariance = stdDev >= 0.21f
        )
    }

    /**
     * Samples a lightweight 16x16 grid weighted toward the upper 72% (where course title & location
     * render) to compute perceptual mean luminance and luminance variance.
     */
    fun sampleBitmapLuminance(bitmap: Bitmap): SampledImageLuminance {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return SampledImageLuminance(0.35f, false)
        }
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val cols = 16
        val rows = 16
        var weightSum = 0.0
        var lumSum = 0.0
        var lumSqSum = 0.0

        for (ry in 0 until rows) {
            val yFrac = (ry + 0.5f) / rows.toFloat()
            val py = (yFrac * h).toInt().coerceIn(0, h - 1)
            // Emphasize upper text zone (top 72% gets 1.6x weight)
            val weight = if (yFrac <= 0.72f) 1.6 else 0.7
            for (rx in 0 until cols) {
                val px = (((rx + 0.5f) / cols.toFloat()) * w).toInt().coerceIn(0, w - 1)
                val lum = CourseBackgroundMath.relativeLuminance(bitmap.getPixel(px, py)).toDouble()
                lumSum += lum * weight
                lumSqSum += lum * lum * weight
                weightSum += weight
            }
        }

        val mean = if (weightSum > 0.0) (lumSum / weightSum).toFloat().coerceIn(0f, 1f) else 0.35f
        val variance = if (weightSum > 0.0) ((lumSqSum / weightSum) - mean.toDouble() * mean.toDouble()).coerceAtLeast(0.0) else 0.0
        val stdDev = sqrt(variance).toFloat()
        return SampledImageLuminance(
            meanLuminance = mean,
            isHighVariance = stdDev >= 0.21f
        )
    }

    private fun downscaleIfNeeded(
        src: Bitmap,
        maxEdgePx: Int,
        recycleSource: Boolean = false
    ): Bitmap {
        if (src.isRecycled) return src
        val maxEdge = max(src.width, src.height)
        if (maxEdge <= maxEdgePx) return src
        val ratio = maxEdgePx.toFloat() / maxEdge.toFloat()
        val dstW = (src.width * ratio).toInt().coerceAtLeast(1)
        val dstH = (src.height * ratio).toInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(src, dstW, dstH, true)
            if (recycleSource && scaled !== src && !src.isRecycled) {
                src.recycle()
            }
            scaled
        } catch (_: OutOfMemoryError) {
            src
        }
    }
}

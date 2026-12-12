package com.zhixu.app.data.schedule.background

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin pixel buffer representing a source image extended outward on all 4 sides using
 * normal-order tiling (`1234 -> 1234-1234-1234`, strictly NO mirroring or flipping):
 * - [CourseBackgroundFillMode.IMAGE_STITCH]: crisp unmodified normal-order repeat.
 * - [CourseBackgroundFillMode.GRADIENT_BLUR]: progressive outward Gaussian blur built directly
 *   on top of the exact same normal-order repeated base.
 */
data class ExtendedBlurRaw(
    val width: Int,
    val height: Int,
    val sourceWorkWidth: Int,
    val sourceWorkHeight: Int,
    val padPx: Int,
    val pixelsArgb: IntArray,
    val fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR
) {
    val padFractionX: Float
        get() = padPx.toFloat() / sourceWorkWidth.coerceAtLeast(1).toFloat()

    val padFractionY: Float
        get() = padPx.toFloat() / sourceWorkHeight.coerceAtLeast(1).toFloat()
}

/**
 * Cached extended backdrop shared by the interactive Compose cropper, main-page static & animated
 * GIF course blocks, and desktop schedule widget renderer.
 */
@Immutable
data class ExtendedBlurBackdrop(
    val androidBitmap: Bitmap,
    val composeImage: ImageBitmap,
    val padFractionX: Float,
    val padFractionY: Float,
    val fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR
)

/**
 * Unified lightweight out-of-bounds background fill engine shared across main-page course blocks,
 * desktop schedule widgets, inline crop previews, and animated GIF backgrounds.
 *
 * Both fill modes share the exact same normal-order repeating base (`1234 -> 1234-1234-1234` along
 * both horizontal and vertical axes, with ZERO mirroring, flipping, or distortion):
 * 1. **[CourseBackgroundFillMode.IMAGE_STITCH]**: Direct crisp normal-order repetition via
 *    `Shader.TileMode.REPEAT` (no extra softening or warping).
 * 2. **[CourseBackgroundFillMode.GRADIENT_BLUR]**: Builds a 4-level separable Gaussian blur
 *    pyramid directly over the normal-order repeated canvas and blends continuously outward by
 *    Euclidean distance outside the original image rect so the subject remains crisp while blur
 *    smoothly deepens outward.
 */
object CourseBackgroundEdgeBlurEngine {

    private const val BLUR_WORK_MAX_EDGE_PX: Int = 156
    private const val STITCH_WORK_MAX_EDGE_PX: Int = 220
    private const val DEFAULT_PAD_RATIO: Float = 0.80f

    // Bounded 12 MB LRU cache of extended backdrops keyed by "$sourceKey|$fillMode|$spanBucket"
    private val backdropCache = object : LruCache<String, ExtendedBlurBackdrop>(12 * 1024) {
        override fun sizeOf(key: String, value: ExtendedBlurBackdrop): Int {
            val bytes = value.androidBitmap.width.toLong() * value.androidBitmap.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun getCachedBackdrop(
        cacheKey: String?,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR,
        spanBucket: Int = 1
    ): ExtendedBlurBackdrop? {
        if (cacheKey.isNullOrBlank()) return null
        val bucket = if (fillMode == CourseBackgroundFillMode.GRADIENT_BLUR) spanBucket.coerceIn(0, 2) else 0
        return backdropCache.get("$cacheKey|${fillMode.wire}|b$bucket")
    }

    fun evict(cacheKeyPrefix: String?) {
        if (cacheKeyPrefix.isNullOrBlank()) return
        backdropCache.remove(cacheKeyPrefix)
        val prefix = "$cacheKeyPrefix|"
        backdropCache.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix)) {
                backdropCache.remove(key)
            }
        }
    }

    /**
     * Wraps any integer coordinate cleanly into `[0 until length]` in strictly normal repeating
     * order (`1234 -> ...1234-1234-1234...`), NEVER mirroring or reversing.
     */
    fun repeatIndex(coord: Int, length: Int): Int {
        if (length <= 1) return 0
        val mod = coord % length
        return if (mod < 0) mod + length else mod
    }

    /**
     * Quantizes the crop's actual max corner overflow distance (relative to `max(dispW, dispH)`)
     * into 3 smooth span buckets (`0 = compact`, `1 = standard`, `2 = wide`) so progressive blur
     * adapts naturally to both small rotated corners and large zoom-outs while remaining cacheable.
     */
    fun computeDynamicSpanBucket(
        geom: FreeRotatedCropGeometry,
        viewportWidth: Float,
        viewportHeight: Float
    ): Pair<Int, Float> {
        val halfVw = viewportWidth.coerceAtLeast(1f) * 0.5f
        val halfVh = viewportHeight.coerceAtLeast(1f) * 0.5f
        val halfDispW = geom.displayWidth.coerceAtLeast(1f) * 0.5f
        val halfDispH = geom.displayHeight.coerceAtLeast(1f) * 0.5f
        val rad = -geom.rotationDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = kotlin.math.sin(rad).toFloat()

        var maxOver = 0f
        val signsX = floatArrayOf(-1f, 1f, 1f, -1f)
        val signsY = floatArrayOf(-1f, -1f, 1f, 1f)
        for (i in 0 until 4) {
            val vx = signsX[i] * halfVw
            val vy = signsY[i] * halfVh
            val rx = vx * c - vy * s - geom.localShiftX
            val ry = vx * s + vy * c - geom.localShiftY
            val ox = (abs(rx) - halfDispW).coerceAtLeast(0f)
            val oy = (abs(ry) - halfDispH).coerceAtLeast(0f)
            val d = hypot(ox, oy)
            if (d > maxOver) maxOver = d
        }
        val refEdge = max(geom.displayWidth, geom.displayHeight).coerceAtLeast(1f)
        val overflowRatio = maxOver / refEdge
        return when {
            overflowRatio < 0.24f -> 0 to 0.45f
            overflowRatio < 0.58f -> 1 to 0.78f
            else -> 2 to 1.00f
        }
    }

    /**
     * Pure-Kotlin unified dispatcher building extended out-of-bounds pixels for either
     * [CourseBackgroundFillMode.GRADIENT_BLUR] or [CourseBackgroundFillMode.IMAGE_STITCH] on top
     * of the exact same normal-order repeated pixel grid (`1234 -> 1234-1234-1234`).
     */
    fun buildExtendedPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        fillMode: CourseBackgroundFillMode,
        padRatio: Float = DEFAULT_PAD_RATIO,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurRaw = when (fillMode) {
        CourseBackgroundFillMode.GRADIENT_BLUR -> buildProgressiveBlurPixels(
            sourcePixels = sourcePixels,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            padRatio = padRatio,
            gradientSpanScale = gradientSpanScale
        )
        CourseBackgroundFillMode.IMAGE_STITCH -> buildStitchedExtensionPixels(
            sourcePixels = sourcePixels,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            padRatio = padRatio
        )
    }

    /** Convenience entry point defaulting to progressive gradient blur over normal-order repeat. */
    fun buildExtendedBlurredPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        padRatio: Float = DEFAULT_PAD_RATIO,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurRaw = buildProgressiveBlurPixels(
        sourcePixels = sourcePixels,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        padRatio = padRatio,
        gradientSpanScale = gradientSpanScale
    )

    /**
     * Shared normal-order repeat canvas builder (`1234 -> 1234-1234-1234` horizontally & vertically).
     * Strictly preserves original pixel order and orientation with ZERO mirroring, flipping, or blur.
     */
    private fun buildNormalRepeatCanvas(
        opaqueSrc: IntArray,
        w: Int,
        h: Int,
        padPx: Int
    ): IntArray {
        val extW = w + padPx * 2
        val extH = h + padPx * 2
        val repeated = IntArray(extW * extH)
        for (ey in 0 until extH) {
            val ry = repeatIndex(ey - padPx, h)
            val dstRow = ey * extW
            val srcRow = ry * w
            for (ex in 0 until extW) {
                val rx = repeatIndex(ex - padPx, w)
                repeated[dstRow + ex] = opaqueSrc[srcRow + rx]
            }
        }
        return repeated
    }

    /**
     * Normal-Order Direct Repeat Stitching (`IMAGE_STITCH`):
     * Extends out-of-bounds margins by directly repeating the original image in normal order
     * (`1234 -> 1234-1234-1234`) both horizontally and vertically, with NO mirroring, NO flipping,
     * and NO extra softening or distortion.
     */
    fun buildStitchedExtensionPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        padRatio: Float = DEFAULT_PAD_RATIO
    ): ExtendedBlurRaw {
        val w = sourceWidth.coerceAtLeast(1)
        val h = sourceHeight.coerceAtLeast(1)
        val safePadRatio = padRatio.coerceIn(0.25f, 1.25f)
        val maxEdge = max(w, h)
        val padPx = (maxEdge * safePadRatio).roundToInt().coerceIn(8, 132)
        val extW = w + padPx * 2
        val extH = h + padPx * 2

        val opaqueSrc = flattenToOpaque(sourcePixels, w, h)
        val repeated = buildNormalRepeatCanvas(opaqueSrc, w, h, padPx)

        return ExtendedBlurRaw(
            width = extW,
            height = extH,
            sourceWorkWidth = w,
            sourceWorkHeight = h,
            padPx = padPx,
            pixelsArgb = repeated,
            fillMode = CourseBackgroundFillMode.IMAGE_STITCH
        )
    }

    /**
     * Progressive Outward Gaussian Blur (`GRADIENT_BLUR`):
     * - Starts from the EXACT same normal-order repeated canvas (`1234 -> 1234-1234-1234`, zero
     *   mirroring or flipping).
     * - Builds 4 pyramid blur levels (`r = 0, light, medium, deep`) and blends continuously by
     *   Euclidean distance outside the original image rect so the subject stays crisp while blur
     *   deepens smoothly outward.
     */
    fun buildProgressiveBlurPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        padRatio: Float = DEFAULT_PAD_RATIO,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurRaw {
        val w = sourceWidth.coerceAtLeast(1)
        val h = sourceHeight.coerceAtLeast(1)
        val safePadRatio = padRatio.coerceIn(0.25f, 1.25f)
        val maxEdge = max(w, h)
        val padPx = (maxEdge * safePadRatio).roundToInt().coerceIn(8, 124)
        val extW = w + padPx * 2
        val extH = h + padPx * 2

        val opaqueSrc = flattenToOpaque(sourcePixels, w, h)

        // Exact normal-order repeated base (1234 -> 1234-1234-1234, NO mirroring/flipping)
        val level0 = buildNormalRepeatCanvas(opaqueSrc, w, h, padPx)

        // Build 3 progressively blurred pyramid levels directly from the normal-order repeated base
        val r1 = (maxEdge * 0.028f).roundToInt().coerceIn(2, 6)
        val r2 = (maxEdge * 0.072f).roundToInt().coerceIn(r1 + 2, 13)
        val r3 = (maxEdge * 0.145f).roundToInt().coerceIn(r2 + 3, 24)

        val level1 = level0.copyOf().also { boxBlur3PassOpaqueArgb(it, extW, extH, r1) }
        val level2 = level0.copyOf().also { boxBlur3PassOpaqueArgb(it, extW, extH, r2) }
        val level3 = level0.copyOf().also { boxBlur3PassOpaqueArgb(it, extW, extH, r3) }

        // Composite progressive distance-based blur strictly outside the original image rect
        val out = IntArray(extW * extH)
        val gradSpan = (padPx * gradientSpanScale.coerceIn(0.32f, 1.15f)).coerceAtLeast(4f)
        for (ey in 0 until extH) {
            val sy = ey - padPx
            val dy = when {
                sy < 0 -> -sy
                sy >= h -> sy - (h - 1)
                else -> 0
            }
            val row = ey * extW
            for (ex in 0 until extW) {
                val sx = ex - padPx
                val dx = when {
                    sx < 0 -> -sx
                    sx >= w -> sx - (w - 1)
                    else -> 0
                }
                val idx = row + ex
                if (dx == 0 && dy == 0) {
                    out[idx] = level0[idx]
                    continue
                }
                val dist = hypot(dx.toFloat(), dy.toFloat())
                val rawT = (dist / gradSpan).coerceIn(0f, 1f)
                val smoothT = smoothstep(rawT).pow(0.92f)
                out[idx] = when {
                    smoothT <= 0.24f -> {
                        val local = (smoothT / 0.24f).coerceIn(0f, 1f)
                        blendRgb(level0[idx], level1[idx], smoothstep(local))
                    }
                    smoothT <= 0.60f -> {
                        val local = ((smoothT - 0.24f) / 0.36f).coerceIn(0f, 1f)
                        blendRgb(level1[idx], level2[idx], smoothstep(local))
                    }
                    else -> {
                        val local = ((smoothT - 0.60f) / 0.40f).coerceIn(0f, 1f)
                        blendRgb(level2[idx], level3[idx], smoothstep(local))
                    }
                }
            }
        }

        return ExtendedBlurRaw(
            width = extW,
            height = extH,
            sourceWorkWidth = w,
            sourceWorkHeight = h,
            padPx = padPx,
            pixelsArgb = out,
            fillMode = CourseBackgroundFillMode.GRADIENT_BLUR
        )
    }

    private fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun flattenToOpaque(sourcePixels: IntArray, w: Int, h: Int): IntArray {
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var opaqueCount = 0L
        val srcSize = min(sourcePixels.size, w * h)
        for (i in 0 until srcSize) {
            val px = sourcePixels[i]
            val a = (px ushr 24) and 0xFF
            if (a >= 16) {
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
                opaqueCount++
            }
        }
        val bgR = if (opaqueCount > 0L) (sumR / opaqueCount).toInt().coerceIn(0, 255) else 40
        val bgG = if (opaqueCount > 0L) (sumG / opaqueCount).toInt().coerceIn(0, 255) else 44
        val bgB = if (opaqueCount > 0L) (sumB / opaqueCount).toInt().coerceIn(0, 255) else 52

        val opaqueSrc = IntArray(w * h)
        for (i in 0 until w * h) {
            val px = if (i < sourcePixels.size) sourcePixels[i] else 0
            val a = (px ushr 24) and 0xFF
            if (a >= 254) {
                opaqueSrc[i] = px or (0xFF shl 24)
            } else if (a == 0) {
                opaqueSrc[i] = (0xFF shl 24) or (bgR shl 16) or (bgG shl 8) or bgB
            } else {
                val invA = 255 - a
                val r = (((px ushr 16) and 0xFF) * a + bgR * invA) / 255
                val g = (((px ushr 8) and 0xFF) * a + bgG * invA) / 255
                val b = ((px and 0xFF) * a + bgB * invA) / 255
                opaqueSrc[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return opaqueSrc
    }

    /**
     * Fast $O(W \cdot H)$ 3-pass separable box blur approximating a true 2D Gaussian kernel.
     * Mutates [pixels] in-place using a single temporary buffer; guaranteed 100% opaque ARGB output.
     */
    fun boxBlur3PassOpaqueArgb(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (radius <= 0 || width <= 1 || height <= 1) return
        val temp = IntArray(width * height)
        val r = radius.coerceIn(1, max(width, height))
        repeat(3) {
            boxBlurHorizontal(pixels, temp, width, height, r)
            boxBlurVertical(temp, pixels, width, height, r)
        }
    }

    private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = r * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val px = src[row + k.coerceIn(0, w - 1)]
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outPx = src[row + (x - r).coerceIn(0, w - 1)]
                val inPx = src[row + (x + r + 1).coerceIn(0, w - 1)]
                sumR += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
                sumG += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
                sumB += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val window = r * 2 + 1
        for (x in 0 until w) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            for (k in -r..r) {
                val px = src[k.coerceIn(0, h - 1) * w + x]
                sumR += (px ushr 16) and 0xFF
                sumG += (px ushr 8) and 0xFF
                sumB += px and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)
                val outPx = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inPx = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                sumR += ((inPx ushr 16) and 0xFF) - ((outPx ushr 16) and 0xFF)
                sumG += ((inPx ushr 8) and 0xFF) - ((outPx ushr 8) and 0xFF)
                sumB += (inPx and 0xFF) - (outPx and 0xFF)
            }
        }
    }

    private fun blendRgb(a: Int, b: Int, weightB: Float): Int {
        val wb = (weightB.coerceIn(0f, 1f) * 256f).toInt()
        val wa = 256 - wb
        val r = ((((a ushr 16) and 0xFF) * wa) + (((b ushr 16) and 0xFF) * wb)) ushr 8
        val g = ((((a ushr 8) and 0xFF) * wa) + (((b ushr 8) and 0xFF) * wb)) ushr 8
        val bl = (((a and 0xFF) * wa) + ((b and 0xFF) * wb)) ushr 8
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }

    /** Builds or returns a cached [ExtendedBlurBackdrop] from raw ARGB pixels (ideal for GIFs). */
    fun buildBackdropFromRawPixels(
        cacheKey: String?,
        pixelsArgb: IntArray,
        width: Int,
        height: Int,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop {
        val bucket = if (fillMode == CourseBackgroundFillMode.GRADIENT_BLUR) spanBucket.coerceIn(0, 2) else 0
        val fullKey = cacheKey?.takeIf { it.isNotBlank() }?.let { "$it|${fillMode.wire}|b$bucket" }
        if (fullKey != null) {
            backdropCache.get(fullKey)?.let { return it }
        }
        val targetMaxEdge = when (fillMode) {
            CourseBackgroundFillMode.GRADIENT_BLUR -> BLUR_WORK_MAX_EDGE_PX
            CourseBackgroundFillMode.IMAGE_STITCH -> STITCH_WORK_MAX_EDGE_PX
        }
        val (workPixels, workW, workH) = downscalePixelsNearest(pixelsArgb, width, height, targetMaxEdge)
        val raw = buildExtendedPixels(
            sourcePixels = workPixels,
            sourceWidth = workW,
            sourceHeight = workH,
            fillMode = fillMode,
            gradientSpanScale = gradientSpanScale
        )
        val bmp = Bitmap.createBitmap(raw.pixelsArgb, raw.width, raw.height, Bitmap.Config.ARGB_8888)
        val backdrop = ExtendedBlurBackdrop(
            androidBitmap = bmp,
            composeImage = bmp.asImageBitmap(),
            padFractionX = raw.padFractionX,
            padFractionY = raw.padFractionY,
            fillMode = fillMode
        )
        if (fullKey != null) {
            backdropCache.put(fullKey, backdrop)
        }
        return backdrop
    }

    /** Synchronous cached backdrop lookup/generation for worker threads (image store & widgets). */
    fun getOrBuildBackdropSync(
        cacheKey: String?,
        sourceBitmap: Bitmap,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop {
        val baseKey = cacheKey?.takeIf { it.isNotBlank() }
            ?: "bmp_${System.identityHashCode(sourceBitmap)}_${sourceBitmap.width}x${sourceBitmap.height}"
        val bucket = if (fillMode == CourseBackgroundFillMode.GRADIENT_BLUR) spanBucket.coerceIn(0, 2) else 0
        val effectiveKey = "$baseKey|${fillMode.wire}|b$bucket"
        backdropCache.get(effectiveKey)?.let { return it }

        val targetMaxEdge = when (fillMode) {
            CourseBackgroundFillMode.GRADIENT_BLUR -> BLUR_WORK_MAX_EDGE_PX
            CourseBackgroundFillMode.IMAGE_STITCH -> STITCH_WORK_MAX_EDGE_PX
        }
        val srcW = sourceBitmap.width.coerceAtLeast(1)
        val srcH = sourceBitmap.height.coerceAtLeast(1)
        val maxEdge = max(srcW, srcH)
        val scaled: Bitmap
        val shouldRecycleScaled: Boolean
        if (maxEdge > targetMaxEdge) {
            val ratio = targetMaxEdge.toFloat() / maxEdge.toFloat()
            val dstW = (srcW * ratio).roundToInt().coerceAtLeast(1)
            val dstH = (srcH * ratio).roundToInt().coerceAtLeast(1)
            scaled = Bitmap.createScaledBitmap(sourceBitmap, dstW, dstH, true)
            shouldRecycleScaled = scaled !== sourceBitmap
        } else {
            scaled = sourceBitmap
            shouldRecycleScaled = false
        }

        val w = scaled.width.coerceAtLeast(1)
        val h = scaled.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (shouldRecycleScaled) {
            scaled.recycle()
        }

        val raw = buildExtendedPixels(
            sourcePixels = pixels,
            sourceWidth = w,
            sourceHeight = h,
            fillMode = fillMode,
            gradientSpanScale = gradientSpanScale
        )
        val extBmp = Bitmap.createBitmap(raw.pixelsArgb, raw.width, raw.height, Bitmap.Config.ARGB_8888)
        val backdrop = ExtendedBlurBackdrop(
            androidBitmap = extBmp,
            composeImage = extBmp.asImageBitmap(),
            padFractionX = raw.padFractionX,
            padFractionY = raw.padFractionY,
            fillMode = fillMode
        )
        backdropCache.put(effectiveKey, backdrop)
        return backdrop
    }

    /** Suspending off-main-thread backdrop builder for interactive Compose cropper & previews. */
    suspend fun getOrBuildBackdrop(
        cacheKey: String?,
        sourceBitmap: Bitmap,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.GRADIENT_BLUR,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop = withContext(Dispatchers.Default) {
        getOrBuildBackdropSync(
            cacheKey = cacheKey,
            sourceBitmap = sourceBitmap,
            fillMode = fillMode,
            spanBucket = spanBucket,
            gradientSpanScale = gradientSpanScale
        )
    }

    /**
     * Unified high-quality renderer shared by main-page static images and desktop widgets:
     * - Fast path when viewport fits strictly inside [source] (zero extra allocation or blur).
     * - **[CourseBackgroundFillMode.IMAGE_STITCH]**: Direct full-resolution normal-order repeating
     *   tiling (`Shader.TileMode.REPEAT`, `1234 -> 1234-1234-1234`, zero mirroring or softening).
     * - **[CourseBackgroundFillMode.GRADIENT_BLUR]**: Progressive outward Gaussian blur built on
     *   top of the exact same normal-order repeated base, keeping the original subject crisp.
     */
    fun drawCroppedWithSmartEdgeBlur(
        canvas: Canvas,
        source: Bitmap,
        cropParams: CourseBackgroundCropParams,
        outWidth: Int,
        outHeight: Int,
        backdropCacheKey: String? = null
    ) {
        val w = outWidth.coerceAtLeast(1)
        val h = outHeight.coerceAtLeast(1)
        val safeParams = cropParams.normalized()
        val geom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = source.width,
            sourceHeight = source.height,
            viewportWidth = w.toFloat(),
            viewportHeight = h.toFloat(),
            rotationDeg = safeParams.rotationDeg,
            userScale = safeParams.scale,
            offsetX = safeParams.offsetX,
            offsetY = safeParams.offsetY
        )

        val srcMatrix = Matrix().apply {
            postScale(
                geom.displayWidth / source.width.coerceAtLeast(1).toFloat(),
                geom.displayHeight / source.height.coerceAtLeast(1).toFloat()
            )
            postTranslate(
                geom.localShiftX - geom.displayWidth * 0.5f,
                geom.localShiftY - geom.displayHeight * 0.5f
            )
            postRotate(geom.rotationDeg)
            postTranslate(w * 0.5f, h * 0.5f)
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (!geom.hasOutOfBoundsArea) {
            canvas.drawBitmap(source, srcMatrix, bitmapPaint)
            return
        }

        // IMAGE_STITCH: Crisp direct normal-order repeat (1234 -> 1234-1234-1234), zero blur or mirroring
        if (safeParams.fillMode == CourseBackgroundFillMode.IMAGE_STITCH) {
            val repeatShader = BitmapShader(source, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(srcMatrix)
            }
            val repeatPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = repeatShader
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), repeatPaint)
            return
        }

        // GRADIENT_BLUR: Progressive outward Gaussian blur over the exact same normal-order repeated base
        val (spanBucket, spanScale) = computeDynamicSpanBucket(geom, w.toFloat(), h.toFloat())
        val backdrop = getOrBuildBackdropSync(
            cacheKey = backdropCacheKey,
            sourceBitmap = source,
            fillMode = CourseBackgroundFillMode.GRADIENT_BLUR,
            spanBucket = spanBucket,
            gradientSpanScale = spanScale
        )
        val extBmp = backdrop.androidBitmap
        val extDispW = geom.displayWidth * (1f + 2f * backdrop.padFractionX)
        val extDispH = geom.displayHeight * (1f + 2f * backdrop.padFractionY)
        val extMatrix = Matrix().apply {
            postScale(
                extDispW / extBmp.width.coerceAtLeast(1).toFloat(),
                extDispH / extBmp.height.coerceAtLeast(1).toFloat()
            )
            postTranslate(
                geom.localShiftX - extDispW * 0.5f,
                geom.localShiftY - extDispH * 0.5f
            )
            postRotate(geom.rotationDeg)
            postTranslate(w * 0.5f, h * 0.5f)
        }
        val shader = BitmapShader(extBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(extMatrix)
        }
        val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = shader
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), backdropPaint)

        // Layer 2: Crisp unblurred original subject with narrow micro-feather into progressive blur
        val layerId = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        canvas.drawBitmap(source, srcMatrix, bitmapPaint)

        val featherPx = (min(geom.displayWidth, geom.displayHeight) * 0.018f).coerceIn(1.5f, 5f)
        if (featherPx > 1f && geom.displayWidth > featherPx * 3f && geom.displayHeight > featherPx * 3f) {
            canvas.save()
            canvas.translate(w * 0.5f, h * 0.5f)
            canvas.rotate(geom.rotationDeg)
            canvas.translate(
                geom.localShiftX - geom.displayWidth * 0.5f,
                geom.localShiftY - geom.displayHeight * 0.5f
            )
            val dw = geom.displayWidth
            val dh = geom.displayHeight
            val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            featherPaint.shader = LinearGradient(0f, 0f, 0f, featherPx, 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, dw, featherPx, featherPaint)
            featherPaint.shader = LinearGradient(0f, dh - featherPx, 0f, dh, 0xFF000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, dh - featherPx, dw, dh, featherPaint)
            featherPaint.shader = LinearGradient(0f, 0f, featherPx, 0f, 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, featherPx, dh, featherPaint)
            featherPaint.shader = LinearGradient(dw - featherPx, 0f, dw, 0f, 0xFF000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
            canvas.drawRect(dw - featherPx, 0f, dw, dh, featherPaint)
            canvas.restore()
        }
        canvas.restoreToCount(layerId)
    }

    private fun downscalePixelsNearest(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        maxEdgePx: Int
    ): Triple<IntArray, Int, Int> {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val maxEdge = max(w, h)
        if (maxEdge <= maxEdgePx) return Triple(src, w, h)
        val scale = maxEdgePx.toFloat() / maxEdge.toFloat()
        val dstW = (w * scale).roundToInt().coerceAtLeast(1)
        val dstH = (h * scale).roundToInt().coerceAtLeast(1)
        val out = IntArray(dstW * dstH)
        for (y in 0 until dstH) {
            val sy = ((y.toFloat() / dstH) * h).toInt().coerceIn(0, h - 1)
            val srcRow = sy * w
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = ((x.toFloat() / dstW) * w).toInt().coerceIn(0, w - 1)
                out[dstRow + x] = src[srcRow + sx]
            }
        }
        return Triple(out, dstW, dstH)
    }
}

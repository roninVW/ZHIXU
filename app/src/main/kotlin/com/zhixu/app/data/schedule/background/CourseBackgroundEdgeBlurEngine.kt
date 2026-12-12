package com.zhixu.app.data.schedule.background

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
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
 * either [CourseBackgroundFillMode.REPEAT] (`1234-1234-1234`) or [CourseBackgroundFillMode.MIRROR]
 * (`4321-1234-4321`), optionally layered with progressive outward Gaussian blur when
 * [progressiveBlur] is `true`.
 */
data class ExtendedBlurRaw(
    val width: Int,
    val height: Int,
    val sourceWorkWidth: Int,
    val sourceWorkHeight: Int,
    val padPx: Int,
    val pixelsArgb: IntArray,
    val fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
    val progressiveBlur: Boolean = true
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
    val fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
    val progressiveBlur: Boolean = true
) {
    fun recycleTemporary() {
        if (!androidBitmap.isRecycled) {
            androidBitmap.recycle()
        }
    }
}

/**
 * Unified lightweight out-of-bounds background fill engine shared across main-page course blocks,
 * desktop schedule widgets, inline crop previews, and animated GIF backgrounds.
 *
 * Out-of-bounds tiling arrangement ([CourseBackgroundFillMode]) and outward progressive blur
 * (`progressiveBlur: Boolean`) are orthogonal:
 * 1. **[CourseBackgroundFillMode.REPEAT]**: Normal-order repetition (`1234 -> 1234-1234-1234`).
 * 2. **[CourseBackgroundFillMode.MIRROR]**: Alternating mirrored repetition (`1234 -> 4321-1234-4321`),
 *    matching `Shader.TileMode.MIRROR` 1:1.
 * 3. **`progressiveBlur` toggle**: When enabled, builds a 4-level separable Gaussian blur pyramid
 *    directly over the chosen tiled base and blends continuously outward by Euclidean distance
 *    outside the original image rect; when disabled, renders the crisp tiled base directly.
 */
object CourseBackgroundEdgeBlurEngine {

    private const val BLUR_WORK_MAX_EDGE_PX: Int = 384
    private const val STITCH_WORK_MAX_EDGE_PX: Int = 480
    private const val DEFAULT_PAD_RATIO: Float = 0.80f
    /** Minimum multiplier per axis for temporary cropper extended canvases (>= 1.5x width & >= 1.5x height). */
    const val MIN_TEMP_CROP_SCALE_FACTOR: Float = 1.5f
    private const val PREFERRED_TEMP_CROP_PAD_RATIO: Float = 0.50f
    private const val MAX_TEMP_CROP_CANVAS_EDGE_PX: Int = 1600
    private const val MAX_TEMP_CROP_TOTAL_PIXELS: Int = 2_000_000
    private const val MAX_FULL_RES_BLUR_PIXELS: Int = 1_800_000

    /**
     * Memory-safe plan for the temporary cropper extended backdrop:
     * - Guarantees `extW >= ceil(workSrcW * 1.5)` and `extH >= ceil(workSrcH * 1.5)` so the cropper
     *   canvas always spans at least `1.5 × 1.5` of the original image area (`padFraction >= 0.25`).
     * - Caps the temporary extended canvas to `MAX_TEMP_CROP_CANVAS_EDGE_PX` per edge and
     *   `MAX_TEMP_CROP_TOTAL_PIXELS` total pixels (~8 MB per working buffer) so large photos NEVER
     *   trigger `OutOfMemoryError` or `Canvas: trying to draw too large bitmap`.
     */
    data class TempCropperBackdropPlan(
        val workSrcW: Int,
        val workSrcH: Int,
        val padX: Int,
        val padY: Int,
        val extW: Int,
        val extH: Int
    )

    fun computeSafeTempCropperPlan(
        srcW: Int,
        srcH: Int,
        maxCanvasEdgePx: Int = MAX_TEMP_CROP_CANVAS_EDGE_PX,
        maxTotalPixels: Int = MAX_TEMP_CROP_TOTAL_PIXELS
    ): TempCropperBackdropPlan {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val safeMaxEdge = maxCanvasEdgePx.coerceAtLeast(256)
        val safeMaxPixels = maxTotalPixels.coerceAtLeast(65_536)

        // Start from 1:1 source size and desired >= 1.5x1.5 padding; scale down ONLY if needed to stay within safe memory/GPU limits
        val targetPadRatio = PREFERRED_TEMP_CROP_PAD_RATIO
        val fullFactor = 1f + 2f * targetPadRatio // 2.0x (>= 1.5x)
        val maxEdgeAtPref = max(w, h) * fullFactor
        val totalPixelsAtPref = (w.toDouble() * fullFactor) * (h.toDouble() * fullFactor)

        var workScale = 1.0
        if (maxEdgeAtPref > safeMaxEdge) {
            workScale = min(workScale, safeMaxEdge.toDouble() / maxEdgeAtPref.toDouble())
        }
        if (totalPixelsAtPref > safeMaxPixels) {
            workScale = min(workScale, kotlin.math.sqrt(safeMaxPixels.toDouble() / totalPixelsAtPref))
        }

        // Prefer keeping workSrc at 1:1 with tighter padding (>= 1.5x) before scaling down workSrc
        if (workScale < 1.0) {
            val minFactor = MIN_TEMP_CROP_SCALE_FACTOR.toDouble()
            val maxEdgeAtMin = max(w, h) * minFactor
            val totalAtMin = (w.toDouble() * minFactor) * (h.toDouble() * minFactor)
            var minScale = 1.0
            if (maxEdgeAtMin > safeMaxEdge) {
                minScale = min(minScale, safeMaxEdge.toDouble() / maxEdgeAtMin)
            }
            if (totalAtMin > safeMaxPixels) {
                minScale = min(minScale, kotlin.math.sqrt(safeMaxPixels.toDouble() / totalAtMin))
            }
            val workW = (w * minScale).toInt().coerceAtLeast(1)
            val workH = (h * minScale).toInt().coerceAtLeast(1)
            val minPadX = kotlin.math.ceil(workW * ((MIN_TEMP_CROP_SCALE_FACTOR - 1f) * 0.5f)).toInt().coerceAtLeast(1)
            val minPadY = kotlin.math.ceil(workH * ((MIN_TEMP_CROP_SCALE_FACTOR - 1f) * 0.5f)).toInt().coerceAtLeast(1)
            val prefPadX = (workW * targetPadRatio).roundToInt().coerceAtLeast(minPadX)
            val prefPadY = (workH * targetPadRatio).roundToInt().coerceAtLeast(minPadY)
            // Expand padding up to preferred while staying inside edge & pixel budgets
            val maxPadByEdgeX = ((safeMaxEdge - workW) / 2).coerceAtLeast(minPadX)
            val maxPadByEdgeY = ((safeMaxEdge - workH) / 2).coerceAtLeast(minPadY)
            var px = prefPadX.coerceIn(minPadX, maxPadByEdgeX)
            var py = prefPadY.coerceIn(minPadY, maxPadByEdgeY)
            if ((workW + px * 2).toLong() * (workH + py * 2).toLong() > safeMaxPixels.toLong()) {
                px = minPadX
                py = minPadY
            }
            return TempCropperBackdropPlan(
                workSrcW = workW,
                workSrcH = workH,
                padX = px,
                padY = py,
                extW = workW + px * 2,
                extH = workH + py * 2
            )
        }

        val (px, py) = computeTempCropperPadding(w, h)
        return TempCropperBackdropPlan(
            workSrcW = w,
            workSrcH = h,
            padX = px,
            padY = py,
            extW = w + px * 2,
            extH = h + py * 2
        )
    }

    /**
     * Computes temporary cropper extended canvas padding (`padX`, `padY`) from original dimensions
     * (`srcW x srcH`) guaranteeing the extended canvas holds at least `1.5 × 1.5` of the original
     * image size.
     */
    fun computeTempCropperPadding(srcW: Int, srcH: Int): Pair<Int, Int> {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val minPadX = kotlin.math.ceil(w * ((MIN_TEMP_CROP_SCALE_FACTOR - 1f) * 0.5f)).toInt().coerceAtLeast(1)
        val minPadY = kotlin.math.ceil(h * ((MIN_TEMP_CROP_SCALE_FACTOR - 1f) * 0.5f)).toInt().coerceAtLeast(1)
        val prefPadX = (w * PREFERRED_TEMP_CROP_PAD_RATIO).roundToInt().coerceAtLeast(minPadX)
        val prefPadY = (h * PREFERRED_TEMP_CROP_PAD_RATIO).roundToInt().coerceAtLeast(minPadY)
        val maxAllowedPadX = ((MAX_TEMP_CROP_CANVAS_EDGE_PX - w) / 2).coerceAtLeast(minPadX)
        val maxAllowedPadY = ((MAX_TEMP_CROP_CANVAS_EDGE_PX - h) / 2).coerceAtLeast(minPadY)
        return prefPadX.coerceIn(minPadX, maxAllowedPadX) to prefPadY.coerceIn(minPadY, maxAllowedPadY)
    }

    /**
     * Extracts and tiles the source bitmap into a flat opaque extended array in an isolated stack
     * frame so temporary `srcPixels` / `opaqueSrc` / scaled Bitmaps are eligible for GC BEFORE
     * allocating the blur working arrays (eliminates peak Java-heap spikes).
     */
    private fun extractTiledBaseForTempCropper(
        sourceBitmap: Bitmap,
        plan: TempCropperBackdropPlan,
        fillMode: CourseBackgroundFillMode
    ): IntArray? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        val workW = plan.workSrcW
        val workH = plan.workSrcH
        val needsScale = sourceBitmap.width != workW || sourceBitmap.height != workH
        val workBmp: Bitmap = if (needsScale) {
            Bitmap.createScaledBitmap(sourceBitmap, workW, workH, true)
        } else {
            sourceBitmap
        }
        val opaqueSrc: IntArray = try {
            if (workBmp.isRecycled) return null
            val srcPixels = IntArray(workW * workH)
            workBmp.getPixels(srcPixels, 0, workW, 0, 0, workW, workH)
            flattenToOpaque(srcPixels, workW, workH)
        } finally {
            if (needsScale && workBmp !== sourceBitmap && !workBmp.isRecycled) {
                workBmp.recycle()
            }
        }

        val extW = plan.extW
        val extH = plan.extH
        val padX = plan.padX
        val padY = plan.padY
        val level0 = IntArray(extW * extH)
        val useMirror = fillMode == CourseBackgroundFillMode.MIRROR
        for (ey in 0 until extH) {
            val ry = if (useMirror) mirrorTileIndex(ey - padY, workH) else repeatIndex(ey - padY, workH)
            val dstRow = ey * extW
            val srcRow = ry * workW
            for (ex in 0 until extW) {
                val rx = if (useMirror) mirrorTileIndex(ex - padX, workW) else repeatIndex(ex - padX, workW)
                level0[dstRow + ex] = opaqueSrc[srcRow + rx]
            }
        }
        return level0
    }

    /**
     * Builds a dedicated **temporary** memory-safe progressive-blur extended backdrop for the
     * interactive image cropper without polluting the global LRU cache:
     * - Allocates a canvas spanning at least `1.5 × 1.5` of the original image area.
     * - Bounds memory strictly via [computeSafeTempCropperPlan] and isolates source extraction so
     *   peak Java heap stays compact even on high-MP photos.
     * - Handles recycled source Bitmaps and [OutOfMemoryError] gracefully with automatic half-res
     *   retry instead of crashing.
     */
    suspend fun buildTemporaryCropperBackdrop(
        sourceBitmap: Bitmap,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop? = withContext(Dispatchers.Default) {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
            return@withContext null
        }
        try {
            buildTemporaryCropperBackdropAttempt(
                sourceBitmap = sourceBitmap,
                fillMode = fillMode,
                gradientSpanScale = gradientSpanScale,
                maxCanvasEdgePx = MAX_TEMP_CROP_CANVAS_EDGE_PX,
                maxTotalPixels = MAX_TEMP_CROP_TOTAL_PIXELS
            )
        } catch (_: OutOfMemoryError) {
            // Automatic low-memory retry at 1/4 pixel area before gracefully returning null
            runCatching {
                buildTemporaryCropperBackdropAttempt(
                    sourceBitmap = sourceBitmap,
                    fillMode = fillMode,
                    gradientSpanScale = gradientSpanScale,
                    maxCanvasEdgePx = 800,
                    maxTotalPixels = 520_000
                )
            }.getOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildTemporaryCropperBackdropAttempt(
        sourceBitmap: Bitmap,
        fillMode: CourseBackgroundFillMode,
        gradientSpanScale: Float,
        maxCanvasEdgePx: Int,
        maxTotalPixels: Int
    ): ExtendedBlurBackdrop? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        val plan = computeSafeTempCropperPlan(
            srcW = sourceBitmap.width,
            srcH = sourceBitmap.height,
            maxCanvasEdgePx = maxCanvasEdgePx,
            maxTotalPixels = maxTotalPixels
        )
        val level0 = extractTiledBaseForTempCropper(sourceBitmap, plan, fillMode) ?: return null

        val srcW = plan.workSrcW
        val srcH = plan.workSrcH
        val padX = plan.padX
        val padY = plan.padY
        val extW = plan.extW
        val extH = plan.extH

        val maxEdge = max(srcW, srcH)
        val maxRadCap = (max(extW, extH) * 0.14f).roundToInt().coerceIn(10, 48)
        val r1 = (maxEdge * 0.024f).roundToInt().coerceIn(2, maxRadCap)
        val r2 = (maxEdge * 0.062f).roundToInt().coerceIn((r1 + 2).coerceAtMost(maxRadCap), maxRadCap)
        val r3 = (maxEdge * 0.125f).roundToInt().coerceIn((r2 + 3).coerceAtMost(maxRadCap), maxRadCap)

        val gradSpan = (max(padX, padY) * gradientSpanScale.coerceIn(0.32f, 1.15f)).coerceAtLeast(12f)
        val total = extW * extH
        val out = level0.copyOf()
        val work = IntArray(total)
        val scratch = IntArray(total)

        // Pass 1 (r1): blend Zone 1 (base -> level1) and seed Zone 2 with level1
        level0.copyInto(work)
        boxBlur3PassWithScratch(work, scratch, extW, extH, r1)
        for (ey in 0 until extH) {
            val sy = ey - padY
            val dy = when {
                sy < 0 -> -sy
                sy >= srcH -> sy - (srcH - 1)
                else -> 0
            }
            val row = ey * extW
            for (ex in 0 until extW) {
                val sx = ex - padX
                val dx = when {
                    sx < 0 -> -sx
                    sx >= srcW -> sx - (srcW - 1)
                    else -> 0
                }
                if (dx == 0 && dy == 0) continue
                val smoothT = smoothstep((hypot(dx.toFloat(), dy.toFloat()) / gradSpan).coerceIn(0f, 1f)).pow(0.92f)
                val idx = row + ex
                if (smoothT <= 0.24f) {
                    val local = (smoothT / 0.24f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(level0[idx], work[idx], smoothstep(local))
                } else if (smoothT <= 0.60f) {
                    out[idx] = work[idx]
                }
            }
        }

        // Pass 2 (r2): blend Zone 2 (level1 -> level2) and seed Zone 3 with level2
        level0.copyInto(work)
        boxBlur3PassWithScratch(work, scratch, extW, extH, r2)
        for (ey in 0 until extH) {
            val sy = ey - padY
            val dy = when {
                sy < 0 -> -sy
                sy >= srcH -> sy - (srcH - 1)
                else -> 0
            }
            val row = ey * extW
            for (ex in 0 until extW) {
                val sx = ex - padX
                val dx = when {
                    sx < 0 -> -sx
                    sx >= srcW -> sx - (srcW - 1)
                    else -> 0
                }
                if (dx == 0 && dy == 0) continue
                val smoothT = smoothstep((hypot(dx.toFloat(), dy.toFloat()) / gradSpan).coerceIn(0f, 1f)).pow(0.92f)
                val idx = row + ex
                if (smoothT > 0.24f && smoothT <= 0.60f) {
                    val local = ((smoothT - 0.24f) / 0.36f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(out[idx], work[idx], smoothstep(local))
                } else if (smoothT > 0.60f) {
                    out[idx] = work[idx]
                }
            }
        }

        // Pass 3 (r3): blur level0 in-place (level0 no longer needed!) and blend Zone 3 (level2 -> level3)
        boxBlur3PassWithScratch(level0, scratch, extW, extH, r3)
        for (ey in 0 until extH) {
            val sy = ey - padY
            val dy = when {
                sy < 0 -> -sy
                sy >= srcH -> sy - (srcH - 1)
                else -> 0
            }
            val row = ey * extW
            for (ex in 0 until extW) {
                val sx = ex - padX
                val dx = when {
                    sx < 0 -> -sx
                    sx >= srcW -> sx - (srcW - 1)
                    else -> 0
                }
                if (dx == 0 && dy == 0) continue
                val smoothT = smoothstep((hypot(dx.toFloat(), dy.toFloat()) / gradSpan).coerceIn(0f, 1f)).pow(0.92f)
                if (smoothT > 0.60f) {
                    val idx = row + ex
                    val local = ((smoothT - 0.60f) / 0.40f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(out[idx], level0[idx], smoothstep(local))
                }
            }
        }

        val tempBmp = Bitmap.createBitmap(out, extW, extH, Bitmap.Config.ARGB_8888)
        return ExtendedBlurBackdrop(
            androidBitmap = tempBmp,
            composeImage = tempBmp.asImageBitmap(),
            padFractionX = padX.toFloat() / srcW.toFloat(),
            padFractionY = padY.toFloat() / srcH.toFloat(),
            fillMode = fillMode,
            progressiveBlur = true
        )
    }

    // Bounded 20 MB LRU cache of extended backdrops keyed by "$sourceKey|$fillMode|$spanBucket"
    private val backdropCache = object : LruCache<String, ExtendedBlurBackdrop>(20 * 1024) {
        override fun sizeOf(key: String, value: ExtendedBlurBackdrop): Int {
            val bytes = value.androidBitmap.width.toLong() * value.androidBitmap.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun getCachedBackdrop(
        cacheKey: String?,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        progressiveBlur: Boolean = true,
        spanBucket: Int = 1
    ): ExtendedBlurBackdrop? {
        if (cacheKey.isNullOrBlank()) return null
        val bucket = if (progressiveBlur) spanBucket.coerceIn(0, 2) else 0
        val cached = backdropCache.get("$cacheKey|${fillMode.wire}|pb${if (progressiveBlur) 1 else 0}|b$bucket")
        return cached?.takeIf { !it.androidBitmap.isRecycled }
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
     * Wraps any integer coordinate cleanly into `[0 until length]` in alternating mirrored tile
     * order (`1234 -> ...4321-1234-4321...`), matching Android `Shader.TileMode.MIRROR` 1:1.
     */
    fun mirrorTileIndex(coord: Int, length: Int): Int {
        if (length <= 1) return 0
        val tile = Math.floorDiv(coord, length)
        val rem = Math.floorMod(coord, length)
        return if ((tile and 1) == 0) rem else (length - 1 - rem)
    }

    /**
     * Fits a saved crop viewport of aspect ratio [cropAspectRatio] strictly inside
     * ([outputWidth], [outputHeight]) without stretching or compressing. Any leftover width/height
     * is seamlessly padded by the active [CourseBackgroundFillMode].
     */
    fun computeAspectLockedViewport(
        outputWidth: Float,
        outputHeight: Float,
        cropAspectRatio: Float
    ): Pair<Float, Float> {
        val ow = outputWidth.coerceAtLeast(1f)
        val oh = outputHeight.coerceAtLeast(1f)
        val targetAspect = cropAspectRatio.coerceIn(0.32f, 8.0f)
        val outAspect = ow / oh
        return if (outAspect >= targetAspect) {
            (oh * targetAspect) to oh
        } else {
            ow to (ow / targetAspect)
        }
    }

    /**
     * Returns `true` when any corner of the full viewport ([viewportWidth] x [viewportHeight])
     * extends outside the rotated/shifted source rectangle defined by [geom].
     */
    fun hasOutOfBoundsForViewport(
        geom: FreeRotatedCropGeometry,
        viewportWidth: Float,
        viewportHeight: Float
    ): Boolean {
        val halfVw = viewportWidth.coerceAtLeast(1f) * 0.5f
        val halfVh = viewportHeight.coerceAtLeast(1f) * 0.5f
        val halfDispW = geom.displayWidth.coerceAtLeast(1f) * 0.5f
        val halfDispH = geom.displayHeight.coerceAtLeast(1f) * 0.5f
        val rad = -geom.rotationDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = kotlin.math.sin(rad).toFloat()
        val signsX = floatArrayOf(-1f, 1f, 1f, -1f)
        val signsY = floatArrayOf(-1f, -1f, 1f, 1f)
        for (i in 0 until 4) {
            val vx = signsX[i] * halfVw
            val vy = signsY[i] * halfVh
            val rx = vx * c - vy * s - geom.localShiftX
            val ry = vx * s + vy * c - geom.localShiftY
            if (abs(rx) > halfDispW + 0.5f || abs(ry) > halfDispH + 0.5f) {
                return true
            }
        }
        return false
    }

    /**
     * Smooth left-to-right blur weight (`[0f..1f]`) for the desktop widget's progressive Gaussian
     * blur text scrim across a configurable coverage [widthFraction] (`[0.30f..1.00f]`, default
     * `0.78f`): stays full-strength behind left-aligned course text (`x <= fullEnd`), then tapers
     * smoothly via cubic smoothstep to `0f` (100% crisp unblurred background) by `x >= widthFraction`.
     */
    fun horizontalProgressiveBlurWeight(
        xFrac: Float,
        widthFraction: Float = 0.78f
    ): Float {
        val x = xFrac.coerceIn(0f, 1f)
        val endX = if (widthFraction.isFinite()) widthFraction.coerceIn(0.30f, 1.00f) else 0.78f
        val fullEnd = (endX * (0.22f / 0.78f)).coerceIn(0.08f, endX - 0.12f)
        val fadeSpan = (endX - fullEnd).coerceAtLeast(0.01f)
        return when {
            x <= fullEnd -> 1f
            x >= endX -> 0f
            else -> 1f - smoothstep((x - fullEnd) / fadeSpan)
        }
    }

    /**
     * Pure-Kotlin left-to-right progressive Gaussian blur text-zone scrim applied strictly to a
     * desktop widget background pixel buffer (never blurring foreground text or icons).
     * Computes a compact half-resolution 2-level blur pyramid (< 2 ms) and bilinearly interpolates
     * across `x` so there is zero banding, zero hard seam, and zero large intermediate blur layers.
     */
    fun applyHorizontalProgressiveBlurPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        meanLuminance: Float,
        isHighVariance: Boolean,
        widthFraction: Float = 0.78f
    ): IntArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = pixels.copyOf()
        if (w < 4 || h < 4 || pixels.size < w * h) return out

        val bw = (w / 2).coerceAtLeast(16).coerceAtMost(w)
        val bh = (h / 2).coerceAtLeast(12).coerceAtMost(h)
        val halfBuf = IntArray(bw * bh)
        for (y in 0 until bh) {
            val sy = ((y + 0.5f) * h / bh).toInt().coerceIn(0, h - 1)
            val sRow = sy * w
            val dRow = y * bw
            for (x in 0 until bw) {
                val sx = ((x + 0.5f) * w / bw).toInt().coerceIn(0, w - 1)
                halfBuf[dRow + x] = pixels[sRow + sx] or (0xFF shl 24)
            }
        }

        val rLight = (bh * 0.08f).roundToInt().coerceIn(2, 5)
        val rStrong = (bh * 0.22f).roundToInt().coerceIn(rLight + 3, 14)
        val blurLight = halfBuf.copyOf().also { boxBlur3PassOpaqueArgb(it, bw, bh, rLight) }
        val blurStrong = halfBuf.also { boxBlur3PassOpaqueArgb(it, bw, bh, rStrong) }

        val lum = meanLuminance.coerceIn(0f, 1f)
        val useDarkInk = lum >= 0.64f && !isHighVariance
        val tintRgb = if (useDarkInk) 0xFFFFFFFF.toInt() else 0xFF0A0D12.toInt()
        val maxTintAlpha = if (useDarkInk) {
            if (lum < 0.76f) 0.30f else 0.22f
        } else {
            when {
                isHighVariance && lum >= 0.45f -> 0.34f
                isHighVariance -> 0.26f
                lum >= 0.45f -> 0.28f
                else -> 0.18f
            }
        }

        val maxX = (w - 1).coerceAtLeast(1).toFloat()
        val maxY = (h - 1).coerceAtLeast(1).toFloat()
        val maxBx = (bw - 1).coerceAtLeast(0).toFloat()
        val maxBy = (bh - 1).coerceAtLeast(0).toFloat()

        // Precompute per-column blur & tint weights once
        val colBlur = FloatArray(w) { x ->
            horizontalProgressiveBlurWeight(x / maxX, widthFraction = widthFraction)
        }

        for (y in 0 until h) {
            val fy = (y / maxY) * maxBy
            val y0 = fy.toInt().coerceIn(0, bh - 1)
            val y1 = (y0 + 1).coerceAtMost(bh - 1)
            val wy = fy - y0
            val rowOff = y * w
            val bRow0 = y0 * bw
            val bRow1 = y1 * bw

            for (x in 0 until w) {
                val b = colBlur[x]
                if (b <= 0.001f) continue
                val fx = (x / maxX) * maxBx
                val x0 = fx.toInt().coerceIn(0, bw - 1)
                val x1 = (x0 + 1).coerceAtMost(bw - 1)
                val wx = fx - x0

                val sharpPx = pixels[rowOff + x]
                val lightPx = sampleBilinear(blurLight, bRow0, bRow1, x0, x1, wx, wy)
                val blurredPx = if (b >= 0.45f) {
                    val strongPx = sampleBilinear(blurStrong, bRow0, bRow1, x0, x1, wx, wy)
                    blendRgb(lightPx, strongPx, smoothstep((b - 0.45f) / 0.55f))
                } else {
                    blendRgb(sharpPx, lightPx, smoothstep(b / 0.45f))
                }
                val tintW = (maxTintAlpha * b).coerceIn(0f, 0.45f)
                out[rowOff + x] = blendRgb(blurredPx, tintRgb, tintW)
            }
        }
        return out
    }

    /** Applies [applyHorizontalProgressiveBlurPixels] in-place onto a mutable ARGB_8888 [Bitmap]. */
    fun applyHorizontalProgressiveBlurToBitmap(
        bitmap: Bitmap,
        meanLuminance: Float,
        isHighVariance: Boolean,
        widthFraction: Float = 0.78f
    ) {
        if (bitmap.isRecycled) return
        val w = bitmap.width
        val h = bitmap.height
        if (w < 4 || h < 4 || !bitmap.isMutable) return
        runCatching {
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val blurred = applyHorizontalProgressiveBlurPixels(
                pixels = pixels,
                width = w,
                height = h,
                meanLuminance = meanLuminance,
                isHighVariance = isHighVariance,
                widthFraction = widthFraction
            )
            if (!bitmap.isRecycled) {
                bitmap.setPixels(blurred, 0, w, 0, 0, w, h)
            }
        }
    }

    /**
     * Pure-Kotlin unified darkening + desaturation transform for ended desktop-widget course cards
     * that carry a custom background (`IMAGE` or `GIF`):
     * - Applies strong perceptual grayscale desaturation (~80% Rec.709 luma, keeping ~20% original
     *   chroma so the background's texture and composition remain clearly recognizable).
     * - Attenuates brightness smoothly (~56%) with a soft neutral-dark floor so the entire card
     *   unmistakably reads as ended while keeping muted light foreground text cleanly legible.
     */
    fun applyEndedDimDesaturatePixels(pixels: IntArray): IntArray {
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val dr = luma * 0.80f + r * 0.20f
            val dg = luma * 0.80f + g * 0.20f
            val db = luma * 0.80f + b * 0.20f
            val nr = (dr * 0.56f + 12f).roundToInt().coerceIn(0, 255)
            val ng = (dg * 0.56f + 14f).roundToInt().coerceIn(0, 255)
            val nb = (db * 0.56f + 17f).roundToInt().coerceIn(0, 255)
            out[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        return out
    }

    /** Applies [applyEndedDimDesaturatePixels] in-place onto a mutable ARGB_8888 [Bitmap]. */
    fun applyEndedDimDesaturateToBitmap(bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || !bitmap.isMutable) return
        runCatching {
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val dimmed = applyEndedDimDesaturatePixels(pixels)
            if (!bitmap.isRecycled) {
                bitmap.setPixels(dimmed, 0, w, 0, 0, w, h)
            }
        }
    }

    /**
     * Full-resolution viewport-space progressive outward Gaussian blur:
     * - Operates DIRECTLY on the full-resolution extended tiled pixel buffer ([baseTiledPixels] of
     *   size [width] x [height]) rendered from the original high-resolution image — ZERO prior
     *   thumbnail downscaling and ZERO upscaled pixelation/aliasing.
     * - Keeps every pixel inside the rotated original image rect 100% untouched & crystal sharp.
     * - Smoothly blends across 3 full-resolution Gaussian blur levels outward by exact Euclidean
     *   distance from the rotated original image rectangle.
     * - Peak memory is strictly bounded to `O(width * height)` (safe against OOM on large photos).
     */
    fun applyFullResProgressiveBlurPixels(
        baseTiledPixels: IntArray,
        width: Int,
        height: Int,
        geom: FreeRotatedCropGeometry,
        gradientSpanScale: Float = 0.78f
    ): IntArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val totalLong = w.toLong() * h.toLong()
        if (totalLong <= 1L || totalLong > MAX_FULL_RES_BLUR_PIXELS.toLong() || baseTiledPixels.size < totalLong.toInt()) {
            return baseTiledPixels.copyOf()
        }
        val total = totalLong.toInt()

        return try {
            val refEdge = max(geom.displayWidth, geom.displayHeight).coerceAtLeast(16f)
            val maxRadCap = (max(w, h) * 0.16f).roundToInt().coerceIn(10, 64)
            val r1 = (refEdge * 0.024f).roundToInt().coerceIn(2, maxRadCap)
            val r2 = (refEdge * 0.062f).roundToInt().coerceIn((r1 + 2).coerceAtMost(maxRadCap), maxRadCap)
            val r3 = (refEdge * 0.125f).roundToInt().coerceIn((r2 + 3).coerceAtMost(maxRadCap), maxRadCap)

            val cx = w * 0.5f
            val cy = h * 0.5f
            val halfDispW = geom.displayWidth.coerceAtLeast(1f) * 0.5f
            val halfDispH = geom.displayHeight.coerceAtLeast(1f) * 0.5f
            val invRad = -geom.rotationDeg * (PI / 180.0)
            val cosR = cos(invRad).toFloat()
            val sinR = kotlin.math.sin(invRad).toFloat()
            val gradSpan = (refEdge * 0.55f * gradientSpanScale.coerceIn(0.32f, 1.15f)).coerceAtLeast(12f)

            // Memory-halved 3-pass accumulation + compact 1-byte quantized mask (75% smaller than FloatArray)
            val out = IntArray(total) { baseTiledPixels[it] or (0xFF shl 24) }
            val work = IntArray(total)
            val scratch = IntArray(total)
            val smoothByteMap = ByteArray(total)
            for (y in 0 until h) {
                val vy = y + 0.5f - cy
                val rowOff = y * w
                val vyCos = vy * cosR
                val vySin = vy * sinR
                for (x in 0 until w) {
                    val vx = x + 0.5f - cx
                    val rx = vx * cosR - vySin - geom.localShiftX
                    val ry = vx * sinR + vyCos - geom.localShiftY
                    val dx = (abs(rx) - halfDispW).coerceAtLeast(0f)
                    val dy = (abs(ry) - halfDispH).coerceAtLeast(0f)
                    if (dx > 0f || dy > 0f) {
                        val dist = hypot(dx, dy)
                        val st = smoothstep((dist / gradSpan).coerceIn(0f, 1f)).pow(0.92f)
                        smoothByteMap[rowOff + x] = (st * 255f).roundToInt().coerceIn(1, 255).toByte()
                    }
                }
            }

            // Pass 1 (r1): blend Zone 1 & seed Zone 2
            baseTiledPixels.copyInto(work, endIndex = total)
            boxBlur3PassWithScratch(work, scratch, w, h, r1)
            for (idx in 0 until total) {
                val b = smoothByteMap[idx].toInt() and 0xFF
                if (b == 0) continue
                val st = b / 255f
                if (st <= 0.24f) {
                    val local = (st / 0.24f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(baseTiledPixels[idx], work[idx], smoothstep(local))
                } else if (st <= 0.60f) {
                    out[idx] = work[idx]
                }
            }

            // Pass 2 (r2): blend Zone 2 & seed Zone 3
            baseTiledPixels.copyInto(work, endIndex = total)
            boxBlur3PassWithScratch(work, scratch, w, h, r2)
            for (idx in 0 until total) {
                val b = smoothByteMap[idx].toInt() and 0xFF
                if (b == 0) continue
                val st = b / 255f
                if (st > 0.24f && st <= 0.60f) {
                    val local = ((st - 0.24f) / 0.36f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(out[idx], work[idx], smoothstep(local))
                } else if (st > 0.60f) {
                    out[idx] = work[idx]
                }
            }

            // Pass 3 (r3): blend Zone 3
            baseTiledPixels.copyInto(work, endIndex = total)
            boxBlur3PassWithScratch(work, scratch, w, h, r3)
            for (idx in 0 until total) {
                val b = smoothByteMap[idx].toInt() and 0xFF
                if (b == 0) continue
                val st = b / 255f
                if (st > 0.60f) {
                    val local = ((st - 0.60f) / 0.40f).coerceIn(0f, 1f)
                    out[idx] = blendRgb(out[idx], work[idx], smoothstep(local))
                }
            }
            out
        } catch (_: OutOfMemoryError) {
            baseTiledPixels
        }
    }

    private fun boxBlur3PassWithScratch(pixels: IntArray, scratch: IntArray, width: Int, height: Int, radius: Int) {
        if (radius <= 0 || width <= 1 || height <= 1) return
        val r = radius.coerceIn(1, max(width, height))
        repeat(3) {
            boxBlurHorizontal(pixels, scratch, width, height, r)
            boxBlurVertical(scratch, pixels, width, height, r)
        }
    }

    private fun sampleBilinear(
        buf: IntArray,
        row0: Int,
        row1: Int,
        x0: Int,
        x1: Int,
        wx: Float,
        wy: Float
    ): Int {
        val top = blendRgb(buf[row0 + x0], buf[row0 + x1], wx)
        val bot = blendRgb(buf[row1 + x0], buf[row1 + x1], wx)
        return blendRgb(top, bot, wy)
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
     * Pure-Kotlin unified dispatcher building extended out-of-bounds pixels using either
     * [CourseBackgroundFillMode.REPEAT] (`1234-1234-1234`) or [CourseBackgroundFillMode.MIRROR]
     * (`4321-1234-4321`), optionally followed by outward progressive Gaussian blur when
     * [progressiveBlur] is `true`.
     */
    fun buildExtendedPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        progressiveBlur: Boolean = true,
        padRatio: Float = DEFAULT_PAD_RATIO,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurRaw = if (progressiveBlur) {
        buildProgressiveBlurPixels(
            sourcePixels = sourcePixels,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            fillMode = fillMode,
            padRatio = padRatio,
            gradientSpanScale = gradientSpanScale
        )
    } else {
        buildStitchedExtensionPixels(
            sourcePixels = sourcePixels,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            fillMode = fillMode,
            padRatio = padRatio
        )
    }

    /** Convenience entry point defaulting to progressive gradient blur over [fillMode]. */
    fun buildExtendedBlurredPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        padRatio: Float = DEFAULT_PAD_RATIO,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurRaw = buildProgressiveBlurPixels(
        sourcePixels = sourcePixels,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        fillMode = fillMode,
        padRatio = padRatio,
        gradientSpanScale = gradientSpanScale
    )

    /**
     * Shared tiled base canvas builder supporting BOTH orthogonal arrangements:
     * - [CourseBackgroundFillMode.REPEAT]: `1234 -> 1234-1234-1234`
     * - [CourseBackgroundFillMode.MIRROR]: `1234 -> 4321-1234-4321`
     */
    private fun buildTiledCanvas(
        opaqueSrc: IntArray,
        w: Int,
        h: Int,
        padPx: Int,
        fillMode: CourseBackgroundFillMode
    ): IntArray {
        val extW = w + padPx * 2
        val extH = h + padPx * 2
        val tiled = IntArray(extW * extH)
        val useMirror = fillMode == CourseBackgroundFillMode.MIRROR
        for (ey in 0 until extH) {
            val ry = if (useMirror) mirrorTileIndex(ey - padPx, h) else repeatIndex(ey - padPx, h)
            val dstRow = ey * extW
            val srcRow = ry * w
            for (ex in 0 until extW) {
                val rx = if (useMirror) mirrorTileIndex(ex - padPx, w) else repeatIndex(ex - padPx, w)
                tiled[dstRow + ex] = opaqueSrc[srcRow + rx]
            }
        }
        return tiled
    }

    /**
     * Crisp Tiled Extension (`progressiveBlur = false`):
     * Extends out-of-bounds margins using [fillMode] (`1234-1234-1234` for [CourseBackgroundFillMode.REPEAT]
     * or `4321-1234-4321` for [CourseBackgroundFillMode.MIRROR]) with zero extra blur or distortion.
     */
    fun buildStitchedExtensionPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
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
        val tiled = buildTiledCanvas(opaqueSrc, w, h, padPx, fillMode)

        return ExtendedBlurRaw(
            width = extW,
            height = extH,
            sourceWorkWidth = w,
            sourceWorkHeight = h,
            padPx = padPx,
            pixelsArgb = tiled,
            fillMode = fillMode,
            progressiveBlur = false
        )
    }

    /**
     * Progressive Outward Gaussian Blur (`progressiveBlur = true`):
     * - Starts from [buildTiledCanvas] using the active [fillMode] (`REPEAT` or `MIRROR`).
     * - Builds 4 pyramid blur levels (`r = 0, light, medium, deep`) and blends continuously by
     *   Euclidean distance outside the original image rect so the subject stays crisp while blur
     *   deepens smoothly outward.
     */
    fun buildProgressiveBlurPixels(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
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
        val level0 = buildTiledCanvas(opaqueSrc, w, h, padPx, fillMode)

        // Build 3 progressively blurred pyramid levels directly from the chosen tiled base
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
            fillMode = fillMode,
            progressiveBlur = true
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
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        progressiveBlur: Boolean = true,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop {
        val bucket = if (progressiveBlur) spanBucket.coerceIn(0, 2) else 0
        val fullKey = cacheKey?.takeIf { it.isNotBlank() }?.let {
            "$it|${fillMode.wire}|pb${if (progressiveBlur) 1 else 0}|b$bucket"
        }
        if (fullKey != null) {
            backdropCache.get(fullKey)?.let { return it }
        }
        val targetMaxEdge = if (progressiveBlur) BLUR_WORK_MAX_EDGE_PX else STITCH_WORK_MAX_EDGE_PX
        val (workPixels, workW, workH) = downscalePixelsNearest(pixelsArgb, width, height, targetMaxEdge)
        val raw = buildExtendedPixels(
            sourcePixels = workPixels,
            sourceWidth = workW,
            sourceHeight = workH,
            fillMode = fillMode,
            progressiveBlur = progressiveBlur,
            gradientSpanScale = gradientSpanScale
        )
        val bmp = Bitmap.createBitmap(raw.pixelsArgb, raw.width, raw.height, Bitmap.Config.ARGB_8888)
        val backdrop = ExtendedBlurBackdrop(
            androidBitmap = bmp,
            composeImage = bmp.asImageBitmap(),
            padFractionX = raw.padFractionX,
            padFractionY = raw.padFractionY,
            fillMode = fillMode,
            progressiveBlur = progressiveBlur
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
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        progressiveBlur: Boolean = true,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop? {
        if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) return null
        val baseKey = cacheKey?.takeIf { it.isNotBlank() }
            ?: "bmp_${System.identityHashCode(sourceBitmap)}_${sourceBitmap.width}x${sourceBitmap.height}"
        val bucket = if (progressiveBlur) spanBucket.coerceIn(0, 2) else 0
        val effectiveKey = "$baseKey|${fillMode.wire}|pb${if (progressiveBlur) 1 else 0}|b$bucket"
        backdropCache.get(effectiveKey)?.takeIf { !it.androidBitmap.isRecycled }?.let { return it }

        return try {
            val targetMaxEdge = if (progressiveBlur) BLUR_WORK_MAX_EDGE_PX else STITCH_WORK_MAX_EDGE_PX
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

            val w: Int
            val h: Int
            val pixels: IntArray
            try {
                if (scaled.isRecycled) return null
                w = scaled.width.coerceAtLeast(1)
                h = scaled.height.coerceAtLeast(1)
                pixels = IntArray(w * h)
                scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            } finally {
                if (shouldRecycleScaled && !scaled.isRecycled) {
                    scaled.recycle()
                }
            }

            val raw = buildExtendedPixels(
                sourcePixels = pixels,
                sourceWidth = w,
                sourceHeight = h,
                fillMode = fillMode,
                progressiveBlur = progressiveBlur,
                gradientSpanScale = gradientSpanScale
            )
            val extBmp = Bitmap.createBitmap(raw.pixelsArgb, raw.width, raw.height, Bitmap.Config.ARGB_8888)
            val backdrop = ExtendedBlurBackdrop(
                androidBitmap = extBmp,
                composeImage = extBmp.asImageBitmap(),
                padFractionX = raw.padFractionX,
                padFractionY = raw.padFractionY,
                fillMode = fillMode,
                progressiveBlur = progressiveBlur
            )
            backdropCache.put(effectiveKey, backdrop)
            backdrop
        } catch (_: Throwable) {
            null
        }
    }

    /** Suspending off-main-thread backdrop builder for interactive Compose cropper & previews. */
    suspend fun getOrBuildBackdrop(
        cacheKey: String?,
        sourceBitmap: Bitmap,
        fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
        progressiveBlur: Boolean = true,
        spanBucket: Int = 1,
        gradientSpanScale: Float = 0.78f
    ): ExtendedBlurBackdrop? = withContext(Dispatchers.Default) {
        getOrBuildBackdropSync(
            cacheKey = cacheKey,
            sourceBitmap = sourceBitmap,
            fillMode = fillMode,
            progressiveBlur = progressiveBlur,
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
        backdropCacheKey: String? = null,
        preserveCropAspect: Boolean = false
    ) {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return
        val w = outWidth.coerceAtLeast(1)
        val h = outHeight.coerceAtLeast(1)
        val safeParams = cropParams.normalized()
        val (refW, refH) = if (preserveCropAspect) {
            computeAspectLockedViewport(w.toFloat(), h.toFloat(), safeParams.aspectRatio)
        } else {
            w.toFloat() to h.toFloat()
        }
        val geom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = source.width,
            sourceHeight = source.height,
            viewportWidth = refW,
            viewportHeight = refH,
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

        val needsOutOfBoundsFill = geom.hasOutOfBoundsArea ||
            (preserveCropAspect && hasOutOfBoundsForViewport(geom, w.toFloat(), h.toFloat()))

        if (!needsOutOfBoundsFill) {
            canvas.drawBitmap(source, srcMatrix, bitmapPaint)
            return
        }

        // Crisp direct full-resolution tiling when progressive blur switch is OFF
        // (REPEAT: 1234-1234-1234 normal order without mirroring; MIRROR: 4321-1234-4321 when chosen)
        val tileMode = when (safeParams.fillMode) {
            CourseBackgroundFillMode.REPEAT -> Shader.TileMode.REPEAT
            CourseBackgroundFillMode.MIRROR -> Shader.TileMode.MIRROR
        }
        val tileShader = BitmapShader(source, tileMode, tileMode).apply {
            setLocalMatrix(srcMatrix)
        }
        val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = tileShader
        }

        if (!safeParams.progressiveBlur) {
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tilePaint)
            return
        }

        // Full-resolution progressive outward Gaussian blur computed DIRECTLY at output resolution
        // (`w x h`) over the full-resolution tiled image, with OOM-safe fallback to crisp tiling.
        val (_, spanScale) = computeDynamicSpanBucket(geom, w.toFloat(), h.toFloat())
        var fullResTileBmp: Bitmap? = null
        try {
            val tileBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            fullResTileBmp = tileBmp
            val tileCanvas = Canvas(tileBmp)
            tileCanvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tilePaint)
            val basePixels = IntArray(w * h)
            tileBmp.getPixels(basePixels, 0, w, 0, 0, w, h)
            val blurredPixels = applyFullResProgressiveBlurPixels(
                baseTiledPixels = basePixels,
                width = w,
                height = h,
                geom = geom,
                gradientSpanScale = spanScale
            )
            tileBmp.setPixels(blurredPixels, 0, w, 0, 0, w, h)
            canvas.drawBitmap(tileBmp, 0f, 0f, null)
        } catch (_: OutOfMemoryError) {
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tilePaint)
        } catch (_: Throwable) {
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tilePaint)
        } finally {
            if (fullResTileBmp != null && !fullResTileBmp.isRecycled) {
                fullResTileBmp.recycle()
            }
        }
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

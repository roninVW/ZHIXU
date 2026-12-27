package com.zhixu.app.feature.schedule.components

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.zhixu.app.data.schedule.background.AdaptiveBlockTextStyle
import com.zhixu.app.data.schedule.background.CourseBackgroundGifEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundImageStore
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.TrackedWeekCourseSlot
import com.zhixu.app.navigation.PageMotionController
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Snapshot of a course block's pre-save background (solid color or already-cached image) held
 * strictly for the duration of the one-shot 3-phase blur transition, then released immediately.
 */
@Immutable
data class PreviousBlockBackgroundSnapshot(
    val solidColor: Color,
    val imageBitmap: ImageBitmap? = null,
    val imageAdaptiveStyle: AdaptiveBlockTextStyle? = null
)

/**
 * One-shot transition event emitted when a course block's background changes (either on saving
 * background settings or when switching weeks across courses with differing backgrounds).
 */
@Immutable
data class CourseBackgroundTransitionEvent(
    val eventId: Long,
    val affectedInstanceKeys: Set<String>,
    val staggerOrderByInstanceKey: Map<String, Int>,
    val previousByInstanceKey: Map<String, PreviousBlockBackgroundSnapshot>,
    val initialDelayMs: Long = CourseBackgroundBlurTransitionMath.SHEET_REVEAL_DELAY_MS
)

/**
 * Canonical visual signature for a resolved [CourseBlockBackground], used to detect genuine
 * background transitions (e.g., default -> custom solid/image/GIF) during week switches without
 * false positives on unchanged courses.
 */
fun backgroundVisualSignature(bg: CourseBlockBackground?): String {
    if (bg == null || bg.mode == CourseBackgroundMode.DEFAULT) return "DEFAULT"
    return when (bg.mode) {
        CourseBackgroundMode.DEFAULT -> "DEFAULT"
        CourseBackgroundMode.SOLID -> "SOLID|${CoursePalette.normalizeHex(bg.colorHex).orEmpty()}"
        CourseBackgroundMode.IMAGE -> "IMAGE|${bg.imageFileName.orEmpty()}|${bg.cropParams.cacheKey}"
        CourseBackgroundMode.GIF -> "GIF|${bg.imageFileName.orEmpty()}|${bg.cropParams.cacheKey}"
    }
}

/**
 * Returns `true` when transitioning between [prevBg] and [nextBg] involves at least one custom
 * background (`SOLID` / `IMAGE` / `GIF`) and the two visual backgrounds actually differ.
 * Switching between two default-background courses returns `false` to preserve standard motion.
 */
fun shouldTriggerWeekSwitchBackgroundBlur(
    prevBg: CourseBlockBackground?,
    nextBg: CourseBlockBackground?
): Boolean {
    val prevEff = prevBg?.takeIf { it.mode != CourseBackgroundMode.DEFAULT }
    val nextEff = nextBg?.takeIf { it.mode != CourseBackgroundMode.DEFAULT }
    if (prevEff == null && nextEff == null) return false
    return backgroundVisualSignature(prevEff) != backgroundVisualSignature(nextEff)
}

/**
 * Builds a zero-delay [CourseBackgroundTransitionEvent] for week switches whenever a tracked slot
 * transitions between an uncustomized-background course and a custom-background course (or between
 * two different custom backgrounds), reusing the exact 1.2s 3-phase 20px Gaussian blur crossfade.
 */
fun buildWeekSwitchBackgroundTransitionEvent(
    eventId: Long,
    previousSlots: List<TrackedWeekCourseSlot>,
    reconciledSlots: List<TrackedWeekCourseSlot>,
    courseBackgrounds: Map<String, CourseBlockBackground>,
    resolveDefaultFill: (CourseItem) -> Color,
    subjectOverrides: Map<String, String> = emptyMap(),
    resolveCachedImage: (CourseBlockBackground) -> ImageBitmap? = { cfg ->
        when (cfg.mode) {
            CourseBackgroundMode.IMAGE -> CourseBackgroundImageStore.getCachedForConfig(cfg)
            CourseBackgroundMode.GIF -> CourseBackgroundGifEngine.getCachedFirstFrame(cfg.imageFileName)
            else -> null
        }
    }
): CourseBackgroundTransitionEvent? {
    val prevBySlotKey = HashMap<String, TrackedWeekCourseSlot>(previousSlots.size)
    for (slot in previousSlots) {
        if (slot.isVisible) {
            prevBySlotKey[slot.slotKey] = slot
        }
    }
    if (prevBySlotKey.isEmpty()) return null

    val affectedKeys = LinkedHashSet<String>()
    val staggerOrder = LinkedHashMap<String, Int>()
    val previousSnapshots = LinkedHashMap<String, PreviousBlockBackgroundSnapshot>()

    val visibleNextSorted = reconciledSlots
        .filter { it.isVisible }
        .sortedWith(
            compareBy<TrackedWeekCourseSlot> { it.occurrence.day.dayOfWeek }
                .thenBy { it.occurrence.startMinuteOnDay }
        )

    for (nextSlot in visibleNextSorted) {
        val prevSlot = prevBySlotKey[nextSlot.slotKey] ?: continue
        val prevCourse = prevSlot.occurrence.course
        val nextCourse = nextSlot.occurrence.course
        val prevEff = CourseBackgroundIdentity.resolve(prevCourse, courseBackgrounds, subjectOverrides).effectiveConfig
        val nextEff = CourseBackgroundIdentity.resolve(nextCourse, courseBackgrounds, subjectOverrides).effectiveConfig
        if (!shouldTriggerWeekSwitchBackgroundBlur(prevEff, nextEff)) continue

        val nextInstKey = CourseBackgroundIdentity.instanceKey(nextCourse)
        if (nextInstKey in affectedKeys) continue

        val prevSolid = if (prevEff?.mode == CourseBackgroundMode.SOLID) {
            CourseBackgroundMath.parseHexToArgb(prevEff.colorHex)?.let { Color(it) }
                ?: resolveDefaultFill(prevCourse)
        } else {
            resolveDefaultFill(prevCourse)
        }
        val prevImg = if (prevEff?.mode == CourseBackgroundMode.IMAGE || prevEff?.mode == CourseBackgroundMode.GIF) {
            resolveCachedImage(prevEff)
        } else {
            null
        }
        val prevImgStyle = if (prevEff != null && prevImg != null) {
            CourseBackgroundMath.adaptiveTextStyleForImage(
                meanLuminance = prevEff.imageLuminance,
                isHighVariance = prevEff.imageHighVariance
            )
        } else {
            null
        }

        staggerOrder[nextInstKey] = affectedKeys.size
        affectedKeys.add(nextInstKey)
        previousSnapshots[nextInstKey] = PreviousBlockBackgroundSnapshot(
            solidColor = prevSolid,
            imageBitmap = prevImg,
            imageAdaptiveStyle = prevImgStyle
        )
    }

    if (affectedKeys.isEmpty()) return null
    return CourseBackgroundTransitionEvent(
        eventId = eventId,
        affectedInstanceKeys = affectedKeys,
        staggerOrderByInstanceKey = staggerOrder,
        previousByInstanceKey = previousSnapshots,
        initialDelayMs = 0L
    )
}

enum class BlurTransitionPhase {
    BLUR_IN,
    CROSSFADE,
    BLUR_OUT,
    COMPLETED
}

@Immutable
data class BlurTransitionFrame(
    val phase: BlurTransitionPhase,
    val blurRadiusPx: Float,
    val quantizedBlurPx: Int,
    val oldAlpha: Float,
    val newAlpha: Float
)

/**
 * Pure deterministic math for the 1.2s 3-phase 20px Gaussian blur crossfade background transition:
 * 1. **Blur In (`0.0s..0.4s`, `0..1/3`)**: Nonlinear ramp `0px -> 20px` while holding the old background.
 * 2. **Crossfade (`0.4s..0.8s`, `1/3..2/3`)**: Holds peak `20px` blur while smoothly crossfading old -> new.
 * 3. **Blur Out (`0.8s..1.2s`, `2/3..1.0`)**: Nonlinear deceleration `20px -> 0px` on the settled new background.
 */
object CourseBackgroundBlurTransitionMath {

    const val MAX_BLUR_PX: Float = 20f
    const val BLUR_QUANTIZE_STEP_PX: Int = 2
    const val PHASE_BLUR_IN_DURATION_MS: Int = 400
    const val PHASE_CROSSFADE_DURATION_MS: Int = 400
    const val PHASE_BLUR_OUT_DURATION_MS: Int = 400
    const val TOTAL_DURATION_MS: Int =
        PHASE_BLUR_IN_DURATION_MS + PHASE_CROSSFADE_DURATION_MS + PHASE_BLUR_OUT_DURATION_MS // 1200ms
    const val SHEET_REVEAL_DELAY_MS: Long = 110L
    const val STAGGER_STEP_MS: Long = 26L
    const val MAX_STAGGER_MS: Long = 104L

    const val PHASE_BLUR_IN_END: Float = PHASE_BLUR_IN_DURATION_MS.toFloat() / TOTAL_DURATION_MS.toFloat()
    const val PHASE_CROSSFADE_END: Float =
        (PHASE_BLUR_IN_DURATION_MS + PHASE_CROSSFADE_DURATION_MS).toFloat() / TOTAL_DURATION_MS.toFloat()

    val BlurInEasing = CubicBezierEasing(0.32f, 0.0f, 0.18f, 1.0f)
    val CrossfadeEasing = CubicBezierEasing(0.35f, 0.0f, 0.25f, 1.0f)
    val BlurOutEasing = PageMotionController.NaturalTrackEasing

    fun computeStaggerDelayMs(orderIndex: Int): Long =
        (orderIndex.coerceAtLeast(0) * STAGGER_STEP_MS).coerceAtMost(MAX_STAGGER_MS)

    fun quantizeBlurPx(rawPx: Float): Int {
        val clamped = rawPx.coerceIn(0f, MAX_BLUR_PX)
        if (clamped < 1f) return 0
        val snapped = (clamped / BLUR_QUANTIZE_STEP_PX).roundToInt() * BLUR_QUANTIZE_STEP_PX
        return snapped.coerceIn(0, MAX_BLUR_PX.toInt())
    }

    fun evaluateFrame(progress: Float): BlurTransitionFrame {
        val p = progress.coerceIn(0f, 1f)
        return when {
            p >= 1f -> BlurTransitionFrame(
                phase = BlurTransitionPhase.COMPLETED,
                blurRadiusPx = 0f,
                quantizedBlurPx = 0,
                oldAlpha = 0f,
                newAlpha = 1f
            )

            p < PHASE_BLUR_IN_END -> {
                val local = (p / PHASE_BLUR_IN_END).coerceIn(0f, 1f)
                val eased = BlurInEasing.transform(local)
                val blurPx = eased * MAX_BLUR_PX
                BlurTransitionFrame(
                    phase = BlurTransitionPhase.BLUR_IN,
                    blurRadiusPx = blurPx,
                    quantizedBlurPx = quantizeBlurPx(blurPx),
                    oldAlpha = 1f,
                    newAlpha = 0f
                )
            }

            p < PHASE_CROSSFADE_END -> {
                val local = ((p - PHASE_BLUR_IN_END) / (PHASE_CROSSFADE_END - PHASE_BLUR_IN_END)).coerceIn(0f, 1f)
                val eased = CrossfadeEasing.transform(local)
                BlurTransitionFrame(
                    phase = BlurTransitionPhase.CROSSFADE,
                    blurRadiusPx = MAX_BLUR_PX,
                    quantizedBlurPx = MAX_BLUR_PX.toInt(),
                    oldAlpha = (1f - eased).coerceIn(0f, 1f),
                    newAlpha = eased.coerceIn(0f, 1f)
                )
            }

            else -> {
                val local = ((p - PHASE_CROSSFADE_END) / (1f - PHASE_CROSSFADE_END)).coerceIn(0f, 1f)
                val eased = BlurOutEasing.transform(local)
                val blurPx = (1f - eased) * MAX_BLUR_PX
                BlurTransitionFrame(
                    phase = BlurTransitionPhase.BLUR_OUT,
                    blurRadiusPx = blurPx,
                    quantizedBlurPx = quantizeBlurPx(blurPx),
                    oldAlpha = 0f,
                    newAlpha = 1f
                )
            }
        }
    }
}

/**
 * Shared quantized [BlurEffect] pool (at most 10 objects for `2..20px` in 2px steps) reused across
 * all simultaneously transitioning course blocks so multi-block switches allocate zero per-frame
 * RenderEffects and minimize GPU churn on mid/low-end devices.
 */
internal object SharedBlurEffectPool {
    private val cache = ConcurrentHashMap<Int, BlurEffect>()

    fun getOrNull(quantizedPx: Int): BlurEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || quantizedPx <= 0) return null
        return cache.getOrPut(quantizedPx) {
            val r = quantizedPx.toFloat()
            BlurEffect(r, r, TileMode.Clamp)
        }
    }
}

/**
 * Crisp image/GIF backdrop paired with the original lightweight vertical gradient readability
 * scrim (NO text-region Gaussian blur) so course text maintains high contrast without obscuring
 * the background image.
 */
@Composable
fun CourseBlockImageBackdrop(
    imageBitmap: ImageBitmap,
    adaptiveStyle: AdaptiveBlockTextStyle,
    modifier: Modifier = Modifier
) {
    val isUsable = remember(imageBitmap) {
        runCatching {
            val bmp = imageBitmap.asAndroidBitmap()
            !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
        }.getOrDefault(false)
    }
    if (!isUsable) return
    Box(modifier = modifier) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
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

/**
 * Lightweight 3-phase 20px Gaussian blur crossfade wrapper for a course block's background surface.
 *
 * Performance & lifecycle guarantees:
 * - When [transitionEvent] does not target [instanceKey], has already finished, or the page is not
 *   visible, renders [newBackgroundContent] directly with ZERO extra GPU blur or Animatable work.
 * - Uses [SharedBlurEffectPool] with quantized 2px steps (`0..20px`) and reads `progress.value`
 *   strictly inside [Modifier.graphicsLayer] -> 0 per-frame Compose recompositions.
 * - Stops immediately and releases state when page becomes invisible or animation completes.
 */
@Composable
fun CourseBlockBlurTransitionSurface(
    instanceKey: String,
    transitionEvent: CourseBackgroundTransitionEvent?,
    isPageVisible: Boolean,
    modifier: Modifier = Modifier,
    newBackgroundContent: @Composable BoxScope.() -> Unit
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

    var finishedEventId by remember(instanceKey) { mutableLongStateOf(-1L) }

    val previousSnapshot = if (
        transitionEvent != null &&
        instanceKey in transitionEvent.affectedInstanceKeys &&
        finishedEventId != transitionEvent.eventId &&
        animationsEnabled &&
        isPageVisible
    ) {
        transitionEvent.previousByInstanceKey[instanceKey]
    } else {
        null
    }

    if (previousSnapshot == null || transitionEvent == null) {
        Box(modifier = modifier, content = newBackgroundContent)
        return
    }

    val staggerOrder = transitionEvent.staggerOrderByInstanceKey[instanceKey] ?: 0
    val staggerDelayMs = CourseBackgroundBlurTransitionMath.computeStaggerDelayMs(staggerOrder)
    val progress = remember(transitionEvent.eventId, instanceKey) { Animatable(0f) }

    LaunchedEffect(transitionEvent.eventId, instanceKey, isPageVisible) {
        if (!isPageVisible) {
            finishedEventId = transitionEvent.eventId
            return@LaunchedEffect
        }
        progress.snapTo(0f)
        val totalDelay = transitionEvent.initialDelayMs + staggerDelayMs
        if (totalDelay > 0L) {
            delay(totalDelay)
        }
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = CourseBackgroundBlurTransitionMath.TOTAL_DURATION_MS,
                easing = LinearEasing
            )
        )
        finishedEventId = transitionEvent.eventId
    }

    Box(
        modifier = modifier.graphicsLayer {
            val frame = CourseBackgroundBlurTransitionMath.evaluateFrame(progress.value)
            renderEffect = SharedBlurEffectPool.getOrNull(frame.quantizedBlurPx)
        }
    ) {
        // Old background layer (fades out smoothly at peak 20px blur)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val frame = CourseBackgroundBlurTransitionMath.evaluateFrame(progress.value)
                    alpha = frame.oldAlpha
                }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(previousSnapshot.solidColor)
            )
            val prevBmp = previousSnapshot.imageBitmap?.takeIf { img ->
                runCatching {
                    val bmp = img.asAndroidBitmap()
                    !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
                }.getOrDefault(false)
            }
            if (prevBmp != null) {
                val prevStyle = previousSnapshot.imageAdaptiveStyle
                if (prevStyle != null) {
                    CourseBlockImageBackdrop(
                        imageBitmap = prevBmp,
                        adaptiveStyle = prevStyle,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Image(
                        bitmap = prevBmp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // New background layer (fades in smoothly at peak 20px blur, then clarifies to 0px)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val frame = CourseBackgroundBlurTransitionMath.evaluateFrame(progress.value)
                    alpha = frame.newAlpha
                },
            content = newBackgroundContent
        )

        // Lightweight soft frosted fallback on API < 31 where hardware RenderEffect is unavailable
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val frame = CourseBackgroundBlurTransitionMath.evaluateFrame(progress.value)
                        alpha = (frame.blurRadiusPx / CourseBackgroundBlurTransitionMath.MAX_BLUR_PX) * 0.22f
                    }
                    .background(Color.White)
            )
        }
    }
}

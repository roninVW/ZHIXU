package com.zhixu.app.feature.homework.geometric

import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.zhixu.app.feature.schedule.components.CourseBackgroundBlurTransitionMath
import com.zhixu.app.feature.schedule.components.SharedBlurEffectPool
import kotlinx.coroutines.delay
import kotlin.math.floor
import kotlin.math.min

/**
 * Strict 4-stage sequence for Geometric Homework Card status update animation:
 *
 * `COVER_WIPE (A) -> CHECKMARK_DRAW (B) + IN-FLIGHT BLINK (C) -> BLUR_FADE_OUT (D) -> COMPLETED`
 */
enum class StatusTransitionStage {
    IDLE,
    WHITE_COVER,
    CHECKMARK_DRAW,
    GLITCH_FLICKER,
    BLUR_FADE_OUT,
    COMPLETED
}

/**
 * Deterministic per-frame snapshot evaluated from elapsed milliseconds `[0..TOTAL_DURATION_MS]`.
 */
@Immutable
data class StatusTransitionFrame(
    val stage: StatusTransitionStage,
    /** Horizontal cover expansion fraction `[0f..1f]` anchored at card left edge (`x = 0`). */
    val whiteCoverFraction: Float,
    /** Geometric `✔` stroke drawing progress `[0f..1f]`. */
    val checkmarkDrawProgress: Float,
    /** Opacity of the checkmark during draw / in-flight 4×35ms flicker / fade-out `[0f..1f]`. */
    val checkmarkAlpha: Float,
    /** Overall opacity of the transition overlay surface `[0f..1f]` (strictly `1f` throughout Stages A..C). */
    val overlayAlpha: Float,
    /** Quantized Gaussian blur radius in px (`0..20px`, 2px step) for Stage D fade-out. */
    val quantizedBlurPx: Int,
    /** `true` once Stage D begins so the underlying card switches to its latest updated status. */
    val revealUpdatedCard: Boolean
)

/**
 * Pure deterministic math for the refined 1300ms geometric status transition:
 * - **Stage A (`0..340ms`)**: Left-to-right rectangular clip cover (`CubicBezier(0.16, 0, 0.08, 1)`).
 *   Dark theme -> pure white (`#FFFFFF`); Light theme -> pure black (`#0E0F13`).
 * - **Stage B+C (`340..900ms`, `560ms` total)**:
 *   - Full, unclipped large centered geometric `✔` stroke draws nonlinearly over `480ms`
 *     (`CubicBezier(0.22, 0, 0.14, 1)`), followed by an `80ms` solid lock-in beat.
 *   - Strictly BEFORE drawing finishes (`140ms..420ms` within Stage B), ONLY the `✔` executes
 *     **4 crisp visibility blinks** (`35ms` at `alpha = 0.08f` + `35ms` at `alpha = 1.0f` each).
 *   - Cover background stays 100% solid (`overlayAlpha = 1f`), ZERO glitch slice/offset distortion.
 * - **Stage D (`900..1300ms`, `400ms`)**: Reuses project's existing 20px quantized Gaussian blur
 *   (`SharedBlurEffectPool` + `CourseBackgroundBlurTransitionMath`) to blur & fade out the overlay,
 *   unveiling the updated geometric homework card.
 */
object HomeworkStatusTransitionMath {
    const val STAGE_A_COVER_MS: Int = 340
    const val STAGE_BC_DRAW_MS: Int = 480
    const val STAGE_BC_SETTLE_MS: Int = 80
    const val STAGE_BC_TOTAL_MS: Int = STAGE_BC_DRAW_MS + STAGE_BC_SETTLE_MS // 560ms
    const val STAGE_D_BLUR_FADE_OUT_MS: Int = 400

    const val STAGE_A_END_MS: Int = STAGE_A_COVER_MS // 340ms
    const val STAGE_BC_END_MS: Int = STAGE_A_END_MS + STAGE_BC_TOTAL_MS // 900ms
    const val TOTAL_DURATION_MS: Int = STAGE_BC_END_MS + STAGE_D_BLUR_FADE_OUT_MS // 1300ms

    /** In-flight `✔`-only flicker window strictly inside the 480ms stroke draw phase. */
    const val BLINK_START_OFFSET_MS: Int = 140
    const val BLINK_HALF_STEP_MS: Int = 35 // 35ms off + 35ms on = 70ms per blink
    const val BLINK_COUNT: Int = 4
    const val BLINK_END_OFFSET_MS: Int = BLINK_START_OFFSET_MS + BLINK_HALF_STEP_MS * 2 * BLINK_COUNT // 420ms
    const val BLINK_DIM_ALPHA: Float = 0.08f

    /** Theme-inverted cover & checkmark colors. */
    val DarkModeCoverColor: Color = Color.White
    val DarkModeCheckmarkColor: Color = Color(0xFF15161A)
    val LightModeCoverColor: Color = Color(0xFF0E0F13)
    val LightModeCheckmarkColor: Color = Color.White

    /** Decisive fast-in, crisp mechanical settle (zero bounce) for Stage A wipe. */
    val CoverWipeEasing = CubicBezierEasing(0.16f, 0.0f, 0.08f, 1.0f)

    /** Smooth nonlinear stroke acceleration & deceleration for Stage B `✔` drawing. */
    val CheckmarkDrawEasing = CubicBezierEasing(0.22f, 0.0f, 0.14f, 1.0f)

    /** Reuses existing project blur-in / blur-out curves from CourseBackgroundBlurTransitionMath. */
    val BlurRampEasing = CourseBackgroundBlurTransitionMath.BlurInEasing
    val FadeOutEasing = CourseBackgroundBlurTransitionMath.BlurOutEasing

    fun coverColorFor(isDarkTheme: Boolean): Color =
        if (isDarkTheme) DarkModeCoverColor else LightModeCoverColor

    fun checkmarkColorFor(isDarkTheme: Boolean): Color =
        if (isDarkTheme) DarkModeCheckmarkColor else LightModeCheckmarkColor

    fun evaluateAtMillis(elapsedMs: Float): StatusTransitionFrame {
        val t = elapsedMs.coerceIn(0f, TOTAL_DURATION_MS.toFloat())
        return when {
            t >= TOTAL_DURATION_MS.toFloat() -> StatusTransitionFrame(
                stage = StatusTransitionStage.COMPLETED,
                whiteCoverFraction = 0f,
                checkmarkDrawProgress = 0f,
                checkmarkAlpha = 0f,
                overlayAlpha = 0f,
                quantizedBlurPx = 0,
                revealUpdatedCard = true
            )

            t < STAGE_A_END_MS -> {
                val local = (t / STAGE_A_COVER_MS.toFloat()).coerceIn(0f, 1f)
                val cover = CoverWipeEasing.transform(local).coerceIn(0f, 1f)
                StatusTransitionFrame(
                    stage = StatusTransitionStage.WHITE_COVER,
                    whiteCoverFraction = cover,
                    checkmarkDrawProgress = 0f,
                    checkmarkAlpha = 0f,
                    overlayAlpha = 1f,
                    quantizedBlurPx = 0,
                    revealUpdatedCard = false
                )
            }

            t < STAGE_BC_END_MS -> {
                val elapsedBC = (t - STAGE_A_END_MS).coerceAtLeast(0f)
                val drawRaw = (elapsedBC / STAGE_BC_DRAW_MS.toFloat()).coerceIn(0f, 1f)
                val drawProgress = CheckmarkDrawEasing.transform(drawRaw).coerceIn(0f, 1f)

                val inBlinkWindow = elapsedBC >= BLINK_START_OFFSET_MS && elapsedBC < BLINK_END_OFFSET_MS
                val checkAlpha = if (inBlinkWindow) {
                    val stepIndex = floor((elapsedBC - BLINK_START_OFFSET_MS) / BLINK_HALF_STEP_MS.toFloat()).toInt()
                    if (stepIndex % 2 == 0) BLINK_DIM_ALPHA else 1f
                } else {
                    1f
                }
                val stage = if (inBlinkWindow) {
                    StatusTransitionStage.GLITCH_FLICKER
                } else {
                    StatusTransitionStage.CHECKMARK_DRAW
                }

                StatusTransitionFrame(
                    stage = stage,
                    whiteCoverFraction = 1f,
                    checkmarkDrawProgress = drawProgress,
                    checkmarkAlpha = checkAlpha,
                    overlayAlpha = 1f,
                    quantizedBlurPx = 0,
                    revealUpdatedCard = false
                )
            }

            else -> {
                val local = ((t - STAGE_BC_END_MS) / STAGE_D_BLUR_FADE_OUT_MS.toFloat()).coerceIn(0f, 1f)
                val blurPx = BlurRampEasing.transform(local) * CourseBackgroundBlurTransitionMath.MAX_BLUR_PX
                val fadeOut = (1f - FadeOutEasing.transform(local)).coerceIn(0f, 1f)
                StatusTransitionFrame(
                    stage = StatusTransitionStage.BLUR_FADE_OUT,
                    whiteCoverFraction = 1f,
                    checkmarkDrawProgress = 1f,
                    checkmarkAlpha = 1f,
                    overlayAlpha = fadeOut,
                    quantizedBlurPx = CourseBackgroundBlurTransitionMath.quantizeBlurPx(blurPx),
                    revealUpdatedCard = true
                )
            }
        }
    }
}

/**
 * Self-contained 4-stage transition overlay mounted strictly when a homework card has an active
 * [QueuedStatusTransition].
 *
 * Performance guarantees:
 * - Zero per-frame Compose recompositions: elapsed ms is read strictly inside `graphicsLayer` and `Canvas`.
 * - Zero per-frame Path / PathMeasure / Bitmap allocations.
 * - Reuses project's [SharedBlurEffectPool] on API 31+ and gracefully falls back to clean nonlinear
 *   fade-out on API 24–30.
 */
@Composable
fun HomeworkStatusTransitionOverlay(
    transition: QueuedStatusTransition,
    isDarkTheme: Boolean,
    isPageVisible: Boolean,
    onRevealUpdatedCard: () -> Unit,
    onFinished: (eventId: Long) -> Unit,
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

    val elapsedMs = remember(transition.eventId, transition.taskKey) { Animatable(0f) }
    val fullPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    LaunchedEffect(transition.eventId, transition.taskKey, isPageVisible) {
        if (!isPageVisible || !animationsEnabled) {
            onRevealUpdatedCard()
            onFinished(transition.eventId)
            return@LaunchedEffect
        }
        elapsedMs.snapTo(0f)
        if (transition.startDelayMs > 0L) {
            delay(transition.startDelayMs)
        }
        // Run Stages A + B/C (0..900ms) while underlying card preserves pre-update visuals
        elapsedMs.animateTo(
            targetValue = HomeworkStatusTransitionMath.STAGE_BC_END_MS.toFloat(),
            animationSpec = tween(
                durationMillis = HomeworkStatusTransitionMath.STAGE_BC_END_MS,
                easing = LinearEasing
            )
        )
        // Flip underlying card to its latest updated status right as Stage D Gaussian blur fade-out begins
        onRevealUpdatedCard()
        elapsedMs.animateTo(
            targetValue = HomeworkStatusTransitionMath.TOTAL_DURATION_MS.toFloat(),
            animationSpec = tween(
                durationMillis = HomeworkStatusTransitionMath.STAGE_D_BLUR_FADE_OUT_MS,
                easing = LinearEasing
            )
        )
        onFinished(transition.eventId)
    }

    val coverColor = HomeworkStatusTransitionMath.coverColorFor(isDarkTheme)
    val checkmarkColor = HomeworkStatusTransitionMath.checkmarkColorFor(isDarkTheme)

    Box(
        modifier = modifier
            .fillMaxSize()
            .clearAndSetSemantics {}
            .graphicsLayer {
                val frame = HomeworkStatusTransitionMath.evaluateAtMillis(elapsedMs.value)
                alpha = frame.overlayAlpha
                renderEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && frame.quantizedBlurPx > 0) {
                    SharedBlurEffectPool.getOrNull(frame.quantizedBlurPx)
                } else {
                    null
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val frame = HomeworkStatusTransitionMath.evaluateAtMillis(elapsedMs.value)
            if (frame.whiteCoverFraction <= 0.001f || frame.stage == StatusTransitionStage.COMPLETED) {
                return@Canvas
            }

            // Stage A..D: Left-anchored horizontal rectangular clip cover (dark -> white, light -> black)
            val coverRightPx = size.width * frame.whiteCoverFraction
            clipRect(left = 0f, top = 0f, right = coverRightPx, bottom = size.height) {
                drawRect(
                    color = coverColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height)
                )

                // Stage B..D: Large, cleanly centered, unclipped geometric ✔ with in-flight 4×35ms flicker
                if (frame.checkmarkDrawProgress > 0.001f && frame.checkmarkAlpha > 0.001f) {
                    val iconSide = min(size.height * 0.78f, size.width * 0.28f)
                        .coerceIn(44f * density, 68f * density)
                    val origin = Offset(
                        x = (size.width - iconSide) * 0.5f,
                        y = (size.height - iconSide) * 0.5f
                    )
                    val strokeW = (iconSide * 0.115f).coerceIn(4.5f * density, 7.2f * density)
                    val colorWithAlpha = checkmarkColor.copy(alpha = frame.checkmarkAlpha)

                    drawGeometricCheckmarkStroke(
                        origin = origin,
                        iconSize = iconSide,
                        drawProgress = frame.checkmarkDrawProgress,
                        color = colorWithAlpha,
                        strokeWidthPx = strokeW,
                        fullPath = fullPath,
                        segmentPath = segmentPath,
                        pathMeasure = pathMeasure
                    )
                }
            }
        }
    }
}

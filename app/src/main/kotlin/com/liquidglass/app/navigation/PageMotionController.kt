package com.liquidglass.app.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Unified horizontal track motion controller for the four primary Dock pages:
 *   Schedule (0) — Homework (1) — Files (2) — Settings (3)
 *
 * Key properties:
 * - Single continuous `trackPosition` (0f..3f) drives ALL four pages together as one panoramic canvas.
 * - Natural cubic Bézier curve (gentle launch acceleration -> fluid mid-glide -> soft deceleration,
 *   zero overshoot/bounce) with duration in the 360–440ms range.
 * - Handles rapid consecutive Dock clicks cleanly by cancelling the previous motion job and
 *   continuing seamlessly from the exact current `trackPosition` to the newly requested page.
 * - Ignores duplicate requests targeting the current destination.
 */
@Stable
class PageMotionController(
    private val scope: CoroutineScope,
    initialDestination: AppDestination = AppDestination.Schedule
) {
    private val destinations = AppDestination.entries
    private val initialIndex = destinations.indexOf(initialDestination).coerceAtLeast(0)

    private val trackAnim = Animatable(initialIndex.toFloat())
    private var activeMotionJob: Job? = null

    var targetIndex by mutableIntStateOf(initialIndex)
        private set

    var isMoving by mutableStateOf(false)
        private set

    /** Continuous fractional index on the unified horizontal track [0f .. pageCount-1]. */
    val trackPosition: Float
        get() = trackAnim.value

    val targetDestination: AppDestination
        get() = destinations[targetIndex.coerceIn(0, destinations.lastIndex)]

    fun navigateTo(
        destination: AppDestination,
        onTargetChanged: ((AppDestination) -> Unit)? = null
    ) {
        val nextIndex = destinations.indexOf(destination).coerceIn(0, destinations.lastIndex)
        if (nextIndex == targetIndex) return

        targetIndex = nextIndex
        onTargetChanged?.invoke(destination)

        val distance = abs(nextIndex - trackAnim.value)
        val durationMs = durationForDistance(distance)

        // Smoothly interrupt any in-flight motion and redirect from exact live trackPosition
        activeMotionJob?.cancel()
        activeMotionJob = scope.launch {
            isMoving = true
            try {
                trackAnim.animateTo(
                    targetValue = nextIndex.toFloat(),
                    animationSpec = tween(
                        durationMillis = durationMs,
                        easing = NaturalTrackEasing
                    )
                )
            } finally {
                if (targetIndex == nextIndex) {
                    isMoving = false
                }
            }
        }
    }

    companion object {
        /**
         * Smooth iOS/MIUIX-inspired deceleration curve:
         * brisk, organic initial acceleration -> fluid mid-travel -> soft settle with zero bounce.
         */
        val NaturalTrackEasing = CubicBezierEasing(0.22f, 0.92f, 0.28f, 1.0f)

        fun durationForDistance(pageDistance: Float): Int = when {
            pageDistance <= 1.05f -> 360
            pageDistance <= 2.05f -> 405
            else -> 440
        }

        /**
         * Computes exact integer pixel X offsets for all pages on the continuous horizontal track.
         * Uses ONE shared rounded `baseOffsetPx` so adjacent pages ALWAYS have an exact 0px seam:
         *   offsets[i + 1] - offsets[i] == pageWidthPx
         */
        fun computeTrackPageOffsetsPx(
            pageWidthPx: Int,
            trackPosition: Float,
            pageCount: Int = AppDestination.entries.size
        ): IntArray {
            val safeWidth = pageWidthPx.coerceAtLeast(0)
            val baseOffsetPx = -(trackPosition * safeWidth).roundToInt()
            return IntArray(pageCount) { index ->
                baseOffsetPx + index * safeWidth
            }
        }
    }
}

@Composable
fun rememberPageMotionController(
    initialDestination: AppDestination = AppDestination.Schedule
): PageMotionController {
    val scope = rememberCoroutineScope()
    return remember(scope) { PageMotionController(scope, initialDestination) }
}

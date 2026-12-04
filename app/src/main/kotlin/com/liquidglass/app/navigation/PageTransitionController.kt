package com.liquidglass.app.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Unified horizontal navigation track containing all primary Dock pages and the
 * adjacent Schedule authorization subpage.
 *
 * `ScheduleAuth` sits logically right next to `Schedule` (0.5f) so entering it slides
 * forward (Schedule -> left, ScheduleAuth -> from right) and returning slides backward,
 * while NEVER appearing as a Dock navigation tab.
 */
enum class AppPage(
    val trackOrder: Float,
    val dockDestination: AppDestination?
) {
    Schedule(trackOrder = 0f, dockDestination = AppDestination.Schedule),
    ScheduleAuth(trackOrder = 0.5f, dockDestination = null),
    Homework(trackOrder = 1f, dockDestination = AppDestination.Homework),
    Files(trackOrder = 2f, dockDestination = AppDestination.Files),
    Settings(trackOrder = 3f, dockDestination = AppDestination.Settings);

    companion object {
        fun fromDestination(destination: AppDestination): AppPage = when (destination) {
            AppDestination.Schedule -> Schedule
            AppDestination.Homework -> Homework
            AppDestination.Files -> Files
            AppDestination.Settings -> Settings
        }
    }
}

/**
 * Coordinates continuous, uniform-speed horizontal linear page transitions across [AppPage].
 *
 * Guarantees:
 * - Pure linear horizontal displacement (`LinearEasing`), exact 1-page-width travel distance
 * - Re-entry lock while a transition is in progress (prevents double-tap jitter/conflicts)
 * - Exact pixel-aligned edge-to-edge sync between outgoing and incoming pages (zero seam)
 * - Synchronized Dock visibility progress when entering/leaving the ScheduleAuth subpage
 */
@Stable
class PageTransitionController(
    private val scope: CoroutineScope,
    initialPage: AppPage = AppPage.Schedule
) {
    var currentPage by mutableStateOf(initialPage)
        private set

    var previousPage by mutableStateOf<AppPage?>(null)
        private set

    /** +1 = moving forward (current slides left, target enters from right); -1 = moving backward. */
    var transitionDirection by mutableIntStateOf(0)
        private set

    var isTransitioning by mutableStateOf(false)
        private set

    private val progressAnim = Animatable(1f)

    val progress: Float
        get() = progressAnim.value

    /**
     * 1f when the floating Dock should be fully visible (primary pages),
     * 0f when inside ScheduleAuth, linearly interpolated during transitions between them.
     */
    val dockVisibilityProgress: Float
        get() {
            val prev = previousPage
            val cur = currentPage
            val p = progress.coerceIn(0f, 1f)
            return when {
                !isTransitioning || prev == null -> if (cur.dockDestination != null) 1f else 0f
                prev.dockDestination != null && cur.dockDestination == null -> 1f - p
                prev.dockDestination == null && cur.dockDestination != null -> p
                else -> if (cur.dockDestination != null) 1f else 0f
            }
        }

    fun navigateTo(target: AppPage, onDestinationSynced: ((AppDestination) -> Unit)? = null) {
        if (isTransitioning || target == currentPage) return

        val from = currentPage
        val direction = computeDirection(from, target)

        previousPage = from
        currentPage = target
        transitionDirection = direction
        isTransitioning = true

        target.dockDestination?.let { onDestinationSynced?.invoke(it) }

        scope.launch {
            try {
                progressAnim.snapTo(0f)
                progressAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = TRANSITION_DURATION_MS,
                        easing = LinearEasing
                    )
                )
            } finally {
                previousPage = null
                isTransitioning = false
            }
        }
    }

    fun navigateToDestination(
        destination: AppDestination,
        onDestinationSynced: ((AppDestination) -> Unit)? = null
    ) {
        navigateTo(AppPage.fromDestination(destination), onDestinationSynced)
    }

    fun openScheduleAuth() {
        navigateTo(AppPage.ScheduleAuth)
    }

    fun closeScheduleAuth(onDestinationSynced: ((AppDestination) -> Unit)? = null) {
        navigateTo(AppPage.Schedule, onDestinationSynced)
    }

    companion object {
        const val TRANSITION_DURATION_MS = 260

        fun computeDirection(from: AppPage, to: AppPage): Int =
            if (to.trackOrder >= from.trackOrder) 1 else -1

        /**
         * Returns exact integer pixel X offsets (fromPageX to toPageX) with guaranteed 0px seam:
         * - When direction > 0: fromX = -travel, toX = width - travel  (toX - fromX == width)
         * - When direction < 0: fromX = +travel, toX = travel - width  (fromX - toX == width)
         */
        fun computePageOffsetsPx(
            pageWidthPx: Int,
            direction: Int,
            progress: Float
        ): Pair<Int, Int> {
            val safeWidth = pageWidthPx.coerceAtLeast(0)
            val travel = (progress.coerceIn(0f, 1f) * safeWidth).roundToInt()
            return if (direction >= 0) {
                -travel to (safeWidth - travel)
            } else {
                travel to (travel - safeWidth)
            }
        }
    }
}

@Composable
fun rememberPageTransitionController(
    initialPage: AppPage = AppPage.Schedule
): PageTransitionController {
    val scope = rememberCoroutineScope()
    return remember(scope) { PageTransitionController(scope, initialPage) }
}

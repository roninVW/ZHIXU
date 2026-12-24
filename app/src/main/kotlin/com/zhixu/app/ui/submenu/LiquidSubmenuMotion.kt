package com.zhixu.app.ui.submenu

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI

/**
 * Resolved settled panel placement inside the safe window bounds.
 */
@Immutable
data class SubmenuPlacement(
    val rect: Rect,
    /** True when the panel opens downward from the anchor's top edge; false when flipped upward. */
    val alignTop: Boolean
)

/**
 * Per-frame panel geometry and corner radius during an expand or collapse transition.
 */
@Immutable
data class SubmenuFrame(
    val rect: Rect,
    val cornerRadius: Dp
)

/**
 * Pure physics specs and geometry math for [LiquidSubmenu].
 *
 * Uses natural damping-ratio + response-period springs (`stiffness = (2*pi / response)^2`)
 * with decoupled size and center-position springs so both icon-anchored transforms and
 * row-anchored dropdowns follow smooth, non-linear organic trajectories rather than plain scales.
 */
object LiquidSubmenuMotion {
    internal const val SETTLE_THRESHOLD: Float = 0.0015f

    const val TRANSFORM_CROSSFADE_MS: Int = 80
    const val TRANSFORM_CROSSFADE_DELAY_MS: Int = 50
    const val TRANSFORM_BLUR_PX: Float = 50f

    const val ARC_START_WIDTH_FRACTION: Float = 0.69f
    const val ARC_START_ASPECT_RATIO: Float = 0.20f
    const val ARC_START_CORNER_DP: Float = 4f
    const val ARC_EXIT_BLUR_DP: Float = 30f
    const val ARC_VISIBLE_THRESHOLD: Float = 0.10f

    /**
     * Builds a Compose [SpringSpec] from damping ratio and undamped period (response time in seconds).
     */
    @Stable
    fun <T> responseSpring(
        dampingRatio: Float,
        responseSeconds: Float,
        visibilityThreshold: T? = null
    ): SpringSpec<T> {
        require(responseSeconds > 0f) { "responseSeconds must be > 0, was $responseSeconds" }
        val omega = (2.0 * PI) / responseSeconds
        val stiffness = (omega * omega).toFloat()
        return spring(
            dampingRatio = dampingRatio,
            stiffness = stiffness,
            visibilityThreshold = visibilityThreshold
        )
    }

    /** Size and corner-radius spring for icon/button Transform menus. */
    @Stable
    fun transformBounds(entering: Boolean): SpringSpec<Float> = if (entering) {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.40f, visibilityThreshold = SETTLE_THRESHOLD)
    } else {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.28f, visibilityThreshold = SETTLE_THRESHOLD)
    }

    /**
     * Center-position spring for Transform menus.
     * Deliberately faster than [transformBounds] on open and slower on close so the panel
     * moves naturally into position while expanding and tucks inward cleanly while closing.
     */
    @Stable
    fun transformCenter(entering: Boolean): SpringSpec<Float> = if (entering) {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.25f, visibilityThreshold = SETTLE_THRESHOLD)
    } else {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.40f, visibilityThreshold = SETTLE_THRESHOLD)
    }

    /** Trigger icon copy dissolve ramp (swaps delay direction between enter and exit). */
    @Stable
    fun transformIconFade(entering: Boolean): FiniteAnimationSpec<Float> = tween(
        durationMillis = TRANSFORM_CROSSFADE_MS,
        delayMillis = if (entering) 0 else TRANSFORM_CROSSFADE_DELAY_MS,
        easing = LinearEasing
    )

    /** Menu item content dissolve ramp (paired with [transformIconFade]). */
    @Stable
    fun transformContentFade(entering: Boolean): FiniteAnimationSpec<Float> = tween(
        durationMillis = TRANSFORM_CROSSFADE_MS,
        delayMillis = if (entering) TRANSFORM_CROSSFADE_DELAY_MS else 0,
        easing = LinearEasing
    )

    /** Size spring for row-anchored DropdownArc menus. */
    @Stable
    fun arcBounds(entering: Boolean): SpringSpec<Float> = if (entering) {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.35f, visibilityThreshold = SETTLE_THRESHOLD)
    } else {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.22f, visibilityThreshold = SETTLE_THRESHOLD)
    }

    /** Position spring for row-anchored DropdownArc menus (swaps speed with [arcBounds] for curved arc). */
    @Stable
    fun arcPosition(entering: Boolean): SpringSpec<Float> = if (entering) {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.22f, visibilityThreshold = SETTLE_THRESHOLD)
    } else {
        responseSpring(dampingRatio = 0.80f, responseSeconds = 0.35f, visibilityThreshold = SETTLE_THRESHOLD)
    }

    /** Opacity ramp for DropdownArc menus: crisp 50ms reveal, soft 200ms fade-out. */
    @Stable
    fun arcFade(entering: Boolean): FiniteAnimationSpec<Float> = tween(
        durationMillis = if (entering) 50 else 200,
        easing = LinearEasing
    )

    /** One-sided blur for DropdownArc menus: sharp entry, soft blurred exit. */
    @Stable
    fun arcSharpness(entering: Boolean): FiniteAnimationSpec<Float> = if (entering) {
        snap()
    } else {
        tween(durationMillis = 200, easing = LinearEasing)
    }

    /** Anchor value fade spring for preference rows while their dropdown is open. */
    @Stable
    fun anchorValueFade(): SpringSpec<Float> = responseSpring(dampingRatio = 0.95f, responseSeconds = 0.35f)

    /** Row press highlight release spring. */
    @Stable
    fun itemPressColor(pressed: Boolean): SpringSpec<Color> = if (pressed) {
        responseSpring(dampingRatio = 1f, responseSeconds = 0.10f)
    } else {
        responseSpring(dampingRatio = 1f, responseSeconds = 0.16f)
    }

    fun alignLeft(
        anchorLeft: Float,
        anchorRight: Float,
        panelWidth: Float,
        direction: LayoutDirection,
        horizontalAlignment: Alignment.Horizontal
    ): Float = when (horizontalAlignment) {
        Alignment.Start -> if (direction == LayoutDirection.Ltr) anchorLeft else anchorRight - panelWidth
        Alignment.CenterHorizontally -> (anchorLeft + anchorRight - panelWidth) * 0.5f
        else -> if (direction == LayoutDirection.Ltr) anchorRight - panelWidth else anchorLeft
    }

    /**
     * Computes settled panel bounds inside [windowBounds] with [safeMargin] clearance.
     * Flips upward automatically when space below is insufficient and space above is larger.
     */
    fun placeSubmenu(
        anchor: Rect,
        panelSize: Size,
        safeMargin: Float,
        windowBounds: Rect,
        direction: LayoutDirection = LayoutDirection.Ltr,
        horizontalAlignment: Alignment.Horizontal = Alignment.End
    ): SubmenuPlacement {
        val alignedLeft = alignLeft(anchor.left, anchor.right, panelSize.width, direction, horizontalAlignment)
        val minLeft = windowBounds.left + safeMargin
        val maxLeft = (windowBounds.right - panelSize.width - safeMargin).coerceAtLeast(minLeft)
        val left = alignedLeft.coerceIn(minLeft, maxLeft)

        val minTop = minOf(windowBounds.top + safeMargin, anchor.top).coerceAtLeast(windowBounds.top)
        val spaceBelow = windowBounds.bottom - safeMargin - anchor.top
        val spaceAbove = anchor.bottom - minTop
        val alignTop = panelSize.height <= spaceBelow || spaceBelow >= spaceAbove
        val desiredTop = if (alignTop) anchor.top else anchor.bottom - panelSize.height
        val maxTop = (windowBounds.bottom - panelSize.height - safeMargin).coerceAtLeast(minTop)
        val top = desiredTop.coerceIn(minTop, maxTop)
        return SubmenuPlacement(
            rect = Rect(left, top, left + panelSize.width, top + panelSize.height),
            alignTop = alignTop
        )
    }

    /**
     * Computes settled bounds for a preference dropdown anchored to its trailing value text/chevron.
     */
    fun placeDropdownSubmenu(
        rowAnchor: Rect,
        valueAnchor: Rect?,
        panelSize: Size,
        safeMargin: Float,
        windowBounds: Rect,
        direction: LayoutDirection = LayoutDirection.Ltr
    ): SubmenuPlacement {
        if (valueAnchor == null || valueAnchor.isEmpty) {
            return placeSubmenu(rowAnchor, panelSize, safeMargin, windowBounds, direction)
        }
        val desiredLeft = if (valueAnchor.center.x <= windowBounds.center.x) {
            valueAnchor.left
        } else {
            valueAnchor.right - panelSize.width
        }
        val minLeft = windowBounds.left + safeMargin
        val maxLeft = (windowBounds.right - panelSize.width - safeMargin).coerceAtLeast(minLeft)
        val left = desiredLeft.coerceIn(minLeft, maxLeft)
        val vertical = placeSubmenu(valueAnchor, panelSize, safeMargin, windowBounds, LayoutDirection.Ltr)
        return SubmenuPlacement(
            rect = Rect(left, vertical.rect.top, left + panelSize.width, vertical.rect.bottom),
            alignTop = vertical.alignTop
        )
    }

    /**
     * Interpolates bounds and corner radius for [LiquidSubmenuPresentation.Transform].
     * Preserves natural spring overshoot in [sizeFraction] and [positionFraction].
     */
    fun computeTransformFrame(
        anchor: Rect,
        endSize: Size,
        placement: SubmenuPlacement,
        sizeFraction: Float,
        positionFraction: Float,
        startRadius: Dp,
        endRadius: Dp
    ): SubmenuFrame {
        val safeAnchorW = anchor.width.coerceAtLeast(1f)
        val safeAnchorH = anchor.height.coerceAtLeast(1f)
        val width = (safeAnchorW + (endSize.width - safeAnchorW) * sizeFraction).coerceAtLeast(1f)
        val height = (safeAnchorH + (endSize.height - safeAnchorH) * sizeFraction).coerceAtLeast(1f)
        val centerX = anchor.center.x + (placement.rect.center.x - anchor.center.x) * positionFraction
        val centerY = anchor.center.y + (placement.rect.center.y - anchor.center.y) * positionFraction
        val radius = (startRadius.value + (endRadius.value - startRadius.value) * sizeFraction)
            .coerceAtLeast(0f).dp
        return SubmenuFrame(
            rect = Rect(
                left = centerX - width * 0.5f,
                top = centerY - height * 0.5f,
                right = centerX + width * 0.5f,
                bottom = centerY + height * 0.5f
            ),
            cornerRadius = radius
        )
    }

    /**
     * Interpolates size and center independently for [LiquidSubmenuPresentation.DropdownArc].
     */
    fun computeArcFrame(
        rowAnchor: Rect,
        valueAnchor: Rect?,
        endSize: Size,
        windowBounds: Rect,
        safeMargin: Float,
        sizeFraction: Float,
        positionFraction: Float,
        startRadius: Dp,
        endRadius: Dp,
        direction: LayoutDirection = LayoutDirection.Ltr
    ): SubmenuFrame {
        val placement = placeDropdownSubmenu(rowAnchor, valueAnchor, endSize, safeMargin, windowBounds, direction)
        val clampedSize = sizeFraction.coerceAtLeast(0f)
        val startWidth = endSize.width * ARC_START_WIDTH_FRACTION
        val startHeight = startWidth * ARC_START_ASPECT_RATIO
        val width = (startWidth + (endSize.width - startWidth) * clampedSize).coerceAtLeast(1f)
        val endRatio = if (endSize.width > 0f) endSize.height / endSize.width else 1f
        val ratio = ARC_START_ASPECT_RATIO + (endRatio - ARC_START_ASPECT_RATIO) * clampedSize
        val height = (width * ratio).coerceAtLeast(1f)

        val alignLeft = valueAnchor?.takeUnless { it.isEmpty }
            ?.let { it.center.x <= windowBounds.center.x }
            ?: (direction == LayoutDirection.Rtl)
        val startCenterX = if (alignLeft) {
            placement.rect.left + startWidth * 0.5f
        } else {
            placement.rect.right - startWidth * 0.5f
        }
        val targetAnchor = valueAnchor?.takeUnless { it.isEmpty } ?: rowAnchor
        val anchorInsideVertical = targetAnchor.top > placement.rect.top && targetAnchor.bottom < placement.rect.bottom
        val minStartCenterY = placement.rect.top + startHeight * 0.5f
        val maxStartCenterY = (placement.rect.bottom - startHeight * 0.5f).coerceAtLeast(minStartCenterY)
        val startCenterY = when {
            anchorInsideVertical -> targetAnchor.center.y.coerceIn(minStartCenterY, maxStartCenterY)
            placement.alignTop -> minStartCenterY
            else -> maxStartCenterY
        }

        val centerX = startCenterX + (placement.rect.center.x - startCenterX) * positionFraction
        val centerY = startCenterY + (placement.rect.center.y - startCenterY) * positionFraction
        val radius = (startRadius.value + (endRadius.value - startRadius.value) * clampedSize)
            .coerceAtLeast(0f).dp

        return SubmenuFrame(
            rect = Rect(
                left = centerX - width * 0.5f,
                top = centerY - height * 0.5f,
                right = centerX + width * 0.5f,
                bottom = centerY + height * 0.5f
            ),
            cornerRadius = radius
        )
    }
}

package com.zhixu.app.ui.submenu

import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class LiquidSubmenuUnitTest {

    @Test
    fun responseSpring_computesExactStiffnessAndDecoupledAsymmetry() {
        val enterBounds = LiquidSubmenuMotion.transformBounds(entering = true)
        val exitBounds = LiquidSubmenuMotion.transformBounds(entering = false)
        val enterCenter = LiquidSubmenuMotion.transformCenter(entering = true)
        val exitCenter = LiquidSubmenuMotion.transformCenter(entering = false)

        val expectedEnterBoundsStiffness = ((2.0 * PI) / 0.40).let { (it * it).toFloat() }
        assertEquals(expectedEnterBoundsStiffness, enterBounds.stiffness, 0.05f)
        assertEquals(0.80f, enterBounds.dampingRatio, 0.0001f)

        // Signature dual-spring motion: center moves faster than size on enter, slower on exit
        assertTrue(enterCenter.stiffness > enterBounds.stiffness)
        assertTrue(exitBounds.stiffness > exitCenter.stiffness)

        // Same speed swap for DropdownArc
        val arcEnterBounds = LiquidSubmenuMotion.arcBounds(entering = true)
        val arcEnterPos = LiquidSubmenuMotion.arcPosition(entering = true)
        val arcExitBounds = LiquidSubmenuMotion.arcBounds(entering = false)
        val arcExitPos = LiquidSubmenuMotion.arcPosition(entering = false)
        assertTrue(arcEnterPos.stiffness > arcEnterBounds.stiffness)
        assertTrue(arcExitBounds.stiffness > arcExitPos.stiffness)
    }

    @Test
    fun placeSubmenu_clampsInsideSafeWindowAndFlipsUpwardNearBottom() {
        val window = Rect(left = 0f, top = 80f, right = 1080f, bottom = 2200f)
        val margin = 36f
        val panelSize = Size(width = 600f, height = 800f)

        // Top-right button near right edge -> aligns end and clamps inside safe margin
        val topRightAnchor = Rect(left = 990f, top = 110f, right = 1068f, bottom = 200f)
        val topPlacement = LiquidSubmenuMotion.placeSubmenu(
            anchor = topRightAnchor,
            panelSize = panelSize,
            safeMargin = margin,
            windowBounds = window,
            direction = LayoutDirection.Ltr,
            horizontalAlignment = Alignment.End
        )
        assertTrue(topPlacement.alignTop)
        assertTrue(topPlacement.rect.left >= window.left + margin - 0.01f)
        assertTrue(topPlacement.rect.right <= window.right - margin + 0.01f)
        assertTrue(topPlacement.rect.top >= window.top)

        // Bottom-edge button with little space below -> flips upward cleanly
        val bottomAnchor = Rect(left = 960f, top = 1950f, right = 1040f, bottom = 2040f)
        val bottomPlacement = LiquidSubmenuMotion.placeSubmenu(
            anchor = bottomAnchor,
            panelSize = panelSize,
            safeMargin = margin,
            windowBounds = window,
            direction = LayoutDirection.Ltr,
            horizontalAlignment = Alignment.End
        )
        assertFalse(bottomPlacement.alignTop)
        assertEquals(bottomAnchor.bottom, bottomPlacement.rect.bottom, 0.5f)
        assertTrue(bottomPlacement.rect.top >= window.top)
    }

    @Test
    fun placeDropdownSubmenu_alignsToValueAnchorNearestEdgeAndFallsBackToRow() {
        val window = Rect(left = 0f, top = 100f, right = 1080f, bottom = 2200f)
        val margin = 36f
        val panelSize = Size(width = 560f, height = 420f)
        val rowRect = Rect(left = 48f, top = 500f, right = 1032f, bottom = 660f)

        // Trailing value on right half -> aligns right edge to valueAnchor.right
        val rightValue = Rect(left = 780f, top = 540f, right = 1000f, bottom = 620f)
        val rightPlaced = LiquidSubmenuMotion.placeDropdownSubmenu(
            rowAnchor = rowRect,
            valueAnchor = rightValue,
            panelSize = panelSize,
            safeMargin = margin,
            windowBounds = window
        )
        assertEquals(rightValue.right, rightPlaced.rect.right, 0.5f)

        // Value on left half -> aligns left edge to valueAnchor.left
        val leftValue = Rect(left = 100f, top = 540f, right = 320f, bottom = 620f)
        val leftPlaced = LiquidSubmenuMotion.placeDropdownSubmenu(
            rowAnchor = rowRect,
            valueAnchor = leftValue,
            panelSize = panelSize,
            safeMargin = margin,
            windowBounds = window
        )
        assertEquals(leftValue.left, leftPlaced.rect.left, 0.5f)

        // Null value anchor falls back cleanly to row bounds
        val fallbackPlaced = LiquidSubmenuMotion.placeDropdownSubmenu(
            rowAnchor = rowRect,
            valueAnchor = null,
            panelSize = panelSize,
            safeMargin = margin,
            windowBounds = window
        )
        assertTrue(fallbackPlaced.rect.left >= window.left + margin)
        assertTrue(fallbackPlaced.rect.right <= window.right - margin)
    }

    @Test
    fun computeTransformFrame_endpointsAndOvershootAreContinuous() {
        val anchor = Rect(left = 960f, top = 120f, right = 1044f, bottom = 204f)
        val endSize = Size(width = 620f, height = 760f)
        val placement = SubmenuPlacement(
            rect = Rect(left = 424f, top = 120f, right = 1044f, bottom = 880f),
            alignTop = true
        )

        val startFrame = LiquidSubmenuMotion.computeTransformFrame(
            anchor = anchor,
            endSize = endSize,
            placement = placement,
            sizeFraction = 0f,
            positionFraction = 0f,
            startRadius = 17.dp,
            endRadius = 24.dp
        )
        assertEquals(anchor.width, startFrame.rect.width, 0.5f)
        assertEquals(anchor.height, startFrame.rect.height, 0.5f)
        assertEquals(17f, startFrame.cornerRadius.value, 0.01f)

        val endFrame = LiquidSubmenuMotion.computeTransformFrame(
            anchor = anchor,
            endSize = endSize,
            placement = placement,
            sizeFraction = 1f,
            positionFraction = 1f,
            startRadius = 17.dp,
            endRadius = 24.dp
        )
        assertEquals(placement.rect.left, endFrame.rect.left, 0.5f)
        assertEquals(placement.rect.top, endFrame.rect.top, 0.5f)
        assertEquals(placement.rect.width, endFrame.rect.width, 0.5f)
        assertEquals(placement.rect.height, endFrame.rect.height, 0.5f)
        assertEquals(24f, endFrame.cornerRadius.value, 0.01f)

        // Spring overshoot (>1f) smoothly expands slightly past target without breaking
        val overshootFrame = LiquidSubmenuMotion.computeTransformFrame(
            anchor = anchor,
            endSize = endSize,
            placement = placement,
            sizeFraction = 1.04f,
            positionFraction = 1.02f,
            startRadius = 17.dp,
            endRadius = 24.dp
        )
        assertTrue(overshootFrame.rect.width > endSize.width)
        assertTrue(overshootFrame.rect.height > endSize.height)
    }

    @Test
    fun computeArcFrame_startsWideFlatCapsuleAndSettlesToTarget() {
        val window = Rect(left = 0f, top = 100f, right = 1080f, bottom = 2200f)
        val rowRect = Rect(left = 48f, top = 500f, right = 1032f, bottom = 660f)
        val valueRect = Rect(left = 780f, top = 540f, right = 1000f, bottom = 620f)
        val endSize = Size(width = 580f, height = 460f)

        val startFrame = LiquidSubmenuMotion.computeArcFrame(
            rowAnchor = rowRect,
            valueAnchor = valueRect,
            endSize = endSize,
            windowBounds = window,
            safeMargin = 36f,
            sizeFraction = 0f,
            positionFraction = 0f,
            startRadius = 4.dp,
            endRadius = 24.dp
        )
        assertEquals(endSize.width * LiquidSubmenuMotion.ARC_START_WIDTH_FRACTION, startFrame.rect.width, 0.5f)
        assertEquals(
            startFrame.rect.width * LiquidSubmenuMotion.ARC_START_ASPECT_RATIO,
            startFrame.rect.height,
            0.5f
        )
        assertEquals(4f, startFrame.cornerRadius.value, 0.01f)

        val endFrame = LiquidSubmenuMotion.computeArcFrame(
            rowAnchor = rowRect,
            valueAnchor = valueRect,
            endSize = endSize,
            windowBounds = window,
            safeMargin = 36f,
            sizeFraction = 1f,
            positionFraction = 1f,
            startRadius = 4.dp,
            endRadius = 24.dp
        )
        assertEquals(endSize.width, endFrame.rect.width, 0.5f)
        assertEquals(endSize.height, endFrame.rect.height, 0.5f)
        assertEquals(24f, endFrame.cornerRadius.value, 0.01f)
    }

    @Test
    fun hostController_handlesMidFlightReopenAndSwitchingBetweenMenusCleanly() {
        val controller = LiquidSubmenuHostController()
        val anchorA = LiquidSubmenuAnchor()
        val anchorB = LiquidSubmenuAnchor()
        var dismissedA = 0
        var dismissedB = 0

        val reqA = SubmenuHostRequest(
            key = "menuA",
            presentation = LiquidSubmenuPresentation.Transform,
            anchor = anchorA,
            groups = listOf(LiquidSubmenuGroup(listOf(LiquidSubmenuItem("1", "A1", onClick = {})))),
            sizing = LiquidSubmenuSizing(),
            horizontalAlignment = Alignment.End,
            collapseOnSelection = true,
            onDismissRequest = { dismissedA++ },
            anchorContent = null
        )
        val reqB = SubmenuHostRequest(
            key = "menuB",
            presentation = LiquidSubmenuPresentation.DropdownArc,
            anchor = anchorB,
            groups = listOf(LiquidSubmenuGroup(listOf(LiquidSubmenuItem("2", "B1", onClick = {})))),
            sizing = LiquidSubmenuSizing(),
            horizontalAlignment = Alignment.End,
            collapseOnSelection = true,
            onDismissRequest = { dismissedB++ },
            anchorContent = null
        )

        // Open A -> dismiss -> reopen mid-flight -> stale exit callback must NOT clear active A
        controller.show(reqA)
        assertTrue(controller.isMounted)
        assertTrue(controller.isOpen)
        controller.dismiss("menuA")
        assertTrue(controller.isMounted)
        assertFalse(controller.isOpen)
        controller.show(reqA)
        controller.onExitAnimationFinished("menuA")
        assertTrue(controller.isOpen)
        assertNotNull(controller.activeRequest)

        // Switching directly to B dismisses A cleanly and restores A's anchor visibility
        anchorA.contentHidden = true
        controller.show(reqB)
        assertEquals(1, dismissedA)
        assertFalse(anchorA.contentHidden)
        assertEquals("menuB", controller.activeRequest?.key)

        // Full close lifecycle on B
        controller.dismiss("menuB")
        controller.onExitAnimationFinished("menuB")
        assertFalse(controller.isMounted)
        assertNull(controller.activeRequest)
        assertEquals(0, dismissedB)

        // Disposal release clears active state
        controller.show(reqB)
        controller.releaseKey("menuB")
        assertFalse(controller.isMounted)
        assertFalse(controller.isOpen)
    }
}

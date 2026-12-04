package com.liquidglass.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import com.liquidglass.app.feature.hitokoto.LocalIsActivePage

/**
 * Unified continuous horizontal motion track hosting the four main pages in fixed order:
 *   Schedule (0) | Homework (1) | Files (2) | Settings (3)
 *
 * - All four pages remain permanently composed and measured so switching NEVER destroys/recreates
 *   pages, preserves every page's scroll & collapsing-title state, and eliminates flicker/blanks.
 * - Uses one unified `trackPosition` so all pages move strictly together like a single wide canvas
 *   with exact 0px seams between adjacent pages and zero alpha crossfade.
 * - Only pages currently intersecting the viewport are placed in the draw pass (zero off-screen overdraw).
 */
@Composable
fun MainPageTrack(
    controller: PageMotionController,
    modifier: Modifier = Modifier,
    pageContent: @Composable (destination: AppDestination, isTarget: Boolean) -> Unit
) {
    val destinations = AppDestination.entries

    Layout(
        content = {
            destinations.forEachIndexed { index, destination ->
                key(destination) {
                    val isTarget = controller.targetIndex == index
                    CompositionLocalProvider(LocalIsActivePage provides isTarget) {
                        Box(
                            modifier = Modifier
                                .layoutId(index)
                                .fillMaxSize()
                        ) {
                            pageContent(destination, isTarget)
                        }
                    }
                }
            }
        },
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
    ) { measurables, constraints ->
        val pageWidth = constraints.maxWidth
        val pageHeight = constraints.maxHeight
        val fixedConstraints = constraints.copy(
            minWidth = pageWidth,
            maxWidth = pageWidth,
            minHeight = pageHeight,
            maxHeight = pageHeight
        )

        val placeables = arrayOfNulls<androidx.compose.ui.layout.Placeable>(destinations.size)
        for (measurable in measurables) {
            val idx = measurable.layoutId as Int
            placeables[idx] = measurable.measure(fixedConstraints)
        }

        val offsetsPx = PageMotionController.computeTrackPageOffsetsPx(
            pageWidthPx = pageWidth,
            trackPosition = controller.trackPosition,
            pageCount = destinations.size
        )

        layout(pageWidth, pageHeight) {
            for (idx in destinations.indices) {
                val x = offsetsPx[idx]
                // Place only pages overlapping the visible viewport [-pageWidth+1 .. pageWidth-1]
                if (x > -pageWidth && x < pageWidth) {
                    placeables[idx]?.placeRelative(x = x, y = 0)
                }
            }
        }
    }
}

package com.zhixu.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import com.zhixu.app.feature.hitokoto.LocalIsActivePage

/**
 * 120Hz-optimized continuous horizontal motion track hosting the four main pages in fixed order:
 *   Schedule (0) | Homework (1) | Files (2) | Settings (3)
 *
 * 120Hz (~8.33ms/frame) rendering guarantees:
 * - Zero per-frame recompositions: per-page `isTarget` is isolated via [derivedStateOf], so
 *   switching between two pages never recomposes unrelated off-screen pages.
 * - Zero per-frame measure passes: `controller.trackPosition` is NEVER read inside the measure
 *   scope; it is read exclusively inside `layout { ... }` placement + hardware `RenderNode`
 *   layer transforms (`placeRelativeWithLayer`), eliminating full-tree re-measurement during
 *   high-refresh-rate glides.
 * - Sub-pixel GPU translation (`translationX`) with exact `pageWidth` spacing prevents 1px
 *   quantization jitter at 120Hz while skipping off-screen pages completely (zero overdraw).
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
                    val isTarget by remember(controller, index) {
                        derivedStateOf { controller.targetIndex == index }
                    }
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

        // Measure all pages strictly once per constraint/content change (NEVER invalidated by trackPosition)
        val placeables = arrayOfNulls<androidx.compose.ui.layout.Placeable>(destinations.size)
        for (measurable in measurables) {
            val idx = measurable.layoutId as Int
            placeables[idx] = measurable.measure(fixedConstraints)
        }

        layout(pageWidth, pageHeight) {
            // Read animated trackPosition ONLY during placement so Measure is completely skipped at 120Hz
            val pos = controller.trackPosition
            val baseOffsetPx = -pos * pageWidth.toFloat()
            val widthF = pageWidth.toFloat()

            for (idx in destinations.indices) {
                val x = baseOffsetPx + idx * widthF
                // Place only pages overlapping the visible viewport (-pageWidth, +pageWidth)
                if (x > -widthF && x < widthF) {
                    placeables[idx]?.placeRelativeWithLayer(x = 0, y = 0) {
                        translationX = x
                        compositingStrategy = CompositingStrategy.Auto
                    }
                }
            }
        }
    }
}

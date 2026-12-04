package com.liquidglass.app.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId

/**
 * Continuous horizontal page track hosting ALL [AppPage] screens simultaneously in composition.
 *
 * Key properties:
 * - Zero page destruction/recreation on switch: every page stays mounted with preserved scroll
 *   and Compose state, eliminating flicker and sudden relayout.
 * - Pure uniform-speed linear horizontal displacement (no alpha crossfade, no scale fallback).
 * - Outgoing and incoming pages move synchronously edge-to-edge with exact 0px seam.
 * - Idle pages are kept alive in composition without being placed/drawn, avoiding overdraw and
 *   accidental pointer interception.
 */
@Composable
fun HorizontalPagerHost(
    controller: PageTransitionController,
    onBackFromSubpage: () -> Unit,
    modifier: Modifier = Modifier,
    pageContent: @Composable (page: AppPage, isActive: Boolean, enterDirection: Int) -> Unit
) {
    BackHandler(enabled = controller.currentPage == AppPage.ScheduleAuth) {
        onBackFromSubpage()
    }

    val pages = AppPage.entries

    Layout(
        content = {
            pages.forEach { page ->
                key(page) {
                    val isActive = controller.currentPage == page
                    val enterDirection = if (isActive) controller.transitionDirection else 0
                    Box(
                        modifier = Modifier
                            .layoutId(page)
                            .fillMaxSize()
                    ) {
                        pageContent(page, isActive, enterDirection)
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

        val activePage = controller.currentPage
        val outgoingPage = if (controller.isTransitioning) controller.previousPage else null

        // Measure all pages at exact viewport bounds so entering pages are already laid out
        // before frame 0 of the transition (eliminates first-frame jump/relayout).
        val placeablesByPage = measurables.associate { measurable ->
            val page = measurable.layoutId as AppPage
            page to measurable.measure(fixedConstraints)
        }

        layout(pageWidth, pageHeight) {
            if (outgoingPage != null && outgoingPage != activePage) {
                val (fromX, toX) = PageTransitionController.computePageOffsetsPx(
                    pageWidthPx = pageWidth,
                    direction = controller.transitionDirection,
                    progress = controller.progress
                )
                placeablesByPage[outgoingPage]?.placeRelative(x = fromX, y = 0)
                placeablesByPage[activePage]?.placeRelative(x = toX, y = 0)
            } else {
                placeablesByPage[activePage]?.placeRelative(x = 0, y = 0)
            }
        }
    }
}

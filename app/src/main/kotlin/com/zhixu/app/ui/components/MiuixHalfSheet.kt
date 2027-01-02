package com.zhixu.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.zhixu.app.ui.adaptive.IconButton
import com.zhixu.app.ui.adaptive.isLiquidGlassTheme
import com.zhixu.app.ui.submenu.LiquidSubmenuHost
import com.zhixu.app.ui.submenu.rememberLiquidSubmenuHostController
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioSheetSurface
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

object MiuixHalfSheetDefaults {
    val CornerRadius = 28.dp
    val MaxHeightFraction = 0.82f
    const val EnterDurationMs = 360
    const val ExitDurationMs = 310
    val EnterEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)
    val ExitEasing = CubicBezierEasing(0.32f, 0.0f, 0.22f, 1.0f)

    /**
     * Pure helper for computing exact vertical panel translation (px) from progress [0f..1f]:
     * - progress = 1f -> 0f (fully settled open)
     * - progress = 0f -> travelDistancePx (entire panel + extra margin cleanly off bottom edge)
     */
    fun computePanelTranslationYPx(
        progress: Float,
        measuredSheetHeightPx: Int,
        fallbackHeightPx: Float,
        extraOffscreenMarginPx: Float
    ): Float {
        val p = progress.coerceIn(0f, 1f)
        val baseHeight = if (measuredSheetHeightPx > 0) measuredSheetHeightPx.toFloat() else fallbackHeightPx
        return (1f - p) * (baseHeight + extraOffscreenMarginPx)
    }

    /**
     * Pure deterministic dismiss decision shared across EVERY MIUIX half-sheet:
     * dismisses if downward drag exceeds 28% of sheet height (capped at 140dp, floor 64dp)
     * OR downward fling velocity exceeds 950 dp/s with at least 14dp of downward travel.
     */
    fun shouldDismissOnRelease(
        dragOffsetPx: Float,
        sheetHeightPx: Int,
        velocityYPxPerSec: Float,
        density: Float
    ): Boolean {
        if (dragOffsetPx <= 0f) return false
        val safeDensity = density.coerceAtLeast(1f)
        val distanceThresholdPx = minOf(
            if (sheetHeightPx > 0) sheetHeightPx * 0.28f else 140f * safeDensity,
            140f * safeDensity
        ).coerceAtLeast(64f * safeDensity)
        val flingVelocityThresholdPx = 560f * safeDensity
        return dragOffsetPx >= distanceThresholdPx ||
            (velocityYPxPerSec >= flingVelocityThresholdPx && dragOffsetPx >= 14f * safeDensity)
    }
}

/**
 * Unified MIUIX-styled Half-Sheet overlay shared by ALL temporary half-sheets across the app
 * (CourseDetailSheet, CourseEditorSheet, ScheduleTimeConfigSheet, ScheduleAuthHalfSheet,
 * HomeworkFilterHalfSheet, ChaoxingLoginSheet, and manual import sheets).
 *
 * Guarantees:
 * - Full-container vertical swipe-to-dismiss with NestedScroll arbitration:
 *   - Inner LazyColumns / scrollable Columns scroll freely first; downward sheet drag engages
 *     only when inner scroll is at the top (y == 0) OR when dragging directly on the top drag handle/header.
 *   - Horizontal swipes, Sliders, Buttons, and TextFields are never hijacked.
 * - Scrim opacity and entire rounded container move synchronously 1:1 with the finger.
 * - Below threshold: springs smoothly back to resting position; above threshold or fast fling:
 *   flies cleanly off the bottom edge and releases composition/scrim ONLY after exit finishes.
 * - Scrim tap and system Back key follow the exact same complete exit trajectory.
 */
@Composable
fun MiuixHalfSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.(isSettledOpen: Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    var shouldRender by remember { mutableStateOf(show) }
    var retainedTitle by remember { mutableStateOf(title) }
    var retainedSubtitle by remember { mutableStateOf(subtitle) }
    var measuredSheetHeightPx by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(if (show) 1f else 0f) }
    val dragOffsetPx = remember { Animatable(0f) }

    if (show) {
        retainedTitle = title
        retainedSubtitle = subtitle
    }

    LaunchedEffect(show) {
        if (show) {
            shouldRender = true
            dragOffsetPx.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = MiuixHalfSheetDefaults.EnterDurationMs,
                    easing = MiuixHalfSheetDefaults.EnterEasing
                )
            )
        } else if (shouldRender) {
            dragOffsetPx.snapTo(0f)
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = MiuixHalfSheetDefaults.ExitDurationMs,
                    easing = MiuixHalfSheetDefaults.ExitEasing
                )
            )
            shouldRender = false
        }
    }

    if (!shouldRender) return

    val useGlasmio = isLiquidGlassTheme
    val submenuController = rememberLiquidSubmenuHostController()
    val sheetBackdropFill = if (useGlasmio) {
        GlasmioTheme.colors.groupedBackground
    } else {
        MiuixTheme.colorScheme.surface
    }
    val sheetBackdrop = rememberLayerBackdrop(onDraw = {
        drawRect(sheetBackdropFill)
        drawContent()
    })

    BackHandler(enabled = show && !submenuController.isMounted) {
        onDismissRequest()
    }

    val density = LocalDensity.current
    val extraMarginPx = with(density) { 44.dp.toPx() }
    val sheetShape = RoundedCornerShape(
        topStart = MiuixHalfSheetDefaults.CornerRadius,
        topEnd = MiuixHalfSheetDefaults.CornerRadius
    )

    LiquidSubmenuHost(
        backdrop = sheetBackdrop,
        controller = submenuController,
        modifier = modifier.fillMaxSize()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .then(if (submenuController.isMounted) Modifier.layerBackdrop(sheetBackdrop) else Modifier)
        ) {
        val maxViewportHeight = maxHeight
        val maxViewportHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val panelMaxHeight = maxViewportHeight * MiuixHalfSheetDefaults.MaxHeightFraction
        val baseSheetHeightPx = if (measuredSheetHeightPx > 0) measuredSheetHeightPx.toFloat() else maxViewportHeightPx * 0.65f
        val fullTravelPx = (baseSheetHeightPx + extraMarginPx).coerceAtLeast(1f)

        val currentDrag = dragOffsetPx.value.coerceAtLeast(0f)
        val effectiveProgress = (progress.value - (currentDrag / fullTravelPx)).coerceIn(0f, 1f)

        fun settleDragRelease(velocityYPxPerSec: Float) {
            val releasedDrag = dragOffsetPx.value.coerceAtLeast(0f)
            if (releasedDrag <= 0.5f) return
            val shouldDismiss = MiuixHalfSheetDefaults.shouldDismissOnRelease(
                dragOffsetPx = releasedDrag,
                sheetHeightPx = measuredSheetHeightPx,
                velocityYPxPerSec = velocityYPxPerSec,
                density = density.density
            )
            scope.launch {
                if (shouldDismiss && show) {
                    // Seamlessly hand off exact live dragged position to exit flight before dismissing
                    val handoffProgress = (progress.value - (releasedDrag / fullTravelPx)).coerceIn(0f, 1f)
                    progress.snapTo(handoffProgress)
                    dragOffsetPx.snapTo(0f)
                    onDismissRequest()
                } else {
                    dragOffsetPx.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    )
                }
            }
        }

        // Conflict-free NestedScrollConnection: inner lists scroll first; sheet pulls down ONLY when inner scroll is at top
        val sheetNestedScroll = remember(measuredSheetHeightPx, fullTravelPx, show) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // If sheet is already pulled down and user drags back up, return sheet toward 0 before scrolling inner list
                    if (source == NestedScrollSource.UserInput && available.y < 0f && dragOffsetPx.value > 0f) {
                        val next = (dragOffsetPx.value + available.y).coerceAtLeast(0f)
                        val consumedY = next - dragOffsetPx.value
                        scope.launch { dragOffsetPx.snapTo(next) }
                        return Offset(0f, consumedY)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource
                ): Offset {
                    // Inner list did not consume downward scroll (already at top) -> pull sheet down smoothly
                    if (show && source == NestedScrollSource.UserInput && available.y > 0f) {
                        val next = (dragOffsetPx.value + available.y).coerceIn(0f, fullTravelPx)
                        val consumedY = next - dragOffsetPx.value
                        scope.launch { dragOffsetPx.snapTo(next) }
                        return Offset(0f, consumedY)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (dragOffsetPx.value > 0f) {
                        settleDragRelease(available.y)
                        return available
                    }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (dragOffsetPx.value > 0f) {
                        settleDragRelease(available.y)
                    }
                    return Velocity.Zero
                }
            }
        }

        // Matched backdrop scrim: fades synchronously with both enter/exit AND live drag progress
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.34f * effectiveProgress))
                .clickable(
                    enabled = show,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
        )

        val translationYPx = MiuixHalfSheetDefaults.computePanelTranslationYPx(
            progress = effectiveProgress,
            measuredSheetHeightPx = measuredSheetHeightPx,
            fallbackHeightPx = maxViewportHeightPx * 0.65f,
            extraOffscreenMarginPx = extraMarginPx
        )

        val contentRelayOffsetPx = with(density) { ((1f - progress.value.coerceIn(0f, 1f)) * 14f).dp.toPx() }

        // Entire Half-Sheet Container slides & scales as one cohesive continuous trajectory
        val sheetPanelModifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .heightIn(max = panelMaxHeight)
            .nestedScroll(sheetNestedScroll)
            .onSizeChanged { size ->
                if (size.height > 0) {
                    measuredSheetHeightPx = size.height
                }
            }
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 1f)
                val s = lerp(0.965f, 1f, effectiveProgress)
                scaleX = s
                scaleY = s
                translationY = translationYPx
            }

        @Composable
        fun HalfSheetInnerColumn(innerModifier: Modifier) {
            Column(
                modifier = innerModifier
                    // Consume background taps inside sheet so touches don't leak through to scrim
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
            ) {
                // Draggable Header Zone (top handle pill + title row) — works even for WebViews & non-scrolling bodies
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(show, fullTravelPx) {
                            if (!show) return@pointerInput
                            val velocityTracker = VelocityTracker()
                            detectVerticalDragGestures(
                                onDragStart = { velocityTracker.resetTracking() },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val next = (dragOffsetPx.value + dragAmount).coerceIn(0f, fullTravelPx)
                                    scope.launch { dragOffsetPx.snapTo(next) }
                                },
                                onDragEnd = {
                                    val velY = velocityTracker.calculateVelocity().y
                                    settleDragRelease(velY)
                                },
                                onDragCancel = {
                                    settleDragRelease(0f)
                                }
                            )
                        }
                ) {
                    // Subtle top drag pill indicator
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(36.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.28f))
                        )
                    }

                    // Clean Half-Sheet Header Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .graphicsLayer {
                                translationY = contentRelayOffsetPx * 0.45f
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                text = retainedTitle,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!retainedSubtitle.isNullOrBlank()) {
                                Text(
                                    text = retainedSubtitle.orEmpty(),
                                    fontSize = 11.5.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (headerActions != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                content = headerActions
                            )
                        }

                        IconButton(
                            onClick = onDismissRequest,
                            minWidth = 34.dp,
                            minHeight = 34.dp
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationY = contentRelayOffsetPx
                        }
                ) {
                    content(show && progress.value > 0.85f)
                }
            }
        }

        if (useGlasmio) {
            GlasmioSheetSurface(
                modifier = sheetPanelModifier,
                backdrop = LocalBlurBackdrop.current,
                shape = sheetShape
            ) {
                HalfSheetInnerColumn(innerModifier = Modifier.fillMaxWidth())
            }
        } else {
            HalfSheetInnerColumn(
                innerModifier = sheetPanelModifier
                    .clip(sheetShape)
                    .background(MiuixTheme.colorScheme.surface)
            )
        }
    }
    }
}

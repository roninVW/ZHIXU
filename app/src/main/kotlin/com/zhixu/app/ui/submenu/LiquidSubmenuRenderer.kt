package com.zhixu.app.ui.submenu

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastRoundToInt
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BoxScope.LiquidSubmenuOverlay(
    request: SubmenuHostRequest,
    show: Boolean,
    backdrop: Backdrop?,
    onExitFinished: () -> Unit
) {
    val currentOnExitFinished by rememberUpdatedState(onExitFinished)
    BackHandler(enabled = show) {
        request.onDismissRequest()
    }

    key(request.key) {
        when (request.presentation) {
            LiquidSubmenuPresentation.Transform -> TransformSubmenuOverlay(
                request = request,
                show = show,
                backdrop = backdrop,
                onExitFinished = { currentOnExitFinished() }
            )
            LiquidSubmenuPresentation.DropdownArc -> DropdownArcSubmenuOverlay(
                request = request,
                show = show,
                backdrop = backdrop,
                onExitFinished = { currentOnExitFinished() }
            )
        }
    }
}

@Composable
private fun BoxScope.TransformSubmenuOverlay(
    request: SubmenuHostRequest,
    show: Boolean,
    backdrop: Backdrop?,
    onExitFinished: () -> Unit
) {
    val visibility = remember { MutableTransitionState(false) }
    LaunchedEffect(show) {
        visibility.targetState = show
    }
    val transition = rememberTransition(visibility, label = "liquidSubmenuTransform")
    val boundsProgress = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.transformBounds(targetState) },
        label = "submenuTransformBounds"
    ) { if (it) 1f else 0f }
    val centerProgress = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.transformCenter(targetState) },
        label = "submenuTransformCenter"
    ) { if (it) 1f else 0f }
    val iconFade = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.transformIconFade(targetState) },
        label = "submenuTransformIconFade"
    ) { if (it) 1f else 0f }
    val contentFade = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.transformContentFade(targetState) },
        label = "submenuTransformContentFade"
    ) { if (it) 1f else 0f }

    val active by remember(show, boundsProgress, centerProgress) {
        derivedStateOf {
            show ||
                boundsProgress.value > LiquidSubmenuMotion.SETTLE_THRESHOLD ||
                centerProgress.value > LiquidSubmenuMotion.SETTLE_THRESHOLD
        }
    }

    val currentShow by rememberUpdatedState(show)
    val currentOnExitFinished by rememberUpdatedState(onExitFinished)
    val travel = remember { TransformTravelCache() }
    val closeVelocity = remember { CloseVelocityCache() }
    var hasOpened = remember { mutableStateOf(false) }

    LaunchedEffect(show, active) {
        if (show) {
            hasOpened.value = true
        } else if (hasOpened.value && !active) {
            hasOpened.value = false
            currentOnExitFinished()
        }
    }

    LaunchedEffect(active, show) {
        if (!show && active) {
            var prevB = boundsProgress.value
            var prevC = centerProgress.value
            var prevNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = (now - prevNanos) / 1_000_000_000f
                val currB = boundsProgress.value
                val currC = centerProgress.value
                if (dt > 0f) {
                    closeVelocity.boundsVelocity = (currB - prevB) / dt
                    closeVelocity.centerVelocity = (currC - prevC) / dt
                }
                prevB = currB
                prevC = currC
                prevNanos = now
            }
        } else {
            closeVelocity.boundsVelocity = 0f
            closeVelocity.centerVelocity = 0f
        }
    }

    val anchor = request.anchor
    DisposableEffect(active, anchor) {
        anchor.contentHidden = active
        if (active) anchor.cancelCloseRebound()
        onDispose {
            anchor.contentHidden = false
            if (!currentShow) {
                val rect = anchor.containerBounds
                val sxFactor = if (rect.width > 0f && travel.endWidth > rect.width) {
                    (travel.endWidth / rect.width) - 1f
                } else {
                    0f
                }
                val syFactor = if (rect.height > 0f && travel.endHeight > rect.height) {
                    (travel.endHeight / rect.height) - 1f
                } else {
                    0f
                }
                val ox = if (rect.width > 0f) travel.endCenterX - rect.center.x else 0f
                val oy = if (rect.height > 0f) travel.endCenterY - rect.center.y else 0f
                anchor.startCloseRebound(
                    boundsValue = boundsProgress.value,
                    boundsVelocity = closeVelocity.boundsVelocity,
                    centerValue = centerProgress.value,
                    centerVelocity = closeVelocity.centerVelocity,
                    scaleXFactor = sxFactor,
                    scaleYFactor = syFactor,
                    offsetX = ox,
                    offsetY = oy
                )
            }
        }
    }

    if (!active) return

    val layoutDirection = LocalLayoutDirection.current
    val hostOrigin = remember { mutableStateOf(Offset.Zero) }
    val supportsRenderBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    GlassSubmenuSurface(
        onDismissRequest = request.onDismissRequest,
        backdrop = backdrop,
        sizing = request.sizing,
        interactive = show,
        panelLayer = {
            val p = boundsProgress.value.coerceIn(0f, 1f)
            val iconF = iconFade.value.coerceIn(0f, 1f)
            alpha = maxOf(iconF, p)
        },
        frame = { endSize, windowBounds ->
            val rect = anchor.containerBounds
            val placement = LiquidSubmenuMotion.placeSubmenu(
                anchor = rect,
                panelSize = endSize,
                safeMargin = request.sizing.safeMargin.toPx(),
                windowBounds = windowBounds,
                direction = layoutDirection,
                horizontalAlignment = request.horizontalAlignment
            )
            travel.endCenterX = placement.rect.center.x
            travel.endCenterY = placement.rect.center.y
            travel.endWidth = endSize.width
            travel.endHeight = endSize.height
            LiquidSubmenuMotion.computeTransformFrame(
                anchor = rect,
                endSize = endSize,
                placement = placement,
                sizeFraction = boundsProgress.value,
                positionFraction = centerProgress.value,
                startRadius = anchor.cornerRadius,
                endRadius = request.sizing.cornerRadius
            )
        },
        contentLayer = { endSize, _ ->
            val rect = anchor.containerBounds
            val startW = rect.width.coerceAtLeast(1f)
            val width = startW + (endSize.width - startW) * boundsProgress.value
            val scale = if (endSize.width > 0f) (width / endSize.width).coerceAtLeast(0.01f) else 1f
            scaleX = scale
            scaleY = scale
            val f = contentFade.value.coerceIn(0f, 1f)
            alpha = f
            if (supportsRenderBlur) {
                val blurPx = LiquidSubmenuMotion.TRANSFORM_BLUR_PX * (1f - f)
                renderEffect = if (blurPx > 0.5f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
            }
        }
    ) {
        SubmenuEntriesContent(
            groups = request.groups,
            collapseOnSelection = request.collapseOnSelection,
            onDismissRequest = request.onDismissRequest
        )
    }

    // Floating trigger icon copy that crossfades & blurs smoothly into the expanding glass menu
    val anchorContent = request.anchorContent
    val shouldDrawAnchorCopy by remember(iconFade, anchorContent) {
        derivedStateOf { anchorContent != null && iconFade.value < 0.999f }
    }
    if (shouldDrawAnchorCopy && anchorContent != null) {
        Box(
            modifier = Modifier
                .onGloballyPositioned { hostOrigin.value = it.positionInWindow() }
                .layout { measurable, constraints ->
                    val rect = anchor.contentBounds.takeUnless { it.isEmpty } ?: anchor.containerBounds
                    val w = rect.width.fastRoundToInt().coerceAtLeast(0)
                    val h = rect.height.fastRoundToInt().coerceAtLeast(0)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(
                            (rect.left - hostOrigin.value.x).fastRoundToInt(),
                            (rect.top - hostOrigin.value.y).fastRoundToInt()
                        )
                    }
                }
                .graphicsLayer {
                    val rect = anchor.containerBounds
                    val startW = rect.width.coerceAtLeast(1f)
                    translationX = (travel.endCenterX - rect.center.x) * centerProgress.value
                    translationY = (travel.endCenterY - rect.center.y) * centerProgress.value
                    val width = startW + (travel.endWidth - startW) * boundsProgress.value
                    val growth = (width / startW).coerceAtLeast(0.5f)
                    scaleX = growth
                    scaleY = growth
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    val f = iconFade.value.coerceIn(0f, 1f)
                    alpha = 1f - f
                    if (supportsRenderBlur) {
                        val blurPx = LiquidSubmenuMotion.TRANSFORM_BLUR_PX * f
                        renderEffect = if (blurPx > 0.5f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            anchorContent()
        }
    }
}

@Composable
private fun BoxScope.DropdownArcSubmenuOverlay(
    request: SubmenuHostRequest,
    show: Boolean,
    backdrop: Backdrop?,
    onExitFinished: () -> Unit
) {
    val visibility = remember { MutableTransitionState(false) }
    LaunchedEffect(show) {
        visibility.targetState = show
    }
    val transition = rememberTransition(visibility, label = "liquidSubmenuArc")
    val sizeProgress = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.arcBounds(targetState) },
        label = "submenuArcSize"
    ) { if (it) 1f else 0f }
    val posProgress = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.arcPosition(targetState) },
        label = "submenuArcPosition"
    ) { if (it) 1f else 0f }
    val fadeProgress = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.arcFade(targetState) },
        label = "submenuArcFade"
    ) { if (it) 1f else 0f }
    val sharpness = transition.animateFloat(
        transitionSpec = { LiquidSubmenuMotion.arcSharpness(targetState) },
        label = "submenuArcSharpness"
    ) { if (it) 1f else 0f }

    val active by remember(show, sizeProgress) {
        derivedStateOf { show || sizeProgress.value > 0.0005f }
    }
    val currentOnExitFinished by rememberUpdatedState(onExitFinished)
    val hasOpened = remember { mutableStateOf(false) }
    LaunchedEffect(show, active) {
        if (show) {
            hasOpened.value = true
        } else if (hasOpened.value && !active) {
            hasOpened.value = false
            currentOnExitFinished()
        }
    }

    val anchor = request.anchor
    DisposableEffect(anchor, active) {
        anchor.contentHidden = active
        onDispose { anchor.contentHidden = false }
    }
    if (!active) return

    val layoutDirection = LocalLayoutDirection.current
    val supportsRenderBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val startCorner = LiquidSubmenuMotion.ARC_START_CORNER_DP.dp

    GlassSubmenuSurface(
        onDismissRequest = request.onDismissRequest,
        backdrop = backdrop,
        sizing = request.sizing,
        interactive = show,
        panelLayer = {
            val sz = sizeProgress.value
            alpha = if (show && sz <= LiquidSubmenuMotion.ARC_VISIBLE_THRESHOLD) {
                0f
            } else {
                fadeProgress.value.coerceIn(0f, 1f)
            }
            if (supportsRenderBlur) {
                val blurPx = (1f - sharpness.value.coerceIn(0f, 1f)) *
                    LiquidSubmenuMotion.ARC_EXIT_BLUR_DP * density
                renderEffect = if (blurPx > 0.5f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
            }
        },
        frame = { endSize, windowBounds ->
            LiquidSubmenuMotion.computeArcFrame(
                rowAnchor = anchor.containerBounds,
                valueAnchor = anchor.valueBounds,
                endSize = endSize,
                windowBounds = windowBounds,
                safeMargin = request.sizing.safeMargin.toPx(),
                sizeFraction = sizeProgress.value,
                positionFraction = posProgress.value,
                startRadius = startCorner,
                endRadius = request.sizing.cornerRadius,
                direction = layoutDirection
            )
        },
        contentLayer = { _, _ ->
            val fraction = LiquidSubmenuMotion.ARC_START_WIDTH_FRACTION +
                (1f - LiquidSubmenuMotion.ARC_START_WIDTH_FRACTION) * sizeProgress.value.coerceAtLeast(0f)
            val scale = fraction.coerceAtLeast(0.01f)
            scaleX = scale
            scaleY = scale
        }
    ) {
        SubmenuEntriesContent(
            groups = request.groups,
            collapseOnSelection = request.collapseOnSelection,
            onDismissRequest = request.onDismissRequest
        )
    }
}

/**
 * Shared floating glass panel container:
 * - Full-screen outside-tap dismiss interceptor (consumes pointer down/up cleanly)
 * - Safe-area awareness (system bars, display cutout, IME)
 * - Cached intrinsic measurement across animation frames (zero redundant measurement churn)
 * - Live Backdrop frosted glass with subtle perimeter refraction + specular rim highlight (API 33+)
 * - Clean Blur-only glass (API 31-32) and elevated frosted fallback surface (API 24-30)
 */
@Composable
private fun BoxScope.GlassSubmenuSurface(
    onDismissRequest: () -> Unit,
    backdrop: Backdrop?,
    sizing: LiquidSubmenuSizing,
    interactive: Boolean,
    panelLayer: GraphicsLayerScope.() -> Unit,
    frame: Density.(endSize: Size, windowBounds: Rect) -> SubmenuFrame,
    contentLayer: GraphicsLayerScope.(endSize: Size, rect: Rect) -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val systemBars = WindowInsets.systemBars
    val displayCutout = WindowInsets.displayCutout
    val ime = WindowInsets.ime
    val safeInsets = remember(systemBars, displayCutout, ime) {
        systemBars.union(displayCutout).union(ime)
    }
    val windowInfo = LocalWindowInfo.current
    val hostOrigin = remember { mutableStateOf(Offset.Zero) }

    // Outside tap dismiss layer
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val released = change.changedToUp()
                        change.consume()
                        if (!change.pressed) {
                            if (released) currentOnDismiss()
                            break
                        }
                    }
                }
            }
    )

    val measured = remember { MeasuredSubmenuPanel() }
    val intrinsics = remember { SubmenuIntrinsicCache() }
    val contentToken = remember(content) { Any() }
    val animatedCorner = remember(measured) { MeasuredSubmenuCorner(measured) }
    val panelClipShape: Shape = remember(animatedCorner) { RoundedCornerShape(animatedCorner) }
    val scrollState = rememberScrollState()

    val frostedTint = LiquidSubmenuDefaults.frostedSurfaceColor()
    val fallbackColor = LiquidSubmenuDefaults.fallbackSurfaceColor()
    val borderColor = LiquidSubmenuDefaults.borderColor()
    val shadowColor = LiquidSubmenuDefaults.shadowColor()
    val supportsBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val clipMeasurePolicy = remember(measured, contentLayer) {
        object : MeasurePolicy {
            override fun MeasureScope.measure(
                measurables: List<Measurable>,
                constraints: Constraints
            ): MeasureResult {
                val targetW = measured.targetWidthPx.coerceAtLeast(1)
                val targetH = measured.targetHeightPx.coerceAtLeast(1)
                val child = measurables[0].measure(
                    Constraints(
                        minWidth = targetW,
                        maxWidth = targetW,
                        minHeight = 0,
                        maxHeight = targetH
                    )
                )
                measured.endSize = Size(child.width.toFloat(), child.height.toFloat())
                return layout(constraints.maxWidth, constraints.maxHeight) {
                    child.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        contentLayer(measured.endSize, measured.rect)
                        translationX = measured.subpixelOffsetX
                        translationY = measured.subpixelOffsetY
                    }
                }
            }

            override fun IntrinsicMeasureScope.minIntrinsicWidth(
                measurables: List<IntrinsicMeasurable>,
                height: Int
            ): Int = measurables[0].minIntrinsicWidth(height)

            override fun IntrinsicMeasureScope.maxIntrinsicWidth(
                measurables: List<IntrinsicMeasurable>,
                height: Int
            ): Int = measurables[0].maxIntrinsicWidth(height)

            override fun IntrinsicMeasureScope.minIntrinsicHeight(
                measurables: List<IntrinsicMeasurable>,
                width: Int
            ): Int = measurables[0].minIntrinsicHeight(width)

            override fun IntrinsicMeasureScope.maxIntrinsicHeight(
                measurables: List<IntrinsicMeasurable>,
                width: Int
            ): Int = measurables[0].maxIntrinsicHeight(width)
        }
    }

    Layout(
        modifier = Modifier
            .onGloballyPositioned { hostOrigin.value = it.positionInWindow() }
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(
                        (measured.rect.left - hostOrigin.value.x).fastRoundToInt(),
                        (measured.rect.top - hostOrigin.value.y).fastRoundToInt()
                    )
                }
            }
            .graphicsLayer {
                panelLayer()
            }
            .then(
                if (interactive) {
                    Modifier
                } else {
                    Modifier
                        .clearAndSetSemantics {}
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        }
                }
            ),
        content = {
            // Child 0: Theme-colored frosted translucent surface (no liquid-glass lens/refraction)
            Box(
                modifier = Modifier
                    .then(
                        if (backdrop != null && supportsBlur) {
                            Modifier
                                .drawBackdrop(
                                    backdrop = backdrop,
                                    shape = { RoundedRectangle(measured.cornerRadius) },
                                    effects = {
                                        val blurPx = LiquidSubmenuDefaults.FrostedBlurRadius.toPx()
                                        if (blurPx > 0.5f) {
                                            blur(blurPx)
                                        }
                                    },
                                    highlight = null,
                                    shadow = {
                                        Shadow(
                                            radius = 16.dp,
                                            color = shadowColor
                                        )
                                    },
                                    innerShadow = null,
                                    onDrawSurface = {
                                        drawRect(frostedTint)
                                    }
                                )
                                .border(0.6.dp, borderColor, panelClipShape)
                        } else {
                            Modifier
                                .shadow(
                                    elevation = 12.dp,
                                    shape = panelClipShape,
                                    ambientColor = shadowColor,
                                    spotColor = shadowColor
                                )
                                .clip(panelClipShape)
                                .background(fallbackColor)
                                .border(0.6.dp, borderColor, panelClipShape)
                        }
                    )
            )

            // Child 1: Crisp unblurred menu rows clipped strictly to the live animated silhouette
            // (measured at settled target size inside an unclipped glass shadow parent)
            Layout(
                modifier = Modifier.clip(panelClipShape),
                measurePolicy = clipMeasurePolicy,
                content = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(scrollState)
                            .padding(LiquidSubmenuDefaults.ContentPadding),
                        content = content
                    )
                }
            )
        }
    ) { measurables, constraints ->
        val containerSize = windowInfo.containerSize
        val windowW = containerSize.width.coerceAtLeast(0)
        val windowH = containerSize.height.coerceAtLeast(0)
        val safeLeft = safeInsets.getLeft(this, layoutDirection).coerceIn(0, windowW)
        val safeTop = safeInsets.getTop(this).coerceIn(0, windowH)
        val safeRight = (windowW - safeInsets.getRight(this, layoutDirection)).coerceIn(safeLeft, windowW)
        val safeBottom = (windowH - safeInsets.getBottom(this)).coerceIn(safeTop, windowH)
        val origin = hostOrigin.value
        val boundLeft = maxOf(safeLeft.toFloat(), origin.x)
        val boundTop = maxOf(safeTop.toFloat(), origin.y)
        val placementBounds = Rect(
            left = boundLeft,
            top = boundTop,
            right = minOf(safeRight.toFloat(), origin.x + constraints.maxWidth).coerceAtLeast(boundLeft),
            bottom = minOf(safeBottom.toFloat(), origin.y + constraints.maxHeight).coerceAtLeast(boundTop)
        )

        val marginPx = sizing.safeMargin.toPx() * 2f
        val availW = (placementBounds.width - marginPx).toInt().coerceAtLeast(1)
        val availH = (placementBounds.height - marginPx).toInt().coerceAtLeast(1)
        val maxW = sizing.maxWidth.roundToPx().coerceAtMost(availW).coerceAtLeast(1)
        val minW = sizing.minWidth.roundToPx().coerceAtMost(maxW).coerceAtLeast(1)
        val maxH = sizing.maxHeight.roundToPx().coerceAtMost(availH).coerceAtLeast(1)

        val panelTargetW = intrinsics.width(contentToken, maxW, maxH, measurables.size) {
            measurables[1].maxIntrinsicWidth(maxH)
        }.coerceIn(minW, maxW)
        val panelTargetH = intrinsics.height(contentToken, panelTargetW, maxH, measurables.size) {
            measurables[1].minIntrinsicHeight(panelTargetW)
        }.coerceAtMost(maxH)

        measured.targetWidthPx = panelTargetW
        measured.targetHeightPx = panelTargetH
        val targetSize = Size(panelTargetW.toFloat(), panelTargetH.toFloat())
        measured.endSize = targetSize

        val currentFrame = frame(targetSize, placementBounds)
        measured.rect = currentFrame.rect
        measured.cornerRadius = currentFrame.cornerRadius

        val liveW = currentFrame.rect.width.fastRoundToInt().coerceAtLeast(1)
        val liveH = currentFrame.rect.height.fastRoundToInt().coerceAtLeast(1)
        val localLeft = currentFrame.rect.left - origin.x
        val localTop = currentFrame.rect.top - origin.y
        measured.subpixelOffsetX = localLeft - localLeft.fastRoundToInt()
        measured.subpixelOffsetY = localTop - localTop.fastRoundToInt()

        val background = measurables[0].measure(Constraints.fixed(liveW, liveH))
        val foregroundClipped = measurables[1].measure(Constraints.fixed(liveW, liveH))
        layout(liveW, liveH) {
            background.place(0, 0)
            foregroundClipped.place(0, 0)
        }
    }
}

@Composable
private fun SubmenuEntriesContent(
    groups: List<LiquidSubmenuGroup>,
    collapseOnSelection: Boolean,
    onDismissRequest: () -> Unit
) {
    val nonEmpty = remember(groups) { groups.filter { it.items.isNotEmpty() } }
    val showCheckSlot = remember(nonEmpty) {
        nonEmpty.any { group -> group.items.any { it.selected } }
    }
    val haptic = LocalHapticFeedback.current
    val currentDismiss by rememberUpdatedState(onDismissRequest)

    nonEmpty.forEachIndexed { groupIdx, group ->
        group.items.forEachIndexed { itemIdx, item ->
            key(groupIdx, item.id, itemIdx) {
                LiquidSubmenuItemRow(
                    item = item,
                    enabled = group.enabled && item.enabled,
                    reserveCheckSlot = showCheckSlot,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        item.onClick()
                        if (collapseOnSelection) {
                            currentDismiss()
                        }
                    }
                )
            }
        }
        if (groupIdx < nonEmpty.lastIndex) {
            HorizontalDivider(
                modifier = Modifier.padding(
                    horizontal = LiquidSubmenuDefaults.DividerHorizontalPadding,
                    vertical = LiquidSubmenuDefaults.DividerVerticalPadding
                ),
                thickness = LiquidSubmenuDefaults.DividerThickness,
                color = LiquidSubmenuDefaults.dividerColor()
            )
        }
    }
}

@Composable
private fun LiquidSubmenuItemRow(
    item: LiquidSubmenuItem,
    enabled: Boolean,
    reserveCheckSlot: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressedTint = LiquidSubmenuDefaults.itemPressedColor()
    val pressBg by animateColorAsState(
        targetValue = if (isPressed && enabled) pressedTint else Color.Transparent,
        animationSpec = LiquidSubmenuMotion.itemPressColor(isPressed),
        label = "submenuItemPressBg"
    )

    val baseContentColor = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceContainer.copy(alpha = 0.40f)
        item.isDestructive -> MiuixTheme.colorScheme.error
        item.selected -> MiuixTheme.colorScheme.primary
        else -> MiuixTheme.colorScheme.onSurfaceContainer
    }
    val summaryColor = MiuixTheme.colorScheme.onSurfaceContainerVariant.copy(
        alpha = if (enabled) 1f else 0.40f
    )
    val pressShape = remember { RoundedCornerShape(LiquidSubmenuDefaults.ItemPressCornerRadius) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LiquidSubmenuDefaults.ItemMinHeight)
            .padding(horizontal = LiquidSubmenuDefaults.ItemPressInset)
            .clip(pressShape)
            .background(pressBg)
            .selectable(
                selected = item.selected,
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(
                horizontal = LiquidSubmenuDefaults.ItemPaddingHorizontal - LiquidSubmenuDefaults.ItemPressInset,
                vertical = LiquidSubmenuDefaults.ItemPaddingVertical
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.icon != null) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = baseContentColor,
                modifier = Modifier.size(LiquidSubmenuDefaults.ItemIconSize)
            )
            Spacer(Modifier.width(LiquidSubmenuDefaults.ItemIconGap))
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.text,
                fontSize = MiuixTheme.textStyles.body1.fontSize,
                fontWeight = if (item.selected) FontWeight.SemiBold else FontWeight.Medium,
                color = baseContentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.summary.isNullOrBlank()) {
                Text(
                    text = item.summary,
                    style = MiuixTheme.textStyles.body2,
                    color = summaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (reserveCheckSlot) {
            Spacer(Modifier.width(LiquidSubmenuDefaults.ItemIconGap))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = if (item.selected) MiuixTheme.colorScheme.primary else Color.Transparent,
                modifier = Modifier.size(LiquidSubmenuDefaults.ItemCheckSize)
            )
        }
    }
}

private class TransformTravelCache {
    var endCenterX: Float = 0f
    var endCenterY: Float = 0f
    var endWidth: Float = 0f
    var endHeight: Float = 0f
}

private class CloseVelocityCache {
    var boundsVelocity: Float = 0f
    var centerVelocity: Float = 0f
}

private class MeasuredSubmenuPanel {
    var targetWidthPx: Int = 1
    var targetHeightPx: Int = 1
    var subpixelOffsetX: Float = 0f
    var subpixelOffsetY: Float = 0f
    var endSize: Size = Size.Zero
    var rect: Rect = Rect.Zero
    var cornerRadius: Dp = LiquidSubmenuDefaults.CornerRadius
}

private class MeasuredSubmenuCorner(
    private val measured: MeasuredSubmenuPanel
) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float =
        with(density) { measured.cornerRadius.toPx() }
}

private class SubmenuIntrinsicCache {
    private var token: Any? = null
    private var maxW: Int = -1
    private var maxH: Int = -1
    private var childCount: Int = -1
    private var cachedWidth: Int = 0
    private var cachedHeightForWidth: Int = -1
    private var cachedHeight: Int = 0

    fun width(token: Any?, maxW: Int, maxH: Int, childCount: Int, compute: () -> Int): Int {
        if (this.token === token && this.maxW == maxW && this.maxH == maxH && this.childCount == childCount) {
            return cachedWidth
        }
        this.token = token
        this.maxW = maxW
        this.maxH = maxH
        this.childCount = childCount
        cachedWidth = compute()
        cachedHeightForWidth = -1
        return cachedWidth
    }

    fun height(token: Any?, width: Int, maxH: Int, childCount: Int, compute: () -> Int): Int {
        if (this.token === token && cachedHeightForWidth == width && this.maxH == maxH && this.childCount == childCount) {
            return cachedHeight
        }
        cachedHeightForWidth = width
        cachedHeight = compute()
        return cachedHeight
    }
}

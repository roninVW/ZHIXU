package com.zhixu.app.ui.submenu

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Tracks trigger geometry, visibility handoff, and close-rebound momentum for a [LiquidSubmenu].
 */
@Stable
class LiquidSubmenuAnchor {
    internal var cornerRadius: Dp = 18.dp
    internal var contentHidden: Boolean by mutableStateOf(false)
    internal var valueAlphaState: State<Float>? by mutableStateOf(null)
    internal var coroutineScope: CoroutineScope? = null

    private var containerCoordinates: LayoutCoordinates? = null
    private var cachedContainerBounds: Rect? = null
    private var containerTick by mutableIntStateOf(0)

    internal val containerBounds: Rect
        get() {
            if (contentHidden) {
                @Suppress("UNUSED_EXPRESSION")
                containerTick
            }
            cachedContainerBounds?.let { return it }
            val coords = containerCoordinates?.takeIf { it.isAttached } ?: return Rect.Zero
            return coords.boundsInWindow().also { cachedContainerBounds = it }
        }

    private var contentCoordinates: LayoutCoordinates? = null
    private var cachedContentBounds: Rect? = null
    private var contentTick by mutableIntStateOf(0)

    internal val contentBounds: Rect
        get() {
            if (contentHidden) {
                @Suppress("UNUSED_EXPRESSION")
                contentTick
            }
            cachedContentBounds?.let { return it }
            val coords = contentCoordinates?.takeIf { it.isAttached } ?: return Rect.Zero
            return coords.boundsInWindow().also { cachedContentBounds = it }
        }

    private var valueCoordinates: LayoutCoordinates? = null
    private var cachedValueBounds: Rect? = null
    private var valueTick by mutableIntStateOf(0)

    internal var valueBounds: Rect?
        get() {
            @Suppress("UNUSED_EXPRESSION")
            valueTick
            cachedValueBounds?.let { return it }
            val coords = valueCoordinates?.takeIf { it.isAttached } ?: return null
            return coords.boundsInWindow().also { cachedValueBounds = it }
        }
        set(value) {
            valueCoordinates = null
            cachedValueBounds = value
            valueTick++
        }

    internal val reboundBounds = Animatable(0f)
    internal val reboundCenter = Animatable(0f)
    internal var reboundScaleXFactor by mutableFloatStateOf(0f)
    internal var reboundScaleYFactor by mutableFloatStateOf(0f)
    internal var reboundOffsetX by mutableFloatStateOf(0f)
    internal var reboundOffsetY by mutableFloatStateOf(0f)

    internal fun updateContainerCoordinates(coordinates: LayoutCoordinates) {
        containerCoordinates = coordinates
        cachedContainerBounds = null
        if (contentHidden) containerTick++
    }

    internal fun clearContainerCoordinates(coordinates: LayoutCoordinates?) {
        if (containerCoordinates === coordinates) {
            containerCoordinates = null
            cachedContainerBounds = null
        }
    }

    internal fun updateContentCoordinates(coordinates: LayoutCoordinates) {
        contentCoordinates = coordinates
        cachedContentBounds = null
        if (contentHidden) contentTick++
    }

    internal fun clearContentCoordinates(coordinates: LayoutCoordinates?) {
        if (contentCoordinates === coordinates) {
            contentCoordinates = null
            cachedContentBounds = null
        }
    }

    internal fun updateValueCoordinates(coordinates: LayoutCoordinates) {
        val wasNull = valueCoordinates == null
        valueCoordinates = coordinates
        cachedValueBounds = null
        if (wasNull || contentHidden) valueTick++
    }

    internal fun freezeValueBounds() {
        if (valueCoordinates != null) {
            cachedValueBounds = valueBounds
            valueCoordinates = null
        }
    }

    internal fun clearValueCoordinates(coordinates: LayoutCoordinates?) {
        if (valueCoordinates === coordinates) {
            valueCoordinates = null
            cachedValueBounds = null
        }
    }

    /**
     * Hands off residual closing velocity from the shrinking glass panel to the trigger control
     * so the button settles back with a subtle elastic rebound.
     */
    internal fun startCloseRebound(
        boundsValue: Float,
        boundsVelocity: Float,
        centerValue: Float,
        centerVelocity: Float,
        scaleXFactor: Float,
        scaleYFactor: Float,
        offsetX: Float,
        offsetY: Float
    ) {
        val runBounds = (boundsValue < 0f || boundsVelocity < -0.15f) && (scaleXFactor > 0f || scaleYFactor > 0f)
        val runCenter = (centerValue < 0f || centerVelocity < -0.15f) && (offsetX != 0f || offsetY != 0f)
        if (!runBounds && !runCenter) return
        reboundScaleXFactor = scaleXFactor.coerceAtMost(0.45f)
        reboundScaleYFactor = scaleYFactor.coerceAtMost(0.45f)
        reboundOffsetX = offsetX.coerceIn(-48f, 48f)
        reboundOffsetY = offsetY.coerceIn(-48f, 48f)
        val scope = coroutineScope ?: return
        if (runBounds) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                reboundBounds.snapTo(boundsValue.coerceIn(-0.18f, 0.18f))
                reboundBounds.animateTo(
                    targetValue = 0f,
                    animationSpec = LiquidSubmenuMotion.transformBounds(entering = false),
                    initialVelocity = (boundsVelocity * 0.35f).coerceIn(-4f, 4f)
                )
            }
        }
        if (runCenter) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                reboundCenter.snapTo(centerValue.coerceIn(-0.18f, 0.18f))
                reboundCenter.animateTo(
                    targetValue = 0f,
                    animationSpec = LiquidSubmenuMotion.transformCenter(entering = false),
                    initialVelocity = (centerVelocity * 0.35f).coerceIn(-4f, 4f)
                )
            }
        }
    }

    internal fun cancelCloseRebound() {
        val scope = coroutineScope ?: return
        if (reboundBounds.isRunning || reboundBounds.value != 0f) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { reboundBounds.snapTo(0f) }
        }
        if (reboundCenter.isRunning || reboundCenter.value != 0f) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { reboundCenter.snapTo(0f) }
        }
    }
}

@Composable
fun rememberLiquidSubmenuAnchor(): LiquidSubmenuAnchor {
    val scope = rememberCoroutineScope()
    val anchor = remember { LiquidSubmenuAnchor() }
    val valueAlpha = animateFloatAsState(
        targetValue = if (anchor.contentHidden) 0f else 1f,
        animationSpec = LiquidSubmenuMotion.anchorValueFade(),
        label = "liquidSubmenuAnchorValueFade"
    )
    SideEffect {
        anchor.coroutineScope = scope
        anchor.valueAlphaState = valueAlpha
    }
    return anchor
}

/**
 * Attaches window-coordinate tracking, active-morph hiding, and close-rebound motion to a trigger control.
 */
@Stable
fun Modifier.liquidSubmenuAnchor(
    anchor: LiquidSubmenuAnchor,
    cornerRadius: Dp
): Modifier = this.then(SubmenuAnchorElement(anchor, cornerRadius))

/**
 * Identifies the inner icon/glyph of a trigger control for pixel-aligned crossfade during [LiquidSubmenuPresentation.Transform].
 */
@Stable
fun Modifier.liquidSubmenuAnchorContent(anchor: LiquidSubmenuAnchor): Modifier =
    this.then(SubmenuAnchorContentElement(anchor))

/**
 * Reports row bounds for a [LiquidSubmenuPresentation.DropdownArc] without hiding the whole row.
 */
@Stable
fun Modifier.liquidSubmenuAnchorRow(anchor: LiquidSubmenuAnchor): Modifier =
    this.then(SubmenuAnchorRowElement(anchor))

/**
 * Anchors a dropdown menu to a preference row's trailing value + chevron and gently blur-fades
 * that value while the menu is open.
 */
@Stable
fun Modifier.liquidSubmenuAnchorValue(
    anchor: LiquidSubmenuAnchor,
    trackBounds: Boolean = true
): Modifier = this.then(SubmenuAnchorValueElement(anchor, trackBounds))

private data class SubmenuAnchorElement(
    val anchor: LiquidSubmenuAnchor,
    val cornerRadius: Dp
) : ModifierNodeElement<SubmenuAnchorNode>() {
    override fun create(): SubmenuAnchorNode = SubmenuAnchorNode(anchor, cornerRadius)
    override fun update(node: SubmenuAnchorNode) = node.update(anchor, cornerRadius)
    override fun InspectorInfo.inspectableProperties() {
        name = "liquidSubmenuAnchor"
        properties["cornerRadius"] = cornerRadius
    }
}

private class SubmenuAnchorNode(
    private var anchor: LiquidSubmenuAnchor,
    private var cornerRadius: Dp
) : Modifier.Node(), LayoutModifierNode, GlobalPositionAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    override fun onAttach() {
        anchor.cornerRadius = cornerRadius
    }

    fun update(anchor: LiquidSubmenuAnchor, cornerRadius: Dp) {
        if (this.anchor !== anchor) {
            this.anchor.clearContainerCoordinates(lastCoords)
            this.anchor = anchor
            lastCoords?.takeIf { it.isAttached }?.let { anchor.updateContainerCoordinates(it) }
        }
        this.cornerRadius = cornerRadius
        anchor.cornerRadius = cornerRadius
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoords = coordinates
        anchor.updateContainerCoordinates(coordinates)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val hidden = anchor.contentHidden
                alpha = if (hidden) 0f else 1f
                if (!hidden) {
                    val b = anchor.reboundBounds.value
                    val c = anchor.reboundCenter.value
                    scaleX = (1f + anchor.reboundScaleXFactor * b).coerceIn(0.75f, 1.25f)
                    scaleY = (1f + anchor.reboundScaleYFactor * b).coerceIn(0.75f, 1.25f)
                    translationX = anchor.reboundOffsetX * c
                    translationY = anchor.reboundOffsetY * c
                }
            }
        }
    }

    override fun onDetach() {
        anchor.clearContainerCoordinates(lastCoords)
        lastCoords = null
    }
}

private data class SubmenuAnchorContentElement(
    val anchor: LiquidSubmenuAnchor
) : ModifierNodeElement<SubmenuAnchorContentNode>() {
    override fun create() = SubmenuAnchorContentNode(anchor)
    override fun update(node: SubmenuAnchorContentNode) = node.update(anchor)
    override fun InspectorInfo.inspectableProperties() {
        name = "liquidSubmenuAnchorContent"
    }
}

private class SubmenuAnchorContentNode(
    private var anchor: LiquidSubmenuAnchor
) : Modifier.Node(), GlobalPositionAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    fun update(anchor: LiquidSubmenuAnchor) {
        if (this.anchor !== anchor) {
            this.anchor.clearContentCoordinates(lastCoords)
            this.anchor = anchor
            lastCoords?.takeIf { it.isAttached }?.let { anchor.updateContentCoordinates(it) }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoords = coordinates
        anchor.updateContentCoordinates(coordinates)
    }

    override fun onDetach() {
        anchor.clearContentCoordinates(lastCoords)
        lastCoords = null
    }
}

private data class SubmenuAnchorRowElement(
    val anchor: LiquidSubmenuAnchor
) : ModifierNodeElement<SubmenuAnchorRowNode>() {
    override fun create() = SubmenuAnchorRowNode(anchor)
    override fun update(node: SubmenuAnchorRowNode) = node.update(anchor)
    override fun InspectorInfo.inspectableProperties() {
        name = "liquidSubmenuAnchorRow"
    }
}

private class SubmenuAnchorRowNode(
    private var anchor: LiquidSubmenuAnchor
) : Modifier.Node(), GlobalPositionAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    fun update(anchor: LiquidSubmenuAnchor) {
        if (this.anchor !== anchor) {
            this.anchor.clearContainerCoordinates(lastCoords)
            this.anchor = anchor
            lastCoords?.takeIf { it.isAttached }?.let { anchor.updateContainerCoordinates(it) }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoords = coordinates
        anchor.updateContainerCoordinates(coordinates)
    }

    override fun onDetach() {
        anchor.clearContainerCoordinates(lastCoords)
        lastCoords = null
    }
}

private val AnchorValueBlurRadius = 4.dp

private data class SubmenuAnchorValueElement(
    val anchor: LiquidSubmenuAnchor,
    val trackBounds: Boolean
) : ModifierNodeElement<SubmenuAnchorValueNode>() {
    override fun create() = SubmenuAnchorValueNode(anchor, trackBounds)
    override fun update(node: SubmenuAnchorValueNode) = node.update(anchor, trackBounds)
    override fun InspectorInfo.inspectableProperties() {
        name = "liquidSubmenuAnchorValue"
        properties["trackBounds"] = trackBounds
    }
}

private class SubmenuAnchorValueNode(
    private var anchor: LiquidSubmenuAnchor,
    private var trackBounds: Boolean
) : Modifier.Node(), LayoutModifierNode, GlobalPositionAwareModifierNode {
    private var lastCoords: LayoutCoordinates? = null

    fun update(anchor: LiquidSubmenuAnchor, trackBounds: Boolean) {
        if (this.anchor !== anchor) {
            this.anchor.clearValueCoordinates(lastCoords)
            this.anchor = anchor
        }
        val wasTracking = this.trackBounds
        this.trackBounds = trackBounds
        if (trackBounds) {
            lastCoords?.takeIf { it.isAttached }?.let { anchor.updateValueCoordinates(it) }
        } else if (wasTracking) {
            anchor.freezeValueBounds()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoords = coordinates
        if (trackBounds) {
            anchor.updateValueCoordinates(coordinates)
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                val currentAlpha = (anchor.valueAlphaState?.value ?: 1f).coerceIn(0f, 1f)
                alpha = currentAlpha
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val blurPx = AnchorValueBlurRadius.toPx() * (1f - currentAlpha)
                    renderEffect = if (blurPx > 0.25f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                }
            }
        }
    }

    override fun onDetach() {
        anchor.clearValueCoordinates(lastCoords)
        lastCoords = null
    }
}

/**
 * Active submenu payload mounted inside a [LiquidSubmenuHost].
 */
internal data class SubmenuHostRequest(
    val key: Any,
    val presentation: LiquidSubmenuPresentation,
    val anchor: LiquidSubmenuAnchor,
    val groups: List<LiquidSubmenuGroup>,
    val sizing: LiquidSubmenuSizing,
    val horizontalAlignment: Alignment.Horizontal,
    val collapseOnSelection: Boolean,
    val onDismissRequest: () -> Unit,
    val anchorContent: (@Composable () -> Unit)?
)

/**
 * Coordinates submenu mounting, mid-flight reversal, and safe teardown inside a [LiquidSubmenuHost].
 */
@Stable
class LiquidSubmenuHostController {
    internal var activeRequest by mutableStateOf<SubmenuHostRequest?>(null)
        private set

    internal var isOpen by mutableStateOf(false)
        private set

    /** True while a submenu is either open or playing its collapse animation. */
    val isMounted: Boolean
        get() = activeRequest != null

    internal fun show(request: SubmenuHostRequest) {
        val previous = activeRequest
        if (previous != null && previous.key != request.key && isOpen) {
            previous.onDismissRequest()
            previous.anchor.contentHidden = false
        }
        activeRequest = request
        isOpen = true
    }

    internal fun updateIfActive(request: SubmenuHostRequest) {
        if (activeRequest?.key == request.key) {
            activeRequest = request
        }
    }

    internal fun dismiss(key: Any) {
        if (activeRequest?.key == key) {
            isOpen = false
        }
    }

    internal fun dismissActive() {
        val current = activeRequest ?: return
        isOpen = false
        current.onDismissRequest()
    }

    internal fun onExitAnimationFinished(key: Any) {
        if (activeRequest?.key == key && !isOpen) {
            activeRequest?.anchor?.contentHidden = false
            activeRequest = null
        }
    }

    internal fun releaseKey(key: Any) {
        if (activeRequest?.key == key) {
            activeRequest?.anchor?.contentHidden = false
            isOpen = false
            activeRequest = null
        }
    }
}

val LocalLiquidSubmenuHost = staticCompositionLocalOf<LiquidSubmenuHostController?> { null }

@Composable
fun rememberLiquidSubmenuHostController(): LiquidSubmenuHostController =
    remember { LiquidSubmenuHostController() }

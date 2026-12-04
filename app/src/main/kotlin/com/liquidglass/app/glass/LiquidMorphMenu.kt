package com.liquidglass.app.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.RoundedRectangle
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.tanh

@Immutable
data class LiquidMenuItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val icon: ImageVector,
    val accentColor: Color? = null,
    val isSelected: Boolean = false,
    val isDestructive: Boolean = false,
    val onClick: () -> Unit
)

@Immutable
data class LiquidMenuRequest(
    val anchorBounds: Rect,
    val anchorCornerRadius: Dp = 22.dp,
    val preferredWidth: Dp = 248.dp,
    val title: String? = null,
    val items: List<LiquidMenuItem>
)

@Stable
class LiquidMenuController(
    private val scope: CoroutineScope
) {
    var activeRequest by mutableStateOf<LiquidMenuRequest?>(null)
        private set

    var isOpen by mutableStateOf(false)
        private set

    internal val morphProgress = Animatable(0f)

    fun open(request: LiquidMenuRequest) {
        activeRequest = request
        isOpen = true
    }

    fun dismiss() {
        if (!isOpen) return
        isOpen = false
    }

    internal fun clearIfClosed() {
        if (!isOpen && morphProgress.value <= 0.005f) {
            activeRequest = null
        }
    }
}

val LocalLiquidMenuController = staticCompositionLocalOf<LiquidMenuController> {
    error("LocalLiquidMenuController not provided")
}

@Composable
fun rememberLiquidMenuController(): LiquidMenuController {
    val scope = rememberCoroutineScope()
    return remember(scope) { LiquidMenuController(scope) }
}

/**
 * Helper modifier to record an anchor button's root-space Rect for continuous morph expansion.
 */
fun Modifier.captureAnchorBounds(onBoundsChanged: (Rect) -> Unit): Modifier =
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            val pos = coords.positionInRoot()
            onBoundsChanged(
                Rect(
                    left = pos.x,
                    top = pos.y,
                    right = pos.x + coords.size.width,
                    bottom = pos.y + coords.size.height
                )
            )
        }
    }

/**
 * Top-level unclipped Liquid Glass Submenu Overlay Host.
 *
 * Implements continuous linear geometric & optical morphing from the trigger button:
 * - True container width / height / position / corner-radius interpolation (NOT plain scale/fade)
 * - Synchronized Gaussian blur & AGSL lens refraction + chromatic aberration during expansion & collapse
 * - Underdamped spring expansion + damped reverse-morph collapse back into the anchor pill
 * - Drag-to-stretch jelly gesture while open (pulling away dismisses smoothly)
 * - Exports its own menuBackdrop via exportedBackdrop to avoid recursive sampling
 */
@Composable
fun LiquidMorphMenuHost(
    backdrop: Backdrop,
    controller: LiquidMenuController,
    modifier: Modifier = Modifier
) {
    val request = controller.activeRequest ?: return
    val colors = LiquidGlassTheme.colors
    val tokens = LiquidGlassTheme.tokens
    val optical = LiquidGlassTheme.optical
    val density = LocalDensity.current
    val animationScope = rememberCoroutineScope()

    BackHandler(enabled = controller.isOpen) {
        controller.dismiss()
    }

    LaunchedEffect(controller.isOpen, request) {
        if (controller.isOpen) {
            controller.morphProgress.animateTo(1f, tokens.menuExpandSpring)
        } else {
            controller.morphProgress.animateTo(0f, tokens.menuCollapseSpring)
            controller.clearIfClosed()
        }
    }

    val progress = controller.morphProgress.value
    val safeProgress = progress.fastCoerceIn(0f, 1f)
    val overshoot = (progress - 1f).coerceAtLeast(0f)

    // Interactive stretch on menu drag
    val dragHighlight = remember(animationScope, request) {
        InteractiveHighlight(animationScope)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenWidthPx = constraints.maxWidth.toFloat()
        val screenHeightPx = constraints.maxHeight.toFloat()
        val edgeMarginPx = with(density) { 16.dp.toPx() }
        val topSafePx = with(density) { 44.dp.toPx() }
        val bottomSafePx = with(density) { 96.dp.toPx() }

        // Soft scrim synchronized with morph progress
        Box(
            Modifier
                .fillMaxSize()
                .background(colors.scrimColor.copy(alpha = colors.scrimColor.alpha * safeProgress))
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClick = { controller.dismiss() }
                )
        )

        val targetWidthPx = with(density) { request.preferredWidth.toPx() }
            .coerceAtMost(screenWidthPx - edgeMarginPx * 2f)

        val headerHeightDp = if (request.title != null) 42.dp else 10.dp
        val itemRowHeightDp = 54.dp
        val verticalPaddingDp = 16.dp
        val targetHeightDp = headerHeightDp + itemRowHeightDp * request.items.size + verticalPaddingDp
        val targetHeightPx = with(density) { targetHeightDp.toPx() }
            .coerceAtMost(screenHeightPx - topSafePx - bottomSafePx)

        val anchor = request.anchorBounds
        val anchorWidthPx = anchor.width.coerceAtLeast(with(density) { 44.dp.toPx() })
        val anchorHeightPx = anchor.height.coerceAtLeast(with(density) { 44.dp.toPx() })

        // Smart placement: align toward anchor's horizontal edge, expand down or up based on space
        val anchorCenterX = anchor.center.x
        val idealLeft = if (anchorCenterX > screenWidthPx * 0.5f) {
            anchor.right - targetWidthPx
        } else {
            anchor.left
        }
        val targetLeft = idealLeft.fastCoerceIn(edgeMarginPx, (screenWidthPx - targetWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx))

        val spaceBelow = screenHeightPx - bottomSafePx - anchor.top
        val idealTop = if (spaceBelow >= targetHeightPx) {
            anchor.top
        } else {
            anchor.bottom - targetHeightPx
        }
        val targetTop = idealTop.fastCoerceIn(topSafePx, (screenHeightPx - targetHeightPx - bottomSafePx).coerceAtLeast(topSafePx))

        // Continuous linear geometric morph (including natural spring overshoot elasticity)
        val currentWidthPx = lerp(anchorWidthPx, targetWidthPx, progress.coerceAtLeast(0f))
            .coerceAtLeast(anchorWidthPx * 0.85f)
        val currentHeightPx = lerp(anchorHeightPx, targetHeightPx, progress.coerceAtLeast(0f))
            .coerceAtLeast(anchorHeightPx * 0.85f)
        val currentLeftPx = lerp(anchor.left, targetLeft, safeProgress)
        val currentTopPx = lerp(anchor.top, targetTop, safeProgress)

        val currentWidthDp = with(density) { currentWidthPx.toDp() }
        val currentHeightDp = with(density) { currentHeightPx.toDp() }
        val currentCornerRadius = lerp(request.anchorCornerRadius, tokens.menuCornerRadius, safeProgress)

        val menuExportedBackdrop = rememberLayerBackdrop()

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        x = currentLeftPx.fastRoundToInt(),
                        y = currentTopPx.fastRoundToInt()
                    )
                }
                .size(width = currentWidthDp, height = currentHeightDp)
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { RoundedRectangle(currentCornerRadius) },
                    effects = {
                        vibrancy()
                        val animatedBlur = lerp(4f.dp.toPx(), tokens.menuExpandedBlurRadius.toPx(), safeProgress) *
                            optical.blurIntensity
                        if (animatedBlur > 0.5f) {
                            blur(animatedBlur)
                        }
                        val refractH = lerp(10f.dp.toPx(), tokens.menuRefractionHeight.toPx(), safeProgress) *
                            (1f + overshoot * 0.25f) * optical.refractionIntensity
                        val refractAmt = lerp(18f.dp.toPx(), tokens.menuRefractionAmount.toPx(), safeProgress) *
                            (1f + overshoot * 0.35f) * optical.refractionIntensity
                        if (refractH > 0.5f && refractAmt > 0.5f) {
                            lens(
                                refractionHeight = refractH,
                                refractionAmount = refractAmt,
                                depthEffect = true,
                                chromaticAberration = optical.chromaticAberrationEnabled && safeProgress > 0.12f
                            )
                        }
                    },
                    highlight = {
                        Highlight(
                            width = lerp(0.5f, 0.85f, safeProgress).dp,
                            alpha = lerp(0.55f, 1f, safeProgress),
                            style = HighlightStyle.Default(
                                color = Color.White.copy(alpha = if (colors.isLight) 0.78f else 0.52f),
                                angle = 45f + (1f - safeProgress) * 28f,
                                falloff = lerp(1.2f, 1.5f, safeProgress)
                            )
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = lerp(10f, 30f, safeProgress).dp,
                            color = colors.shadowColor.copy(alpha = colors.shadowColor.alpha * (0.4f + 0.9f * safeProgress))
                        )
                    },
                    innerShadow = {
                        InnerShadow(
                            radius = lerp(4f, 14f, safeProgress).dp,
                            alpha = 0.35f * safeProgress
                        )
                    },
                    layerBlock = {
                        val dragOffset = dragHighlight.offset
                        val maxPull = size.minDimension.coerceAtLeast(1f)
                        translationX = maxPull * tanh(0.06f * dragOffset.x / maxPull)
                        translationY = maxPull * tanh(0.06f * dragOffset.y / maxPull)
                        scaleX = 1f + overshoot * 0.03f
                        scaleY = 1f + overshoot * 0.04f
                    },
                    exportedBackdrop = menuExportedBackdrop,
                    onDrawSurface = {
                        drawRect(colors.glassMenuSurface.copy(alpha = colors.glassMenuSurface.alpha * (0.65f + 0.35f * safeProgress)))
                    }
                )
                .then(dragHighlight.modifier)
                .then(dragHighlight.gestureModifier)
                .clip(RoundedRectangle(currentCornerRadius))
        ) {
            // Content smoothly unfurls inside the morphing glass container without abrupt pop
            val contentReveal = ((safeProgress - 0.18f) / 0.82f).fastCoerceIn(0f, 1f)
            if (contentReveal > 0.01f) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 8.dp)
                        .graphicsLayer {
                            alpha = contentReveal
                            translationY = (1f - contentReveal) * 14f.dp.toPx()
                        }
                ) {
                    if (request.title != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            BasicText(
                                text = request.title,
                                style = TextStyle(
                                    color = colors.textTertiary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.4.sp
                                )
                            )
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(0.5.dp)
                                .padding(horizontal = 14.dp)
                                .background(colors.glassDivider)
                        )
                    }

                    request.items.forEachIndexed { index, item ->
                        val itemReveal = ((safeProgress - 0.15f - index * 0.05f) / 0.65f).fastCoerceIn(0f, 1f)
                        LiquidMenuItemRow(
                            item = item,
                            reveal = itemReveal,
                            onClick = {
                                item.onClick()
                                controller.dismiss()
                            }
                        )
                        if (index < request.items.lastIndex) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(0.5.dp)
                                    .background(colors.glassDivider)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidMenuItemRow(
    item: LiquidMenuItem,
    reveal: Float,
    onClick: () -> Unit
) {
    val colors = LiquidGlassTheme.colors
    val animationScope = rememberCoroutineScope()
    val highlight = remember(animationScope) { InteractiveHighlight(animationScope) }
    val itemAccent = when {
        item.isDestructive -> colors.accentPink
        item.accentColor != null -> item.accentColor
        item.isSelected -> colors.accentBlue
        else -> colors.textPrimary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .graphicsLayer {
                alpha = reveal
                translationY = (1f - reveal) * 10f.dp.toPx()
                val p = highlight.pressProgress
                scaleX = lerp(1f, 0.97f, p)
                scaleY = lerp(1f, 0.97f, p)
            }
            .then(highlight.modifier)
            .then(highlight.gestureModifier)
            .clickable(
                interactionSource = null,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        androidx.compose.foundation.Image(
            painter = rememberVectorPainter(item.icon),
            contentDescription = item.title,
            colorFilter = ColorFilter.tint(itemAccent),
            modifier = Modifier.size(20.dp)
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            BasicText(
                text = item.title,
                style = TextStyle(
                    color = if (item.isDestructive) colors.accentPink else colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = if (item.isSelected) FontWeight.SemiBold else FontWeight.Medium
                )
            )
            if (item.subtitle != null) {
                BasicText(
                    text = item.subtitle,
                    style = TextStyle(
                        color = colors.textTertiary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal
                    )
                )
            }
        }

        if (item.isSelected) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(com.kyant.shapes.Capsule())
                    .background(colors.accentBlue)
            )
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

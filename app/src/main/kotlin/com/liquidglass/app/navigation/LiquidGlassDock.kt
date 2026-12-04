package com.liquidglass.app.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.liquidglass.app.glass.DampedDragAnimation
import com.liquidglass.app.glass.InteractiveHighlight
import com.liquidglass.app.ui.theme.LiquidGlassTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

private val LocalDockTabScale = staticCompositionLocalOf { { 1f } }

/**
 * Floating 3-layer Liquid Glass Dock faithfully implementing Kyant0/AndroidLiquidGlass LiquidBottomTabs:
 *
 * Layer 1: Base floating Capsule glass bar sampling rootBackdrop (vibrancy + blur + lens + highlight + shadow)
 * Layer 2: Invisible accent-tinted offscreen copy captured into tabsBackdrop for indicator refraction
 * Layer 3: Draggable liquid glass pill sampling rememberCombinedBackdrop(rootBackdrop, tabsBackdrop)
 *          with velocity squash-and-stretch + chromatic aberration lens when dragging/switching
 */
@Composable
fun LiquidGlassDock(
    backdrop: Backdrop,
    selectedDestination: AppDestination,
    onSelectDestination: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val destinations = AppDestination.entries
    val tabsCount = destinations.size
    val selectedIndex = destinations.indexOf(selectedDestination).coerceAtLeast(0)

    val colors = LiquidGlassTheme.colors
    val tokens = LiquidGlassTheme.tokens
    val optical = LiquidGlassTheme.optical
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()
    val density = LocalDensity.current

    var currentIndex by remember { mutableIntStateOf(selectedIndex) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(
                start = tokens.dockHorizontalMargin,
                end = tokens.dockHorizontalMargin,
                bottom = tokens.dockBottomMargin
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        val tabWidth = with(density) {
            (constraints.maxWidth.toFloat() - 8f.dp.toPx()) / tabsCount
        }.coerceAtLeast(1f)

        val offsetAnimation = remember { Animatable(0f) }
        val panelOffset by remember(constraints.maxWidth) {
            derivedStateOf {
                val fraction = (offsetAnimation.value / constraints.maxWidth.coerceAtLeast(1)).fastCoerceIn(-1f, 1f)
                with(density) { 4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction)) }
            }
        }

        val dampedDragAnimation = remember(animationScope, tabsCount, tabWidth) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = selectedIndex.toFloat(),
                valueRange = 0f..(tabsCount - 1).toFloat(),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 76f / 56f,
                onDragStarted = {},
                onDragStopped = {
                    val targetIndex = targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                    currentIndex = targetIndex
                    animateToValue(targetIndex.toFloat())
                    animationScope.launch {
                        offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                    }
                },
                onDrag = { _, dragAmount ->
                    val delta = dragAmount.x / tabWidth
                    updateValue(
                        (targetValue + if (isLtr) delta else -delta)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            )
        }

        LaunchedEffect(selectedIndex) {
            if (currentIndex != selectedIndex) {
                currentIndex = selectedIndex
                dampedDragAnimation.animateToValue(selectedIndex.toFloat())
            }
        }

        LaunchedEffect(dampedDragAnimation) {
            snapshotFlow { currentIndex }
                .drop(1)
                .collectLatest { index ->
                    onSelectDestination(destinations[index])
                }
        }

        val interactiveHighlight = remember(animationScope, tabWidth, isLtr) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, _ ->
                    Offset(
                        x = if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset,
                        y = size.height / 2f
                    )
                }
            )
        }

        val tabsBackdrop = rememberLayerBackdrop()

        // LAYER 1: Visible base floating Liquid Glass bar
        Row(
            modifier = Modifier
                .graphicsLayer { translationX = panelOffset }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = {
                        vibrancy()
                        blur(tokens.dockBlurRadius.toPx() * optical.blurIntensity)
                        lens(
                            refractionHeight = tokens.dockRefractionHeight.toPx() * optical.refractionIntensity,
                            refractionAmount = tokens.dockRefractionAmount.toPx() * optical.refractionIntensity
                        )
                    },
                    highlight = {
                        Highlight(
                            width = 0.65.dp,
                            style = HighlightStyle.Default(
                                color = Color.White.copy(alpha = if (colors.isLight) 0.72f else 0.48f),
                                angle = 45f,
                                falloff = 1.4f
                            )
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 26.dp,
                            color = colors.shadowColor
                        )
                    },
                    layerBlock = {
                        val progress = dampedDragAnimation.pressProgress
                        val scale = lerp(1f, 1f + 14f.dp.toPx() / size.width.coerceAtLeast(1f), progress)
                        scaleX = scale
                        scaleY = scale
                    },
                    onDrawSurface = {
                        drawRect(colors.glassDockSurface)
                    }
                )
                .then(interactiveHighlight.modifier)
                .height(tokens.dockHeight)
                .fillMaxWidth()
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompositionLocalProvider(
                LocalDockTabScale provides { lerp(1f, 1.15f, dampedDragAnimation.pressProgress) }
            ) {
                destinations.forEachIndexed { index, dest ->
                    DockTabItem(
                        destination = dest,
                        isSelected = currentIndex == index,
                        contentColor = if (currentIndex == index) colors.accentBlue else colors.textPrimary.copy(alpha = 0.78f),
                        onClick = {
                            currentIndex = index
                            dampedDragAnimation.animateToValue(index.toFloat())
                            onSelectDestination(dest)
                        }
                    )
                }
            }
        }

        // LAYER 2: Invisible accent-tinted copy captured into tabsBackdrop for lens indicator refraction
        // CRITICAL: graphicsLayer(colorFilter) MUST come AFTER drawBackdrop so ONLY tab icons/text are tinted,
        // and tab items MUST forward the real onClick (or be non-clickable) so taps are never swallowed.
        Row(
            modifier = Modifier
                .clearAndSetSemantics {}
                .alpha(0f)
                .layerBackdrop(tabsBackdrop)
                .graphicsLayer { translationX = panelOffset }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        vibrancy()
                        blur(tokens.dockBlurRadius.toPx() * optical.blurIntensity)
                        lens(
                            refractionHeight = tokens.dockRefractionHeight.toPx() * progress * optical.refractionIntensity,
                            refractionAmount = tokens.dockRefractionAmount.toPx() * progress * optical.refractionIntensity
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Default.copy(alpha = progress)
                    },
                    shadow = null,
                    onDrawSurface = { drawRect(colors.glassDockSurface) }
                )
                .then(interactiveHighlight.modifier)
                .height(56.dp)
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .graphicsLayer(colorFilter = ColorFilter.tint(colors.accentBlue)),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompositionLocalProvider(
                LocalDockTabScale provides { lerp(1f, 1.2f, dampedDragAnimation.pressProgress) }
            ) {
                destinations.forEachIndexed { index, dest ->
                    DockTabItem(
                        destination = dest,
                        isSelected = true,
                        contentColor = colors.accentBlue,
                        onClick = {
                            currentIndex = index
                            dampedDragAnimation.animateToValue(index.toFloat())
                            onSelectDestination(dest)
                        }
                    )
                }
            }
        }

        // LAYER 3: Draggable Liquid Glass lens indicator pill with chromatic aberration & velocity stretch
        val combinedIndicatorBackdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop)
        Box(
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .graphicsLayer {
                    translationX = if (isLtr) {
                        dampedDragAnimation.value * tabWidth + panelOffset
                    } else {
                        size.width - (dampedDragAnimation.value + 1f) * tabWidth + panelOffset
                    }
                }
                .then(interactiveHighlight.gestureModifier)
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = combinedIndicatorBackdrop,
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        lens(
                            refractionHeight = tokens.dockIndicatorRefractionHeight.toPx() * progress * optical.refractionIntensity,
                            refractionAmount = tokens.dockIndicatorRefractionAmount.toPx() * progress * optical.refractionIntensity,
                            chromaticAberration = optical.chromaticAberrationEnabled
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Default.copy(alpha = progress)
                    },
                    shadow = {
                        val progress = dampedDragAnimation.pressProgress
                        Shadow(alpha = progress)
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 8.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(
                            color = if (colors.isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f),
                            alpha = 1f - progress
                        )
                        drawRect(Color.Black.copy(alpha = 0.03f * progress))
                    }
                )
                .height(56.dp)
                .fillMaxWidth(1f / tabsCount)
        )
    }
}

@Composable
private fun RowScope.DockTabItem(
    destination: AppDestination,
    isSelected: Boolean,
    contentColor: Color,
    onClick: () -> Unit
) {
    val scale = LocalDockTabScale.current

    Column(
        modifier = Modifier
            .clip(Capsule())
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Tab,
                onClick = onClick
            )
            .fillMaxHeight()
            .weight(1f)
            .graphicsLayer {
                val s = scale()
                scaleX = s
                scaleY = s
            },
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = rememberVectorPainter(destination.icon),
            contentDescription = destination.title,
            colorFilter = ColorFilter.tint(contentColor),
            modifier = Modifier.size(22.dp)
        )
        BasicText(
            text = destination.title,
            style = TextStyle(
                color = contentColor,
                fontSize = 11.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

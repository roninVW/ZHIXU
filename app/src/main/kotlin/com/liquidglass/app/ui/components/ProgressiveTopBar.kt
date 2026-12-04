package com.liquidglass.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.liquidglass.app.feature.hitokoto.DynamicHitokotoOverlay
import com.liquidglass.app.feature.hitokoto.HitokotoMotionMath
import com.liquidglass.app.feature.hitokoto.LocalHitokotoAmbient
import com.liquidglass.app.feature.hitokoto.LocalIsActivePage
import top.yukonga.miuix.kmp.theme.MiuixTheme

enum class TopBarBlurStyle {
    /**
     * Complete, continuous uniform Gaussian frosted glass across the entire top bar (Schedule page).
     * Zero bottom feather skirt, zero border/outline/white edge stroke.
     */
    UniformFrostedGlass,

    /**
     * Transparent top bar powered by multi-layer [ProgressiveBackdropBlur] (Homework/Files/Settings):
     * - Top bar body holds 12dp Gaussian blur radius.
     * - Bottom 160px physical feather zone decays strictly linearly from 12dp to 0dp across 8 overlapping layers.
     */
    ProgressiveLinear12dp
}

object ProgressiveTopBarDefaults {
    /** Compact interactive top bar row height below status bar (compactly sized for 27sp 1.5x title + subtitle). */
    val BarHeight: Dp = 50.dp

    /** Uniform frosted glass Gaussian blur radius for the Schedule top bar & weekday bar. */
    val UniformFrostedBlurRadius: Dp = 18.dp

    /** Top bar body Gaussian blur radius for Progressive Blur pages (12dp). */
    val ProgressiveMaxBlurRadius: Dp = 12.dp

    /**
     * Bottom linear feather decay distance in PHYSICAL PIXELS (160px), converted via screen density.
     * Never treated as 160dp.
     */
    const val ProgressiveFeatherDistancePx: Float = 160f

    /** Default overlapping masked layer count for Progressive Blur (8 layers). */
    const val ProgressiveLayerCount: Int = 8

    /** Converts physical [ProgressiveFeatherDistancePx] to Dp for a given screen [density]. */
    fun featherDistanceDpForDensity(density: Float): Dp =
        (ProgressiveFeatherDistancePx / density.coerceAtLeast(0.5f)).dp

    /**
     * Deterministic linear decay reference from the start of the 160px feather (`distanceIntoFeatherPx = 0`)
     * down to its bottom edge (`distanceIntoFeatherPx = 160px` -> `0dp` blur).
     */
    fun computeLinearDecayBlurDp(
        distanceIntoFeatherPx: Float,
        maxBlurDp: Float = ProgressiveMaxBlurRadius.value,
        featherDistancePx: Float = ProgressiveFeatherDistancePx
    ): Float {
        if (distanceIntoFeatherPx <= 0f) return maxBlurDp.coerceAtLeast(0f)
        val safeFeather = featherDistancePx.coerceAtLeast(1f)
        val factor = (1f - (distanceIntoFeatherPx / safeFeather)).coerceIn(0f, 1f)
        return maxBlurDp.coerceAtLeast(0f) * factor
    }
}

/**
 * Top bar Backdrop Blur + Foreground Controls (leading / trailing actions).
 *
 * Notice: Title rendering is handled strictly by ONE single [UnifiedCollapsingTitle] instance in
 * [ProgressivePageScaffold]'s top foreground Z-layer so there are NEVER two alternating titles!
 */
@Composable
fun ProgressiveTopBar(
    backdrop: Backdrop,
    blurStyle: TopBarBlurStyle = TopBarBlurStyle.ProgressiveLinear12dp,
    modifier: Modifier = Modifier,
    hitokotoTopReserve: Dp = 0.dp,
    leadingContent: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    onLeadingWidthMeasuredPx: (Int) -> Unit = {},
    onActionsWidthMeasuredPx: (Int) -> Unit = {},
    surfaceColor: Color = MiuixTheme.colorScheme.surface
) {
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val barBottomDp = statusBarTop + hitokotoTopReserve + ProgressiveTopBarDefaults.BarHeight
    val featherDistanceDp = with(density) {
        ProgressiveTopBarDefaults.ProgressiveFeatherDistancePx.toDp()
    }

    val totalBackdropHeight = when (blurStyle) {
        TopBarBlurStyle.UniformFrostedGlass -> barBottomDp
        TopBarBlurStyle.ProgressiveLinear12dp -> barBottomDp + featherDistanceDp
    }

    // Cached per-density static config so scrolling never triggers RenderEffect rebuilds
    val progressiveConfig = remember(featherDistanceDp) {
        ProgressiveBlurConfig(
            direction = ProgressiveBlurDirection.Top,
            layerCount = ProgressiveTopBarDefaults.ProgressiveLayerCount,
            maxBlurRadius = ProgressiveTopBarDefaults.ProgressiveMaxBlurRadius,
            featherDistance = featherDistanceDp,
            tintColor = Color.Transparent,
            maxTintAlpha = 0f
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(totalBackdropHeight)
    ) {
        // Layer 1: Background Backdrop Blur layer (purely visual, zero border/outline/white edge)
        when (blurStyle) {
            TopBarBlurStyle.UniformFrostedGlass -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clearAndSetSemantics {}
                        .uniformFrostedGlassBackdrop(
                            backdrop = backdrop,
                            surfaceColor = surfaceColor,
                            blurRadius = ProgressiveTopBarDefaults.UniformFrostedBlurRadius
                        )
                )
            }

            TopBarBlurStyle.ProgressiveLinear12dp -> {
                ProgressiveBackdropBlur(
                    backdrop = backdrop,
                    config = progressiveConfig,
                    fallbackSurfaceColor = surfaceColor,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Layer 2: Crisp Foreground Bar Controls (positioned cleanly beneath the compact Hitokoto strip)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = hitokotoTopReserve + 2.dp, start = 6.dp, end = 6.dp)
                .height(38.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leadingContent != null) {
                Box(
                    modifier = Modifier.onSizeChanged { onLeadingWidthMeasuredPx(it.width) }
                ) {
                    leadingContent()
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (actions != null) {
                Row(
                    modifier = Modifier.onSizeChanged { onActionsWidthMeasuredPx(it.width) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    content = actions
                )
            }
        }
    }
}

/**
 * Full-bleed MIUIX page scaffold enforcing strict 3-layer Z-separation with a TRUE SINGLE-INSTANCE
 * one-shot ("一镜到底") title:
 *
 * - **Z-Layer 0 (`Bottom`)**: Scrollable page content wrapped in `.layerBackdrop(pageBackdrop)`.
 * - **Z-Layer 1 (`Middle`)**: [ProgressiveTopBar] backdrop blur (samples ONLY Z-Layer 0) + actions.
 * - **Z-Layer 2 (`Top`, Crisp Foreground)**: ONE single [UnifiedCollapsingTitle] (`40.5sp -> 27sp`)
 *   gliding smoothly OVER the top bar blur directly into the top bar left slot — ZERO dual titles,
 *   ZERO fade-out/fade-in alternation, ZERO blur on title text!
 */
@Composable
fun ProgressivePageScaffold(
    title: String,
    collapseProgress: Float,
    blurStyle: TopBarBlurStyle = TopBarBlurStyle.ProgressiveLinear12dp,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleChangeDirection: Int = 0,
    leadingContent: (@Composable () -> Unit)? = null,
    subtitleLeading: (@Composable RowScope.() -> Unit)? = null,
    subtitleTrailing: (@Composable RowScope.() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable BoxScope.(topBarInset: Dp) -> Unit
) {
    val density = LocalDensity.current
    val surfaceColor = MiuixTheme.colorScheme.surface
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val hitokotoAmbient = LocalHitokotoAmbient.current
    val isActivePage = LocalIsActivePage.current
    val hitokotoSettings = hitokotoAmbient.uiState.settings
    val hitokotoStripHeight = if (hitokotoSettings.enabled) {
        HitokotoMotionMath.COMPACT_STRIP_HEIGHT_DP.dp
    } else {
        0.dp
    }
    val topBarTopAnchor = statusBarTop + hitokotoStripHeight
    val barBottomDp = topBarTopAnchor + ProgressiveTopBarDefaults.BarHeight

    // Inform global idle coordinator of active page scroll collapse state
    LaunchedEffect(isActivePage, collapseProgress) {
        if (isActivePage) {
            hitokotoAmbient.onPageScrollCollapseChanged(collapseProgress)
        }
    }

    val effectiveIdleProgress = if (isActivePage && hitokotoSettings.effectiveIdleTakeover) {
        hitokotoAmbient.idleTakeoverProgress
    } else {
        0f
    }

    var leadingWidthPx by remember { mutableIntStateOf(0) }
    var actionsWidthPx by remember { mutableIntStateOf(0) }

    val pageBackdrop = rememberLayerBackdrop(onDraw = {
        drawRect(surfaceColor)
        drawContent()
    })

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor)
    ) {
        // Z-Layer 0: Isolated Scrollable Content (sampled by Backdrop; contains NO title text)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0f)
                .layerBackdrop(pageBackdrop)
        ) {
            content(barBottomDp)
        }

        // Z-Layer 1: Top Bar Backdrop Blur + Interactive Leading/Trailing Action Controls
        ProgressiveTopBar(
            backdrop = pageBackdrop,
            blurStyle = blurStyle,
            hitokotoTopReserve = hitokotoStripHeight,
            leadingContent = leadingContent,
            actions = actions,
            onLeadingWidthMeasuredPx = { leadingWidthPx = it },
            onActionsWidthMeasuredPx = { actionsWidthPx = it },
            surfaceColor = surfaceColor,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(1f)
        )

        // Z-Layer 2: THE SINGLE UNIFIED TITLE INSTANCE (40.5sp -> 27sp, smoothly yielding on 10s idle takeover)
        UnifiedCollapsingTitle(
            title = title,
            subtitle = subtitle,
            collapseProgress = collapseProgress,
            statusBarTop = topBarTopAnchor,
            barHeight = ProgressiveTopBarDefaults.BarHeight,
            leadingReservedWidth = with(density) { leadingWidthPx.toDp() },
            actionsReservedWidth = with(density) { actionsWidthPx.toDp() } + 8.dp,
            titleChangeDirection = titleChangeDirection,
            idleTakeoverProgress = effectiveIdleProgress,
            subtitleLeading = subtitleLeading,
            subtitleTrailing = subtitleTrailing,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(2f)
        )

        // Z-Layer 3: Dynamic Hitokoto Strip + Water-Surface & 10s Idle Title Takeover Overlay
        if (hitokotoSettings.enabled) {
            val expandedTitleYDp = topBarTopAnchor.value + (ProgressiveTopBarDefaults.BarHeight.value - 14f).coerceAtLeast(35f) + 2f
            DynamicHitokotoOverlay(
                quote = hitokotoAmbient.uiState.currentQuote,
                quoteVersion = hitokotoAmbient.uiState.quoteVersion,
                settings = hitokotoSettings,
                isActivePage = isActivePage,
                idleTakeoverProgress = effectiveIdleProgress,
                statusBarTop = statusBarTop,
                expandedTitleYDp = expandedTitleYDp,
                onRequestNextQuote = hitokotoAmbient.onRequestNextQuote,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(3f)
            )
        }
    }
}

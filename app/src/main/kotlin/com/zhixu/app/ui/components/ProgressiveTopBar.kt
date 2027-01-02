package com.zhixu.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.zhixu.app.feature.hitokoto.DynamicHitokotoOverlay
import com.zhixu.app.feature.hitokoto.HitokotoMotionMath
import com.zhixu.app.feature.hitokoto.LocalHitokotoAmbient
import com.zhixu.app.feature.hitokoto.LocalIsActivePage
import com.zhixu.app.ui.adaptive.isLiquidGlassTheme
import io.github.neoruaa.glasmio.core.GlasmioTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme

enum class TopBarBlurStyle {
    /**
     * Complete, continuous uniform Gaussian frosted glass across the entire top bar (Schedule page).
     * Zero bottom feather skirt, zero border/outline/white edge stroke.
     */
    UniformFrostedGlass,

    /**
     * Transparent top bar powered by multi-layer overlapping gradient-masked [ProgressiveBackdropBlur]
     * (Homework/Files/Settings):
     * - Top bar body holds 12dp Gaussian blur radius.
     * - Bottom 160px physical feather zone decays continuously from 12dp to 0dp across 8 overlapping masked layers.
     */
    ProgressiveLinear12dp
}

object ProgressiveTopBarDefaults {
    /** Compact interactive top bar row height below status bar (compressed for larger main content area). */
    val BarHeight: Dp = 44.dp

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
    barTotalHeight: Dp,
    blurStyle: TopBarBlurStyle = TopBarBlurStyle.ProgressiveLinear12dp,
    modifier: Modifier = Modifier,
    controlsTopOffset: Dp = 0.dp,
    leadingContent: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    onLeadingWidthMeasuredPx: (Int) -> Unit = {},
    onActionsWidthMeasuredPx: (Int) -> Unit = {},
    onControlsHeightMeasuredPx: (Int) -> Unit = {},
    surfaceColor: Color = MiuixTheme.colorScheme.surface
) {
    val density = LocalDensity.current
    val featherDistanceDp = with(density) {
        ProgressiveTopBarDefaults.ProgressiveFeatherDistancePx.toDp()
    }
    val totalBackdropHeight = when (blurStyle) {
        TopBarBlurStyle.UniformFrostedGlass -> barTotalHeight
        TopBarBlurStyle.ProgressiveLinear12dp -> barTotalHeight + featherDistanceDp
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

        // Layer 2: Crisp Foreground Bar Controls (glides smoothly up to reclaim top space during idle takeover)
        if (leadingContent != null || actions != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(top = controlsTopOffset, start = 6.dp, end = 6.dp)
                    .height(34.dp)
                    .onSizeChanged { onControlsHeightMeasuredPx(it.height) },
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
        } else {
            LaunchedEffect(Unit) {
                onControlsHeightMeasuredPx(0)
            }
        }
    }
}

/**
 * Full-bleed MIUIX page scaffold enforcing strict 3-layer Z-separation with a TRUE SINGLE-INSTANCE
 * suction-docking title and zero-dead-space adaptive Hitokoto header:
 *
 * - **Z-Layer 0 (`Bottom`)**: Scrollable page content wrapped in `.layerBackdrop(pageBackdrop)`.
 * - **Z-Layer 1 (`Middle`)**: [ProgressiveTopBar] backdrop blur (samples ONLY Z-Layer 0) + actions.
 * - **Z-Layer 2 (`Top`, Crisp Foreground)**: ONE single [UnifiedCollapsingTitle] (`36sp -> 24sp`)
 *   pulled smoothly OVER the top bar blur directly into the top bar left slot with fast-out slow-in
 *   suction + subtle elastic docking.
 * - **Z-Layer 3**: [DynamicHitokotoOverlay] whose expanded layout dynamically reclaims the entire
 *   compact Hitokoto space (never retaining both compact & expanded reservations simultaneously).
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
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.coerceAtLeast(320)
    val surfaceColor = if (isLiquidGlassTheme) {
        GlasmioTheme.colors.groupedBackground
    } else {
        MiuixTheme.colorScheme.surface
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val hitokotoAmbient = LocalHitokotoAmbient.current
    val isActivePage = LocalIsActivePage.current
    val hitokotoSettings = hitokotoAmbient.uiState.settings

    var measuredCompactHitokotoHeight by remember {
        mutableStateOf(HitokotoMotionMath.COMPACT_STRIP_HEIGHT_DP.dp)
    }
    var measuredExpandedHitokotoHeight by remember {
        mutableStateOf(56.dp)
    }
    val targetCompactHitokotoReserve = if (hitokotoSettings.enabled) {
        measuredCompactHitokotoHeight.coerceIn(HitokotoMotionMath.COMPACT_STRIP_HEIGHT_DP.dp, 76.dp)
    } else {
        0.dp
    }
    val compactHitokotoHeight by animateDpAsState(
        targetValue = targetCompactHitokotoReserve,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "HitokotoCompactReserveHeight"
    )
    val smoothExpandedHitokotoHeight by animateDpAsState(
        targetValue = measuredExpandedHitokotoHeight.coerceIn(32.dp, 160.dp),
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "HitokotoExpandedHeight"
    )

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
    val easedIdle = HitokotoMotionMath.EmergeEasing.transform(effectiveIdleProgress.coerceIn(0f, 1f))

    var leadingWidthPx by remember { mutableIntStateOf(0) }
    var actionsWidthPx by remember { mutableIntStateOf(0) }
    var controlsHeightPx by remember { mutableIntStateOf(0) }

    val controlsHeightDp = with(density) { controlsHeightPx.toDp() }
    val hasControls = leadingContent != null || actions != null
    val controlsBandDp = if (hasControls) controlsHeightDp.coerceAtLeast(34.dp) + 4.dp else 4.dp

    // Normal mode geometry (small Hitokoto + compact top bar + compressed large title slot)
    val topBarTopAnchor = statusBarTop + compactHitokotoHeight
    val compactBarBottomDp = topBarTopAnchor + ProgressiveTopBarDefaults.BarHeight
    val compactContentStartYDp = compactBarBottomDp + CollapsingTitleDefaults.LargeTitleSlotHeight

    // Expanded Hitokoto geometry: COMPLETELY removes compact Hitokoto reservation (zero double-placeholder, zero negative spacing!)
    val maxExtraReserveDp = (screenHeightDp * 0.14f).coerceIn(24f, 68f)
    val expandedHitokotoPlacement = HitokotoMotionMath.computeExpandedHitokotoPlacementDp(
        statusBarTopDp = statusBarTop.value,
        measuredActionsHeightDp = if (hasControls) controlsHeightDp.coerceAtLeast(34.dp).value else 0f,
        baseContentStartYDp = compactContentStartYDp.value,
        expandedContentHeightDp = smoothExpandedHitokotoHeight.value,
        maxExtraReserveDp = maxExtraReserveDp,
        verticalPaddingDp = 6f
    )
    val expandedBarBottomDp = (
        expandedHitokotoPlacement.requiredContentStartYDp.dp - CollapsingTitleDefaults.LargeTitleSlotHeight
        ).coerceAtLeast(statusBarTop + controlsBandDp)

    // Smooth single-source interpolation between normal header height and expanded Hitokoto height
    val barBottomDp = if (hitokotoSettings.enabled && easedIdle > 0.001f) {
        lerp(compactBarBottomDp.value, expandedBarBottomDp.value, easedIdle).dp
    } else {
        compactBarBottomDp
    }
    val expandedContentStartY = barBottomDp + CollapsingTitleDefaults.LargeTitleSlotHeight
    val controlsTopOffset = lerp(compactHitokotoHeight.value, 2f, easedIdle).dp

    val pageBackdrop = rememberLayerBackdrop(onDraw = {
        drawRect(surfaceColor)
        drawContent()
    })

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(surfaceColor)
    ) {
        // Z-Layer 0: Isolated Scrollable Content (sampled ONCE by pageBackdrop; contains NO title text)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0f)
                .layerBackdrop(pageBackdrop)
        ) {
            content(barBottomDp)
        }

        // Z-Layer 1: Top Bar Backdrop Blur (8-layer Progressive Blur or UniformFrostedGlass) + Controls
        ProgressiveTopBar(
            backdrop = pageBackdrop,
            barTotalHeight = barBottomDp,
            blurStyle = blurStyle,
            controlsTopOffset = controlsTopOffset,
            leadingContent = leadingContent,
            actions = actions,
            onLeadingWidthMeasuredPx = { leadingWidthPx = it },
            onActionsWidthMeasuredPx = { actionsWidthPx = it },
            onControlsHeightMeasuredPx = { controlsHeightPx = it },
            surfaceColor = surfaceColor,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(1f)
        )

        // Z-Layer 2: THE SINGLE UNIFIED TITLE INSTANCE (36sp -> 24sp, suction + elastic dock, safe statusBar guard)
        UnifiedCollapsingTitle(
            title = title,
            subtitle = subtitle,
            collapseProgress = collapseProgress,
            statusBarTop = topBarTopAnchor,
            barHeight = ProgressiveTopBarDefaults.BarHeight,
            minSafeTop = statusBarTop + 2.dp,
            leadingReservedWidth = with(density) { leadingWidthPx.toDp() },
            actionsReservedWidth = with(density) { actionsWidthPx.toDp() } + 8.dp,
            actionsReservedHeight = controlsHeightDp,
            expandedContentStartY = expandedContentStartY,
            titleChangeDirection = titleChangeDirection,
            idleTakeoverProgress = effectiveIdleProgress,
            subtitleLeading = subtitleLeading,
            subtitleTrailing = subtitleTrailing,
            modifier = Modifier
                .align(Alignment.TopStart)
                .zIndex(2f)
        )

        // Z-Layer 3: Dynamic Hitokoto Strip + Compact-Space-Reclaiming Expanded Showcase Overlay
        if (hitokotoSettings.enabled) {
            DynamicHitokotoOverlay(
                uiState = hitokotoAmbient.uiState,
                isActivePage = isActivePage,
                isAppForeground = hitokotoAmbient.isAppForeground,
                idleTakeoverProgress = effectiveIdleProgress,
                statusBarTop = statusBarTop,
                expandedTitleYDp = expandedHitokotoPlacement.contentTopDp,
                maxExpandedLines = if (screenHeightDp < 520) 3 else 4,
                onRequestNextQuote = hitokotoAmbient.onRequestNextQuote,
                onExitAnimationCompleted = hitokotoAmbient.onExitAnimationCompleted,
                onEnterAnimationCompleted = hitokotoAmbient.onEnterAnimationCompleted,
                onCompactHeightMeasuredDp = { measuredDp ->
                    if (isActivePage) {
                        measuredCompactHitokotoHeight = measuredDp
                    }
                },
                onExpandedHeightMeasuredDp = { measuredDp ->
                    if (isActivePage) {
                        measuredExpandedHitokotoHeight = measuredDp
                    }
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(3f)
            )
        }
    }
}

package com.zhixu.app.ui.components

import android.graphics.RenderEffect as AndroidRenderEffect
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.asAndroidRuntimeShader
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Edge receiving the strongest Gaussian blur; blur decays continuously away from this edge.
 * Mirrors the `direction` semantics of `ui.wzx.wang/docs/components/progressive-blur`.
 */
enum class ProgressiveBlurDirection {
    Top,
    Bottom,
    Left,
    Right
}

/**
 * Configuration for multi-layer overlapping gradient-masked [ProgressiveBackdropBlur].
 *
 * @param direction Edge receiving [maxBlurRadius] (e.g. [ProgressiveBlurDirection.Top] for top bars).
 * @param layerCount Number of overlapping linear-gradient masked blur layers (default 8; clamped >= 2).
 * @param maxBlurRadius Peak Gaussian blur radius at the strong edge / solid body (default 12.dp,
 *   incrementing smoothly across layers from `maxBlurRadius / layerCount` up to `maxBlurRadius`).
 * @param featherDistance Distance over which blur decays linearly from [maxBlurRadius] to 0.dp.
 *   When non-null, the region before the feather holds [maxBlurRadius] and the final [featherDistance]
 *   transitions continuously to 0.dp across [layerCount] overlapping masked layers.
 *   When null, the entire container axis serves as the progressive blur gradient span.
 * @param tintColor Optional subtle translucent veil (defaults to transparent).
 * @param maxTintAlpha Peak alpha of [tintColor] on the blurred body, decaying linearly to 0 across the feather.
 */
@Immutable
data class ProgressiveBlurConfig(
    val direction: ProgressiveBlurDirection = ProgressiveBlurDirection.Top,
    val layerCount: Int = 8,
    val maxBlurRadius: Dp = 12.dp,
    val featherDistance: Dp? = null,
    val tintColor: Color = Color.Transparent,
    val maxTintAlpha: Float = 0f
) {
    val effectiveLayerCount: Int
        get() = layerCount.coerceAtLeast(2)

    val effectiveMaxBlurRadius: Dp
        get() = maxBlurRadius.coerceAtLeast(0.dp)
}

/**
 * Deterministic specification for one overlapping progressive blur layer.
 *
 * Normalized feather coordinate `u`:
 * - `u = 0f`: clear edge (`0.dp` blur)
 * - `u = 1f`: start of full-strength blur plateau (`maxBlurRadius`)
 * - `u > 1f`: solid full-blur body (only the topmost layer with [coversSolidBody] = true stays opaque)
 *
 * Uses the 4-stop overlapping trapezoidal linear mask `[index, index + 1, index + 2, index + 3] / (layers + 1)`
 * with alpha stops `[0 -> 1 -> 1 -> 0]` so consecutive blur radii overlap naturally with zero visible bands.
 */
@Immutable
data class ProgressiveBlurLayerSpec(
    val index: Int,
    val layerCount: Int,
    val blurRadius: Dp,
    val stop0: Float,
    val stop1: Float,
    val stop2: Float,
    val stop3: Float,
    val coversSolidBody: Boolean
) {
    /** Evaluates this layer's trapezoidal linear gradient mask alpha at normalized coordinate [u]. */
    fun evaluateMaskAlpha(u: Float): Float {
        if (coversSolidBody && u >= stop1) return 1f
        if (u <= stop0 || u >= stop3) return 0f
        if (u < stop1) {
            return ((u - stop0) / (stop1 - stop0).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
        }
        if (u <= stop2) return 1f
        return ((stop3 - u) / (stop3 - stop2).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
    }
}

/**
 * Generates the ordered list of overlapping [ProgressiveBlurLayerSpec] bands from weakest blur
 * (index 0, closest to the clear 0dp edge) to strongest blur (index `L - 1`, `maxBlurRadius`).
 */
fun computeProgressiveBlurLayers(config: ProgressiveBlurConfig): List<ProgressiveBlurLayerSpec> {
    val layers = config.effectiveLayerCount
    val maxRadius = config.effectiveMaxBlurRadius
    val segmentSize = 1f / (layers + 1).toFloat()

    return List(layers) { index ->
        val radiusFraction = (index + 1).toFloat() / layers.toFloat()
        ProgressiveBlurLayerSpec(
            index = index,
            layerCount = layers,
            blurRadius = maxRadius * radiusFraction,
            stop0 = index * segmentSize,
            stop1 = (index + 1) * segmentSize,
            stop2 = (index + 2) * segmentSize,
            stop3 = (index + 3) * segmentSize,
            coversSolidBody = index == layers - 1
        )
    }
}

/**
 * Lightweight AGSL linear trapezoidal alpha mask chained directly onto Backdrop's GPU `BlurEffect`
 * via `RenderEffect` on API 33+. Avoids extra `CompositingStrategy.Offscreen` FBO allocations while
 * masking genuine GPU Gaussian blur sampled from the real background behind the top bar.
 */
private const val ProgressiveLayerMaskShader = """
uniform shader content;
uniform float axisMode;
uniform float featherZeroPx;
uniform float featherLenPx;
uniform float stop0;
uniform float stop1;
uniform float stop2;
uniform float stop3;
uniform float coversBody;

half4 main(float2 coord) {
    float u = 0.0;
    if (axisMode < 0.5) {
        u = (featherZeroPx - coord.y) / max(featherLenPx, 1.0);
    } else if (axisMode < 1.5) {
        u = (coord.y - featherZeroPx) / max(featherLenPx, 1.0);
    } else if (axisMode < 2.5) {
        u = (featherZeroPx - coord.x) / max(featherLenPx, 1.0);
    } else {
        u = (coord.x - featherZeroPx) / max(featherLenPx, 1.0);
    }

    float maskAlpha = 0.0;
    if (coversBody > 0.5 && u >= stop1) {
        maskAlpha = 1.0;
    } else if (u > stop0 && u < stop3) {
        if (u < stop1) {
            maskAlpha = (u - stop0) / max(stop1 - stop0, 0.0001);
        } else if (u <= stop2) {
            maskAlpha = 1.0;
        } else {
            maskAlpha = (stop3 - u) / max(stop3 - stop2, 0.0001);
        }
    }

    if (maskAlpha <= 0.001) {
        return half4(0.0);
    }
    return content.eval(coord) * half(maskAlpha);
}
"""

private const val ProgressiveAlphaMaskShaderKey = "ProgressiveTrapezoidMask"

/**
 * Shared uniform Gaussian frosted glass Modifier used identically by BOTH the Schedule top bar
 * and the Schedule sticky weekday date bar:
 * - Pure `TileMode.Clamp` Gaussian blur -> zero bright/white edges.
 * - Identical frosted surface veil across Light and Dark themes.
 * - Graceful translucent fallback on API < 31.
 */
fun Modifier.uniformFrostedGlassBackdrop(
    backdrop: Backdrop,
    surfaceColor: Color,
    blurRadius: Dp = ProgressiveTopBarDefaults.UniformFrostedBlurRadius
): Modifier {
    val isLightSurface = surfaceColor.luminance() > 0.5f
    val frostedTintAlpha = if (isLightSurface) 0.72f else 0.70f
    return if (isRenderEffectSupported()) {
        this.drawPlainBackdrop(
            backdrop = backdrop,
            shape = { RectangleShape },
            effects = {
                blur(blurRadius.toPx(), TileMode.Clamp)
            },
            onDrawSurface = {
                drawRect(surfaceColor.copy(alpha = frostedTintAlpha))
            }
        )
    } else {
        this.background(surfaceColor.copy(alpha = 0.90f))
    }
}

/**
 * High-performance Multi-Layer Overlapping Gradient-Masked Progressive Backdrop Blur for Compose.
 *
 * Implements the `ui.wzx.wang/docs/components/progressive-blur` overlapping trapezoidal mask principle
 * directly on top of Kyant Backdrop's shared real-background sampling (`pageBackdrop`):
 *
 * - **Zero `BoxWithConstraints` subcomposition**: Custom [Layout] places all layers strictly in the
 *   measure/layout phase so scrolling, collapsing title motion, and Hitokoto header resizing NEVER
 *   recompose the 8 blur layers.
 * - **Tightly bounded intermediate layers**: Only the peak-blur solid-body layer spans the full header;
 *   intermediate feather layers crop strictly to the feather region + blur kernel margin, slashing GPU
 *   fill-rate while sampling real pixels across edges (`padding = radiusPx`) with zero edge seams.
 * - **Clean Light & Dark theme edge clamping**: Pre-fills padded backdrop bounds with [fallbackSurfaceColor]
 *   so screen-top/side clamping never introduces dark fringes in Light mode or pale fringes in Dark mode.
 * - **Graceful fallback**: API 33+ chains GPU `BlurEffect` + AGSL linear mask (zero extra FBOs);
 *   API 31–32 uses real Backdrop `blur()` + cached `DstIn` gradient mask; API < 31 uses stepped gradient.
 */
@Composable
fun ProgressiveBackdropBlur(
    backdrop: Backdrop,
    config: ProgressiveBlurConfig,
    modifier: Modifier = Modifier,
    fallbackSurfaceColor: Color = MiuixTheme.colorScheme.surface
) {
    val density = LocalDensity.current
    val layerSpecs = remember(config.effectiveLayerCount, config.effectiveMaxBlurRadius) {
        computeProgressiveBlurLayers(config)
    }
    val renderEffectSupported = isRenderEffectSupported()
    val useRuntimeShader = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()
    val requestedFeatherPx = config.featherDistance?.let { with(density) { it.toPx() } }

    if (!renderEffectSupported || config.effectiveMaxBlurRadius <= 0.dp) {
        // Graceful API < 31 fallback (never leaves blank background or crashes)
        val fallbackBase = if (config.tintColor.alpha > 0f) config.tintColor else fallbackSurfaceColor
        val fallbackAlpha = if (config.maxTintAlpha > 0.01f) {
            (config.maxTintAlpha + 0.55f).coerceAtMost(0.86f)
        } else {
            0.76f
        }
        ProgressiveTintOverlay(
            direction = config.direction,
            featherDistancePx = requestedFeatherPx,
            tintColor = fallbackBase,
            maxTintAlpha = fallbackAlpha,
            modifier = modifier.clearAndSetSemantics {}
        )
        return
    }

    val axisMode = when (config.direction) {
        ProgressiveBlurDirection.Top -> 0f
        ProgressiveBlurDirection.Bottom -> 1f
        ProgressiveBlurDirection.Left -> 2f
        ProgressiveBlurDirection.Right -> 3f
    }
    val hasOptionalTint = config.tintColor.alpha > 0f && config.maxTintAlpha > 0.001f

    Layout(
        modifier = modifier.clearAndSetSemantics {},
        content = {
            for (spec in layerSpecs) {
                val radiusPx = with(density) { spec.blurRadius.toPx() }
                val coversBodyFloat = if (spec.coversSolidBody) 1f else 0f

                if (useRuntimeShader) {
                    Box(
                        modifier = Modifier.drawPlainBackdrop(
                            backdrop = backdrop,
                            shape = { RectangleShape },
                            onDrawBackdrop = { drawBackdrop ->
                                drawRect(fallbackSurfaceColor)
                                drawBackdrop()
                            },
                            effects = {
                                if (radiusPx > 0.1f) {
                                    padding = radiusPx
                                    blur(radiusPx, TileMode.Clamp)
                                    val axisLen = when (config.direction) {
                                        ProgressiveBlurDirection.Top,
                                        ProgressiveBlurDirection.Bottom -> size.height
                                        ProgressiveBlurDirection.Left,
                                        ProgressiveBlurDirection.Right -> size.width
                                    }
                                    val effectiveFeatherPx = (requestedFeatherPx ?: axisLen)
                                        .coerceIn(1f, axisLen.coerceAtLeast(1f))
                                    val featherZeroPx = when (config.direction) {
                                        ProgressiveBlurDirection.Top -> size.height
                                        ProgressiveBlurDirection.Bottom -> 0f
                                        ProgressiveBlurDirection.Left -> size.width
                                        ProgressiveBlurDirection.Right -> 0f
                                    }
                                    val alphaMaskShader = obtainRuntimeShader(
                                        key = ProgressiveAlphaMaskShaderKey,
                                        string = ProgressiveLayerMaskShader
                                    ).asAndroidRuntimeShader().apply {
                                        setFloatUniform("axisMode", axisMode)
                                        setFloatUniform("featherZeroPx", featherZeroPx)
                                        setFloatUniform("featherLenPx", effectiveFeatherPx)
                                        setFloatUniform("stop0", spec.stop0)
                                        setFloatUniform("stop1", spec.stop1)
                                        setFloatUniform("stop2", spec.stop2)
                                        setFloatUniform("stop3", spec.stop3)
                                        setFloatUniform("coversBody", coversBodyFloat)
                                    }
                                    effect(
                                        AndroidRenderEffect.createRuntimeShaderEffect(
                                            alphaMaskShader,
                                            "content"
                                        ).asComposeRenderEffect()
                                    )
                                }
                            }
                        )
                    )
                } else {
                    // API 31–32 path: real Backdrop BlurEffect + DstIn linear trapezoidal mask
                    val maskBrushCache = remember(spec, config.direction, requestedFeatherPx) {
                        MaskBrushCache()
                    }
                    Box(
                        modifier = Modifier
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                val layerAxisPx = when (config.direction) {
                                    ProgressiveBlurDirection.Top,
                                    ProgressiveBlurDirection.Bottom -> size.height
                                    ProgressiveBlurDirection.Left,
                                    ProgressiveBlurDirection.Right -> size.width
                                }.coerceAtLeast(1f)
                                val effFeather = (requestedFeatherPx ?: layerAxisPx)
                                    .coerceIn(1f, layerAxisPx)
                                val brush = maskBrushCache.obtain(
                                    layerAxisPx = layerAxisPx,
                                    featherPx = effFeather
                                ) {
                                    buildLayerDstInMaskBrush(
                                        spec = spec,
                                        direction = config.direction,
                                        layerAxisPx = layerAxisPx,
                                        featherPx = effFeather
                                    )
                                }
                                drawRect(brush = brush, blendMode = BlendMode.DstIn)
                            }
                            .drawPlainBackdrop(
                                backdrop = backdrop,
                                shape = { RectangleShape },
                                onDrawBackdrop = { drawBackdrop ->
                                    drawRect(fallbackSurfaceColor)
                                    drawBackdrop()
                                },
                                effects = {
                                    if (radiusPx > 0.1f) {
                                        padding = radiusPx
                                        blur(radiusPx, TileMode.Clamp)
                                    }
                                }
                            )
                    )
                }
            }

            if (hasOptionalTint) {
                ProgressiveTintOverlay(
                    direction = config.direction,
                    featherDistancePx = requestedFeatherPx,
                    tintColor = config.tintColor,
                    maxTintAlpha = config.maxTintAlpha.coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    ) { measurables, constraints ->
        val widthPx = constraints.maxWidth.coerceAtLeast(0)
        val heightPx = constraints.maxHeight.coerceAtLeast(0)
        val isVertical = config.direction == ProgressiveBlurDirection.Top ||
            config.direction == ProgressiveBlurDirection.Bottom
        val axisTotalPx = (if (isVertical) heightPx else widthPx).coerceAtLeast(1)
        val effFeatherPx = (requestedFeatherPx ?: axisTotalPx.toFloat())
            .coerceIn(1f, axisTotalPx.toFloat())

        val placeables = ArrayList<androidx.compose.ui.layout.Placeable>(measurables.size)
        val offsetsX = IntArray(measurables.size)
        val offsetsY = IntArray(measurables.size)

        for (i in layerSpecs.indices) {
            val spec = layerSpecs[i]
            val marginPx = ceil(with(density) { spec.blurRadius.toPx() }).toInt() + 2

            var x = 0
            var y = 0
            var w = widthPx
            var h = heightPx

            if (!spec.coversSolidBody) {
                val bandSpanPx = (effFeatherPx.roundToInt() + marginPx).coerceIn(1, axisTotalPx)
                when (config.direction) {
                    ProgressiveBlurDirection.Top -> {
                        y = (heightPx - bandSpanPx).coerceAtLeast(0)
                        h = (heightPx - y).coerceAtLeast(0)
                    }
                    ProgressiveBlurDirection.Bottom -> {
                        h = bandSpanPx.coerceAtMost(heightPx)
                    }
                    ProgressiveBlurDirection.Left -> {
                        x = (widthPx - bandSpanPx).coerceAtLeast(0)
                        w = (widthPx - x).coerceAtLeast(0)
                    }
                    ProgressiveBlurDirection.Right -> {
                        w = bandSpanPx.coerceAtMost(widthPx)
                    }
                }
            }

            offsetsX[i] = x
            offsetsY[i] = y
            placeables.add(measurables[i].measure(Constraints.fixed(w, h)))
        }

        if (hasOptionalTint && measurables.size > layerSpecs.size) {
            val tintIdx = layerSpecs.size
            offsetsX[tintIdx] = 0
            offsetsY[tintIdx] = 0
            placeables.add(measurables[tintIdx].measure(Constraints.fixed(widthPx, heightPx)))
        }

        layout(width = widthPx, height = heightPx) {
            for (i in placeables.indices) {
                placeables[i].placeRelative(x = offsetsX[i], y = offsetsY[i])
            }
        }
    }
}

private class MaskBrushCache {
    private var lastAxisPx: Int = -1
    private var lastFeatherPx: Int = -1
    private var cached: Brush? = null

    fun obtain(layerAxisPx: Float, featherPx: Float, build: () -> Brush): Brush {
        val a = layerAxisPx.roundToInt()
        val f = featherPx.roundToInt()
        val existing = cached
        if (existing != null && a == lastAxisPx && f == lastFeatherPx) {
            return existing
        }
        val created = build()
        lastAxisPx = a
        lastFeatherPx = f
        cached = created
        return created
    }
}

private fun buildLayerDstInMaskBrush(
    spec: ProgressiveBlurLayerSpec,
    direction: ProgressiveBlurDirection,
    layerAxisPx: Float,
    featherPx: Float
): Brush {
    val stops = mutableListOf<Pair<Float, Color>>()

    fun addStop(posFraction: Float, alpha: Float) {
        val clamped = posFraction.coerceIn(0f, 1f)
        stops.add(clamped to Color.Black.copy(alpha = alpha.coerceIn(0f, 1f)))
    }

    fun uToPos(u: Float): Float = when (direction) {
        ProgressiveBlurDirection.Top,
        ProgressiveBlurDirection.Left -> (layerAxisPx - u * featherPx) / layerAxisPx

        ProgressiveBlurDirection.Bottom,
        ProgressiveBlurDirection.Right -> (u * featherPx) / layerAxisPx
    }

    if (spec.coversSolidBody) {
        val bodyEdgePos = uToPos(spec.stop1)
        val fadeOutPos = uToPos(spec.stop0)
        when (direction) {
            ProgressiveBlurDirection.Top,
            ProgressiveBlurDirection.Left -> {
                addStop(0f, 1f)
                addStop(bodyEdgePos, 1f)
                addStop(fadeOutPos, 0f)
                addStop(1f, 0f)
            }

            ProgressiveBlurDirection.Bottom,
            ProgressiveBlurDirection.Right -> {
                addStop(0f, 0f)
                addStop(fadeOutPos, 0f)
                addStop(bodyEdgePos, 1f)
                addStop(1f, 1f)
            }
        }
    } else {
        val p0 = uToPos(spec.stop0)
        val p1 = uToPos(spec.stop1)
        val p2 = uToPos(spec.stop2)
        val p3 = uToPos(spec.stop3)
        val ordered = listOf(
            p0 to 0f,
            p1 to 1f,
            p2 to 1f,
            p3 to 0f
        ).sortedBy { it.first }
        addStop(0f, 0f)
        ordered.forEach { (pos, alpha) -> addStop(pos, alpha) }
        addStop(1f, 0f)
    }

    val sortedStops = stops.sortedBy { it.first }.toTypedArray()
    return when (direction) {
        ProgressiveBlurDirection.Top,
        ProgressiveBlurDirection.Bottom -> Brush.verticalGradient(*sortedStops)

        ProgressiveBlurDirection.Left,
        ProgressiveBlurDirection.Right -> Brush.horizontalGradient(*sortedStops)
    }
}

@Composable
private fun ProgressiveTintOverlay(
    direction: ProgressiveBlurDirection,
    featherDistancePx: Float?,
    tintColor: Color,
    maxTintAlpha: Float,
    modifier: Modifier = Modifier
) {
    val brushCache = remember(direction, featherDistancePx, tintColor, maxTintAlpha) {
        MaskBrushCache()
    }
    Box(
        modifier = modifier.drawWithContent {
            val isVertical = direction == ProgressiveBlurDirection.Top ||
                direction == ProgressiveBlurDirection.Bottom
            val axisPx = (if (isVertical) size.height else size.width).coerceAtLeast(1f)
            val effFeather = (featherDistancePx ?: axisPx).coerceIn(1f, axisPx)
            val brush = brushCache.obtain(axisPx, effFeather) {
                val featherFraction = (effFeather / axisPx).coerceIn(0.01f, 1f)
                val bodyEnd = (1f - featherFraction).coerceIn(0f, 0.99f)
                val strong = tintColor.copy(alpha = maxTintAlpha)
                val clear = tintColor.copy(alpha = 0f)
                when (direction) {
                    ProgressiveBlurDirection.Top -> Brush.verticalGradient(
                        0f to strong,
                        bodyEnd to strong,
                        1f to clear
                    )
                    ProgressiveBlurDirection.Bottom -> Brush.verticalGradient(
                        0f to clear,
                        featherFraction to strong,
                        1f to strong
                    )
                    ProgressiveBlurDirection.Left -> Brush.horizontalGradient(
                        0f to strong,
                        bodyEnd to strong,
                        1f to clear
                    )
                    ProgressiveBlurDirection.Right -> Brush.horizontalGradient(
                        0f to clear,
                        featherFraction to strong,
                        1f to strong
                    )
                }
            }
            drawRect(brush = brush)
        }
    )
}

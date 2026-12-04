package com.liquidglass.app.ui.components

import android.graphics.RenderEffect as AndroidRenderEffect
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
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

/**
 * Edge that receives the strongest Gaussian blur; blur decays linearly away from this edge.
 * Mirrors the `direction` semantics of `ui.wzx.wang/docs/components/progressive-blur`.
 */
enum class ProgressiveBlurDirection {
    Top,
    Bottom,
    Left,
    Right
}

/**
 * Configuration for [ProgressiveBackdropBlur].
 *
 * @param direction Edge receiving [maxBlurRadius] (e.g. [ProgressiveBlurDirection.Top] for top bars).
 * @param layerCount Number of overlapping masked backdrop blur layers (default 8; clamped >= 2).
 * @param maxBlurRadius Peak Gaussian blur radius at the strong edge / solid body (e.g. 12.dp).
 * @param featherDistance Distance over which blur decays linearly from [maxBlurRadius] to 0.dp.
 *   When non-null (e.g. 15.dp for top bars), the region before the feather holds [maxBlurRadius]
 *   and the final [featherDistance] smoothly decays to 0.dp across [layerCount] overlapping layers.
 *   When null, the entire container axis serves as the progressive feather span.
 * @param tintColor Optional translucent surface veil (defaults to fully transparent).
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
 * Deterministic specification for a single overlapping progressive blur layer.
 *
 * Normalized feather coordinate `u`:
 * - `u = 0f`: sharp edge (`0.dp` blur)
 * - `u = 1f`: start of the full-strength blur plateau (`maxBlurRadius`)
 * - `u > 1f`: solid full-blur body (only the topmost layer with [coversSolidBody] = true remains opaque)
 *
 * Follows the 4-stop overlapping trapezoidal window `[index, index + 1, index + 2, index + 3] / (layers + 1)`
 * with alpha stops `[0, 1, 1, 0]` so consecutive blur radii blend with zero visible banding or seams.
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
    /**
     * Evaluates this layer's linear trapezoidal mask alpha at normalized feather coordinate [u].
     */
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
 * (index 0, closest to the unblurred 0dp boundary) to strongest blur (index `L - 1`, `maxBlurRadius`).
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
 * Ultra-lightweight AGSL linear trapezoidal alpha mask chained directly onto Backdrop's GPU
 * `BlurEffect` via `RenderEffect.createChainEffect` on API 33+.
 *
 * Eliminates the extra `CompositingStrategy.Offscreen` FBO per layer while keeping 100% genuine
 * GPU Gaussian blur on the sampled background content.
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

private const val ProgressiveAlphaMaskShaderKey = "AlphaMask"

/**
 * Shared uniform Gaussian frosted glass Modifier used identically by BOTH the Schedule top bar
 * and the Schedule sticky weekday date bar:
 * - Pure `TileMode.Clamp` Gaussian blur as the first effect (`padding = 0f`) -> zero bright/white edges.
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
 * General-purpose multi-layer Progressive Backdrop Blur component for Jetpack Compose.
 *
 * Ported from the overlapping multi-layer linear mask principle (`ui.wzx.wang/progressive-blur`)
 * using Kyant Backdrop 2.0.2 real background sampling + GPU Gaussian `blur()`:
 * - Never intercepts touch/scroll events (pure visual overlay).
 * - Hidden from accessibility semantics (`clearAndSetSemantics`).
 * - Caches layer specs, brushes, and compiled RuntimeShader across frames for smooth 60/120fps scrolling.
 * - Intermediate feather layers are tightly bounded to the feather band + blur kernel margin to
 *   minimize GPU overdraw without introducing top/bottom clamping seams.
 * - Gracefully falls back on API 31–32 (`Offscreen` + `BlendMode.DstIn` over real Backdrop `blur()`)
 *   and API < 31 (multi-stop translucent surface gradient).
 */
@Composable
fun ProgressiveBackdropBlur(
    backdrop: Backdrop,
    config: ProgressiveBlurConfig,
    modifier: Modifier = Modifier,
    fallbackSurfaceColor: Color = MiuixTheme.colorScheme.surface
) {
    val layerSpecs = remember(config.effectiveLayerCount, config.effectiveMaxBlurRadius) {
        computeProgressiveBlurLayers(config)
    }

    BoxWithConstraints(
        modifier = modifier.clearAndSetSemantics {}
    ) {
        val totalWidthDp = maxWidth
        val totalHeightDp = maxHeight
        val isVertical = config.direction == ProgressiveBlurDirection.Top ||
            config.direction == ProgressiveBlurDirection.Bottom
        val axisTotalDp = if (isVertical) totalHeightDp else totalWidthDp
        val effectiveFeatherDp = (config.featherDistance ?: axisTotalDp).coerceIn(1.dp, axisTotalDp.coerceAtLeast(1.dp))

        if (isRenderEffectSupported() && config.effectiveMaxBlurRadius > 0.dp) {
            layerSpecs.forEach { spec ->
                ProgressiveBlurLayer(
                    backdrop = backdrop,
                    spec = spec,
                    direction = config.direction,
                    totalWidthDp = totalWidthDp,
                    totalHeightDp = totalHeightDp,
                    featherDistanceDp = effectiveFeatherDp
                )
            }

            // Optional whisper-thin translucent veil (strictly transparent when maxTintAlpha <= 0f)
            if (config.tintColor.alpha > 0f && config.maxTintAlpha > 0.001f) {
                ProgressiveTintOverlay(
                    direction = config.direction,
                    axisTotalDp = axisTotalDp,
                    featherDistanceDp = effectiveFeatherDp,
                    tintColor = config.tintColor,
                    maxTintAlpha = config.maxTintAlpha.coerceIn(0f, 1f)
                )
            }
        } else {
            // Graceful API < 31 fallback (never leaves blank background or crashes)
            val fallbackBase = if (config.tintColor.alpha > 0f) config.tintColor else fallbackSurfaceColor
            val fallbackAlpha = if (config.maxTintAlpha > 0.01f) {
                (config.maxTintAlpha + 0.55f).coerceAtMost(0.86f)
            } else {
                0.76f
            }
            ProgressiveTintOverlay(
                direction = config.direction,
                axisTotalDp = axisTotalDp,
                featherDistanceDp = effectiveFeatherDp,
                tintColor = fallbackBase,
                maxTintAlpha = fallbackAlpha
            )
        }
    }
}

/**
 * Renders a single masked Backdrop Gaussian blur layer within [ProgressiveBackdropBlur].
 *
 * - Samples real page content from [backdrop] and applies `blur(spec.blurRadius, TileMode.Clamp)`.
 * - Masks the blurred pixels using the 4-stop overlapping trapezoidal window `[stop0, stop1, stop2, stop3]`.
 * - Intermediate layers (`!coversSolidBody`) crop their drawing bounds to the feather region plus a
 *   `blurRadius + 2.dp` sampling margin so Gaussian kernels sample real pixels without edge clamping
 *   while avoiding full-header GPU overdraw.
 */
@Composable
fun ProgressiveBlurLayer(
    backdrop: Backdrop,
    spec: ProgressiveBlurLayerSpec,
    direction: ProgressiveBlurDirection,
    totalWidthDp: Dp,
    totalHeightDp: Dp,
    featherDistanceDp: Dp,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { spec.blurRadius.toPx() }
    if (radiusPx <= 0.1f) return

    val featherPx = with(density) { featherDistanceDp.toPx().coerceAtLeast(1f) }
    val sampleMarginDp = spec.blurRadius + 2.dp

    // Tightly bound intermediate feather layers (only the max-blur top layer spans the entire body)
    val layerModifier = when (direction) {
        ProgressiveBlurDirection.Top -> {
            if (spec.coversSolidBody) {
                modifier.fillMaxSize()
            } else {
                val topOffset = (totalHeightDp - featherDistanceDp - sampleMarginDp).coerceAtLeast(0.dp)
                val layerHeight = (totalHeightDp - topOffset).coerceAtLeast(1.dp)
                modifier
                    .fillMaxWidth()
                    .height(layerHeight)
                    .offset(y = topOffset)
            }
        }

        ProgressiveBlurDirection.Bottom -> {
            if (spec.coversSolidBody) {
                modifier.fillMaxSize()
            } else {
                val layerHeight = (featherDistanceDp + sampleMarginDp).coerceAtMost(totalHeightDp).coerceAtLeast(1.dp)
                modifier
                    .fillMaxWidth()
                    .height(layerHeight)
            }
        }

        ProgressiveBlurDirection.Left -> {
            if (spec.coversSolidBody) {
                modifier.fillMaxSize()
            } else {
                val leftOffset = (totalWidthDp - featherDistanceDp - sampleMarginDp).coerceAtLeast(0.dp)
                val layerWidth = (totalWidthDp - leftOffset).coerceAtLeast(1.dp)
                modifier
                    .fillMaxHeight()
                    .width(layerWidth)
                    .offset(x = leftOffset)
            }
        }

        ProgressiveBlurDirection.Right -> {
            if (spec.coversSolidBody) {
                modifier.fillMaxSize()
            } else {
                val layerWidth = (featherDistanceDp + sampleMarginDp).coerceAtMost(totalWidthDp).coerceAtLeast(1.dp)
                modifier
                    .fillMaxHeight()
                    .width(layerWidth)
            }
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()) {
        val axisMode = when (direction) {
            ProgressiveBlurDirection.Top -> 0f
            ProgressiveBlurDirection.Bottom -> 1f
            ProgressiveBlurDirection.Left -> 2f
            ProgressiveBlurDirection.Right -> 3f
        }
        val coversBodyFloat = if (spec.coversSolidBody) 1f else 0f

        Box(
            modifier = layerModifier.drawPlainBackdrop(
                backdrop = backdrop,
                shape = { RectangleShape },
                effects = {
                    blur(radiusPx, TileMode.Clamp)
                    val featherZeroPx = when (direction) {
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
                        setFloatUniform("featherLenPx", featherPx)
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
            )
        )
    } else {
        // API 31–32 path: real Backdrop BlurEffect + cached DstIn linear gradient mask
        val layerAxisPx = with(density) {
            when (direction) {
                ProgressiveBlurDirection.Top -> {
                    if (spec.coversSolidBody) totalHeightDp.toPx()
                    else (totalHeightDp - (totalHeightDp - featherDistanceDp - sampleMarginDp).coerceAtLeast(0.dp)).toPx()
                }

                ProgressiveBlurDirection.Bottom -> {
                    if (spec.coversSolidBody) totalHeightDp.toPx()
                    else (featherDistanceDp + sampleMarginDp).coerceAtMost(totalHeightDp).toPx()
                }

                ProgressiveBlurDirection.Left -> {
                    if (spec.coversSolidBody) totalWidthDp.toPx()
                    else (totalWidthDp - (totalWidthDp - featherDistanceDp - sampleMarginDp).coerceAtLeast(0.dp)).toPx()
                }

                ProgressiveBlurDirection.Right -> {
                    if (spec.coversSolidBody) totalWidthDp.toPx()
                    else (featherDistanceDp + sampleMarginDp).coerceAtMost(totalWidthDp).toPx()
                }
            }.coerceAtLeast(1f)
        }

        val maskBrush = remember(spec, direction, layerAxisPx, featherPx) {
            buildLayerDstInMaskBrush(
                spec = spec,
                direction = direction,
                layerAxisPx = layerAxisPx,
                featherPx = featherPx
            )
        }

        Box(
            modifier = layerModifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                }
                .drawPlainBackdrop(
                    backdrop = backdrop,
                    shape = { RectangleShape },
                    effects = {
                        blur(radiusPx, TileMode.Clamp)
                    }
                )
        )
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

    // Map normalized feather coordinate u in [0, 1] to local layer fraction [0, 1]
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
    axisTotalDp: Dp,
    featherDistanceDp: Dp,
    tintColor: Color,
    maxTintAlpha: Float
) {
    val featherFraction = (featherDistanceDp.value / axisTotalDp.value.coerceAtLeast(1f)).coerceIn(0.01f, 1f)
    val bodyEnd = (1f - featherFraction).coerceIn(0f, 0.99f)
    val brush = remember(direction, bodyEnd, tintColor, maxTintAlpha) {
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
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(brush)
    )
}

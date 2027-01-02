package com.zhixu.app.ui.adaptive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.isRuntimeShaderSupported
import com.kyant.shapes.Capsule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Pure GPU layer transform computed from Kyant0/AndroidLiquidGlass press & drag physics.
 */
@Immutable
data class LiquidTouchTransform(
    val scaleX: Float,
    val scaleY: Float,
    val translationX: Float,
    val translationY: Float
)

/**
 * Deterministic physics math modeled directly after Kyant0/AndroidLiquidGlass `LiquidButton`:
 * - Spring press swell (`lerp(1f, 1f + 4dp / height, pressProgress)`), clamped for very small/large surfaces.
 * - Rubber-band directional drag translation via `maxOffset * tanh(0.05 * delta / maxOffset)`.
 * - Anisotropic directional stretch along the finger pull axis.
 */
object LiquidTouchFeedbackMath {
    const val PRESS_BOOST_DP: Float = 4f
    const val MIN_SCALE_BOOST: Float = 0.018f
    const val MAX_SCALE_BOOST: Float = 0.115f
    const val DRAG_DAMPING_FACTOR: Float = 0.05f

    fun computeTransform(
        pressProgress: Float,
        dragOffsetX: Float,
        dragOffsetY: Float,
        widthPx: Float,
        heightPx: Float,
        density: Float,
        intensity: Float = 1f
    ): LiquidTouchTransform {
        val safeIntensity = intensity.coerceIn(0f, 1.5f)
        val p = pressProgress.coerceIn(0f, 1.25f)
        if (safeIntensity <= 0f || (p <= 0.0005f && abs(dragOffsetX) <= 0.01f && abs(dragOffsetY) <= 0.01f)) {
            return LiquidTouchTransform(1f, 1f, 0f, 0f)
        }

        val safeW = widthPx.coerceAtLeast(1f)
        val safeH = heightPx.coerceAtLeast(1f)
        val safeDensity = density.coerceAtLeast(0.5f)
        val minDim = minOf(safeW, safeH)
        val maxDim = maxOf(safeW, safeH)

        val boostFraction = ((PRESS_BOOST_DP * safeDensity) / safeH)
            .coerceIn(MIN_SCALE_BOOST, MAX_SCALE_BOOST) * safeIntensity
        val baseScale = lerp(1f, 1f + boostFraction, p)

        val tx = minDim * tanh(DRAG_DAMPING_FACTOR * dragOffsetX / minDim) * safeIntensity
        val ty = minDim * tanh(DRAG_DAMPING_FACTOR * dragOffsetY / minDim) * safeIntensity

        val offsetAngle = atan2(dragOffsetY, dragOffsetX)
        val dragScaleX = boostFraction *
            abs(cos(offsetAngle) * dragOffsetX / maxDim).coerceAtMost(1f) *
            (safeW / safeH).fastCoerceAtMost(1f)
        val dragScaleY = boostFraction *
            abs(sin(offsetAngle) * dragOffsetY / maxDim).coerceAtMost(1f) *
            (safeH / safeW).fastCoerceAtMost(1f)

        return LiquidTouchTransform(
            scaleX = baseScale + dragScaleX,
            scaleY = baseScale + dragScaleY,
            translationX = tx,
            translationY = ty
        )
    }
}

/**
 * Stateful interactive touch highlight & spring driver modeled after Kyant0/AndroidLiquidGlass
 * `InteractiveHighlight`, adapted with a passive Initial/Final pointer observer so it never
 * steals taps from Glasmio buttons or blocks parent LazyColumn scrolling.
 */
internal class PassiveLiquidTouchFeedback(
    private val scope: CoroutineScope
) {
    private val pressSpec = spring(dampingRatio = 0.5f, stiffness = 300f, visibilityThreshold = 0.001f)
    private val positionSpec = spring(dampingRatio = 0.5f, stiffness = 300f, visibilityThreshold = Offset.VisibilityThreshold)

    private val pressAnim = Animatable(0f, 0.001f)
    private val positionAnim = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)
    private var startPosition = Offset.Zero

    val pressProgress: Float get() = pressAnim.value
    val dragOffset: Offset get() = positionAnim.value - startPosition
    val touchPosition: Offset get() = positionAnim.value

    private val shader = if (isRuntimeShaderSupported()) {
        RuntimeShader(
            """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.45, dist);
    return color * intensity;
}"""
        )
    } else {
        null
    }

    fun onPressDown(downPosition: Offset) {
        startPosition = downPosition
        scope.launch {
            launch { pressAnim.animateTo(1f, pressSpec) }
            launch { positionAnim.snapTo(downPosition) }
        }
    }

    fun onDragMove(currentPosition: Offset) {
        scope.launch {
            positionAnim.snapTo(currentPosition)
        }
    }

    fun onReleaseOrCancel() {
        scope.launch {
            launch { pressAnim.animateTo(0f, pressSpec) }
            launch { positionAnim.animateTo(startPosition, positionSpec) }
        }
    }

    fun drawSpecularHighlight(
        drawScope: androidx.compose.ui.graphics.drawscope.ContentDrawScope,
        shape: Shape,
        intensity: Float
    ) = with(drawScope) {
        drawContent()
        val progress = (pressAnim.value * intensity).coerceIn(0f, 1.2f)
        if (progress <= 0.001f) return@with

        val outlinePath = Path().apply {
            when (val outline = shape.createOutline(size, layoutDirection, this@with)) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
        }
        clipPath(outlinePath) {
            if (shader != null) {
                drawRect(
                    color = Color.White.copy(alpha = 0.09f * progress),
                    blendMode = BlendMode.Plus
                )
                shader.apply {
                    setFloatUniform("size", size.width, size.height)
                    setColorUniform("color", Color.White.copy(alpha = 0.18f * progress))
                    setFloatUniform("radius", size.minDimension * 1.6f)
                    setFloatUniform(
                        "position",
                        touchPosition.x.fastCoerceIn(0f, size.width),
                        touchPosition.y.fastCoerceIn(0f, size.height)
                    )
                }
                drawRect(
                    brush = ShaderBrush(shader.asComposeShader()),
                    blendMode = BlendMode.Plus
                )
            } else {
                drawRect(
                    color = Color.White.copy(alpha = 0.22f * progress),
                    blendMode = BlendMode.Plus
                )
            }
        }
    }
}

/**
 * Adds Kyant0/AndroidLiquidGlass-style interactive touch feedback to any Glasmio button,
 * icon button, or interactive card:
 * - Spring jelly press expansion + rubber-band directional drag stretch (GPU `graphicsLayer` only)
 * - Touch-point radial specular highlight glow clipped strictly to [shape]
 * - Non-consuming passive pointer observation so Glasmio's internal `onClick` and parent
 *   scroll containers remain 100% responsive.
 */
fun Modifier.liquidGlassButtonFeedback(
    enabled: Boolean = true,
    shape: Shape = Capsule(),
    intensity: Float = 1f
): Modifier {
    if (!enabled || intensity <= 0f) return this
    return composed {
        val scope = rememberCoroutineScope()
        val feedback = remember(scope) { PassiveLiquidTouchFeedback(scope) }

        this
            .graphicsLayer {
                val offset = feedback.dragOffset
                val t = LiquidTouchFeedbackMath.computeTransform(
                    pressProgress = feedback.pressProgress,
                    dragOffsetX = offset.x,
                    dragOffsetY = offset.y,
                    widthPx = size.width,
                    heightPx = size.height,
                    density = density,
                    intensity = intensity
                )
                scaleX = t.scaleX
                scaleY = t.scaleY
                translationX = t.translationX
                translationY = t.translationY
            }
            .drawWithContent {
                feedback.drawSpecularHighlight(
                    drawScope = this,
                    shape = shape,
                    intensity = intensity
                )
            }
            .pointerInput(feedback, enabled) {
                val cancelSlop = viewConfiguration.touchSlop * 2.5f
                awaitPointerEventScope {
                    while (true) {
                        val firstEvent = awaitPointerEvent(PointerEventPass.Initial)
                        val down = firstEvent.changes.fastFirstOrNull { it.pressed && !it.previousPressed }
                            ?: continue
                        val pointerId = down.id
                        val downPos = down.position
                        feedback.onPressDown(downPos)

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            val change = event.changes.fastFirstOrNull { it.id == pointerId }
                            if (change == null || !change.pressed || change.changedToUpIgnoreConsumed()) {
                                feedback.onReleaseOrCancel()
                                break
                            }
                            val delta = change.position - downPos
                            if (change.isConsumed && change.positionChange() != Offset.Zero && delta.getDistance() > cancelSlop) {
                                // A parent scrollable container took over the gesture; spring back cleanly.
                                feedback.onReleaseOrCancel()
                                break
                            }
                            feedback.onDragMove(change.position)
                        }
                    }
                }
            }
    }
}

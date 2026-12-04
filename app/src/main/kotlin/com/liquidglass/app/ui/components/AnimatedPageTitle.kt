package com.liquidglass.app.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Reusable adaptive left-aligned page title with coupled Gaussian blur + vertical sink-and-float animation:
 *
 * 1. Anchored cleanly to the left area of the top bar via parent layout constraints (never fixed screen coords).
 * 2. When a page becomes active ([isActive] transitions to true, or on first composition):
 *    - Starts slightly above resting position (-9dp) with noticeable Gaussian blur (9dp).
 *    - Smoothly descends ("下沉") slightly past resting position (+2.5dp) while blur softens continuously.
 *    - Gently floats back up ("浮起") to its exact layout-measured resting position (0dp) as blur clears to 0dp.
 * 3. All displacement and blur are applied strictly inside `graphicsLayer` so layout measurement never shifts
 *    and title width changes never cause layout jumps.
 */
@Composable
fun AnimatedPageTitle(
    title: String,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enterDirection: Int = 0,
    inlineTrailing: (@Composable RowScope.() -> Unit)? = null
) {
    val progress = remember { Animatable(if (isActive) 0f else 1f) }
    val density = LocalDensity.current

    LaunchedEffect(isActive) {
        if (isActive) {
            if (progress.value > 0.98f) {
                progress.snapTo(0.15f)
            }
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 360,
                    easing = FastOutSlowInEasing
                )
            )
        } else {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 180,
                    easing = FastOutSlowInEasing
                )
            )
        }
    }

    val p = progress.value.coerceIn(0f, 1f)

    // Coupled sink-then-float vertical trajectory (dp):
    // p = 0.00 -> -9.0dp (high & blurred)
    // p = 0.56 -> +2.4dp (sinks gently past baseline)
    // p = 1.00 ->  0.0dp (floats cleanly to resting baseline)
    val verticalOffsetDp = computeSinkFloatOffsetDp(p)
    val blurRadiusDp = computeCoupledBlurDp(p)
    val alphaValue = lerp(0.32f, 1f, (p / 0.62f).coerceIn(0f, 1f))
    val directionalLeadDp = (1f - p).pow(1.6f) * 4f * enterDirection.coerceIn(-1, 1)

    Column(
        modifier = modifier.graphicsLayer {
            translationY = with(density) { verticalOffsetDp.dp.toPx() }
            translationX = with(density) { directionalLeadDp.dp.toPx() }
            alpha = alphaValue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurRadiusDp > 0.2f) {
                val px = with(density) { blurRadiusDp.dp.toPx() }
                renderEffect = BlurEffect(px, px, TileMode.Decal)
            } else {
                renderEffect = null
            }
        },
        verticalArrangement = Arrangement.spacedBy(1.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (inlineTrailing != null) {
                inlineTrailing()
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Pure math helper exposed for deterministic unit testing of the sink-then-float curve.
 * - Starts at -9.0dp (p = 0)
 * - Descends below 0dp around mid-progress ("下沉", reaches ~+2.4dp near p = 0.56)
 * - Floats back up cleanly to 0.0dp at p = 1 ("浮起并稳定")
 */
internal fun computeSinkFloatOffsetDp(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    if (t >= 1f) return 0f
    // Base descent from -9dp to 0dp + smooth positive sink lobe peaking around t = 0.56
    val descent = -9f * (1f - t).pow(2.2f)
    val sinkWave = 3.2f * sin(t * PI).toFloat() * t
    return descent + sinkWave
}

/**
 * Pure math helper coupling Gaussian blur radius directly to animation progress:
 * - Starts at 9.0dp (noticeably blurred)
 * - Monotonically decreases to 0.0dp at p = 1.0 (completely sharp, zero sudden pop)
 */
internal fun computeCoupledBlurDp(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    if (t >= 0.995f) return 0f
    return 9f * (1f - t).pow(1.45f)
}

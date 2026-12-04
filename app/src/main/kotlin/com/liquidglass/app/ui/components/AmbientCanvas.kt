package com.liquidglass.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.liquidglass.app.core.AmbientStyle
import com.liquidglass.app.ui.theme.LiquidGlassTheme

private data class AmbientPalette(
    val baseTop: Color,
    val baseBottom: Color,
    val orb1: Color,
    val orb2: Color,
    val orb3: Color,
    val ribbon: Color
)

private fun paletteFor(style: AmbientStyle, isLight: Boolean): AmbientPalette {
    return when (style) {
        AmbientStyle.Aurora -> if (isLight) {
            AmbientPalette(
                baseTop = Color(0xFFEAF2FF),
                baseBottom = Color(0xFFF6ECFF),
                orb1 = Color(0xFF4CA8FF).copy(alpha = 0.50f),
                orb2 = Color(0xFFFF66B2).copy(alpha = 0.36f),
                orb3 = Color(0xFF39D8C8).copy(alpha = 0.42f),
                ribbon = Color(0xFF5A7CFF).copy(alpha = 0.22f)
            )
        } else {
            AmbientPalette(
                baseTop = Color(0xFF0A1124),
                baseBottom = Color(0xFF140D26),
                orb1 = Color(0xFF1B76FF).copy(alpha = 0.56f),
                orb2 = Color(0xFFE0388C).copy(alpha = 0.42f),
                orb3 = Color(0xFF00C2B8).copy(alpha = 0.38f),
                ribbon = Color(0xFF6B8AFF).copy(alpha = 0.28f)
            )
        }

        AmbientStyle.Ocean -> if (isLight) {
            AmbientPalette(
                baseTop = Color(0xFFE3F4FF),
                baseBottom = Color(0xFFECF8F6),
                orb1 = Color(0xFF0090FF).copy(alpha = 0.44f),
                orb2 = Color(0xFF00D0C8).copy(alpha = 0.42f),
                orb3 = Color(0xFF5865F2).copy(alpha = 0.32f),
                ribbon = Color(0xFF00A8E8).copy(alpha = 0.22f)
            )
        } else {
            AmbientPalette(
                baseTop = Color(0xFF061626),
                baseBottom = Color(0xFF091F2C),
                orb1 = Color(0xFF0084FF).copy(alpha = 0.52f),
                orb2 = Color(0xFF00C8BE).copy(alpha = 0.44f),
                orb3 = Color(0xFF4252E8).copy(alpha = 0.38f),
                ribbon = Color(0xFF2CC8FF).copy(alpha = 0.26f)
            )
        }

        AmbientStyle.Sunset -> if (isLight) {
            AmbientPalette(
                baseTop = Color(0xFFFFF1E6),
                baseBottom = Color(0xFFF3EBFF),
                orb1 = Color(0xFFFF8C38).copy(alpha = 0.48f),
                orb2 = Color(0xFFFF4081).copy(alpha = 0.38f),
                orb3 = Color(0xFF7C4DFF).copy(alpha = 0.36f),
                ribbon = Color(0xFFFF7043).copy(alpha = 0.20f)
            )
        } else {
            AmbientPalette(
                baseTop = Color(0xFF1E1019),
                baseBottom = Color(0xFF100E24),
                orb1 = Color(0xFFFF6E2E).copy(alpha = 0.50f),
                orb2 = Color(0xFFD92672).copy(alpha = 0.42f),
                orb3 = Color(0xFF6A3BFF).copy(alpha = 0.44f),
                ribbon = Color(0xFFFF965A).copy(alpha = 0.24f)
            )
        }

        AmbientStyle.Graphite -> if (isLight) {
            AmbientPalette(
                baseTop = Color(0xFFECEFF4),
                baseBottom = Color(0xFFE2E7F0),
                orb1 = Color(0xFF7B93B8).copy(alpha = 0.40f),
                orb2 = Color(0xFF9AA8C4).copy(alpha = 0.36f),
                orb3 = Color(0xFF5D8AA8).copy(alpha = 0.32f),
                ribbon = Color(0xFF4E6280).copy(alpha = 0.16f)
            )
        } else {
            AmbientPalette(
                baseTop = Color(0xFF0C0F16),
                baseBottom = Color(0xFF121722),
                orb1 = Color(0xFF3E567D).copy(alpha = 0.44f),
                orb2 = Color(0xFF2D4363).copy(alpha = 0.42f),
                orb3 = Color(0xFF536B94).copy(alpha = 0.34f),
                ribbon = Color(0xFF8AA4CC).copy(alpha = 0.18f)
            )
        }
    }
}

/**
 * High-detail layered ambient canvas behind pages so Liquid Glass lens refraction,
 * chromatic aberration, and progressive Gaussian blur always have vivid optical structure to refract.
 */
@Composable
fun AmbientCanvas(
    style: AmbientStyle,
    modifier: Modifier = Modifier
) {
    val isLight = LiquidGlassTheme.colors.isLight
    val target = paletteFor(style, isLight)

    val baseTop by animateColorAsState(target.baseTop, tween(600), label = "baseTop")
    val baseBottom by animateColorAsState(target.baseBottom, tween(600), label = "baseBottom")
    val orb1 by animateColorAsState(target.orb1, tween(600), label = "orb1")
    val orb2 by animateColorAsState(target.orb2, tween(600), label = "orb2")
    val orb3 by animateColorAsState(target.orb3, tween(600), label = "orb3")
    val ribbon by animateColorAsState(target.ribbon, tween(600), label = "ribbon")

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(baseTop, baseBottom)
            )
        )

        // Three overlapping luminous radial orbs
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb1, Color.Transparent),
                center = Offset(w * 0.18f, h * 0.16f),
                radius = w * 0.78f
            ),
            center = Offset(w * 0.18f, h * 0.16f),
            radius = w * 0.78f
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb2, Color.Transparent),
                center = Offset(w * 0.88f, h * 0.42f),
                radius = w * 0.72f
            ),
            center = Offset(w * 0.88f, h * 0.42f),
            radius = w * 0.72f
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb3, Color.Transparent),
                center = Offset(w * 0.30f, h * 0.84f),
                radius = w * 0.82f
            ),
            center = Offset(w * 0.30f, h * 0.84f),
            radius = w * 0.82f
        )

        // Subtle sweeping optical ribbon curves that bend visibly through Liquid Glass lens edges
        val path1 = Path().apply {
            moveTo(-w * 0.1f, h * 0.24f)
            cubicTo(w * 0.25f, h * 0.12f, w * 0.65f, h * 0.36f, w * 1.1f, h * 0.22f)
        }
        drawPath(
            path = path1,
            brush = Brush.horizontalGradient(listOf(Color.Transparent, ribbon, Color.Transparent)),
            style = Stroke(width = w * 0.12f, cap = StrokeCap.Round)
        )

        val path2 = Path().apply {
            moveTo(-w * 0.1f, h * 0.74f)
            cubicTo(w * 0.35f, h * 0.60f, w * 0.70f, h * 0.86f, w * 1.1f, h * 0.70f)
        }
        drawPath(
            path = path2,
            brush = Brush.horizontalGradient(listOf(Color.Transparent, ribbon.copy(alpha = ribbon.alpha * 0.85f), Color.Transparent)),
            style = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
        )
    }
}

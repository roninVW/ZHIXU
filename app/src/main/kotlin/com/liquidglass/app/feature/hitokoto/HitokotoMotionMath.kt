package com.liquidglass.app.feature.hitokoto

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure deterministic motion math for Hitokoto (一言):
 * 1. Water-surface emerge & sink (`computeWaterSurfaceMotion`)
 * 2. Weightless character floating (`computeCharacterFloatOffsetDp`)
 * 3. 10-second idle title takeover coordination (`computeIdleTakeoverMotion`)
 */
object HitokotoMotionMath {

    /** Natural organic deceleration curve for emerging out of water and idle expansion. */
    val EmergeEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

    /** Smooth gentle acceleration curve for sinking beneath water. */
    val SinkEasing = CubicBezierEasing(0.42f, 0.0f, 0.58f, 1.0f)

    /** Idle wait threshold before Hitokoto expands to take over the page title (~10 seconds). */
    const val IDLE_TAKEOVER_DELAY_MS = 10_000L

    /** Compact top Hitokoto strip height (dp) when master switch is enabled. */
    const val COMPACT_STRIP_HEIGHT_DP = 24f

    @Immutable
    data class WaterSurfaceState(
        val offsetYDp: Float,
        val blurDp: Float,
        val alpha: Float
    )

    /**
     * Drives vertical emergence, Gaussian blur dissipation, and opacity from ONE unified `progress`:
     * - `progress = 0f`: submerged below resting baseline (`offsetYDp = +travelDp`, `blurDp = maxBlurDp`, `alpha = 0f`).
     * - `progress = 1f`: crystal clear at resting surface (`offsetYDp = 0f`, `blurDp = 0f`, `alpha = 1f`).
     */
    fun computeWaterSurfaceMotion(
        progress: Float,
        waterEffectEnabled: Boolean = true,
        travelDp: Float = 11f,
        maxBlurDp: Float = 7.5f
    ): WaterSurfaceState {
        val p = progress.coerceIn(0f, 1f)
        if (!waterEffectEnabled) {
            return WaterSurfaceState(
                offsetYDp = 0f,
                blurDp = 0f,
                alpha = p
            )
        }
        val offsetY = (1f - p) * travelDp
        val blur = (1f - p).pow(1.15f) * maxBlurDp
        val alpha = p.pow(0.85f)
        return WaterSurfaceState(
            offsetYDp = offsetY,
            blurDp = blur,
            alpha = alpha
        )
    }

    /**
     * Computes gentle, phase-shifted vertical float offset (dp) for character [charIndex] driven by
     * ONE shared continuous [phaseRad] clock (never creating per-character coroutines).
     */
    fun computeCharacterFloatOffsetDp(
        charIndex: Int,
        phaseRad: Float,
        amplitudeDp: Float = 1.45f
    ): Float {
        // Golden-ratio-like phase offset prevents mechanical synchronized bounce across neighbors
        val shifted = phaseRad + charIndex * 0.62f
        val primary = sin(shifted.toDouble()).toFloat()
        val harmonic = 0.22f * sin(shifted * 0.5 + PI / 3.0).toFloat()
        return (primary + harmonic) * amplitudeDp
    }

    @Immutable
    data class IdleTakeoverState(
        val easedProgress: Float,
        val originalTitleAlpha: Float,
        val originalTitleBlurDp: Float,
        val hitokotoOffsetYDp: Float,
        val hitokotoFontSizeSp: Float,
        val hitokotoLineHeightSp: Float,
        val attributionAlpha: Float,
        val compactStripAlpha: Float
    )

    /**
     * Coordinates original page title blur-out and Hitokoto smooth enlargement + migration into the
     * exact page title slot from ONE shared `progress in [0f..1f]`.
     *
     * Visual anti-overlap guarantee:
     * - Original title fades & blurs out cleanly over `p in [0.00..0.52]` (`alpha = 0` by `p = 0.52`).
     * - Hitokoto expands smoothly from `(compactYDp, 12.5sp)` down to `(expandedTitleYDp, 21.5sp)`
     *   across the full `p in [0..1]`, and attribution fades in smoothly after `p = 0.62`.
     */
    fun computeIdleTakeoverMotion(
        progress: Float,
        compactYDp: Float,
        expandedTitleYDp: Float,
        compactFontSp: Float = 12.5f,
        expandedFontSp: Float = 21.5f
    ): IdleTakeoverState {
        val p = progress.coerceIn(0f, 1f)
        val eased = EmergeEasing.transform(p)

        // Original title blurs & dissolves early so Hitokoto and title never visually collide
        val titleFadePhase = (p / 0.52f).coerceIn(0f, 1f)
        val originalTitleAlpha = (1f - titleFadePhase).pow(1.25f)
        val originalTitleBlurDp = (p / 0.62f).coerceIn(0f, 1f) * 10.5f

        val yDp = lerp(compactYDp, expandedTitleYDp, eased)
        val fontSp = lerp(compactFontSp, expandedFontSp, eased)
        val lineHeightSp = lerp(17f, 29f, eased)
        val attrAlpha = ((p - 0.62f) / 0.38f).coerceIn(0f, 1f)

        return IdleTakeoverState(
            easedProgress = eased,
            originalTitleAlpha = originalTitleAlpha,
            originalTitleBlurDp = originalTitleBlurDp,
            hitokotoOffsetYDp = yDp,
            hitokotoFontSizeSp = fontSp,
            hitokotoLineHeightSp = lineHeightSp,
            attributionAlpha = attrAlpha,
            compactStripAlpha = 1f - eased
        )
    }
}

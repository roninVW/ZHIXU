package com.zhixu.app.feature.hitokoto

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.lerp
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * Independent, per-character randomized floating parameters.
 * Generated ONCE per quote display from a deterministic quote seed so:
 * - Parameters NEVER re-randomize across Compose recompositions.
 * - Switching to a new quote regenerates a completely fresh random parameter set.
 * - Neighboring characters move along distinct directions, durations, speeds, delays, and trajectories
 *   (completely eliminating synchronized wave bounce).
 */
@Immutable
data class CharacterMotionProfile(
    val directionSign: Float,     // +1f or -1f initial primary motion sense
    val directionAngleRad: Float, // Primary drift angle (biased gently around vertical)
    val amplitudeYDp: Float,      // Independent vertical float amplitude (dp)
    val amplitudeXDp: Float,      // Independent restrained horizontal float amplitude (dp)
    val durationSec: Float,       // Independent cycle period (2.4s .. 5.8s)
    val initialDelaySec: Float,   // Independent initial offset in seconds
    val speedMultiplier: Float,   // Independent velocity scale (0.72 .. 1.38)
    val trajectoryType: Int,      // 0 = Asymmetric harmonic, 1 = Organic Lissajous, 2 = Multi-waypoint cubic wander
    val easeExponent: Float,      // Nonlinear easing shaping (0.78 .. 1.38)
    val wpY0: Float,
    val wpY1: Float,
    val wpY2: Float,
    val wpY3: Float,
    val wpX0: Float,
    val wpX1: Float,
    val wpX2: Float,
    val wpX3: Float
)

/**
 * Per-character randomized parameters for the 「击散重组」 (Shatter & Reassemble) transition.
 * Generated deterministically per quote/transition so recompositions never re-roll mid-animation
 * while adjacent characters receive visibly distinct stagger delays, tilt angles, and drop distances.
 */
@Immutable
data class CharacterShatterProfile(
    val exitDelayFraction: Float,   // 0.00..0.34 staggered onset during exit
    val exitTiltDeg: Float,         // +-8..+-28 deg random impact tilt
    val exitDropDp: Float,          // 20..46 dp downward fall distance
    val exitDriftXDp: Float,        // -10..+10 dp subtle horizontal scatter
    val exitPeakBlurDp: Float,      // 5.5..8.5 dp progressive exit blur
    val exitBlurBucket: Int,        // 0..2 staggered GPU blur layer bucket
    val enterDelayFraction: Float,  // 0.00..0.32 staggered onset during reassembly
    val enterStartTiltDeg: Float,   // +-5..+-18 deg initial tilt before settling
    val enterStartOffsetXDp: Float, // -6.5..+6.5 dp initial horizontal misalignment
    val enterStartOffsetYDp: Float, // -10..+14 dp initial vertical misalignment
    val enterStartBlurDp: Float,    // 5.5..8.0 dp initial enter blur
    val enterBlurBucket: Int        // 0..2 staggered GPU blur layer bucket
)

/**
 * Evaluated per-glyph transform for one frame of 「击散重组」.
 */
@Immutable
data class GlyphShatterTransform(
    val offsetXDp: Float,
    val offsetYDp: Float,
    val rotationDeg: Float,
    val blurDp: Float,
    val alpha: Float
)

/**
 * Pure, allocation-free motion math for Hitokoto (一言):
 * 1. Water-surface emerge & sink (`computeWaterSurfaceMotion`, with blur quantization)
 * 2. Shatter & reassemble per-character exit/enter (`generateShatterProfiles` + `evaluateShatterExit` / `evaluateShatterEnter`)
 * 3. Independent per-character randomized floating (`generateCharacterProfiles` + `evaluateFloatXDp` / `evaluateFloatYDp`)
 * 4. 10-second idle title takeover coordination (`computeIdleTakeoverMotion`)
 */
object HitokotoMotionMath {

    /** Natural organic deceleration curve for emerging out of water and idle expansion. */
    val EmergeEasing = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

    /** Smooth gentle acceleration curve for sinking beneath water. */
    val SinkEasing = CubicBezierEasing(0.42f, 0.0f, 0.58f, 1.0f)

    /** Duration (ms) for 「击散重组」 old-quote shatter exit. */
    const val SHATTER_EXIT_DURATION_MS = 620

    /** Duration (ms) for 「击散重组」 new-quote blur-to-clear reassembly. */
    const val SHATTER_ENTER_DURATION_MS = 680

    /** Number of staggered GPU blur buckets used during shatter transitions (bounds RenderEffect cost). */
    const val SHATTER_BLUR_BUCKET_COUNT = 3

    /** Idle wait threshold before Hitokoto expands to take over the page title (~10 seconds). */
    const val IDLE_TAKEOVER_DELAY_MS = 10_000L

    /** Base minimum top Hitokoto reserve height (dp) when master switch is enabled. */
    const val COMPACT_STRIP_HEIGHT_DP = 32f

    /** Maximum restrained horizontal drift (dp) so adjacent glyphs never collide. */
    const val MAX_HORIZONTAL_DRIFT_DP = 0.55f

    /** Maximum restrained vertical drift (dp) so text remains crisp and readable. */
    const val MAX_VERTICAL_DRIFT_DP = 2.25f

    private const val TWO_PI = (2.0 * PI).toFloat()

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
     * Quantizes transition blur radius to coarse 0.5dp steps (and 0f below 0.5dp) to reduce GPU
     * RenderEffect allocations during short transitions while staying visually smooth.
     */
    fun quantizeBlurDp(blurDp: Float, stepDp: Float = 0.5f): Float {
        if (blurDp < stepDp) return 0f
        return (blurDp / stepDp).roundToInt() * stepDp
    }

    /**
     * Generates [count] independent [CharacterShatterProfile]s seeded by [seed].
     * Enforces anti-clustering against the immediate predecessor so neighboring glyphs never share
     * synchronized timing or identical tilt/drop vectors.
     */
    fun generateShatterProfiles(seed: Long, count: Int): List<CharacterShatterProfile> {
        if (count <= 0) return emptyList()
        val rng = Random(seed * 2862933555777941757L + 3037000493L)
        val out = ArrayList<CharacterShatterProfile>(count)
        var prevExitDelay = -1f
        var prevEnterDelay = -1f
        var prevTiltSign = 0f

        for (i in 0 until count) {
            var exitDelay = rng.nextFloat() * 0.34f
            if (prevExitDelay >= 0f && abs(exitDelay - prevExitDelay) < 0.085f) {
                exitDelay = (exitDelay + 0.145f) % 0.34f
            }
            prevExitDelay = exitDelay

            val tiltSign = when {
                prevTiltSign == 0f -> if (rng.nextBoolean()) 1f else -1f
                rng.nextFloat() < 0.72f -> -prevTiltSign
                else -> prevTiltSign
            }
            prevTiltSign = tiltSign

            val exitTiltDeg = tiltSign * (8f + rng.nextFloat() * 20f) // +-8..+-28 deg
            val exitDropDp = 20f + rng.nextFloat() * 26f              // 20..46 dp
            val driftSign = if (rng.nextFloat() < 0.65f) tiltSign else -tiltSign
            val exitDriftXDp = driftSign * (1.8f + rng.nextFloat() * 8.2f)
            val exitPeakBlurDp = 5.5f + rng.nextFloat() * 3.0f
            val exitBucket = ((exitDelay / 0.34f) * SHATTER_BLUR_BUCKET_COUNT)
                .toInt()
                .coerceIn(0, SHATTER_BLUR_BUCKET_COUNT - 1)

            var enterDelay = rng.nextFloat() * 0.32f
            if (prevEnterDelay >= 0f && abs(enterDelay - prevEnterDelay) < 0.08f) {
                enterDelay = (enterDelay + 0.135f) % 0.32f
            }
            prevEnterDelay = enterDelay

            val enterTiltSign = if (rng.nextBoolean()) 1f else -1f
            val enterStartTiltDeg = enterTiltSign * (5f + rng.nextFloat() * 13f) // +-5..+-18 deg
            val enterStartOffsetXDp = (rng.nextFloat() * 2f - 1f) * 6.5f
            val enterStartOffsetYDp = -10f + rng.nextFloat() * 24f // -10..+14 dp
            val enterStartBlurDp = 5.5f + rng.nextFloat() * 2.5f
            val enterBucket = ((enterDelay / 0.32f) * SHATTER_BLUR_BUCKET_COUNT)
                .toInt()
                .coerceIn(0, SHATTER_BLUR_BUCKET_COUNT - 1)

            out.add(
                CharacterShatterProfile(
                    exitDelayFraction = exitDelay,
                    exitTiltDeg = exitTiltDeg,
                    exitDropDp = exitDropDp,
                    exitDriftXDp = exitDriftXDp,
                    exitPeakBlurDp = exitPeakBlurDp,
                    exitBlurBucket = exitBucket,
                    enterDelayFraction = enterDelay,
                    enterStartTiltDeg = enterStartTiltDeg,
                    enterStartOffsetXDp = enterStartOffsetXDp,
                    enterStartOffsetYDp = enterStartOffsetYDp,
                    enterStartBlurDp = enterStartBlurDp,
                    enterBlurBucket = enterBucket
                )
            )
        }
        return out
    }

    /**
     * Evaluates one character's shatter exit state for [globalProgress] in `0f..1f`:
     * - `0f`: exact resting baseline (`0, 0, 0, 0, alpha=1f`).
     * - `0f..1f`: staggered random impact tilt, gravity-accelerated downward fall, lateral scatter,
     *   progressive blur, and opacity fade.
     * - `1f`: completely dissolved (`alpha = 0f`).
     */
    fun evaluateShatterExit(
        profile: CharacterShatterProfile,
        globalProgress: Float,
        distanceScale: Float = 1f
    ): GlyphShatterTransform {
        val g = globalProgress.coerceIn(0f, 1f)
        if (g <= 0f) {
            return GlyphShatterTransform(0f, 0f, 0f, 0f, 1f)
        }
        if (g >= 1f) {
            return GlyphShatterTransform(
                offsetXDp = profile.exitDriftXDp * distanceScale,
                offsetYDp = profile.exitDropDp * distanceScale,
                rotationDeg = profile.exitTiltDeg,
                blurDp = profile.exitPeakBlurDp,
                alpha = 0f
            )
        }
        val denom = (1f - profile.exitDelayFraction).coerceAtLeast(0.05f)
        val local = ((g - profile.exitDelayFraction) / denom).coerceIn(0f, 1f)
        if (local <= 0f) {
            return GlyphShatterTransform(0f, 0f, 0f, 0f, 1f)
        }
        val tiltCurve = 1f - (1f - local).pow(2.2f)
        val fallCurve = local.pow(1.85f)
        val driftCurve = local.pow(1.25f)
        val blurDp = local.pow(1.15f) * profile.exitPeakBlurDp
        val alpha = (1f - local.pow(1.45f)).coerceIn(0f, 1f)
        return GlyphShatterTransform(
            offsetXDp = profile.exitDriftXDp * distanceScale * driftCurve,
            offsetYDp = profile.exitDropDp * distanceScale * fallCurve,
            rotationDeg = profile.exitTiltDeg * tiltCurve,
            blurDp = blurDp,
            alpha = alpha
        )
    }

    /**
     * Evaluates one character's blur-to-clear reassembly state for [globalProgress] in `0f..1f`:
     * - `0f`: invisible at start of enter phase (`alpha = 0f`, full initial tilt/offset/blur).
     * - `0f..1f`: softly appears blurred at low opacity, then clarifies while easing from subtle
     *   misalignment and random tilt back into its exact resting glyph position.
     * - `1f`: crystal clear at exact resting baseline (`0, 0, 0, 0, alpha=1f`).
     */
    fun evaluateShatterEnter(
        profile: CharacterShatterProfile,
        globalProgress: Float,
        distanceScale: Float = 1f
    ): GlyphShatterTransform {
        val g = globalProgress.coerceIn(0f, 1f)
        if (g >= 1f) {
            return GlyphShatterTransform(0f, 0f, 0f, 0f, 1f)
        }
        if (g <= 0f) {
            return GlyphShatterTransform(
                offsetXDp = profile.enterStartOffsetXDp * distanceScale,
                offsetYDp = profile.enterStartOffsetYDp * distanceScale,
                rotationDeg = profile.enterStartTiltDeg,
                blurDp = profile.enterStartBlurDp,
                alpha = 0f
            )
        }
        val denom = (1f - profile.enterDelayFraction).coerceAtLeast(0.05f)
        val local = ((g - profile.enterDelayFraction) / denom).coerceIn(0f, 1f)
        val eased = EmergeEasing.transform(local)
        val remain = 1f - eased

        // Soft blurred low-opacity emergence before staggered focus snap-in (avoids sudden pop-in)
        val preAlpha = (g / (profile.enterDelayFraction + 0.14f)).coerceIn(0f, 1f) * 0.28f
        val alpha = lerp(preAlpha, 1f, eased).coerceIn(0f, 1f)
        val blurDp = (1f - local).pow(1.1f) * profile.enterStartBlurDp

        return GlyphShatterTransform(
            offsetXDp = profile.enterStartOffsetXDp * distanceScale * remain,
            offsetYDp = profile.enterStartOffsetYDp * distanceScale * remain,
            rotationDeg = profile.enterStartTiltDeg * remain,
            blurDp = blurDp,
            alpha = alpha
        )
    }

    /**
     * Computes quantized-friendly Gaussian blur radius (dp) for one of the [SHATTER_BLUR_BUCKET_COUNT]
     * staggered shatter layers so early/mid/late characters blur & clarify progressively without
     * allocating a RenderEffect per individual character.
     */
    fun evaluateShatterBucketBlurDp(
        bucket: Int,
        isExiting: Boolean,
        globalProgress: Float,
        maxBlurDp: Float = 7.5f
    ): Float {
        val g = globalProgress.coerceIn(0f, 1f)
        val delay = if (isExiting) {
            when (bucket.coerceIn(0, SHATTER_BLUR_BUCKET_COUNT - 1)) {
                0 -> 0.04f
                1 -> 0.16f
                else -> 0.28f
            }
        } else {
            when (bucket.coerceIn(0, SHATTER_BLUR_BUCKET_COUNT - 1)) {
                0 -> 0.04f
                1 -> 0.15f
                else -> 0.26f
            }
        }
        val local = ((g - delay) / (1f - delay)).coerceIn(0f, 1f)
        return if (isExiting) {
            local.pow(1.15f) * maxBlurDp
        } else {
            (1f - local).pow(1.1f) * maxBlurDp
        }
    }

    /**
     * Generates [count] independent, non-synchronized [CharacterMotionProfile]s seeded by [quoteSeed].
     * Stable for the entire display lifetime of one quote; changes completely for the next quote.
     */
    fun generateCharacterProfiles(quoteSeed: Long, count: Int): List<CharacterMotionProfile> {
        if (count <= 0) return emptyList()
        val rng = Random(quoteSeed * 6364136223846793005L + 1442695040888963407L)
        val out = ArrayList<CharacterMotionProfile>(count)
        var prevDuration = -1f
        var prevDelayNorm = -1f

        for (i in 0 until count) {
            val dirSign = if (rng.nextBoolean()) 1f else -1f
            // Gentle random drift angle within +-26 deg of vertical so movement feels weightless without colliding
            val angleRad = ((rng.nextFloat() * 2f - 1f) * 0.45f)
            val ampY = 0.55f + rng.nextFloat() * 0.90f // 0.55..1.45 dp base
            val ampX = 0.10f + rng.nextFloat() * 0.28f // 0.10..0.38 dp subtle horizontal drift

            // Pick a duration meaningfully distinct from the immediate neighbor to kill wave coupling
            var duration = 2.4f + rng.nextFloat() * 3.4f // 2.4..5.8 sec
            if (prevDuration > 0f && abs(duration - prevDuration) < 0.65f) {
                duration = 2.4f + ((duration - 2.4f + 1.73f) % 3.4f)
            }
            prevDuration = duration

            var delayNorm = rng.nextFloat()
            if (prevDelayNorm >= 0f && abs(delayNorm - prevDelayNorm) < 0.18f) {
                delayNorm = (delayNorm + 0.41f) % 1f
            }
            prevDelayNorm = delayNorm

            val initialDelay = delayNorm * duration
            val speed = 0.72f + rng.nextFloat() * 0.66f // 0.72..1.38x
            val trajectory = rng.nextInt(3)
            val easeExp = 0.80f + rng.nextFloat() * 0.56f // 0.80..1.36

            out.add(
                CharacterMotionProfile(
                    directionSign = dirSign,
                    directionAngleRad = angleRad,
                    amplitudeYDp = ampY,
                    amplitudeXDp = ampX,
                    durationSec = duration,
                    initialDelaySec = initialDelay,
                    speedMultiplier = speed,
                    trajectoryType = trajectory,
                    easeExponent = easeExp,
                    wpY0 = rng.nextFloat() * 2f - 1f,
                    wpY1 = rng.nextFloat() * 2f - 1f,
                    wpY2 = rng.nextFloat() * 2f - 1f,
                    wpY3 = rng.nextFloat() * 2f - 1f,
                    wpX0 = rng.nextFloat() * 2f - 1f,
                    wpX1 = rng.nextFloat() * 2f - 1f,
                    wpX2 = rng.nextFloat() * 2f - 1f,
                    wpX3 = rng.nextFloat() * 2f - 1f
                )
            )
        }
        return out
    }

    /**
     * Allocation-free evaluation of independent horizontal float offset (dp) at clock [timeSec].
     */
    fun evaluateFloatXDp(
        profile: CharacterMotionProfile,
        timeSec: Float,
        amplitudeScale: Float = 1f
    ): Float {
        val localTime = (timeSec * profile.speedMultiplier) + profile.initialDelaySec
        val phase = (localTime / profile.durationSec) * TWO_PI
        val rawNorm = when (profile.trajectoryType) {
            0 -> {
                val base = sin((phase * 0.77f + profile.directionAngleRad).toDouble()).toFloat()
                shapeSigned(base, profile.easeExponent) * sin(profile.directionAngleRad.toDouble()).toFloat() * 2.1f
            }
            1 -> {
                // Organic Lissajous horizontal drift at irrational sub-frequency
                cos((phase * 0.618f + profile.initialDelaySec).toDouble()).toFloat()
            }
            else -> {
                sampleWaypoints(
                    tCycle = (localTime / profile.durationSec),
                    w0 = profile.wpX0,
                    w1 = profile.wpX1,
                    w2 = profile.wpX2,
                    w3 = profile.wpX3
                )
            }
        }
        return (rawNorm * profile.amplitudeXDp * amplitudeScale * profile.directionSign)
            .coerceIn(-MAX_HORIZONTAL_DRIFT_DP, MAX_HORIZONTAL_DRIFT_DP)
    }

    /**
     * Allocation-free evaluation of independent vertical float offset (dp) at clock [timeSec].
     */
    fun evaluateFloatYDp(
        profile: CharacterMotionProfile,
        timeSec: Float,
        amplitudeScale: Float = 1f
    ): Float {
        val localTime = (timeSec * profile.speedMultiplier) + profile.initialDelaySec
        val phase = (localTime / profile.durationSec) * TWO_PI
        val rawNorm = when (profile.trajectoryType) {
            0 -> {
                val primary = sin(phase.toDouble()).toFloat()
                val harmonic = 0.28f * sin((phase * 1.618f + profile.directionAngleRad).toDouble()).toFloat()
                shapeSigned(((primary + harmonic) / 1.28f).coerceIn(-1f, 1f), profile.easeExponent)
            }
            1 -> {
                val primary = sin((phase + profile.directionAngleRad).toDouble()).toFloat()
                val sub = 0.34f * cos((phase * 0.53f + profile.initialDelaySec).toDouble()).toFloat()
                ((primary + sub) / 1.34f).coerceIn(-1f, 1f)
            }
            else -> {
                sampleWaypoints(
                    tCycle = (localTime / profile.durationSec),
                    w0 = profile.wpY0,
                    w1 = profile.wpY1,
                    w2 = profile.wpY2,
                    w3 = profile.wpY3
                )
            }
        }
        return (rawNorm * profile.amplitudeYDp * amplitudeScale * profile.directionSign)
            .coerceIn(-MAX_VERTICAL_DRIFT_DP, MAX_VERTICAL_DRIFT_DP)
    }

    private fun shapeSigned(v: Float, exponent: Float): Float {
        val a = abs(v).coerceIn(0f, 1f)
        return sign(v) * a.pow(exponent)
    }

    private fun sampleWaypoints(tCycle: Float, w0: Float, w1: Float, w2: Float, w3: Float): Float {
        val pos = ((tCycle % 1f) + 1f) % 1f * 4f
        val idx = floor(pos).toInt() and 3
        val f = pos - floor(pos)
        // Quintic smootherstep (zero 1st & 2nd derivatives at endpoints -> silk-smooth velocity changes)
        val smooth = f * f * f * (f * (f * 6f - 15f) + 10f)
        val a = when (idx) {
            0 -> w0
            1 -> w1
            2 -> w2
            else -> w3
        }
        val b = when (idx) {
            0 -> w1
            1 -> w2
            2 -> w3
            else -> w0
        }
        return a + (b - a) * smooth
    }

    /**
     * Legacy helper preserved for backward compatibility with unit tests.
     * Production UI uses [generateCharacterProfiles] + [evaluateFloatXDp] / [evaluateFloatYDp].
     */
    fun computeCharacterFloatOffsetDp(
        charIndex: Int,
        phaseRad: Float,
        amplitudeDp: Float = 1.45f
    ): Float {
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

    @Immutable
    data class ExpandedTitlePlacement(
        val titleXPx: Float,
        val subtitleXPx: Float,
        val topYPx: Float,
        val collidesWithActions: Boolean
    )

    @Immutable
    data class ExpandedHitokotoPlacement(
        val showcaseTopDp: Float,
        val contentTopDp: Float,
        val requiredContentStartYDp: Float,
        val extraHeaderReserveDp: Float
    )

    /**
     * Dynamically computes centered, collision-free placement for an expanded page title + subtitle
     * inside `[compactBottomPx .. contentStartYPx]` based on actual measured dimensions (zero
     * hardcoded pixel offsets):
     * - Centers title & subtitle horizontally in the showcase area.
     * - When centered title does not collide horizontally with top-right actions / top-left leading
     *   controls, reclaims the empty action-row vertical band to minimize dead space below Hitokoto.
     * - When wide title collides horizontally with actions, places immediately below measured actions
     *   height and balances vertically inside the remaining zone.
     */
    fun computeExpandedTitlePlacementPx(
        totalWidthPx: Float,
        titleWidthPx: Float,
        subtitleWidthPx: Float,
        blockHeightPx: Float,
        compactBottomPx: Float,
        contentStartYPx: Float,
        leadingWidthPx: Float,
        actionsWidthPx: Float,
        actionsHeightPx: Float,
        horizontalMarginPx: Float,
        verticalPaddingPx: Float
    ): ExpandedTitlePlacement {
        val safeTitleX = ((totalWidthPx - titleWidthPx) * 0.5f)
            .coerceIn(horizontalMarginPx, (totalWidthPx - titleWidthPx - horizontalMarginPx).coerceAtLeast(horizontalMarginPx))
        val safeSubtitleX = ((totalWidthPx - subtitleWidthPx) * 0.5f)
            .coerceIn(horizontalMarginPx, (totalWidthPx - subtitleWidthPx - horizontalMarginPx).coerceAtLeast(horizontalMarginPx))

        val titleRight = safeTitleX + titleWidthPx
        val titleLeft = safeTitleX

        // Action buttons occupy only the top ~34dp band; the subtitle sits ~40dp below title top
        // so ONLY the title itself can collide horizontally with top action controls.
        val collidesRight = actionsWidthPx > 0f && actionsHeightPx > 0f &&
            titleRight > (totalWidthPx - actionsWidthPx - horizontalMarginPx * 0.75f)
        val collidesLeft = leadingWidthPx > 0f && actionsHeightPx > 0f &&
            titleLeft < (leadingWidthPx + horizontalMarginPx * 0.75f)
        val collides = collidesRight || collidesLeft

        val zoneTop = if (collides) {
            compactBottomPx + actionsHeightPx
        } else {
            compactBottomPx + verticalPaddingPx
        }
        val maxNonOverlappingTop = (contentStartYPx - blockHeightPx - verticalPaddingPx)
            .coerceAtLeast(compactBottomPx)
        val zoneBottom = (contentStartYPx - verticalPaddingPx).coerceAtLeast(zoneTop + blockHeightPx)
        val freeSpace = (zoneBottom - zoneTop - blockHeightPx).coerceAtLeast(0f)

        // Slight optical upward weighting keeps title tightly paired with compact Hitokoto
        // while strictly guaranteeing the subtitle never overlaps page content below.
        val resolvedY = (zoneTop + freeSpace * (if (collides) 0.40f else 0.36f))
            .coerceAtMost(maxNonOverlappingTop)

        return ExpandedTitlePlacement(
            titleXPx = safeTitleX,
            subtitleXPx = safeSubtitleX,
            topYPx = resolvedY,
            collidesWithActions = collides
        )
    }

    /**
     * Dynamically computes compact, zero-dead-space placement for expanded Hitokoto (multi-line
     * quote + author) by COMPLETELY removing the compact Hitokoto strip reservation:
     * - Starts immediately below `statusBarTopDp` + active action row (`measuredActionsHeightDp`).
     * - Sizes `requiredContentStartYDp` directly from `showcaseTop + expandedContentHeightDp + tightPadding`
     *   so the header dynamically shrinks for short quotes and expands smoothly for long quotes,
     *   NEVER retaining both compact and expanded placeholders simultaneously and NEVER using negative spacing.
     */
    fun computeExpandedHitokotoPlacementDp(
        statusBarTopDp: Float,
        measuredActionsHeightDp: Float,
        baseContentStartYDp: Float,
        expandedContentHeightDp: Float,
        maxExtraReserveDp: Float = 64f,
        verticalPaddingDp: Float = 6f
    ): ExpandedHitokotoPlacement {
        val actionOffset = if (measuredActionsHeightDp > 1f) measuredActionsHeightDp + 4f else 4f
        val showcaseTop = statusBarTopDp + actionOffset
        val safeContentH = expandedContentHeightDp.coerceAtLeast(24f)
        val topPad = verticalPaddingDp
        val bottomPad = verticalPaddingDp + 2f

        // Direct dynamic height strictly for the active expanded Hitokoto (zero leftover compact strip space!)
        val desiredContentStartY = showcaseTop + topPad + safeContentH + bottomPad
        val maxAllowedContentStartY = baseContentStartYDp + maxExtraReserveDp.coerceAtLeast(0f)
        val effectiveBottom = desiredContentStartY.coerceAtMost(maxAllowedContentStartY)
        val extraReserve = (effectiveBottom - baseContentStartYDp).coerceAtLeast(0f)

        val available = (effectiveBottom - showcaseTop).coerceAtLeast(safeContentH)
        val centeredTop = showcaseTop + ((available - safeContentH) * 0.48f)
            .coerceAtLeast(topPad * 0.5f)
        val maxAllowedTop = (effectiveBottom - safeContentH - bottomPad * 0.5f)
            .coerceAtLeast(showcaseTop)

        return ExpandedHitokotoPlacement(
            showcaseTopDp = showcaseTop,
            contentTopDp = centeredTop.coerceIn(showcaseTop, maxAllowedTop),
            requiredContentStartYDp = effectiveBottom,
            extraHeaderReserveDp = extraReserve
        )
    }
}

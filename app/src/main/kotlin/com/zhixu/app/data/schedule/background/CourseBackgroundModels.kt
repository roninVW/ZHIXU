package com.zhixu.app.data.schedule.background

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.CourseSource
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class CourseBackgroundScope(val wire: String, val label: String) {
    INSTANCE("instance", "仅当前方块"),
    GROUP("group", "整个同类课程"),
    SUBJECT("subject", "同科目所有课程");

    companion object {
        fun fromWire(wire: String?): CourseBackgroundScope =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: INSTANCE
    }
}

enum class CourseBackgroundMode(val wire: String, val label: String) {
    DEFAULT("default", "默认"),
    SOLID("solid", "纯色"),
    IMAGE("image", "图片"),
    GIF("gif", "动图");

    companion object {
        fun fromWire(wire: String?): CourseBackgroundMode =
            entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Out-of-bounds tiling arrangement when the crop box extends outside the original image:
 * - [REPEAT]: Normal upright order repetition (`1234 -> 1234-1234-1234`).
 * - [MIRROR]: Alternating mirrored repetition (`1234 -> 4321-1234-4321`).
 *
 * Progressive outward Gaussian blur is controlled independently by
 * [CourseBackgroundCropParams.progressiveBlur] so either arrangement works crisp or blurred.
 */
enum class CourseBackgroundFillMode(val wire: String, val label: String) {
    REPEAT("repeat", "顺序拼接"),
    MIRROR("mirror", "镜像排布");

    companion object {
        fun fromWire(wire: String?): CourseBackgroundFillMode = when {
            wire.equals("mirror", ignoreCase = true) -> MIRROR
            else -> REPEAT
        }
    }
}

/**
 * Normalized crop parameters persisted alongside the saved image file reference.
 * - [scale] >= 1f: zoom factor relative to aspect-fill fit.
 * - [offsetX], [offsetY] in [-1f..1f]: normalized pan displacement within available overflow range.
 * - [aspectRatio]: width / height of the cropped viewport matching the course block proportion.
 */
/**
 * Normalized crop & free-rotation parameters persisted alongside the saved image file reference.
 * - [scale] >= 1f: user zoom multiplier on top of the automatic rotation-safe cover scale.
 * - [offsetX], [offsetY] in [-1f..1f]: normalized pan inside the unrotated image's safe slack so
 *   rotated crop corners NEVER expose black borders or transparent gaps.
 * - [aspectRatio]: width / height of the cropped viewport matching the course block proportion.
 * - [rotationDeg] in [-180f..180f]: continuous free rotation angle (degrees, clockwise positive).
 */
@Immutable
data class CourseBackgroundCropParams(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val aspectRatio: Float = 0.62f,
    val rotationDeg: Float = 0f,
    val fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
    val progressiveBlur: Boolean = true
) {
    fun normalized(): CourseBackgroundCropParams = copy(
        scale = scale.coerceIn(MIN_SCALE, MAX_SCALE),
        offsetX = offsetX.coerceIn(-1f, 1f),
        offsetY = offsetY.coerceIn(-1f, 1f),
        aspectRatio = aspectRatio.coerceIn(0.32f, 8.0f),
        rotationDeg = normalizeAngleDeg(rotationDeg)
    )

    val isDefaultIdentity: Boolean
        get() = abs(scale - 1f) < 1e-3f &&
            abs(offsetX) < 1e-3f &&
            abs(offsetY) < 1e-3f &&
            abs(rotationDeg) < 1e-2f

    val cacheKey: String
        get() {
            val n = normalized()
            return String.format(
                Locale.US,
                "s%.3f_x%.3f_y%.3f_a%.3f_r%.2f_%s_pb%d",
                n.scale,
                n.offsetX,
                n.offsetY,
                n.aspectRatio,
                n.rotationDeg,
                n.fillMode.wire,
                if (n.progressiveBlur) 1 else 0
            )
        }

    companion object {
        const val MIN_SCALE: Float = 0.28f
        const val MAX_SCALE: Float = 4.0f
        const val DEFAULT_WIDGET_ASPECT_RATIO: Float = 3.6f

        /** Wraps any continuous degree value cleanly into `(-180f, 180f]`. */
        fun normalizeAngleDeg(deg: Float): Float {
            if (!deg.isFinite()) return 0f
            var a = deg % 360f
            if (a > 180f) a -= 360f
            if (a <= -180f) a += 360f
            return if (abs(a) < 1e-4f) 0f else a
        }
    }
}

/**
 * Independent persisted background configuration for either a single course block instance or a
 * same-identity course group. Never mutates [CourseItem] or overwrites default color tables.
 *
 * When [isSharedSource] is `true`, [imageFileName] references ONE shared original image file on
 * disk while [cropParams] (in-app schedule) and [widgetCropParams] (desktop widget) persist
 * completely independent crop/zoom/pan/rotation parameters without duplicating image files.
 */
@Immutable
data class CourseBlockBackground(
    val targetKey: String,
    val scope: CourseBackgroundScope,
    val mode: CourseBackgroundMode,
    val colorHex: String? = null,
    val imageFileName: String? = null,
    val cropParams: CourseBackgroundCropParams = CourseBackgroundCropParams(),
    val imageLuminance: Float = 0.35f,
    val imageHighVariance: Boolean = false,
    val syncToWidget: Boolean = false,
    val isSharedSource: Boolean = false,
    val widgetCropParams: CourseBackgroundCropParams? = null,
    val widgetImageLuminance: Float? = null,
    val widgetImageHighVariance: Boolean? = null,
    val updatedAt: Long = 0L
) {
    val effectiveWidgetCropParams: CourseBackgroundCropParams
        get() = widgetCropParams?.normalized()
            ?: CourseBackgroundCropParams(aspectRatio = CourseBackgroundCropParams.DEFAULT_WIDGET_ASPECT_RATIO)

    val effectiveWidgetLuminance: Float
        get() = (widgetImageLuminance ?: imageLuminance).coerceIn(0f, 1f)

    val effectiveWidgetHighVariance: Boolean
        get() = widgetImageHighVariance ?: imageHighVariance
}

/**
 * Result of resolving the effective background for a single [CourseItem] from the independent
 * configuration map. [effectiveConfig] is `null` when the course uses the app's default palette.
 */
@Immutable
data class ResolvedCourseBackground(
    val effectiveConfig: CourseBlockBackground?,
    val instanceConfig: CourseBlockBackground?,
    val groupConfig: CourseBlockBackground?,
    val subjectConfig: CourseBlockBackground? = null
) {
    val isCustomized: Boolean
        get() = effectiveConfig != null

    val isInstanceOverridingGroup: Boolean
        get() = instanceConfig != null && (groupConfig != null || subjectConfig != null)

    val isGroupOverridingSubject: Boolean
        get() = groupConfig != null && subjectConfig != null
}

/**
 * Stable, deterministic course identity & instance key builder.
 *
 * Priority rules:
 * - **Group key (同类课程)**:
 *   1. When remote course link IDs (`remoteCourseId` or `courseNo`) exist, combines provider +
 *      linked course IDs + normalized title + normalized teacher so all sessions of the exact same
 *      course offering match reliably without false positives across different courses or teachers.
 *   2. Otherwise strictly combines provider/source + normalized title + normalized location +
 *      normalized teacher (never fuzzy title-only matching).
 * - **Instance key (单个课程方块)**:
 *   1. Uses remote `remoteId` (`lessonId`) when present so synced instances keep their override
 *      across schedule re-syncs.
 *   2. Uses local `course.id` for manual/demo courses.
 *   3. Falls back to `groupKey + dayOfWeek + section/minute slot + date/week range` for synced
 *      items lacking `remoteId`.
 */
object CourseBackgroundIdentity {

    private fun norm(raw: String?): String =
        raw.orEmpty().trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)

    private fun providerTag(course: CourseItem): String = when (course.source) {
        CourseSource.SYNCED -> norm(course.effectiveProviderId ?: "synced")
        CourseSource.MANUAL -> "manual"
        CourseSource.DEMO -> "demo"
    }

    fun groupKey(course: CourseItem): String {
        val provider = providerTag(course)
        val remoteCid = norm(course.remoteCourseId)
        val courseNo = norm(course.courseNo)
        val title = norm(course.title)
        val teacher = norm(course.teacher)
        val location = norm(course.location)

        return if (remoteCid.isNotEmpty() || courseNo.isNotEmpty()) {
            "grp|cid|$provider|$remoteCid|$courseNo|$title|$teacher"
        } else {
            "grp|tlt|$provider|$title|$location|$teacher"
        }
    }

    fun instanceKey(course: CourseItem): String {
        val provider = providerTag(course)
        val rid = norm(course.remoteId)
        if (rid.isNotEmpty()) {
            return "inst|rid|$provider|$rid"
        }
        if (course.source == CourseSource.MANUAL || course.source == CourseSource.DEMO) {
            return "inst|local|${course.id.trim()}"
        }
        val slotStart = course.startSection ?: course.startMinute
        val slotEnd = course.endSection ?: course.endMinute
        val dateKey = norm(course.startDate)
        val weekKey = if (course.activeWeeks.isNotEmpty()) {
            course.activeWeeks.distinct().sorted().joinToString(",")
        } else {
            "${course.startWeek}-${course.endWeek}"
        }
        return "inst|slot|${groupKey(course)}|d${course.dayOfWeek}|s$slotStart-$slotEnd|dt$dateKey|w$weekKey"
    }

    fun subjectKey(subjectCategory: String): String {
        val normalized = norm(subjectCategory).ifEmpty { "其他" }
        return "subj|$normalized"
    }

    fun subjectKey(
        course: CourseItem,
        subjectOverrides: Map<String, String> = emptyMap()
    ): String = subjectKey(CourseSubjectClassifier.resolveCategory(course, subjectOverrides))

    /**
     * Resolves background config with predictable strict 3-tier priority:
     * 1. Instance config (`INSTANCE` scope):
     *    - If `mode == DEFAULT`: explicit instance override back to app default (wins over group & subject!).
     *    - If `mode == SOLID` / `IMAGE` / `GIF`: active instance background.
     * 2. Group config (`GROUP` scope):
     *    - If `mode == DEFAULT`: explicit group override back to app default (wins over subject!).
     *    - If `mode == SOLID` / `IMAGE` / `GIF`: active group background.
     * 3. Subject config (`SUBJECT` scope):
     *    - If present and `mode != DEFAULT`: active subject background shared by all courses in that subject.
     * 4. Otherwise `null` (app's original default course palette).
     */
    fun resolve(
        course: CourseItem,
        configsByTargetKey: Map<String, CourseBlockBackground>,
        subjectOverrides: Map<String, String> = emptyMap()
    ): ResolvedCourseBackground {
        val instCfg = configsByTargetKey[instanceKey(course)]
        val grpCfgRaw = configsByTargetKey[groupKey(course)]
        val grpCfg = grpCfgRaw?.takeIf { it.mode != CourseBackgroundMode.DEFAULT }
        val subjCfg = configsByTargetKey[subjectKey(course, subjectOverrides)]
            ?.takeIf { it.mode != CourseBackgroundMode.DEFAULT }

        val effective = when {
            instCfg != null -> when (instCfg.mode) {
                CourseBackgroundMode.DEFAULT -> null
                CourseBackgroundMode.SOLID,
                CourseBackgroundMode.IMAGE,
                CourseBackgroundMode.GIF -> instCfg
            }
            grpCfgRaw != null -> when (grpCfgRaw.mode) {
                CourseBackgroundMode.DEFAULT -> null
                CourseBackgroundMode.SOLID,
                CourseBackgroundMode.IMAGE,
                CourseBackgroundMode.GIF -> grpCfgRaw
            }
            subjCfg != null -> subjCfg
            else -> null
        }

        return ResolvedCourseBackground(
            effectiveConfig = effective,
            instanceConfig = instCfg,
            groupConfig = grpCfg,
            subjectConfig = subjCfg
        )
    }

    /**
     * Resolves the effective background specifically for the desktop schedule widget:
     * obeys identical Instance > Group > Subject priority and returns non-null ONLY when the
     * winning background explicitly enables [CourseBlockBackground.syncToWidget].
     */
    fun resolveForWidget(
        course: CourseItem,
        configsByTargetKey: Map<String, CourseBlockBackground>,
        subjectOverrides: Map<String, String> = emptyMap()
    ): CourseBlockBackground? = resolve(course, configsByTargetKey, subjectOverrides)
        .effectiveConfig
        ?.takeIf { it.syncToWidget }

    /** Counts how many courses in [allCourses] belong to the same stable course group as [target]. */
    fun countMatchingGroupBlocks(target: CourseItem, allCourses: List<CourseItem>): Int {
        val targetGroup = groupKey(target)
        return allCourses.count { groupKey(it) == targetGroup }
    }

    /** Counts how many courses in [allCourses] belong to the same subject category as [target]. */
    fun countMatchingSubjectBlocks(
        target: CourseItem,
        allCourses: List<CourseItem>,
        subjectOverrides: Map<String, String> = emptyMap()
    ): Int {
        val targetSubj = subjectKey(target, subjectOverrides)
        return allCourses.count { subjectKey(it, subjectOverrides) == targetSubj }
    }
}

/**
 * Pure WCAG 2.1 contrast, HSV color-wheel math, image readability scrim calculation, and crop
 * source-rectangle computation. Zero Android framework dependencies so all logic is unit-testable.
 */
@Immutable
data class AdaptiveBlockTextStyle(
    val useLightText: Boolean,
    val titleColor: Color,
    val subtitleColor: Color,
    val teacherColor: Color,
    val badgeBgColor: Color,
    val examBarColor: Color,
    val shadowColor: Color,
    val topScrimColor: Color,
    val bottomScrimColor: Color
)

/**
 * Multi-stop left-to-right fading readability scrim for desktop schedule widget course slots:
 * strong smooth backing behind left-aligned course text, tapering naturally to 0% alpha on the
 * right so background imagery stays crisp and unobstructed without abrupt banding.
 */
@Immutable
data class WidgetHorizontalScrimSpec(
    val useLightText: Boolean,
    val stopPositions: List<Float>,
    val stopColors: List<Color>,
    val peakLeftAlpha: Float
)

@Immutable
data class IntCropRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
)

/**
 * Exact affine crop geometry for unconstrained free-angle rotation + zoom + pan inside a viewport
 * of size ([viewportWidth], [viewportHeight]). Allows cropping beyond original image bounds so
 * [CourseBackgroundEdgeBlurEngine] can seamlessly extend out-of-bounds areas with Gaussian-blurred
 * nearest edge content while keeping the interior image crisp.
 */
@Immutable
data class FreeRotatedCropGeometry(
    val baseDisplayWidth: Float,
    val baseDisplayHeight: Float,
    val minCoverScale: Float,
    val effectiveScale: Float,
    val displayWidth: Float,
    val displayHeight: Float,
    val maxLocalShiftX: Float,
    val maxLocalShiftY: Float,
    val localShiftX: Float,
    val localShiftY: Float,
    val rotationDeg: Float,
    val hasOutOfBoundsArea: Boolean = false
)

object CourseBackgroundMath {

    private const val LIGHT_INK_ARGB = 0xFFFFFFFF.toInt()
    private const val DARK_INK_ARGB = 0xFF14181F.toInt()

    fun relativeLuminance(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        fun linear(c: Float): Float =
            if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        return (0.2126f * linear(r) + 0.7152f * linear(g) + 0.0722f * linear(b)).coerceIn(0f, 1f)
    }

    fun contrastRatio(lumA: Float, lumB: Float): Float {
        val hi = max(lumA, lumB).coerceIn(0f, 1f)
        val lo = min(lumA, lumB).coerceIn(0f, 1f)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    fun parseHexToArgb(hex: String?): Int? {
        val normalized = CoursePalette.normalizeHex(hex) ?: return null
        val rgb = normalized.removePrefix("#").toLongOrNull(16) ?: return null
        return (0xFF000000L or rgb).toInt()
    }

    fun argbToHex(argb: Int): String {
        val rgb = argb and 0x00FFFFFF
        return String.format(Locale.US, "#%06X", rgb)
    }

    /**
     * Converts HSV (`hue` in `[0, 360)`, `sat` in `[0, 1]`, `value` in `[0, 1]`) to opaque ARGB int.
     */
    fun hsvToArgb(hueDeg: Float, saturation: Float, value: Float): Int {
        val h = ((hueDeg % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Converts opaque ARGB int to `Triple(hueDeg [0..360), saturation [0..1], value [0..1])`.
     */
    fun argbToHsv(argb: Int): Triple<Float, Float, Float> {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        val hue = when {
            delta < 1e-5f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val sat = if (maxC < 1e-5f) 0f else (delta / maxC).coerceIn(0f, 1f)
        return Triple(hue, sat, maxC.coerceIn(0f, 1f))
    }

    /**
     * Chooses highest-contrast text styling for a custom solid color block using WCAG 2.1 contrast.
     */
    fun adaptiveTextStyleForSolid(bgArgb: Int): AdaptiveBlockTextStyle {
        val bgLum = relativeLuminance(bgArgb)
        val whiteContrast = contrastRatio(1f, bgLum)
        val darkContrast = contrastRatio(relativeLuminance(DARK_INK_ARGB), bgLum)
        val useLight = whiteContrast >= darkContrast
        return if (useLight) {
            AdaptiveBlockTextStyle(
                useLightText = true,
                titleColor = Color.White,
                subtitleColor = Color.White.copy(alpha = 0.90f),
                teacherColor = Color.White.copy(alpha = 0.82f),
                badgeBgColor = Color.White.copy(alpha = 0.24f),
                examBarColor = Color.White.copy(alpha = 0.88f),
                shadowColor = Color.Black.copy(alpha = 0.16f),
                topScrimColor = Color.Transparent,
                bottomScrimColor = Color.Transparent
            )
        } else {
            val ink = Color(DARK_INK_ARGB)
            AdaptiveBlockTextStyle(
                useLightText = false,
                titleColor = ink,
                subtitleColor = ink.copy(alpha = 0.80f),
                teacherColor = ink.copy(alpha = 0.72f),
                badgeBgColor = ink.copy(alpha = 0.12f),
                examBarColor = ink.copy(alpha = 0.65f),
                shadowColor = Color.White.copy(alpha = 0.22f),
                topScrimColor = Color.Transparent,
                bottomScrimColor = Color.Transparent
            )
        }
    }

    /**
     * Computes adaptive ink + lightweight vertical gradient scrim for static image & GIF
     * backgrounds based on sampled luminance (`[0f..1f]`) and visual complexity (`isHighVariance`),
     * without applying Gaussian blur to the text zone.
     */
    fun adaptiveTextStyleForImage(
        meanLuminance: Float,
        isHighVariance: Boolean
    ): AdaptiveBlockTextStyle {
        val lum = meanLuminance.coerceIn(0f, 1f)
        val useDarkInk = lum >= 0.64f && !isHighVariance
        return if (useDarkInk) {
            val ink = Color(DARK_INK_ARGB)
            val topAlpha = if (lum < 0.76f) 0.48f else 0.34f
            val bottomAlpha = if (lum < 0.76f) 0.24f else 0.14f
            AdaptiveBlockTextStyle(
                useLightText = false,
                titleColor = ink,
                subtitleColor = ink.copy(alpha = 0.86f),
                teacherColor = ink.copy(alpha = 0.78f),
                badgeBgColor = ink.copy(alpha = 0.14f),
                examBarColor = ink.copy(alpha = 0.72f),
                shadowColor = Color.White.copy(alpha = 0.55f),
                topScrimColor = Color.White.copy(alpha = topAlpha),
                bottomScrimColor = Color.White.copy(alpha = bottomAlpha)
            )
        } else {
            val topAlpha = when {
                isHighVariance && lum >= 0.45f -> 0.58f
                isHighVariance -> 0.48f
                lum >= 0.45f -> 0.52f
                lum >= 0.25f -> 0.40f
                else -> 0.26f
            }
            val bottomAlpha = (topAlpha * 0.48f).coerceIn(0.10f, 0.34f)
            AdaptiveBlockTextStyle(
                useLightText = true,
                titleColor = Color.White,
                subtitleColor = Color.White.copy(alpha = 0.93f),
                teacherColor = Color.White.copy(alpha = 0.86f),
                badgeBgColor = Color.Black.copy(alpha = 0.32f),
                examBarColor = Color.White.copy(alpha = 0.92f),
                shadowColor = Color.Black.copy(alpha = 0.52f),
                topScrimColor = Color.Black.copy(alpha = topAlpha),
                bottomScrimColor = Color.Black.copy(alpha = bottomAlpha)
            )
        }
    }

    /**
     * Unified dimming & perceptual grayscale desaturation for ended desktop-widget custom solid
     * cards, matching [CourseBackgroundEdgeBlurEngine.applyEndedDimDesaturatePixels] so both
     * solid and photo/GIF ended cards present one cohesive muted finished appearance.
     */
    fun dimAndDesaturateArgbForEnded(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val dr = luma * 0.80f + r * 0.20f
        val dg = luma * 0.80f + g * 0.20f
        val db = luma * 0.80f + b * 0.20f
        val nr = (dr * 0.54f + 16f).roundToInt().coerceIn(0, 255)
        val ng = (dg * 0.54f + 18f).roundToInt().coerceIn(0, 255)
        val nb = (db * 0.54f + 22f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /**
     * Muted yet clearly legible foreground styling for dimmed & grayed ended custom-background
     * cards in the desktop widget (maintains >= 4.5:1 contrast while clearly receding vs active cards).
     */
    fun endedWidgetForegroundStyle(): AdaptiveBlockTextStyle = AdaptiveBlockTextStyle(
        useLightText = true,
        titleColor = Color(0xFFDCE2EC),
        subtitleColor = Color(0xFFAAB4C3),
        teacherColor = Color(0xFF9AA5B5),
        badgeBgColor = Color(0x33FFFFFF),
        examBarColor = Color(0xFF8C96A6),
        shadowColor = Color(0x66000000),
        topScrimColor = Color.Transparent,
        bottomScrimColor = Color.Transparent
    )

    /**
     * Computes a smooth 6-stop left-to-right horizontal fade gradient for desktop schedule widget
     * course cards. Keeps left text crisp while smoothly dropping to 0% alpha across the right
     * half so background artwork remains clearly visible with zero hard edge or visible banding.
     */
    fun widgetHorizontalScrimSpec(
        meanLuminance: Float,
        isHighVariance: Boolean
    ): WidgetHorizontalScrimSpec {
        val lum = meanLuminance.coerceIn(0f, 1f)
        val useDarkInk = lum >= 0.64f && !isHighVariance
        val baseColor = if (useDarkInk) Color.White else Color(0xFF0A0D12)
        val peakAlpha = if (useDarkInk) {
            if (lum < 0.76f) 0.74f else 0.62f
        } else {
            when {
                isHighVariance && lum >= 0.45f -> 0.78f
                isHighVariance -> 0.70f
                lum >= 0.45f -> 0.72f
                lum >= 0.25f -> 0.60f
                else -> 0.46f
            }
        }
        val positions = listOf(0.00f, 0.28f, 0.52f, 0.74f, 0.90f, 1.00f)
        val alphaWeights = listOf(1.00f, 0.86f, 0.48f, 0.14f, 0.00f, 0.00f)
        val colors = alphaWeights.map { w -> baseColor.copy(alpha = (peakAlpha * w).coerceIn(0f, 1f)) }
        return WidgetHorizontalScrimSpec(
            useLightText = !useDarkInk,
            stopPositions = positions,
            stopColors = colors,
            peakLeftAlpha = peakAlpha
        )
    }

    /**
     * Computes exact continuous free-rotation + relaxed out-of-bounds zoom/pan geometry shared 1:1
     * by the Compose crop preview canvas, main-page image/GIF rendering, and desktop widget export.
     *
     * Unlike strict cover-only cropping, users may zoom out (`>= 0.28x`), rotate freely without
     * forced zoom-in, and pan past original edges; [FreeRotatedCropGeometry.hasOutOfBoundsArea]
     * reports whether any viewport corner extends outside the source image so edge-blur extension
     * is invoked ONLY when needed.
     */
    fun computeFreeRotatedCropGeometry(
        sourceWidth: Int,
        sourceHeight: Int,
        viewportWidth: Float,
        viewportHeight: Float,
        rotationDeg: Float,
        userScale: Float,
        offsetX: Float,
        offsetY: Float
    ): FreeRotatedCropGeometry {
        val sw = sourceWidth.coerceAtLeast(1).toFloat()
        val sh = sourceHeight.coerceAtLeast(1).toFloat()
        val vw = viewportWidth.coerceAtLeast(1f)
        val vh = viewportHeight.coerceAtLeast(1f)
        val angleDeg = CourseBackgroundCropParams.normalizeAngleDeg(rotationDeg)
        val safeUserScale = userScale.coerceIn(
            CourseBackgroundCropParams.MIN_SCALE,
            CourseBackgroundCropParams.MAX_SCALE
        )
        val nx = offsetX.coerceIn(-1f, 1f)
        val ny = offsetY.coerceIn(-1f, 1f)

        // Base aspect-fill display size at scale = 1f, 0 degrees (preserves 100% compatibility for defaults)
        val srcAspect = sw / sh
        val viewAspect = vw / vh
        val baseW: Float
        val baseH: Float
        if (srcAspect > viewAspect) {
            baseH = vh
            baseW = vh * srcAspect
        } else {
            baseW = vw
            baseH = vw / srcAspect
        }

        val rad = angleDeg * (kotlin.math.PI / 180.0)
        val cosA = kotlin.math.cos(rad).toFloat()
        val sinA = kotlin.math.sin(rad).toFloat()
        val absCos = abs(cosA)
        val absSin = abs(sinA)
        val reqW = vw * absCos + vh * absSin
        val reqH = vw * absSin + vh * absCos

        val minCoverScale = max(reqW / baseW, reqH / baseH).coerceAtLeast(1f)
        val effectiveScale = safeUserScale
        val dispW = baseW * effectiveScale
        val dispH = baseH * effectiveScale

        // Relaxed pan envelope: freely moves past edges while keeping the image anchored near the frame
        val maxShiftX = (dispW * 0.5f + vw * 0.36f).coerceAtLeast(vw * 0.36f)
        val maxShiftY = (dispH * 0.5f + vh * 0.36f).coerceAtLeast(vh * 0.36f)
        val localShiftX = nx * maxShiftX
        val localShiftY = ny * maxShiftY

        // Check whether any of the 4 viewport corners lands outside the source image rect
        val halfVw = vw * 0.5f
        val halfVh = vh * 0.5f
        val halfDispW = dispW * 0.5f
        val halfDispH = dispH * 0.5f
        val invCos = cosA
        val invSin = -sinA
        var outOfBounds = false
        val cornerSignsX = floatArrayOf(-1f, 1f, 1f, -1f)
        val cornerSignsY = floatArrayOf(-1f, -1f, 1f, 1f)
        for (i in 0 until 4) {
            val vx = cornerSignsX[i] * halfVw
            val vy = cornerSignsY[i] * halfVh
            val rx = vx * invCos - vy * invSin - localShiftX
            val ry = vx * invSin + vy * invCos - localShiftY
            if (abs(rx) > halfDispW + 0.5f || abs(ry) > halfDispH + 0.5f) {
                outOfBounds = true
                break
            }
        }

        return FreeRotatedCropGeometry(
            baseDisplayWidth = baseW,
            baseDisplayHeight = baseH,
            minCoverScale = minCoverScale,
            effectiveScale = effectiveScale,
            displayWidth = dispW,
            displayHeight = dispH,
            maxLocalShiftX = maxShiftX,
            maxLocalShiftY = maxShiftY,
            localShiftX = localShiftX,
            localShiftY = localShiftY,
            rotationDeg = angleDeg,
            hasOutOfBoundsArea = outOfBounds
        )
    }

    /**
     * Converts a screen-space pan delta ([screenDx], [screenDy]) into the unrotated image's local
     * frame (rotated by `-rotationDeg`) so dragging follows the finger naturally at any angle.
     */
    fun screenDeltaToLocalDelta(
        screenDx: Float,
        screenDy: Float,
        rotationDeg: Float
    ): Pair<Float, Float> {
        val rad = rotationDeg * (kotlin.math.PI / 180.0)
        val c = kotlin.math.cos(rad).toFloat()
        val s = kotlin.math.sin(rad).toFloat()
        val localDx = screenDx * c + screenDy * s
        val localDy = -screenDx * s + screenDy * c
        return localDx to localDy
    }

    /**
     * Computes the exact pixel crop rectangle in source bitmap coordinates for a center-crop
     * viewport of aspect ratio [targetAspectRatio] (`width / height`), zoomed by [scale] (`>= 1f`)
     * and panned by normalized ([offsetX], [offsetY]) in `[-1f..1f]`.
     *
     * Note on pan direction: positive `offsetX` / `offsetY` means the user dragged the image
     * right/down, which moves the crop window left/up inside the source bitmap.
     */
    fun computeCropSourceRect(
        sourceWidth: Int,
        sourceHeight: Int,
        targetAspectRatio: Float,
        scale: Float,
        offsetX: Float,
        offsetY: Float
    ): IntCropRect {
        val sw = sourceWidth.coerceAtLeast(1)
        val sh = sourceHeight.coerceAtLeast(1)
        val safeAspect = targetAspectRatio.coerceIn(0.32f, 2.2f)
        val safeScale = scale.coerceIn(1f, 4f)
        val nx = offsetX.coerceIn(-1f, 1f)
        val ny = offsetY.coerceIn(-1f, 1f)

        val srcAspect = sw.toFloat() / sh.toFloat()
        // Base crop size at scale == 1f fills the target viewport without distortion (aspect-fill)
        val baseCropW: Float
        val baseCropH: Float
        if (srcAspect > safeAspect) {
            baseCropH = sh.toFloat()
            baseCropW = baseCropH * safeAspect
        } else {
            baseCropW = sw.toFloat()
            baseCropH = baseCropW / safeAspect
        }

        val cropW = (baseCropW / safeScale).coerceIn(1f, sw.toFloat())
        val cropH = (baseCropH / safeScale).coerceIn(1f, sh.toFloat())

        val maxShiftX = ((sw - cropW) * 0.5f).coerceAtLeast(0f)
        val maxShiftY = ((sh - cropH) * 0.5f).coerceAtLeast(0f)

        val centerX = sw * 0.5f - nx * maxShiftX
        val centerY = sh * 0.5f - ny * maxShiftY

        val left = (centerX - cropW * 0.5f).roundToInt().coerceIn(0, (sw - 1).coerceAtLeast(0))
        val top = (centerY - cropH * 0.5f).roundToInt().coerceIn(0, (sh - 1).coerceAtLeast(0))
        val finalW = cropW.roundToInt().coerceIn(1, (sw - left).coerceAtLeast(1))
        val finalH = cropH.roundToInt().coerceIn(1, (sh - top).coerceAtLeast(1))

        return IntCropRect(left = left, top = top, width = finalW, height = finalH)
    }
}

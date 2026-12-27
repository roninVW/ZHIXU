/*
 * Homework status background vector icons sourced from Google Material Symbols Sharp
 * (https://github.com/google/material-design-icons, Apache License 2.0):
 * - TODO:      material-symbols:hourglass-bottom
 * - SUBMITTED: material-symbols:send
 * - GRADED:    material-symbols:check-circle-sharp
 * - EXPIRED:   material-symbols:warning
 */
package com.zhixu.app.feature.homework.geometric

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.zhixu.app.data.homework.TaskStatus
import kotlin.math.max
import kotlin.math.min

/**
 * Authentic Material Symbols Sharp (Apache-2.0) vector icon definitions for homework statuses:
 * - Oversized background watermarks rendered at a fixed **40% alpha** (`0.40f`) and intentionally
 *   anchored past the card's bottom-right boundary so only a cropped fragment is visible.
 * - Precision stroke-drawn geometric checkmark `✔` used by [HomeworkStatusTransitionOverlay].
 */
object GeometricStatusIconSpec {
    /** Mandatory 40% background status icon opacity. */
    const val BACKGROUND_ICON_ALPHA: Float = 0.40f

    /** Standard Material Symbols viewport dimension (`24 x 24`). */
    const val VECTOR_VIEWPORT_SIZE: Float = 24f

    /**
     * Normalized checkmark vertex coordinates inside an icon square `[0..1] x [0..1]`.
     * Sharp, clean architectural geometry for stroke-animated completion confirmation.
     */
    const val CHECK_START_X: Float = 0.16f
    const val CHECK_START_Y: Float = 0.53f
    const val CHECK_MID_X: Float = 0.40f
    const val CHECK_MID_Y: Float = 0.77f
    const val CHECK_END_X: Float = 0.85f
    const val CHECK_END_Y: Float = 0.25f

    /** material-symbols:hourglass-bottom (Apache-2.0) */
    const val PATH_TODO: String =
        "M14.825 9.825Q16 8.65 16 7V4H8v3q0 1.65 1.175 2.825T12 11t2.825-1.175M4 22v-2h2v-3q0-1.525.713-2.863T8.7 12q-1.275-.8-1.987-2.137T6 7V4H4V2h16v2h-2v3q0 1.525-.712 2.863T15.3 12q1.275.8 1.988 2.138T18 17v3h2v2z"

    /** material-symbols:send (Apache-2.0) */
    const val PATH_SUBMITTED: String =
        "M3 20v-6l8-2l-8-2V4l19 8z"

    /** material-symbols:check-circle-sharp (Apache-2.0) — circular solid badge with crisp checkmark cutout */
    const val PATH_GRADED: String =
        "m10.6 16.6l7.05-7.05l-1.4-1.4l-5.65 5.65l-2.85-2.85l-1.4 1.4zM12 22q-2.075 0-3.9-.788t-3.175-2.137T2.788 15.9T2 12t.788-3.9t2.137-3.175T8.1 2.788T12 2t3.9.788t3.175 2.137T21.213 8.1T22 12t-.788 3.9t-2.137 3.175t-3.175 2.138T12 22"

    /** material-symbols:warning (Apache-2.0) */
    const val PATH_EXPIRED: String =
        "M1 21L12 2l11 19zm11.713-3.287Q13 17.425 13 17t-.288-.712T12 16t-.712.288T11 17t.288.713T12 18t.713-.288M11 15h2v-5h-2z"

    fun vectorPathDataFor(status: TaskStatus): String = when (status) {
        TaskStatus.TODO -> PATH_TODO
        TaskStatus.SUBMITTED -> PATH_SUBMITTED
        TaskStatus.GRADED -> PATH_GRADED
        TaskStatus.EXPIRED -> PATH_EXPIRED
    }

    /**
     * Parses SVG path data into pure Compose [PathNode] commands (safe on both Android & JVM tests).
     */
    fun parseVectorPathNodes(status: TaskStatus): List<PathNode> =
        PathParser().parsePathString(vectorPathDataFor(status)).toNodes()

    /**
     * Computes oversized background icon box (width == height) positioned in the bottom-right corner
     * so ~40-50% of the glyph extends beyond the card bounds and gets naturally clipped.
     */
    fun computeCroppedBackdropBounds(cardWidthPx: Float, cardHeightPx: Float): Pair<Offset, Float> {
        if (cardWidthPx <= 0f || cardHeightPx <= 0f) return Offset.Zero to 0f
        val iconSide = max(cardHeightPx * 1.18f, min(cardWidthPx * 0.30f, cardHeightPx * 1.42f))
            .coerceAtLeast(1f)
        // Anchor bottom-right so right & bottom portions extend past the card edge for partial occlusion
        val left = cardWidthPx - iconSide * 0.72f
        val top = cardHeightPx - iconSide * 0.70f
        return Offset(left, top) to iconSide
    }

    /**
     * Populates [outPath] with the geometric `✔` stroke polyline inside `[origin .. origin + iconSize]`.
     */
    fun buildCheckmarkPath(
        origin: Offset,
        iconSize: Float,
        outPath: Path
    ) {
        outPath.reset()
        outPath.moveTo(origin.x + iconSize * CHECK_START_X, origin.y + iconSize * CHECK_START_Y)
        outPath.lineTo(origin.x + iconSize * CHECK_MID_X, origin.y + iconSize * CHECK_MID_Y)
        outPath.lineTo(origin.x + iconSize * CHECK_END_X, origin.y + iconSize * CHECK_END_Y)
    }
}

/**
 * Background-layer Material Symbols Sharp solid vector status symbol for [GeometricHomeworkCard].
 *
 * Visual & performance rules:
 * - Strictly drawn at **40% opacity** (`alpha = 0.40f`).
 * - Oversized and partially clipped by the card's right/bottom rectangular boundary.
 * - Vector [Path] is parsed once per [status] via [remember] -> zero per-frame allocations.
 * - Placed behind foreground text & completely excluded from semantics and touch hit-testing.
 */
@Composable
fun GeometricStatusBackdropIcon(
    status: TaskStatus,
    tint: Color,
    modifier: Modifier = Modifier
) {
    val vectorPath = remember(status) {
        PathParser()
            .parsePathString(GeometricStatusIconSpec.vectorPathDataFor(status))
            .toPath()
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .clearAndSetSemantics {}
    ) {
        val (origin, side) = GeometricStatusIconSpec.computeCroppedBackdropBounds(size.width, size.height)
        if (side <= 1f) return@Canvas
        val iconColor = tint.copy(alpha = GeometricStatusIconSpec.BACKGROUND_ICON_ALPHA)
        val scaleFactor = side / GeometricStatusIconSpec.VECTOR_VIEWPORT_SIZE

        clipRect(left = 0f, top = 0f, right = size.width, bottom = size.height) {
            withTransform({
                translate(left = origin.x, top = origin.y)
                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset.Zero)
            }) {
                drawPath(path = vectorPath, color = iconColor)
            }
        }
    }
}

/**
 * Draws a stroke-animated geometric `✔` along `[0f..drawProgress]` using caller-owned reusable
 * [fullPath], [segmentPath], and [pathMeasure] (zero per-frame allocations).
 */
fun DrawScope.drawGeometricCheckmarkStroke(
    origin: Offset,
    iconSize: Float,
    drawProgress: Float,
    color: Color,
    strokeWidthPx: Float,
    fullPath: Path,
    segmentPath: Path,
    pathMeasure: PathMeasure
) {
    val clamped = drawProgress.coerceIn(0f, 1f)
    if (clamped <= 0.001f || iconSize <= 1f) return

    GeometricStatusIconSpec.buildCheckmarkPath(origin = origin, iconSize = iconSize, outPath = fullPath)
    pathMeasure.setPath(fullPath, forceClosed = false)
    val totalLen = pathMeasure.length
    if (totalLen <= 0f) return

    segmentPath.reset()
    pathMeasure.getSegment(
        startDistance = 0f,
        stopDistance = totalLen * clamped,
        destination = segmentPath,
        startWithMoveTo = true
    )

    drawPath(
        path = segmentPath,
        color = color,
        style = Stroke(
            width = strokeWidthPx,
            cap = StrokeCap.Square,
            join = StrokeJoin.Miter
        )
    )
}

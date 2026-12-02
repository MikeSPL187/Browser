package dev.sk2andy.materialbrowser.ui.theme.v5

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * v5 shapes (system-v5.md, section 3). Corners are smoothed like a superellipse: each corner is a
 * cubic run-in, a circular arc whose radius is the token, and a cubic run-out, so the curvature
 * grows gradually instead of jumping where the straight side meets the arc. Smoothing 0.6 spreads
 * a corner over up to 1.6 radii of each side; a short side lowers the smoothing first, then the
 * radius. `full` is always a plain capsule.
 */

/** Smoothing of every v5 corner. */
const val V5_CORNER_SMOOTHING = 0.6f

@Immutable
data class V5ShapeScale(
    /** 8 dp: settings icon tiles, small tags. */
    val xs: Shape,
    /** 12 dp: grouped lists, the search field, keys. */
    val s: Shape,
    /** 16 dp: tab cards, pinned sites, blocks inside a sheet. */
    val m: Shape,
    /** 24 dp: cards on the new tab, the link preview. */
    val l: Shape,
    /** 32 dp: the top of sheets, the lock screen window. */
    val xl: Shape,
    /** Radius = height / 2: everything in the bar, buttons, chips, switches. */
    val full: Shape,
    /** A sheet: [xl] on top, square at the bottom edge. */
    val sheet: Shape,
)

object V5Shapes {
    val radiusXs: Dp = 8.dp
    val radiusS: Dp = 12.dp
    val radiusM: Dp = 16.dp
    val radiusL: Dp = 24.dp
    val radiusXl: Dp = 32.dp

    val default: V5ShapeScale = V5ShapeScale(
        xs = SmoothCornerShape(radiusXs),
        s = SmoothCornerShape(radiusS),
        m = SmoothCornerShape(radiusM),
        l = SmoothCornerShape(radiusL),
        xl = SmoothCornerShape(radiusXl),
        full = RoundedCornerShape(percent = 50),
        sheet = SmoothCornerShape(topStart = radiusXl, topEnd = radiusXl, bottomEnd = 0.dp, bottomStart = 0.dp),
    )

    /** Concentric radius of a shape inset by [padding] in a parent of [parentRadius] (never below 0). */
    fun concentric(parentRadius: Dp, padding: Dp): Dp = (parentRadius - padding).coerceAtLeast(0.dp)

    /** Pre-allocated step shapes from 0 dp up to [maxRadius] for allocation-free 120 Hz corner morphing. */
    fun smoothCornerSteps(maxRadius: Dp, steps: Int = DEFAULT_MORPH_STEPS): Array<Shape> {
        val count = steps.coerceAtLeast(1)
        return Array(count + 1) { index ->
            if (index == 0) {
                RectangleShape
            } else {
                SmoothCornerShape(maxRadius * (index.toFloat() / count))
            }
        }
    }

    /** Selects the nearest pre-allocated shape from [steps] for [fraction] in `0f..1f`. */
    fun stepShape(steps: Array<Shape>, fraction: Float): Shape {
        val clamped = fraction.coerceIn(0f, 1f)
        val index = (clamped * (steps.size - 1)).roundToInt().coerceIn(0, steps.size - 1)
        return steps[index]
    }

    private const val DEFAULT_MORPH_STEPS = 32
}

/** A rounded rectangle with smoothed (superellipse-like) corners. */
@Immutable
class SmoothCornerShape(
    private val topStart: Dp,
    private val topEnd: Dp,
    private val bottomEnd: Dp,
    private val bottomStart: Dp,
    private val smoothing: Float = V5_CORNER_SMOOTHING,
) : Shape {
    constructor(radius: Dp, smoothing: Float = V5_CORNER_SMOOTHING) :
        this(radius, radius, radius, radius, smoothing)

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val ltr = layoutDirection == LayoutDirection.Ltr
        val topStartPx: Float
        val topEndPx: Float
        val bottomEndPx: Float
        val bottomStartPx: Float
        with(density) {
            topStartPx = topStart.toPx()
            topEndPx = topEnd.toPx()
            bottomEndPx = bottomEnd.toPx()
            bottomStartPx = bottomStart.toPx()
        }
        // Clockwise from the top-left corner, in physical (left/right) order.
        val topLeft = if (ltr) topStartPx else topEndPx
        val topRight = if (ltr) topEndPx else topStartPx
        val bottomRight = if (ltr) bottomEndPx else bottomStartPx
        val bottomLeft = if (ltr) bottomStartPx else bottomEndPx
        if (topLeft + topRight + bottomRight + bottomLeft == 0f) {
            return Outline.Rectangle(size.toRect())
        }
        return Outline.Generic(smoothRectPath(size, topLeft, topRight, bottomRight, bottomLeft, smoothing))
    }

    override fun equals(other: Any?): Boolean = other is SmoothCornerShape &&
        topStart == other.topStart && topEnd == other.topEnd && bottomEnd == other.bottomEnd &&
        bottomStart == other.bottomStart && smoothing == other.smoothing

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        result = 31 * result + smoothing.hashCode()
        return result
    }

    override fun toString(): String =
        "SmoothCornerShape(topStart=$topStart, topEnd=$topEnd, bottomEnd=$bottomEnd, " +
            "bottomStart=$bottomStart, smoothing=$smoothing)"
}

/**
 * The measurements of one smoothed corner, along its two sides from the corner point.
 * [extent] is how far the corner reaches along each side; [a], [b] are the run-in handles, [c], [d]
 * the run-in end point; [arcDegrees] the sweep of the circular part.
 */
internal data class SmoothCorner(
    val radius: Float,
    val extent: Float,
    val a: Float,
    val b: Float,
    val c: Float,
    val d: Float,
    val arcDegrees: Float,
)

/**
 * Corner geometry for [radius] with [smoothing] when the corner may reach at most [budget] along
 * each side. Too short a side lowers the smoothing first, then the radius.
 */
internal fun smoothCorner(radius: Float, smoothing: Float, budget: Float): SmoothCorner {
    val r = min(radius, budget).coerceAtLeast(0f)
    if (r == 0f) return SmoothCorner(0f, 0f, 0f, 0f, 0f, 0f, 0f)
    val s = min(smoothing.coerceIn(0f, 1f), budget / r - 1f).coerceAtLeast(0f)
    val extent = (1f + s) * r
    val arcDegrees = 90f * (1f - s)
    val arcChord = sin(rad(arcDegrees / 2f)) * r * sqrt(2f)
    val alpha = (90f - arcDegrees) / 2f
    val p3ToP4 = r * tan(rad(alpha / 2f))
    val beta = 45f * s
    val c = p3ToP4 * cos(rad(beta))
    val d = c * tan(rad(beta))
    val b = (extent - arcChord - c - d) / 3f
    val a = 2f * b
    return SmoothCorner(r, extent, a, b, c, d, arcDegrees)
}

private fun smoothCornerExtent(radius: Float, smoothing: Float, budget: Float): Float {
    val r = min(radius, budget).coerceAtLeast(0f)
    if (r == 0f) return 0f
    val s = min(smoothing.coerceIn(0f, 1f), budget / r - 1f).coerceAtLeast(0f)
    return (1f + s) * r
}

private fun rad(degrees: Float): Float = (degrees * Math.PI / 180.0).toFloat()

/**
 * Writes the path clockwise in screen coordinates into a reusable [path] without allocating
 * corner lists, triples, point objects, or a new [Path].
 */
internal fun writeSmoothRectPath(
    path: Path,
    size: Size,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
    smoothing: Float = V5_CORNER_SMOOTHING,
) {
    val budget = min(size.width, size.height) / 2f
    val w = size.width
    val h = size.height
    path.rewind()
    path.moveTo(smoothCornerExtent(topLeft, smoothing, budget), 0f)
    // Top-right, bottom-right, bottom-left, top-left — clockwise.
    appendSmoothCorner(path, w, 0f, 1f, 0f, 0f, 1f, topRight, smoothing, budget)
    appendSmoothCorner(path, w, h, 0f, 1f, -1f, 0f, bottomRight, smoothing, budget)
    appendSmoothCorner(path, 0f, h, -1f, 0f, 0f, -1f, bottomLeft, smoothing, budget)
    appendSmoothCorner(path, 0f, 0f, 0f, -1f, 1f, 0f, topLeft, smoothing, budget)
    path.close()
}

/**
 * The path, clockwise in screen coordinates. Each corner is written sequentially without allocating
 * corner lists, triples, or point objects.
 */
internal fun smoothRectPath(
    size: Size,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
    smoothing: Float,
): Path = Path().also {
    writeSmoothRectPath(it, size, topLeft, topRight, bottomRight, bottomLeft, smoothing)
}

private fun appendSmoothCorner(
    path: Path,
    cornerX: Float,
    cornerY: Float,
    intoX: Float,
    intoY: Float,
    outX: Float,
    outY: Float,
    radius: Float,
    smoothing: Float,
    budget: Float,
) {
    val r = min(radius, budget).coerceAtLeast(0f)
    if (r == 0f) {
        path.lineTo(cornerX, cornerY)
        return
    }
    val s = min(smoothing.coerceIn(0f, 1f), budget / r - 1f).coerceAtLeast(0f)
    val e = (1f + s) * r
    val arcDegrees = 90f * (1f - s)
    val arcChord = sin(rad(arcDegrees / 2f)) * r * sqrt(2f)
    val alpha = (90f - arcDegrees) / 2f
    val p3ToP4 = r * tan(rad(alpha / 2f))
    val beta = 45f * s
    val c = p3ToP4 * cos(rad(beta))
    val d = c * tan(rad(beta))
    val b = (e - arcChord - c - d) / 3f
    val a = 2f * b

    path.lineTo(cornerX - intoX * e, cornerY - intoY * e)

    val runInAlong = e - a - b - c
    val runInEndX = cornerX - intoX * runInAlong + outX * d
    val runInEndY = cornerY - intoY * runInAlong + outY * d
    path.cubicTo(
        cornerX - intoX * (e - a),
        cornerY - intoY * (e - a),
        cornerX - intoX * (e - a - b),
        cornerY - intoY * (e - a - b),
        runInEndX,
        runInEndY,
    )

    val runOutStartX = cornerX - intoX * d + outX * runInAlong
    val runOutStartY = cornerY - intoY * d + outY * runInAlong
    val centerX = cornerX - intoX * r + outX * r
    val centerY = cornerY - intoY * r + outY * r
    arcToFloats(path, runInEndX, runInEndY, runOutStartX, runOutStartY, centerX, centerY, r, arcDegrees)

    path.cubicTo(
        cornerX + outX * (e - a - b),
        cornerY + outY * (e - a - b),
        cornerX + outX * (e - a),
        cornerY + outY * (e - a),
        cornerX + outX * e,
        cornerY + outY * e,
    )
}

/** A clockwise circular arc from `(fromX, fromY)` to `(toX, toY)` around `(centerX, centerY)`. */
private fun arcToFloats(
    path: Path,
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    centerX: Float,
    centerY: Float,
    radius: Float,
    sweepDegrees: Float,
) {
    if (sweepDegrees <= 0f) {
        path.lineTo(toX, toY)
        return
    }
    val handle = 4f / 3f * tan(rad(sweepDegrees / 4f)) * radius
    val rx1 = fromX - centerX
    val ry1 = fromY - centerY
    val len1 = sqrt(rx1 * rx1 + ry1 * ry1)
    val tx1 = if (len1 == 0f) 0f else -ry1 / len1
    val ty1 = if (len1 == 0f) 0f else rx1 / len1

    val rx2 = toX - centerX
    val ry2 = toY - centerY
    val len2 = sqrt(rx2 * rx2 + ry2 * ry2)
    val tx2 = if (len2 == 0f) 0f else -ry2 / len2
    val ty2 = if (len2 == 0f) 0f else rx2 / len2

    path.cubicTo(
        fromX + tx1 * handle,
        fromY + ty1 * handle,
        toX - tx2 * handle,
        toY - ty2 * handle,
        toX,
        toY,
    )
}

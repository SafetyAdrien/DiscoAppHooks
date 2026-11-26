package app.discoapphooks.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Squircle ("continuous corners") — Discord's shape for *things* (servers,
 * apps, buttons, inputs, containers) while people stay circles.
 *
 * Implements Figma's corner-smoothing construction: each corner is a cubic
 * lead-in, a shortened circular arc and a cubic lead-out, so curvature
 * changes gradually instead of jumping at the tangent points.
 */
class SquircleShape(private val radius: Dp, private val smoothing: Float = 0.6f) : Shape {

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r0 = with(density) { radius.toPx() }
        return Outline.Generic(squirclePath(size, r0, smoothing))
    }

    override fun equals(other: Any?) = other is SquircleShape && other.radius == radius && other.smoothing == smoothing
    override fun hashCode() = radius.hashCode() * 31 + smoothing.hashCode()
}

private fun rad(deg: Float) = deg * PI.toFloat() / 180f

/** Cubic segments of one corner in a local frame: corner point at (0,0),
 *  incoming edge along +x from the left, outgoing edge along +y. */
private fun cornerSegments(r: Float, smoothingIn: Float, budget: Float): List<FloatArray> {
    val radius = min(r, budget)
    if (radius <= 0f) return emptyList()
    var s = smoothingIn
    var p = (1 + s) * radius
    if (p > budget) {
        s = min(s, budget / radius - 1f).coerceAtLeast(0f)
        p = min(p, budget)
    }
    val arcMeasure = 90f * (1 - s)
    val arcLen = sin(rad(arcMeasure / 2)) * radius * sqrt(2f)
    val alpha = (90f - arcMeasure) / 2
    val p3p4 = radius * tan(rad(alpha / 2))
    val beta = 45f * s
    val c = p3p4 * cos(rad(beta))
    val d = c * tan(rad(beta))
    val b = (p - arcLen - c - d) / 3
    val a = 2 * b

    val sx = -p
    // lead-in cubic: start (sx,0)
    val e1x = sx + a + b + c
    val e1y = d
    val seg1 = floatArrayOf(sx + a, 0f, sx + a + b, 0f, e1x, e1y)
    // arc around (-radius, radius), approximated by one cubic
    val ox = -radius
    val oy = radius
    val e2x = e1x + arcLen
    val e2y = e1y + arcLen
    val t1 = atan2(e1y - oy, e1x - ox)
    val t2 = atan2(e2y - oy, e2x - ox)
    val k = 4f / 3f * tan((t2 - t1) / 4f) * radius
    val seg2 = floatArrayOf(
        e1x - k * sin(t1), e1y + k * cos(t1),
        e2x + k * sin(t2), e2y - k * cos(t2),
        e2x, e2y,
    )
    // lead-out cubic: ends at (0, p)
    val seg3 = floatArrayOf(e2x + d, e2y + c, e2x + d, e2y + b + c, 0f, p)
    return listOf(floatArrayOf(sx, 0f), seg1, seg2, seg3)
}

fun squirclePath(size: Size, radius: Float, smoothing: Float): Path {
    val w = size.width
    val h = size.height
    val budget = min(w, h) / 2
    val segs = cornerSegments(radius, smoothing, budget)
    val path = Path()
    if (segs.isEmpty()) {
        path.addRect(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
        return path
    }
    // Local corner frame → each corner of the rectangle.
    val corners: List<(Float, Float) -> Offset> = listOf(
        { x, y -> Offset(w + x, y) },        // top-right
        { x, y -> Offset(w - y, h + x) },    // bottom-right
        { x, y -> Offset(-x, h - y) },       // bottom-left
        { x, y -> Offset(y, -x) },           // top-left
    )
    corners.forEachIndexed { i, map ->
        val start = map(segs[0][0], segs[0][1])
        if (i == 0) path.moveTo(start.x, start.y) else path.lineTo(start.x, start.y)
        for (seg in segs.drop(1)) {
            val c1 = map(seg[0], seg[1])
            val c2 = map(seg[2], seg[3])
            val e = map(seg[4], seg[5])
            path.cubicTo(c1.x, c1.y, c2.x, c2.y, e.x, e.y)
        }
    }
    path.close()
    return path
}

/** Discord-style shape scale. */
object Shapes {
    val xs = SquircleShape(6.dp)
    val sm = SquircleShape(8.dp)
    val md = SquircleShape(12.dp)
    val lg = SquircleShape(16.dp)
    val xl = SquircleShape(24.dp)
}

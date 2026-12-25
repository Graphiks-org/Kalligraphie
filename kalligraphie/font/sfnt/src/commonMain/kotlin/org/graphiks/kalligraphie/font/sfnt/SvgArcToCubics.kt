package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontOperationResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val TURN: Double = 2.0 * PI
private const val QUARTER_TURN: Double = PI / 2.0

/**
 * Draws an elliptical arc with cubic segments, by the endpoint-to-center conversion of the SVG implementation
 * notes (F.6.5). The arc goes from (`x0`, `y0`) to (`x1`, `y1`) on the ellipse of radii [rx] and [ry], rotated by
 * [rotationDegrees]; [largeArc] takes the arc of more than half a turn, [sweep] the one of increasing angle
 * (clockwise on screen).
 *
 * Radii that cannot reach both endpoints are scaled up until they can. The arc is cut into at most four equal
 * segments of at most a quarter turn, each one cubic segment with its controls at `4/3 * tan(sweep / 4)` along the
 * tangents. A rotation of any finite magnitude is read modulo a turn. Coincident endpoints draw nothing; a zero
 * radius draws a straight line.
 */
internal fun svgArcToCubics(
    x0: Double,
    y0: Double,
    rx: Double,
    ry: Double,
    rotationDegrees: Double,
    largeArc: Boolean,
    sweep: Boolean,
    x1: Double,
    y1: Double,
): FontOperationResult<List<RawPathCommand>> {
    if (x0 == x1 && y0 == y1) return FontOperationResult.Success(emptyList())
    var radiusX = abs(rx)
    var radiusY = abs(ry)
    if (radiusX == 0.0 || radiusY == 0.0) return FontOperationResult.Success(listOf(RawPathCommand.LineTo(Point(x1, y1))))
    // The whole turns are dropped first: past 5.7e307 degrees the product with pi is not finite, and sine and
    // cosine of a huge angle depend on the platform.
    val phi = (rotationDegrees % 360.0) * PI / 180.0
    val cosPhi = cos(phi)
    val sinPhi = sin(phi)
    val halfDx = (x0 - x1) / 2.0
    val halfDy = (y0 - y1) / 2.0
    val x0p = cosPhi * halfDx + sinPhi * halfDy
    val y0p = -sinPhi * halfDx + cosPhi * halfDy
    val reach = x0p * x0p / (radiusX * radiusX) + y0p * y0p / (radiusY * radiusY)
    if (reach > 1.0) {
        val scale = sqrt(reach)
        radiusX *= scale
        radiusY *= scale
    }
    val numerator = radiusX * radiusX * radiusY * radiusY - radiusX * radiusX * y0p * y0p - radiusY * radiusY * x0p * x0p
    val denominator = radiusX * radiusX * y0p * y0p + radiusY * radiusY * x0p * x0p
    val coefficient = (if (largeArc != sweep) 1.0 else -1.0) * sqrt((numerator / denominator).coerceAtLeast(0.0))
    val centreXp = coefficient * radiusX * y0p / radiusY
    val centreYp = coefficient * -radiusY * x0p / radiusX
    val centreX = cosPhi * centreXp - sinPhi * centreYp + (x0 + x1) / 2.0
    val centreY = sinPhi * centreXp + cosPhi * centreYp + (y0 + y1) / 2.0
    val startAngle = atan2((y0p - centreYp) / radiusY, (x0p - centreXp) / radiusX)
    var sweepAngle = atan2((-y0p - centreYp) / radiusY, (-x0p - centreXp) / radiusX) - startAngle
    if (!sweep && sweepAngle > 0.0) sweepAngle -= TURN
    if (sweep && sweepAngle < 0.0) sweepAngle += TURN
    // A quarter-turn count within a millionth of a whole number is that number (a millionth of a quarter turn is
    // 1.6e-6 radian): an arc of exactly a half turn keeps two segments whatever the rounding of its centre and
    // angles, instead of gaining a third of almost no length.
    val segments = ceil(abs(sweepAngle) / QUARTER_TURN - 1e-6).toInt().coerceAtLeast(1)

    fun at(angle: Double): Point = Point(
        centreX + radiusX * cos(angle) * cosPhi - radiusY * sin(angle) * sinPhi,
        centreY + radiusX * cos(angle) * sinPhi + radiusY * sin(angle) * cosPhi,
    )

    fun tangentAt(angle: Double): Point = Point(
        -radiusX * sin(angle) * cosPhi - radiusY * cos(angle) * sinPhi,
        -radiusX * sin(angle) * sinPhi + radiusY * cos(angle) * cosPhi,
    )

    val commands = ArrayList<RawPathCommand>(segments)
    for (index in 0 until segments) {
        val from = startAngle + sweepAngle * index / segments
        val to = startAngle + sweepAngle * (index + 1) / segments
        val alpha = 4.0 / 3.0 * tan((to - from) / 4.0)
        val start = at(from)
        val end = if (index == segments - 1) Point(x1, y1) else at(to)
        val startTangent = tangentAt(from)
        val endTangent = tangentAt(to)
        commands += RawPathCommand.CubicTo(
            control1 = Point(start.x + alpha * startTangent.x, start.y + alpha * startTangent.y),
            control2 = Point(end.x - alpha * endTangent.x, end.y - alpha * endTangent.y),
            endpoint = end,
        )
    }
    return FontOperationResult.Success(commands)
}

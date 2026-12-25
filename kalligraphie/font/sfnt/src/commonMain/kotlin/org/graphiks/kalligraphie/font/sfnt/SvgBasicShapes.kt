package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontOperationResult

/**
 * The path of a `polygon` or of a `polyline`: one `MoveTo`, one `LineTo` per further point, then `Close`. A
 * polyline is filled, so its contour closes as a polygon's does. [points] must hold at least [minimumPoints]
 * whole coordinate couples; anything else is invalid data.
 */
internal fun svgPointsPath(
    points: String,
    minimumPoints: Int,
): FontOperationResult<List<RawPathCommand>> {
    val coordinates = readSvgNumbers(points)
    if (coordinates == null || coordinates.size % 2 != 0 || coordinates.size < 2 * minimumPoints) {
        return svgInvalid("font.svg.invalid-shape", "SVG points must form at least $minimumPoints whole coordinate couples.")
    }
    val commands = ArrayList<RawPathCommand>(coordinates.size / 2 + 1)
    commands += RawPathCommand.MoveTo(Point(coordinates[0], coordinates[1]))
    var index = 2
    while (index < coordinates.size) {
        commands += RawPathCommand.LineTo(Point(coordinates[index], coordinates[index + 1]))
        index += 2
    }
    commands += RawPathCommand.Close
    return FontOperationResult.Success(commands)
}

/** The constant of the cubic approximation of a quarter circle: 4/3 * (sqrt(2) - 1). */
private const val CUBIC_ARC: Double = 0.5522847498307936

/**
 * The cubic that draws the quadratic Bezier from [start] through [control] to [end]: an exact change of basis,
 * with each control at two thirds of the way from its end towards the quadratic control.
 */
internal fun quadraticToCubic(
    start: Point,
    control: Point,
    end: Point,
): RawPathCommand.CubicTo {
    fun towards(from: Point, to: Point) = Point(from.x + (to.x - from.x) * 2.0 / 3.0, from.y + (to.y - from.y) * 2.0 / 3.0)
    return RawPathCommand.CubicTo(towards(start, control), towards(end, control), end)
}

/**
 * The path of a `circle` or an `ellipse` of radii [rx] and [ry] centred on (`cx`, `cy`): four cubic arcs, one per
 * quadrant, clockwise in document coordinates, from the rightmost point back to it. The radii must be non-negative.
 */
internal fun svgEllipsePath(
    cx: Double,
    cy: Double,
    rx: Double,
    ry: Double,
): List<RawPathCommand> {
    val kx = rx * CUBIC_ARC
    val ky = ry * CUBIC_ARC
    return listOf(
        RawPathCommand.MoveTo(Point(cx + rx, cy)),
        RawPathCommand.CubicTo(Point(cx + rx, cy + ky), Point(cx + kx, cy + ry), Point(cx, cy + ry)),
        RawPathCommand.CubicTo(Point(cx - kx, cy + ry), Point(cx - rx, cy + ky), Point(cx - rx, cy)),
        RawPathCommand.CubicTo(Point(cx - rx, cy - ky), Point(cx - kx, cy - ry), Point(cx, cy - ry)),
        RawPathCommand.CubicTo(Point(cx + kx, cy - ry), Point(cx + rx, cy - ky), Point(cx + rx, cy)),
        RawPathCommand.Close,
    )
}

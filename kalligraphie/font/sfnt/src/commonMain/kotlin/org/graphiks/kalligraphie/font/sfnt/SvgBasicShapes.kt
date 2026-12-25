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

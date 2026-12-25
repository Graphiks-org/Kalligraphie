package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult

/** An SVG `viewBox`: the rectangle of a document, in user units, that the em square shows. */
internal data class SvgViewBox(
    val minX: Double,
    val minY: Double,
    val width: Double,
    val height: Double,
)

/** How a document is placed in the em square: `(x, y)` becomes `(x * scale + dx, y * scale + dy)`, in font units. */
internal data class SvgPlacement(
    val scale: Double,
    val dx: Double,
    val dy: Double,
)

/**
 * Reads the four numbers of a `viewBox` with the path-data grammar, separated by whitespace and/or commas. The
 * sides must be finite and positive: anything else is invalid data.
 */
internal fun parseSvgViewBox(value: String): FontOperationResult<SvgViewBox> {
    val coordinates = readSvgNumberList(value, 4) ?: return invalidSvgViewBox(INVALID_VIEW_BOX)
    val viewBox = SvgViewBox(coordinates[0], coordinates[1], coordinates[2], coordinates[3])
    if (viewBox.width <= 0.0 || viewBox.height <= 0.0) return invalidSvgViewBox(INVALID_VIEW_BOX)
    return FontOperationResult.Success(viewBox)
}

private const val INVALID_VIEW_BOX: String = "SVG viewBox needs four finite numbers with positive width and height."

/**
 * Places a document in the em square of a face with [unitsPerEm] units per em, as the OpenType specification
 * defines it: the initial viewport is the em square, and the [viewBox] fits into it with a uniform scale, centred
 * on both axes (`xMidYMid meet`).
 */
internal fun svgRootPlacement(
    viewBox: SvgViewBox,
    unitsPerEm: Int,
): FontOperationResult<SvgPlacement> {
    val side = unitsPerEm.toDouble()
    val scale = minOf(side / viewBox.width, side / viewBox.height)
    val placement = SvgPlacement(
        scale = scale,
        dx = side / 2.0 - (viewBox.minX + viewBox.width / 2.0) * scale,
        dy = side / 2.0 - (viewBox.minY + viewBox.height / 2.0) * scale,
    )
    if (!placement.scale.isFinite() || !placement.dx.isFinite() || !placement.dy.isFinite()) {
        return invalidSvgViewBox("SVG viewBox placement exceeds the portable coordinate domain.")
    }
    return FontOperationResult.Success(placement)
}

private fun invalidSvgViewBox(message: String): FontOperationResult.Failure =
    FontOperationResult.Failure(FontError.FontDataFailure("font.svg.invalid-view-box", message, FontDiagnosticLocation.Table("SVG ")))

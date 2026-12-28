package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontOperationResult

/** An SVG `viewBox`: the rectangle of a document, in user units, that its viewport shows. */
internal data class SvgViewBox(
    val minX: Double,
    val minY: Double,
    val width: Double,
    val height: Double,
)

/** The viewport of a document, in user units, that the em square shows. */
internal data class SvgViewport(
    val width: Double,
    val height: Double,
)

/**
 * How a document is placed in the em square: a point `(x, y)` of the document, y down, becomes
 * `(x * scaleX + dx, y * scaleY + dy)` in font units.
 */
internal data class SvgPlacement(
    val scaleX: Double,
    val scaleY: Double,
    val dx: Double,
    val dy: Double,
)

/**
 * How a `viewBox` fits into its viewport: the alignment of each axis (`0.0`, `0.5` or `1.0`), `slice` instead of
 * `meet`, or `none` (each axis its own scale, no offset).
 */
internal data class SvgAspectRatio(
    val alignX: Double,
    val alignY: Double,
    val slice: Boolean = false,
    val none: Boolean = false,
) {
    companion object {
        /** The default of SVG: centred on both axes, the whole `viewBox` visible. */
        val X_MID_Y_MID_MEET: SvgAspectRatio = SvgAspectRatio(0.5, 0.5)
    }
}

private val SVG_ALIGNMENTS: Map<String, Pair<Double, Double>> = mapOf(
    "xMinYMin" to (0.0 to 0.0),
    "xMinYMid" to (0.0 to 0.5),
    "xMinYMax" to (0.0 to 1.0),
    "xMidYMin" to (0.5 to 0.0),
    "xMidYMid" to (0.5 to 0.5),
    "xMidYMax" to (0.5 to 1.0),
    "xMaxYMin" to (1.0 to 0.0),
    "xMaxYMid" to (1.0 to 0.5),
    "xMaxYMax" to (1.0 to 1.0),
)

/**
 * Reads the four numbers of a `viewBox` with the path-data grammar, separated by whitespace and/or commas. The
 * sides must be finite and positive: anything else is invalid data. When [allowZero] is true (standalone
 * documents), zero width or height is accepted: it means a document that paints no ink.
 */
internal fun parseSvgViewBox(value: String, allowZero: Boolean = false): FontOperationResult<SvgViewBox> {
    val coordinates = readSvgNumberList(value, 4) ?: return invalidSvg("font.svg.invalid-view-box", INVALID_VIEW_BOX)
    val viewBox = SvgViewBox(coordinates[0], coordinates[1], coordinates[2], coordinates[3])
    if (viewBox.width < 0.0 || viewBox.height < 0.0) return invalidSvg("font.svg.invalid-view-box", INVALID_VIEW_BOX)
    if (!allowZero && (viewBox.width <= 0.0 || viewBox.height <= 0.0)) {
        return invalidSvg("font.svg.invalid-view-box", INVALID_VIEW_BOX)
    }
    return FontOperationResult.Success(viewBox)
}

private const val INVALID_VIEW_BOX: String = "SVG viewBox needs four finite numbers with positive width and height."

/**
 * Reads `preserveAspectRatio`: one of the nine alignments of SVG 1.1, followed by `meet` (the default) or
 * `slice`, or `none`. The `defer` keyword is valid SVG 1.1, for images: this subset does not read it.
 */
internal fun parseSvgAspectRatio(value: String): FontOperationResult<SvgAspectRatio> {
    val words = value.split(' ', '\t', '\r', '\n').filter { it.isNotEmpty() }
    if (words.firstOrNull() == "defer") return svgUnsupported("SVG defer preserveAspectRatio is not supported.")
    val alignment = SVG_ALIGNMENTS[words.firstOrNull()]
    val aspect = when {
        words == listOf("none") -> SvgAspectRatio(0.0, 0.0, none = true)
        alignment != null && words.size <= 2 -> {
            val slice = when (words.getOrNull(1) ?: "meet") {
                "meet" -> false
                "slice" -> true
                else -> return invalidSvg("font.svg.invalid-preserve-aspect-ratio", INVALID_ASPECT_RATIO)
            }
            SvgAspectRatio(alignment.first, alignment.second, slice = slice)
        }
        else -> return invalidSvg("font.svg.invalid-preserve-aspect-ratio", INVALID_ASPECT_RATIO)
    }
    return FontOperationResult.Success(aspect)
}

private const val INVALID_ASPECT_RATIO: String = "SVG preserveAspectRatio is invalid."

/** The units of a length in SVG 1.1 other than user units and `px`: valid data that has no meaning in a font. */
private val UNREAD_LENGTH_UNITS: List<String> = listOf("em", "ex", "in", "cm", "mm", "pt", "pc", "%")

/**
 * Reads a length of the root `svg`: a number in user units, or in `px`; finite and positive. A number in
 * another unit of SVG 1.1 is valid data this subset does not read; anything else is malformed.
 *
 * When [allowZero] is true (standalone documents), a zero length is accepted: a zero-sized viewport or
 * viewBox means a document that paints no ink, which the standalone reader reports as `null`.
 */
internal fun parseSvgRootLength(value: String, name: String, allowZero: Boolean = false): FontOperationResult<Double> {
    val text = value.trim(' ', '\t', '\r', '\n')
    val numberText = if (text.endsWith("px")) text.dropLast(2) else text
    val length = readSvgNumberList(numberText, 1)?.get(0)
    if (length != null && (length > 0.0 || (allowZero && length == 0.0))) return FontOperationResult.Success(length)
    val unit = UNREAD_LENGTH_UNITS.firstOrNull { text.endsWith(it) }
    if (unit != null && readSvgNumberList(text.dropLast(unit.length), 1) != null) {
        return svgUnsupported("SVG root $name in $unit is not supported: user units or px only.")
    }
    return invalidSvg("font.svg.invalid-viewport", "SVG root $name must be a positive length in user units or px.")
}

/**
 * Places a document in the em square of a face with [unitsPerEm] units per em, as the OpenType specification
 * defines it. The [viewBox] fits into the [viewport] (the em square in user units by default) as [aspect] says;
 * the viewport then fills the em square.
 */
internal fun svgRootPlacement(
    viewBox: SvgViewBox,
    unitsPerEm: Int,
    aspect: SvgAspectRatio = SvgAspectRatio.X_MID_Y_MID_MEET,
    viewport: SvgViewport = SvgViewport(unitsPerEm.toDouble(), unitsPerEm.toDouble()),
): FontOperationResult<SvgPlacement> {
    val fitX = viewport.width / viewBox.width
    val fitY = viewport.height / viewBox.height
    val (scaleX, scaleY) = when {
        aspect.none -> fitX to fitY
        aspect.slice -> maxOf(fitX, fitY) to maxOf(fitX, fitY)
        else -> minOf(fitX, fitY) to minOf(fitX, fitY)
    }
    val alignX = if (aspect.none) 0.0 else aspect.alignX
    val alignY = if (aspect.none) 0.0 else aspect.alignY
    return placementOf(
        viewBox.minX, viewBox.minY, viewBox.width, viewBox.height, scaleX, scaleY, alignX, alignY, viewport, unitsPerEm,
        "font.svg.invalid-view-box",
    )
}

/** Places a document without a `viewBox` in the em square: its [viewport] fills it, axis by axis. */
internal fun svgRootScale(
    viewport: SvgViewport,
    unitsPerEm: Int,
): FontOperationResult<SvgPlacement> =
    placementOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, viewport, unitsPerEm, "font.svg.invalid-viewport")

/** Places a document; a placement outside the finite domain fails as [overflowCode], or as an invalid viewport when the
 * viewport itself cannot be mapped to the em square.
 */
private fun placementOf(
    minX: Double,
    minY: Double,
    width: Double,
    height: Double,
    scaleX: Double,
    scaleY: Double,
    alignX: Double,
    alignY: Double,
    viewport: SvgViewport,
    unitsPerEm: Int,
    overflowCode: String,
): FontOperationResult<SvgPlacement> {
    val toEmX = unitsPerEm.toDouble() / viewport.width
    val toEmY = unitsPerEm.toDouble() / viewport.height
    val placement = SvgPlacement(
        scaleX = scaleX * toEmX,
        scaleY = scaleY * toEmY,
        dx = (alignX * viewport.width - (minX + alignX * width) * scaleX) * toEmX,
        dy = (alignY * viewport.height - (minY + alignY * height) * scaleY) * toEmY,
    )
    if (!placement.scaleX.isFinite() || !placement.scaleY.isFinite() || !placement.dx.isFinite() || !placement.dy.isFinite()) {
        // A viewport that cannot be mapped to the em square is the viewport's doing; what remains is the viewBox's.
        val cause = if (toEmX.isFinite() && toEmY.isFinite()) overflowCode else "font.svg.invalid-viewport"
        return invalidSvg(cause, "SVG document placement exceeds the portable coordinate domain.")
    }
    return FontOperationResult.Success(placement)
}

private fun invalidSvg(code: String, message: String): FontOperationResult.Failure = svgInvalid(code, message)

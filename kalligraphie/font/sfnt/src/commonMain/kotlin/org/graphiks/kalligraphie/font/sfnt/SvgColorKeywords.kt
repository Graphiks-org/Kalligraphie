package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColor
import kotlin.math.roundToInt

/** The 147 color keywords of SVG 1.1, by lowercase name. */
internal val SVG_COLOR_KEYWORDS: Map<String, GlyphColor> = mapOf(
    "aliceblue" to GlyphColor(0xF0, 0xF8, 0xFF),
    "antiquewhite" to GlyphColor(0xFA, 0xEB, 0xD7),
    "aqua" to GlyphColor(0x00, 0xFF, 0xFF),
    "aquamarine" to GlyphColor(0x7F, 0xFF, 0xD4),
    "azure" to GlyphColor(0xF0, 0xFF, 0xFF),
    "beige" to GlyphColor(0xF5, 0xF5, 0xDC),
    "bisque" to GlyphColor(0xFF, 0xE4, 0xC4),
    "black" to GlyphColor(0x00, 0x00, 0x00),
    "blanchedalmond" to GlyphColor(0xFF, 0xEB, 0xCD),
    "blue" to GlyphColor(0x00, 0x00, 0xFF),
    "blueviolet" to GlyphColor(0x8A, 0x2B, 0xE2),
    "brown" to GlyphColor(0xA5, 0x2A, 0x2A),
    "burlywood" to GlyphColor(0xDE, 0xB8, 0x87),
    "cadetblue" to GlyphColor(0x5F, 0x9E, 0xA0),
    "chartreuse" to GlyphColor(0x7F, 0xFF, 0x00),
    "chocolate" to GlyphColor(0xD2, 0x69, 0x1E),
    "coral" to GlyphColor(0xFF, 0x7F, 0x50),
    "cornflowerblue" to GlyphColor(0x64, 0x95, 0xED),
    "cornsilk" to GlyphColor(0xFF, 0xF8, 0xDC),
    "crimson" to GlyphColor(0xDC, 0x14, 0x3C),
    "cyan" to GlyphColor(0x00, 0xFF, 0xFF),
    "darkblue" to GlyphColor(0x00, 0x00, 0x8B),
    "darkcyan" to GlyphColor(0x00, 0x8B, 0x8B),
    "darkgoldenrod" to GlyphColor(0xB8, 0x86, 0x0B),
    "darkgray" to GlyphColor(0xA9, 0xA9, 0xA9),
    "darkgreen" to GlyphColor(0x00, 0x64, 0x00),
    "darkgrey" to GlyphColor(0xA9, 0xA9, 0xA9),
    "darkkhaki" to GlyphColor(0xBD, 0xB7, 0x6B),
    "darkmagenta" to GlyphColor(0x8B, 0x00, 0x8B),
    "darkolivegreen" to GlyphColor(0x55, 0x6B, 0x2F),
    "darkorange" to GlyphColor(0xFF, 0x8C, 0x00),
    "darkorchid" to GlyphColor(0x99, 0x32, 0xCC),
    "darkred" to GlyphColor(0x8B, 0x00, 0x00),
    "darksalmon" to GlyphColor(0xE9, 0x96, 0x7A),
    "darkseagreen" to GlyphColor(0x8F, 0xBC, 0x8F),
    "darkslateblue" to GlyphColor(0x48, 0x3D, 0x8B),
    "darkslategray" to GlyphColor(0x2F, 0x4F, 0x4F),
    "darkslategrey" to GlyphColor(0x2F, 0x4F, 0x4F),
    "darkturquoise" to GlyphColor(0x00, 0xCE, 0xD1),
    "darkviolet" to GlyphColor(0x94, 0x00, 0xD3),
    "deeppink" to GlyphColor(0xFF, 0x14, 0x93),
    "deepskyblue" to GlyphColor(0x00, 0xBF, 0xFF),
    "dimgray" to GlyphColor(0x69, 0x69, 0x69),
    "dimgrey" to GlyphColor(0x69, 0x69, 0x69),
    "dodgerblue" to GlyphColor(0x1E, 0x90, 0xFF),
    "firebrick" to GlyphColor(0xB2, 0x22, 0x22),
    "floralwhite" to GlyphColor(0xFF, 0xFA, 0xF0),
    "forestgreen" to GlyphColor(0x22, 0x8B, 0x22),
    "fuchsia" to GlyphColor(0xFF, 0x00, 0xFF),
    "gainsboro" to GlyphColor(0xDC, 0xDC, 0xDC),
    "ghostwhite" to GlyphColor(0xF8, 0xF8, 0xFF),
    "gold" to GlyphColor(0xFF, 0xD7, 0x00),
    "goldenrod" to GlyphColor(0xDA, 0xA5, 0x20),
    "gray" to GlyphColor(0x80, 0x80, 0x80),
    "green" to GlyphColor(0x00, 0x80, 0x00),
    "greenyellow" to GlyphColor(0xAD, 0xFF, 0x2F),
    "grey" to GlyphColor(0x80, 0x80, 0x80),
    "honeydew" to GlyphColor(0xF0, 0xFF, 0xF0),
    "hotpink" to GlyphColor(0xFF, 0x69, 0xB4),
    "indianred" to GlyphColor(0xCD, 0x5C, 0x5C),
    "indigo" to GlyphColor(0x4B, 0x00, 0x82),
    "ivory" to GlyphColor(0xFF, 0xFF, 0xF0),
    "khaki" to GlyphColor(0xF0, 0xE6, 0x8C),
    "lavender" to GlyphColor(0xE6, 0xE6, 0xFA),
    "lavenderblush" to GlyphColor(0xFF, 0xF0, 0xF5),
    "lawngreen" to GlyphColor(0x7C, 0xFC, 0x00),
    "lemonchiffon" to GlyphColor(0xFF, 0xFA, 0xCD),
    "lightblue" to GlyphColor(0xAD, 0xD8, 0xE6),
    "lightcoral" to GlyphColor(0xF0, 0x80, 0x80),
    "lightcyan" to GlyphColor(0xE0, 0xFF, 0xFF),
    "lightgoldenrodyellow" to GlyphColor(0xFA, 0xFA, 0xD2),
    "lightgray" to GlyphColor(0xD3, 0xD3, 0xD3),
    "lightgreen" to GlyphColor(0x90, 0xEE, 0x90),
    "lightgrey" to GlyphColor(0xD3, 0xD3, 0xD3),
    "lightpink" to GlyphColor(0xFF, 0xB6, 0xC1),
    "lightsalmon" to GlyphColor(0xFF, 0xA0, 0x7A),
    "lightseagreen" to GlyphColor(0x20, 0xB2, 0xAA),
    "lightskyblue" to GlyphColor(0x87, 0xCE, 0xFA),
    "lightslategray" to GlyphColor(0x77, 0x88, 0x99),
    "lightslategrey" to GlyphColor(0x77, 0x88, 0x99),
    "lightsteelblue" to GlyphColor(0xB0, 0xC4, 0xDE),
    "lightyellow" to GlyphColor(0xFF, 0xFF, 0xE0),
    "lime" to GlyphColor(0x00, 0xFF, 0x00),
    "limegreen" to GlyphColor(0x32, 0xCD, 0x32),
    "linen" to GlyphColor(0xFA, 0xF0, 0xE6),
    "magenta" to GlyphColor(0xFF, 0x00, 0xFF),
    "maroon" to GlyphColor(0x80, 0x00, 0x00),
    "mediumaquamarine" to GlyphColor(0x66, 0xCD, 0xAA),
    "mediumblue" to GlyphColor(0x00, 0x00, 0xCD),
    "mediumorchid" to GlyphColor(0xBA, 0x55, 0xD3),
    "mediumpurple" to GlyphColor(0x93, 0x70, 0xDB),
    "mediumseagreen" to GlyphColor(0x3C, 0xB3, 0x71),
    "mediumslateblue" to GlyphColor(0x7B, 0x68, 0xEE),
    "mediumspringgreen" to GlyphColor(0x00, 0xFA, 0x9A),
    "mediumturquoise" to GlyphColor(0x48, 0xD1, 0xCC),
    "mediumvioletred" to GlyphColor(0xC7, 0x15, 0x85),
    "midnightblue" to GlyphColor(0x19, 0x19, 0x70),
    "mintcream" to GlyphColor(0xF5, 0xFF, 0xFA),
    "mistyrose" to GlyphColor(0xFF, 0xE4, 0xE1),
    "moccasin" to GlyphColor(0xFF, 0xE4, 0xB5),
    "navajowhite" to GlyphColor(0xFF, 0xDE, 0xAD),
    "navy" to GlyphColor(0x00, 0x00, 0x80),
    "oldlace" to GlyphColor(0xFD, 0xF5, 0xE6),
    "olive" to GlyphColor(0x80, 0x80, 0x00),
    "olivedrab" to GlyphColor(0x6B, 0x8E, 0x23),
    "orange" to GlyphColor(0xFF, 0xA5, 0x00),
    "orangered" to GlyphColor(0xFF, 0x45, 0x00),
    "orchid" to GlyphColor(0xDA, 0x70, 0xD6),
    "palegoldenrod" to GlyphColor(0xEE, 0xE8, 0xAA),
    "palegreen" to GlyphColor(0x98, 0xFB, 0x98),
    "paleturquoise" to GlyphColor(0xAF, 0xEE, 0xEE),
    "palevioletred" to GlyphColor(0xDB, 0x70, 0x93),
    "papayawhip" to GlyphColor(0xFF, 0xEF, 0xD5),
    "peachpuff" to GlyphColor(0xFF, 0xDA, 0xB9),
    "peru" to GlyphColor(0xCD, 0x85, 0x3F),
    "pink" to GlyphColor(0xFF, 0xC0, 0xCB),
    "plum" to GlyphColor(0xDD, 0xA0, 0xDD),
    "powderblue" to GlyphColor(0xB0, 0xE0, 0xE6),
    "purple" to GlyphColor(0x80, 0x00, 0x80),
    "red" to GlyphColor(0xFF, 0x00, 0x00),
    "rosybrown" to GlyphColor(0xBC, 0x8F, 0x8F),
    "royalblue" to GlyphColor(0x41, 0x69, 0xE1),
    "saddlebrown" to GlyphColor(0x8B, 0x45, 0x13),
    "salmon" to GlyphColor(0xFA, 0x80, 0x72),
    "sandybrown" to GlyphColor(0xF4, 0xA4, 0x60),
    "seagreen" to GlyphColor(0x2E, 0x8B, 0x57),
    "seashell" to GlyphColor(0xFF, 0xF5, 0xEE),
    "sienna" to GlyphColor(0xA0, 0x52, 0x2D),
    "silver" to GlyphColor(0xC0, 0xC0, 0xC0),
    "skyblue" to GlyphColor(0x87, 0xCE, 0xEB),
    "slateblue" to GlyphColor(0x6A, 0x5A, 0xCD),
    "slategray" to GlyphColor(0x70, 0x80, 0x90),
    "slategrey" to GlyphColor(0x70, 0x80, 0x90),
    "snow" to GlyphColor(0xFF, 0xFA, 0xFA),
    "springgreen" to GlyphColor(0x00, 0xFF, 0x7F),
    "steelblue" to GlyphColor(0x46, 0x82, 0xB4),
    "tan" to GlyphColor(0xD2, 0xB4, 0x8C),
    "teal" to GlyphColor(0x00, 0x80, 0x80),
    "thistle" to GlyphColor(0xD8, 0xBF, 0xD8),
    "tomato" to GlyphColor(0xFF, 0x63, 0x47),
    "turquoise" to GlyphColor(0x40, 0xE0, 0xD0),
    "violet" to GlyphColor(0xEE, 0x82, 0xEE),
    "wheat" to GlyphColor(0xF5, 0xDE, 0xB3),
    "white" to GlyphColor(0xFF, 0xFF, 0xFF),
    "whitesmoke" to GlyphColor(0xF5, 0xF5, 0xF5),
    "yellow" to GlyphColor(0xFF, 0xFF, 0x00),
    "yellowgreen" to GlyphColor(0x9A, 0xCD, 0x32),
)

/**
 * Reads a color literal of the subset into an opaque color, or returns `null` when [value] is not one: `#RRGGBB`,
 * `#RGB` (each digit twice), one of the 147 keywords of SVG 1.1, ASCII case-insensitive, or `rgb()` of three
 * integers or three percentages separated by commas or whitespace, each rounded to nearest and clamped to
 * `0..255`. `rgba()`, an eight-digit hex, `currentColor` and `var()` are not literals: [parseSvgPaintColor] reads the
 * last two, the caller refuses the first two as out of the subset.
 */
internal fun parseSvgColorLiteral(value: String): GlyphColor? {
    SVG_COLOR_KEYWORDS[value.asciiLowercase()]?.let { return it }
    if (value.startsWith('#')) return parseHexColor(value)
    if (!value.startsWith("rgb(", ignoreCase = true) || !value.endsWith(')')) return null
    val components = rgbComponents(value.substring(4, value.length - 1)) ?: return null
    return GlyphColor(clampComponent(components[0]), clampComponent(components[1]), clampComponent(components[2]))
}

private fun String.asciiLowercase(): String {
    if (none { character -> character in 'A'..'Z' }) return this
    return buildString(length) {
        for (character in this@asciiLowercase) append(if (character in 'A'..'Z') character + 32 else character)
    }
}

/** `#RRGGBB`, or `#RGB` with each digit twice; `null` for anything else, eight digits included. */
private fun parseHexColor(value: String): GlyphColor? {
    val digits = value.substring(1).map(::hexDigit)
    val components = when (digits.size) {
        3 -> digits.map { digit -> digit?.times(17) ?: return null }
        6 -> digits.chunked(2).map { (high, low) -> high?.times(16)?.plus(low ?: return null) ?: return null }
        else -> return null
    }
    return GlyphColor(components[0], components[1], components[2])
}

private fun hexDigit(character: Char): Int? = when (character) {
    in '0'..'9' -> character - '0'
    in 'a'..'f' -> character - 'a' + 10
    in 'A'..'F' -> character - 'A' + 10
    else -> null
}

/** The three components of the body of an `rgb()`: an integer or a percentage each; `null` unless there are three. */
private fun rgbComponents(body: String): List<Double>? {
    val components = ArrayList<Double>(3)
    var index = 0
    while (true) {
        index = body.skipSeparators(index)
        val start = index
        if (index < body.length && body[index] in "+-") index += 1
        var digits = 0
        while (index < body.length && body[index] in '0'..'9') {
            index += 1
            digits += 1
        }
        if (digits == 0) return null
        val number = body.substring(start, index).toDoubleOrNull() ?: return null
        val percent = index < body.length && body[index] == '%'
        if (percent) index += 1
        components += if (percent) number * 255.0 / 100.0 else number
        val end = index
        index = body.skipSeparators(index)
        if (index == body.length) break
        if (index == end) return null
    }
    return components.takeIf { it.size == 3 }
}

private fun String.skipSeparators(index: Int): Int {
    var position = index
    while (position < length && (this[position] == ',' || this[position] == ' ' || this[position] == '\t' ||
            this[position] == '\r' || this[position] == '\n')
    ) {
        position += 1
    }
    return position
}

/** A component rounded to nearest, then clamped to the range a [GlyphColor] requires. */
private fun clampComponent(value: Double): Int = when {
    value <= 0.0 -> 0
    value >= 255.0 -> 255
    else -> value.roundToInt()
}

/** The colors a document names at read time: the palette asked for, and the foreground. */
internal class SvgColorSource(val palette: List<GlyphColor>, val foreground: GlyphColor)

/**
 * Reads the color of a `fill` or of a `stop-color`: a color literal, `currentColor` (ASCII case-insensitive: the
 * foreground), or `var(--color<N>, fallback)` — entry `N` of the palette, unchanged, when the palette has it;
 * otherwise the fallback, which is a color literal or `currentColor`. The result holds `null` when [value] is not a color: the
 * caller then reads a paint reference. A variable that names an entry the palette does not have, and gives no
 * fallback, fails as `font.svg.unavailable-color`; a malformed variable fails as `font.svg.invalid-color`.
 */
internal fun parseSvgPaintColor(value: String, colors: SvgColorSource): FontOperationResult<GlyphColor?> {
    if (value.asciiLowercase() == "currentcolor") return FontOperationResult.Success(colors.foreground)
    if (!value.startsWith("var(", ignoreCase = true)) return FontOperationResult.Success(parseSvgColorLiteral(value))
    if (!value.endsWith(')')) return svgInvalid("font.svg.invalid-color", "SVG color variable is malformed.")
    val body = value.substring(4, value.length - 1)
    val comma = topLevelComma(body)
    val entry = paletteEntryIndex((if (comma < 0) body else body.substring(0, comma)).trimSvgWhitespace())
        ?: return svgInvalid("font.svg.invalid-color", "SVG color variable is malformed.")
    val paletteColor = colors.palette.getOrNull(entry)
    if (comma < 0) {
        // A missing entry is not a color the reader may invent: never black, never the first entry.
        return paletteColor?.let { color -> FontOperationResult.Success(color) }
            ?: svgInvalid("font.svg.unavailable-color", "SVG color variable names a palette entry that does not exist and gives no fallback.")
    }
    // The fallback is a color literal only: a nested variable, a function the subset does not read, anything
    // else makes the variable malformed.
    val fallbackText = body.substring(comma + 1).trimSvgWhitespace()
    val fallback = parseSvgColorLiteral(fallbackText)
        ?: fallbackText.takeIf { it.asciiLowercase() == "currentcolor" }?.let { colors.foreground }
        ?: return svgInvalid("font.svg.invalid-color", "SVG color variable gives no valid fallback color.")
    return FontOperationResult.Success(paletteColor ?: fallback)
}

/** The index of the first comma of [body] that is outside every pair of parentheses, or `-1`. */
private fun topLevelComma(body: String): Int {
    var depth = 0
    for (index in body.indices) {
        when (body[index]) {
            '(' -> depth += 1
            ')' -> depth -= 1
            ',' -> if (depth == 0) return index
        }
    }
    return -1
}

/** The entry a variable names: `--color<N>`, `N` a decimal integer without a leading zero; `null` for any other name. */
private fun paletteEntryIndex(name: String): Int? {
    if (!name.startsWith("--color")) return null
    val digits = name.substring(7)
    if (digits.isEmpty() || digits.any { character -> character !in '0'..'9' } || (digits.length > 1 && digits.first() == '0')) return null
    return digits.toIntOrNull()
}

private fun String.trimSvgWhitespace(): String = trim(' ', '\t', '\r', '\n')

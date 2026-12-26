@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.GlyphColor
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class SvgOpenTypeColorTest {
    private fun document(fill: String) =
        """<svg xmlns="http://www.w3.org/2000/svg" id="glyph1"><rect width="3" height="4" fill="$fill"/></svg>"""

    private fun paintedColor(fill: String): GlyphColor = assertIs<GlyphPaintNode.Path>(
        assertIs<SvgGlyphPaint.Paint>(
            svgSuccess(SvgOpenTypeReader.read(svgTestTable(document(fill)), glyphCount = 2, profile = svgTestProfile(), unitsPerEm = 1000)).glyphPaint(GlyphId(1)),
        ).paint.nodes[0],
    ).color

    @Test
    fun readsEveryColorLiteralOfTheSubset() {
        assertEquals(147, SVG_COLOR_KEYWORDS.size)
        val samples = listOf(
            "aliceblue" to GlyphColor(0xF0, 0xF8, 0xFF), "darkblue" to GlyphColor(0, 0, 0x8B), "gray" to GlyphColor(0x80, 0x80, 0x80),
            "grey" to GlyphColor(0x80, 0x80, 0x80), "green" to GlyphColor(0, 0x80, 0), "maroon" to GlyphColor(0x80, 0, 0),
            "navy" to GlyphColor(0, 0, 0x80), "purple" to GlyphColor(0x80, 0, 0x80), "yellow" to GlyphColor(0xFF, 0xFF, 0),
            "navajowhite" to GlyphColor(0xFF, 0xDE, 0xAD), "mediumspringgreen" to GlyphColor(0x00, 0xFA, 0x9A),
            "lightgoldenrodyellow" to GlyphColor(0xFA, 0xFA, 0xD2), "yellowgreen" to GlyphColor(0x9A, 0xCD, 0x32),
        )
        for ((name, expected) in samples) {
            assertEquals(expected, parseSvgColorLiteral(name), name)
            assertEquals(expected, parseSvgColorLiteral(name.uppercase()), name)
        }
        for (name in SVG_COLOR_KEYWORDS.keys) assertNotNull(parseSvgColorLiteral(name), name)
        assertEquals(GlyphColor(0, 0, 170), parseSvgColorLiteral("#00a"))
        assertEquals(GlyphColor(0, 170, 179), parseSvgColorLiteral("rgb(0,170,179)"))
        assertEquals(GlyphColor(255, 0, 128), parseSvgColorLiteral("rgb(100%,0%,50%)"))
        assertEquals(GlyphColor(1, 2, 3), parseSvgColorLiteral("rgb(1 2 3)"))
        assertEquals(null, parseSvgColorLiteral("rgba(0,0,0,0.5)"))
        assertEquals(null, parseSvgColorLiteral("#11223344"))
        assertEquals(null, parseSvgColorLiteral("currentColor"))
    }

    @Test
    fun clampsRgbComponentsAndRefusesWhatIsNotALiteral() {
        assertEquals(GlyphColor(255, 0, 50), parseSvgColorLiteral("rgb(300,-5,50)"))
        assertEquals(GlyphColor(255, 0, 128), parseSvgColorLiteral("rgb(120%,-10%,50%)"))
        assertEquals(GlyphColor(1, 2, 3), parseSvgColorLiteral("RGB( 1 , 2 3 )"))
        assertEquals(GlyphColor(0xAA, 0xBB, 0xCC), parseSvgColorLiteral("#ABC"))
        assertEquals(GlyphColor(0, 0, 0x8B), parseSvgColorLiteral("DarkBlue"))
        for (value in listOf(
            "rgb(1,2)", "rgb(1,2,3,4)", "rgb(1.5,2,3)", "rgb(1,2,3", "rgb()", "rgb(1,2,3) ", "hsl(0, 50%, 50%)",
            "#12345", "#GGHHII", "#", "", "blue ", " blue", "currentColor", "var(--color0)",
        )) {
            assertEquals(null, parseSvgColorLiteral(value), value)
        }
    }

    @Test
    fun currentColorAndPaletteVariablesResolveAtReadTime() {
        fun read(fill: String, palette: List<GlyphColor> = emptyList(), foreground: GlyphColor = GlyphColor(0, 0, 0)) =
            SvgOpenTypeReader.read(
                svgTestTable(document(fill)), glyphCount = 2, profile = svgTestProfile(), unitsPerEm = 1000, palette = palette, foreground = foreground,
            )
        fun painted(fill: String, palette: List<GlyphColor> = emptyList(), foreground: GlyphColor = GlyphColor(0, 0, 0)): GlyphColor =
            assertIs<GlyphPaintNode.Path>(assertIs<SvgGlyphPaint.Paint>(svgSuccess(read(fill, palette, foreground)).glyphPaint(GlyphId(1))).paint.nodes[0]).color

        assertEquals(GlyphColor(0, 255, 0), painted("currentColor", foreground = GlyphColor(0, 255, 0)))
        assertEquals(GlyphColor(0, 255, 0), painted("CURRENTCOLOR", foreground = GlyphColor(0, 255, 0)))
        assertEquals(GlyphColor(0, 0, 0), painted("currentColor"))
        assertEquals(GlyphColor(0x80, 0, 0x80), painted("var(--color0, darkblue)", palette = listOf(GlyphColor(0x80, 0, 0x80))))
        assertEquals(GlyphColor(0, 0, 0x8B), painted("var(--color0,darkblue)"))
        assertEquals(GlyphColor(0, 255, 0), painted("var(--color0, yellow)", palette = listOf(GlyphColor(0, 255, 0))))
        // A palette entry keeps its alpha in its color.
        assertEquals(GlyphColor(0, 255, 0, 128), painted("var(--color2)", palette = listOf(GlyphColor(1, 1, 1), GlyphColor(2, 2, 2), GlyphColor(0, 255, 0, 128))))
        assertEquals(GlyphColor(0, 170, 179), painted("VAR( --color1 , rgb(0, 170, 179) )"))
        assertEquals(GlyphColor(255, 0, 128), painted("var(--color9, rgb(100%,0%,50%))"))
        assertEquals(GlyphColor(0, 0, 0x8B), painted("var(--color0, darkblue)", palette = emptyList(), foreground = GlyphColor(0, 255, 0)))
        for ((code, value) in listOf(
            "font.svg.unavailable-color" to "var(--color5)",
            "font.svg.invalid-color" to "var(--color0, rgb(0, 0, 0, 0.5))",
            "font.svg.invalid-color" to "var(--color0, rgb(1, 2, 3)",
            "font.svg.invalid-color" to "var(--color0, var(--color1))",
            "font.svg.invalid-color" to "var(--color0, #12)",
            "font.svg.invalid-color" to "var(--couleur0)",
            "font.svg.invalid-color" to "var(--color01)",
            "font.svg.invalid-color" to "var(--color)",
            "font.svg.invalid-color" to "var(--color0",
            "font.svg.invalid-color" to "var()",
            "font.svg.invalid-color" to "var(--color0,)",
        )) {
            assertEquals(code, assertIs<FontError.FontDataFailure>(svgFailure(read(value))).code, value)
        }
        // An entry the palette does not have, with no fallback, is unavailable whatever the palette holds.
        assertEquals("font.svg.unavailable-color", assertIs<FontError.FontDataFailure>(svgFailure(read("var(--color1)", palette = listOf(GlyphColor(1, 1, 1))))).code)
    }

    @Test
    fun currentColorIsAValidFallbackOfAVariable() {
        fun painted(fill: String, palette: List<GlyphColor> = emptyList(), foreground: GlyphColor = GlyphColor(0, 0, 0)): GlyphColor =
            assertIs<GlyphPaintNode.Path>(
                assertIs<SvgGlyphPaint.Paint>(
                    svgSuccess(
                        SvgOpenTypeReader.read(svgTestTable(document(fill)), glyphCount = 2, profile = svgTestProfile(), unitsPerEm = 1000, palette = palette, foreground = foreground),
                    ).glyphPaint(GlyphId(1)),
                ).paint.nodes[0],
            ).color
        fun read(fill: String) = SvgOpenTypeReader.read(svgTestTable(document(fill)), glyphCount = 2, profile = svgTestProfile(), unitsPerEm = 1000)

        // The fallback of a variable is a color value: currentColor is one, and names the foreground.
        assertEquals(GlyphColor(0, 255, 0), painted("var(--color0, currentColor)", foreground = GlyphColor(0, 255, 0)))
        assertEquals(GlyphColor(0, 255, 0), painted("VAR(--color0, CurrentColor )", foreground = GlyphColor(0, 255, 0)))
        assertEquals(GlyphColor(0x80, 0, 0x80), painted("var(--color0, currentColor)", palette = listOf(GlyphColor(0x80, 0, 0x80)), foreground = GlyphColor(0, 255, 0)))
        // A variable inside the fallback stays malformed.
        assertEquals("font.svg.invalid-color", assertIs<FontError.FontDataFailure>(svgFailure(read("var(--color0, var(--color1, red))"))).code)
    }

    @Test
    fun keywordsShortHexAndRgbPaintShapes() {
        assertEquals(GlyphColor(0, 0, 0x8B), paintedColor("darkblue"))
        assertEquals(GlyphColor(0, 0, 170), paintedColor("#00a"))
        assertEquals(GlyphColor(0, 170, 179), paintedColor("RGB(0, 170, 179)"))
    }

    @Test
    fun refusesRgbaAndEightDigitHexAsOutOfTheSubset() {
        for (value in listOf("rgba(0,0,0,0.5)", "#11223344", "hsl(0, 50%, 50%)")) {
            assertIs<FontError.UnsupportedRepresentationProfile>(
                svgFailure(SvgOpenTypeReader.read(svgTestTable(document(value)), glyphCount = 2, profile = svgTestProfile(), unitsPerEm = 1000)),
                value,
            )
        }
    }
}

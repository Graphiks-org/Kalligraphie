@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintOrigin
import org.graphiks.kalligraphie.api.GlyphPaintPathCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** What the SVG-in-OpenType reader places and draws: the root of a document, its viewport, its shapes and paths. */
class SvgOpenTypeGeometryTest {
    @Test
    fun acceptsTheRootDeclarationOfTheSpecification() {
        val document = """
            <svg id="glyph1" version="1.1" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
              <path d="M0 0L1 0L0 1Z" fill="#102030"/>
            </svg>
        """.trimIndent()

        val paint = assertIs<SvgGlyphPaint.Paint>(
            svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000)).glyphPaint(GlyphId(1)),
        ).paint

        assertEquals(GlyphPaintOrigin.SVG, paint.origin)
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(0.0, 0.0), GlyphPaintPathCommand.LineTo(1.0, 0.0),
                GlyphPaintPathCommand.LineTo(0.0, 1.0), GlyphPaintPathCommand.Close,
            ),
            assertIs<GlyphPaintNode.Path>(paint.nodes[paint.rootNode]).path.commands,
        )
    }

    @Test
    fun rejectsAForeignXlinkNamespaceDeclaration() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://example.invalid/xlink"><path d="M0 0L1 0Z" fill="#102030"/></svg>"""

        assertIs<FontError.UnsupportedRepresentationProfile>(
            svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000)),
        )
    }

    @Test
    fun rejectsAUnitsPerEmOutsideTheHeadTableDomain() {
        val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><path d="M0 0L1 0L0 1Z" fill="#102030"/></svg>"""
        for (unitsPerEm in listOf(0, 15, 16_385, -1)) {
            val error = assertIs<FontError.FontDataFailure>(
                svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), unitsPerEm)),
            )
            assertEquals("font.svg.invalid-units-per-em", error.code, "unitsPerEm $unitsPerEm")
        }
        svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 16))
        svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 16_384))
    }
}

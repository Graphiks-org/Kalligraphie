@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintIR
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintOrigin
import org.graphiks.kalligraphie.api.GlyphPaintPathCommand
import org.graphiks.kalligraphie.api.GlyphPaintTransformKind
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

    /** Glyph 1 of [document], read at [unitsPerEm] with a profile that carries one transform node. */
    private fun placed(document: String, unitsPerEm: Int = 2048): GlyphPaintIR = assertIs<SvgGlyphPaint.Paint>(
        svgSuccess(
            SvgOpenTypeReader.read(
                svgTestTable(document), 2,
                svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1),
                unitsPerEm,
            ),
        ).glyphPaint(GlyphId(1)),
    ).paint

    @Test
    fun placesTheViewBoxInTheEmSquareThroughOneTransformNode() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000"><rect x="100" y="570" width="200" height="430" fill="#00008b"/></svg>"""

        val paint = placed(document)

        val transform = assertIs<GlyphPaintNode.Transform>(paint.nodes[paint.rootNode])
        assertEquals(GlyphPaintOrigin.SVG, paint.origin)
        assertEquals(GlyphPaintTransformKind.AFFINE, transform.kind)
        assertEquals(2, paint.nodes.size)
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(100.0, 570.0), GlyphPaintPathCommand.LineTo(300.0, 570.0),
                GlyphPaintPathCommand.LineTo(300.0, 1000.0), GlyphPaintPathCommand.LineTo(100.0, 1000.0), GlyphPaintPathCommand.Close,
            ),
            assertIs<GlyphPaintNode.Path>(paint.nodes[transform.paint]).path.commands,
        )
        assertEquals(2.048, transform.matrix.xx, 1e-9); assertEquals(0.0, transform.matrix.xy, 0.0)
        assertEquals(0.0, transform.matrix.yx, 0.0); assertEquals(2.048, transform.matrix.yy, 1e-9)
        assertEquals(0.0, transform.matrix.dx, 1e-9); assertEquals(-2048.0, transform.matrix.dy, 1e-9)
    }

    @Test
    fun anIdentityPlacementEmitsNoTransformNode() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2048 2048"><rect x="1" y="2" width="3" height="4" fill="#00008b"/></svg>"""

        val paint = placed(document)

        assertEquals(1, paint.nodes.size)
        assertIs<GlyphPaintNode.Path>(paint.nodes[paint.rootNode])
    }

    @Test
    fun centersANonSquareViewBoxInTheEmSquare() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 500 1000"><rect width="500" height="1000" fill="#00008b"/></svg>"""

        val paint = placed(document)
        val matrix = assertIs<GlyphPaintNode.Transform>(paint.nodes[paint.rootNode]).matrix

        assertEquals(2.048, matrix.xx, 1e-9) // min(2048 / 500, 2048 / 1000)
        assertEquals(512.0, matrix.dx, 1e-9) // (2048 - 500 * 2.048) / 2
        assertEquals(2.048, matrix.yy, 1e-9)
        assertEquals(0.0, matrix.dy, 1e-9)
    }

    @Test
    fun rejectsAViewBoxWithoutFourFinitePositiveDimensions() {
        for (viewBox in listOf("0 0 0 1000", "0 0 1000 -1", "0 0 1000", "0 0 1000 1000 7", "0 0 1e400 1000", "0 0 1000px 1000", "0 0 1e400,1000")) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="$viewBox"><rect width="1" height="1" fill="#00008b"/></svg>"""

            val error = assertIs<FontError.FontDataFailure>(
                svgFailure(
                    SvgOpenTypeReader.read(
                        svgTestTable(document), 2,
                        svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1), 2048,
                    ),
                ),
            )

            assertEquals("font.svg.invalid-view-box", error.code, viewBox)
        }
    }

    @Test
    fun aPlacedDocumentNeedsTheTransformCapabilityAndItsBudget() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000"><rect x="100" y="570" width="200" height="430" fill="#00008b"/></svg>"""

        assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 2048)))
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(
                SvgOpenTypeReader.read(
                    svgTestTable(document), 2,
                    svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 0), 2048,
                ),
            ),
        )
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(
                SvgOpenTypeReader.read(
                    svgTestTable(document), 2,
                    svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1, maxNodes = 1), 2048,
                ),
            ),
        )
    }
}

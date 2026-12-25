@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.GlyphAffineTransform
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
        for (viewBox in listOf("0 0 0 1000", "0 0 1000 -1", "0 0 1000", "0 0 1000 1000 7", "0 0 1e400 1000", "0 0 1000px 1000", "0 0 1e400,1000", "0 0 1000 1000,")) {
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

    private fun matrixOf(document: String): GlyphAffineTransform {
        val paint = placed(document)
        return assertIs<GlyphPaintNode.Transform>(paint.nodes[paint.rootNode]).matrix
    }

    @Test
    fun preserveAspectRatioMapsTheViewBoxIntoTheEmSquare() {
        fun document(aspect: String) =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 500 1000" preserveAspectRatio="$aspect"><rect width="500" height="1000" fill="#00008b"/></svg>"""
        // viewBox 500 × 1000 into the em square 2048 × 2048: sx = 4.096, sy = 2.048.
        val cases = listOf(
            Triple("xMidYMid meet", 2.048 to 2.048, 512.0 to 0.0),
            Triple("xMidYMid", 2.048 to 2.048, 512.0 to 0.0), // meet is the default
            Triple("xMinYMin meet", 2.048 to 2.048, 0.0 to 0.0),
            Triple("xMaxYMax meet", 2.048 to 2.048, 1024.0 to 0.0),
            Triple("none", 4.096 to 2.048, 0.0 to 0.0),
            Triple("xMinYMin slice", 4.096 to 4.096, 0.0 to 0.0),
            Triple("xMaxYMax slice", 4.096 to 4.096, 0.0 to -2048.0),
        )
        for ((aspect, scales, offsets) in cases) {
            val matrix = matrixOf(document(aspect))
            assertEquals(scales.first, matrix.xx, 1e-9, aspect)
            assertEquals(scales.second, matrix.yy, 1e-9, aspect)
            assertEquals(offsets.first, matrix.dx, 1e-9, aspect)
            assertEquals(offsets.second, matrix.dy, 1e-9, aspect)
        }
    }

    @Test
    fun rootWidthAndHeightDeclareTheViewport() {
        // A viewport of 1000 user units, scaled to the em square: the placement of the viewBox, times 2.048.
        val mille = matrixOf(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000" width="1000" height="1000"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(2.048, mille.xx, 1e-9)
        assertEquals(-2048.0, mille.dy, 1e-9)
        // Without a viewBox, width and height scale the document to the em square.
        val sansViewBox = matrixOf(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" width="1024" height="2048"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(2.0, sansViewBox.xx, 0.0)
        assertEquals(1.0, sansViewBox.yy, 0.0)
        assertEquals(0.0, sansViewBox.dx, 0.0)
        assertEquals(0.0, sansViewBox.dy, 0.0)
        // A viewBox equal to the em square, with width and height equal to the units per em: still no node.
        val identite = placed(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2048 2048" width="2048px" height="2048px"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(1, identite.nodes.size)
    }

    @Test
    fun rejectsUnusableAspectRatiosAndRootLengths() {
        val cases = listOf(
            """preserveAspectRatio="defer xMidYMid meet"""" to "font.svg.invalid-preserve-aspect-ratio",
            """preserveAspectRatio="center"""" to "font.svg.invalid-preserve-aspect-ratio",
            """preserveAspectRatio="xMidYMid stretch"""" to "font.svg.invalid-preserve-aspect-ratio",
            """width="50%"""" to "font.svg.invalid-viewport",
            """width="50%" height="50%"""" to "font.svg.invalid-viewport",
            """height="0"""" to "font.svg.invalid-viewport",
            """width="1000"""" to "font.svg.invalid-viewport", // one without the other
            """width="1e"""" to "font.svg.invalid-viewport",
        )
        for ((attributes, code) in cases) {
            val document =
                """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 1000" $attributes><rect width="1" height="1" fill="#00008b"/></svg>"""

            assertEquals(
                code,
                assertIs<FontError.FontDataFailure>(
                    svgFailure(
                        SvgOpenTypeReader.read(
                            svgTestTable(document), 2,
                            svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1),
                            2048,
                        ),
                    ),
                ).code,
                attributes,
            )
        }
    }

    @Test
    fun normalizesAPolygonAndAPolylineToTheSameClosedContour() {
        val expected = listOf(
            GlyphPaintPathCommand.MoveTo(120.0, 500.0), GlyphPaintPathCommand.LineTo(280.0, 500.0),
            GlyphPaintPathCommand.LineTo(435.0, 342.0), GlyphPaintPathCommand.LineTo(208.0, 342.0), GlyphPaintPathCommand.Close,
        )
        for (element in listOf("polygon", "polyline")) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><$element points="120,500 280,500 435,342 208,342" fill="#00008b"/></svg>"""

            assertEquals(expected, assertIs<GlyphPaintNode.Path>(placed(document).nodes[0]).path.commands, element)
        }
    }

    @Test
    fun rejectsPointListsThatAreNotWholeCouplesOrTooShort() {
        val cases = listOf(
            "polygon" to "1,2 3", "polyline" to "1,2 3", "polygon" to "1,2 3,4", "polyline" to "1,2", "polygon" to "1,2 3,4 5,6,",
        )
        for ((element, points) in cases) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><$element points="$points" fill="#00008b"/></svg>"""

            assertEquals(
                "font.svg.invalid-shape",
                assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000))).code,
                "$element $points",
            )
        }
        val absent = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><polygon fill="#00008b"/></svg>"""
        assertEquals(
            "font.svg.missing-path-data",
            assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(absent), 2, svgTestProfile(), 1000))).code,
        )
    }

    @Test
    fun aLineIsValidAndPaintsNothing() {
        val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><line x1="1" y1="2" x2="3" y2="4" fill="#00008b"/></svg>"""

        assertEquals(SvgGlyphPaint.Empty, svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000)).glyphPaint(GlyphId(1)))
        val bidon = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><line x1="a" y1="2" x2="3" y2="4"/></svg>"""
        assertEquals(
            "font.svg.invalid-shape",
            assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(bidon), 2, svgTestProfile(), 1000))).code,
        )
    }

    @Test
    fun approximatesACircleByFourCubicArcs() {
        val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><circle cx="500" cy="500" r="100" fill="#00008b"/></svg>"""

        val commands = assertIs<GlyphPaintNode.Path>(placed(document).nodes[0]).path.commands

        val k = 100 * 0.5522847498307936
        assertEquals(6, commands.size)
        assertEquals(GlyphPaintPathCommand.MoveTo(600.0, 500.0), commands[0])
        val premier = assertIs<GlyphPaintPathCommand.CubicTo>(commands[1])
        assertEquals(600.0, premier.control1X, 1e-9); assertEquals(500.0 + k, premier.control1Y, 1e-9)
        assertEquals(500.0 + k, premier.control2X, 1e-9); assertEquals(600.0, premier.control2Y, 1e-9)
        assertEquals(500.0, premier.endX, 1e-9); assertEquals(600.0, premier.endY, 1e-9)
        val dernier = assertIs<GlyphPaintPathCommand.CubicTo>(commands[4])
        assertEquals(600.0, dernier.endX, 1e-9); assertEquals(500.0, dernier.endY, 1e-9)
        assertEquals(GlyphPaintPathCommand.Close, commands[5])
    }

    @Test
    fun zeroRadiusCirclesAndEllipsesPaintNothing() {
        for (element in listOf("""<circle cx="1" cy="1" r="0" fill="#00008b"/>""", """<ellipse cx="1" cy="1" rx="0" ry="5" fill="#00008b"/>""")) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg">$element</svg>"""

            assertEquals(
                SvgGlyphPaint.Empty,
                svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000)).glyphPaint(GlyphId(1)),
                element,
            )
        }
        for (element in listOf("""<circle cx="1" cy="1" r="-1"/>""", """<ellipse rx="-1" ry="5"/>""", """<ellipse rx="1"/>""")) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg">$element</svg>"""

            assertEquals(
                "font.svg.invalid-shape",
                assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000))).code,
                element,
            )
        }
    }
}

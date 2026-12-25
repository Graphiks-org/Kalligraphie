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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
    fun reportsAPlacementOverflowAgainstItsCause() {
        val viewBox = """viewBox="-1e308 0 1000 1000""""
        val viewport = """viewBox="0 0 1000 1000" width="5e-324" height="5e-324" preserveAspectRatio="none""""
        val cases = listOf(viewBox to "font.svg.invalid-view-box", viewport to "font.svg.invalid-viewport")
        for ((attributes, code) in cases) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" $attributes><rect width="1" height="1" fill="#00008b"/></svg>"""
            val result = SvgOpenTypeReader.read(
                svgTestTable(document), 2,
                svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1),
                2048,
            )

            assertEquals(code, assertIs<FontError.FontDataFailure>(svgFailure(result)).code, attributes)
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
        val thousandUnits = matrixOf(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000" width="1000" height="1000"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(2.048, thousandUnits.xx, 1e-9)
        assertEquals(-2048.0, thousandUnits.dy, 1e-9)
        // Without a viewBox, width and height scale the document to the em square.
        val withoutViewBox = matrixOf(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" width="1024" height="2048"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(2.0, withoutViewBox.xx, 0.0)
        assertEquals(1.0, withoutViewBox.yy, 0.0)
        assertEquals(0.0, withoutViewBox.dx, 0.0)
        assertEquals(0.0, withoutViewBox.dy, 0.0)
        // A viewBox equal to the em square, with width and height equal to the units per em: still no node.
        val identity = placed(
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 2048 2048" width="2048px" height="2048px"><rect width="1" height="1" fill="#00008b"/></svg>""",
        )
        assertEquals(1, identity.nodes.size)
    }

    @Test
    fun rejectsUnusableAspectRatiosAndRootLengths() {
        fun read(attributes: String) = SvgOpenTypeReader.read(
            svgTestTable(
                """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 1000" $attributes><rect width="1" height="1" fill="#00008b"/></svg>""",
            ),
            2,
            svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1),
            2048,
        )
        val malformed = listOf(
            """preserveAspectRatio="center"""" to "font.svg.invalid-preserve-aspect-ratio",
            """preserveAspectRatio="xMidYMid stretch"""" to "font.svg.invalid-preserve-aspect-ratio",
            """preserveAspectRatio="xMidYMid defer"""" to "font.svg.invalid-preserve-aspect-ratio",
            """height="0"""" to "font.svg.invalid-viewport", // one without the other
            """width="1e"""" to "font.svg.invalid-viewport",
            """width="-5" height="5"""" to "font.svg.invalid-viewport",
            """width="5foo" height="5foo"""" to "font.svg.invalid-viewport",
        )
        for ((attributes, code) in malformed) {
            assertEquals(code, assertIs<FontError.FontDataFailure>(svgFailure(read(attributes))).code, attributes)
        }
        // Valid SVG that this subset does not read is unsupported, not malformed: a length in another unit of
        // SVG 1.1, or `defer`, which only means something on an image.
        val unread = listOf(
            """width="50%" height="50%"""",
            """width="1em" height="1em"""",
            """preserveAspectRatio="defer xMidYMid meet"""",
        )
        for (attributes in unread) {
            assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read(attributes)), attributes)
        }
    }

    @Test
    fun rejectsNegativePaintedRectangleDimensions() {
        for (attributes in listOf("width=\"-5\" height=\"10\"", "width=\"10\" height=\"-5\"")) {
            val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><rect $attributes fill="#00008b"/></svg>"""

            assertEquals(
                "font.svg.invalid-rect",
                assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 1000))).code,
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
        val malformedLine = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><line x1="a" y1="2" x2="3" y2="4"/></svg>"""
        assertEquals(
            "font.svg.invalid-shape",
            assertIs<FontError.FontDataFailure>(svgFailure(SvgOpenTypeReader.read(svgTestTable(malformedLine), 2, svgTestProfile(), 1000))).code,
        )
    }

    @Test
    fun approximatesACircleByFourCubicArcs() {
        val document = """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><circle cx="500" cy="500" r="100" fill="#00008b"/></svg>"""

        val commands = assertIs<GlyphPaintNode.Path>(placed(document).nodes[0]).path.commands

        val k = 100 * 0.5522847498307936
        assertEquals(6, commands.size)
        assertEquals(GlyphPaintPathCommand.MoveTo(600.0, 500.0), commands[0])
        val first = assertIs<GlyphPaintPathCommand.CubicTo>(commands[1])
        assertEquals(600.0, first.control1X, 1e-9); assertEquals(500.0 + k, first.control1Y, 1e-9)
        assertEquals(500.0 + k, first.control2X, 1e-9); assertEquals(600.0, first.control2Y, 1e-9)
        assertEquals(500.0, first.endX, 1e-9); assertEquals(600.0, first.endY, 1e-9)
        val last = assertIs<GlyphPaintPathCommand.CubicTo>(commands[4])
        assertEquals(600.0, last.endX, 1e-9); assertEquals(500.0, last.endY, 1e-9)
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

    private fun pathCommands(d: String): List<GlyphPaintPathCommand> = assertIs<GlyphPaintNode.Path>(
        placed("""<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><path d="$d" fill="#00008b"/></svg>""").nodes[0],
    ).path.commands

    private fun cubic(c1x: Double, c1y: Double, c2x: Double, c2y: Double, x: Double, y: Double) =
        GlyphPaintPathCommand.CubicTo(c1x, c1y, c2x, c2y, x, y)

    @Test
    fun mapsQuadraticControlsToCubicSegments() {
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(0.0, 0.0), cubic(20.0, 0.0, 40.0, 20.0, 60.0, 60.0),
                cubic(80.0, 100.0, 100.0, 80.0, 120.0, 0.0), GlyphPaintPathCommand.Close,
            ),
            pathCommands("M0 0 Q30 0 60 60 T120 0 Z"),
        )
        assertEquals(
            listOf(GlyphPaintPathCommand.MoveTo(0.0, 0.0), cubic(20.0, 0.0, 40.0, 20.0, 60.0, 60.0), GlyphPaintPathCommand.Close),
            pathCommands("m0 0 q30 0 60 60 z"),
        )
    }

    @Test
    fun smoothQuadraticAfterANonQuadraticCommandUsesTheCurrentPoint() {
        // After L, the control of T is the current point (3, 3): c1 = p0, c2 = p2 + 2/3 (control - p2).
        val commands = pathCommands("M0 0 L3 3 T9 9 Z")

        assertEquals(GlyphPaintPathCommand.LineTo(3.0, 3.0), commands[1])
        val segment = assertIs<GlyphPaintPathCommand.CubicTo>(commands[2])
        assertEquals(3.0, segment.control1X, 1e-9)
        assertEquals(3.0, segment.control1Y, 1e-9)
        assertEquals(5.0, segment.control2X, 1e-9)
        assertEquals(5.0, segment.control2Y, 1e-9)
        assertEquals(9.0, segment.endX, 0.0)
        assertEquals(9.0, segment.endY, 0.0)
    }

    @Test
    fun parsesArcFlagsGluedToTheNextNumberAndDrawsZeroRadiusArcsAsLines() {
        val arc = pathCommands("M0 0 A50 50 0 01100 0 Z")

        assertEquals(GlyphPaintPathCommand.MoveTo(0.0, 0.0), arc[0])
        assertEquals(4, arc.size) // a half-circle: MoveTo, two cubics, Close
        val first = assertIs<GlyphPaintPathCommand.CubicTo>(arc[1])
        val second = assertIs<GlyphPaintPathCommand.CubicTo>(arc[2])
        val k = 50.0 * 4.0 / 3.0 * tan(PI / 8)
        assertEquals(50.0, first.endX, 1e-9)
        assertEquals(-50.0, first.endY, 1e-9) // sweep 1 turns clockwise on screen: over the top
        assertEquals(0.0, first.control1X, 1e-9)
        assertEquals(-k, first.control1Y, 1e-9)
        assertEquals(100.0, second.endX, 1e-9)
        assertEquals(0.0, second.endY, 1e-9)
        assertEquals(
            listOf(GlyphPaintPathCommand.MoveTo(0.0, 0.0), GlyphPaintPathCommand.LineTo(10.0, 10.0), GlyphPaintPathCommand.Close),
            pathCommands("M0 0 A0 0 0 0 1 10 10 Z"),
        )
        assertEquals(4, pathCommands("M0 0 A1 1 0 0 1 10 0 Z").size) // impossible radii are scaled up: a half-circle, two cubics
        assertEquals(2, pathCommands("M4 5 A9 9 0 1 1 4 5 Z").size) // endpoints coincide: nothing
    }

    @Test
    fun aShapeTransformComposesAfterTheAncestorTransform() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><g transform="translate(10 20)"><rect x="1" y="2" width="3" height="4" transform="scale(2)" fill="#00008b"/></g></svg>"""

        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(12.0, 24.0), GlyphPaintPathCommand.LineTo(18.0, 24.0),
                GlyphPaintPathCommand.LineTo(18.0, 32.0), GlyphPaintPathCommand.LineTo(12.0, 32.0), GlyphPaintPathCommand.Close,
            ),
            assertIs<GlyphPaintNode.Path>(placed(document).nodes[0]).path.commands,
        )
    }

    @Test
    fun everyPaintedShapeTakesATransform() {
        // Each shape's rightmost or first point, moved by 7 and 11: the first command of its path.
        val shapes = listOf(
            """<path d="M0 0L1 0L0 1Z" transform="translate(7 11)"/>""" to 7.0,
            """<rect width="3" height="4" transform="translate(7 11)"/>""" to 7.0,
            """<polygon points="0,0 3,0 0,4" transform="translate(7 11)"/>""" to 7.0,
            """<polyline points="0,0 3,0 0,4" transform="translate(7 11)"/>""" to 7.0,
            """<circle cx="8" cy="0" r="1" transform="translate(7 11)"/>""" to 16.0,
            """<ellipse cx="8" cy="0" rx="1" ry="2" transform="translate(7 11)"/>""" to 16.0,
        )
        for ((shape, expectedX) in shapes) {
            val paint = assertIs<SvgGlyphPaint.Paint>(
                svgSuccess(SvgOpenTypeReader.read(svgTestTable("""<svg id="glyph1" xmlns="http://www.w3.org/2000/svg">$shape</svg>"""), 2, svgTestProfile(), 1000)).glyphPaint(GlyphId(1)),
                shape,
            ).paint
            val start = assertIs<GlyphPaintNode.Path>(paint.nodes[0]).path.commands.first()
            assertEquals(GlyphPaintPathCommand.MoveTo(expectedX, 11.0), start, shape)
        }
        // A line reads its transform and still paints nothing.
        fun line(transform: String) =
            SvgOpenTypeReader.read(
                svgTestTable("""<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><line x1="0" y1="0" x2="1" y2="1" transform="$transform"/></svg>"""),
                2, svgTestProfile(), 1000,
            )
        assertEquals(SvgGlyphPaint.Empty, svgSuccess(line("translate(7 11)")).glyphPaint(GlyphId(1)))
        assertEquals("font.svg.invalid-transform", assertIs<FontError.FontDataFailure>(svgFailure(line("translate("))).code)
    }

    @Test
    fun aShapeTransformConsumesTheAuthoredTransformBudget() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg"><rect width="3" height="4" transform="translate(1 2) scale(2)" fill="#00008b"/></svg>"""

        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(maxSvgTransformOperations = 1), 1000)),
        )
        svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(maxSvgTransformOperations = 2), 1000))
    }

    @Test
    fun readsAnArcRotationModuloItsTurn() {
        fun arc(rotation: Double) = pathCommands("M0 0 A30 20 $rotation 0 1 60 40 Z")

        assertEquals(arc(15.0), arc(375.0))
        // Past what the product with pi can hold: the whole turns are dropped first.
        for (rotation in listOf(1e16, 1e308)) assertEquals(arc(rotation % 360.0), arc(rotation), "$rotation")
    }

    @Test
    fun everyGlyphTargetOfAPlacedDocumentTakesThePlacement() {
        val document =
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000"><g id="glyph1"><rect width="1" height="1" fill="#00008b"/></g><g id="glyph2"><rect width="2" height="2" fill="#00008b"/></g></svg>"""
        val data = svgSuccess(
            SvgOpenTypeReader.read(
                svgTestTable(document, 1, 2), 3,
                svgTestProfile(schemaVersion = 2, nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM), maxTransforms = 1),
                2048,
            ),
        )

        for (glyph in listOf(1, 2)) {
            val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(glyph)), "glyph $glyph").paint
            val transform = assertIs<GlyphPaintNode.Transform>(paint.nodes[paint.rootNode], "glyph $glyph")
            assertEquals(2.048, transform.matrix.xx, 1e-9, "glyph $glyph")
            assertEquals(-2048.0, transform.matrix.dy, 1e-9, "glyph $glyph")
        }
    }

    @Test
    fun aPlacedDocumentWithoutInkNeedsNoTransformCapability() {
        val document =
            """<svg id="glyph1" xmlns="http://www.w3.org/2000/svg" viewBox="0 1000 1000 1000"><line x1="0" y1="0" x2="1" y2="1"/></svg>"""

        assertEquals(
            SvgGlyphPaint.Empty,
            svgSuccess(SvgOpenTypeReader.read(svgTestTable(document), 2, svgTestProfile(), 2048)).glyphPaint(GlyphId(1)),
        )
    }

    @Test
    fun relativeArcsAndSmoothQuadraticsMatchTheirAbsoluteForms() {
        assertEquals(pathCommands("M10 20 L60 20 A30 20 15 0 1 10 20"), pathCommands("m10 20 l50 0 a30 20 15 0 1 -50 0"))
        val absolute = pathCommands("M10 20 Q20 0 30 20 T50 20 T70 20")
        assertEquals(absolute, pathCommands("m10 20 q10 -20 20 0 t20 0 t20 0"))
        assertEquals(absolute, pathCommands("m10 20 q10 -20 20 0 T50 20 t20 0"))
    }

    private data class Point2(val x: Double, val y: Double)

    /** The point at [t] of the cubic from [start] through the controls of [c] to its end. */
    private fun cubicPoint(start: Point2, c: GlyphPaintPathCommand.CubicTo, t: Double): Point2 {
        val u = 1.0 - t
        return Point2(
            u * u * u * start.x + 3.0 * u * u * t * c.control1X + 3.0 * u * t * t * c.control2X + t * t * t * c.endX,
            u * u * u * start.y + 3.0 * u * u * t * c.control1Y + 3.0 * u * t * t * c.control2Y + t * t * t * c.endY,
        )
    }

    @Test
    fun arcSegmentsLieOnTheirEllipseAndFollowTheirSweep() {
        // Points of a rotated ellipse (30 x 20, 15 degrees) centred on (50, 40): the test knows the centre.
        val phi = 15.0 * PI / 180.0
        fun point(theta: Double) = Point2(
            50.0 + 30.0 * cos(theta) * cos(phi) - 20.0 * sin(theta) * sin(phi),
            40.0 + 30.0 * cos(theta) * sin(phi) + 20.0 * sin(theta) * cos(phi),
        )
        fun arc(a: Point2, b: Point2, large: Int, sweep: Int): List<GlyphPaintPathCommand.CubicTo> =
            pathCommands("M${a.x} ${a.y} A30 20 15 $large $sweep ${b.x} ${b.y} Z").filterIsInstance<GlyphPaintPathCommand.CubicTo>()
        fun scaledRadius(p: Point2, centre: Point2): Double {
            val dx = p.x - centre.x
            val dy = p.y - centre.y
            val u = dx * cos(phi) + dy * sin(phi)
            val v = -dx * sin(phi) + dy * cos(phi)
            return u * u / 900.0 + v * v / 400.0
        }

        // Two diametrically opposite points: two segments; the sweep decides the half that is drawn. Their centre
        // is the midpoint, but the conversion of the implementation notes reaches it through the square root of a
        // number that is zero: its rounding, about 1e-8 of the radii, is what the formula can do.
        for (large in listOf(0, 1)) {
            val a = point(PI / 6.0)
            val b = point(7.0 * PI / 6.0)
            val positiveSweep = arc(a, b, large, 1)
            assertEquals(2, positiveSweep.size, "large $large, sweep 1")
            assertEquals(point(2.0 * PI / 3.0).x, positiveSweep[0].endX, 1e-6, "large $large, sweep 1")
            assertEquals(point(2.0 * PI / 3.0).y, positiveSweep[0].endY, 1e-6, "large $large, sweep 1")
            val negativeSweep = arc(a, b, large, 0)
            assertEquals(2, negativeSweep.size, "large $large, sweep 0")
            assertEquals(point(-PI / 3.0).x, negativeSweep[0].endX, 1e-6, "large $large, sweep 0")
            assertEquals(point(-PI / 3.0).y, negativeSweep[0].endY, 1e-6, "large $large, sweep 0")
        }

        // Two other points share two ellipses of these radii and rotation: this one, and the one whose centre is
        // symmetric of (50, 40) about the middle of their chord. (large 0, sweep 1) and (large 1, sweep 0) follow
        // the first; the two others follow the second.
        val a = point(PI / 6.0)
        val b = point(100.0 * PI / 180.0)
        val reflected = Point2(a.x + b.x - 50.0, a.y + b.y - 40.0)
        val ellipses = mapOf(0 to 1 to Point2(50.0, 40.0), 1 to 0 to Point2(50.0, 40.0), 0 to 0 to reflected, 1 to 1 to reflected)
        assertTrue(hypot(reflected.x - 50.0, reflected.y - 40.0) > 1.0, "the chord is not a diameter: the two ellipses differ")
        for ((large, sweep) in listOf(0 to 1, 1 to 0, 0 to 0, 1 to 1)) {
            val centre = ellipses.getValue(large to sweep)
            val segments = arc(a, b, large, sweep)
            assertTrue(segments.size in 1..4, "large $large, sweep $sweep : ${segments.size} segments")
            var start = a
            for (segment in segments) {
                // Every end lies on the ellipse; the middle of each segment too, up to the cubic approximation of
                // an arc of at most a quarter turn (2.7e-4 of the radius).
                assertEquals(1.0, scaledRadius(Point2(segment.endX, segment.endY), centre), 1e-9, "large $large, sweep $sweep")
                assertEquals(1.0, scaledRadius(cubicPoint(start, segment, 0.5), centre), 1e-3, "large $large, sweep $sweep, middle")
                start = Point2(segment.endX, segment.endY)
            }
            assertEquals(b.x, segments.last().endX, 0.0, "large $large, sweep $sweep: the arc ends where it is told")
            assertEquals(b.y, segments.last().endY, 0.0, "large $large, sweep $sweep: the arc ends where it is told")
        }
        assertEquals(1, arc(a, b, 0, 1).size, "a small arc is one segment")
        assertEquals(4, arc(a, b, 1, 0).size, "the large way around is four segments")
    }
}

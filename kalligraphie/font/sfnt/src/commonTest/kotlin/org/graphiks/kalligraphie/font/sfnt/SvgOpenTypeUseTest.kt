@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SvgOpenTypeUseTest {
    private val xlink = """xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink""""

    private fun read(document: String, profile: PaintGraphProfile = svgTestProfile()): FontOperationResult<SvgOpenTypeData> =
        SvgOpenTypeReader.read(svgTestTable(document), glyphCount = 2, profile = profile, unitsPerEm = 1000)

    private fun glyph(document: String, profile: PaintGraphProfile = svgTestProfile()): SvgGlyphPaint? =
        svgSuccess(read(document, profile)).glyphPaint(GlyphId(1))

    private val image = """<image x="100" y="365" width="200" height="635" xlink:href="data:image/png;base64,iVBORw0KGgo="/>"""

    @Test
    fun acceptsImagesAndDocumentLevelElementsAndPaintsNothing() {
        val header = "<title>i</title><desc>a dotted i</desc><metadata><rdf:RDF><cc:Work rdf:about=\"\"/></rdf:RDF></metadata>"

        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1">$header$image</svg>"""))
        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1"><title><title>nested</title></title></svg>"""))
        val paint = assertIs<SvgGlyphPaint.Paint>(glyph("""<svg $xlink id="glyph1">$image<rect width="3" height="4" fill="#102030"/></svg>""")).paint
        assertEquals(1, paint.nodes.size)
    }

    @Test
    fun anImageIsAcceptedWhereverAShapeIsAndChargesNothing() {
        val rect = """<rect width="3" height="4" fill="#102030"/>"""
        // The budget cannot be zero: one unit, against transforms of two operations.
        val oneTransformOperation = svgTestProfile(maxSvgTransformOperations = 1)

        // In defs (identified, as any reusable element there), with the unprefixed href of SVG 2, and with a
        // transform nothing is charged for.
        val logo = """<image id="logo" x="100" y="365" width="200" height="635" xlink:href="data:image/png;base64,iVBORw0KGgo="/>"""
        for (document in listOf(
            """<svg $xlink id="glyph1"><defs>$logo</defs>$rect</svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" id="glyph1"><image href="data:image/png;base64,iVBORw0KGgo=" width="1" height="1"/>$rect</svg>""",
            """<svg $xlink id="glyph1"><g><image transform="translate(1 2) scale(3)" x="1" y="2" width="3" height="4"/></g>$rect</svg>""",
            """<svg $xlink id="glyph1"><defs><image id="tilted" transform="rotate(30) skewX(5)" width="3" height="4"/></defs>$rect</svg>""",
        )) {
            assertEquals(1, assertIs<SvgGlyphPaint.Paint>(glyph(document, oneTransformOperation), document).paint.nodes.size, document)
        }
        // The same transform on a group is charged: two operations exceed the budget of one.
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(
                read(
                    """<svg $xlink id="glyph1"><g transform="translate(1 2) scale(3)"><rect width="1" height="1" fill="#102030"/></g></svg>""",
                    oneTransformOperation,
                ),
            ),
        )
    }

    @Test
    fun refusesAnImageTheSubsetDoesNotRead() {
        val cases = listOf(
            """<svg $xlink id="glyph1"><image width="1" height="1" xlink:href="x.png"></image></svg>""" to "not self-closing",
            """<svg $xlink id="glyph1"><image style="opacity:0.5" width="1" height="1"/></svg>""" to "a foreign attribute",
            """<svg $xlink id="glyph1"><image opacity="0.5" width="1" height="1"/></svg>""" to "a foreign attribute",
        )
        for ((document, reason) in cases) {
            assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read(document)), reason)
        }
    }

    @Test
    fun skipsDocumentLevelElementsWhereverTheyStandAndRefusesWhatStaysForbidden() {
        val rect = """<rect width="3" height="4" fill="#102030"/>"""
        // Self-closing, with text and foreign elements inside, inside a group, before the root closes.
        for (document in listOf(
            """<svg $xlink id="glyph1"><title/><desc/><metadata/>$rect</svg>""",
            """<svg $xlink id="glyph1"><title>a <b>bold</b> title</title>$rect</svg>""",
            """<svg $xlink id="glyph1"><g><title>t</title><desc><metadata><m/></metadata></desc>$rect</g></svg>""",
            """<svg $xlink id="glyph1">$rect<title>last</title></svg>""",
        )) {
            assertEquals(1, assertIs<SvgGlyphPaint.Paint>(glyph(document), document).paint.nodes.size, document)
        }
        // A skipped element that never closes is truncated markup; an entity stays refused anywhere.
        assertIs<FontError.FontDataFailure>(svgFailure(read("""<svg $xlink id="glyph1"><title>never closed</svg>"""))).let {
            assertEquals("font.svg.truncated-xml", it.code)
        }
        assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read("""<svg $xlink id="glyph1"><title>a &amp; b</title>$rect</svg>""")))
        assertIs<FontError.FontDataFailure>(svgFailure(read("""<svg $xlink id="glyph1">$rect</title></svg>"""))).let {
            assertEquals("font.svg.invalid-close", it.code)
        }
    }

    @Test
    fun identifiersOnGroupsAndShapesAreAcceptedAndUnique() {
        val paint = assertIs<SvgGlyphPaint.Paint>(
            glyph("""<svg $xlink id="glyph1"><g id="stem"><rect id="bar" width="3" height="4" fill="#00008b"/></g></svg>"""),
        ).paint

        assertEquals(1, paint.nodes.size)
        assertEquals(
            "font.svg.duplicate-id",
            assertIs<FontError.FontDataFailure>(
                svgFailure(read("""<svg $xlink id="glyph1"><g id="stem"><rect width="3" height="4" fill="#00008b"/></g><rect id="stem" width="3" height="4" fill="#00008b"/></svg>""")),
            ).code,
        )
        // An identifier a paint reference could not name is invalid data; so is one already taken by a gradient.
        for (id in listOf("a b", "", "1x", "a:b")) {
            val document = """<svg $xlink id="glyph1"><g id="$id"><rect width="3" height="4" fill="#00008b"/></g></svg>"""
            assertEquals("font.svg.invalid-id", assertIs<FontError.FontDataFailure>(svgFailure(read(document)), id).code, id)
            val shape = """<svg $xlink id="glyph1"><rect id="$id" width="3" height="4" fill="#00008b"/></svg>"""
            assertEquals("font.svg.invalid-id", assertIs<FontError.FontDataFailure>(svgFailure(read(shape)), id).code, id)
        }
    }

    @Test
    fun defsAcceptsOnlyIdentifiedReusableElementsAndDoesNotPaintThem() {
        val sound = """<svg $xlink id="glyph1"><defs><g id="base"><rect width="3" height="4" fill="#00008b"/></g><rect id="square" width="9" height="9" fill="#00008b"/></defs></svg>"""

        assertEquals(SvgGlyphPaint.Empty, glyph(sound))
        assertEquals(1, assertIs<SvgGlyphPaint.Paint>(glyph("""<svg $xlink><defs><g id="glyph1"><rect width="9" height="9" fill="#00008b"/></g></defs></svg>""")).paint.nodes.size)
        for (child in listOf(
            """<g><rect width="3" height="4" fill="#00008b"/></g>""",
            """<rect width="3" height="4" fill="#00008b"/>""",
            """<image width="1" height="1" xlink:href="x.png"/>""",
            """<circle r="1" fill="#00008b"/>""",
            """<polygon points="0,0 1,0 0,1" fill="#00008b"/>""",
        )) {
            val error = assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read("""<svg $xlink id="glyph1"><defs>$child</defs></svg>""")), child)
            assertEquals("SVG defs children must be identified reusable elements, clip paths or gradients.", error.message, child)
        }
    }

    @Test
    fun unusedReusableElementsAreValidatedAndCharged() {
        val root = """<svg $xlink id="glyph1"><defs>%s</defs><rect width="3" height="4" fill="#102030"/></svg>"""

        svgSuccess(read(root.format("""<g id="base" transform="scale(2)"><rect width="3" height="4" fill="#00008b"/></g>"""), svgTestProfile(maxSvgTransformOperations = 1)))
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(
                read(
                    root.format("""<g id="base" transform="scale(2)"><g transform="scale(3)"><rect width="3" height="4" fill="#00008b"/></g></g>"""),
                    svgTestProfile(maxSvgTransformOperations = 1),
                ),
            ),
        )
        assertEquals(
            "font.svg.invalid-transform",
            assertIs<FontError.FontDataFailure>(svgFailure(read(root.format("""<g id="base" transform="scale("><rect width="3" height="4" fill="#00008b"/></g>""")))).code,
        )
        // A shape of defs is validated, used or not.
        assertEquals(
            "font.svg.invalid-rect",
            assertIs<FontError.FontDataFailure>(svgFailure(read(root.format("""<rect id="crooked" width="x" height="4" fill="#00008b"/>""")))).code,
        )
        // Definitions that are never used are no paint graph: they do not count against the limits of one.
        val five = (1..5).joinToString("") { """<rect id="r$it" width="3" height="4" fill="#00008b"/>""" }
        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1"><defs>$five</defs></svg>""", svgTestProfile(maxNodes = 2)))
        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1"><defs><g id="a"><rect width="3" height="4" fill="#00008b"/></g><g id="b"><rect width="3" height="4" fill="#00008b"/></g></defs></svg>"""))
    }
}

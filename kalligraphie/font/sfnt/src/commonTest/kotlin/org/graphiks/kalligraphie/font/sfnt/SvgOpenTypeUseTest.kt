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

        // In defs, with the unprefixed href of SVG 2, and with a transform nothing is charged for.
        for (document in listOf(
            """<svg $xlink id="glyph1"><defs>$image</defs>$rect</svg>""",
            """<svg xmlns="http://www.w3.org/2000/svg" id="glyph1"><image href="data:image/png;base64,iVBORw0KGgo=" width="1" height="1"/>$rect</svg>""",
            """<svg $xlink id="glyph1"><g><image transform="translate(1 2) scale(3)" x="1" y="2" width="3" height="4"/></g>$rect</svg>""",
            """<svg $xlink id="glyph1"><defs><image transform="rotate(30) skewX(5)" width="3" height="4"/></defs>$rect</svg>""",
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
}

@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintPathCommand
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
        // A non-self-closing image is refused; unknown attributes are tolerated and ignored.
        val cases = listOf(
            """<svg $xlink id="glyph1"><image width="1" height="1" xlink:href="x.png"></image></svg>""" to "not self-closing",
        )
        for ((document, reason) in cases) {
            assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read(document)), reason)
        }
        // Unknown attributes on a self-closing image are tolerated: the image is read but paints no ink.
        for (document in listOf(
            """<svg $xlink id="glyph1"><image style="opacity:0.5" width="1" height="1"/></svg>""",
            """<svg $xlink id="glyph1"><image opacity="0.5" width="1" height="1"/></svg>""",
            """<svg $xlink id="glyph1"><image sodipodi:absref="x.png" width="1" height="1"/></svg>""",
        )) {
            assertIs<FontOperationResult.Success<*>>(read(document), document)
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
        // An identifier a paint reference could not name is invalid data.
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
        // The definition of defs varies; a string template is common code, where String.format is not.
        fun document(definition: String) = """<svg $xlink id="glyph1"><defs>$definition</defs><rect width="3" height="4" fill="#102030"/></svg>"""

        svgSuccess(read(document("""<g id="base" transform="scale(2)"><rect width="3" height="4" fill="#00008b"/></g>"""), svgTestProfile(maxSvgTransformOperations = 1)))
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(
                read(
                    document("""<g id="base" transform="scale(2)"><g transform="scale(3)"><rect width="3" height="4" fill="#00008b"/></g></g>"""),
                    svgTestProfile(maxSvgTransformOperations = 1),
                ),
            ),
        )
        assertEquals(
            "font.svg.invalid-transform",
            assertIs<FontError.FontDataFailure>(svgFailure(read(document("""<g id="base" transform="scale("><rect width="3" height="4" fill="#00008b"/></g>""")))).code,
        )
        // A shape of defs is validated, used or not.
        assertEquals(
            "font.svg.invalid-rect",
            assertIs<FontError.FontDataFailure>(svgFailure(read(document("""<rect id="crooked" width="x" height="4" fill="#00008b"/>""")))).code,
        )
        // Definitions that are never used are no paint graph: they do not count against the limits of one.
        val five = (1..5).joinToString("") { """<rect id="r$it" width="3" height="4" fill="#00008b"/>""" }
        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1"><defs>$five</defs></svg>""", svgTestProfile(maxNodes = 2)))
        assertEquals(SvgGlyphPaint.Empty, glyph("""<svg $xlink id="glyph1"><defs><g id="a"><rect width="3" height="4" fill="#00008b"/></g><g id="b"><rect width="3" height="4" fill="#00008b"/></g></defs></svg>"""))
    }
    @Test
    fun useReplaysAnIdentifiedElementOfDefs() {
        val document = """
            <svg $xlink>
              <defs><g id="base"><rect x="100" y="570" width="200" height="430" fill="#00008b"/></g></defs>
              <g id="glyph1" transform="translate(0,-1000)"><use xlink:href="#base"/></g>
              <g id="glyph2"><use href="#base" x="10" y="5"/></g>
            </svg>
        """.trimIndent()
        val data = svgSuccess(
            SvgOpenTypeReader.read(svgTestTable(document, firstGlyphId = 1, lastGlyphId = 2), glyphCount = 3, profile = svgTestProfile(), unitsPerEm = 2048),
        )
        fun firstCommand(glyphId: Int) = assertIs<GlyphPaintNode.Path>(assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(glyphId))).paint.nodes[0]).path.commands.first()

        assertEquals(GlyphPaintPathCommand.MoveTo(100.0, -430.0), firstCommand(1))
        assertEquals(GlyphPaintPathCommand.MoveTo(110.0, 575.0), firstCommand(2))
    }

    @Test
    fun useAppliesItsTransformThenItsOffsetsThenTheTargetTransform() {
        val document =
            """<svg $xlink id="glyph1"><defs><g id="t" transform="scale(2)"><rect x="1" y="1" width="1" height="1" fill="#00008b"/></g></defs><use href="#t" transform="translate(10 0)" x="5" y="1"/></svg>"""

        // The target's (1, 1): scaled to (2, 2), moved by x/y to (7, 3), by the use transform to (17, 3).
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(17.0, 3.0), GlyphPaintPathCommand.LineTo(19.0, 3.0),
                GlyphPaintPathCommand.LineTo(19.0, 5.0), GlyphPaintPathCommand.LineTo(17.0, 5.0), GlyphPaintPathCommand.Close,
            ),
            assertIs<GlyphPaintNode.Path>(assertIs<SvgGlyphPaint.Paint>(glyph(document)).paint.nodes[0]).path.commands,
        )
    }

    @Test
    fun rejectsACircularUseChain() {
        val document = """<svg $xlink id="glyph1"><defs><g id="a"><use xlink:href="#a"/></g></defs><use xlink:href="#a"/></svg>"""

        assertEquals("font.svg.circular-use", assertIs<FontError.FontDataFailure>(svgFailure(read(document))).code)
        // A glyph target that refers to itself, and an ancestor that is still open: nothing else may be referred to.
        assertEquals("font.svg.circular-use", assertIs<FontError.FontDataFailure>(svgFailure(read("""<svg $xlink><g id="glyph1"><use href="#glyph1"/></g></svg>"""))).code)
        assertEquals(
            "font.svg.circular-use",
            assertIs<FontError.FontDataFailure>(svgFailure(read("""<svg $xlink id="glyph1"><g id="outer"><g id="inner"><use href="#outer"/></g></g></svg>"""))).code,
        )
    }

    @Test
    fun eachUseConsumesOneAuthoredTransformOperationAndTargetsMustPrecede() {
        // What follows defs varies; a string template is common code, where String.format is not.
        fun document(use: String) = """<svg $xlink id="glyph1"><defs><g id="base"><rect width="3" height="4" fill="#00008b"/></g></defs>$use</svg>"""

        svgSuccess(read(document("""<use xlink:href="#base"/>"""), svgTestProfile(maxSvgTransformOperations = 1)))
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(read(document("""<use xlink:href="#base"/><use xlink:href="#base" x="1"/>"""), svgTestProfile(maxSvgTransformOperations = 1))),
        )
        assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read(document("""<use xlink:href="#later"/>"""))))
        for (attributes in listOf(
            """xlink:href="#base" x="wide"""",
            """href="#base" xlink:href="#base"""",
            """xlink:href="base"""",
            """xlink:href="#a b"""",
            """xlink:href="#"""",
            """xlink:href="#base" y="infinity"""",
        )) {
            assertEquals(
                "font.svg.invalid-use",
                assertIs<FontError.FontDataFailure>(svgFailure(read(document("""<use $attributes/>"""))), attributes).code,
                attributes,
            )
        }
        // The transform of the use is charged like any authored transform, on top of the use's own unit.
        svgSuccess(read(document("""<use xlink:href="#base" transform="scale(2)"/>"""), svgTestProfile(maxSvgTransformOperations = 2)))
        assertIs<FontError.ResourceLimitExceeded>(
            svgFailure(read(document("""<use xlink:href="#base" transform="scale(2)"/>"""), svgTestProfile(maxSvgTransformOperations = 1))),
        )
    }

    @Test
    fun nestedUsesCannotExceedTheDepthLimit() {
        val document =
            """<svg $xlink id="glyph1"><defs><g id="a1"><rect width="3" height="4" fill="#00008b"/></g><g id="a2"><use href="#a1"/></g><g id="a3"><use href="#a2"/></g></defs><use href="#a3"/></svg>"""

        assertEquals(1, assertIs<SvgGlyphPaint.Paint>(glyph(document)).paint.nodes.size)
        assertIs<FontError.ResourceLimitExceeded>(svgFailure(read(document, svgTestProfile(maxDepth = 4))))
    }

    /** The first command of every painted path of glyph 1, the group nodes apart. */
    private fun paths(document: String, profile: PaintGraphProfile = svgTestProfile()): List<GlyphPaintPathCommand> =
        assertIs<SvgGlyphPaint.Paint>(glyph(document, profile)).paint.nodes.filterIsInstance<GlyphPaintNode.Path>().map { node -> node.path.commands.first() }

    @Test
    fun anExpansionRegistersNothingAndChargesNoInnerTransform() {
        // The definition charges two operations, each use its own unit, an expansion nothing.
        val heavy =
            """<svg $xlink id="glyph1"><defs><g id="heavy" transform="scale(2)"><g transform="rotate(15)"><rect width="3" height="4" fill="#00008b"/></g></g></defs><use href="#heavy"/><use href="#heavy" x="10"/></svg>"""
        val grouped = svgTestProfile(nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.GROUP), maxSvgTransformOperations = 4)
        assertEquals(listOf(GlyphPaintPathCommand.MoveTo(0.0, 0.0), GlyphPaintPathCommand.MoveTo(10.0, 0.0)), paths(heavy, grouped))
        assertIs<FontError.ResourceLimitExceeded>(svgFailure(read(heavy, svgTestProfile(maxSvgTransformOperations = 3))))

        // The identifiers met in an expansion were registered at their definition: none is registered twice.
        val identified =
            """<svg $xlink id="glyph1"><defs><g id="box"><rect id="part" width="3" height="4" fill="#00008b"/></g></defs><use href="#box"/><use href="#box" x="10"/></svg>"""
        assertEquals(listOf(GlyphPaintPathCommand.MoveTo(0.0, 0.0), GlyphPaintPathCommand.MoveTo(10.0, 0.0)), paths(identified, grouped))

        // A glyph target met in an expansion is a plain group: the second glyph gets a copy of the first.
        val twoGlyphs = """<svg $xlink><g id="glyph1"><rect width="3" height="4" fill="#00008b"/></g><g id="glyph2"><use href="#glyph1" x="10"/></g></svg>"""
        val data = svgSuccess(SvgOpenTypeReader.read(svgTestTable(twoGlyphs, 1, 2), glyphCount = 3, profile = svgTestProfile(), unitsPerEm = 1000))
        fun moveTo(glyphId: Int) = assertIs<GlyphPaintNode.Path>(assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(glyphId))).paint.nodes[0]).path.commands.first()
        assertEquals(GlyphPaintPathCommand.MoveTo(0.0, 0.0), moveTo(1))
        assertEquals(GlyphPaintPathCommand.MoveTo(10.0, 0.0), moveTo(2))

        // A shape is a target, and so is a use of defs.
        val shapes =
            """<svg $xlink id="glyph1"><rect id="dot" x="1" y="2" width="3" height="4" fill="#00008b"/><use href="#dot" x="10"/><defs><use id="alias" href="#dot" y="5"/></defs><use href="#alias"/></svg>"""
        assertEquals(
            listOf(GlyphPaintPathCommand.MoveTo(1.0, 2.0), GlyphPaintPathCommand.MoveTo(11.0, 2.0), GlyphPaintPathCommand.MoveTo(1.0, 7.0)),
            assertIs<SvgGlyphPaint.Paint>(glyph(shapes, grouped)).paint.nodes.filterIsInstance<GlyphPaintNode.Path>().map { node -> node.path.commands.first() },
        )

        // What the subset does not read.
        val usesMessage = "Only self-closing uses in a paint container are supported."
        for ((document, message) in listOf(
            """<svg $xlink id="glyph1"><defs><use href="#dot"/></defs></svg>""" to "SVG defs children must be identified reusable elements, clip paths or gradients.",
            """<svg $xlink id="glyph1"><use href="#later"></use></svg>""" to usesMessage,
            """<svg $xlink id="glyph1"><rect id="dot" width="1" height="1" fill="#00008b"/><use href="#missing"/></svg>""" to "SVG use references must resolve to a preceding identified element.",
        )) {
            assertEquals(message, assertIs<FontError.UnsupportedRepresentationProfile>(svgFailure(read(document)), document).message, document)
        }
        // Unknown attributes on a use are tolerated and ignored.
        assertIs<FontOperationResult.Success<*>>(
            read("""<svg $xlink id="glyph1"><defs><rect id="dot" width="1" height="1" fill="#00008b"/></defs><use href="#dot" opacity="0.5"/></svg>"""),
        )
    }
    @Test
    fun anUnclosedDocumentLevelElementIsTruncatedMarkupNeverAHang() {
        // A document cut inside the element, an unclosed element with anything after the last tag, an unclosed one
        // after a shape: each is truncated markup, answered as typed invalid data.
        for (document in listOf(
            """<svg $xlink id="glyph1"><desc>truncated""",
            """<svg $xlink id="glyph1"><title>never closed</svg>${'\n'}""",
            """<svg $xlink id="glyph1"><rect width="3" height="4" fill="#102030"/><metadata> """,
        )) {
            assertEquals("font.svg.truncated-xml", assertIs<FontError.FontDataFailure>(svgFailure(read(document)), document).code, document)
        }
    }

    @Test
    fun aUsePaysTheBytesItReplaysToTheDecodedByteLimit() {
        // A target an expansion reads again costs what it weighs, not one unit: a document cannot buy a multiple
        // of its size of work with small uses.
        val rects = (1..8).joinToString("") { """<rect x="$it" width="1" height="4" fill="#00008b"/>""" }
        val document =
            """<svg $xlink id="glyph1"><defs><g id="big">$rects</g><use id="u1" href="#big"/><use id="u2" href="#big"/><use id="u3" href="#big"/></defs><rect width="3" height="4" fill="#102030"/></svg>"""
        val target = document.indexOf("</g>", document.indexOf("<g id=\"big\">")) + 4 - document.indexOf("<g id=\"big\">")
        val threeReplays = 3 * target

        assertEquals(1, paths(document, svgTestProfile(maxSvgTotalDecodedBytes = threeReplays)).size)
        assertEquals(
            "SVG use replay-byte limit exceeded.",
            assertIs<FontError.ResourceLimitExceeded>(svgFailure(read(document, svgTestProfile(maxSvgTotalDecodedBytes = threeReplays - 1)))).message,
        )
    }

    @Test
    fun useExpansionsNestAtMostSixtyFourDeepWhateverTheProfileAllows() {
        // Each group replays the previous one: a chain of uses nested one inside the other.
        fun chain(levels: Int): String {
            val definitions = buildString {
                append("""<g id="a0"><rect width="3" height="4" fill="#00008b"/></g>""")
                for (level in 1..levels) append("""<g id="a$level"><use href="#a${level - 1}"/></g>""")
            }
            return """<svg $xlink id="glyph1"><defs>$definitions</defs><use href="#a$levels"/></svg>"""
        }
        // A use written in a definition is replayed there too: 64 levels cost the sum of the first 64 integers,
        // and about a hundred thousand bytes read again.
        val permissive = svgTestProfile(maxDepth = 500, maxSvgTransformOperations = 5_000, maxSvgTotalDecodedBytes = 400_000)

        assertEquals(1, paths(chain(63), permissive).size)
        assertEquals("SVG use-nesting limit exceeded.", assertIs<FontError.ResourceLimitExceeded>(svgFailure(read(chain(64), permissive))).message)
    }
}

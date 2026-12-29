@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColor
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintIR
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintPathCommand
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphLimits
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SvgDocumentReaderTest {

    @Test
    fun readsASimpleFilledPath() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0L10 10Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val path = assertIs<GlyphPaintNode.Path>(paint.paintNode())
        assertEquals(GlyphColor(17, 34, 51), path.color)
    }

    @Test
    fun returnsNullForADocumentThatPaintsNoInk() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"none\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertNull(paint)
    }

    @Test
    fun returnsNullForAnEmptyDocument() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertNull(paint)
    }

    @Test
    fun readsAXmlDeclarationAndComment() {
        val result = SvgDocumentReader.read(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- a comment -->\n<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result)
    }

    @Test
    fun readsASolidColorStroke() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"none\" stroke=\"#2b0000\" stroke-width=\"6.5\" d=\"M0 0L10 0Z\"/></svg>",
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val stroke = assertIs<GlyphPaintNode.StrokePath>(paint.paintNode())
        assertEquals(GlyphColor(43, 0, 0), stroke.color)
        assertEquals(6.5, stroke.width)
    }

    @Test
    fun readsStyleAttribute() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path style=\"fill:#112233;stroke:none\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val path = assertIs<GlyphPaintNode.Path>(paint.paintNode())
        assertEquals(GlyphColor(17, 34, 51), path.color)
    }

    @Test
    fun readsFromByteArray() {
        val bytes = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>".encodeToByteArray()
        val result = SvgDocumentReader.read(bytes, profile = profile(), unitsPerEm = 1000)

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun rejectsInvalidUtf8ByteArray() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte())
        val result = SvgDocumentReader.read(bytes, profile = profile(), unitsPerEm = 1000)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.FontDataFailure>(failure.error)
    }

    @Test
    fun rejectsADocumentOutsideTheSubset() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\"><script/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun rejectsStrokeWhenProfileDoesNotAcceptStrokePath() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"none\" stroke=\"#000000\" stroke-width=\"3\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun skipsForeignNamespaceElements() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" viewBox=\"0 0 100 100\">" +
                "<metadata><dc:title>test</dc:title></metadata>" +
                "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun resolvesCurrentColorFromForeground() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"currentColor\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
            foreground = GlyphColor(255, 128, 0),
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val path = assertIs<GlyphPaintNode.Path>(paint.paintNode())
        assertEquals(GlyphColor(255, 128, 0), path.color)
    }

    @Test
    fun toleratesAnOrdinaryRootId() {
        // A standalone document has no glyph<N> targeting: the root `id` is an ordinary identifier.
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"svg8\" viewBox=\"0 0 100 100\">" +
                "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun toleratesAGroupIdThatLooksLikeAGlyphTarget() {
        // In the standalone route no element is a glyph target, even when its id matches glyph<N>.
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
                "<g id=\"glyph5\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></g></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun toleratesAMissingSvgNamespace() {
        // The SVG namespace is implied for a standalone document; a declared one must still be correct.
        val result = SvgDocumentReader.read(
            "<svg viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun rejectsAWrongSvgNamespace() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://example.com/wrong\" viewBox=\"0 0 100 100\">" +
                "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Failure>(result)
    }

    @Test
    fun returnsNullForAZeroSizedViewport() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"0\" height=\"0\" viewBox=\"0 0 0 0\"></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertNull(paint)
    }

    @Test
    fun returnsNullForAZeroSizedViewBox() {
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 0 0\"></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertNull(paint)
    }

    @Test
    fun returnsNullForAZeroWidthWithContent() {
        // A zero-sized viewport means no ink, even when the document has content.
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"0\" height=\"100\" viewBox=\"0 0 100 100\">" +
                "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertNull(paint)
    }

    @Test
    fun readsImplicitLinetoAfterMoveto() {
        // SVG 1.1: subsequent coordinate pairs after a moveto are implicit lineto commands.
        // They must stay within the same contour — no Close between them.
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
                "<path fill=\"#112233\" d=\"M 10,10 90,10 90,90 10,90 Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val path = assertIs<GlyphPaintNode.Path>(paint.paintNode())
        // MoveTo + 3 LineTo + Close = 5 commands.
        assertEquals(5, path.path.commands.size)
    }

    @Test
    fun readsMultipleSubpathsWithImplicitLineto() {
        // A new moveto closes the previous contour, then starts a new one.
        val result = SvgDocumentReader.read(
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
                "<path fill=\"#112233\" d=\"M 0,0 10,0 10,10 M 50,50 90,50 90,90 Z\"/></svg>",
            profile = profile(),
            unitsPerEm = 1000,
        )

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(result).value
        assertTrue(paint != null, "Expected a paint graph, got null")
    }

    @Test
    fun enforcesTheSourceByteBudgetOnBothRoutes() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        val byteCount = document.encodeToByteArray().size

        // The exact size remains valid; one byte over fails, on the String and the ByteArray route alike.
        assertByteBudgetAccepted(document, profile(maxSourceBytes = byteCount))
        assertByteBudgetRejected(document, profile(maxSourceBytes = byteCount - 1), "SVG source-byte limit exceeded.")
    }

    @Test
    fun enforcesTheDecodedDocumentByteBudgetOnBothRoutes() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        val byteCount = document.encodeToByteArray().size

        assertByteBudgetAccepted(document, profile(maxSvgDecodedDocumentBytes = byteCount))
        assertByteBudgetRejected(
            document,
            profile(maxSvgDecodedDocumentBytes = byteCount - 1),
            "SVG decoded document-byte limit exceeded.",
        )
    }

    @Test
    fun enforcesTheTotalDecodedByteBudgetOnBothRoutes() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        val byteCount = document.encodeToByteArray().size

        assertByteBudgetAccepted(document, profile(maxSvgTotalDecodedBytes = byteCount))
        assertByteBudgetRejected(
            document,
            profile(maxSvgTotalDecodedBytes = byteCount - 1),
            "SVG decoded document-byte limit exceeded.",
        )
    }

    @Test
    fun countsUtf8BytesRatherThanCharacters() {
        // The bulk of the document is a non-ASCII comment: a hundred two-byte characters.
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            "<!-- " + "é".repeat(100) + " -->" +
            "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        val charCount = document.length
        val byteCount = document.encodeToByteArray().size
        assertTrue(byteCount > charCount, "Expected the UTF-8 form to outweigh the character count")

        // A character count would fit this budget; the UTF-8 bytes do not.
        assertByteBudgetRejected(document, profile(maxSourceBytes = charCount), "SVG source-byte limit exceeded.")
        assertByteBudgetAccepted(document, profile(maxSourceBytes = byteCount))
    }

    @Test
    fun enforcesTheByteBudgetBeforeCommentStripping() {
        // The overage lives entirely inside a comment the preprocessing strips.
        val comment = "<!-- " + "x".repeat(200) + " -->"
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            comment +
            "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        val byteCount = document.encodeToByteArray().size
        val strippedByteCount = byteCount - comment.length

        // The stripped document would fit this budget exactly; the raw source does not.
        assertByteBudgetRejected(document, profile(maxSourceBytes = strippedByteCount), "SVG source-byte limit exceeded.")
        assertByteBudgetAccepted(document, profile(maxSourceBytes = byteCount))
    }

    @Test
    fun rejectsTheReported1129ByteDocumentAtATightBudget() {
        // The reported reproduction: a 1129-byte document against budgets of 128 returned SUCCESS nodes=2.
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            " ".repeat(1024) +
            "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"
        assertEquals(1129, document.encodeToByteArray().size)

        assertByteBudgetRejected(
            document,
            profile(maxSourceBytes = 128, maxSvgDecodedDocumentBytes = 128, maxSvgTotalDecodedBytes = 128),
            "SVG source-byte limit exceeded.",
        )
        // The same document is otherwise valid: a generous profile reads it.
        assertByteBudgetAccepted(document, profile())
    }

    @Test
    fun checksTheByteArrayBudgetBeforeUtf8Decoding() {
        // Invalid UTF-8 over the budget is a limit failure, not invalid data: the bytes are counted first.
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xFD.toByte())
        val overBudget = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(bytes, profile = profile(maxSourceBytes = 2), unitsPerEm = 1000),
        )
        assertIs<FontError.ResourceLimitExceeded>(overBudget.error)

        // At the exact size the bytes pass the budget and stay the typed invalid-UTF-8 failure.
        val atBudget = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(bytes, profile = profile(maxSourceBytes = 3), unitsPerEm = 1000),
        )
        assertEquals("font.svg.invalid-utf8", assertIs<FontError.FontDataFailure>(atBudget.error).code)
    }

    /** Reads [document] through both standalone routes and asserts the typed limit failure [expectedMessage]. */
    private fun assertByteBudgetRejected(document: String, profile: PaintGraphProfile, expectedMessage: String) {
        val stringFailure = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(document, profile = profile, unitsPerEm = 1000),
        )
        assertEquals(expectedMessage, assertIs<FontError.ResourceLimitExceeded>(stringFailure.error).message)
        val bytesFailure = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(document.encodeToByteArray(), profile = profile, unitsPerEm = 1000),
        )
        assertEquals(expectedMessage, assertIs<FontError.ResourceLimitExceeded>(bytesFailure.error).message)
    }

    /** Reads [document] through both standalone routes and asserts a paint graph. */
    private fun assertByteBudgetAccepted(document: String, profile: PaintGraphProfile) {
        val stringPaint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile, unitsPerEm = 1000),
        ).value
        assertTrue(stringPaint != null, "Expected a paint graph from the String route, got null")
        val bytesPaint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document.encodeToByteArray(), profile = profile, unitsPerEm = 1000),
        ).value
        assertTrue(bytesPaint != null, "Expected a paint graph from the ByteArray route, got null")
    }

    @Test
    fun defsOnlyPaintsNoInk() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            "<defs><path id=\"p\" fill=\"#112233\" d=\"M0 0L10 0Z\"/></defs></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        ).value
        assertNull(paint)
    }

    @Test
    fun defsPlusUsePaintsExactlyOnePathAtTheUseOffset() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\">" +
            "<defs><path id=\"p\" fill=\"#112233\" d=\"M0 0L10 0Z\"/></defs>" +
            "<use href=\"#p\" x=\"5\" y=\"7\"/></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        ).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val paths = paint.nodes.filterIsInstance<GlyphPaintNode.Path>()
        assertEquals(1, paths.size)
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(5.0, 7.0),
                GlyphPaintPathCommand.LineTo(15.0, 7.0),
                GlyphPaintPathCommand.Close,
            ),
            paths.single().path.commands,
        )
    }

    @Test
    fun unusedDefinitionsDoNotCountAgainstTheStandaloneGraphLimits() {
        val definitions = (1..5).joinToString("") { """<path id="p$it" fill="#112233" d="M0 0L10 0Z"/>""" }
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\"><defs>$definitions</defs>" +
            "<path fill=\"#112233\" d=\"M0 0L10 0Z\"/></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(maxNodes = 2, maxPaths = 1), unitsPerEm = 1000),
        ).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        assertEquals(1, paint.nodes.filterIsInstance<GlyphPaintNode.Path>().size)
    }

    @Test
    fun malformedDefinitionsStillFailWithTheTypedError() {
        // A definition is validated where it stands, painted or not.
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            "<defs><rect id=\"crooked\" width=\"x\" height=\"4\" fill=\"#112233\"/></defs></svg>"

        val failure = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        )
        assertEquals("font.svg.invalid-rect", assertIs<FontError.FontDataFailure>(failure.error).code)
    }

    @Test
    fun groupDefsPlusUsePaintsOnce() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\">" +
            "<defs><g id=\"g\"><rect x=\"1\" y=\"2\" width=\"3\" height=\"4\" fill=\"#112233\"/></g></defs>" +
            "<use href=\"#g\"/></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        ).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val paths = paint.nodes.filterIsInstance<GlyphPaintNode.Path>()
        assertEquals(1, paths.size)
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(1.0, 2.0),
                GlyphPaintPathCommand.LineTo(4.0, 2.0),
                GlyphPaintPathCommand.LineTo(4.0, 6.0),
                GlyphPaintPathCommand.LineTo(1.0, 6.0),
                GlyphPaintPathCommand.Close,
            ),
            paths.single().path.commands,
        )
    }

    @Test
    fun useInsideDefsAlonePaintsNothing() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            "<defs><path id=\"p\" fill=\"#112233\" d=\"M0 0L10 0Z\"/><use id=\"u\" href=\"#p\"/></defs></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        ).value
        assertNull(paint)
    }

    @Test
    fun useInsideDefsPaintsOnceWhenExternallyReferenced() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\">" +
            "<defs><path id=\"p\" fill=\"#112233\" d=\"M0 0L10 0Z\"/><use id=\"u\" href=\"#p\" x=\"5\" y=\"7\"/></defs>" +
            "<use href=\"#u\" x=\"100\" y=\"200\"/></svg>"

        val paint = assertIs<FontOperationResult.Success<GlyphPaintIR?>>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        ).value
        assertTrue(paint != null, "Expected a paint graph, got null")
        val paths = paint.nodes.filterIsInstance<GlyphPaintNode.Path>()
        assertEquals(1, paths.size)
        assertEquals(
            listOf(
                GlyphPaintPathCommand.MoveTo(105.0, 207.0),
                GlyphPaintPathCommand.LineTo(115.0, 207.0),
                GlyphPaintPathCommand.Close,
            ),
            paths.single().path.commands,
        )
    }

    @Test
    fun nonIdentifiedDefsChildrenRemainRejected() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 100 100\">" +
            "<defs><path fill=\"#112233\" d=\"M0 0L10 0Z\"/></defs></svg>"

        val failure = assertIs<FontOperationResult.Failure>(
            SvgDocumentReader.read(document, profile = profile(), unitsPerEm = 1000),
        )
        val error = assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
        assertEquals("SVG defs children must be identified reusable elements, clip paths or gradients.", error.message)
    }

    /** The painted node below the optional viewBox placement Transform. */
    private fun GlyphPaintIR.paintNode(): GlyphPaintNode {
        var node = nodes[rootNode]
        while (node is GlyphPaintNode.Transform) {
            node = nodes[node.paint]
        }
        return node
    }

    private fun profile(
        maxNodes: Int = 64,
        maxPaths: Int = 32,
        maxSourceBytes: Int = 65_536,
        maxSvgDecodedDocumentBytes: Int = 65_536,
        maxSvgTotalDecodedBytes: Int = 65_536,
    ): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
            GlyphPaintNodeKind.GROUP,
            GlyphPaintNodeKind.TRANSFORM,
            GlyphPaintNodeKind.SOLID,
            GlyphPaintNodeKind.PATH_CLIP,
        ),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = maxNodes,
            maxReferences = 64,
            maxDepth = 16,
            maxSourceBytes = maxSourceBytes,
            maxPaths = maxPaths,
            maxSvgDocuments = 1,
            maxSvgTransformOperations = 64,
            maxSvgDecodedDocumentBytes = maxSvgDecodedDocumentBytes,
            maxSvgTotalDecodedBytes = maxSvgTotalDecodedBytes,
            maxTransforms = 8,
            maxClips = 8,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 65_536,
            maxContours = 32,
            maxPoints = 512,
            maxCompositeDepth = 4,
            maxCompositeComponents = 8,
        ),
        schemaVersion = 3,
    )

    private fun strokeProfile(): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
            GlyphPaintNodeKind.STROKE_PATH,
            GlyphPaintNodeKind.GROUP,
            GlyphPaintNodeKind.TRANSFORM,
            GlyphPaintNodeKind.SOLID,
            GlyphPaintNodeKind.PATH_CLIP,
        ),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = 64,
            maxReferences = 64,
            maxDepth = 16,
            maxSourceBytes = 65_536,
            maxPaths = 32,
            maxSvgDocuments = 1,
            maxSvgTransformOperations = 64,
            maxTransforms = 8,
            maxClips = 8,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 65_536,
            maxContours = 32,
            maxPoints = 512,
            maxCompositeDepth = 4,
            maxCompositeComponents = 8,
        ),
        schemaVersion = 4,
    )
}

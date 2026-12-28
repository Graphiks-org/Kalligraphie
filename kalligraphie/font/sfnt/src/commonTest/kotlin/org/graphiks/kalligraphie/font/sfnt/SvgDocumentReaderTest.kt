@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColor
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintIR
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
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

    /** The painted node below the optional viewBox placement Transform. */
    private fun GlyphPaintIR.paintNode(): GlyphPaintNode {
        var node = nodes[rootNode]
        while (node is GlyphPaintNode.Transform) {
            node = nodes[node.paint]
        }
        return node
    }

    private fun profile(): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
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

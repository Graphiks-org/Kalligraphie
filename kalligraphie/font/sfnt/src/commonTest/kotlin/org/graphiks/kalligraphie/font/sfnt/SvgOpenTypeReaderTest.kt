@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphColor
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintAlphaInterpolationMode
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintExtendMode
import org.graphiks.kalligraphie.api.GlyphPaintInterpolationSpace
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintPathCommand
import org.graphiks.kalligraphie.api.GlyphPaintStrokeLineCap
import org.graphiks.kalligraphie.api.GlyphPaintStrokeLineJoin
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphLimits
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SvgOpenTypeReaderTest {
    @Test
    fun rejectsScriptBeforePublishingSvgRouteData() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\"><script/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
        assertEquals("SVG ", assertIs<org.graphiks.kalligraphie.api.FontDiagnosticLocation.Table>(failure.error.location).tag)
    }

    @Test
    fun rejectsAValidButOverlyDeepSvgBeforePublishingSvgRouteData() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><g><g><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></g></g></svg>",
            ),
            glyphCount = 2,
            profile = profile(maxDepth = 2),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.ResourceLimitExceeded>(failure.error)
        assertEquals("SVG ", assertIs<org.graphiks.kalligraphie.api.FontDiagnosticLocation.Table>(failure.error.location).tag)
    }

    @Test
    fun rejectsOverlappingDocumentsWhoseCumulativeSourceBytesExceedTheProfileLimit() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"
        val table = overlappingSvgTable(document)

        val result = SvgOpenTypeReader.read(
            svgTable = table,
            glyphCount = 3,
            profile = profile(maxSourceBytes = table.size, maxSvgDocuments = 2),
            unitsPerEm = 1000,
        )

        assertIs<FontError.ResourceLimitExceeded>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun rejectsTransformsWhoseTotalAcrossDocumentsExceedsTheProfileLimit() {
        val document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><g transform=\"scale(1)\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></g></svg>"

        val result = SvgOpenTypeReader.read(
            svgTable = overlappingSvgTable(document),
            glyphCount = 3,
            profile = profile(maxSvgDocuments = 2, maxSvgTransformOperations = 1),
            unitsPerEm = 1000,
        )

        assertIs<FontError.ResourceLimitExceeded>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun rejectsAnSvgTableWithNoDocumentList() {
        val result = SvgOpenTypeReader.read(
            svgTable = ByteArray(10),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun rejectsAnSvgTableWithAnEmptyDocumentList() {
        val table = ByteArray(12).also { it.writeUInt32(2, 10u) }

        val result = SvgOpenTypeReader.read(
            svgTable = table,
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun rejectsAnSvgTableWhoseReservedHeaderFieldIsNotZero() {
        val table = svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>")
            .also { it.writeUInt32(6, 1u) }

        val result = SvgOpenTypeReader.read(
            svgTable = table,
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun rejectsATransformWhoseFiniteOperandsOverflowDuringComposition() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"><g transform=\"scale(1e308) scale(1e308)\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></g></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun acceptsOnePathWhenTheProfileAllowsExactlyOnePaintNode() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(maxNodes = 1),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun normalizesDistinctNestedGlyphTargetsInOneDocumentRecord() {
        val result = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(
            SvgOpenTypeReader.read(
            svgTable(
                document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><g id=\"glyph1\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g><g id=\"glyph2\"><path fill=\"#445566\" d=\"M0 0L2 0Z\"/></g></svg>",
                firstGlyphId = 1,
                lastGlyphId = 2,
            ),
            glyphCount = 3,
            profile = profile(),
            unitsPerEm = 1000,
            ),
        ).value

        val first = assertIs<SvgGlyphPaint.Paint>(result.glyphPaint(GlyphId(1))).paint
        val second = assertIs<SvgGlyphPaint.Paint>(result.glyphPaint(GlyphId(2))).paint

        assertEquals(GlyphColor(17, 34, 51), assertIs<GlyphPaintNode.Path>(first.nodes.single()).color)
        assertEquals(GlyphColor(68, 85, 102), assertIs<GlyphPaintNode.Path>(second.nodes.single()).color)
    }

    @Test
    fun rejectsADocumentRecordMissingOneOfItsGlyphTargets() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><g id=\"glyph1\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>",
                firstGlyphId = 1,
                lastGlyphId = 2,
            ),
            glyphCount = 3,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(result).error)
    }

    @Test
    fun normalizesADeepGlyphTargetWithoutItsNonTargetAncestorTransform() {
        val result = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(
            SvgOpenTypeReader.read(
                svgTable(
                    document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><g transform=\"scale(2)\"><g id=\"glyph1\"><path fill=\"#112233\" d=\"M1 0L2 0Z\"/></g></g></svg>",
                ),
                glyphCount = 2,
                profile = profile(),
                unitsPerEm = 1000,
            ),
        ).value

        val path = assertIs<GlyphPaintNode.Path>(
            assertIs<SvgGlyphPaint.Paint>(result.glyphPaint(GlyphId(1))).paint.nodes.single(),
        )

        assertEquals(1.0, assertIs<GlyphPaintPathCommand.MoveTo>(path.path.commands.first()).x)
    }

    @Test
    fun acceptsOnePathPerGlyphTargetWhenTheProfileAllowsOnePath() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                document = "<svg xmlns=\"http://www.w3.org/2000/svg\"><g id=\"glyph1\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g><g id=\"glyph2\"><path fill=\"#445566\" d=\"M0 0L2 0Z\"/></g></svg>",
                firstGlyphId = 1,
                lastGlyphId = 2,
            ),
            glyphCount = 3,
            profile = profile(maxPaths = 1),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsAnXmlDeclarationBeforeTheRootElement() {
        val result = SvgOpenTypeReader.read(
            svgTable("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsACommentBeforeTheRootElement() {
        val result = SvgOpenTypeReader.read(
            svgTable("<!-- In the colr format the eyes and mouth should be filled with the current paint. -->\n<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsACommentInsideTheDocument() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><!-- a comment --><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsUnknownNamespaceDeclarationsOnTheRootElement() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:cc=\"http://creativecommons.org/ns#\" xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" xmlns:sodipodi=\"http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd\" xmlns:inkscape=\"http://www.inkscape.org/namespaces/inkscape\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsUnknownAttributesOnTheRootElement() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" sodipodi:docname=\"earth.svg\" inkscape:version=\"0.92.3\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun skipsForeignNamespaceElements() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" xmlns:cc=\"http://creativecommons.org/ns#\" id=\"glyph1\">" +
                    "<metadata><rdf:RDF><cc:Work><dc:title>earth</dc:title></cc:Work></rdf:RDF></metadata>" +
                    "<sodipodi:namedview id=\"namedview1\"/>" +
                    "<path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsUnknownAttributesOnAGroup() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:inkscape=\"http://www.inkscape.org/namespaces/inkscape\" id=\"glyph1\">" +
                    "<g inkscape:label=\"Layer 1\" inkscape:groupmode=\"layer\" id=\"layer1\">" +
                    "<path fill=\"#000000\" d=\"M0 0L1 0Z\"/></g></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun acceptsAnIdOnADefsElement() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><defs id=\"defs6107\"/><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>",
            ),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun stillRejectsADoctypeDeclaration() {
        val result = SvgOpenTypeReader.read(
            svgTable("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">\n<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun stillRejectsEntities() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" d=\"M0 0L1 0Z\" data-foo=\"&amp;\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun acceptsStyleAttributeWithFillDeclaration() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path style=\"fill:#112233\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val path = assertIs<GlyphPaintNode.Path>(paint.nodes.single())
        assertEquals(GlyphColor(17, 34, 51), path.color)
    }

    @Test
    fun styleOverridesPresentationAttribute() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#000000\" style=\"fill:#112233\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val path = assertIs<GlyphPaintNode.Path>(paint.nodes.single())
        assertEquals(GlyphColor(17, 34, 51), path.color)
    }

    @Test
    fun acceptsStrokeOnlyShapeWithStyleAttribute() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path style=\"fill:none;stroke:#2b0000;stroke-width:6.5\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val stroke = assertIs<GlyphPaintNode.StrokePath>(paint.nodes.single())
        assertEquals(GlyphColor(43, 0, 0), stroke.color)
        assertEquals(6.5, stroke.width)
        assertEquals(GlyphPaintStrokeLineCap.BUTT, stroke.lineCap)
        assertEquals(GlyphPaintStrokeLineJoin.MITER, stroke.lineJoin)
    }

    @Test
    fun acceptsFillAndStrokeOnTheSameShape() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"#112233\" stroke=\"#445566\" stroke-width=\"2\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        // Fill and stroke are separate roots, wrapped in a Group.
        val group = assertIs<GlyphPaintNode.Group>(paint.nodes[paint.rootNode])
        assertEquals(2, group.children.size)
        val fill = assertIs<GlyphPaintNode.Path>(paint.nodes[group.children[0]])
        assertEquals(GlyphColor(17, 34, 51), fill.color)
        val stroke = assertIs<GlyphPaintNode.StrokePath>(paint.nodes[group.children[1]])
        assertEquals(GlyphColor(68, 85, 102), stroke.color)
        assertEquals(2.0, stroke.width)
    }

    @Test
    fun strokeNonePaintsNoStroke() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path style=\"fill:#ff2a2a;stroke:none;stroke-width:0\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertEquals(1, paint.nodes.size)
        assertIs<GlyphPaintNode.Path>(paint.nodes.single())
    }

    @Test
    fun acceptsStrokeLineCapAndLineJoin() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"none\" stroke=\"#000000\" stroke-width=\"3\" stroke-linecap=\"round\" stroke-linejoin=\"bevel\" stroke-miterlimit=\"2.5\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val stroke = assertIs<GlyphPaintNode.StrokePath>(paint.nodes.single())
        assertEquals(GlyphPaintStrokeLineCap.ROUND, stroke.lineCap)
        assertEquals(GlyphPaintStrokeLineJoin.BEVEL, stroke.lineJoin)
        assertEquals(2.5, stroke.miterLimit)
    }

    @Test
    fun acceptsStrokeOpacity() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"none\" stroke=\"#000000\" stroke-width=\"3\" stroke-opacity=\"0.5\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val stroke = assertIs<GlyphPaintNode.StrokePath>(paint.nodes.single())
        assertEquals(0.5, stroke.opacity)
    }

    @Test
    fun rejectsStrokeDasharrayOtherThanNone() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"none\" stroke=\"#000000\" stroke-width=\"3\" stroke-dasharray=\"5,3\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = strokeProfile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun rejectsStrokeWhenProfileDoesNotAcceptStrokePath() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path fill=\"none\" stroke=\"#000000\" stroke-width=\"3\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun schemaFourProfileAcceptsLinearGradient() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\">" +
                    "<defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"0\">" +
                    "<stop offset=\"0\" stop-color=\"#123456\"/>" +
                    "<stop offset=\"1\" stop-color=\"#abcdef\"/>" +
                    "</linearGradient></defs>" +
                    "<rect x=\"0\" y=\"0\" width=\"4\" height=\"5\" fill=\"url(#g)\"/>" +
                    "</svg>",
            ),
            glyphCount = 2,
            profile = schemaFourGradientProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertTrue(paint.nodes.any { it is GlyphPaintNode.LinearGradient })
    }

    @Test
    fun schemaFourProfileAcceptsRadialGradient() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\">" +
                    "<defs><radialGradient id=\"g\" cx=\"0.5\" cy=\"0.5\" r=\"0.5\">" +
                    "<stop offset=\"0\" stop-color=\"#123456\"/>" +
                    "<stop offset=\"1\" stop-color=\"#abcdef\"/>" +
                    "</radialGradient></defs>" +
                    "<rect x=\"0\" y=\"0\" width=\"4\" height=\"5\" fill=\"url(#g)\"/>" +
                    "</svg>",
            ),
            glyphCount = 2,
            profile = schemaFourGradientProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertTrue(paint.nodes.any { it is GlyphPaintNode.RadialGradient })
    }

    @Test
    fun schemaFourProfileAcceptsClipPath() {
        val result = SvgOpenTypeReader.read(
            svgTable(
                "<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\">" +
                    "<defs><clipPath id=\"c\"><rect x=\"0\" y=\"0\" width=\"2\" height=\"2\"/></clipPath></defs>" +
                    "<rect x=\"0\" y=\"0\" width=\"4\" height=\"5\" fill=\"#112233\" clip-path=\"url(#c)\"/>" +
                    "</svg>",
            ),
            glyphCount = 2,
            profile = schemaFourGradientProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertTrue(paint.nodes.any { it is GlyphPaintNode.PathClip })
    }

    @Test
    fun rejectsMalformedStyleAttribute() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><path style=\"fill\" d=\"M0 0L1 0Z\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.FontDataFailure>(failure.error)
    }

    @Test
    fun toleratesEditorAttributesOnAPath() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:sodipodi=\"http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd\" xmlns:inkscape=\"http://www.inkscape.org/namespaces/inkscape\" id=\"glyph1\"><path sodipodi:nodetypes=\"cccc\" inkscape:connector-curvature=\"0\" d=\"M0 0L1 0Z\" fill=\"#112233\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val path = assertIs<GlyphPaintNode.Path>(paint.nodes.single())
        assertEquals(GlyphColor(17, 34, 51), path.color)
    }

    @Test
    fun toleratesUnknownAttributesOnARect() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><rect x=\"0\" y=\"0\" width=\"10\" height=\"10\" fill=\"#112233\" data-editor=\"ink\" custom:attr=\"value\"/></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun toleratesUnknownAttributesOnACircle() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><circle cx=\"5\" cy=\"5\" r=\"3\" fill=\"#112233\" data-editor=\"ink\"/></svg>"),
            glyphCount = 2,
            profile = svgTestProfile(
                schemaVersion = 2,
                nodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.TRANSFORM),
                maxTransforms = 1,
            ),
            unitsPerEm = 1000,
        )

        assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result)
    }

    @Test
    fun stillRejectsNonSelfClosingShapes() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><rect width=\"10\" height=\"10\" fill=\"#112233\"></rect></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun wrapsAGroupWithOpacityInADestinationInComposite() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g opacity=\"0.5\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>"),
            glyphCount = 2,
            profile = opacityProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        val composite = assertIs<GlyphPaintNode.Composite>(paint.nodes[paint.rootNode])
        assertEquals(GlyphPaintCompositionMode.DESTINATION_IN, composite.mode)
        val mask = assertIs<GlyphPaintNode.Solid>(paint.nodes[composite.source])
        assertEquals(0.5, mask.opacity)
    }

    @Test
    fun groupWithoutOpacityProducesNoComposite() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>"),
            glyphCount = 2,
            profile = opacityProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertTrue(paint.nodes.none { it is GlyphPaintNode.Composite })
    }

    @Test
    fun groupWithFullOpacityProducesNoComposite() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g opacity=\"1\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>"),
            glyphCount = 2,
            profile = opacityProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertTrue(paint.nodes.none { it is GlyphPaintNode.Composite })
    }

    @Test
    fun rejectsGroupOpacityWhenProfileDoesNotAcceptComposite() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g opacity=\"0.5\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>"),
            glyphCount = 2,
            profile = profile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun nestedOpacityGroupsWrapEachLevel() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g opacity=\"0.5\"><g opacity=\"0.5\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></g></svg>"),
            glyphCount = 2,
            profile = opacityProfile(),
            unitsPerEm = 1000,
        )

        val data = assertIs<FontOperationResult.Success<SvgOpenTypeData>>(result).value
        val paint = assertIs<SvgGlyphPaint.Paint>(data.glyphPaint(GlyphId(1))).paint
        assertEquals(2, paint.nodes.count { it is GlyphPaintNode.Composite })
    }

    @Test
    fun rejectsInvalidGroupOpacity() {
        val result = SvgOpenTypeReader.read(
            svgTable("<svg xmlns=\"http://www.w3.org/2000/svg\" id=\"glyph1\"><g opacity=\"abc\"><path fill=\"#112233\" d=\"M0 0L1 0Z\"/></g></svg>"),
            glyphCount = 2,
            profile = opacityProfile(),
            unitsPerEm = 1000,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.FontDataFailure>(failure.error)
    }

    private fun profile(
        maxDepth: Int = 4,
        maxSourceBytes: Int = 4_096,
        maxSvgDocuments: Int = 1,
        maxSvgTransformOperations: Int = 4,
        maxNodes: Int = 4,
        maxPaths: Int = 2,
    ): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(GlyphPaintNodeKind.PATH, GlyphPaintNodeKind.GROUP),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = maxNodes,
            maxReferences = 4,
            maxDepth = maxDepth,
            maxSourceBytes = maxSourceBytes,
            maxPaths = maxPaths,
            maxSvgDocuments = maxSvgDocuments,
            maxSvgTransformOperations = maxSvgTransformOperations,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 4_096,
            maxContours = 2,
            maxPoints = 8,
            maxCompositeDepth = 1,
            maxCompositeComponents = 1,
        ),
    )

    private fun strokeProfile(
        maxDepth: Int = 4,
        maxNodes: Int = 8,
        maxPaths: Int = 4,
    ): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
            GlyphPaintNodeKind.STROKE_PATH,
            GlyphPaintNodeKind.GROUP,
            GlyphPaintNodeKind.PATH_CLIP,
        ),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = maxNodes,
            maxReferences = 8,
            maxDepth = maxDepth,
            maxSourceBytes = 4_096,
            maxPaths = maxPaths,
            maxSvgDocuments = 1,
            maxSvgTransformOperations = 4,
            maxClips = 4,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 4_096,
            maxContours = 2,
            maxPoints = 8,
            maxCompositeDepth = 1,
            maxCompositeComponents = 1,
        ),
        schemaVersion = 4,
    )

    /**
     * Profil schéma 4 acceptant les dégradés et les clip paths — le cas que les checks
     * `schemaVersion != 3` du reader refusaient avant d'être relâchés en `schemaVersion < 3`.
     */
    private fun schemaFourGradientProfile(): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
            GlyphPaintNodeKind.GROUP,
            GlyphPaintNodeKind.LINEAR_GRADIENT,
            GlyphPaintNodeKind.RADIAL_GRADIENT,
            GlyphPaintNodeKind.PATH_CLIP,
            GlyphPaintNodeKind.TRANSFORM,
        ),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = 16,
            maxReferences = 16,
            maxDepth = 8,
            maxSourceBytes = 4_096,
            maxPaths = 4,
            maxSvgDocuments = 1,
            maxSvgTransformOperations = 4,
            maxGradients = 2,
            maxColorStops = 4,
            maxTransforms = 4,
            maxClips = 4,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 4_096,
            maxContours = 2,
            maxPoints = 8,
            maxCompositeDepth = 1,
            maxCompositeComponents = 1,
        ),
        schemaVersion = 4,
        acceptedGradientExtendModes = GlyphPaintExtendMode.entries,
        acceptedGradientInterpolationSpaces = GlyphPaintInterpolationSpace.entries,
        acceptedGradientAlphaInterpolationModes = GlyphPaintAlphaInterpolationMode.entries,
    )

    private fun opacityProfile(
        maxDepth: Int = 8,
        maxNodes: Int = 16,
        maxPaths: Int = 4,
    ): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(
            GlyphPaintNodeKind.PATH,
            GlyphPaintNodeKind.GROUP,
            GlyphPaintNodeKind.SOLID,
            GlyphPaintNodeKind.COMPOSITE,
            GlyphPaintNodeKind.TRANSFORM,
        ),
        acceptedCompositionModes = listOf(
            GlyphPaintCompositionMode.SOURCE_OVER,
            GlyphPaintCompositionMode.DESTINATION_IN,
        ),
        limits = PaintGraphLimits(
            maxNodes = maxNodes,
            maxReferences = 16,
            maxDepth = maxDepth,
            maxSourceBytes = 4_096,
            maxPaths = maxPaths,
            maxSvgDocuments = 1,
            maxSvgTransformOperations = 4,
            maxTransforms = 4,
            maxComposites = 4,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 4_096,
            maxContours = 2,
            maxPoints = 8,
            maxCompositeDepth = 1,
            maxCompositeComponents = 1,
        ),
        schemaVersion = 4,
    )

    private fun svgTable(
        document: String,
        firstGlyphId: Int = 1,
        lastGlyphId: Int = 1,
    ): ByteArray = svgTestTable(document, firstGlyphId, lastGlyphId)

    private fun overlappingSvgTable(document: String): ByteArray = svgOverlappingTestTable(document)
}

private fun ByteArray.writeUInt32(offset: Int, value: UInt) {
    this[offset] = (value shr 24).toByte()
    this[offset + 1] = (value shr 16).toByte()
    this[offset + 2] = (value shr 8).toByte()
    this[offset + 3] = value.toByte()
}

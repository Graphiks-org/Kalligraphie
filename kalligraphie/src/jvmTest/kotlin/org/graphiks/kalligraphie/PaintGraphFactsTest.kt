package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontGlyphRequest
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantSnapshot
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintExtendMode
import org.graphiks.kalligraphie.api.GlyphPaintIR
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintOrigin
import org.graphiks.kalligraphie.api.GlyphPaintTransformKind
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphLimits
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** What a paint graph tells about itself: the kind of its transforms, the origin of the graph. */
class PaintGraphFactsTest {

    @Test
    fun transformNodesCarryTheKindOfTheirPaintFormat() {
        val expected = listOf(
            109 to GlyphPaintTransformKind.AFFINE,
            113 to GlyphPaintTransformKind.TRANSLATE,
            86 to GlyphPaintTransformKind.SCALE,
            84 to GlyphPaintTransformKind.SCALE,
            87 to GlyphPaintTransformKind.SCALE,
            99 to GlyphPaintTransformKind.ROTATE,
            100 to GlyphPaintTransformKind.ROTATE,
            103 to GlyphPaintTransformKind.SKEW,
            104 to GlyphPaintTransformKind.SKEW,
        )
        for ((glyphId, kind) in expected) {
            assertEquals(listOf(kind), transformKinds(skiaFixtureGraph(glyphId)), "glyph $glyphId")
        }
    }

    @Test
    fun variablePaintFormatsCarryTheKindOfTheirShape() {
        // KalligraphieVarCOLRv1 'moved' (gid 4) is painted by a variable translation, paint format 15.
        assertEquals(listOf(GlyphPaintTransformKind.TRANSLATE), transformKinds(variableFontGraph(4)))
    }

    @Test
    fun paintGraphsTellWhereTheyComeFrom() {
        assertEquals(GlyphPaintOrigin.COLR_V1, skiaFixtureGraph(8).origin)
        assertEquals(GlyphPaintOrigin.LEGACY_LAYERS, skiaFixtureGraph(168).origin)
        val ownOutline = skiaFixtureGraph(2)
        assertEquals(GlyphPaintOrigin.OUTLINE, ownOutline.origin)
        assertEquals(1, ownOutline.nodes.size)
        assertIs<GlyphPaintNode.SolidOutline>(ownOutline.nodes.single())
    }

    private fun transformKinds(graph: GlyphPaintIR): List<GlyphPaintTransformKind> =
        graph.nodes.filterIsInstance<GlyphPaintNode.Transform>().map { it.kind }

    /** Paint graph of [glyphId] in the Skia COLR version 1 test glyphs, read with a profile that accepts everything. */
    private fun skiaFixtureGraph(glyphId: Int): GlyphPaintIR =
        paintGraph(decodeSkiaColrV1Fixture(), "Skia COLR v1 test glyphs", glyphId)

    /** Paint graph of [glyphId] in the variable COLR version 1 fixture, at its default location. */
    private fun variableFontGraph(glyphId: Int): GlyphPaintIR {
        val bytes = checkNotNull(
            javaClass.getResourceAsStream("/fonts/kalligraphie-var-colr/KalligraphieVarCOLRv1.ttf"),
        ).use { it.readBytes() }
        return paintGraph(bytes, "Kalligraphie variable COLR v1 fixture", glyphId)
    }

    private fun paintGraph(bytes: ByteArray, provenance: String, glyphId: Int): GlyphPaintIR {
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance(provenance)))
        val profile = PaintGraphProfile(
            acceptedNodeKinds = GlyphPaintNodeKind.entries,
            acceptedCompositionModes = GlyphPaintCompositionMode.entries,
            acceptedGradientExtendModes = GlyphPaintExtendMode.entries,
            limits = PaintGraphLimits(
                maxNodes = 16_384, maxReferences = 1_024, maxDepth = 64,
                maxGradients = 4_096, maxColorStops = 16_384, maxTransforms = 4_096,
                maxComposites = 1_024, maxClips = 4_096,
            ),
            outlineProfile = OutlineProfile(
                maxBytes = 1_000_000,
                maxContours = 1_024,
                maxPoints = 65_536,
                maxCompositeDepth = 16,
                maxCompositeComponents = 256,
            ),
            schemaVersion = 3,
        )
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(profile))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        try {
            val asset = success(instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(), requirements))
            try {
                return assertIs<GlyphRepresentation.Paint>(success(asset.resolveGlyph(FontGlyphRequest(GlyphId(glyphId))))).paint
            } finally {
                asset.close()
            }
        } finally {
            resolver.close()
        }
    }

    private fun <T> success(result: FontOperationResult<T>): T = assertIs<FontOperationResult.Success<T>>(result).value
}

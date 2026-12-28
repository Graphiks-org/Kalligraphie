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

    @Test
    fun aOneLayerBaseIsALayerStack() {
        // EmojiTwo 'u1F310' (gid 373) has one layer in its version 0 base record. Its graph is a single
        // solid outline, like the graph of a glyph without a color definition: only the origin tells a
        // layer stack from the glyph's own outline.
        val oneLayer = emojiTwoGraph(373)
        assertEquals(GlyphPaintOrigin.LEGACY_LAYERS, oneLayer.origin)
        assertEquals(1, oneLayer.nodes.size)
        assertIs<GlyphPaintNode.SolidOutline>(oneLayer.nodes.single())
    }

    private fun transformKinds(graph: GlyphPaintIR): List<GlyphPaintTransformKind> =
        graph.nodes.filterIsInstance<GlyphPaintNode.Transform>().map { it.kind }

    /** Paint graph of [glyphId] in the Skia COLR version 1 test glyphs, read with a profile that accepts everything. */
    private fun skiaFixtureGraph(glyphId: Int): GlyphPaintIR =
        paintGraph(decodeSkiaColrV1Fixture(), "Skia COLR v1 test glyphs", glyphId, version1Profile())

    /** Paint graph of [glyphId] in the variable COLR version 1 fixture, at its default location. */
    private fun variableFontGraph(glyphId: Int): GlyphPaintIR = paintGraph(
        fixtureBytes("/fonts/kalligraphie-var-colr/KalligraphieVarCOLRv1.ttf"),
        "Kalligraphie variable COLR v1 fixture",
        glyphId,
        version1Profile(),
    )

    /** Paint graph of [glyphId] in the EmojiTwo COLR version 0 fixture. */
    private fun emojiTwoGraph(glyphId: Int): GlyphPaintIR = paintGraph(
        fixtureBytes("/fonts/emoji-two-colr-v0/EmojiTwoCOLRv0.ttf"),
        "EmojiTwo COLR v0 fixture",
        glyphId,
        version0Profile(),
    )

    private fun fixtureBytes(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Fixture $path is missing" }.use { it.readBytes() }

    /** A profile that accepts every node a version 1 table can paint. */
    private fun version1Profile(): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = GlyphPaintNodeKind.entries.filterNot { kind -> kind == GlyphPaintNodeKind.STROKE_PATH },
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

    /**
     * A profile for a version 0 table: the facade serves it with the schema 1 paint graph, and the limits
     * bound the table itself too (the EmojiTwo fixture has 2 632 base records and a 1 234-entry palette).
     */
    private fun version0Profile(): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(GlyphPaintNodeKind.SOLID_OUTLINE, GlyphPaintNodeKind.GROUP),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = 8,
            maxReferences = 6,
            maxDepth = 2,
            maxSourceBytes = 200_000,
            maxPaths = 6,
            maxPalettes = 2,
            maxPaletteEntries = 2_000,
            maxColorRecords = 2_000,
            maxBaseGlyphRecords = 3_000,
            maxLayerRecords = 30_000,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 1_000_000,
            maxContours = 256,
            maxPoints = 16_384,
            maxCompositeDepth = 16,
            maxCompositeComponents = 256,
        ),
        schemaVersion = 1,
    )

    private fun paintGraph(bytes: ByteArray, provenance: String, glyphId: Int, profile: PaintGraphProfile): GlyphPaintIR {
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance(provenance)))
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

    private fun <T> success(result: FontOperationResult<T>): T {
        check(result is FontOperationResult.Success<T>) { "Expected a success, got: $result" }
        return result.value
    }
}

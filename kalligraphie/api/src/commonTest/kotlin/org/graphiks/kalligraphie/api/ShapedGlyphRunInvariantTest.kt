package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ShapedGlyphRunInvariantTest {
    @Test
    fun rejectsCaretFactWhoseBoundaryIsNotInternalToItsGlyphCluster() {
        val snapshot = snapshotOf("abcd")

        assertFailsWith<IllegalArgumentException> {
            shapedRun(
                snapshot = snapshot,
                clusters = listOf(cluster(snapshot, ShaperClusterToken(0), 0, 2), cluster(snapshot, ShaperClusterToken(1), 2, 4)),
                glyphs = listOf(glyph(ShaperClusterToken(0)), glyph(ShaperClusterToken(1))),
                caretFacts = listOf(
                    GdefLigatureCaretFact(
                        glyphIndex = 0,
                        state = GdefLigatureCaretState.ABSENT,
                        logicalSourceBoundaries = listOf(snapshot.textIndexAtScalarBoundary(3)),
                    ),
                ),
            )
        }
    }

    @Test
    fun rejectsRunWithAmbiguousRepeatedClusterToken() {
        val snapshot = snapshotOf("ab")

        assertFailsWith<IllegalArgumentException> {
            shapedRun(
                snapshot = snapshot,
                clusters = listOf(cluster(snapshot, ShaperClusterToken(0), 0, 1), cluster(snapshot, ShaperClusterToken(0), 1, 2)),
                glyphs = listOf(glyph(ShaperClusterToken(0)), glyph(ShaperClusterToken(0))),
            )
        }
    }

    @Test
    fun rejectsNonAsciiLanguageTags() {
        listOf("fr-é", "ar-١٢", "ja-日本語").forEach { language ->
            val exception = assertFailsWith<IllegalArgumentException>(
                message = "Expected language tag '$language' to be rejected",
            ) {
                shapedRunWithLanguage(language)
            }

            assertEquals("Shaped run language has invalid basic tag syntax.", exception.message)
        }
    }

    @Test
    fun acceptsAsciiLanguageTags() {
        listOf("en", "en-US", "zh-Hant", "x-private").forEach { language ->
            assertEquals(language, shapedRunWithLanguage(language).language)
        }
    }

    @Test
    fun rejectsStructurallyInvalidLanguageTags() {
        listOf("", "-en", "en-", "en--US").forEach { language ->
            val exception = assertFailsWith<IllegalArgumentException>(
                message = "Expected language tag '$language' to be rejected",
            ) {
                shapedRunWithLanguage(language)
            }

            assertEquals("Shaped run language has invalid basic tag syntax.", exception.message)
        }
    }

    @Test
    fun shapingRequestRejectsANonAsciiLanguageTag() {
        val snapshot = snapshotOf("ab")

        val exception = assertFailsWith<IllegalArgumentException> {
            shapingRequest(snapshot, language = "fr-é")
        }

        assertEquals(
            "Language must use non-empty ASCII alphanumeric subtags separated by single hyphens.",
            exception.message,
        )
    }

    @Test
    fun shapingRequestAcceptsAnAsciiLanguageTag() {
        val snapshot = snapshotOf("ab")

        val request = shapingRequest(snapshot, language = "en-US")

        assertEquals("en-US", request.language)
    }

    private fun shapedRunWithLanguage(language: String): ShapedGlyphRun {
        val snapshot = snapshotOf("ab")
        return shapedRun(
            snapshot = snapshot,
            clusters = listOf(
                cluster(snapshot, ShaperClusterToken(0), 0, 1),
                cluster(snapshot, ShaperClusterToken(1), 1, 2),
            ),
            glyphs = listOf(glyph(ShaperClusterToken(0)), glyph(ShaperClusterToken(1))),
            language = language,
        )
    }

    private fun shapingRequest(snapshot: TextSnapshot, language: String): ShapingRequest {
        val fontKey = FontInstanceKey(
            face = FontFaceId(FontSourceId.Opaque("test", "one", "face"), 0),
            interpretation = FontDataInterpretationVersion("test", "one"),
            layoutSize = LayoutUnit(1f),
        )
        return ShapingRequest(
            snapshot = snapshot,
            itemRange = snapshot.range,
            contextRange = snapshot.range,
            font = object : FontInstance {
                override val key: FontInstanceKey = fontKey
            },
            direction = ShapingDirection.LEFT_TO_RIGHT,
            script = OpenTypeScript("Latn"),
            language = language,
            bidiLevel = 0,
            bot = true,
            eot = true,
            featurePolicy = ShapingFeaturePolicy(
                policyId = "test",
                version = "one",
                application = ShapingFeaturePolicyApplication.PINNED_BACKEND_DEFAULTS,
            ),
            features = emptyList(),
            graphemeClusters = snapshot.scalarRanges(snapshot.range),
        )
    }

    private fun shapedRun(
        snapshot: TextSnapshot,
        clusters: List<ShaperCluster>,
        glyphs: List<ShapedGlyph>,
        caretFacts: List<GdefLigatureCaretFact> = emptyList(),
        language: String = "en",
    ): ShapedGlyphRun =
        ShapedGlyphRun(
            range = snapshot.range,
            fontInstanceKey = FontInstanceKey(
                face = FontFaceId(FontSourceId.Opaque("test", "one", "face"), 0),
                interpretation = FontDataInterpretationVersion("test", "one"),
                layoutSize = LayoutUnit(1f),
            ),
            backendIdentity = ShapingBackendIdentity(
                semantic = ShapingSemanticIdentity(
                    backendId = "test",
                    engineId = "test-engine",
                    engineVersion = "one",
                    shaperId = "test-shaper",
                    featurePolicy = ShapingFeaturePolicy(
                        policyId = "test",
                        version = "one",
                        application = ShapingFeaturePolicyApplication.PINNED_BACKEND_DEFAULTS,
                    ),
                    configurationFingerprint = "test",
                ),
                provenance = ShapingDistributionProvenance(
                    operatingSystem = "test-os",
                    architecture = "test-architecture",
                    artifactId = "test",
                    artifactSha256 = "0".repeat(64),
                    sourceProject = "test-source",
                    sourceRevision = "one",
                    buildChainIdentity = "test-build-chain",
                ),
            ),
            direction = ShapingDirection.LEFT_TO_RIGHT,
            script = OpenTypeScript("Latn"),
            language = language,
            bidiLevel = 0,
            bot = true,
            eot = true,
            featurePolicy = ShapingFeaturePolicy(
                policyId = "test",
                version = "one",
                application = ShapingFeaturePolicyApplication.PINNED_BACKEND_DEFAULTS,
            ),
            features = emptyList(),
            graphemeClusters = snapshot.scalarRanges(snapshot.range),
            glyphs = glyphs,
            clusters = clusters,
            ligatureCaretFacts = caretFacts,
        )

    private fun glyph(token: ShaperClusterToken): ShapedGlyph =
        ShapedGlyph(
            glyphId = GlyphId(1),
            xAdvance = LayoutUnit(1f),
            yAdvance = LayoutUnit(0f),
            xOffset = LayoutUnit(0f),
            yOffset = LayoutUnit(0f),
            safetyFlags = ShapingSafetyFlags(unsafeToBreak = false, unsafeToConcat = false),
            clusterTokens = listOf(token),
        )

    private fun cluster(snapshot: TextSnapshot, token: ShaperClusterToken, start: Int, endExclusive: Int): ShaperCluster =
        ShaperCluster(
            token = token,
            sourceRange = range(snapshot, start, endExclusive),
            scalarRanges = (start until endExclusive).map { scalar -> range(snapshot, scalar, scalar + 1) },
            admissibleGraphemeBoundaries = (start..endExclusive).map(snapshot::textIndexAtScalarBoundary),
        )

    private fun snapshotOf(value: String): TextSnapshot {
        val version = TextVersion.create()
        return TextSnapshot(
            version = version,
            sourceEncoding = SourceEncoding.UTF16,
            scalars = value.map(Char::code),
            sourceRanges = value.indices.map { offset ->
                SourceRange(
                    SourceOffset(version, SourceEncoding.UTF16, offset),
                    SourceOffset(version, SourceEncoding.UTF16, offset + 1),
                )
            },
        )
    }

    private fun range(snapshot: TextSnapshot, start: Int, endExclusive: Int): TextRange =
        TextRange(snapshot.textIndexAtScalarBoundary(start), snapshot.textIndexAtScalarBoundary(endExclusive))
}

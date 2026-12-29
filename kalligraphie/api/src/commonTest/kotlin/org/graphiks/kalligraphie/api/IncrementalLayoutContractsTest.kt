package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class IncrementalLayoutContractsTest {
    @Test
    fun publishedInputIdentityContainsOnlyTextAndTypographyVersions() {
        val textVersion = TextVersion.create()
        val typographyVersion = TypographyVersion.create()

        val identity = IncrementalLayoutInputIdentity(textVersion, typographyVersion)

        assertSame(textVersion, identity.textVersion)
        assertSame(typographyVersion, identity.typographyVersion)
    }

    @Test
    fun obsoleteOutcomeCarriesNoLayoutOrFailurePayload() {
        val result: IncrementalLayoutResult = IncrementalLayoutResult.Obsolete

        val classification = when (result) {
            is IncrementalLayoutResult.Success -> "success"
            is IncrementalLayoutResult.Failure -> "failure"
            IncrementalLayoutResult.Cancelled -> "cancelled"
            IncrementalLayoutResult.Obsolete -> "obsolete"
        }

        assertEquals("obsolete", classification)
    }

    @Test
    fun textChangeSetNormalizesAdjacentSourceEditsAndCountsDecodedTargetScalars() {
        val source = decode("abX")
        val target = decode("a😀e")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(
                TextChange(range(source, 1, 2), range(target, 1, 2)),
                TextChange(range(source, 2, 3), range(target, 2, 3)),
            ),
        )

        val changeSet = assertIs<LayoutContractResult.Success<TextChangeSet>>(result).value
        assertEquals(1, changeSet.changes.size)
        assertEquals(range(source, 1, 3), changeSet.changes.single().sourceRange)
        assertEquals(range(target, 1, 3), changeSet.changes.single().insertedTargetRange)
        assertEquals(2, changeSet.changes.single().insertedScalarCount)
    }

    @Test
    fun versionOrCrossSpaceDeltaIsRejectedAsATypedError() {
        val source = decode("abc")
        val target = decode("adc")
        val other = decode("adc")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(TextChange(range(source, 1, 2), range(other, 1, 2))),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun targetContiguousInsertsAtOneSourceBoundaryBecomeOneInsert() {
        val source = decode("ab")
        val target = decode("aXYb")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(
                TextChange(range(source, 1, 1), range(target, 1, 2)),
                TextChange(range(source, 1, 1), range(target, 2, 3)),
            ),
        )

        val change = assertIs<LayoutContractResult.Success<TextChangeSet>>(result).value.changes.single()
        assertEquals(range(source, 1, 1), change.sourceRange)
        assertEquals(range(target, 1, 3), change.insertedTargetRange)
        assertEquals(2, change.insertedScalarCount)
    }

    @Test
    fun overlappingSourceRangesFailWithATypedError() {
        val source = decode("abcd")
        val target = decode("aXd")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(
                TextChange(range(source, 1, 3), range(target, 1, 2)),
                TextChange(range(source, 2, 3), range(target, 2, 2)),
            ),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.OverlappingRanges>(it.error)
        }
    }

    @Test
    fun targetRangesMustAccountForUnchangedTextBetweenSourceEdits() {
        val source = decode("abc")
        val target = decode("axc")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(TextChange(range(source, 1, 2), range(target, 2, 3))),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.InvalidTextChange>(it.error)
        }
    }

    @Test
    fun targetAccountingRejectsAnUnmarkedScalarChange() {
        val source = decode("abc")
        val target = decode("xYc")

        val result = TextChangeSet.create(
            source,
            target,
            listOf(TextChange(range(source, 1, 2), range(target, 1, 2))),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.InvalidTextChange>(it.error)
        }
    }

    @Test
    fun provenRangeChangeIsDerivedFromTheAuthoritativeTextChangeSet() {
        val source = decode("abc")
        val target = decode("aXYc")
        val changeSet = assertIs<LayoutContractResult.Success<TextChangeSet>>(
            TextChangeSet.create(
                source,
                target,
                listOf(TextChange(range(source, 1, 2), range(target, 1, 3))),
            ),
        ).value

        val rangeChange = RangeChange.from(changeSet)

        assertEquals(listOf(range(source, 1, 2)), rangeChange.sourceRanges)
        assertEquals(listOf(range(target, 1, 3)), rangeChange.targetRanges)
    }

    @Test
    fun replacementEndBoundaryFollowedByAnInsertionMapsPastItOnlyAfterTheInsertion() {
        val fixture = replacementThenInsertionFixture()

        assertEquals(
            fixture.target.textIndexAtScalarBoundary(6),
            fixture.changeSet.mapSourceBoundaryToTarget(
                fixture.source.textIndexAtScalarBoundary(5),
                fixture.target,
                afterInsertion = true,
            ),
        )
        assertEquals(
            fixture.target.textIndexAtScalarBoundary(4),
            fixture.changeSet.mapSourceBoundaryToTarget(
                fixture.source.textIndexAtScalarBoundary(5),
                fixture.target,
                afterInsertion = false,
            ),
        )
    }

    @Test
    fun unchangedRangeAfterAReplacementEndInsertionExcludesTheInsertedScalars() {
        val fixture = replacementThenInsertionFixture()

        val mapped = assertNotNull(
            fixture.changeSet.mapUnchangedSourceRangeToTarget(range(fixture.source, 5, 8), fixture.target),
        )

        assertEquals(range(fixture.target, 6, 9), mapped)
        assertEquals("fgh".map(Char::code), scalarsBetween(fixture.target, mapped))
    }

    @Test
    fun emptyRangeAtAReplacementEndInsertionMapsToOneBoundaryBeforeTheInsertion() {
        val fixture = replacementThenInsertionFixture()

        val mapped = fixture.changeSet.mapUnchangedSourceRangeToTarget(range(fixture.source, 5, 5), fixture.target)

        assertEquals(range(fixture.target, 4, 4), mapped)
    }

    @Test
    fun leadingUnchangedRangeBeforeAReplacementMapsWithoutTheReplacement() {
        val fixture = replacementThenInsertionFixture()

        val mapped = assertNotNull(
            fixture.changeSet.mapUnchangedSourceRangeToTarget(range(fixture.source, 0, 2), fixture.target),
        )

        assertEquals(range(fixture.target, 0, 2), mapped)
        assertEquals("ab".map(Char::code), scalarsBetween(fixture.target, mapped))
    }

    @Test
    fun unchangedRangeIntersectingAnEditIsNotMappable() {
        val fixture = replacementThenInsertionFixture()

        assertNull(fixture.changeSet.mapUnchangedSourceRangeToTarget(range(fixture.source, 0, 5), fixture.target))
        assertNull(fixture.changeSet.mapUnchangedSourceRangeToTarget(range(fixture.source, 3, 6), fixture.target))
    }

    @Test
    fun changeSetBoundaryMappingCoversLeadingInteriorAndTrailingBoundaries() {
        val fixture = replacementThenInsertionFixture()

        listOf(true, false).forEach { afterInsertion ->
            assertEquals(
                fixture.target.textIndexAtScalarBoundary(0),
                fixture.changeSet.mapSourceBoundaryToTarget(
                    fixture.source.textIndexAtScalarBoundary(0),
                    fixture.target,
                    afterInsertion,
                ),
            )
            assertEquals(
                fixture.target.textIndexAtScalarBoundary(2),
                fixture.changeSet.mapSourceBoundaryToTarget(
                    fixture.source.textIndexAtScalarBoundary(2),
                    fixture.target,
                    afterInsertion,
                ),
            )
            assertEquals(
                fixture.target.textIndexAtScalarBoundary(9),
                fixture.changeSet.mapSourceBoundaryToTarget(
                    fixture.source.textIndexAtScalarBoundary(8),
                    fixture.target,
                    afterInsertion,
                ),
            )
        }
        assertNull(
            fixture.changeSet.mapSourceBoundaryToTarget(
                fixture.source.textIndexAtScalarBoundary(3),
                fixture.target,
                afterInsertion = true,
            ),
        )
        assertNull(
            fixture.changeSet.mapSourceBoundaryToTarget(
                fixture.source.textIndexAtScalarBoundary(4),
                fixture.target,
                afterInsertion = false,
            ),
        )
    }

    @Test
    fun pureInsertionChangeSetMapsEmptyLeadingAndTrailingRanges() {
        val source = decode("abcd")
        val target = decode("abXYcd")
        val changeSet = assertIs<LayoutContractResult.Success<TextChangeSet>>(
            TextChangeSet.create(
                source,
                target,
                listOf(TextChange(range(source, 2, 2), range(target, 2, 4))),
            ),
        ).value

        assertEquals(range(target, 2, 2), changeSet.mapUnchangedSourceRangeToTarget(range(source, 2, 2), target))
        assertEquals(range(target, 0, 2), changeSet.mapUnchangedSourceRangeToTarget(range(source, 0, 2), target))
        val trailing = assertNotNull(changeSet.mapUnchangedSourceRangeToTarget(range(source, 2, 4), target))
        assertEquals(range(target, 4, 6), trailing)
        assertEquals("cd".map(Char::code), scalarsBetween(target, trailing))
        assertEquals(
            target.textIndexAtScalarBoundary(4),
            changeSet.mapSourceBoundaryToTarget(source.textIndexAtScalarBoundary(2), target, afterInsertion = true),
        )
        assertEquals(
            target.textIndexAtScalarBoundary(2),
            changeSet.mapSourceBoundaryToTarget(source.textIndexAtScalarBoundary(2), target, afterInsertion = false),
        )
    }

    @Test
    fun fontPolicyDeltaWithoutProvenRangesRequiresFullInvalidation() {
        val sourcePolicy = policy(version = "1")
        val targetPolicy = policy(version = "2")

        val delta = FontResolutionPolicyDelta(sourcePolicy, targetPolicy)

        assertSame(RangeChange.FullInvalidation, delta.rangeChange)
    }

    @Test
    fun requestRejectsChangedTextCheckpointWithoutATextDelta() {
        val source = decode("abc")
        val target = decode("abc")
        val typography = typography(TypographyVersion.create())
        val input = LayoutInput(target, typography)
        val previousState = state(source, typography.version)

        val result = request(input, previousState, delta = null)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsChangedTypographyCheckpointWithoutATypographyDelta() {
        val text = decode("abc")
        val sourceTypography = TypographyVersion.create()
        val targetTypography = typography(TypographyVersion.create())
        val input = LayoutInput(text, targetTypography)
        val previousState = state(text, sourceTypography)

        val result = request(input, previousState, delta = null)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsCoverageWhoseRangeUsesAnotherTextVersion() {
        val text = decode("abc")
        val foreign = decode("abc")
        val typography = typography(TypographyVersion.create())
        val input = LayoutInput(text, typography)
        val previousState = LayoutStateHandle(
            identity = "foreign-coverage",
            checkpoint = LayoutCheckpoint(text.version, typography.version),
            coverage = LayoutCoverage(text.version, foreign.range, isComplete = true),
        )

        val result = request(input, previousState, delta = null)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestAcceptsSameVersionCheckpointWithoutADelta() {
        val text = decode("abc")
        val typography = typography(TypographyVersion.create())
        val input = LayoutInput(text, typography)

        val result = request(input, state(text, typography.version), delta = null)

        assertIs<LayoutContractResult.Success<IncrementalLayoutRequest>>(result)
    }

    @Test
    fun requestAcceptsDeltasThatProveBothVersionTransitions() {
        val source = decode("abc")
        val target = decode("adc")
        val sourceTypography = TypographyVersion.create()
        val targetTypography = typography(TypographyVersion.create())
        val textDelta = assertIs<LayoutContractResult.Success<TextChangeSet>>(
            TextChangeSet.create(
                source,
                target,
                listOf(TextChange(range(source, 1, 2), range(target, 1, 2))),
            ),
        ).value
        val typographyDelta = TypographyDelta(sourceTypography, targetTypography.version)
        val input = LayoutInput(target, targetTypography)

        val result = request(
            input,
            state(source, sourceTypography),
            LayoutDelta(textDelta, typographyDelta),
        )

        assertIs<LayoutContractResult.Success<IncrementalLayoutRequest>>(result)
    }

    @Test
    fun requestRejectsTypographyProofFromAForeignSourceTextSpace() {
        val fixture = deltaFixture("abc")
        val foreignSource = decode("abc")
        val typographyDelta = fixture.typographyDelta(
            rangeChange = proof(foreignSource, fixture.target, 1, 2),
        )

        val result = fixture.request(typographyDelta)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsTypographyProofFromAForeignTargetTextSpace() {
        val fixture = deltaFixture("abc")
        val foreignTarget = decode("abc")
        val typographyDelta = fixture.typographyDelta(
            rangeChange = proof(fixture.source, foreignTarget, 1, 2),
        )

        val result = fixture.request(typographyDelta)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsPolicyProofFromAForeignSourceTextSpace() {
        val fixture = deltaFixture("abc")
        val foreignSource = decode("abc")
        val typographyDelta = fixture.typographyDelta(
            rangeChange = fixture.provenRanges,
            policyRangeChange = proof(foreignSource, fixture.target, 1, 2),
        )

        val result = fixture.request(typographyDelta)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsPolicyProofFromAForeignTargetTextSpace() {
        val fixture = deltaFixture("abc")
        val foreignTarget = decode("abc")
        val typographyDelta = fixture.typographyDelta(
            rangeChange = fixture.provenRanges,
            policyRangeChange = proof(fixture.source, foreignTarget, 1, 2),
        )

        val result = fixture.request(typographyDelta)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestRejectsDifferentTypographyAndPolicyProofsInTheSameTextSpaces() {
        val fixture = deltaFixture("abcd")
        val typographyDelta = fixture.typographyDelta(
            rangeChange = fixture.provenRanges,
            policyRangeChange = proof(fixture.source, fixture.target, 2, 3),
        )

        val result = fixture.request(typographyDelta)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.InvalidRange>(it.error)
        }
    }

    @Test
    fun initialRequestWithoutPreviousStateOrDeltaIsAccepted() {
        val text = decode("abc")
        val input = LayoutInput(text, typography(TypographyVersion.create()))

        val result = request(input, previousState = null, delta = null)

        assertIs<LayoutContractResult.Success<IncrementalLayoutRequest>>(result)
    }

    @Test
    fun requestWithoutPreviousStateRejectsUnverifiableTypographyProofSource() {
        val target = decode("abc")
        val foreignSource = decode("abc")
        val targetTypography = typography(TypographyVersion.create())
        val typographyDelta = TypographyDelta(
            sourceVersion = TypographyVersion.create(),
            targetVersion = targetTypography.version,
            rangeChange = proof(foreignSource, target, 1, 2),
        )

        val result = request(
            input = LayoutInput(target, targetTypography),
            previousState = null,
            delta = LayoutDelta(typography = typographyDelta),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestWithoutPreviousStateRejectsForeignTypographyProofTarget() {
        val target = decode("abc")
        val foreignTarget = decode("abc")
        val targetTypography = typography(TypographyVersion.create())
        val typographyDelta = TypographyDelta(
            sourceVersion = TypographyVersion.create(),
            targetVersion = targetTypography.version,
            rangeChange = proof(target, foreignTarget, 1, 2),
        )

        val result = request(
            input = LayoutInput(target, targetTypography),
            previousState = null,
            delta = LayoutDelta(typography = typographyDelta),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun requestWithoutPreviousStateRejectsDifferentTypographyAndPolicyProofs() {
        val target = decode("abcd")
        val targetTypography = typography(TypographyVersion.create())
        val typographyDelta = TypographyDelta(
            sourceVersion = TypographyVersion.create(),
            targetVersion = targetTypography.version,
            rangeChange = proof(target, target, 1, 2),
            fontResolutionPolicy = FontResolutionPolicyDelta(
                source = targetTypography.resolutionPolicy,
                target = targetTypography.resolutionPolicy,
                provenRanges = proof(target, target, 2, 3),
            ),
        )

        val result = request(
            input = LayoutInput(target, targetTypography),
            previousState = null,
            delta = LayoutDelta(typography = typographyDelta),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.InvalidRange>(it.error)
        }
    }

    @Test
    fun requestRejectsPolicyDeltaWhoseTargetDoesNotMatchTypographyInput() {
        val target = decode("abc")
        val targetTypography = typography(TypographyVersion.create())
        val policyDelta = FontResolutionPolicyDelta(
            source = targetTypography.resolutionPolicy,
            target = policy(version = "2"),
        )
        val typographyDelta = TypographyDelta(
            sourceVersion = TypographyVersion.create(),
            targetVersion = targetTypography.version,
            fontResolutionPolicy = policyDelta,
        )

        val result = request(
            input = LayoutInput(target, targetTypography),
            previousState = null,
            delta = LayoutDelta(typography = typographyDelta),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun layoutCoverageFactoryRejectsARangeFromAnotherVersion() {
        val text = decode("abc")
        val foreign = decode("abc")

        val result = LayoutCoverage.create(text.version, foreign.range, isComplete = true)

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.VersionMismatch>(it.error)
        }
    }

    @Test
    fun layoutCoverageFactoryAcceptsARangeFromTheDeclaredVersion() {
        val text = decode("abc")

        val result = LayoutCoverage.create(text.version, text.range, isComplete = true)

        assertIs<LayoutContractResult.Success<LayoutCoverage>>(result)
    }

    @Test
    fun layoutCoverageRejectsAnInvalidatedSuffixThatLeavesAnUnreportedGap() {
        val text = decode("abcdef")

        val result = LayoutCoverage.create(
            textVersion = text.version,
            range = range(text, 0, 2),
            isComplete = true,
            invalidatedSuffix = range(text, 3, 6),
        )

        assertIs<LayoutContractResult.Failure>(result).also {
            assertIs<IncrementalLayoutError.InvalidRange>(it.error)
        }
    }

    @Test
    fun layoutCoveragePublishesAnExactStableTailWithoutCallingItInvalid() {
        val text = decode("abcdef")
        val stableTail = LayoutTailState.Stable(range(text, 2, 6))

        val result = LayoutCoverage.create(
            textVersion = text.version,
            range = range(text, 0, 2),
            isComplete = true,
            tailState = stableTail,
        )

        val coverage = assertIs<LayoutContractResult.Success<LayoutCoverage>>(result).value
        assertEquals(stableTail, coverage.tailState)
        assertNull(coverage.invalidatedSuffix)
    }

    @Test
    fun layoutStateRejectsAContinuationOutsideItsCoveredEnd() {
        val text = decode("abcdef")
        val typographyVersion = TypographyVersion.create()
        val coverage = assertIs<LayoutContractResult.Success<LayoutCoverage>>(
            LayoutCoverage.create(text.version, range(text, 0, 2), isComplete = true),
        ).value

        assertFailsWith<IllegalArgumentException> {
            LayoutStateHandle(
                identity = "state",
                checkpoint = LayoutCheckpoint(text.version, typographyVersion),
                coverage = coverage,
                continuation = LayoutContinuationSignature(
                    boundary = text.textIndexAtScalarBoundary(3),
                    semanticValue = "paragraph continuation",
                ),
            )
        }
    }

    private class ChangeSetFixture(
        val source: TextSnapshot,
        val target: TextSnapshot,
        val changeSet: TextChangeSet,
    )

    private fun replacementThenInsertionFixture(): ChangeSetFixture {
        val source = decode("abcdefgh")
        val target = decode("abXYZZfgh")
        val changeSet = assertIs<LayoutContractResult.Success<TextChangeSet>>(
            TextChangeSet.create(
                source,
                target,
                listOf(
                    TextChange(range(source, 2, 5), range(target, 2, 4)),
                    TextChange(range(source, 5, 5), range(target, 4, 6)),
                ),
            ),
        ).value
        return ChangeSetFixture(source, target, changeSet)
    }

    private fun scalarsBetween(snapshot: TextSnapshot, range: TextRange): List<Int> {
        val start = snapshot.textIndexToSource(range.start).value
        val end = snapshot.textIndexToSource(range.endExclusive).value
        return snapshot.scalars.subList(start, end)
    }

    private fun decode(value: String): TextSnapshot {
        val version = TextVersion.create()
        val scalars = mutableListOf<Int>()
        val sourceRanges = mutableListOf<SourceRange>()
        var offset = 0
        while (offset < value.length) {
            val first = value[offset]
            val scalar: Int
            val width: Int
            if (first.isHighSurrogate() && offset + 1 < value.length && value[offset + 1].isLowSurrogate()) {
                scalar = 0x10000 + ((first.code - 0xD800) shl 10) + (value[offset + 1].code - 0xDC00)
                width = 2
            } else {
                scalar = first.code
                width = 1
            }
            scalars += scalar
            sourceRanges += SourceRange(
                SourceOffset(version, SourceEncoding.UTF16, offset),
                SourceOffset(version, SourceEncoding.UTF16, offset + width),
            )
            offset += width
        }
        return TextSnapshot(version, SourceEncoding.UTF16, scalars, sourceRanges)
    }

    private fun range(snapshot: TextSnapshot, start: Int, endExclusive: Int): TextRange =
        TextRange(
            snapshot.textIndexAtScalarBoundary(start),
            snapshot.textIndexAtScalarBoundary(endExclusive),
        )

    private data class DeltaFixture(
        val source: TextSnapshot,
        val target: TextSnapshot,
        val sourceTypographyVersion: TypographyVersion,
        val targetTypography: TypographySnapshot,
        val textDelta: TextChangeSet,
        val provenRanges: RangeChange.Proven,
    ) {
        fun typographyDelta(
            rangeChange: RangeChange,
            policyRangeChange: RangeChange.Proven? = null,
        ): TypographyDelta = TypographyDelta(
            sourceVersion = sourceTypographyVersion,
            targetVersion = targetTypography.version,
            rangeChange = rangeChange,
            fontResolutionPolicy = policyRangeChange?.let { ranges ->
                FontResolutionPolicyDelta(
                    source = targetTypography.resolutionPolicy,
                    target = targetTypography.resolutionPolicy,
                    provenRanges = ranges,
                )
            },
        )

    }

    private fun DeltaFixture.request(
        typographyDelta: TypographyDelta,
    ): LayoutContractResult<IncrementalLayoutRequest> = request(
        input = LayoutInput(target, targetTypography),
        previousState = state(source, sourceTypographyVersion),
        delta = LayoutDelta(textDelta, typographyDelta),
    )

    private fun deltaFixture(text: String): DeltaFixture {
        val source = decode(text)
        val target = decode(text)
        val textDelta = replacementDelta(source, target, 1, 2)
        return DeltaFixture(
            source = source,
            target = target,
            sourceTypographyVersion = TypographyVersion.create(),
            targetTypography = typography(TypographyVersion.create()),
            textDelta = textDelta,
            provenRanges = RangeChange.from(textDelta),
        )
    }

    private fun proof(
        source: TextSnapshot,
        target: TextSnapshot,
        start: Int,
        endExclusive: Int,
    ): RangeChange.Proven = RangeChange.from(replacementDelta(source, target, start, endExclusive))

    private fun replacementDelta(
        source: TextSnapshot,
        target: TextSnapshot,
        start: Int,
        endExclusive: Int,
    ): TextChangeSet = assertIs<LayoutContractResult.Success<TextChangeSet>>(
        TextChangeSet.create(
            source,
            target,
            listOf(TextChange(range(source, start, endExclusive), range(target, start, endExclusive))),
        ),
    ).value

    private fun policy(version: String): FontResolutionPolicySnapshot {
        val face = FontFaceId(
            source = FontSourceId.Opaque("tests", "generation", "face"),
            faceIndex = 0,
        )
        return FontResolutionPolicySnapshot(
            generation = FontCatalogGeneration("generation"),
            policyId = "tests",
            version = version,
            candidates = listOf(FontResolutionCandidate(face)),
            lastResortFace = face,
        )
    }

    private fun typography(version: TypographyVersion): TypographySnapshot {
        val generation = FontCatalogGeneration("generation")
        val face = FontFaceId(
            source = FontSourceId.Opaque("tests", "generation", "face"),
            faceIndex = 0,
        )
        val faceRecord = FontFaceRecord(
            id = face,
            metadata = FontFaceMetadata("Test", "Regular", unitsPerEm = 1_000, glyphCount = 1),
            capabilities = FontFaceCapabilities(characterMapping = true, shaping = true, outline = true),
        )
        val catalog = object : FontCatalogSnapshot {
            override val generation: FontCatalogGeneration = generation
            override val faces: List<FontFaceRecord> = listOf(faceRecord)

            override fun openAssetResolver(): FontOperationResult<FontAssetResolverHandle> = error("Not used")

            override fun resolveFace(
                faceId: FontFaceId,
                requirements: FontAccessRequirementsSnapshot,
            ): FontOperationResult<FontFace> = error("Not used")
        }
        return TypographySnapshot(
            version = version,
            fontCatalog = catalog,
            resolutionPolicy = FontResolutionPolicySnapshot(
                generation = generation,
                policyId = "tests",
                version = "1",
                candidates = listOf(FontResolutionCandidate(face)),
                lastResortFace = face,
            ),
            fontInstanceDescriptor = FontInstanceDescriptor(),
        )
    }

    private fun state(text: TextSnapshot, typographyVersion: TypographyVersion): LayoutStateHandle =
        LayoutStateHandle(
            identity = "previous",
            checkpoint = LayoutCheckpoint(text.version, typographyVersion),
            coverage = assertIs<LayoutContractResult.Success<LayoutCoverage>>(
                LayoutCoverage.create(text.version, text.range, isComplete = true),
            ).value,
        )

    private fun request(
        input: LayoutInput,
        previousState: LayoutStateHandle?,
        delta: LayoutDelta?,
    ): LayoutContractResult<IncrementalLayoutRequest> = createIncrementalLayoutRequest(
        input = input,
        requestedRange = input.text.range,
        constraints = HorizontalParagraphConstraints(
            region = LayoutRect(LayoutUnit(0f), LayoutUnit(0f), LayoutUnit(100f), LayoutUnit(100f)),
            lineMetrics = LineVerticalMetrics(LayoutUnit(10f), LayoutUnit(2f)),
        ),
        overscan = LineOverscan(1),
        previousState = previousState,
        delta = delta,
        cancellationToken = CancellationToken.none,
    )
}

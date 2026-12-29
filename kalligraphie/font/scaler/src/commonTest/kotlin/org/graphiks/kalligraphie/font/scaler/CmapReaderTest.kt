package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CmapReaderTest {
    @Test
    fun prefersPlatform310Format12OverAllOtherSupportedUnicodeSubtables() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format4Subtable(delta = 100, platformId = 0, encodingId = 3),
                format4Subtable(delta = 50, platformId = 3, encodingId = 1),
                format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 300, platformId = 0, encodingId = 4),
                format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 400, platformId = 3, encodingId = 10),
            ),
            codePoint = 0x41,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(400, success.value.glyphId.value)
    }

    @Test
    fun prefersPlatform0Format12OverFormat4WhenPlatform310IsAbsent() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format4Subtable(delta = 100, platformId = 0, encodingId = 3),
                format4Subtable(delta = 50, platformId = 3, encodingId = 1),
                format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 300, platformId = 0, encodingId = 4),
            ),
            codePoint = 0x41,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(300, success.value.glyphId.value)
    }

    @Test
    fun prefersPlatform31Format4OverPlatform0Format4WhenNoFormat12Exists() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format4Subtable(delta = 100, platformId = 0, encodingId = 3),
                format4Subtable(delta = 50, platformId = 3, encodingId = 1),
            ),
            codePoint = 0x41,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(115, success.value.glyphId.value)
    }

    @Test
    fun prefersLowerOffsetWhenTwoSubtablesHaveTheSamePriority() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 300, platformId = 0, encodingId = 4),
                format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 301, platformId = 0, encodingId = 6),
            ),
            codePoint = 0x41,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(300, success.value.glyphId.value)
    }

    @Test
    fun selectsMicrosoftSymbolSubtableWhenNoUnicodeSubtableExists() {
        // SpiderSymbol.ttf publishes no Unicode encoding record: only a Microsoft
        // Symbol record (3, 0) in format 4, which maps U+F021 to glyph 3.
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format4Subtable(delta = 3 - 0xF021, platformId = 3, encodingId = 0, startCode = 0xF021, endCode = 0xF021),
            ),
            codePoint = 0xF021,
            numGlyphs = 4,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(3, success.value.glyphId.value)
        assertTrue(success.diagnostics.isEmpty())
    }

    @Test
    fun microsoftSymbolSubtableMapsLatinOneCodesThroughThePrivateUseRange() {
        // Convention of symbol fonts: a character of U+0000–U+00FF is also looked up at
        // U+F0xx — the native rasteriser renders glyph 3 for "!" as it does for U+F021.
        val table = cmapTable(
            format4Subtable(delta = 3 - 0xF021, platformId = 3, encodingId = 0, startCode = 0xF021, endCode = 0xF021),
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(
            CmapReader.resolveGlyphId(table, codePoint = 0x21, numGlyphs = 4),
        )

        assertEquals(3, success.value.glyphId.value)
        assertTrue(success.diagnostics.isEmpty())
    }

    @Test
    fun microsoftSymbolFallbackStopsAtThePrivateUseRange() {
        // U+0121 lies outside U+0000–U+00FF: no fallback, missing glyph.
        val table = cmapTable(
            format4Subtable(delta = 3 - 0xF121, platformId = 3, encodingId = 0, startCode = 0xF121, endCode = 0xF121),
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(
            CmapReader.resolveGlyphId(table, codePoint = 0x121, numGlyphs = 4),
        )

        assertEquals(0, success.value.glyphId.value)
        assertEquals("font.cmap.glyph-not-found", success.diagnostics.single().code)
    }

    @Test
    fun prefersUnicodeSubtableOverMicrosoftSymbolSubtable() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(
                format4Subtable(delta = 3 - 0xF041, platformId = 3, encodingId = 0, startCode = 0xF041, endCode = 0xF041),
                format4Subtable(delta = 2 - 0x41),
            ),
            codePoint = 0x41,
            numGlyphs = 4,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(2, success.value.glyphId.value)
    }

    @Test
    fun unicodeSubtableNeverUsesTheSymbolFallback() {
        // The U+F0xx fallback exists only for the Microsoft Symbol record.
        val table = cmapTable(format4Subtable(delta = 3 - 0xF041, startCode = 0xF041, endCode = 0xF041))

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(
            CmapReader.resolveGlyphId(table, codePoint = 0x41, numGlyphs = 4),
        )

        assertEquals(0, success.value.glyphId.value)
    }

    @Test
    fun resolvesFormat4GlyphUsingDeltaSegment() {
        val result = CmapReader.resolveGlyphId(cmapTable = cmapTable(format4Subtable(delta = -29)), codePoint = 0x41)

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(36, success.value.glyphId.value)
        assertTrue(success.diagnostics.isEmpty())
    }

    @Test
    fun resolvesFormat4GlyphUsingRangeOffsetSegment() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format4SubtableWithRangeOffset(startCode = 0x00C4, endCode = 0x00C4, glyphId = 134)),
            codePoint = 0x00C4,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(134, success.value.glyphId.value)
    }

    @Test
    fun resolvesFormat12GlyphUsingUnicodeGroup() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format12Subtable(startCharCode = 0x1F600, endCharCode = 0x1F602, startGlyphId = 900)),
            codePoint = 0x1F601,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(901, success.value.glyphId.value)
    }

    @Test
    fun rejectsMalformedFormat4SegmentOrdering() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format4SubtableWithUnsortedSegments()),
            codePoint = 0x41,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
        assertEquals(FontDiagnosticLocation.Table("cmap"), failure.error.location)
    }

    @Test
    fun rejectsCodePointsOutsideUnicodeScalarRange() {
        val result = CmapReader.resolveGlyphId(cmapTable = cmapTable(format12Subtable(0x41, 0x41, 36)), codePoint = 0x110000)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
    }

    @Test
    fun hostileSubtableOffsetReturnsTypedFailureWithoutIndexException() {
        val cmap = ByteArray(12).also { bytes ->
            bytes.writeUInt16(0, 0)
            bytes.writeUInt16(2, 1)
            bytes.writeUInt16(4, 3)
            bytes.writeUInt16(6, 10)
            bytes.writeUInt32(8, Int.MAX_VALUE)
        }

        val result = CmapReader.resolveGlyphId(cmap, 0x41)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
        assertEquals(Int.MAX_VALUE.toLong(), failure.diagnostics.single().data.offset)
    }

    @Test
    fun validatesTrailingFormat4SegmentsBeforePublishingQueriedMapping() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format4SubtableWithMalformedTrailingSegment()),
            codePoint = 0x41,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
    }

    @Test
    fun format4DeltaUsesUnsignedSixteenBitModuloArithmetic() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format4Subtable(delta = -66)),
            codePoint = 0x41,
        )

        val success = assertIs<FontOperationResult.Success<GlyphLookupResult>>(result)
        assertEquals(0xFFFF, success.value.glyphId.value)
    }

    @Test
    fun rejectsGlyphIdAtOrBeyondMaxpGlyphCount() {
        val result = CmapReader.resolveGlyphId(
            cmapTable = cmapTable(format12Subtable(0x41, 0x41, 5)),
            codePoint = 0x41,
            numGlyphs = 5,
        )

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
        assertEquals(5L, failure.diagnostics.single().data.observedValue)
        assertEquals(5L, failure.diagnostics.single().data.limit)
    }

    @Test
    fun preparedUnicodeLookupReturnsStableResultsAcrossRepeatedQueries() {
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(
                cmapTable = cmapTable(format4Subtable(delta = -29)),
                numGlyphs = 256,
            ),
        ).value

        repeat(3) {
            assertEquals(36, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x41)).value.glyphId.value)
            val missing = assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x42))
            assertEquals(0, missing.value.glyphId.value)
            assertEquals("font.cmap.glyph-not-found", missing.diagnostics.single().code)
        }
    }

    @Test
    fun resolvesAnExplicitUnicodeVariationSequenceWithoutAcceptingTheBaseMappingAlone() {
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(
                cmapTable(
                    format4SubtableWithRangeOffset(startCode = 0x2764, endCode = 0x2764, glyphId = 5),
                    format14Subtable(variationSelector = 0xFE0F, baseCodePoint = 0x2764, glyphId = 6),
                ),
                numGlyphs = 7,
            ),
        ).value

        assertEquals(5, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x2764)).value.glyphId.value)
        assertEquals(6, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x2764, 0xFE0F)).value.glyphId.value)
        assertEquals(5, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x2764, 0xFE0E)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x2764, 0xFE01)).value.glyphId.value)
    }

    @Test
    fun rejectsFormat14VariationSelectorsOutsideTheRequiredStrictOrder() {
        val result = CmapReader.readUnicodeCmap(
            cmapTable(
                format4SubtableWithRangeOffset(startCode = 0x2764, endCode = 0x2764, glyphId = 5),
                format14SubtableWithUnorderedSelectors(),
            ),
            numGlyphs = 7,
        )

        assertIs<FontOperationResult.Failure>(result)
    }

    @Test
    fun rejectsFormat14DefaultAndNonDefaultMappingsForTheSameUnicodeValue() {
        val result = CmapReader.readUnicodeCmap(
            cmapTable(
                format4SubtableWithRangeOffset(startCode = 0x2764, endCode = 0x2764, glyphId = 5),
                format14SubtableWithOverlappingDefaultAndNonDefaultMappings(),
            ),
            numGlyphs = 7,
        )

        assertIs<FontOperationResult.Failure>(result)
    }

    @Test
    fun toleratesOutOfBoundsIdRangeOffsetOnFormat4TerminalSentinelSegment() {
        // Diwan Thuluth.ttf publishes a format 4 terminal segment 0xFFFF..0xFFFF whose non-zero
        // idRangeOffset points two bytes past the end of the subtable.
        val subtable = format4SubtableWithSentinelRangeOffset(
            startCode = 0x41,
            endCode = 0x41,
            delta = 3 - 0x41,
            sentinelRangeOffset = 2, // points right at subtable.size (2 bytes past last u16)
        )
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(subtable), numGlyphs = 10),
        ).value

        assertEquals(3, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x41)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0xFFFF)).value.glyphId.value)
    }

    @Test
    fun stillRejectsOutOfBoundsIdRangeOffsetOnNonTerminalFormat4Segment() {
        val segCount = 2
        val length = 16 + segCount * 8
        val bytes = ByteArray(length)
        bytes.writeUInt16(0, 4)
        bytes.writeUInt16(2, length)
        bytes.writeUInt16(6, segCount * 2)
        bytes.writeUInt16(14, 0x0042)
        bytes.writeUInt16(16, 0xFFFF)
        bytes.writeUInt16(20, 0x0041)
        bytes.writeUInt16(22, 0xFFFF)
        bytes.writeInt16(24, 0)
        bytes.writeInt16(26, 1)
        bytes.writeUInt16(28, 4) // points at subtable.size -> out of bounds for non-terminal segment
        bytes.writeUInt16(30, 0)

        val result = CmapReader.readUnicodeCmap(
            cmapTable(CmapSubtable(platformId = 3, encodingId = 1, bytes = bytes)),
            numGlyphs = 10,
        )
        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.InvalidFontData>(failure.error)
        assertEquals(FontDiagnosticLocation.Table("cmap"), failure.error.location)
    }

    @Test
    fun decodesFormat6TrimmedTableSubtable() {
        val unicodeSub = format6Subtable(platformId = 3, encodingId = 1, firstCode = 0x41, glyphIds = intArrayOf(4, 5, 6))
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(unicodeSub), numGlyphs = 10),
        ).value
        assertEquals(4, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x41)).value.glyphId.value)
        assertEquals(6, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x43)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x44)).value.glyphId.value)

        // Mac Roman (1, 0) format 6 fallback maps Unicode scalars through Mac Roman encoding.
        val macSub = format6Subtable(platformId = 1, encodingId = 0, firstCode = 0x8E, glyphIds = intArrayOf(7))
        val macLookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(macSub), numGlyphs = 10),
        ).value
        assertEquals(7, assertIs<FontOperationResult.Success<GlyphLookupResult>>(macLookup.resolveGlyphId(0x00E9)).value.glyphId.value)

        // Glyph ID out of range fails.
        assertIs<FontOperationResult.Failure>(
            CmapReader.readUnicodeCmap(cmapTable(unicodeSub), numGlyphs = 6),
        )
    }

    @Test
    fun decodesFormat0MacintoshRomanSubtableAsLastResort() {
        // Mirrors ProbeSymbolFormat0.ttf: (1, 0, format 0), length 262, 0x21 ('!') -> 3, 0x8E ('é') -> 5.
        val bytes = ByteArray(262)
        bytes.writeUInt16(0, 0)
        bytes.writeUInt16(2, 262)
        bytes.writeUInt16(4, 0)
        bytes[6 + 0x21] = 3
        bytes[6 + 0x8E] = 5
        val sub = CmapSubtable(platformId = 1, encodingId = 0, bytes = bytes)

        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(sub), numGlyphs = 10),
        ).value
        assertEquals(3, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x21)).value.glyphId.value)
        assertEquals(5, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x00E9)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x41)).value.glyphId.value)

        // Out-of-range glyph ID fails.
        assertIs<FontOperationResult.Failure>(CmapReader.readUnicodeCmap(cmapTable(sub), numGlyphs = 5))

        // Invalid length != 262 fails.
        val shortBytes = ByteArray(200).also {
            it.writeUInt16(0, 0)
            it.writeUInt16(2, 200)
        }
        assertIs<FontOperationResult.Failure>(
            CmapReader.readUnicodeCmap(cmapTable(CmapSubtable(1, 0, shortBytes)), numGlyphs = 10),
        )
    }

    @Test
    fun decodesFormat13ManyToOneSubtable() {
        val sub = format13Subtable(startCharCode = 0x0041, endCharCode = 0x005A, glyphId = 7, platformId = 0, encodingId = 4)
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(sub), numGlyphs = 10),
        ).value
        assertEquals(7, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x0041)).value.glyphId.value)
        assertEquals(7, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x005A)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x005B)).value.glyphId.value)

        // Out-of-range glyph ID fails.
        assertIs<FontOperationResult.Failure>(CmapReader.readUnicodeCmap(cmapTable(sub), numGlyphs = 7))
        // End code point beyond U+10FFFF fails.
        val badRange = format13Subtable(startCharCode = 0x10FFFE, endCharCode = 0x110000, glyphId = 1, platformId = 0, encodingId = 4)
        assertIs<FontOperationResult.Failure>(CmapReader.readUnicodeCmap(cmapTable(badRange), numGlyphs = 10))
    }

    @Test
    fun ignoresMalformedMacRomanFallbackSubtableWhenValidUnicodeSubtableExists() {
        // Real-world Unicode fonts can carry padded (264-byte) or malformed legacy (1, 0) records
        // alongside a valid Unicode subtable; those unused fallbacks must not break cmap decoding.
        val paddedMacFormat0 = ByteArray(264).also {
            it.writeUInt16(0, 0)
            it.writeUInt16(2, 264)
        }
        val validUnicode = format4Subtable(delta = 3 - 0x41, platformId = 3, encodingId = 1, startCode = 0x41, endCode = 0x41)
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(
                cmapTable(
                    CmapSubtable(platformId = 1, encodingId = 0, bytes = paddedMacFormat0),
                    validUnicode,
                ),
                numGlyphs = 10,
            ),
        ).value
        assertEquals(3, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x41)).value.glyphId.value)
    }

    @Test
    fun rejectsFormat6ExceedingBmpRangeOrTruncated() {
        val overflowBmp = format6Subtable(platformId = 3, encodingId = 1, firstCode = 0xFF00, glyphIds = IntArray(512) { 1 })
        assertIs<FontOperationResult.Failure>(CmapReader.readUnicodeCmap(cmapTable(overflowBmp), numGlyphs = 10))

        val truncated = ByteArray(12).also {
            it.writeUInt16(0, 6)
            it.writeUInt16(2, 12)
            it.writeUInt16(6, 0x41)
            it.writeUInt16(8, 3) // declares 3 u16 entries (6 bytes) but only 2 bytes follow
        }
        assertIs<FontOperationResult.Failure>(
            CmapReader.readUnicodeCmap(cmapTable(CmapSubtable(3, 1, truncated)), numGlyphs = 10),
        )
    }

    @Test
    fun prioritizesUnicodeFormatsOverSymbolAndMacRomanFallbacksAndResolvesBatches() {
        val mac0 = ByteArray(262).also {
            it.writeUInt16(0, 0)
            it.writeUInt16(2, 262)
            it[6 + 0x41] = 1
        }
        val f6 = format6Subtable(platformId = 3, encodingId = 1, firstCode = 0x41, glyphIds = intArrayOf(2))
        val f4 = format4Subtable(delta = 3 - 0x41, platformId = 3, encodingId = 1, startCode = 0x41, endCode = 0x41)
        val f13 = format13Subtable(startCharCode = 0x41, endCharCode = 0x41, glyphId = 4, platformId = 0, encodingId = 4)
        val f12 = format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 5, platformId = 3, encodingId = 10)

        fun resolveA(vararg subs: CmapSubtable): Int =
            assertIs<FontOperationResult.Success<GlyphLookupResult>>(
                CmapReader.resolveGlyphId(cmapTable(*subs), 0x41, numGlyphs = 10),
            ).value.glyphId.value

        assertEquals(5, resolveA(CmapSubtable(1, 0, mac0), f6, f4, f13, f12))
        assertEquals(4, resolveA(CmapSubtable(1, 0, mac0), f6, f4, f13))
        assertEquals(3, resolveA(CmapSubtable(1, 0, mac0), f6, f4))
        assertEquals(2, resolveA(CmapSubtable(1, 0, mac0), f6))

        // Batch resolveGlyphIds preserves MS Symbol fallback and Mac Roman mapping.
        val symbolLookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(
                cmapTable(format4Subtable(delta = 3 - 0xF021, platformId = 3, encodingId = 0, startCode = 0xF021, endCode = 0xF021)),
                numGlyphs = 10,
            ),
        ).value
        val symbolBatch = assertIs<FontOperationResult.Success<IntArray>>(
            symbolLookup.resolveGlyphIds(intArrayOf(0x21, 0xF021, 0x41)),
        ).value
        assertEquals(listOf(3, 3, 0), symbolBatch.toList())

        val macLookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(
            CmapReader.readUnicodeCmap(cmapTable(CmapSubtable(1, 0, mac0.copyOf().also { it[6 + 0x8E] = 6 })), numGlyphs = 10),
        ).value
        val macBatch = assertIs<FontOperationResult.Success<IntArray>>(
            macLookup.resolveGlyphIds(intArrayOf(0x41, 0x00E9, 0x1F600)),
        ).value
        assertEquals(listOf(1, 6, 0), macBatch.toList())
    }

    // Characterization tests for the metadata-first subtable-selection refactor. They pin the
    // existing selection/validation behavior and must pass both before and after the refactor.

    @Test
    fun malformedLosingCandidateStillFailsSelection() {
        // A valid high-priority (3,10) format-12 record and a lower-priority (3,1) format-4 record.
        // The format-4 record loses on priority, but a malformed one must still fail the whole
        // selection: candidate validation is not skipped for records that would lose.
        val validWinner = format12Subtable(startCharCode = 0x41, endCharCode = 0x41, startGlyphId = 5, platformId = 3, encodingId = 10)
        val validLoser = format4Subtable(delta = 100, platformId = 3, encodingId = 1)
        val malformedLoser = CmapSubtable(
            platformId = 3,
            encodingId = 1,
            bytes = ByteArray(8).also {
                it.writeUInt16(0, 4) // format 4
                it.writeUInt16(2, 8) // declared length 8 < the format-4 minimum of 16
            },
        )

        // Control: with a well-formed lower-priority record the high-priority winner is selected.
        val withValidLoser = CmapReader.resolveGlyphId(cmapTable(validWinner, validLoser), 0x41)
        assertEquals(5, assertIs<FontOperationResult.Success<GlyphLookupResult>>(withValidLoser).value.glyphId.value)

        // The malformed lower-priority candidate still fails the entire selection.
        val withMalformedLoser = CmapReader.resolveGlyphId(cmapTable(validWinner, malformedLoser), 0x41)
        val failure = assertIs<FontOperationResult.Failure>(withMalformedLoser)
        assertIs<FontError.InvalidFontData>(failure.error)
        assertEquals(FontDiagnosticLocation.Table("cmap"), failure.error.location)
    }

    @Test
    fun duplicateRecordsSharingAnOffsetPreservePriorityAndFirstWins() {
        // One format-4 subtable mapping U+F041 -> glyph 3, referenced by two directory records that
        // share its offset: a Microsoft Symbol record (3,0; priority 8, symbol fallback) and a Unicode
        // record (3,1; priority 4). Priority must select the Unicode record.
        val subtable = format4Subtable(delta = 3 - 0xF041, startCode = 0xF041, endCode = 0xF041).bytes
        val headerSize = 4 + 2 * 8
        val subtableOffset = headerSize
        val shared = buildCmap(headerSize + subtable.size, numTables = 2) {
            writeUInt16(4, 3); writeUInt16(6, 0); writeUInt32(8, subtableOffset)
            writeUInt16(12, 3); writeUInt16(14, 1); writeUInt32(16, subtableOffset)
            subtable.copyInto(this, subtableOffset)
        }

        // The Unicode record (priority 4) beats the Symbol record (priority 8): U+F041 resolves to
        // glyph 3, but the Latin-1 fallback that only the Symbol record would apply is absent.
        assertEquals(3, assertIs<FontOperationResult.Success<GlyphLookupResult>>(CmapReader.resolveGlyphId(shared, 0xF041)).value.glyphId.value)
        assertEquals(0, assertIs<FontOperationResult.Success<GlyphLookupResult>>(CmapReader.resolveGlyphId(shared, 0x41)).value.glyphId.value)

        // Exact duplicates (same priority, same offset) keep first-wins: a duplicated record leaves
        // the resolution unchanged.
        val single = cmapTable(format4Subtable(delta = 3 - 0xF041, platformId = 3, encodingId = 1, startCode = 0xF041, endCode = 0xF041))
        val singleGlyph = assertIs<FontOperationResult.Success<GlyphLookupResult>>(CmapReader.resolveGlyphId(single, 0xF041)).value.glyphId.value
        val dupHeader = 4 + 2 * 8
        val dupOffset = dupHeader
        val duplicated = buildCmap(dupHeader + subtable.size, numTables = 2) {
            writeUInt16(4, 3); writeUInt16(6, 1); writeUInt32(8, dupOffset)
            writeUInt16(12, 3); writeUInt16(14, 1); writeUInt32(16, dupOffset)
            subtable.copyInto(this, dupOffset)
        }
        assertEquals(singleGlyph, assertIs<FontOperationResult.Success<GlyphLookupResult>>(CmapReader.resolveGlyphId(duplicated, 0xF041)).value.glyphId.value)
    }

    @Test
    fun format14VariationRecordsPreserveLowestOffsetAndDuplicateOffsetBehavior() {
        // Two format-14 (0,5) records at distinct offsets: the lowest offset must win.
        val lowestWins = cmapTable(
            format4SubtableWithRangeOffset(startCode = 0x2764, endCode = 0x2764, glyphId = 5),
            format14Subtable(variationSelector = 0xFE0F, baseCodePoint = 0x2764, glyphId = 6),
            format14Subtable(variationSelector = 0xFE0F, baseCodePoint = 0x2764, glyphId = 9),
        )
        val lookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(CmapReader.readUnicodeCmap(lowestWins, numGlyphs = 10)).value
        assertEquals(6, assertIs<FontOperationResult.Success<GlyphLookupResult>>(lookup.resolveGlyphId(0x2764, 0xFE0F)).value.glyphId.value)

        // Two format-14 records sharing one offset keep first-wins and resolve deterministically.
        val base = format4SubtableWithRangeOffset(startCode = 0x2764, endCode = 0x2764, glyphId = 5).bytes
        val fmt14 = format14Subtable(variationSelector = 0xFE0F, baseCodePoint = 0x2764, glyphId = 6).bytes
        val headerSize = 4 + 3 * 8
        val baseOffset = headerSize
        val fmt14Offset = baseOffset + base.size
        val duplicated = buildCmap(fmt14Offset + fmt14.size, numTables = 3) {
            writeUInt16(4, 3); writeUInt16(6, 1); writeUInt32(8, baseOffset)
            writeUInt16(12, 0); writeUInt16(14, 5); writeUInt32(16, fmt14Offset)
            writeUInt16(20, 0); writeUInt16(22, 5); writeUInt32(24, fmt14Offset)
            base.copyInto(this, baseOffset)
            fmt14.copyInto(this, fmt14Offset)
        }
        val dupLookup = assertIs<FontOperationResult.Success<UnicodeCmapLookup>>(CmapReader.readUnicodeCmap(duplicated, numGlyphs = 10)).value
        assertEquals(6, assertIs<FontOperationResult.Success<GlyphLookupResult>>(dupLookup.resolveGlyphId(0x2764, 0xFE0F)).value.glyphId.value)
    }
}

/** Builds a cmap with an explicit directory so several encoding records can share one subtable offset. */
private fun buildCmap(totalSize: Int, numTables: Int, fill: ByteArray.() -> Unit): ByteArray {
    val bytes = ByteArray(totalSize)
    bytes.writeUInt16(0, 0)
    bytes.writeUInt16(2, numTables)
    bytes.fill()
    return bytes
}

private fun format4SubtableWithSentinelRangeOffset(
    startCode: Int,
    endCode: Int,
    delta: Int,
    sentinelRangeOffset: Int,
): CmapSubtable {
    val segCount = 2
    val length = 16 + segCount * 8
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 4)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, segCount * 2)
    bytes.writeUInt16(14, endCode)
    bytes.writeUInt16(16, 0xFFFF)
    bytes.writeUInt16(18, 0)
    bytes.writeUInt16(20, startCode)
    bytes.writeUInt16(22, 0xFFFF)
    bytes.writeInt16(24, delta)
    bytes.writeInt16(26, 1)
    bytes.writeUInt16(28, 0)
    bytes.writeUInt16(30, sentinelRangeOffset)
    return CmapSubtable(platformId = 0, encodingId = 3, bytes = bytes)
}

private fun format6Subtable(
    platformId: Int,
    encodingId: Int,
    firstCode: Int,
    glyphIds: IntArray,
): CmapSubtable {
    val length = 10 + glyphIds.size * 2
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 6)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, firstCode)
    bytes.writeUInt16(8, glyphIds.size)
    for (i in glyphIds.indices) {
        bytes.writeUInt16(10 + i * 2, glyphIds[i])
    }
    return CmapSubtable(platformId = platformId, encodingId = encodingId, bytes = bytes)
}

private fun format13Subtable(
    startCharCode: Int,
    endCharCode: Int,
    glyphId: Int,
    platformId: Int = 0,
    encodingId: Int = 4,
): CmapSubtable {
    val length = 28
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 13)
    bytes.writeUInt16(2, 0)
    bytes.writeUInt32(4, length)
    bytes.writeUInt32(8, 0)
    bytes.writeUInt32(12, 1)
    bytes.writeUInt32(16, startCharCode)
    bytes.writeUInt32(20, endCharCode)
    bytes.writeUInt32(24, glyphId)
    return CmapSubtable(platformId = platformId, encodingId = encodingId, bytes = bytes)
}

private fun cmapTable(vararg subtables: CmapSubtable): ByteArray {
    val headerSize = 4 + subtables.size * 8
    val totalSize = headerSize + subtables.sumOf { it.bytes.size }
    val bytes = ByteArray(totalSize)
    bytes.writeUInt16(0, 0)
    bytes.writeUInt16(2, subtables.size)
    var directoryOffset = 4
    var subtableOffset = headerSize
    for (subtable in subtables) {
        bytes.writeUInt16(directoryOffset, subtable.platformId)
        bytes.writeUInt16(directoryOffset + 2, subtable.encodingId)
        bytes.writeUInt32(directoryOffset + 4, subtableOffset)
        subtable.bytes.copyInto(bytes, destinationOffset = subtableOffset)
        directoryOffset += 8
        subtableOffset += subtable.bytes.size
    }
    return bytes
}

private fun format4Subtable(
    delta: Int,
    platformId: Int = 3,
    encodingId: Int = 1,
    startCode: Int = 0x41,
    endCode: Int = 0x41,
): CmapSubtable {
    val segCount = 2
    val length = 16 + segCount * 8
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 4)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, segCount * 2)
    bytes.writeUInt16(8, 0)
    bytes.writeUInt16(10, 0)
    bytes.writeUInt16(12, 0)
    bytes.writeUInt16(14, endCode)
    bytes.writeUInt16(16, 0xFFFF)
    bytes.writeUInt16(18, 0)
    bytes.writeUInt16(20, startCode)
    bytes.writeUInt16(22, 0xFFFF)
    bytes.writeInt16(24, delta)
    bytes.writeInt16(26, 1)
    bytes.writeUInt16(28, 0)
    bytes.writeUInt16(30, 0)
    return CmapSubtable(platformId = platformId, encodingId = encodingId, bytes = bytes)
}

private fun format4SubtableWithRangeOffset(startCode: Int, endCode: Int, glyphId: Int): CmapSubtable {
    val segCount = 2
    val length = 16 + segCount * 8 + 2
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 4)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, segCount * 2)
    bytes.writeUInt16(8, 0)
    bytes.writeUInt16(10, 0)
    bytes.writeUInt16(12, 0)
    bytes.writeUInt16(14, endCode)
    bytes.writeUInt16(16, 0xFFFF)
    bytes.writeUInt16(18, 0)
    bytes.writeUInt16(20, startCode)
    bytes.writeUInt16(22, 0xFFFF)
    bytes.writeInt16(24, 0)
    bytes.writeInt16(26, 1)
    bytes.writeUInt16(28, 4)
    bytes.writeUInt16(30, 0)
    bytes.writeUInt16(32, glyphId)
    return CmapSubtable(platformId = 3, encodingId = 1, bytes = bytes)
}

private fun format4SubtableWithUnsortedSegments(): CmapSubtable {
    val segCount = 3
    val length = 16 + segCount * 8
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 4)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, segCount * 2)
    bytes.writeUInt16(8, 0)
    bytes.writeUInt16(10, 0)
    bytes.writeUInt16(12, 0)
    bytes.writeUInt16(14, 0x0060)
    bytes.writeUInt16(16, 0x0041)
    bytes.writeUInt16(18, 0xFFFF)
    bytes.writeUInt16(20, 0)
    bytes.writeUInt16(22, 0x0050)
    bytes.writeUInt16(24, 0x0041)
    bytes.writeUInt16(26, 0xFFFF)
    bytes.writeInt16(28, 0)
    bytes.writeInt16(30, 0)
    bytes.writeInt16(32, 1)
    bytes.writeUInt16(34, 0)
    bytes.writeUInt16(36, 0)
    bytes.writeUInt16(38, 0)
    return CmapSubtable(platformId = 3, encodingId = 1, bytes = bytes)
}

private fun format4SubtableWithMalformedTrailingSegment(): CmapSubtable {
    val segCount = 3
    val length = 16 + segCount * 8
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 4)
    bytes.writeUInt16(2, length)
    bytes.writeUInt16(4, 0)
    bytes.writeUInt16(6, segCount * 2)
    bytes.writeUInt16(8, 0)
    bytes.writeUInt16(10, 0)
    bytes.writeUInt16(12, 0)
    bytes.writeUInt16(14, 0x0041)
    bytes.writeUInt16(16, 0x0030)
    bytes.writeUInt16(18, 0xFFFF)
    bytes.writeUInt16(20, 0)
    bytes.writeUInt16(22, 0x0041)
    bytes.writeUInt16(24, 0x0030)
    bytes.writeUInt16(26, 0xFFFF)
    bytes.writeInt16(28, -29)
    bytes.writeInt16(30, 0)
    bytes.writeInt16(32, 1)
    bytes.writeUInt16(34, 0)
    bytes.writeUInt16(36, 0)
    bytes.writeUInt16(38, 0)
    return CmapSubtable(platformId = 3, encodingId = 1, bytes = bytes)
}

private fun format12Subtable(
    startCharCode: Int,
    endCharCode: Int,
    startGlyphId: Int,
    platformId: Int = 3,
    encodingId: Int = 10,
): CmapSubtable {
    val length = 28
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 12)
    bytes.writeUInt16(2, 0)
    bytes.writeUInt32(4, length)
    bytes.writeUInt32(8, 0)
    bytes.writeUInt32(12, 1)
    bytes.writeUInt32(16, startCharCode)
    bytes.writeUInt32(20, endCharCode)
    bytes.writeUInt32(24, startGlyphId)
    return CmapSubtable(platformId = platformId, encodingId = encodingId, bytes = bytes)
}

private fun format14Subtable(
    variationSelector: Int,
    baseCodePoint: Int,
    glyphId: Int,
): CmapSubtable {
    val recordOffset = 10
    val selectorRecordsSize = 22
    val defaultOffset = recordOffset + selectorRecordsSize
    val mappingOffset = defaultOffset + 4 + 4
    val length = mappingOffset + 4 + 5
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 14)
    bytes.writeUInt32(2, length)
    bytes.writeUInt32(6, 2)
    bytes.writeUInt24(recordOffset, 0xFE0E)
    bytes.writeUInt32(recordOffset + 3, defaultOffset)
    bytes.writeUInt32(recordOffset + 7, 0)
    bytes.writeUInt24(recordOffset + 11, variationSelector)
    bytes.writeUInt32(recordOffset + 14, 0)
    bytes.writeUInt32(recordOffset + 18, mappingOffset)
    bytes.writeUInt32(defaultOffset, 1)
    bytes.writeUInt24(defaultOffset + 4, baseCodePoint)
    bytes[defaultOffset + 7] = 0
    bytes.writeUInt32(mappingOffset, 1)
    bytes.writeUInt24(mappingOffset + 4, baseCodePoint)
    bytes.writeUInt16(mappingOffset + 7, glyphId)
    return CmapSubtable(platformId = 0, encodingId = 5, bytes = bytes)
}

private fun format14SubtableWithUnorderedSelectors(): CmapSubtable =
    format14Subtable(variationSelector = 0xFE0F, baseCodePoint = 0x2764, glyphId = 6).also { subtable ->
        subtable.bytes.writeUInt24(10, 0xFE0F)
        subtable.bytes.writeUInt24(21, 0xFE0E)
    }

private fun format14SubtableWithOverlappingDefaultAndNonDefaultMappings(): CmapSubtable {
    val recordOffset = 10
    val defaultOffset = recordOffset + 11
    val nonDefaultOffset = defaultOffset + 4 + 4
    val length = nonDefaultOffset + 4 + 5
    val bytes = ByteArray(length)
    bytes.writeUInt16(0, 14)
    bytes.writeUInt32(2, length)
    bytes.writeUInt32(6, 1)
    bytes.writeUInt24(recordOffset, 0xFE0F)
    bytes.writeUInt32(recordOffset + 3, defaultOffset)
    bytes.writeUInt32(recordOffset + 7, nonDefaultOffset)
    bytes.writeUInt32(defaultOffset, 1)
    bytes.writeUInt24(defaultOffset + 4, 0x2764)
    bytes[defaultOffset + 7] = 0
    bytes.writeUInt32(nonDefaultOffset, 1)
    bytes.writeUInt24(nonDefaultOffset + 4, 0x2764)
    bytes.writeUInt16(nonDefaultOffset + 7, 6)
    return CmapSubtable(platformId = 0, encodingId = 5, bytes = bytes)
}

private data class CmapSubtable(
    val platformId: Int,
    val encodingId: Int,
    val bytes: ByteArray,
)

private fun ByteArray.writeUInt16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

private fun ByteArray.writeInt16(offset: Int, value: Int) {
    writeUInt16(offset, value and 0xFFFF)
}

private fun ByteArray.writeUInt32(offset: Int, value: Int) {
    this[offset] = (value ushr 24).toByte()
    this[offset + 1] = (value ushr 16).toByte()
    this[offset + 2] = (value ushr 8).toByte()
    this[offset + 3] = value.toByte()
}

private fun ByteArray.writeUInt24(offset: Int, value: Int) {
    this[offset] = (value ushr 16).toByte()
    this[offset + 1] = (value ushr 8).toByte()
    this[offset + 2] = value.toByte()
}

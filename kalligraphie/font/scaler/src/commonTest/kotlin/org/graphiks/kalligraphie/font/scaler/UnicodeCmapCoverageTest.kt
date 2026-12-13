@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.FontOperationResult.Failure
import org.graphiks.kalligraphie.api.FontOperationResult.Success
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UnicodeCmapCoverageTest {
    private val glyphCount = 100

    @Test
    fun format4DeltaSegmentsStartAfterTheCodePointMappedToGlyphZero() {
        val coverage = coverage(3, 1, format4(listOf(Segment(0x30, 0x39, -0x30), Segment(0xFFFF, 0xFFFF, 1))))
        assertTrue(!coverage.covers(0x30), "0x30 maps to glyph zero")
        assertTrue(coverage.covers(0x31) && coverage.covers(0x39), "0x31..0x39 map to glyphs 1..9")
        assertTrue(!coverage.covers(0x3A) && !coverage.covers(0x2F), "outside the segment")
    }

    @Test
    fun format4GlyphArraysSkipTheirZeroEntries() {
        val coverage = coverage(3, 1, format4(listOf(Segment(0x41, 0x45, 0, intArrayOf(1, 0, 3, 0, 5)), Segment(0xFFFF, 0xFFFF, 1))))
        assertEquals(listOf(true, false, true, false, true), (0x41..0x45).map { coverage.covers(it) })
    }

    @Test
    fun consecutiveAndConstantGroupsDropOnlyWhatMapsToGlyphZero() {
        val run = coverage(3, 10, format12(listOf(intArrayOf(0x1F300, 0x1F30F, 5), intArrayOf(0x20000, 0x20003, 0), intArrayOf(0x30000, 0x30000, 0))))
        assertTrue(run.covers(0x1F300) && run.covers(0x1F30F) && !run.covers(0x1F310))
        assertTrue(!run.covers(0x20000) && run.covers(0x20001) && run.covers(0x20003) && !run.covers(0x20004))
        assertTrue(!run.covers(0x30000))
        val constant = coverage(3, 10, format13(listOf(intArrayOf(0xE000, 0xE00F, 7), intArrayOf(0xF0000, 0xF0001, 0))))
        assertTrue(constant.covers(0xE000) && constant.covers(0xE00F) && !constant.covers(0xE010) && !constant.covers(0xF0000))
    }

    @Test
    fun symbolMappingsAlsoCoverTheirLatinOneFallback() {
        val symbol = coverage(3, 0, format4(listOf(Segment(0xF021, 0xF023, 0, intArrayOf(3, 4, 5)), Segment(0xFFFF, 0xFFFF, 1))))
        assertTrue(symbol.covers(0x21) && symbol.covers(0x23) && symbol.covers(0xF022), "U+F0xx entries also draw U+00xx")
        assertTrue(!symbol.covers(0x20) && !symbol.covers(0x24), "unmapped Latin-1 stays uncovered")
    }

    @Test
    fun legacySubtablesAreCoveredToo() {
        val macRomanTable = ByteArray(262).also { bytes ->
            bytes.u16(0, 0)
            bytes.u16(2, 262)
            bytes[6 + 0x41] = 1
            bytes[6 + 0x8E] = 6
        }
        val macRoman = coverage(1, 0, macRomanTable)
        assertTrue(macRoman.covers(0x41) && macRoman.covers(0xE9), "Macintosh Roman bytes map back to Unicode")
        assertTrue(!macRoman.covers(0x42) && !macRoman.covers(0x1F600))
        val trimmed = coverage(3, 1, format6(0x100, intArrayOf(0, 2, 3)))
        assertTrue(!trimmed.covers(0x100) && trimmed.covers(0x101) && trimmed.covers(0x102) && !trimmed.covers(0x103))
    }

    @Test
    fun rejectsInvalidScalarsAndMalformedTables() {
        val coverage = coverage(3, 1, format4(listOf(Segment(0x30, 0x39, -0x30), Segment(0xFFFF, 0xFFFF, 1))))
        for (invalid in intArrayOf(-1, 0xD800, 0xDFFF, 0x110000)) assertTrue(!coverage.covers(invalid), "$invalid")
        assertIs<Failure>(UnicodeCmapCoverage.read(byteArrayOf(0, 0, 0, 9), glyphCount))
    }

    @Test
    fun coverageAgreesWithGlyphResolutionForEveryCheckedScalar() {
        val segments = listOf(
            Segment(0x30, 0x39, -0x30),
            Segment(0x41, 0x45, 0, intArrayOf(1, 0, 3, 0, 5)),
            Segment(0xFFFF, 0xFFFF, 1),
        )
        val lookup = assertIs<Success<UnicodeCmapLookup>>(CmapReader.readUnicodeCmap(cmap(3, 1, format4(segments)), glyphCount)).value
        val coverage = coverage(3, 1, format4(segments))
        val samples = ArrayList<Int>()
        samples.addAll(0..0x80)
        samples.addAll(0x1F300..0x1F310)
        samples.addAll(listOf(0xFFFF, 0x10000, 0x10FFFF, 0xFFFD))
        for (codePoint in samples) {
            val resolved = assertIs<Success<GlyphLookupResult>>(lookup.resolveGlyphId(codePoint)).value.glyphId.value
            assertEquals(resolved != 0, coverage.covers(codePoint), "code point $codePoint")
        }
    }

    @Test
    fun aValidMappingThatDrawsNothingHasAnEmptyCoverage() {
        val sentinelOnly = coverage(3, 1, format4(listOf(Segment(0xFFFF, 0xFFFF, 1))))
        for (codePoint in 0..0x110000 step 4099) {
            assertFalse(sentinelOnly.covers(codePoint), "only the terminal sentinel is mapped, to glyph zero: $codePoint")
        }
        val emptyGroup = coverage(3, 10, format12(listOf(intArrayOf(0x41, 0x41, 0))))
        assertFalse(emptyGroup.covers(0x41))
    }

    @Test
    fun aDeltaSegmentMeetsGlyphZeroWhereverItFallsOnAFullGlyphRangeFace() {
        // 0x41 and 0x42 map to glyphs 65534 and 65535, which only a face with 65536 glyphs may publish.
        val table = cmap(3, 1, format4(listOf(Segment(0x41, 0x45, -0x43), Segment(0xFFFF, 0xFFFF, 1))))
        val full = assertIs<Success<UnicodeCmapCoverage>>(UnicodeCmapCoverage.read(table, 0x10000)).value
        val lookup = assertIs<Success<UnicodeCmapLookup>>(CmapReader.readUnicodeCmap(table, 0x10000)).value
        for (codePoint in 0x40..0x46) {
            val resolved = assertIs<Success<GlyphLookupResult>>(lookup.resolveGlyphId(codePoint)).value.glyphId.value
            assertEquals(resolved != 0, full.covers(codePoint), "code point $codePoint")
        }
        assertIs<Failure>(UnicodeCmapCoverage.read(table, 100), "the same mapping is invalid on a smaller face")
    }

    @Test
    fun aDeltaSegmentWhoseGlyphZeroFallsOutsideItIsCoveredEndToEnd() {
        // idDelta = -0x20 maps A..Z to glyphs 33..58; its glyph-zero code point (0x20) lies before the segment.
        assertAgreesWithResolution(cmap(3, 1, format4(listOf(Segment(0x41, 0x5A, -0x20), Segment(0xFFFF, 0xFFFF, 1)))), 100)
        // idDelta = +10 maps 0x20..0x25 to glyphs 42..47; its glyph-zero code point (0xFFF6) lies after the segment.
        assertAgreesWithResolution(cmap(3, 1, format4(listOf(Segment(0x20, 0x25, 10), Segment(0xFFFF, 0xFFFF, 1)))), 100)
    }

    private fun coverage(platformId: Int, encodingId: Int, subtable: ByteArray): UnicodeCmapCoverage =
        assertIs<Success<UnicodeCmapCoverage>>(UnicodeCmapCoverage.read(cmap(platformId, encodingId, subtable), glyphCount)).value
}

private class Segment(val start: Int, val end: Int, val idDelta: Int, val glyphIds: IntArray? = null)

/**
 * Compares coverage with glyph resolution over a coarse sweep of the Unicode range and densely over
 * its first 768 code points, and checks that the sweep really met covered code points.
 */
private fun assertAgreesWithResolution(table: ByteArray, glyphCount: Int) {
    val coverage = assertIs<Success<UnicodeCmapCoverage>>(UnicodeCmapCoverage.read(table, glyphCount)).value
    val lookup = assertIs<Success<UnicodeCmapLookup>>(CmapReader.readUnicodeCmap(table, glyphCount)).value
    val codePoints = (0..0x10FFFF step 997).toMutableSet()
    for (codePoint in 0..0x2FF) codePoints += codePoint
    var covered = 0
    for (codePoint in codePoints.sorted()) {
        if (codePoint in 0xD800..0xDFFF) {
            // Glyph resolution rejects surrogates by contract; coverage simply never holds for them.
            assertFalse(coverage.covers(codePoint), "a surrogate is never covered: $codePoint")
            continue
        }
        val resolved = assertIs<Success<GlyphLookupResult>>(lookup.resolveGlyphId(codePoint)).value.glyphId.value
        assertEquals(resolved != 0, coverage.covers(codePoint), "code point $codePoint")
        if (resolved != 0) covered++
    }
    assertTrue(covered > 0, "the sweep must meet covered code points to prove anything")
}

private fun format4(segments: List<Segment>): ByteArray {
    val count = segments.size
    val glyphWords = segments.sumOf { it.glyphIds?.size ?: 0 }
    val length = 16 + count * 8 + glyphWords * 2
    val bytes = ByteArray(length)
    bytes.u16(0, 4)
    bytes.u16(2, length)
    bytes.u16(6, count * 2)
    val startCodes = 14 + count * 2 + 2
    val idDeltas = startCodes + count * 2
    val idRangeOffsets = idDeltas + count * 2
    val glyphArray = idRangeOffsets + count * 2
    var glyphCursor = 0
    for ((index, segment) in segments.withIndex()) {
        bytes.u16(14 + index * 2, segment.end)
        bytes.u16(startCodes + index * 2, segment.start)
        bytes.u16(idDeltas + index * 2, segment.idDelta and 0xFFFF)
        val array = segment.glyphIds
        if (array == null) {
            bytes.u16(idRangeOffsets + index * 2, 0)
        } else {
            bytes.u16(idRangeOffsets + index * 2, glyphArray + glyphCursor * 2 - (idRangeOffsets + index * 2))
            for (glyph in array.indices) bytes.u16(glyphArray + (glyphCursor + glyph) * 2, array[glyph])
            glyphCursor += array.size
        }
    }
    return bytes
}

private fun format12(groups: List<IntArray>): ByteArray = segmented(12, groups)

private fun format13(groups: List<IntArray>): ByteArray = segmented(13, groups)

private fun segmented(format: Int, groups: List<IntArray>): ByteArray {
    val length = 16 + groups.size * 12
    return ByteArray(length).also { bytes ->
        bytes.u16(0, format)
        bytes.u32(4, length)
        bytes.u32(12, groups.size)
        for ((index, group) in groups.withIndex()) {
            bytes.u32(16 + index * 12, group[0])
            bytes.u32(16 + index * 12 + 4, group[1])
            bytes.u32(16 + index * 12 + 8, group[2])
        }
    }
}

private fun format6(firstCode: Int, glyphIds: IntArray): ByteArray {
    val length = 10 + glyphIds.size * 2
    return ByteArray(length).also { bytes ->
        bytes.u16(0, 6)
        bytes.u16(2, length)
        bytes.u16(6, firstCode)
        bytes.u16(8, glyphIds.size)
        for (index in glyphIds.indices) bytes.u16(10 + index * 2, glyphIds[index])
    }
}

private fun cmap(platformId: Int, encodingId: Int, subtable: ByteArray): ByteArray {
    val bytes = ByteArray(12 + subtable.size)
    bytes.u16(2, 1)
    bytes.u16(4, platformId)
    bytes.u16(6, encodingId)
    bytes.u32(8, 12)
    subtable.copyInto(bytes, 12)
    return bytes
}

private fun ByteArray.u16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

private fun ByteArray.u32(offset: Int, value: Int) {
    u16(offset, value ushr 16)
    u16(offset + 2, value)
}

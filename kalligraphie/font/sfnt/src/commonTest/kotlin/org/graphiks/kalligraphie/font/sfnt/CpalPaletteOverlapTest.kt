@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontOperationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Overlap rules between the CPAL palette-index array and the color-record array.
 *
 * The palette-index array occupies `[12, paletteIndicesEnd)`; the color records occupy
 * `[colorRecordsOffset, colorRecordsOffset + colorRecordCount * 4)`. They overlap exactly when
 * `colorRecordsOffset < paletteIndicesEnd`; exact adjacency (`colorRecordsOffset == paletteIndicesEnd`)
 * is valid.
 */
class CpalPaletteOverlapTest {
    @Test
    fun colorRecordsStartingInsidePaletteIndicesAndEndingBeyondAreRejected() {
        // paletteIndicesEnd = 14; color records [12, 20) start inside [12, 14) and end beyond it.
        val table = cpalTable(entryCount = 1, paletteCount = 1, colorRecordCount = 2, colorRecordsOffset = 12, size = 24)

        val result = CpalPaletteReader.read(table, ColrCpalV0Limits.default)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.cpal.invalid-table", failure.error.code)
    }

    @Test
    fun colorRecordsOverlapIsRejectedThroughColrCpalReader() {
        val table = cpalTable(entryCount = 1, paletteCount = 1, colorRecordCount = 2, colorRecordsOffset = 12, size = 24)

        val result = ColrCpalReader.read(colrV0Table(), table)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.cpal.invalid-table", failure.error.code)
    }

    @Test
    fun overlappingColorRecordsFailStructuralValidation() {
        val table = cpalTable(entryCount = 1, paletteCount = 1, colorRecordCount = 2, colorRecordsOffset = 12, size = 24)

        assertNull(CpalPaletteReader.validateStructure(table))
        assertTrue(!ColrCpalReader.hasStructurallyValidVersionZeroTables(colrV0Table(), table))
    }

    @Test
    fun exactAdjacencyBetweenPaletteIndicesAndColorRecordsIsValid() {
        // paletteIndicesEnd = 14; color records start exactly at 14 (adjacent, not overlapping).
        val table = cpalTable(entryCount = 1, paletteCount = 1, colorRecordCount = 1, colorRecordsOffset = 14, size = 20)

        val result = CpalPaletteReader.read(table, ColrCpalV0Limits.default)

        assertIs<FontOperationResult.Success<List<List<org.graphiks.kalligraphie.api.GlyphColor>>>>(result)
        assertNotNull(CpalPaletteReader.validateStructure(table))
    }

    @Test
    fun colorRecordsAtPaletteIndicesEndMinusOneAreRejected() {
        // paletteIndicesEnd = 14; color records start at 13, overlapping the last palette-index byte.
        val table = cpalTable(entryCount = 1, paletteCount = 1, colorRecordCount = 1, colorRecordsOffset = 13, size = 20)

        val result = CpalPaletteReader.read(table, ColrCpalV0Limits.default)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.cpal.invalid-table", failure.error.code)
    }

    @Test
    fun colorRecordsFullyInsidePaletteIndicesRemainRejected() {
        // Already caught before the overlap fix: paletteIndicesEnd = 18; color records [12, 16) sit
        // entirely inside the palette-index array [12, 18), so colorRecordsEnd (16) < paletteIndicesEnd.
        val table = cpalTable(entryCount = 1, paletteCount = 3, colorRecordCount = 1, colorRecordsOffset = 12, size = 24)

        val result = CpalPaletteReader.read(table, ColrCpalV0Limits.default)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.cpal.invalid-table", failure.error.code)
        assertNull(CpalPaletteReader.validateStructure(table))
    }
}

/** Builds a CPAL table whose palette indices and color records are all zero bytes. */
private fun cpalTable(
    entryCount: Int,
    paletteCount: Int,
    colorRecordCount: Int,
    colorRecordsOffset: Int,
    size: Int,
    version: Int = 0,
): ByteArray {
    val bytes = ByteArray(size)
    bytes.writeUInt16(0, version)
    bytes.writeUInt16(2, entryCount)
    bytes.writeUInt16(4, paletteCount)
    bytes.writeUInt16(6, colorRecordCount)
    bytes.writeUInt32(8, colorRecordsOffset)
    return bytes
}

/** Minimal valid COLR version 0 table: one base glyph (glyph 1) with one layer (glyph 2, palette entry 0). */
private fun colrV0Table(): ByteArray {
    val bytes = ByteArray(24)
    bytes.writeUInt16(0, 0)
    bytes.writeUInt16(2, 1)
    bytes.writeUInt32(4, 14)
    bytes.writeUInt32(8, 20)
    bytes.writeUInt16(12, 1)
    bytes.writeUInt16(14, 1)
    bytes.writeUInt16(16, 0)
    bytes.writeUInt16(18, 1)
    bytes.writeUInt16(20, 2)
    bytes.writeUInt16(22, 0)
    return bytes
}

private fun ByteArray.writeUInt16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

private fun ByteArray.writeUInt32(offset: Int, value: Int) {
    this[offset] = (value ushr 24).toByte()
    this[offset + 1] = (value ushr 16).toByte()
    this[offset + 2] = (value ushr 8).toByte()
    this[offset + 3] = value.toByte()
}

@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontDiagnosticData
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.KalligraphieInternalApi
import org.graphiks.kalligraphie.api.toDiagnostic

/**
 * Decoded horizontal format-0 kerning pairs from an OpenType or Apple AAT `kern` table.
 *
 * Pair keys are packed unsigned 32-bit `(leftGlyphId << 16) | rightGlyphId` stored in strictly
 * ascending order for allocation-free binary search.
 */
@KalligraphieInternalApi
public class KernTableData internal constructor(
    private val pairKeys: LongArray,
    private val values: IntArray,
) {
    /** Number of distinct horizontal kerning pairs retained. */
    public val pairCount: Int get() = pairKeys.size

    /** Horizontal kerning adjustment in design units for `(left, right)`, or `0` if unkerned. */
    public fun adjustment(left: Int, right: Int): Int {
        if (left !in 0..0xFFFF || right !in 0..0xFFFF || pairKeys.isEmpty()) return 0
        val target = (left.toLong() shl 16) or right.toLong()
        var low = 0
        var high = pairKeys.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val key = pairKeys[mid]
            when {
                target < key -> high = mid - 1
                target > key -> low = mid + 1
                else -> return values[mid]
            }
        }
        return 0
    }

    public companion object {
        /** Empty kerning table for faces without a `kern` table or without horizontal format-0 subtables. */
        public val empty: KernTableData = KernTableData(LongArray(0), IntArray(0))
    }
}

/**
 * Bounded decoder for OpenType `kern` (version 0) and Apple AAT `kern` (version 1.0) horizontal
 * format-0 kerning subtables.
 */
@KalligraphieInternalApi
public object KernReader {
    private val KERN_LOCATION = FontDiagnosticLocation.Table("kern")
    private const val MAX_SUBTABLES = 64
    private const val MAX_PAIRS = 262_144

    /** Decodes all horizontal non-cross-stream format-0 subtables from [table]. */
    public fun read(table: ByteArray): FontOperationResult<KernTableData> {
        if (table.size < 4) {
            return invalid("kern table header is truncated.")
        }
        val version16 = readUInt16(table, 0)?.toInt() ?: return invalid("kern table header is truncated.")
        val version32 = if (table.size >= 8) readUInt32(table, 0) else null
        return when {
            version16 == 0 -> readOpenTypeV0(table)
            version32 == 0x00010000u -> readAppleV1(table)
            else -> invalid("Unsupported kern table version.")
        }
    }

    private fun readOpenTypeV0(table: ByteArray): FontOperationResult<KernTableData> {
        val nTables = readUInt16(table, 2)?.toInt() ?: return invalid("kern v0 subtable count is truncated.")
        if (nTables > MAX_SUBTABLES) {
            return limitExceeded("kern subtable count exceeds limit.", nTables.toLong(), MAX_SUBTABLES.toLong())
        }
        val merged = LinkedHashMap<Long, Int>()
        var offset = 4L
        repeat(nTables) {
            val headerEnd = checkedRangeEnd(offset, 6L, table.size)
                ?: return invalid("kern v0 subtable header is truncated.")
            val length = readUInt16(table, offset.toInt() + 2)?.toLong()
                ?: return invalid("kern v0 subtable length is truncated.")
            val coverage = readUInt16(table, offset.toInt() + 4)?.toInt()
                ?: return invalid("kern v0 subtable coverage is truncated.")
            if (length < 6L) return invalid("kern v0 subtable length is too small.")
            val subEnd = checkedRangeEnd(offset, length, table.size)
                ?: return invalid("kern v0 subtable exceeds table length.")

            val isHorizontal = (coverage and 0x0001) != 0
            val isMinimum = (coverage and 0x0002) != 0
            val isCrossStream = (coverage and 0x0004) != 0
            val isOverride = (coverage and 0x0008) != 0
            val format = (coverage ushr 8) and 0xFF
            if (isHorizontal && !isMinimum && !isCrossStream && format == 0) {
                when (val r = decodeFormat0Pairs(table, headerEnd, subEnd, isOverride, merged)) {
                    is FontOperationResult.Failure -> return r
                    is FontOperationResult.Cancelled -> return r
                    is FontOperationResult.Success -> Unit
                }
            }
            offset = subEnd.toLong()
        }
        return FontOperationResult.Success(pack(merged))
    }

    private fun readAppleV1(table: ByteArray): FontOperationResult<KernTableData> {
        if (table.size < 8) return invalid("kern v1 header is truncated.")
        val nTables = readUInt32(table, 4)?.toLong() ?: return invalid("kern v1 subtable count is truncated.")
        if (nTables > MAX_SUBTABLES.toLong()) {
            return limitExceeded("kern subtable count exceeds limit.", nTables, MAX_SUBTABLES.toLong())
        }
        val merged = LinkedHashMap<Long, Int>()
        var offset = 8L
        repeat(nTables.toInt()) {
            val headerEnd = checkedRangeEnd(offset, 8L, table.size)
                ?: return invalid("kern v1 subtable header is truncated.")
            val length = readUInt32(table, offset.toInt())?.toLong()
                ?: return invalid("kern v1 subtable length is truncated.")
            val coverage = readUInt16(table, offset.toInt() + 4)?.toInt()
                ?: return invalid("kern v1 subtable coverage is truncated.")
            if (length < 8L) return invalid("kern v1 subtable length is too small.")
            val subEnd = checkedRangeEnd(offset, length, table.size)
                ?: return invalid("kern v1 subtable exceeds table length.")

            val isVertical = (coverage and 0x8000) != 0
            val isCrossStream = (coverage and 0x4000) != 0
            val isVariation = (coverage and 0x2000) != 0
            val format = coverage and 0x00FF
            if (!isVertical && !isCrossStream && !isVariation && format == 0) {
                when (val r = decodeFormat0Pairs(table, headerEnd, subEnd, isOverride = false, merged)) {
                    is FontOperationResult.Failure -> return r
                    is FontOperationResult.Cancelled -> return r
                    is FontOperationResult.Success -> Unit
                }
            }
            offset = subEnd.toLong()
        }
        return FontOperationResult.Success(pack(merged))
    }

    private fun decodeFormat0Pairs(
        table: ByteArray,
        bodyStart: Int,
        subEnd: Int,
        isOverride: Boolean,
        merged: MutableMap<Long, Int>,
    ): FontOperationResult<Unit> {
        if (subEnd - bodyStart < 8) return invalid("kern format 0 header is truncated.")
        val nPairs = readUInt16(table, bodyStart)?.toInt() ?: return invalid("kern format 0 pair count is truncated.")
        val pairsBytes = nPairs.toLong() * 6L
        if (checkedRangeEnd(bodyStart.toLong() + 8L, pairsBytes, subEnd) == null) {
            return invalid("kern format 0 pairs exceed subtable length.")
        }
        var cursor = bodyStart + 8
        repeat(nPairs) {
            val left = readUInt16(table, cursor)?.toLong() ?: return invalid("kern pair is truncated.")
            val right = readUInt16(table, cursor + 2)?.toLong() ?: return invalid("kern pair is truncated.")
            val value = readInt16(table, cursor + 4) ?: return invalid("kern pair is truncated.")
            val key = (left shl 16) or right
            val existing = merged[key]
            if (existing == null && merged.size >= MAX_PAIRS) {
                return limitExceeded("kern pair count exceeds limit.", (merged.size + 1).toLong(), MAX_PAIRS.toLong())
            }
            merged[key] = if (isOverride || existing == null) value else existing + value
            cursor += 6
        }
        return FontOperationResult.Success(Unit)
    }

    private fun pack(merged: Map<Long, Int>): KernTableData {
        if (merged.isEmpty()) return KernTableData.empty
        val entries = merged.entries.filter { it.value != 0 }.sortedBy { it.key }
        if (entries.isEmpty()) return KernTableData.empty
        val keys = LongArray(entries.size)
        val vals = IntArray(entries.size)
        for (i in entries.indices) {
            keys[i] = entries[i].key
            vals[i] = entries[i].value
        }
        return KernTableData(keys, vals)
    }

    private fun invalid(message: String): FontOperationResult.Failure {
        val error = FontError.InvalidFontData(message, KERN_LOCATION)
        return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
    }

    private fun limitExceeded(message: String, observed: Long, limit: Long): FontOperationResult.Failure {
        val error = FontError.ResourceLimitExceeded(message, KERN_LOCATION)
        return FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(observedValue = observed, limit = limit))))
    }
}

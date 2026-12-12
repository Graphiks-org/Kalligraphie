@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontOperationResult.Cancelled
import org.graphiks.kalligraphie.api.FontOperationResult.Failure
import org.graphiks.kalligraphie.api.FontOperationResult.Success
import org.graphiks.kalligraphie.api.KalligraphieInternalApi

/**
 * Exact character coverage of one validated Unicode `cmap`.
 *
 * [covers] holds exactly for the code points that glyph resolution maps to a non-zero glyph,
 * because the coverage is enumerated from the same selected and validated subtable (including the
 * Microsoft Symbol Latin-1 fallback). The decoded mapping is discarded afterwards: a catalog that
 * asks hundreds of faces whether they can draw one character retains a few integers per face, not
 * the mapping itself, and never loads the rest of the font.
 */
@KalligraphieInternalApi
public class UnicodeCmapCoverage internal constructor(private val bounds: IntArray) {
    /** Returns whether [codePoint] is a Unicode scalar value that this mapping draws with a non-zero glyph. */
    public fun covers(codePoint: Int): Boolean {
        if (codePoint < 0 || codePoint > 0x10FFFF || codePoint in 0xD800..0xDFFF) return false
        var low = 0
        var high = bounds.size / 2 - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            when {
                codePoint < bounds[middle * 2] -> high = middle - 1
                codePoint > bounds[middle * 2 + 1] -> low = middle + 1
                else -> return true
            }
        }
        return false
    }

    public companion object {
        /**
         * Selects and validates the Unicode `cmap` of a face with [glyphCount] glyphs, then
         * enumerates its coverage. [cmapTable] is the complete `cmap` table; it is not retained.
         */
        public fun read(
            cmapTable: ByteArray,
            glyphCount: Int,
        ): FontOperationResult<UnicodeCmapCoverage> = when (val result = CmapReader.readUnicodeCmap(cmapTable, glyphCount)) {
            is Success -> {
                val ranges = result.value.coveredRanges()
                Success(
                    UnicodeCmapCoverage(
                        IntArray(ranges.size * 2) { index -> if (index % 2 == 0) ranges[index / 2].first else ranges[index / 2].last },
                    ),
                )
            }
            is Failure -> result
            is Cancelled -> result
        }
    }
}

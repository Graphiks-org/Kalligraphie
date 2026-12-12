@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.KalligraphieInternalApi
import org.graphiks.kalligraphie.api.immutableListSnapshot
import org.graphiks.kalligraphie.api.toDiagnostic

/**
 * Decoded OpenType `meta` design (`dlng`) and supported (`slng`) script/language tags.
 *
 * Both lists are immutable snapshots. The specification allows either an ISO 15924 script tag or a
 * BCP 47 language tag in each comma-separated entry; this reader only splits and trims them.
 */
@KalligraphieInternalApi
public class MetaLanguageData(
    /** Script/language tags this font was designed for (`dlng`). */
    designLanguages: List<String>,
    /** Script/language tags this font supports (`slng`). */
    supportedLanguages: List<String>,
) {
    /** Script/language tags this font was designed for (`dlng`). */
    public val designLanguages: List<String> = designLanguages.immutableListSnapshot()

    /** Script/language tags this font supports (`slng`). */
    public val supportedLanguages: List<String> = supportedLanguages.immutableListSnapshot()

    public companion object {
        /** Value used when the table is absent, oversized or unusable. */
        public val empty: MetaLanguageData = MetaLanguageData(emptyList(), emptyList())
    }
}

/** Bounded decoder for OpenType `meta` table version 1 (`dlng` and `slng` tags). */
@KalligraphieInternalApi
public object MetaReader {
    private val META_LOCATION = FontDiagnosticLocation.Table("meta")
    private const val HEADER_BYTES = 16
    private const val DATA_MAP_BYTES = 12
    private const val MAX_DATA_MAPS = 64
    private const val MAX_TAG_PAYLOAD_BYTES = 4_096

    /**
     * Reads the `dlng` and `slng` lists from a `meta` table.
     *
     * Every data map is range-checked against the table. `dlng` and `slng` must address bytes after
     * the data maps and may each be declared at most once; other tags are ignored.
     */
    public fun read(table: ByteArray): FontOperationResult<MetaLanguageData> {
        if (table.size < HEADER_BYTES) return invalid("meta header is truncated.")
        val version = readUInt32(table, 0) ?: return invalid("meta version is truncated.")
        if (version != 1u) return invalid("Unsupported meta table version.")
        val count = readUInt32(table, 12)?.toLong() ?: return invalid("meta dataMapsCount is truncated.")
        if (count > MAX_DATA_MAPS.toLong()) return invalid("meta dataMapsCount exceeds limit.")
        val mapsLength = count * DATA_MAP_BYTES.toLong()
        val dataMapsEnd = checkedRangeEnd(HEADER_BYTES.toLong(), mapsLength, table.size)
            ?: return invalid("meta data maps are truncated.")
        var design: List<String>? = null
        var supported: List<String>? = null
        repeat(count.toInt()) { index ->
            val record = HEADER_BYTES + index * DATA_MAP_BYTES
            val tag = table.decodeAsciiTag(record)
            val dataOffset = readUInt32(table, record + 4)?.toLong() ?: return invalid("meta dataOffset is truncated.")
            val dataLength = readUInt32(table, record + 8)?.toLong() ?: return invalid("meta dataLength is truncated.")
            val end = checkedRangeEnd(dataOffset, dataLength, table.size)
                ?: return invalid("meta data range for '$tag' is out of bounds.")
            if (tag != "dlng" && tag != "slng") return@repeat
            if (dataOffset < dataMapsEnd) return invalid("meta data range for '$tag' overlaps the data maps.")
            if (dataLength > MAX_TAG_PAYLOAD_BYTES.toLong()) return invalid("meta tag '$tag' payload exceeds limit.")
            if ((tag == "dlng" && design != null) || (tag == "slng" && supported != null)) {
                return invalid("meta tag '$tag' is declared more than once.")
            }
            val parsed = table.decodeToString(dataOffset.toInt(), end)
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .immutableListSnapshot()
            if (tag == "dlng") design = parsed else supported = parsed
        }
        return FontOperationResult.Success(MetaLanguageData(design ?: emptyList(), supported ?: emptyList()))
    }

    private fun invalid(message: String): FontOperationResult.Failure {
        val error = FontError.InvalidFontData(message, META_LOCATION)
        return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
    }
}

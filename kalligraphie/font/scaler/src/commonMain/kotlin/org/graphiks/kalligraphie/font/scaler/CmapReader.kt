@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.FontDiagnostic
import org.graphiks.kalligraphie.api.FontDiagnosticData
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontDiagnosticSeverity
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.sortedDiagnostics
import org.graphiks.kalligraphie.api.toDiagnostic
import org.graphiks.kalligraphie.font.sfnt.checkedRangeEnd
import org.graphiks.kalligraphie.font.sfnt.readInt16
import org.graphiks.kalligraphie.font.sfnt.readUInt16
import org.graphiks.kalligraphie.font.sfnt.readUInt32
import org.graphiks.kalligraphie.font.sfnt.unicodeToMacRomanByte

/**
 * Resolves Unicode code points through validated TrueType `cmap` tables.
 *
 * All methods are read-only with respect to the supplied bytes. Malformed
 * tables and invalid scalar values are returned as typed failures; no partial
 * glyph mapping is published.
 *
 * Subtables are selected by platform encoding: the Unicode encodings first
 * (platform 3 / encoding 10 or 1, platform 0). A face that publishes none of
 * them falls back to its Microsoft Symbol record (platform 3 / encoding 0),
 * the cmap of symbol fonts: its mappings live in the Unicode private use
 * area U+F000–U+F0FF, and a Latin-1 character U+0000–U+00FF is also looked
 * up at U+F0xx — the convention of the OpenType specification ("Non-Standard
 * (Symbol) Fonts") and of HarfBuzz.
 */
internal object CmapReader {
    /**
     * Resolves [codePoint] using the maximum representable glyph range.
     *
     * This convenience method validates and decodes the table for the call.
     * Repeated callers should use [readUnicodeCmap] once and then query the
     * returned immutable lookup.
     */
    internal fun resolveGlyphId(cmapTable: ByteArray, codePoint: Int): FontOperationResult<GlyphLookupResult> =
        resolveGlyphId(cmapTable, codePoint, MAX_GLYPH_ID_EXCLUSIVE)

    /**
     * Resolves a code point while validating all published glyph identifiers against [numGlyphs].
     */
    internal fun resolveGlyphId(
        cmapTable: ByteArray,
        codePoint: Int,
        numGlyphs: Int,
    ): FontOperationResult<GlyphLookupResult> {
        if (!codePoint.isUnicodeScalar()) {
            return failure(FontError.InvalidFontData("Code point is outside the Unicode scalar range.", CMAP_LOCATION))
        }
        val lookup = when (val result = readUnicodeCmap(cmapTable, numGlyphs)) {
            is FontOperationResult.Success -> result.value
            is FontOperationResult.Failure -> return result
            is FontOperationResult.Cancelled -> return result
        }
        return lookup.resolveGlyphId(codePoint)
    }

    /**
     * Selects and validates the Unicode mapping once for repeated glyph lookups.
     *
     * The returned lookup owns its decoded mapping and is safe for concurrent
     * read-only queries. A failure identifies invalid table data or a glyph ID
     * outside [numGlyphs]; the input byte array is never modified.
     */
    internal fun readUnicodeCmap(
        cmapTable: ByteArray,
        numGlyphs: Int,
    ): FontOperationResult<UnicodeCmapLookup> {
        if (numGlyphs !in 1..MAX_GLYPH_ID_EXCLUSIVE) {
            return failure(
                FontError.InvalidFontData("maxp.numGlyphs is invalid for cmap validation.", CMAP_LOCATION),
                FontDiagnosticData(observedValue = numGlyphs.toLong(), limit = MAX_GLYPH_ID_EXCLUSIVE.toLong()),
            )
        }

        val subtable = when (val result = selectUnicodeSubtable(cmapTable)) {
            is FontOperationResult.Success -> result.value
            is FontOperationResult.Failure -> return result
            is FontOperationResult.Cancelled -> return result
        }

        // Materialize the winning subtable's bytes once; losing candidates were never copied.
        val subtableBytes = subtable.copyBytes(cmapTable)
        val mapping = when (subtable.format) {
            0 -> decodeFormat0(subtableBytes, numGlyphs)
            4 -> decodeFormat4(subtableBytes, numGlyphs)
            6 -> decodeFormat6(subtableBytes, numGlyphs, macRoman = subtable.macRoman)
            12 -> decodeFormat12(subtableBytes, numGlyphs)
            13 -> decodeFormat13(subtableBytes, numGlyphs)
            else -> failure(FontError.InvalidFontData("Unsupported cmap format ${subtable.format}.", CMAP_LOCATION))
        }

        val variationMapping = when (val selected = selectVariationSubtable(cmapTable)) {
            is FontOperationResult.Success -> selected.value?.let { variation ->
                when (val decoded = decodeFormat14(variation.copyBytes(cmapTable), numGlyphs)) {
                    is FontOperationResult.Success -> decoded.value
                    is FontOperationResult.Failure -> return decoded
                    is FontOperationResult.Cancelled -> return decoded
                }
            }
            is FontOperationResult.Failure -> return selected
            is FontOperationResult.Cancelled -> return selected
        }

        return when (mapping) {
            is FontOperationResult.Success ->
                FontOperationResult.Success(UnicodeCmapLookup(mapping.value, variationMapping, subtable.symbolFallback))
            is FontOperationResult.Failure -> mapping
            is FontOperationResult.Cancelled -> mapping
        }
    }

    /**
     * Selects the encoding record to resolve through, once for a face.
     *
     * Unicode encodings win over each other by [subtablePriority]; the
     * Microsoft Symbol record comes last, so that it only serves faces that
     * publish no Unicode mapping at all.
     */
    private fun selectUnicodeSubtable(cmapTable: ByteArray): FontOperationResult<SelectedSubtable> {
        val version = readUInt16(cmapTable, 0)?.toInt()
            ?: return failure(FontError.InvalidFontData("cmap header is truncated.", CMAP_LOCATION))
        if (version != 0) {
            return failure(
                FontError.InvalidFontData("cmap version must be zero.", CMAP_LOCATION),
                FontDiagnosticData(observedValue = version.toLong(), limit = 0L),
            )
        }
        val numTables = readUInt16(cmapTable, 2)?.toInt()
            ?: return failure(FontError.InvalidFontData("cmap header is truncated.", CMAP_LOCATION))
        val directoryLength = numTables.toLong() * 8L
        if (checkedRangeEnd(4L, directoryLength, cmapTable.size) == null) {
            return failure(
                FontError.InvalidFontData("cmap encoding records are truncated.", CMAP_LOCATION),
                FontDiagnosticData(
                    offset = 4L,
                    length = directoryLength,
                    observedValue = 4L + directoryLength,
                    limit = cmapTable.size.toLong(),
                ),
            )
        }
        var best: SelectedSubtable? = null
        var bestMacRomanPriority = Int.MAX_VALUE
        var bestMacRomanOffset = -1L
        var bestMacRomanFormat = -1
        var offset = 4
        repeat(numTables) {
            val platformId = readUInt16(cmapTable, offset)?.toInt()
                ?: return failure(FontError.InvalidFontData("cmap platform ID is truncated.", CMAP_LOCATION))
            val encodingId = readUInt16(cmapTable, offset + 2)?.toInt()
                ?: return failure(FontError.InvalidFontData("cmap encoding ID is truncated.", CMAP_LOCATION))
            if (isRelevantUnicodeRecord(platformId, encodingId)) {
                val subtableOffset = readUInt32(cmapTable, offset + 4)?.toLong()
                    ?: return failure(FontError.InvalidFontData("cmap subtable offset is truncated.", CMAP_LOCATION))
                val subtableOffsetInt = checkedRangeEnd(subtableOffset, 2L, cmapTable.size)
                    ?.let { subtableOffset.toInt() }
                    ?: return failure(
                        FontError.InvalidFontData("cmap subtable offset is out of bounds.", CMAP_LOCATION),
                        FontDiagnosticData(
                            offset = subtableOffset,
                            length = 2L,
                            observedValue = subtableOffset + 2L,
                            limit = cmapTable.size.toLong(),
                        ),
                    )
                val format = readUInt16(cmapTable, subtableOffsetInt)?.toInt()
                    ?: return failure(FontError.InvalidFontData("cmap subtable format is truncated.", CMAP_LOCATION))
                val priority = subtablePriority(platformId, encodingId, format) ?: run {
                    offset += 8
                    return@repeat
                }
                // Validate the candidate's range cheaply; the byte copy is deferred to the winner.
                val range = when (val result = subtableRange(cmapTable, subtableOffset, format)) {
                    is FontOperationResult.Success -> result.value
                    is FontOperationResult.Failure -> return result
                    is FontOperationResult.Cancelled -> return result
                }
                val candidate = SelectedSubtable(
                    priority,
                    subtableOffset,
                    format,
                    range.first,
                    range.second,
                    symbolFallback = platformId == 3 && encodingId == 0,
                )
                if (best == null || candidate < best) {
                    best = candidate
                }
            } else if (platformId == 1 && encodingId == 0) {
                // Macintosh Roman is a true last resort: only inspect its subtable header if we
                // end up without any Unicode/Symbol subtable, so a padded or malformed legacy
                // (1, 0) record never rejects a valid Unicode font or causes wasted copies.
                val subtableOffset = readUInt32(cmapTable, offset + 4)?.toLong()
                val subtableOffsetInt = subtableOffset?.let { checkedRangeEnd(it, 2L, cmapTable.size)?.let { subtableOffset.toInt() } }
                val format = subtableOffsetInt?.let { readUInt16(cmapTable, it)?.toInt() }
                val priority = format?.let { subtablePriority(platformId, encodingId, it) }
                if (subtableOffset != null && format != null && priority != null) {
                    if (priority < bestMacRomanPriority || (priority == bestMacRomanPriority && subtableOffset < bestMacRomanOffset)) {
                        bestMacRomanPriority = priority
                        bestMacRomanOffset = subtableOffset
                        bestMacRomanFormat = format
                    }
                }
            }
            offset += 8
        }
        if (best != null) {
            return FontOperationResult.Success(best)
        }
        if (bestMacRomanOffset >= 0L) {
            val range = when (val result = subtableRange(cmapTable, bestMacRomanOffset, bestMacRomanFormat)) {
                is FontOperationResult.Success -> result.value
                is FontOperationResult.Failure -> return result
                is FontOperationResult.Cancelled -> return result
            }
            return FontOperationResult.Success(
                SelectedSubtable(
                    priority = bestMacRomanPriority,
                    offset = bestMacRomanOffset,
                    format = bestMacRomanFormat,
                    start = range.first,
                    end = range.second,
                    symbolFallback = false,
                    macRoman = true,
                ),
            )
        }
        return failure(FontError.InvalidFontData("No supported Unicode cmap subtable was found.", CMAP_LOCATION))
    }

    private fun selectVariationSubtable(cmapTable: ByteArray): FontOperationResult<SelectedSubtable?> {
        val version = readUInt16(cmapTable, 0)?.toInt()
            ?: return failure(FontError.InvalidFontData("cmap header is truncated.", CMAP_LOCATION))
        if (version != 0) {
            return failure(
                FontError.InvalidFontData("cmap version must be zero.", CMAP_LOCATION),
                FontDiagnosticData(observedValue = version.toLong(), limit = 0L),
            )
        }
        val numTables = readUInt16(cmapTable, 2)?.toInt()
            ?: return failure(FontError.InvalidFontData("cmap header is truncated.", CMAP_LOCATION))
        val directoryLength = numTables.toLong() * 8L
        if (checkedRangeEnd(4L, directoryLength, cmapTable.size) == null) {
            return failure(
                FontError.InvalidFontData("cmap encoding records are truncated.", CMAP_LOCATION),
                FontDiagnosticData(
                    offset = 4L,
                    length = directoryLength,
                    observedValue = 4L + directoryLength,
                    limit = cmapTable.size.toLong(),
                ),
            )
        }
        var selected: SelectedSubtable? = null
        var offset = 4
        repeat(numTables) {
            val platformId = readUInt16(cmapTable, offset)?.toInt()
                ?: return failure(FontError.InvalidFontData("cmap platform ID is truncated.", CMAP_LOCATION))
            val encodingId = readUInt16(cmapTable, offset + 2)?.toInt()
                ?: return failure(FontError.InvalidFontData("cmap encoding ID is truncated.", CMAP_LOCATION))
            val subtableOffset = readUInt32(cmapTable, offset + 4)?.toLong()
                ?: return failure(FontError.InvalidFontData("cmap subtable offset is truncated.", CMAP_LOCATION))
            if (platformId == 0 && encodingId == 5) {
                val subtableOffsetInt = checkedRangeEnd(subtableOffset, 2L, cmapTable.size)
                    ?.let { subtableOffset.toInt() }
                    ?: return rangeFailure("cmap subtable offset is out of bounds.", subtableOffset, 2L, cmapTable.size)
                val format = readUInt16(cmapTable, subtableOffsetInt)?.toInt()
                    ?: return failure(FontError.InvalidFontData("cmap subtable format is truncated.", CMAP_LOCATION))
                if (format == 14) {
                    // Validate the candidate's range cheaply; the byte copy is deferred to the winner.
                    val range = when (val result = subtableRange(cmapTable, subtableOffset, format)) {
                        is FontOperationResult.Success -> result.value
                        is FontOperationResult.Failure -> return result
                        is FontOperationResult.Cancelled -> return result
                    }
                    val candidate = SelectedSubtable(0, subtableOffset, format, range.first, range.second, symbolFallback = false)
                    if (selected == null || candidate.offset < selected.offset) selected = candidate
                }
            }
            offset += 8
        }
        return FontOperationResult.Success(selected)
    }

    private fun subtablePriority(platformId: Int, encodingId: Int, format: Int): Int? =
        when {
            platformId == 3 && encodingId == 10 && format == 12 -> 0
            platformId == 0 && format == 12 -> 1
            platformId == 3 && encodingId == 10 && format == 13 -> 2
            platformId == 0 && format == 13 -> 3
            platformId == 3 && encodingId == 1 && format == 4 -> 4
            platformId == 0 && format == 4 -> 5
            platformId == 3 && encodingId == 1 && format == 6 -> 6
            platformId == 0 && format == 6 -> 7
            platformId == 3 && encodingId == 0 && format == 4 -> 8
            platformId == 1 && encodingId == 0 && format == 6 -> 9
            platformId == 1 && encodingId == 0 && format == 0 -> 10
            else -> null
        }

    private fun isRelevantUnicodeRecord(platformId: Int, encodingId: Int): Boolean =
        when (platformId) {
            0 -> true
            3 -> encodingId == 0 || encodingId == 1 || encodingId == 10
            else -> false
        }

    /**
     * Validates a candidate subtable's byte range without copying it, returning the half-open range
     * `[start, end)` within [cmapTable]. Every bounds/length check and its order match the former
     * copying slice exactly; only the `copyOfRange` is deferred until the winning candidate is known,
     * so losing candidates are validated but never copied.
     */
    private fun subtableRange(
        cmapTable: ByteArray,
        subtableOffset: Long,
        format: Int,
    ): FontOperationResult<Pair<Int, Int>> {
        val offset = checkedRangeEnd(subtableOffset, 2L, cmapTable.size)
            ?.let { subtableOffset.toInt() }
            ?: return rangeFailure("cmap subtable offset is out of bounds.", subtableOffset, 2L, cmapTable.size)
        val length = when (format) {
            0, 4, 6 -> checkedRangeEnd(subtableOffset, 4L, cmapTable.size)
                ?.let { readUInt16(cmapTable, (subtableOffset + 2L).toInt())?.toLong() }
            12, 13 -> checkedRangeEnd(subtableOffset, 8L, cmapTable.size)
                ?.let { readUInt32(cmapTable, (subtableOffset + 4L).toInt())?.toLong() }
            14 -> checkedRangeEnd(subtableOffset, 6L, cmapTable.size)
                ?.let { readUInt32(cmapTable, (subtableOffset + 2L).toInt())?.toLong() }
            else -> null
        } ?: return failure(FontError.InvalidFontData("cmap subtable length is truncated.", CMAP_LOCATION))
        val minimumLength = when (format) {
            0 -> 262L
            6, 14 -> 10L
            4, 12, 13 -> 16L
            else -> return failure(FontError.InvalidFontData("Unsupported cmap format $format.", CMAP_LOCATION))
        }
        if (format == 0 && length != 262L) {
            return failure(
                FontError.InvalidFontData("Format 0 cmap subtable length must be 262 bytes.", CMAP_LOCATION),
                FontDiagnosticData(length = length, observedValue = length, limit = 262L),
            )
        }
        if (length < minimumLength) {
            return failure(
                FontError.InvalidFontData("cmap subtable length is too small.", CMAP_LOCATION),
                FontDiagnosticData(length = length, observedValue = length, limit = minimumLength),
            )
        }
        val end = checkedRangeEnd(subtableOffset, length, cmapTable.size)
            ?: return rangeFailure("cmap subtable range is out of bounds.", subtableOffset, length, cmapTable.size)
        return FontOperationResult.Success(offset to end)
    }

    private fun decodeFormat4(
        subtable: ByteArray,
        glyphLimit: Int,
    ): FontOperationResult<CmapMapping> {
        val segCountX2 = readUInt16(subtable, 6)?.toInt()
            ?: return failure(FontError.InvalidFontData("Format 4 cmap header is truncated.", CMAP_LOCATION))
        if (segCountX2 == 0 || segCountX2 % 2 != 0) {
            return failure(FontError.InvalidFontData("Format 4 cmap segment count is invalid.", CMAP_LOCATION))
        }
        val segCount = segCountX2 / 2
        val endCodesOffset = 14L
        val reservedPadOffset = endCodesOffset + segCount.toLong() * 2L
        val startCodesOffset = reservedPadOffset + 2L
        val idDeltasOffset = startCodesOffset + segCount.toLong() * 2L
        val idRangeOffsetsOffset = idDeltasOffset + segCount.toLong() * 2L
        val glyphArrayOffset = idRangeOffsetsOffset + segCount.toLong() * 2L
        if (checkedRangeEnd(idRangeOffsetsOffset, segCount.toLong() * 2L, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 4 cmap arrays are truncated.", CMAP_LOCATION))
        }
        if (readUInt16(subtable, reservedPadOffset.toInt()) != 0u) {
            return failure(FontError.InvalidFontData("Format 4 reservedPad must be zero.", CMAP_LOCATION))
        }

        var previousEnd = -1
        val segments = ArrayList<Format4Segment>(segCount)
        for (segmentIndex in 0 until segCount) {
            val endCodeOffset = endCodesOffset + segmentIndex.toLong() * 2L
            val startCodeOffset = startCodesOffset + segmentIndex.toLong() * 2L
            val idDeltaOffset = idDeltasOffset + segmentIndex.toLong() * 2L
            val idRangeOffsetWordOffset = idRangeOffsetsOffset + segmentIndex.toLong() * 2L
            val endCode = readUInt16(subtable, endCodeOffset.toInt())?.toInt()
                ?: return failure(FontError.InvalidFontData("Format 4 endCode is truncated.", CMAP_LOCATION))
            val startCode = readUInt16(subtable, startCodeOffset.toInt())?.toInt()
                ?: return failure(FontError.InvalidFontData("Format 4 startCode is truncated.", CMAP_LOCATION))
            if (startCode > endCode || startCode <= previousEnd) {
                return failure(FontError.InvalidFontData("Format 4 cmap segments are unsorted or overlapping.", CMAP_LOCATION))
            }
            previousEnd = endCode
            val idDelta = readInt16(subtable, idDeltaOffset.toInt())
                ?: return failure(FontError.InvalidFontData("Format 4 idDelta is truncated.", CMAP_LOCATION))
            val idRangeOffset = readUInt16(subtable, idRangeOffsetWordOffset.toInt())?.toInt()
                ?: return failure(FontError.InvalidFontData("Format 4 idRangeOffset is truncated.", CMAP_LOCATION))
            val isTerminalSentinel = startCode == 0xFFFF && endCode == 0xFFFF
            val firstGlyphWordOffset = idRangeOffsetWordOffset + idRangeOffset.toLong()
            var sentinelOutOfBounds = false
            if (idRangeOffset != 0) {
                val lastGlyphWordOffset = firstGlyphWordOffset + (endCode - startCode).toLong() * 2L
                if (
                    firstGlyphWordOffset < glyphArrayOffset ||
                    checkedRangeEnd(lastGlyphWordOffset, 2L, subtable.size) == null
                ) {
                    if (isTerminalSentinel) {
                        // Some shipping fonts (e.g. Diwan Thuluth) set a non-zero idRangeOffset on
                        // the mandatory 0xFFFF..0xFFFF terminal sentinel that points past the end of
                        // the subtable. The sentinel always maps U+FFFF to glyph 0.
                        sentinelOutOfBounds = true
                    } else {
                        return rangeFailure(
                            "Format 4 glyphIdArray access is out of bounds.",
                            firstGlyphWordOffset,
                            (endCode - startCode + 1).toLong() * 2L,
                            subtable.size,
                        )
                    }
                }
            }

            val glyphIds = when {
                sentinelOutOfBounds -> intArrayOf(0)
                idRangeOffset == 0 -> null
                else -> IntArray(endCode - startCode + 1) { codePointOffset ->
                    val mappedCodePoint = startCode + codePointOffset
                    val glyphWordOffset = firstGlyphWordOffset + (mappedCodePoint - startCode).toLong() * 2L
                    val glyphIndex = readUInt16(subtable, glyphWordOffset.toInt())?.toInt()
                        ?: return failure(FontError.InvalidFontData("Format 4 glyphIdArray is truncated.", CMAP_LOCATION))
                    if (glyphIndex == 0) 0 else mapWithDelta(glyphIndex, idDelta)
                }
            }
            for (mappedCodePoint in startCode..endCode) {
                val mappedGlyphId = glyphIds?.get(mappedCodePoint - startCode)
                    ?: mapWithDelta(mappedCodePoint, idDelta)
                if (mappedGlyphId != 0 && mappedGlyphId >= glyphLimit) {
                    return invalidGlyphId(mappedGlyphId.toLong(), glyphLimit)
                }
            }
            segments += Format4Segment(startCode, endCode, idDelta, glyphIds)
        }
        if (previousEnd != 0xFFFF) {
            return failure(FontError.InvalidFontData("Format 4 cmap is missing its terminal segment.", CMAP_LOCATION))
        }
        return FontOperationResult.Success(Format4Mapping(segments))
    }

    private fun decodeFormat12(
        subtable: ByteArray,
        glyphLimit: Int,
    ): FontOperationResult<CmapMapping> {
        val numGroups = readUInt32(subtable, 12)?.toLong()
            ?: return failure(FontError.InvalidFontData("Format 12 cmap header is truncated.", CMAP_LOCATION))
        val groupsLength = numGroups * 12L
        if (checkedRangeEnd(16L, groupsLength, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 12 cmap groups are truncated.", CMAP_LOCATION))
        }

        var previousEnd = -1L
        var offset = 16L
        val groups = ArrayList<Format12Group>()
        var groupIndex = 0L
        while (groupIndex < numGroups) {
            val startCharCode = readUInt32(subtable, offset.toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 12 startCharCode is truncated.", CMAP_LOCATION))
            val endCharCode = readUInt32(subtable, (offset + 4L).toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 12 endCharCode is truncated.", CMAP_LOCATION))
            val startGlyphId = readUInt32(subtable, (offset + 8L).toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 12 startGlyphId is truncated.", CMAP_LOCATION))
            if (startCharCode > endCharCode || startCharCode <= previousEnd || endCharCode > 0x10FFFFL) {
                return failure(FontError.InvalidFontData("Format 12 cmap groups are unsorted or overlapping.", CMAP_LOCATION))
            }
            previousEnd = endCharCode
            val finalGlyphId = startGlyphId + (endCharCode - startCharCode)
            if (startGlyphId > 0xFFFFL || finalGlyphId > 0xFFFFL || finalGlyphId >= glyphLimit.toLong()) {
                return invalidGlyphId(finalGlyphId, glyphLimit)
            }
            groups += Format12Group(startCharCode, endCharCode, startGlyphId)
            offset += 12
            groupIndex += 1
        }
        return FontOperationResult.Success(Format12Mapping(groups))
    }

    private fun decodeFormat0(
        subtable: ByteArray,
        glyphLimit: Int,
    ): FontOperationResult<CmapMapping> {
        if (subtable.size != 262) {
            return failure(FontError.InvalidFontData("Format 0 cmap subtable must be 262 bytes.", CMAP_LOCATION))
        }
        val glyphIds = IntArray(256) { index ->
            val gid = subtable[6 + index].toInt() and 0xFF
            if (gid != 0 && gid >= glyphLimit) {
                return invalidGlyphId(gid.toLong(), glyphLimit)
            }
            gid
        }
        return FontOperationResult.Success(Format0MacRomanMapping(glyphIds))
    }

    private fun decodeFormat6(
        subtable: ByteArray,
        glyphLimit: Int,
        macRoman: Boolean,
    ): FontOperationResult<CmapMapping> {
        val firstCode = readUInt16(subtable, 6)?.toInt()
            ?: return failure(FontError.InvalidFontData("Format 6 cmap firstCode is truncated.", CMAP_LOCATION))
        val entryCount = readUInt16(subtable, 8)?.toInt()
            ?: return failure(FontError.InvalidFontData("Format 6 cmap entryCount is truncated.", CMAP_LOCATION))
        if (firstCode + entryCount > 0x10000) {
            return failure(
                FontError.InvalidFontData("Format 6 cmap range exceeds the BMP.", CMAP_LOCATION),
                FontDiagnosticData(observedValue = (firstCode + entryCount).toLong(), limit = 0x10000L),
            )
        }
        if (checkedRangeEnd(10L, entryCount.toLong() * 2L, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 6 cmap glyphIdArray is truncated.", CMAP_LOCATION))
        }
        val glyphIds = IntArray(entryCount) { index ->
            val gid = readUInt16(subtable, 10 + index * 2)?.toInt()
                ?: return failure(FontError.InvalidFontData("Format 6 cmap glyphIdArray is truncated.", CMAP_LOCATION))
            if (gid != 0 && gid >= glyphLimit) {
                return invalidGlyphId(gid.toLong(), glyphLimit)
            }
            gid
        }
        val base = Format6Mapping(firstCode, glyphIds)
        return FontOperationResult.Success(if (macRoman) MacRomanAdapterMapping(base) else base)
    }

    private fun decodeFormat13(
        subtable: ByteArray,
        glyphLimit: Int,
    ): FontOperationResult<CmapMapping> {
        val numGroups = readUInt32(subtable, 12)?.toLong()
            ?: return failure(FontError.InvalidFontData("Format 13 cmap header is truncated.", CMAP_LOCATION))
        val groupsLength = numGroups * 12L
        if (checkedRangeEnd(16L, groupsLength, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 13 cmap groups are truncated.", CMAP_LOCATION))
        }

        var previousEnd = -1L
        var offset = 16L
        val groups = ArrayList<Format13Group>()
        var groupIndex = 0L
        while (groupIndex < numGroups) {
            val startCharCode = readUInt32(subtable, offset.toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 13 startCharCode is truncated.", CMAP_LOCATION))
            val endCharCode = readUInt32(subtable, (offset + 4L).toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 13 endCharCode is truncated.", CMAP_LOCATION))
            val glyphId = readUInt32(subtable, (offset + 8L).toInt())?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 13 glyphId is truncated.", CMAP_LOCATION))
            if (startCharCode > endCharCode || startCharCode <= previousEnd || endCharCode > 0x10FFFFL) {
                return failure(FontError.InvalidFontData("Format 13 cmap groups are unsorted or overlapping.", CMAP_LOCATION))
            }
            previousEnd = endCharCode
            if (glyphId > 0xFFFFL || (glyphId != 0L && glyphId >= glyphLimit.toLong())) {
                return invalidGlyphId(glyphId, glyphLimit)
            }
            groups += Format13Group(startCharCode, endCharCode, glyphId.toInt())
            offset += 12
            groupIndex += 1
        }
        return FontOperationResult.Success(Format13Mapping(groups))
    }

    private fun decodeFormat14(
        subtable: ByteArray,
        glyphLimit: Int,
    ): FontOperationResult<VariationCmapMapping> {
        val selectorCount = readUInt32(subtable, 6)?.toLong()
            ?: return failure(FontError.InvalidFontData("Format 14 cmap header is truncated.", CMAP_LOCATION))
        val recordsLength = selectorCount * FORMAT_14_SELECTOR_RECORD_BYTES
        val recordsEnd = checkedRangeEnd(FORMAT_14_HEADER_BYTES, recordsLength, subtable.size)
            ?: return failure(FontError.InvalidFontData("Format 14 variation selector records are truncated.", CMAP_LOCATION))
        val selectors = mutableMapOf<Int, VariationSelectorMapping>()
        var offset = FORMAT_14_HEADER_BYTES.toInt()
        var previousSelector = -1
        repeat(selectorCount.toInt()) {
            val selector = readUInt24(subtable, offset)
                ?: return failure(FontError.InvalidFontData("Format 14 variation selector is truncated.", CMAP_LOCATION))
            if (!selector.isVariationSelector() || selector <= previousSelector) {
                return failure(FontError.InvalidFontData("Format 14 variation selectors are invalid or unsorted.", CMAP_LOCATION))
            }
            val defaultOffset = readUInt32(subtable, offset + 3)?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 14 default UVS offset is truncated.", CMAP_LOCATION))
            val nonDefaultOffset = readUInt32(subtable, offset + 7)?.toLong()
                ?: return failure(FontError.InvalidFontData("Format 14 non-default UVS offset is truncated.", CMAP_LOCATION))
            val defaults = when (val result = decodeDefaultUvs(subtable, defaultOffset, recordsEnd)) {
                is FontOperationResult.Success -> result.value
                is FontOperationResult.Failure -> return result
                is FontOperationResult.Cancelled -> return result
            }
            val nonDefaults = when (val result = decodeNonDefaultUvs(subtable, nonDefaultOffset, recordsEnd, glyphLimit)) {
                is FontOperationResult.Success -> result.value
                is FontOperationResult.Failure -> return result
                is FontOperationResult.Cancelled -> return result
            }
            if (hasOverlappingVariationMappings(defaults, nonDefaults)) {
                return failure(FontError.InvalidFontData("Format 14 default and non-default UVS mappings overlap.", CMAP_LOCATION))
            }
            selectors[selector] = VariationSelectorMapping(defaults, nonDefaults)
            previousSelector = selector
            offset += FORMAT_14_SELECTOR_RECORD_BYTES.toInt()
        }
        return FontOperationResult.Success(VariationCmapMapping(selectors))
    }

    private fun hasOverlappingVariationMappings(
        defaults: List<DefaultVariationRange>,
        nonDefaults: List<NonDefaultVariationMapping>,
    ): Boolean {
        var rangeIndex = 0
        for (mapping in nonDefaults) {
            while (rangeIndex < defaults.size && defaults[rangeIndex].end < mapping.codePoint) {
                rangeIndex += 1
            }
            val range = defaults.getOrNull(rangeIndex) ?: return false
            if (mapping.codePoint >= range.start) return true
        }
        return false
    }

    private fun decodeDefaultUvs(
        subtable: ByteArray,
        tableOffset: Long,
        recordsEnd: Int,
    ): FontOperationResult<List<DefaultVariationRange>> {
        if (tableOffset == 0L) return FontOperationResult.Success(emptyList())
        val offset = variationTableOffset(subtable, tableOffset, recordsEnd) ?: return variationOffsetFailure(tableOffset, subtable.size)
        val rangeCount = readUInt32(subtable, offset)?.toLong()
            ?: return failure(FontError.InvalidFontData("Format 14 default UVS count is truncated.", CMAP_LOCATION))
        val rangesLength = rangeCount * FORMAT_14_DEFAULT_RANGE_BYTES
        if (checkedRangeEnd(offset.toLong() + 4L, rangesLength, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 14 default UVS ranges are truncated.", CMAP_LOCATION))
        }
        val ranges = ArrayList<DefaultVariationRange>(rangeCount.toInt())
        var rangeOffset = offset + 4
        var previousEnd = -1
        repeat(rangeCount.toInt()) {
            val start = readUInt24(subtable, rangeOffset)
                ?: return failure(FontError.InvalidFontData("Format 14 default UVS range is truncated.", CMAP_LOCATION))
            val additionalCount = subtable.getOrNull(rangeOffset + 3)?.toInt()?.and(0xFF)
                ?: return failure(FontError.InvalidFontData("Format 14 default UVS range is truncated.", CMAP_LOCATION))
            val end = start + additionalCount
            if (!start.isUnicodeScalar() || !end.isUnicodeScalar() || start <= previousEnd) {
                return failure(FontError.InvalidFontData("Format 14 default UVS ranges are invalid or overlapping.", CMAP_LOCATION))
            }
            ranges += DefaultVariationRange(start, end)
            previousEnd = end
            rangeOffset += FORMAT_14_DEFAULT_RANGE_BYTES.toInt()
        }
        return FontOperationResult.Success(ranges)
    }

    private fun decodeNonDefaultUvs(
        subtable: ByteArray,
        tableOffset: Long,
        recordsEnd: Int,
        glyphLimit: Int,
    ): FontOperationResult<List<NonDefaultVariationMapping>> {
        if (tableOffset == 0L) return FontOperationResult.Success(emptyList())
        val offset = variationTableOffset(subtable, tableOffset, recordsEnd) ?: return variationOffsetFailure(tableOffset, subtable.size)
        val mappingCount = readUInt32(subtable, offset)?.toLong()
            ?: return failure(FontError.InvalidFontData("Format 14 non-default UVS count is truncated.", CMAP_LOCATION))
        val mappingsLength = mappingCount * FORMAT_14_NON_DEFAULT_MAPPING_BYTES
        if (checkedRangeEnd(offset.toLong() + 4L, mappingsLength, subtable.size) == null) {
            return failure(FontError.InvalidFontData("Format 14 non-default UVS mappings are truncated.", CMAP_LOCATION))
        }
        val mappings = ArrayList<NonDefaultVariationMapping>(mappingCount.toInt())
        var mappingOffset = offset + 4
        var previousCodePoint = -1
        repeat(mappingCount.toInt()) {
            val codePoint = readUInt24(subtable, mappingOffset)
                ?: return failure(FontError.InvalidFontData("Format 14 non-default UVS mapping is truncated.", CMAP_LOCATION))
            val glyphId = readUInt16(subtable, mappingOffset + 3)?.toInt()
                ?: return failure(FontError.InvalidFontData("Format 14 non-default UVS mapping is truncated.", CMAP_LOCATION))
            if (!codePoint.isUnicodeScalar() || codePoint <= previousCodePoint || glyphId !in 1 until glyphLimit) {
                return failure(FontError.InvalidFontData("Format 14 non-default UVS mappings are invalid or unsorted.", CMAP_LOCATION))
            }
            mappings += NonDefaultVariationMapping(codePoint, glyphId)
            previousCodePoint = codePoint
            mappingOffset += FORMAT_14_NON_DEFAULT_MAPPING_BYTES.toInt()
        }
        return FontOperationResult.Success(mappings)
    }

    private fun variationTableOffset(
        subtable: ByteArray,
        tableOffset: Long,
        recordsEnd: Int,
    ): Int? {
        if (tableOffset < recordsEnd.toLong()) return null
        return checkedRangeEnd(tableOffset, 4L, subtable.size)?.let { tableOffset.toInt() }
    }

    private fun variationOffsetFailure(tableOffset: Long, sourceSize: Int): FontOperationResult.Failure =
        rangeFailure("Format 14 variation table offset is out of bounds.", tableOffset, 4L, sourceSize)

    private fun failure(error: FontError, diagnostics: List<FontDiagnostic> = listOf(error.toDiagnostic())): FontOperationResult.Failure =
        FontOperationResult.Failure(error, diagnostics.sortedDiagnostics())

    private fun failure(error: FontError, data: FontDiagnosticData): FontOperationResult.Failure =
        failure(error, listOf(error.toDiagnostic(data)))

    private fun rangeFailure(
        message: String,
        offset: Long,
        length: Long,
        sourceSize: Int,
    ): FontOperationResult.Failure =
        failure(
            FontError.InvalidFontData(message, CMAP_LOCATION),
            FontDiagnosticData(
                offset = offset.takeIf { it >= 0L },
                length = length.takeIf { it >= 0L },
                observedValue = if (offset <= Long.MAX_VALUE - length) offset + length else Long.MAX_VALUE,
                limit = sourceSize.toLong(),
            ),
        )

    private fun invalidGlyphId(glyphId: Long, glyphLimit: Int): FontOperationResult.Failure =
        failure(
            FontError.InvalidFontData("cmap publishes a glyph ID outside maxp.numGlyphs.", CMAP_LOCATION),
            FontDiagnosticData(observedValue = glyphId, limit = glyphLimit.toLong()),
        )

    private data class SelectedSubtable(
        val priority: Int,
        val offset: Long,
        val format: Int,
        /** Validated half-open byte range `[start, end)` of the subtable within the source cmap table. */
        val start: Int,
        val end: Int,
        /** True for the Microsoft Symbol record: Latin-1 characters are also looked up at U+F0xx. */
        val symbolFallback: Boolean,
        /** True for Macintosh Roman (platform 1, encoding 0) fallback subtables. */
        val macRoman: Boolean = false,
    ) : Comparable<SelectedSubtable> {
        override fun compareTo(other: SelectedSubtable): Int =
            compareValuesBy(this, other, SelectedSubtable::priority, SelectedSubtable::offset)

        /** Copies the validated subtable range out of [cmapTable]; invoked once, only for the winner. */
        fun copyBytes(cmapTable: ByteArray): ByteArray = cmapTable.copyOfRange(start, end)
    }

}

/**
 * Immutable selected and validated Unicode `cmap` view for repeated lookups.
 *
 * Queries are deterministic, allocation-light binary searches over the
 * decoded mapping and are safe to perform concurrently.
 */
internal class UnicodeCmapLookup internal constructor(
    private val mapping: CmapMapping,
    private val variationMapping: VariationCmapMapping?,
    private val symbolFallback: Boolean = false,
) {
    /** Resolves one Unicode scalar value without rescanning or revalidating the `cmap` table. */
    internal fun resolveGlyphId(codePoint: Int): FontOperationResult<GlyphLookupResult> {
        if (!codePoint.isUnicodeScalar()) {
            return failure(FontError.InvalidFontData("Code point is outside the Unicode scalar range.", CMAP_LOCATION))
        }
        val glyphId = baseGlyphIdFor(codePoint)
        return if (glyphId == 0) {
            FontOperationResult.Success(
                GlyphLookupResult(GlyphId(0)),
                listOf(glyphNotFoundDiagnostic(codePoint)),
            )
        } else {
            FontOperationResult.Success(GlyphLookupResult(GlyphId(glyphId)))
        }
    }

    /** Resolves a batch of Unicode scalar values into raw glyph IDs without per-glyph result allocation. */
    internal fun resolveGlyphIds(codePoints: IntArray): FontOperationResult<IntArray> {
        if (codePoints.isEmpty()) return FontOperationResult.Success(IntArray(0))
        val out = IntArray(codePoints.size)
        for (index in codePoints.indices) {
            val codePoint = codePoints[index]
            if (!codePoint.isUnicodeScalar()) {
                return failure(FontError.InvalidFontData("Code point is outside the Unicode scalar range.", CMAP_LOCATION))
            }
            out[index] = baseGlyphIdFor(codePoint)
        }
        return FontOperationResult.Success(out)
    }

    /** Resolves one declared base-and-selector pair without rescanning the validated `cmap`. */
    internal fun resolveGlyphId(codePoint: Int, variationSelector: Int): FontOperationResult<GlyphLookupResult> {
        if (!codePoint.isUnicodeScalar() || !variationSelector.isVariationSelector()) {
            return failure(FontError.InvalidFontData("Unicode variation sequence contains an invalid scalar.", CMAP_LOCATION))
        }
        val glyphId = variationMapping?.glyphIdFor(codePoint, variationSelector, baseGlyphIdFor(codePoint)) ?: 0
        return if (glyphId == 0) {
            FontOperationResult.Success(
                GlyphLookupResult(GlyphId(0)),
                listOf(variationSequenceNotFoundDiagnostic(codePoint, variationSelector)),
            )
        } else {
            FontOperationResult.Success(GlyphLookupResult(GlyphId(glyphId)))
        }
    }

    /**
     * Glyph of [codePoint] in the selected mapping. On a Microsoft Symbol mapping, a Latin-1
     * character (U+0000–U+00FF) that the mapping does not hold is looked up once more at
     * U+F0xx, where symbol fonts publish it.
     */
    private fun baseGlyphIdFor(codePoint: Int): Int {
        val glyphId = mapping.glyphIdFor(codePoint)
        if (glyphId != 0 || !symbolFallback || codePoint > SYMBOL_FALLBACK_LAST_CODE_POINT) return glyphId
        return mapping.glyphIdFor(codePoint + SYMBOL_PRIVATE_USE_OFFSET)
    }

    /**
     * Sorted, merged inclusive ranges of the code points that resolve to a non-zero glyph. A range may
     * still hold surrogate code points; a caller that answers for scalar values filters them.
     */
    internal fun coveredRanges(): List<IntRange> {
        val ranges = mapping.coveredRanges()
        if (!symbolFallback) {
            return mergeCoveredRanges(ranges)
        }
        val withFallback = ArrayList<IntRange>(ranges.size * 2)
        withFallback += ranges
        // Latin-1 characters also resolve through U+F0xx, where symbol fonts publish them.
        for (range in ranges) {
            val first = maxOf(range.first, SYMBOL_PRIVATE_USE_OFFSET)
            val last = minOf(range.last, SYMBOL_PRIVATE_USE_OFFSET + SYMBOL_FALLBACK_LAST_CODE_POINT)
            if (first <= last) withFallback += (first - SYMBOL_PRIVATE_USE_OFFSET)..(last - SYMBOL_PRIVATE_USE_OFFSET)
        }
        return mergeCoveredRanges(withFallback)
    }
}

internal interface CmapMapping {
    fun glyphIdFor(codePoint: Int): Int

    /** Maximal inclusive ranges of code points this mapping resolves to a non-zero glyph, unsorted. */
    fun coveredRanges(): List<IntRange>
}

private class Format4Mapping(
    private val segments: List<Format4Segment>,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        if (codePoint > 0xFFFF) return 0
        var low = 0
        var high = segments.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val segment = segments[middle]
            when {
                codePoint < segment.startCode -> high = middle - 1
                codePoint > segment.endCode -> low = middle + 1
                else -> return segment.glyphIdFor(codePoint)
            }
        }
        return 0
    }

    override fun coveredRanges(): List<IntRange> = segments.flatMap { it.coveredRanges() }
}

private data class Format4Segment(
    val startCode: Int,
    val endCode: Int,
    val idDelta: Int,
    private val glyphIds: IntArray?,
) {
    fun glyphIdFor(codePoint: Int): Int =
        glyphIds?.get(codePoint - startCode) ?: mapWithDelta(codePoint, idDelta)

    fun coveredRanges(): List<IntRange> {
        val glyphIds = glyphIds
        if (glyphIds != null) {
            val ranges = ArrayList<IntRange>()
            var index = 0
            while (index < glyphIds.size) {
                if (glyphIds[index] == 0) {
                    index++
                    continue
                }
                val first = index
                while (index < glyphIds.size && glyphIds[index] != 0) index++
                ranges += (startCode + first)..(startCode + index - 1)
            }
            return ranges
        }
        // Without a glyph array the glyph is (codePoint + idDelta) mod 65536: it is zero for exactly
        // one code point of the whole plane, which only matters when the segment addresses it.
        val unmapped = (-idDelta) and 0xFFFF
        if (unmapped !in startCode..endCode) return listOf(startCode..endCode)
        // A face with 65536 glyphs may publish that code point anywhere inside the segment.
        return listOfNotNull(
            (startCode until unmapped).takeIf { startCode < unmapped },
            ((unmapped + 1)..endCode).takeIf { unmapped < endCode },
        )
    }
}

private class Format0MacRomanMapping(
    private val glyphIds: IntArray,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        val macByte = unicodeToMacRomanByte(codePoint)
        return if (macByte in glyphIds.indices) glyphIds[macByte] else 0
    }

    // Macintosh Roman has no Unicode index to walk, so its single Basic Multilingual Plane page is scanned.
    override fun coveredRanges(): List<IntRange> = scanCoveredRanges(0, 0xFFFF)
}

private class Format6Mapping(
    private val firstCode: Int,
    private val glyphIds: IntArray,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        if (codePoint > 0xFFFF) return 0
        val index = codePoint - firstCode
        return if (index in glyphIds.indices) glyphIds[index] else 0
    }

    override fun coveredRanges(): List<IntRange> = scanCoveredRanges(firstCode, firstCode + glyphIds.size - 1)
}

private class MacRomanAdapterMapping(
    private val delegate: CmapMapping,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        val macByte = unicodeToMacRomanByte(codePoint)
        return if (macByte >= 0) delegate.glyphIdFor(macByte) else 0
    }

    override fun coveredRanges(): List<IntRange> = scanCoveredRanges(0, 0xFFFF)
}

private data class Format13Group(
    val startCharCode: Long,
    val endCharCode: Long,
    val glyphId: Int,
)

private class Format13Mapping(
    private val groups: List<Format13Group>,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        val target = codePoint.toLong()
        var low = 0
        var high = groups.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val group = groups[middle]
            when {
                target < group.startCharCode -> high = middle - 1
                target > group.endCharCode -> low = middle + 1
                else -> return group.glyphId
            }
        }
        return 0
    }

    override fun coveredRanges(): List<IntRange> =
        groups.filter { it.glyphId != 0 }.map { it.startCharCode.toInt()..it.endCharCode.toInt() }
}

private class Format12Mapping(
    private val groups: List<Format12Group>,
) : CmapMapping {
    override fun glyphIdFor(codePoint: Int): Int {
        val value = codePoint.toLong()
        var low = 0
        var high = groups.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val group = groups[middle]
            when {
                value < group.startCharCode -> high = middle - 1
                value > group.endCharCode -> low = middle + 1
                else -> return (group.startGlyphId + value - group.startCharCode).toInt()
            }
        }
        return 0
    }

    override fun coveredRanges(): List<IntRange> = groups.mapNotNull { group ->
        // A consecutive glyph run meets glyph zero only when the group starts on it.
        when {
            group.startGlyphId != 0L -> group.startCharCode.toInt()..group.endCharCode.toInt()
            group.startCharCode < group.endCharCode -> (group.startCharCode + 1L).toInt()..group.endCharCode.toInt()
            else -> null
        }
    }
}

private data class Format12Group(
    val startCharCode: Long,
    val endCharCode: Long,
    val startGlyphId: Long,
)

internal class VariationCmapMapping(
    private val selectors: Map<Int, VariationSelectorMapping>,
) {
    fun glyphIdFor(codePoint: Int, variationSelector: Int, baseGlyphId: Int): Int =
        selectors[variationSelector]?.glyphIdFor(codePoint, baseGlyphId) ?: 0
}

internal class VariationSelectorMapping(
    private val defaultRanges: List<DefaultVariationRange>,
    private val nonDefaultMappings: List<NonDefaultVariationMapping>,
) {
    fun glyphIdFor(codePoint: Int, baseGlyphId: Int): Int =
        nonDefaultGlyphId(codePoint) ?: if (isDefault(codePoint)) baseGlyphId else 0

    private fun nonDefaultGlyphId(codePoint: Int): Int? {
        var low = 0
        var high = nonDefaultMappings.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val mapping = nonDefaultMappings[middle]
            when {
                codePoint < mapping.codePoint -> high = middle - 1
                codePoint > mapping.codePoint -> low = middle + 1
                else -> return mapping.glyphId
            }
        }
        return null
    }

    private fun isDefault(codePoint: Int): Boolean {
        var low = 0
        var high = defaultRanges.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val range = defaultRanges[middle]
            when {
                codePoint < range.start -> high = middle - 1
                codePoint > range.end -> low = middle + 1
                else -> return true
            }
        }
        return false
    }
}

internal data class DefaultVariationRange(
    val start: Int,
    val end: Int,
)

internal data class NonDefaultVariationMapping(
    val codePoint: Int,
    val glyphId: Int,
)

/** Result of resolving a Unicode code point through a validated `cmap` table. */
internal data class GlyphLookupResult(
    /** Resolved glyph identifier; zero denotes the missing-glyph glyph. */
    public val glyphId: GlyphId,
)

private val CMAP_LOCATION: FontDiagnosticLocation = FontDiagnosticLocation.Table("cmap")

private const val MAX_GLYPH_ID_EXCLUSIVE = 0x10000
private const val SYMBOL_PRIVATE_USE_OFFSET = 0xF000
private const val SYMBOL_FALLBACK_LAST_CODE_POINT = 0xFF
private const val FORMAT_14_HEADER_BYTES = 10L
private const val FORMAT_14_SELECTOR_RECORD_BYTES = 11L
private const val FORMAT_14_DEFAULT_RANGE_BYTES = 4L
private const val FORMAT_14_NON_DEFAULT_MAPPING_BYTES = 5L

private fun mapWithDelta(baseValue: Int, idDelta: Int): Int = (baseValue + idDelta) and 0xFFFF

/** Collects the maximal runs of [first]..[last] that this mapping resolves to a non-zero glyph. */
private fun CmapMapping.scanCoveredRanges(first: Int, last: Int): List<IntRange> {
    val ranges = ArrayList<IntRange>()
    var start = -1
    for (codePoint in first..last) {
        if (glyphIdFor(codePoint) != 0) {
            if (start < 0) start = codePoint
        } else if (start >= 0) {
            ranges += start..(codePoint - 1)
            start = -1
        }
    }
    if (start >= 0) ranges += start..last
    return ranges
}

/** Sorts inclusive ranges and merges the ones that overlap or touch. */
private fun mergeCoveredRanges(ranges: List<IntRange>): List<IntRange> {
    // Every range may be empty: a valid mapping can draw nothing but its terminal sentinel.
    val sorted = ranges.filter { !it.isEmpty() }.sortedBy { it.first }
    if (sorted.isEmpty()) return emptyList()
    val merged = ArrayList<IntRange>(sorted.size)
    var first = sorted.first().first
    var last = sorted.first().last
    for (range in sorted.drop(1)) {
        if (range.first <= last + 1) {
            last = maxOf(last, range.last)
        } else {
            merged += first..last
            first = range.first
            last = range.last
        }
    }
    merged += first..last
    return merged
}

private fun Int.isUnicodeScalar(): Boolean = this in 0..0x10FFFF && this !in 0xD800..0xDFFF

private fun Int.isVariationSelector(): Boolean = this in 0xFE00..0xFE0F || this in 0xE0100..0xE01EF

private fun readUInt24(bytes: ByteArray, offset: Int): Int? =
    if (offset < 0 || offset > bytes.size - 3) {
        null
    } else {
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)
    }

private fun glyphNotFoundDiagnostic(codePoint: Int): FontDiagnostic =
    FontDiagnostic(
        code = "font.cmap.glyph-not-found",
        severity = FontDiagnosticSeverity.INFO,
        location = CMAP_LOCATION,
        message = "No glyph mapping exists for U+${codePoint.toString(16).uppercase().padStart(4, '0')}.",
    )

private fun variationSequenceNotFoundDiagnostic(codePoint: Int, variationSelector: Int): FontDiagnostic =
    FontDiagnostic(
        code = "font.cmap.variation-sequence-not-found",
        severity = FontDiagnosticSeverity.INFO,
        location = CMAP_LOCATION,
        message = "No variation mapping exists for U+${codePoint.toString(16).uppercase().padStart(4, '0')} U+${variationSelector.toString(16).uppercase().padStart(4, '0')}.",
    )

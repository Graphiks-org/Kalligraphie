@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontDiagnosticData
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontFaceCapabilities
import org.graphiks.kalligraphie.api.FontFaceMetadata
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontOperationResult.Cancelled
import org.graphiks.kalligraphie.api.FontOperationResult.Failure
import org.graphiks.kalligraphie.api.FontOperationResult.Success
import org.graphiks.kalligraphie.api.KalligraphieInternalApi
import org.graphiks.kalligraphie.api.immutableListSnapshot
import org.graphiks.kalligraphie.api.toDiagnostic

/** Bounded random-access reader used to probe SFNT/TTC headers without reading whole font files. */
@KalligraphieInternalApi
public interface RandomAccessFontBytes {
    /** Total length of the backing font source in bytes. */
    public val sizeInBytes: Long

    /**
     * Reads exactly [length] bytes starting at [offset], or returns `null` when the range leaves
     * the source or cannot be read. Implementations return a caller-owned array and never mutate it
     * afterwards.
     */
    public fun readAt(offset: Long, length: Int): ByteArray?
}

/**
 * Header-only metadata of one face inside a font file or collection.
 *
 * The face was accepted by the same offset-table and metadata validation as the byte-backed
 * [SfntReader], so a reader that later loads the complete source accepts it too and derives the
 * same [metadata]. [capabilities] only reports the routes the table directory declares; the
 * structural checks that gate materialization run once the source is loaded.
 */
@KalligraphieInternalApi
public data class ProbedFontFace(
    /** Zero-based face index inside its source, `0` for a standalone font. */
    public val faceIndex: Int,
    /** Face metadata read from `head`, `maxp`, `name` and `OS/2`. */
    public val metadata: FontFaceMetadata,
    /** Routes declared through the table directory, without structural validation. */
    public val capabilities: FontFaceCapabilities,
    /** `meta` `dlng` script/language tags, empty when the table is absent or unusable. */
    public val designLanguages: List<String>,
    /** `meta` `slng` script/language tags, empty when the table is absent or unusable. */
    public val supportedLanguages: List<String>,
    /** Validated table locations, absolute in the backing source. */
    public val tableRecords: Map<String, TableRecord>,
)

/**
 * Header-only SFNT/TTC prober.
 *
 * The probe reads offset tables, table directories and the small metadata tables (`head`, `maxp`,
 * `name`, `OS/2`, `meta`) through a [RandomAccessFontBytes], so a directory catalog can index
 * hundreds of system fonts without retaining their glyph, bitmap or colour tables. It delegates
 * every validation decision to [SfntReader.readMetadataThrough] and to the collection header and
 * face-directory stages of [TrueTypeCollectionReader]: the probe therefore accepts exactly the
 * faces the byte-backed readers accept, and reports identical metadata for them. Only standalone
 * SFNT fonts and `ttcf` collections are recognized; WOFF/WOFF2 containers, Type 1 and resource-fork
 * fonts are reported as unsupported containers.
 */
@KalligraphieInternalApi
public object SfntHeaderProbe {
    /** Largest metadata table the probe reads; a larger declared table is reported unreadable. */
    private const val MAX_METADATA_TABLE_BYTES: Long = 1L * 1024L * 1024L
    /** Largest `meta` table the probe inspects; a larger one is ignored rather than rejected. */
    private const val MAX_META_TABLE_BYTES: Long = 64L * 1024L
    private val SUPPORTED_COLLECTION_VERSIONS = setOf(0x00010000u, 0x00020000u)

    /** Probes every face of the in-memory [source]; see [probe] for the acceptance rules. */
    public fun probe(source: ByteArray, maxFaces: Int = 256): FontOperationResult<List<ProbedFontFace>> =
        probe(
            object : RandomAccessFontBytes {
                override val sizeInBytes: Long = source.size.toLong()
                override fun readAt(offset: Long, length: Int): ByteArray? {
                    val end = checkedRangeEnd(offset, length.toLong(), source.size) ?: return null
                    return source.copyOfRange(offset.toInt(), end)
                }
            },
            maxFaces,
        )

    /**
     * Probes all faces of a standalone SFNT font or `ttcf` collection held by [reader].
     *
     * A standalone font fails as a whole. In a collection, an invalid header, an unsafe face
     * directory range or more than [maxFaces] faces rejects the whole source, exactly as the
     * byte-backed reader does; a safely addressed face whose metadata is invalid is skipped while
     * its siblings keep their original indices. The result fails when no face remains.
     */
    public fun probe(
        reader: RandomAccessFontBytes,
        maxFaces: Int = 256,
    ): FontOperationResult<List<ProbedFontFace>> {
        require(maxFaces > 0) { "maxFaces must be positive." }
        val size = reader.sizeInBytes
        if (size < 12L || size > Int.MAX_VALUE.toLong()) return invalid("Font source size cannot be probed.")
        val sourceSize = size.toInt()
        val header = reader.readAt(0L, 12) ?: return invalid("Font header is unreadable.")
        if (header.decodeAsciiTag(0) != "ttcf") {
            return when (val face = probeFace(reader, header, directoryOffset = 0L, faceIndex = 0, sourceSize)) {
                is Success -> Success(listOf(face.value))
                is Failure -> face
                is Cancelled -> face
            }
        }

        // The header decides before the face budget, as in the byte-backed reader, so an unsupported
        // version or an offset array beyond the source keeps its own typed failure.
        if (readUInt32(header, 4) !in SUPPORTED_COLLECTION_VERSIONS) return collectionHeaderFailure(header, size)
        val count = readUInt32(header, 8)?.toLong() ?: return invalid("Collection face count is unreadable.")
        val headerLength = 12L + 4L * count + if (readUInt32(header, 4) == 0x00020000u) 12L else 0L
        if (headerLength > size) return collectionHeaderFailure(header, size)
        if (count > maxFaces.toLong()) return limitExceeded(count, maxFaces)
        val collectionHeader = reader.readAt(0L, headerLength.toInt()) ?: return invalid("Collection header is unreadable.")
        val collection = when (val result = TrueTypeCollectionReader.validateHeader(collectionHeader, size)) {
            is Success -> result.value
            is Failure -> return result
            is Cancelled -> return result
        }

        val faces = ArrayList<ProbedFontFace>(minOf(count.toInt(), 64))
        var firstFailure: Failure? = null
        repeat(count.toInt()) { index ->
            val directory = when (val result = faceDirectory(reader, collectionHeader, collection, index, size)) {
                is Success -> result.value
                is Failure -> return result
                is Cancelled -> return result
            }
            when (val face = probeFace(reader, directory.second, directory.first, index, sourceSize)) {
                is Success -> faces += face.value
                is Failure -> if (firstFailure == null) firstFailure = face
                is Cancelled -> return face
            }
        }
        return when {
            faces.isNotEmpty() -> Success(faces.immutableListSnapshot())
            firstFailure != null -> firstFailure
            else -> invalid("No supported face found in collection.")
        }
    }

    private fun faceDirectory(
        reader: RandomAccessFontBytes,
        collectionHeader: ByteArray,
        collection: TrueTypeCollectionReader.CollectionHeader,
        index: Int,
        size: Long,
    ): FontOperationResult<Pair<Long, ByteArray>> {
        val offset = readUInt32(collectionHeader, 12 + 4 * index)?.toLong()
            ?: return invalid("Collection face offset is unreadable.")
        val faceHeader = if (offset >= collection.completeHeaderEnd && offset + 12L <= size) reader.readAt(offset, 12) else null
        val tableCount = faceHeader?.let { readUInt16(it, 4)?.toInt() }
        return when (val result = TrueTypeCollectionReader.validateFaceDirectoryOffset(collectionHeader, collection, index, tableCount, size)) {
            is Success -> Success(offset to checkNotNull(faceHeader))
            is Failure -> result
            is Cancelled -> result
        }
    }

    private fun probeFace(
        reader: RandomAccessFontBytes,
        faceHeader: ByteArray,
        directoryOffset: Long,
        faceIndex: Int,
        sourceSize: Int,
    ): FontOperationResult<ProbedFontFace> {
        // The offset table decides before anything else is read, exactly as it does for the
        // byte-backed reader; an unreadable or truncated directory is reported through the same stage.
        if (!isSfntOffsetTable(faceHeader)) return headerFailure(faceHeader, sourceSize.toLong())
        val tableCount = readUInt16(faceHeader, 4)?.toInt() ?: return invalid("SFNT table count is unreadable.")
        val directory = reader.readAt(directoryOffset + 12L, tableCount * 16) ?: return headerFailure(faceHeader, sourceSize.toLong())
        var unreadable: String? = null
        val outcome = SfntReader.readMetadataThrough(faceHeader + directory, 0, sourceSize) { record ->
            val bytes = if (record.length > MAX_METADATA_TABLE_BYTES) null else reader.readAt(record.offset, record.length.toInt())
            if (bytes == null) unreadable = record.tag
            bytes
        }
        // The byte-backed reader never sees an unreadable metadata table once ranges are validated,
        // so an unreadable one here fails the probe the same way whatever table it is, rather than
        // silently changing the metadata or borrowing that table's own truncation failure.
        if (unreadable != null) return limitExceeded("Metadata table '$unreadable' cannot be read by the header probe.")
        val parsed = when (outcome) {
            is Success -> outcome.value
            is Failure -> return outcome
            is Cancelled -> return outcome
        }
        val languages = parsed.tableRecords["meta"]?.let { record ->
            if (record.length > MAX_META_TABLE_BYTES) {
                null
            } else {
                reader.readAt(record.offset, record.length.toInt())?.let { bytes -> (MetaReader.read(bytes) as? Success)?.value }
            }
        } ?: MetaLanguageData.empty
        return Success(
            ProbedFontFace(
                faceIndex = faceIndex,
                metadata = parsed.metadata,
                capabilities = declaredCapabilities(parsed.tableRecords, parsed.flavor),
                designLanguages = languages.designLanguages,
                supportedLanguages = languages.supportedLanguages,
                tableRecords = parsed.tableRecords,
            ),
        )
    }

    /** Routes the validated table directory declares, without reading or structurally checking them. */
    private fun declaredCapabilities(records: Map<String, TableRecord>, flavor: FontFlavor): FontFaceCapabilities {
        fun declares(vararg tags: String): Boolean = tags.all { tag -> records[tag]?.let { it.length > 0L } == true }
        val outline = when (flavor) {
            FontFlavor.TRUETYPE -> declares("glyf", "loca")
            FontFlavor.CFF -> declares("CFF ")
            FontFlavor.CFF2 -> declares("CFF2")
        }
        return FontFaceCapabilities(
            characterMapping = true,
            shaping = true,
            outline = outline,
            paintGraph = declares("COLR", "CPAL") || declares("SVG "),
            bitmap = declares("sbix") || declares("CBLC", "CBDT") || declares("EBLC", "EBDT"),
        )
    }

    /** The failure the shared collection stage reports for a header it rejects. */
    private fun collectionHeaderFailure(header: ByteArray, size: Long): Failure = when (
        val result = TrueTypeCollectionReader.validateHeader(header, size)
    ) {
        is Failure -> result
        // Unreachable with the first twelve bytes alone: the stage rejects the header first.
        else -> invalid("Collection header is unreadable.")
    }

    /** The failure the shared offset-table stage reports for a header whose directory cannot be read. */
    private fun headerFailure(offsetTable: ByteArray, sourceSize: Long): Failure = when (
        val result = SfntReader.readMetadataThrough(offsetTable, 0, sourceSize.toInt()) { null }
    ) {
        is Failure -> result
        // Unreachable with a header alone: the stage rejects the container or the directory first.
        else -> invalid("SFNT header is unreadable.")
    }

    private fun isSfntOffsetTable(offsetTable: ByteArray): Boolean {
        val tag = offsetTable.decodeAsciiTag(0)
        return readUInt32(offsetTable, 0) == 0x00010000u || tag == "true" || tag == "OTTO"
    }

    private fun limitExceeded(message: String): Failure =
        failure(FontError.ResourceLimitExceeded(message, FontDiagnosticLocation.Source))

    private fun limitExceeded(observed: Long, limit: Int): Failure {
        val error = FontError.ResourceLimitExceeded(
            "Collection does not fit the remaining face examination budget.",
            FontDiagnosticLocation.Source,
        )
        return Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(observedValue = observed, limit = limit.toLong()))))
    }

    private fun invalid(message: String): Failure = failure(FontError.InvalidFontData(message, FontDiagnosticLocation.Source))

    private fun failure(error: FontError): Failure = Failure(error, listOf(error.toDiagnostic()))
}

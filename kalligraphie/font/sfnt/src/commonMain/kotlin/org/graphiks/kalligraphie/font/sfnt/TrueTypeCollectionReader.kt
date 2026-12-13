@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.*

/** @suppress Assembly record preserving an original collection index, including rejected faces. */
@KalligraphieInternalApi
public data class TrueTypeCollectionFace(public val faceIndex: Int, public val metadata: FontOperationResult<ParsedTrueTypeFont>)

/** @suppress Bounded collection addressing reusing the standalone TrueType metadata validator. */
@KalligraphieInternalApi
public object TrueTypeCollectionReader {
    /** @suppress Validated `ttcf` header bounds shared by both readers. */
    internal data class CollectionHeader(val count: Long, val completeHeaderEnd: Long)

    private fun validateHeader(bytes: ByteArray): FontOperationResult<CollectionHeader> = validateHeader(bytes, bytes.size.toLong())

    /**
     * Validates the `ttcf` header held in [header] against a source of [sourceSize] bytes.
     * Byte-backed and header-only (random-access) readers share this stage, so both reject the
     * same collections: a header is accepted only when it carries at least the bytes its own
     * offset array (and version 2 `DSIG` record) addresses.
     */
    internal fun validateHeader(header: ByteArray, sourceSize: Long): FontOperationResult<CollectionHeader> {
        fun invalid(message: String): FontOperationResult.Failure {
            val error = FontError.InvalidFontData(message)
            return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
        }
        if (header.size < 12 || header.decodeAsciiTag(0) != "ttcf") return invalid("Collection header is truncated or invalid.")
        val version = readUInt32(header, 4)
        if (version != 0x00010000u && version != 0x00020000u) {
            val error = FontError.UnsupportedContainer("Unsupported collection version.")
            return FontOperationResult.Failure(error, listOf(error.toDiagnostic()))
        }
        val count = readUInt32(header, 8)!!.toLong()
        val headerEnd = 12L + 4L * count
        val completeHeaderEnd = headerEnd + if (version == 0x00020000u) 12L else 0L
        if (count == 0L || completeHeaderEnd > sourceSize || completeHeaderEnd > header.size.toLong()) {
            return invalid("Collection offset array exceeds source length.")
        }
        if (version == 0x00020000u) {
            val position = headerEnd.toInt()
            val tag = readUInt32(header, position)!!
            val length = readUInt32(header, position + 4)!!.toLong()
            val offset = readUInt32(header, position + 8)!!.toLong()
            if (tag == 0u) {
                if (length != 0L || offset != 0L) return invalid("Absent collection DSIG has nonzero fields.")
            } else if (tag != 0x44534947u || length == 0L || offset < completeHeaderEnd || offset + length > sourceSize) {
                return invalid("Collection DSIG range is invalid.")
            }
        }
        return FontOperationResult.Success(CollectionHeader(count, completeHeaderEnd))
    }

    private fun validateFaceDirectoryOffset(bytes: ByteArray, header: CollectionHeader, index: Int): FontOperationResult<Int> {
        val offset = readUInt32(bytes, 12 + 4 * index)!!.toLong()
        return validateFaceDirectoryOffset(bytes, header, index, readUInt16(bytes, offset.toInt() + 4)?.toInt(), bytes.size.toLong())
    }

    /**
     * Validates the bounds of face [index]'s offset table and table directory. [collectionHeader]
     * holds the validated `ttcf` header and [tableCount] is that face's table count, or `null` when
     * its offset table cannot be read although it is addressed in bounds. Byte-backed and
     * header-only readers share this stage, so an unsafe directory range rejects the whole
     * collection for both; a safely addressed face keeps its own individual metadata result.
     */
    internal fun validateFaceDirectoryOffset(
        collectionHeader: ByteArray,
        collection: CollectionHeader,
        index: Int,
        tableCount: Int?,
        sourceSize: Long,
    ): FontOperationResult<Int> {
        val offset = readUInt32(collectionHeader, 12 + 4 * index)!!.toLong()
        if (offset < collection.completeHeaderEnd || offset + 12L > sourceSize || tableCount == null) {
            val error = FontError.OutOfBounds("Collection face directory is out of bounds.", FontDiagnosticLocation.Face(index))
            return FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(offset = offset, length = 12L, observedValue = offset + 12L, limit = sourceSize))))
        }
        val directoryLength = tableCount.toLong() * 16L
        if (offset + 12L + directoryLength > sourceSize) {
            val error = FontError.OutOfBounds("Collection face directory exceeds source length.", FontDiagnosticLocation.Face(index))
            return FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(offset = offset + 12L, length = directoryLength, observedValue = offset + 12L + directoryLength, limit = sourceSize))))
        }
        return FontOperationResult.Success(offset.toInt())
    }

    /**
     * Validates the header before examining bounded directories. Unsafe directory ranges are
     * source-fatal; safely addressed metadata failures remain individual face results.
     * Collections exceeding [maxFaces] are rejected whole before any face directory is examined;
     * a partially examined original container is never returned.
     * [onFaceExamined] accounts every attempted directory, including source-fatal rejection.
     */
    public fun readMetadata(source: FontSource, maxFaces: Int, cancellationToken: CancellationToken = CancellationToken.none, onFaceExamined: () -> Unit = {}): FontOperationResult<List<TrueTypeCollectionFace>> {
        require(maxFaces > 0)
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        return source.withInternalBytes { bytes ->
            val header = when (val result = validateHeader(bytes)) {
                is FontOperationResult.Success -> result.value
                is FontOperationResult.Failure -> return@withInternalBytes result
                is FontOperationResult.Cancelled -> return@withInternalBytes result
            }
            if (header.count > maxFaces.toLong()) {
                val error = FontError.ResourceLimitExceeded("Collection does not fit the remaining face examination budget.", FontDiagnosticLocation.Source)
                return@withInternalBytes FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(observedValue = header.count, limit = maxFaces.toLong()))))
            }
            val faces = mutableListOf<TrueTypeCollectionFace>()
            repeat(header.count.toInt()) { index ->
                if (cancellationToken.isCancellationRequested()) return@withInternalBytes FontOperationResult.Cancelled()
                onFaceExamined()
                val directoryOffset = when (val offsetResult = validateFaceDirectoryOffset(bytes, header, index)) {
                    is FontOperationResult.Success -> offsetResult.value
                    is FontOperationResult.Failure -> return@withInternalBytes offsetResult
                    is FontOperationResult.Cancelled -> return@withInternalBytes offsetResult
                }
                val parsed = SfntReader.readMetadataAt(bytes, directoryOffset)
                faces += TrueTypeCollectionFace(index, parsed)
            }
            FontOperationResult.Success(faces)
        }
    }

    /**
     * Reads metadata for a single [faceIndex] inside a TrueType/OpenType collection without
     * parsing sibling face directories.
     */
    public fun readFaceMetadata(source: FontSource, faceIndex: Int, cancellationToken: CancellationToken = CancellationToken.none): FontOperationResult<ParsedTrueTypeFont> {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        if (faceIndex < 0) {
            val error = FontError.InvalidFontData("Collection face index must be non-negative.", FontDiagnosticLocation.Source)
            return FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(observedValue = faceIndex.toLong()))))
        }
        return source.withInternalBytes { bytes ->
            val header = when (val result = validateHeader(bytes)) {
                is FontOperationResult.Success -> result.value
                is FontOperationResult.Failure -> return@withInternalBytes result
                is FontOperationResult.Cancelled -> return@withInternalBytes result
            }
            if (faceIndex.toLong() >= header.count) {
                val error = FontError.OutOfBounds("Collection face index exceeds face count.", FontDiagnosticLocation.Face(faceIndex))
                return@withInternalBytes FontOperationResult.Failure(error, listOf(error.toDiagnostic(FontDiagnosticData(observedValue = faceIndex.toLong(), limit = header.count))))
            }
            val directoryOffset = when (val offsetResult = validateFaceDirectoryOffset(bytes, header, faceIndex)) {
                is FontOperationResult.Success -> offsetResult.value
                is FontOperationResult.Failure -> return@withInternalBytes offsetResult
                is FontOperationResult.Cancelled -> return@withInternalBytes offsetResult
            }
            SfntReader.readMetadataAt(bytes, directoryOffset)
        }
    }
}

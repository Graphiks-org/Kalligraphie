package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphLimits
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.assertIs

/**
 * Support shared by the reader-level test classes of the SVG-in-OpenType subset: table bytes, a profile with every
 * knob the subset needs, and the typed unwrapping of a reader result.
 */

/** An `SVG ` table (version 0) holding one document record for [firstGlyphId]..[lastGlyphId]. */
internal fun svgTestTable(
    document: String,
    firstGlyphId: Int = 1,
    lastGlyphId: Int = 1,
): ByteArray {
    val documentBytes = document.encodeToByteArray()
    val documentListOffset = 10
    val documentOffset = 14
    return ByteArray(documentListOffset + documentOffset + documentBytes.size).also { table ->
        table.writeUInt32(2, documentListOffset.toUInt())
        table.writeUInt16(documentListOffset, 1)
        val record = documentListOffset + 2
        table.writeUInt16(record, firstGlyphId)
        table.writeUInt16(record + 2, lastGlyphId)
        table.writeUInt32(record + 4, documentOffset.toUInt())
        table.writeUInt32(record + 8, documentBytes.size.toUInt())
        documentBytes.copyInto(table, destinationOffset = documentListOffset + documentOffset)
    }
}

/** Private to this file: six sibling test files declare their own writers of these names. */
private fun ByteArray.writeUInt16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

private fun ByteArray.writeUInt32(offset: Int, value: UInt) {
    this[offset] = (value shr 24).toByte()
    this[offset + 1] = (value shr 16).toByte()
    this[offset + 2] = (value shr 8).toByte()
    this[offset + 3] = value.toByte()
}

/** An `SVG ` table whose two records (glyphs 1 and 2) point at the same document bytes. */
internal fun svgOverlappingTestTable(document: String): ByteArray {
    val documentBytes = document.encodeToByteArray()
    val documentListOffset = 10
    val documentOffset = 26
    return ByteArray(documentListOffset + documentOffset + documentBytes.size).also { table ->
        table.writeUInt32(2, documentListOffset.toUInt())
        table.writeUInt16(documentListOffset, 2)
        repeat(2) { index ->
            val record = documentListOffset + 2 + index * 12
            table.writeUInt16(record, index + 1)
            table.writeUInt16(record + 2, index + 1)
            table.writeUInt32(record + 4, documentOffset.toUInt())
            table.writeUInt32(record + 8, documentBytes.size.toUInt())
        }
        documentBytes.copyInto(table, destinationOffset = documentListOffset + documentOffset)
    }
}

/** The value of a successful reader result; any other outcome fails the test with the result printed. */
internal fun <T> svgSuccess(result: FontOperationResult<T>): T =
    assertIs<FontOperationResult.Success<T>>(result, result.toString()).value

/** The error of a failed reader result; a success or a cancellation fails the test with the result printed. */
internal fun svgFailure(result: FontOperationResult<*>): FontError =
    assertIs<FontOperationResult.Failure>(result, result.toString()).error

/**
 * A profile for one small document: [nodeKinds] accepted, the given limits, and an outline profile large enough for
 * the paths of the subset.
 */
internal fun svgTestProfile(
    schemaVersion: Int = 1,
    nodeKinds: List<GlyphPaintNodeKind> = listOf(GlyphPaintNodeKind.PATH),
    maxDepth: Int = 8,
    maxNodes: Int = 16,
    maxReferences: Int = 16,
    maxPaths: Int = 8,
    maxTransforms: Int = 0,
    maxSvgTransformOperations: Int = 16,
    maxPoints: Int = 256,
    maxContours: Int = 32,
    maxSvgTotalDecodedBytes: Int = 4_096,
): PaintGraphProfile = PaintGraphProfile(
    schemaVersion = schemaVersion,
    acceptedNodeKinds = nodeKinds,
    acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
    limits = PaintGraphLimits(
        maxNodes = maxNodes,
        maxReferences = maxReferences,
        maxDepth = maxDepth,
        maxSourceBytes = 4_096,
        maxPaths = maxPaths,
        maxSvgDocuments = 1,
        maxSvgTransformOperations = maxSvgTransformOperations,
        maxSvgTotalDecodedBytes = maxSvgTotalDecodedBytes,
        maxTransforms = maxTransforms,
    ),
    outlineProfile = OutlineProfile(
        maxBytes = 4_096,
        maxContours = maxContours,
        maxPoints = maxPoints,
        maxCompositeDepth = 1,
        maxCompositeComponents = 1,
    ),
)

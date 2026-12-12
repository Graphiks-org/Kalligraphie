@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TrueTypeCollectionReaderFaceTest {
    @Test
    fun readsSelectedFaceMetadataAcrossAllTargetsAndRejectsInvalidIndices() {
        val face0 = minimalCollectionFace("Alpha", "Regular")
        val face1 = minimalCollectionFace("Beta", "Bold")
        val ttcV1 = packTtc(listOf(face0, face1), v2 = false)
        val ttcV2 = packTtc(listOf(face0, face1), v2 = true)

        for (ttc in listOf(ttcV1, ttcV2)) {
            val source = FontSource(ttc, FontSourceProvenance("two-face.ttc"))
            val parsed0 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
                TrueTypeCollectionReader.readFaceMetadata(source, faceIndex = 0),
            ).value
            val parsed1 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
                TrueTypeCollectionReader.readFaceMetadata(source, faceIndex = 1),
            ).value
            assertEquals("Alpha", parsed0.metadata.familyName)
            assertEquals("Beta", parsed1.metadata.familyName)

            assertIs<FontError.InvalidFontData>(
                assertIs<FontOperationResult.Failure>(TrueTypeCollectionReader.readFaceMetadata(source, faceIndex = -1)).error,
            )
            assertIs<FontError.OutOfBounds>(
                assertIs<FontOperationResult.Failure>(TrueTypeCollectionReader.readFaceMetadata(source, faceIndex = 2)).error,
            )
            assertIs<FontOperationResult.Cancelled>(
                TrueTypeCollectionReader.readFaceMetadata(source, faceIndex = 0, cancellationToken = CancellationToken.cancelled),
            )
        }
    }

    @Test
    fun rejectsOutOfBoundsFaceDirectoryOffsetInReadFaceMetadata() {
        val ttc = packTtc(listOf(minimalCollectionFace("Alpha", "Regular")), v2 = false).also { b ->
            b[12] = 0x7F; b[13] = 0xFF.toByte(); b[14] = 0xFF.toByte(); b[15] = 0xFF.toByte()
        }
        val result = TrueTypeCollectionReader.readFaceMetadata(FontSource(ttc, FontSourceProvenance("corrupt.ttc")), faceIndex = 0)
        assertIs<FontError.OutOfBounds>(assertIs<FontOperationResult.Failure>(result).error)
    }
}

private fun minimalCollectionFace(family: String, style: String): ByteArray {
    val head = ByteArray(54).also { b ->
        b[18] = 8; b[19] = 0 // unitsPerEm = 2048
    }
    val maxp = ByteArray(32).also { b ->
        b[1] = 1; b[5] = 2 // version 1.0, numGlyphs = 2
    }
    val famUtf16 = utf16Be(family)
    val styUtf16 = utf16Be(style)
    val strStart = 6 + 2 * 12
    val name = ByteArray(strStart + famUtf16.size + styUtf16.size).also { b ->
        writeU16(b, 2, 2); writeU16(b, 4, strStart)
        writeU16(b, 6, 3); writeU16(b, 8, 1); writeU16(b, 10, 0x0409); writeU16(b, 12, 1); writeU16(b, 14, famUtf16.size); writeU16(b, 16, 0)
        writeU16(b, 18, 3); writeU16(b, 20, 1); writeU16(b, 22, 0x0409); writeU16(b, 24, 2); writeU16(b, 26, styUtf16.size); writeU16(b, 28, famUtf16.size)
        famUtf16.copyInto(b, strStart)
        styUtf16.copyInto(b, strStart + famUtf16.size)
    }
    val tables = linkedMapOf(
        "head" to head,
        "maxp" to maxp,
        "name" to name,
        "cmap" to byteArrayOf(0, 0, 0, 0),
        "hhea" to byteArrayOf(0, 0, 0, 0),
        "hmtx" to byteArrayOf(0, 0, 0, 0),
    )
    var off = 12 + tables.size * 16
    val offsets = LinkedHashMap<String, Int>()
    for ((k, v) in tables) { offsets[k] = off; off += (v.size + 3) and 3.inv() }
    val out = ByteArray(off)
    writeU32(out, 0, 0x00010000); writeU16(out, 4, tables.size)
    var cur = 12
    for ((k, v) in tables) {
        for (i in 0 until 4) out[cur + i] = k[i].code.toByte()
        writeU32(out, cur + 8, offsets.getValue(k))
        writeU32(out, cur + 12, v.size)
        v.copyInto(out, offsets.getValue(k))
        cur += 16
    }
    return out
}

private fun packTtc(faces: List<ByteArray>, v2: Boolean): ByteArray {
    val headerSize = 12 + faces.size * 4 + if (v2) 12 else 0
    val faceStarts = IntArray(faces.size)
    var total = headerSize
    for (i in faces.indices) {
        faceStarts[i] = total
        total += (faces[i].size + 3) and 3.inv()
    }
    val out = ByteArray(total)
    out[0] = 't'.code.toByte(); out[1] = 't'.code.toByte(); out[2] = 'c'.code.toByte(); out[3] = 'f'.code.toByte()
    writeU32(out, 4, if (v2) 0x00020000 else 0x00010000)
    writeU32(out, 8, faces.size)
    for (i in faces.indices) {
        val base = faceStarts[i]
        writeU32(out, 12 + i * 4, base)
        faces[i].copyInto(out, base)
        // Adjust table offsets inside each embedded SFNT directory to absolute TTC offsets.
        val numTables = ((out[base + 4].toInt() and 0xFF) shl 8) or (out[base + 5].toInt() and 0xFF)
        for (t in 0 until numTables) {
            val rec = base + 12 + t * 16
            val relOff = ((out[rec + 8].toInt() and 0xFF) shl 24) or ((out[rec + 9].toInt() and 0xFF) shl 16) or
                ((out[rec + 10].toInt() and 0xFF) shl 8) or (out[rec + 11].toInt() and 0xFF)
            writeU32(out, rec + 8, relOff + base)
        }
    }
    return out
}

private fun utf16Be(s: String): ByteArray = ByteArray(s.length * 2).also { out ->
    for (i in s.indices) {
        val c = s[i].code
        out[i * 2] = (c ushr 8).toByte()
        out[i * 2 + 1] = c.toByte()
    }
}
private fun writeU16(b: ByteArray, at: Int, v: Int) { b[at] = (v ushr 8).toByte(); b[at + 1] = v.toByte() }
private fun writeU32(b: ByteArray, at: Int, v: Int) {
    b[at] = (v ushr 24).toByte(); b[at + 1] = (v ushr 16).toByte()
    b[at + 2] = (v ushr 8).toByte(); b[at + 3] = v.toByte()
}

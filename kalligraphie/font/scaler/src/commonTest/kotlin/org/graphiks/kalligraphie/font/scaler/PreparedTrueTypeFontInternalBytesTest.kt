@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.scaler

import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.font.sfnt.ParsedTrueTypeFont
import org.graphiks.kalligraphie.font.sfnt.SfntReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertIs

class PreparedTrueTypeFontInternalBytesTest {
    @Test
    fun withInternalSourceBytesBorrowsExactBytesWhileCopySourceBytesRemainsIndependent() {
        val fontBytes = minimalValidFont()
        val source = FontSource(fontBytes, FontSourceProvenance("borrow.ttf"))
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(SfntReader.readMetadata(source)).value
        val prepared = PreparedTrueTypeFont(source, parsed)

        val borrowedSnapshot = prepared.withInternalSourceBytes { it.copyOf() }
        assertContentEquals(fontBytes, borrowedSnapshot)

        val copy = prepared.copySourceBytes()
        copy.fill(0)
        assertContentEquals(fontBytes, prepared.withInternalSourceBytes { it.copyOf() })
    }
}

private fun minimalValidFont(): ByteArray {
    val head = ByteArray(54).also { it[18] = 8 }
    val maxp = ByteArray(32).also { it[1] = 1; it[5] = 2 }
    val fam = byteArrayOf(0, 'A'.code.toByte())
    val sty = byteArrayOf(0, 'R'.code.toByte())
    val name = ByteArray(30 + 4).also { b ->
        b[3] = 2; b[5] = 30
        b[7] = 3; b[9] = 1; b[10] = 4; b[11] = 9; b[13] = 1; b[15] = 2; b[17] = 0
        b[19] = 3; b[21] = 1; b[22] = 4; b[23] = 9; b[25] = 2; b[27] = 2; b[29] = 2
        fam.copyInto(b, 30); sty.copyInto(b, 32)
    }
    val tables = linkedMapOf(
        "head" to head, "maxp" to maxp, "name" to name,
        "cmap" to byteArrayOf(0, 0, 0, 0), "hhea" to byteArrayOf(0, 0, 0, 0), "hmtx" to byteArrayOf(0, 0, 0, 0),
    )
    var off = 12 + tables.size * 16
    val offs = LinkedHashMap<String, Int>()
    for ((k, v) in tables) { offs[k] = off; off += (v.size + 3) and 3.inv() }
    val out = ByteArray(off)
    out[1] = 1; out[5] = tables.size.toByte()
    var cur = 12
    for ((k, v) in tables) {
        for (i in 0 until 4) out[cur + i] = k[i].code.toByte()
        val o = offs.getValue(k)
        out[cur + 8] = (o ushr 24).toByte(); out[cur + 9] = (o ushr 16).toByte(); out[cur + 10] = (o ushr 8).toByte(); out[cur + 11] = o.toByte()
        val l = v.size
        out[cur + 12] = (l ushr 24).toByte(); out[cur + 13] = (l ushr 16).toByte(); out[cur + 14] = (l ushr 8).toByte(); out[cur + 15] = l.toByte()
        v.copyInto(out, o)
        cur += 16
    }
    return out
}

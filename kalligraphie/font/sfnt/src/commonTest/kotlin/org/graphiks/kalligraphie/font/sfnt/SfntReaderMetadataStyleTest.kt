@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontFaceStyle
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSlant
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class SfntReaderMetadataStyleTest {
    @Test
    fun readsWeightWidthAndSlantFromOs2Table() {
        val italicBytes = styleTestFont(
            os2 = os2Table(weightClass = 700, widthClass = 3, fsSelection = 0x0001),
        )
        val italic = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(italicBytes, FontSourceProvenance("bold-condensed-italic.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 700, width = 3, slant = FontSlant.ITALIC), italic.metadata.style)

        val obliqueBytes = styleTestFont(
            os2 = os2Table(weightClass = 500, widthClass = 7, fsSelection = 0x0201),
        )
        val oblique = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(obliqueBytes, FontSourceProvenance("medium-expanded-oblique.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 500, width = 7, slant = FontSlant.OBLIQUE), oblique.metadata.style)
    }

    @Test
    fun fallsBackToHeadMacStyleWhenOs2IsAbsentOrZeroed() {
        val noOs2Bytes = styleTestFont(macStyle = 0x0003, os2 = null)
        val noOs2 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(noOs2Bytes, FontSourceProvenance("macstyle-only.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 700, width = 5, slant = FontSlant.ITALIC), noOs2.metadata.style)

        val zeroOs2Bytes = styleTestFont(
            macStyle = 0x0000,
            os2 = os2Table(weightClass = 0, widthClass = 0, fsSelection = 0x0000),
        )
        val zeroOs2 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(zeroOs2Bytes, FontSourceProvenance("zero-os2.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 400, width = 5, slant = FontSlant.UPRIGHT), zeroOs2.metadata.style)

        val clampedOs2Bytes = styleTestFont(
            macStyle = 0x0000,
            os2 = os2Table(weightClass = 1500, widthClass = 14, fsSelection = 0x0000),
        )
        val clampedOs2 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(clampedOs2Bytes, FontSourceProvenance("clamped-os2.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 1000, width = 9, slant = FontSlant.UPRIGHT), clampedOs2.metadata.style)

        // OS/2 present with fsSelection == 0 but head.macStyle italic bit set (e.g. HelveticaNeue Thin Italic, Avenir Next Bold Italic).
        val os2MacItalicBytes = styleTestFont(
            macStyle = 0x0002,
            os2 = os2Table(weightClass = 250, widthClass = 5, fsSelection = 0x0000),
        )
        val os2MacItalic = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(os2MacItalicBytes, FontSourceProvenance("os2-mac-italic.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 250, width = 5, slant = FontSlant.ITALIC), os2MacItalic.metadata.style)

        // OS/2 truncated (< 64 bytes) falls back cleanly to head.macStyle, and usWeightClass == 0 falls back to macBold.
        val truncatedOs2Bytes = styleTestFont(macStyle = 0x0003, os2 = ByteArray(30))
        val truncatedOs2 = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(truncatedOs2Bytes, FontSourceProvenance("truncated-os2.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 700, width = 5, slant = FontSlant.ITALIC), truncatedOs2.metadata.style)

        val zeroWeightMacBoldBytes = styleTestFont(
            macStyle = 0x0001,
            os2 = os2Table(weightClass = 0, widthClass = 5, fsSelection = 0x0000),
        )
        val zeroWeightMacBold = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(zeroWeightMacBoldBytes, FontSourceProvenance("zero-weight-macbold.ttf"))),
        ).value
        assertEquals(FontFaceStyle(weight = 700, width = 5, slant = FontSlant.UPRIGHT), zeroWeightMacBold.metadata.style)
    }

    @Test
    fun readsTypographicNamesAndPostScriptNameFromNameTable() {
        val bytes = styleTestFont(
            nameRecords = listOf(
                StyleNameRecord(3, 1, 0x0409, 1, "Helvetica Neue UltraLight"),
                StyleNameRecord(3, 1, 0x0409, 2, "Regular"),
                StyleNameRecord(3, 1, 0x0409, 6, "HelveticaNeue-UltraLight"),
                StyleNameRecord(3, 1, 0x0409, 16, "Helvetica Neue"),
                StyleNameRecord(3, 1, 0x0409, 17, "UltraLight"),
            ),
        )
        val parsed = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(bytes, FontSourceProvenance("helvetica-neue.ttf"))),
        ).value
        assertEquals("Helvetica Neue UltraLight", parsed.metadata.familyName)
        assertEquals("Regular", parsed.metadata.styleName)
        assertEquals("Helvetica Neue", parsed.metadata.typographicFamilyName)
        assertEquals("UltraLight", parsed.metadata.typographicStyleName)
        assertEquals("HelveticaNeue-UltraLight", parsed.metadata.postScriptName)

        val basicBytes = styleTestFont()
        val basic = assertIs<FontOperationResult.Success<ParsedTrueTypeFont>>(
            SfntReader.readMetadata(FontSource(basicBytes, FontSourceProvenance("basic.ttf"))),
        ).value
        assertNull(basic.metadata.typographicFamilyName)
        assertNull(basic.metadata.typographicStyleName)
        assertNull(basic.metadata.postScriptName)
    }
}

private data class StyleNameRecord(
    val platformId: Int,
    val encodingId: Int,
    val languageId: Int,
    val nameId: Int,
    val text: String,
)

private fun os2Table(weightClass: Int, widthClass: Int, fsSelection: Int): ByteArray =
    ByteArray(78).also { b ->
        b.putU16(4, weightClass)
        b.putU16(6, widthClass)
        b.putU16(62, fsSelection)
    }

private fun styleTestFont(
    macStyle: Int = 0,
    os2: ByteArray? = null,
    nameRecords: List<StyleNameRecord> = listOf(
        StyleNameRecord(3, 1, 0x0409, 1, "Style Test"),
        StyleNameRecord(3, 1, 0x0409, 2, "Regular"),
    ),
): ByteArray {
    val head = ByteArray(54).also { b ->
        b.putU16(18, 2048)
        b.putU16(44, macStyle)
        b.putU16(50, 0)
    }
    val maxp = ByteArray(32).also { b ->
        b.putU32(0, 0x00010000)
        b.putU16(4, 3)
    }
    val tables = linkedMapOf(
        "head" to head,
        "maxp" to maxp,
        "name" to encodeNameTable(nameRecords),
        "cmap" to byteArrayOf(0, 0, 0, 0),
        "hhea" to byteArrayOf(0, 0, 0, 0),
        "hmtx" to byteArrayOf(0, 0, 0, 0),
    )
    if (os2 != null) tables["OS/2"] = os2
    val dirSize = 12 + tables.size * 16
    var offset = dirSize
    val offsets = LinkedHashMap<String, Int>()
    for ((tag, data) in tables) {
        offsets[tag] = offset
        offset += (data.size + 3) and 3.inv()
    }
    val out = ByteArray(offset)
    out.putU32(0, 0x00010000)
    out.putU16(4, tables.size)
    var cursor = 12
    for ((tag, data) in tables) {
        for (i in 0 until 4) out[cursor + i] = tag[i].code.toByte()
        out.putU32(cursor + 8, offsets.getValue(tag))
        out.putU32(cursor + 12, data.size)
        data.copyInto(out, destinationOffset = offsets.getValue(tag))
        cursor += 16
    }
    return out
}

private fun encodeNameTable(records: List<StyleNameRecord>): ByteArray {
    val encoded = records.map { r ->
        ByteArray(r.text.length * 2).also { out ->
            for (i in r.text.indices) {
                val c = r.text[i].code
                out[i * 2] = (c ushr 8).toByte()
                out[i * 2 + 1] = c.toByte()
            }
        }
    }
    val stringStorage = 6 + records.size * 12
    val out = ByteArray(stringStorage + encoded.sumOf { it.size })
    out.putU16(0, 0)
    out.putU16(2, records.size)
    out.putU16(4, stringStorage)
    var recCursor = 6
    var strCursor = 0
    for (i in records.indices) {
        val r = records[i]
        val bytes = encoded[i]
        out.putU16(recCursor, r.platformId)
        out.putU16(recCursor + 2, r.encodingId)
        out.putU16(recCursor + 4, r.languageId)
        out.putU16(recCursor + 6, r.nameId)
        out.putU16(recCursor + 8, bytes.size)
        out.putU16(recCursor + 10, strCursor)
        bytes.copyInto(out, destinationOffset = stringStorage + strCursor)
        recCursor += 12
        strCursor += bytes.size
    }
    return out
}

private fun ByteArray.putU16(at: Int, value: Int) {
    this[at] = (value ushr 8).toByte()
    this[at + 1] = value.toByte()
}

private fun ByteArray.putU32(at: Int, value: Int) {
    this[at] = (value ushr 24).toByte()
    this[at + 1] = (value ushr 16).toByte()
    this[at + 2] = (value ushr 8).toByte()
    this[at + 3] = value.toByte()
}

@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontFaceStyle
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontOperationResult.Failure
import org.graphiks.kalligraphie.api.FontOperationResult.Success
import org.graphiks.kalligraphie.api.FontSlant
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MetaAndHeaderProbeTest {
    @Test
    fun readsDlngAndSlngTagsFromOpenTypeMetaTable() {
        val meta = buildMetaTable(
            mapOf(
                "dlng" to "Latn, Hans,ja",
                "slng" to "Latn, Cyrl, Grek",
                "appl" to "ignored-private-payload",
            ),
        )
        val parsed = assertIs<Success<MetaLanguageData>>(MetaReader.read(meta)).value
        assertEquals(listOf("Latn", "Hans", "ja"), parsed.designLanguages)
        assertEquals(listOf("Latn", "Cyrl", "Grek"), parsed.supportedLanguages)
    }

    @Test
    fun rejectsMalformedOrTruncatedMetaTable() {
        assertIs<Failure>(MetaReader.read(byteArrayOf(0, 0, 0, 1)))
        val badVer = ByteArray(16).also { it.putU32(0, 2) }
        assertIs<Failure>(MetaReader.read(badVer))
        val oobData = ByteArray(28).also { b ->
            b.putU32(0, 1); b.putU32(12, 1)
            b.putTag(16, "dlng"); b.putU32(20, 28); b.putU32(24, 100) // exceeds size
        }
        assertIs<Failure>(MetaReader.read(oobData))
    }

    @Test
    fun rejectsDuplicateLanguageTagsAndDataMapsOverlap() {
        val duplicate = buildMetaTable(mapOf("dlng" to "Latn", "slng" to "Latn"), listOf("dlng" to "Grek"))
        val failure = assertIs<Failure>(MetaReader.read(duplicate))
        assertTrue(failure.error.message.contains("more than once"), failure.error.message)
        // A payload addressed inside the data maps is invalid even though its range is in bounds.
        val overlap = ByteArray(64).also { b ->
            b.putU32(0, 1); b.putU32(8, 28); b.putU32(12, 1)
            b.putTag(16, "dlng"); b.putU32(20, 20); b.putU32(24, 2)
        }
        assertIs<Failure>(MetaReader.read(overlap))
    }

    @Test
    fun publishesImmutableLanguageLists() {
        val parsed = assertIs<Success<MetaLanguageData>>(MetaReader.read(buildMetaTable(mapOf("dlng" to "Latn")))).value
        assertFailsWith<UnsupportedOperationException> { (parsed.designLanguages as MutableList<String>).clear() }
        assertEquals(emptyList(), MetaLanguageData.empty.supportedLanguages)
    }

    @Test
    fun headerProbeReadsMetadataFromSfntAndTtcWithoutReadingGlyfBytes() {
        val face0 = buildSfnt(FaceSpec(family = "Probe Sans", style = "Bold", weight = 700), buildMetaTable(mapOf("dlng" to "Latn", "slng" to "Latn, Grek")))
        val face1 = buildSfnt(FaceSpec(family = "Probe Sans", style = "Italic", weight = 400, slantBits = 1), buildMetaTable(mapOf("dlng" to "Jpan", "slng" to "Jpan, Latn")))
        val ttc = packTtc(listOf(face0, face1))

        var bytesRead = 0L
        val reader = object : RandomAccessFontBytes {
            override val sizeInBytes: Long = ttc.size.toLong()
            override fun readAt(offset: Long, length: Int): ByteArray? {
                if (offset < 0 || length < 0 || offset + length > ttc.size) return null
                bytesRead += length
                return ttc.copyOfRange(offset.toInt(), offset.toInt() + length)
            }
        }
        val probed = assertIs<Success<List<ProbedFontFace>>>(SfntHeaderProbe.probe(reader, maxFaces = 16)).value

        assertEquals(2, probed.size)
        assertEquals(0, probed[0].faceIndex)
        assertEquals("Probe Sans", probed[0].metadata.familyName)
        assertEquals(FontFaceStyle(700, 5, FontSlant.UPRIGHT), probed[0].metadata.style)
        assertEquals(listOf("Latn"), probed[0].designLanguages)
        assertEquals(listOf("Latn", "Grek"), probed[0].supportedLanguages)
        assertTrue(probed[0].capabilities.outline)

        assertEquals(1, probed[1].faceIndex)
        assertEquals("Italic", probed[1].metadata.styleName)
        assertEquals(FontFaceStyle(400, 5, FontSlant.ITALIC), probed[1].metadata.style)
        assertEquals(listOf("Jpan"), probed[1].designLanguages)
        // Must have skipped both 8 KB glyf tables (total file > 16 KB, bytes read must be tiny).
        assertTrue(bytesRead < 2_048L, "Header probe read too many bytes: $bytesRead / ${ttc.size}")
    }

    @Test
    fun exposesAbsoluteTableLocationsAndDeclaredRoutesOfEachFace() {
        val plain = buildSfnt(FaceSpec())
        val painted = buildSfnt(FaceSpec(style = "Bold", extra = listOf("COLR" to ByteArray(8), "CPAL" to ByteArray(12), "sbix" to ByteArray(4))))
        val bare = buildSfnt(FaceSpec(family = "Bare", drop = setOf("glyf", "loca")))
        val ttc = packTtc(listOf(plain, painted, bare), version = 0x00020000)
        val faces = assertIs<Success<List<ProbedFontFace>>>(SfntHeaderProbe.probe(ttc)).value
        assertEquals(listOf(0, 1, 2), faces.map { it.faceIndex })
        assertTrue(faces[0].capabilities.outline && !faces[0].capabilities.paintGraph && !faces[0].capabilities.bitmap)
        assertTrue(faces[1].capabilities.outline && faces[1].capabilities.paintGraph && faces[1].capabilities.bitmap)
        // A face without outline, paint or bitmap tables keeps the metadata the byte-backed reader accepts.
        assertTrue(!faces[2].capabilities.outline && !faces[2].capabilities.paintGraph && !faces[2].capabilities.bitmap)
        for (face in faces) {
            val head = face.tableRecords.getValue("head")
            assertTrue(head.offset > 0L && head.length == 54L && head.offset + head.length <= ttc.size, "$head")
            assertEquals(1000, ((ttc[head.offset.toInt() + 18].toInt() and 0xFF) shl 8) or (ttc[head.offset.toInt() + 19].toInt() and 0xFF))
            assertFailsWith<UnsupportedOperationException> { (face.tableRecords as MutableMap<String, TableRecord>).put("extra", head) }
        }
        // Sibling faces do not share table locations: face 1's head lies after face 0's.
        assertTrue(faces[1].tableRecords.getValue("head").offset > faces[0].tableRecords.getValue("head").offset)
    }

    @Test
    fun agreesWithByteBackedReaderOnLegitimateAndHostileContainers() {
        val valid = buildSfnt(FaceSpec())
        val brokenHead = buildSfnt(FaceSpec(indexToLocFormat = 2))
        val cases = listOf(
            "trueType" to valid,
            "cff" to buildSfnt(FaceSpec(scaler = OTTO)),
            "withoutOs2" to buildSfnt(FaceSpec(drop = setOf("OS/2"), macStyle = 1)),
            "withoutOutlineTables" to buildSfnt(FaceSpec(drop = setOf("glyf", "loca"))),
            "optionalTableDeclaredTwice" to buildSfnt(FaceSpec(extra = listOf("kern" to ByteArray(4))), duplicateTag = "kern"),
            "duplicateRequiredTable" to buildSfnt(FaceSpec(), duplicateTag = "hmtx"),
            "badIndexToLocFormat" to brokenHead,
            "ottoWithoutCff" to buildSfnt(FaceSpec(scaler = OTTO, cff = false)),
            "type1Container" to buildSfnt(FaceSpec(scaler = 0x74797031)),
            "woffContainer" to layoutSfnt(0x774F4646, FaceSpec().tables(meta = null)),
            "tableBeyondSource" to buildSfnt(FaceSpec()).also { it.putU32(12 + 12, it.size + 1024) },
            "collectionV1WithOneBrokenFace" to packTtc(listOf(valid, brokenHead)),
            "collectionV1AllFacesBroken" to packTtc(listOf(brokenHead, brokenHead)),
            "collectionV2AbsentDsig" to packTtc(listOf(valid), version = 0x00020000),
            "collectionV2ValidDsig" to packTtc(listOf(valid), version = 0x00020000, dsigPresent = true),
            "collectionV2InvalidDsig" to packTtc(listOf(valid), version = 0x00020000).also { it.putU32(16 + 4, 8) },
            "collectionV2UnsafeFaceOffset" to packTtc(listOf(valid), version = 0x00020000).also { it.putU32(12, 4) },
            "collectionFaceDirectoryBeyondSource" to packTtc(listOf(valid, valid)).also { it.putU32(16, it.size - 10) },
            "zeroFaceCollection" to packTtc(emptyList()),
            "truncated" to valid.copyOf(40),
        )
        for ((name, bytes) in cases) assertProbeAgreesWithByteBackedReader(name, bytes)
    }

    @Test
    fun rejectsCollectionsAboveTheFaceBudgetLikeTheByteBackedReader() {
        val ttc = packTtc(listOf(buildSfnt(FaceSpec()), buildSfnt(FaceSpec())))
        val probe = assertIs<Failure>(SfntHeaderProbe.probe(ttc, maxFaces = 1))
        val byteBacked = assertIs<Failure>(TrueTypeCollectionReader.readMetadata(FontSource(ttc, FontSourceProvenance("probe")), 1))
        assertEquals(byteBacked.error, probe.error)
        // A hostile face count combined with the largest budget must fail without allocation attempts.
        val hostile = packTtc(emptyList()).let { ByteArray(it.size + 8) }.also { it.putTag(0, "ttcf"); it.putU32(4, 0x00010000); it.putU32(8, Int.MAX_VALUE) }
        val failure = assertIs<Failure>(SfntHeaderProbe.probe(hostile, maxFaces = Int.MAX_VALUE))
        assertEquals("font.invalid-font-data", failure.error.code)
    }

    @Test
    fun failsWithTypeOnUnreadableAndOversizedRanges() {
        val valid = buildSfnt(FaceSpec())
        val truncatedReader = object : RandomAccessFontBytes {
            override val sizeInBytes: Long = valid.size.toLong()
            override fun readAt(offset: Long, length: Int): ByteArray? =
                if (offset + length > 60L) null else valid.copyOfRange(offset.toInt(), offset.toInt() + length)
        }
        assertIs<Failure>(SfntHeaderProbe.probe(truncatedReader))
        assertIs<Failure>(SfntHeaderProbe.probe(LimitedReader(byteArrayOf(1, 2, 3), 3)))

        // A metadata table above the probe bound fails the probe instead of silently changing the
        // metadata (here: a style that would otherwise fall back to `head.macStyle`).
        val spec = FaceSpec(weight = 800, drop = setOf("OS/2"))
        val oversizedOs2 = layoutSfnt(spec.scaler, spec.tables(meta = null) + ("OS/2" to ByteArray(1_048_577).also { it.putU16(4, 800) }))
        val oversized = assertIs<Failure>(SfntHeaderProbe.probe(oversizedOs2))
        assertEquals("font.resource-limit-exceeded", oversized.error.code)
    }
    @Test
    fun reportsTheByteBackedReaderFailuresForContainersAndTruncatedDirectories() {
        val woff = byteArrayOf(0x77, 0x4F, 0x46, 0x46, 0x4F, 0x54) + ByteArray(64)
        assertEquals("font.unsupported-container", assertIs<Failure>(SfntHeaderProbe.probe(woff)).error.code)
        val truncated = buildSfnt(FaceSpec()).copyOf(20)
        assertEquals("font.out-of-bounds", assertIs<Failure>(SfntHeaderProbe.probe(truncated)).error.code)
        val unsupportedCollection = packTtc(emptyList(), version = 3).also { it.putU32(8, Int.MAX_VALUE) }
        assertEquals(
            "font.unsupported-container",
            assertIs<Failure>(SfntHeaderProbe.probe(unsupportedCollection, maxFaces = Int.MAX_VALUE)).error.code,
            "the collection header decides before the face budget",
        )
    }

    @Test
    fun reportsEveryOversizedOrUnreadableMetadataTableTheSameWay() {
        val oversizedHead = layoutSfnt(
            0x00010000,
            FaceSpec().tables(meta = null).filter { it.first != "head" } +
                listOf("head" to ByteArray(1_048_577).also { bytes -> bytes.putU16(18, 1000); bytes.putU16(50, 0) }),
        )
        val oversizedOs2 = layoutSfnt(
            0x00010000,
            FaceSpec(weight = 800, drop = setOf("OS/2")).tables(meta = null) +
                listOf("OS/2" to ByteArray(1_048_577).also { bytes -> bytes.putU16(4, 800) }),
        )
        for (bytes in listOf(oversizedHead, oversizedOs2)) {
            val failure = assertIs<Failure>(SfntHeaderProbe.probe(bytes))
            assertEquals("font.resource-limit-exceeded", failure.error.code)
            assertTrue(failure.diagnostics.isNotEmpty(), "typed limits carry their diagnostic")
        }
        // A table the source refuses to read is reported the same way, whichever table it is.
        val valid = buildSfnt(FaceSpec())
        val headOffset = assertIs<Success<List<ProbedFontFace>>>(SfntHeaderProbe.probe(valid)).value.single().tableRecords.getValue("head").offset
        val refusing = object : RandomAccessFontBytes {
            override val sizeInBytes: Long = valid.size.toLong()
            override fun readAt(offset: Long, length: Int): ByteArray? =
                if (offset == headOffset) null else valid.copyOfRange(offset.toInt(), offset.toInt() + length)
        }
        assertEquals("font.resource-limit-exceeded", assertIs<Failure>(SfntHeaderProbe.probe(refusing)).error.code)
    }
}

/** Read-only view that denies every range past [limit] bytes, like a truncated or unreadable source. */
private class LimitedReader(private val bytes: ByteArray, private val limit: Int) : RandomAccessFontBytes {
    override val sizeInBytes: Long = limit.toLong()
    override fun readAt(offset: Long, length: Int): ByteArray? =
        if (offset + length > limit) null else bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
}

private const val OTTO = 0x4F54544F

private class FaceSpec(
    val family: String = "Probe Sans",
    val style: String = "Regular",
    val weight: Int = 400,
    val slantBits: Int = 0,
    val macStyle: Int = 0,
    val scaler: Int = 0x00010000,
    val indexToLocFormat: Int = 0,
    val drop: Set<String> = emptySet(),
    val extra: List<Pair<String, ByteArray>> = emptyList(),
    val cff: Boolean = scaler == OTTO,
)

private fun FaceSpec.tables(meta: ByteArray?): List<Pair<String, ByteArray>> = buildList {
    val head = ByteArray(54).also { it.putU16(18, 1000); it.putU16(44, macStyle); it.putInt16(50, indexToLocFormat) }
    val maxp = if (cff) ByteArray(6).also { it.putU32(0, 0x00005000); it.putU16(4, 4) } else ByteArray(32).also { it.putU32(0, 0x00010000); it.putU16(4, 4) }
    val os2 = ByteArray(96).also { it.putU16(0, 4); it.putU16(4, weight); it.putU16(6, 5); it.putU16(62, slantBits) }
    add("OS/2" to os2)
    add("cmap" to byteArrayOf(0, 0, 0, 0))
    if (cff) add("CFF " to ByteArray(16)) else { add("glyf" to ByteArray(8_192)); add("loca" to ByteArray(20)) }
    add("head" to head)
    add("hhea" to ByteArray(36))
    add("hmtx" to ByteArray(16))
    add("maxp" to maxp)
    if (meta != null) add("meta" to meta)
    add("name" to probeNameTable(family, style))
    addAll(extra)
}.filter { it.first !in drop }

private fun buildSfnt(spec: FaceSpec, meta: ByteArray? = null, duplicateTag: String? = null): ByteArray {
    val tables = ArrayList(spec.tables(meta))
    if (duplicateTag != null) tables.add(tables.first { it.first == duplicateTag })
    return layoutSfnt(spec.scaler, tables)
}

/** Lays a table directory out exactly as an offset table does: tags in order, data 4-byte aligned. */
private fun layoutSfnt(scaler: Int, tables: List<Pair<String, ByteArray>>): ByteArray {
    var offset = 12 + tables.size * 16
    val offsets = IntArray(tables.size)
    for (index in tables.indices) { offsets[index] = offset; offset += (tables[index].second.size + 3) and 3.inv() }
    val out = ByteArray(offset)
    out.putU32(0, scaler); out.putU16(4, tables.size)
    for ((index, entry) in tables.withIndex()) {
        val record = 12 + index * 16
        out.putTag(record, entry.first); out.putU32(record + 8, offsets[index]); out.putU32(record + 12, entry.second.size)
        entry.second.copyInto(out, offsets[index])
    }
    return out
}

/** Packs standalone fonts into a collection; [dsigPresent] adds a range-valid version 2 `DSIG` record. */
private fun packTtc(faces: List<ByteArray>, version: Int = 0x00010000, dsigPresent: Boolean = false): ByteArray {
    val headerSize = 12 + faces.size * 4 + (if (version == 0x00020000) 12 else 0)
    val starts = IntArray(faces.size)
    var total = headerSize
    for (index in faces.indices) { starts[index] = total; total += (faces[index].size + 3) and 3.inv() }
    val out = ByteArray(total)
    out.putTag(0, "ttcf"); out.putU32(4, version); out.putU32(8, faces.size)
    for (index in faces.indices) {
        val base = starts[index]
        out.putU32(12 + index * 4, base)
        faces[index].copyInto(out, base)
        val tableCount = ((out[base + 4].toInt() and 0xFF) shl 8) or (out[base + 5].toInt() and 0xFF)
        for (table in 0 until tableCount) {
            val record = base + 12 + table * 16
            out.putU32(record + 8, out.readU32(record + 8) + base)
        }
    }
    if (version == 0x00020000 && dsigPresent && faces.isNotEmpty()) {
        val record = 12 + faces.size * 4
        out.putTag(record, "DSIG"); out.putU32(record + 4, 8); out.putU32(record + 8, headerSize)
    }
    return out
}

private fun assertProbeAgreesWithByteBackedReader(name: String, bytes: ByteArray) {
    val probe = SfntHeaderProbe.probe(bytes)
    val source = FontSource(bytes, FontSourceProvenance(name))
    if (bytes.size >= 4 && bytes.decodeAsciiTag(0) == "ttcf") {
        val byteBacked = TrueTypeCollectionReader.readMetadata(source, 256)
        if (probe is Success) {
            val faces = assertIs<Success<List<TrueTypeCollectionFace>>>(byteBacked, name)
            val accepted = faces.value.filter { it.metadata is Success }
            assertEquals(accepted.map { it.faceIndex }, probe.value.map { it.faceIndex }, name)
            for (face in probe.value) {
                assertEquals((accepted.first { it.faceIndex == face.faceIndex }.metadata as Success).value.metadata, face.metadata, name)
            }
        } else {
            val rejectedWhole = byteBacked is Failure
            val rejectedEach = byteBacked is Success && byteBacked.value.all { it.metadata is Failure }
            assertTrue(rejectedWhole || rejectedEach, "$name: probe rejected a collection the byte-backed reader accepts")
        }
        return
    }
    val byteBacked = SfntReader.readMetadata(source)
    when (probe) {
        is Success -> {
            assertEquals(listOf(0), probe.value.map { it.faceIndex }, name)
            assertEquals(assertIs<Success<ParsedTrueTypeFont>>(byteBacked, name).value.metadata, probe.value.single().metadata, name)
        }
        is Failure -> assertIs<Failure>(byteBacked, "$name: probe rejected a font the byte-backed reader accepts")
        is FontOperationResult.Cancelled -> error("unexpected cancellation")
    }
}

private fun buildMetaTable(entries: Map<String, String>, more: List<Pair<String, String>> = emptyList()): ByteArray {
    val encoded = entries.entries.map { it.key to it.value.encodeToByteArray() } + more.map { it.first to it.second.encodeToByteArray() }
    val dataStart = 16 + encoded.size * 12
    var total = dataStart
    val offsets = IntArray(encoded.size)
    for (index in encoded.indices) { offsets[index] = total; total += encoded[index].second.size }
    return ByteArray(total).also { b ->
        b.putU32(0, 1) // version 1
        b.putU32(4, 0) // flags 0
        b.putU32(8, dataStart)
        b.putU32(12, encoded.size)
        for (index in encoded.indices) {
            val record = 16 + index * 12
            b.putTag(record, encoded[index].first)
            b.putU32(record + 4, offsets[index])
            b.putU32(record + 8, encoded[index].second.size)
            encoded[index].second.copyInto(b, offsets[index])
        }
    }
}

private fun probeNameTable(family: String, style: String): ByteArray {
    val familyBytes = utf16Be(family)
    val styleBytes = utf16Be(style)
    val stringsStart = 6 + 24
    return ByteArray(stringsStart + familyBytes.size + styleBytes.size).also { n ->
        n.putU16(2, 2); n.putU16(4, stringsStart)
        n.putU16(6, 3); n.putU16(8, 1); n.putU16(10, 0x0409); n.putU16(12, 1); n.putU16(14, familyBytes.size); n.putU16(16, 0)
        n.putU16(18, 3); n.putU16(20, 1); n.putU16(22, 0x0409); n.putU16(24, 2); n.putU16(26, styleBytes.size); n.putU16(28, familyBytes.size)
        familyBytes.copyInto(n, stringsStart); styleBytes.copyInto(n, stringsStart + familyBytes.size)
    }
}

private fun utf16Be(s: String): ByteArray = ByteArray(s.length * 2).also { b ->
    for (i in s.indices) { b[i * 2] = (s[i].code ushr 8).toByte(); b[i * 2 + 1] = s[i].code.toByte() }
}
private fun ByteArray.putTag(at: Int, t: String) { for (i in 0 until 4) this[at + i] = t[i].code.toByte() }
private fun ByteArray.putU16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.putInt16(at: Int, v: Int) = putU16(at, v and 0xFFFF)
private fun ByteArray.putU32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
private fun ByteArray.readU32(at: Int): Int =
    ((this[at].toInt() and 0xFF) shl 24) or ((this[at + 1].toInt() and 0xFF) shl 16) or
        ((this[at + 2].toInt() and 0xFF) shl 8) or (this[at + 3].toInt() and 0xFF)

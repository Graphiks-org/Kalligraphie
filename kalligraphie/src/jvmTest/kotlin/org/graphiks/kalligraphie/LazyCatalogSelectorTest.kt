package org.graphiks.kalligraphie

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Selector behaviour that depends on the lazy catalog: real files, headers only, nothing loaded. */
class LazyCatalogSelectorTest {
    @Test
    fun resolvesFamiliesStylesAndCharactersWithoutLoadingFiles() {
        withLazyCatalog(
            "a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf"),
            "b-collection.ttc" to collectionBytes(),
        ) { opened, _ ->
            val catalog = opened.value
            val selector = FontCatalogSelector.forLazyDirectory(catalog)

            assertEquals(listOf("Amiri", "Liberation Sans"), selector.familyNames())
            assertEquals("Amiri", assertNotNull(selector.matchFamilyStyle("  amiri ")).metadata.familyName)
            assertEquals(2, selector.facesOfFamily("Liberation Sans").size, "both files hold a Liberation Sans face")
            assertEquals("Amiri", selector.matchCharacter("Amiri", codePoint = 'A'.code)?.metadata?.familyName, "the family itself covers the character")
            assertEquals("Amiri", selector.matchCharacter("Liberation Sans", codePoint = 0x0627)?.metadata?.familyName, "a character the family lacks falls back")
            assertNull(selector.matchCharacter(null, codePoint = 0x3042), "nothing in the catalog draws U+3042")
            assertEquals(0, catalog.loadedFileCount(), "matching never loads a file")
        }
    }

    @Test
    fun ranksFallbackByProbedMetaLanguageTags() {
        withLazyCatalog(
            "a-hans.ttf" to selectorTestFont("Han SC", codePoint = HAN, designLanguages = "Hans"),
            "b-hant.ttf" to selectorTestFont("Han TC", codePoint = HAN, designLanguages = "Hant"),
            "c-latin.ttf" to selectorTestFont("Latin Only", codePoint = 'A'.code, designLanguages = "Latn"),
        ) { opened, _ ->
            val selector = FontCatalogSelector.forLazyDirectory(opened.value)
            assertEquals(listOf("Hans"), opened.value.languageTags(opened.value.faces[0].id).designLanguages)

            assertEquals("Han SC", selector.matchCharacter("Latin Only", bcp47 = listOf("zh-Hans"), codePoint = HAN)?.metadata?.familyName)
            assertEquals("Han TC", selector.matchCharacter("Latin Only", bcp47 = listOf("zh-Hant"), codePoint = HAN)?.metadata?.familyName)
            assertEquals("Han SC", selector.matchCharacter("Latin Only", codePoint = HAN)?.metadata?.familyName, "without a preference, provider order holds")
            assertEquals("Latin Only", selector.matchCharacter("Han TC", codePoint = 'A'.code)?.metadata?.familyName)
            assertEquals(0, opened.value.loadedFileCount())
        }
    }

    @Test
    fun aliasesAndVisibilityAreCallerOwned() {
        withLazyCatalog(
            "a-hidden.ttf" to selectorTestFont(".Hidden UI", codePoint = 0x3042, designLanguages = "Jpan"),
            "b-latin.ttf" to selectorTestFont("Latin Only", codePoint = 'A'.code, designLanguages = "Latn"),
        ) { opened, _ ->
            val catalog = opened.value
            val selector = FontCatalogSelector.forLazyDirectory(
                catalog,
                FontCatalogSelectorOptions(
                    familyAliases = mapOf("System UI" to listOf(".Hidden UI")),
                    includeFamily = { name -> !name.startsWith(".") },
                ),
            )

            assertEquals(listOf("Latin Only"), selector.familyNames(), "hidden families are not listed")
            assertNull(selector.matchFamilyStyle(".Hidden UI"), "a hidden family is not matched directly")
            assertEquals(".Hidden UI", selector.matchFamilyStyle("System UI")?.metadata?.familyName, "an alias reaches it")
            assertNull(selector.matchCharacter(null, codePoint = 0x3042), "a hidden family is never a fallback")
            assertEquals("Latin Only", selector.matchCharacter("System UI", codePoint = 'A'.code)?.metadata?.familyName, "the alias family lacks the character")
            assertTrue(catalog.coversCodePoint(catalog.faces[0].id, 0x3042))
            assertEquals(0, catalog.loadedFileCount())
        }
    }
}

private const val HAN = 0x5203

/** A minimal TrueType face that maps [codePoint] to glyph 1 and declares one `dlng` tag. */
private fun selectorTestFont(
    family: String,
    codePoint: Int,
    designLanguages: String,
): ByteArray {
    val head = ByteArray(54).also { bytes -> bytes.putU16(18, 1000); bytes.putU16(50, 0) }
    val maxp = ByteArray(32).also { bytes -> bytes.putU32(0, 0x00010000); bytes.putU16(4, 2) }
    val os2 = ByteArray(96).also { bytes -> bytes.putU16(0, 4); bytes.putU16(4, 400); bytes.putU16(6, 5); bytes.putU16(62, 0) }
    val hhea = ByteArray(36).also { bytes -> bytes.putU16(34, 2) }
    val hmtx = ByteArray(8).also { bytes -> bytes.putU16(0, 500); bytes.putU16(4, 500) }
    val loca = ByteArray(6)
    val glyf = ByteArray(4)
    // One format-4 segment mapping codePoint to glyph 1 (idDelta = 1 - codePoint), plus the terminal sentinel.
    val cmap = ByteArray(44).also { bytes ->
        bytes.putU16(2, 1); bytes.putU16(4, 3); bytes.putU16(6, 1); bytes.putU32(8, 12)
        bytes.putU16(12, 4); bytes.putU16(14, 32); bytes.putU16(18, 4)
        bytes.putU16(26, codePoint); bytes.putU16(28, 0xFFFF)
        bytes.putU16(32, codePoint); bytes.putU16(34, 0xFFFF)
        bytes.putInt16(36, 1 - codePoint); bytes.putU16(38, 1)
        bytes.putU16(40, 0); bytes.putU16(42, 0)
    }
    val familyBytes = selectorUtf16(family)
    val styleBytes = selectorUtf16("Regular")
    val stringsStart = 6 + 24
    val name = ByteArray(stringsStart + familyBytes.size + styleBytes.size).also { bytes ->
        bytes.putU16(2, 2); bytes.putU16(4, stringsStart)
        bytes.putU16(6, 3); bytes.putU16(8, 1); bytes.putU16(10, 0x0409); bytes.putU16(12, 1); bytes.putU16(14, familyBytes.size); bytes.putU16(16, 0)
        bytes.putU16(18, 3); bytes.putU16(20, 1); bytes.putU16(22, 0x0409); bytes.putU16(24, 2); bytes.putU16(26, styleBytes.size); bytes.putU16(28, familyBytes.size)
        familyBytes.copyInto(bytes, stringsStart); styleBytes.copyInto(bytes, stringsStart + familyBytes.size)
    }
    val payload = designLanguages.encodeToByteArray()
    val meta = ByteArray(28 + payload.size).also { bytes ->
        bytes.putU32(0, 1); bytes.putU32(8, 28); bytes.putU32(12, 1)
        bytes.putTag(16, "dlng"); bytes.putU32(20, 28); bytes.putU32(24, payload.size)
        payload.copyInto(bytes, 28)
    }
    val tables = listOf(
        "OS/2" to os2,
        "cmap" to cmap,
        "glyf" to glyf,
        "head" to head,
        "hhea" to hhea,
        "hmtx" to hmtx,
        "loca" to loca,
        "maxp" to maxp,
        "meta" to meta,
        "name" to name,
    )
    var offset = 12 + tables.size * 16
    val offsets = IntArray(tables.size)
    for (index in tables.indices) {
        offsets[index] = offset
        offset += (tables[index].second.size + 3) and 3.inv()
    }
    return ByteArray(offset).also { bytes ->
        bytes.putU32(0, 0x00010000); bytes.putU16(4, tables.size)
        for ((index, entry) in tables.withIndex()) {
            val record = 12 + index * 16
            bytes.putTag(record, entry.first); bytes.putU32(record + 8, offsets[index]); bytes.putU32(record + 12, entry.second.size)
            entry.second.copyInto(bytes, offsets[index])
        }
    }
}

private fun selectorUtf16(s: String): ByteArray = ByteArray(s.length * 2).also { bytes ->
    for (index in s.indices) {
        bytes[index * 2] = (s[index].code ushr 8).toByte()
        bytes[index * 2 + 1] = s[index].code.toByte()
    }
}

private fun ByteArray.putTag(at: Int, tag: String) {
    for (index in 0 until 4) this[at + index] = tag[index].code.toByte()
}

private fun ByteArray.putU16(at: Int, value: Int) {
    this[at] = (value ushr 8).toByte()
    this[at + 1] = value.toByte()
}

private fun ByteArray.putInt16(at: Int, value: Int) = putU16(at, value and 0xFFFF)

private fun ByteArray.putU32(at: Int, value: Int) {
    this[at] = (value ushr 24).toByte()
    this[at + 1] = (value ushr 16).toByte()
    this[at + 2] = (value ushr 8).toByte()
    this[at + 3] = value.toByte()
}

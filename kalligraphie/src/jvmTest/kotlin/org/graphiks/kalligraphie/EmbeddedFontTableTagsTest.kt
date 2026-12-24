package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontFace
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSourceProvenance
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What an embedded face tells about its table directory. */
class EmbeddedFontTableTagsTest {

    @Test
    fun tagsAreReadFromTheDirectoryAsWritten() {
        assertEquals(
            setOf("FFTM", "GDEF", "GPOS", "GSUB", "OS/2", "cmap", "cvt ", "fpgm", "gasp", "glyf", "head", "hhea", "hmtx",
                "kern", "loca", "maxp", "name", "post", "prep"),
            face("/fonts/liberation/LiberationSans-Regular.ttf").tableTags(),
        )
    }

    @Test
    fun aMinimalFontAnswersItsFewTables() {
        assertEquals(
            setOf("CFF ", "OS/2", "cmap", "head", "hhea", "hmtx", "maxp", "name", "post"),
            face("/fonts/cff-liberation/LiberationSans-CFF.otf").tableTags(),
        )
    }

    @Test
    fun collectionFacesAnswerTheirOwnDirectory() {
        val catalog = success(Kalligraphie.embedded(fixtureBytes("/fonts/liberation-amiri-collection/LiberationAmiri.ttc"), FontSourceProvenance("test")))
        assertEquals(2, catalog.faces.size)
        val first = success(catalog.resolveFace(catalog.faces[0].id, FontAccessRequirementsSnapshot.layoutOnly())).tableTags()
        val second = success(catalog.resolveFace(catalog.faces[1].id, FontAccessRequirementsSnapshot.layoutOnly())).tableTags()
        assertTrue("FFTM" in first && "cvt " in first && "kern" in first, "face 0 keeps its own tables: $first")
        assertEquals(
            setOf("GDEF", "GPOS", "GSUB", "OS/2", "cmap", "gasp", "glyf", "head", "hhea", "hmtx", "loca", "maxp", "name", "post", "prep"),
            second,
        )
    }

    @Test
    fun containersAnswerTheDecodedDirectory() {
        val woff = face("/fonts/woff-ibm-plex/IBMPlexSans-Regular.woff").tableTags()
        assertEquals(
            setOf("GDEF", "GPOS", "GSUB", "OS/2", "cmap", "cvt ", "fpgm", "gasp", "glyf", "head", "hhea", "hmtx", "loca", "maxp",
                "name", "post", "prep"),
            woff,
        )
        assertEquals(woff, face("/fonts/woff-ibm-plex/IBMPlexSans-Regular.woff2").tableTags())
    }

    @Test
    fun colorAndBitmapTablesKeepTheirTags() {
        assertTrue("CBDT" in face("/fonts/skia-cbdt/cbdt.ttf").tableTags())
        assertTrue("EBDT" in face("/fonts/skia-ebdt-format1/ebdt_fmt1.ttf").tableTags())
        assertTrue("sbix" in face("/fonts/skia-sbix/sbix.ttf").tableTags())
        val svg = Base64.getMimeDecoder().decode(
            checkNotNull(javaClass.getResourceAsStream("/fonts/twemoji-svginot-glyph5/TwitterColorEmoji-SVGinOT-15.1.0-glyph5.ttf.base64")) {
                "SVG-in-OpenType fixture resource is missing"
            }.bufferedReader().use { it.readText() },
        )
        val tags = face(svg).tableTags()
        assertTrue("SVG " in tags, "the trailing space is part of the tag: $tags")
        assertFalse("SVG" in tags)
    }

    private fun face(path: String): FontFace = face(fixtureBytes(path))

    private fun face(bytes: ByteArray): FontFace {
        val catalog = success(Kalligraphie.embedded(bytes, 0, FontSourceProvenance("test")))
        return success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
    }

    private fun fixtureBytes(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) {
        "fixture font resource $path is missing"
    }.use { it.readBytes() }

    private fun <T> success(result: FontOperationResult<T>): T {
        check(result is FontOperationResult.Success<T>) { "Expected a success, got: $result" }
        return result.value
    }
}

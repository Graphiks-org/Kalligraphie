package org.graphiks.kalligraphie.platform.apple

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Controlled-registry tests for name-based resolution over [CoreTextFontRegistry].
 *
 * Resolution only reads registry descriptors (family/style/postScript names and
 * file path); it never reads font bytes and never creates a platform handle, so
 * these tests substitute a deterministic in-memory registry and need no fixture
 * files.
 */
class CoreTextFontResolutionTest {

    private fun helveticaRegistry(): CoreTextFontRegistry = CoreTextFontRegistry {
        listOf(
            CoreTextRegisteredFont("Helvetica", "Regular", "Helvetica", "/System/Fonts/Helvetica.ttc"),
            CoreTextRegisteredFont("Helvetica", "Bold", "Helvetica-Bold", "/System/Fonts/Helvetica.ttc"),
            CoreTextRegisteredFont("Helvetica", "Oblique", "Helvetica-Oblique", "/System/Fonts/Helvetica.ttc"),
            CoreTextRegisteredFont("Helvetica", "Bold Oblique", "Helvetica-BoldOblique", "/System/Fonts/Helvetica.ttc"),
            CoreTextRegisteredFont("Times", "Regular", "Times-Roman", "/System/Fonts/Times.ttc"),
        )
    }

    @Test
    fun exactPostScriptNameResolvesToASingleFace() {
        val result = helveticaRegistry().resolve(postScriptName = "Helvetica-Bold")

        val unique = assertIs<CoreTextFontResolution.Unique>(result)
        assertEquals("Helvetica-Bold", unique.font.postScriptName)
        assertEquals("Bold", unique.font.styleName)
        assertEquals("/System/Fonts/Helvetica.ttc", unique.font.filePath)
    }

    @Test
    fun familyNameAloneIsAmbiguousAcrossTheFacesOfTheFamily() {
        val result = helveticaRegistry().resolve(familyName = "Helvetica")

        val ambiguous = assertIs<CoreTextFontResolution.Ambiguous>(result)
        assertEquals(4, ambiguous.candidates.size)
        assertEquals(
            setOf("Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique"),
            ambiguous.candidates.map { it.postScriptName }.toSet(),
        )
    }

    @Test
    fun familyNamePlusStyleNameNarrowsToASingleFace() {
        val result = helveticaRegistry().resolve(familyName = "Helvetica", styleName = "Oblique")

        val unique = assertIs<CoreTextFontResolution.Unique>(result)
        assertEquals("Helvetica-Oblique", unique.font.postScriptName)
    }

    @Test
    fun unknownNameResolvesToNone() {
        assertIs<CoreTextFontResolution.None>(helveticaRegistry().resolve(familyName = "NoSuchFamily"))
        assertIs<CoreTextFontResolution.None>(helveticaRegistry().resolve(postScriptName = "No-Such-PostScript"))
    }

    @Test
    fun providedCriteriaCombineWithAndSemantics() {
        // Right postScriptName but wrong family filter -> no match.
        assertIs<CoreTextFontResolution.None>(
            helveticaRegistry().resolve(familyName = "Times", postScriptName = "Helvetica-Bold"),
        )
        // Consistent criteria -> the single matching face.
        val unique = assertIs<CoreTextFontResolution.Unique>(
            helveticaRegistry().resolve(familyName = "Helvetica", postScriptName = "Helvetica-Bold"),
        )
        assertEquals("Helvetica-Bold", unique.font.postScriptName)
    }

    @Test
    fun postScriptNameMatchingIsCaseSensitive() {
        assertIs<CoreTextFontResolution.None>(helveticaRegistry().resolve(postScriptName = "helvetica-bold"))
    }

    @Test
    fun atLeastOneCriterionIsRequired() {
        assertFailsWith<IllegalArgumentException> { helveticaRegistry().resolve() }
        assertFailsWith<IllegalArgumentException> {
            helveticaRegistry().resolve(familyName = "  ", styleName = "", postScriptName = null)
        }
    }

    @Test
    fun ambiguousCandidatesKeepTheirRegistryOrder() {
        val ambiguous = assertIs<CoreTextFontResolution.Ambiguous>(helveticaRegistry().resolve(familyName = "Helvetica"))
        assertEquals(
            listOf("Helvetica", "Helvetica-Bold", "Helvetica-Oblique", "Helvetica-BoldOblique"),
            ambiguous.candidates.map { it.postScriptName },
        )
        assertTrue(ambiguous.candidates.all { it.familyName == "Helvetica" })
    }
}

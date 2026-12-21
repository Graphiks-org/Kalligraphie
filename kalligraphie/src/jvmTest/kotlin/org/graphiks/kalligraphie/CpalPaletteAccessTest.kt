package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.CpalPaletteOverride
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontFace
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantSnapshot
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.GlyphColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CpalPaletteAccessTest {
    @Test
    fun cpalPaletteReturnsADeclaredPaletteAndRefusesAnUnavailableIndex() {
        val face = openFace(BUNGEE_FIXTURE)

        val paletteZero = success(face.cpalPalette(0))
        assertEquals(0, paletteZero.index)
        assertEquals(listOf(GlyphColor(201, 9, 0), GlyphColor(255, 149, 128)), paletteZero.colors)
        val lastPalette = success(face.cpalPalette(8))
        assertEquals(8, lastPalette.index)

        // Bungee Color declares nine palettes: index 9 is beyond the last one.
        val failure = assertIs<FontOperationResult.Failure>(face.cpalPalette(9))
        assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
    }

    @Test
    fun cpalPaletteRefusesMissingTableAndNegativeIndex() {
        val plain = openFace(LIBERATION_FIXTURE)
        val missing = assertIs<FontOperationResult.Failure>(plain.cpalPalette(0))
        assertIs<FontError.UnsupportedRepresentationProfile>(missing.error)

        val color = openFace(BUNGEE_FIXTURE)
        // A negative index is the caller's mistake, not the font's: it is not reported as invalid font data.
        val negative = assertIs<FontError.FontDataFailure>(assertIs<FontOperationResult.Failure>(color.cpalPalette(-1)).error)
        assertEquals("font.cpal.invalid-palette-index", negative.code)
    }

    @Test
    fun effectiveCpalPaletteAppliesTheOverridesOfTheVariant() {
        val face = openFace(BUNGEE_FIXTURE)

        // Palette 0 declares (201, 9, 0) and (255, 149, 128): the variant replaces its second entry.
        val overridden = success(
            face.effectiveCpalPalette(
                FontRenderVariantSnapshot(cpalPaletteOverrides = listOf(CpalPaletteOverride(1, GlyphColor(0, 0, 255, 255)))),
            ),
        )
        assertEquals(0, overridden.index)
        assertEquals(listOf(GlyphColor(201, 9, 0), GlyphColor(0, 0, 255)), overridden.colors)

        val second = success(face.effectiveCpalPalette(FontRenderVariantSnapshot(cpalPaletteIndex = 1)))
        assertEquals(1, second.index)
        assertEquals(listOf(GlyphColor(255, 255, 255), GlyphColor(232, 232, 231)), second.colors)

        val unavailable = assertIs<FontOperationResult.Failure>(face.effectiveCpalPalette(FontRenderVariantSnapshot(cpalPaletteIndex = 9)))
        assertIs<FontError.UnsupportedRepresentationProfile>(unavailable.error)
    }

    private fun openFace(path: String): FontFace {
        val bytes = checkNotNull(javaClass.getResourceAsStream(path)) { "fixture font resource is missing: $path" }
            .use { input -> input.readBytes() }
        val catalog = success(Kalligraphie.embedded(bytes, FontSourceProvenance("CPAL palette access fixture")))
        return success(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
    }

    private fun <T> success(result: FontOperationResult<T>): T =
        assertIs<FontOperationResult.Success<T>>(result).value

    private companion object {
        const val BUNGEE_FIXTURE = "/fonts/bungee-color/BungeeColor-Regular.ttf"
        const val LIBERATION_FIXTURE = "/fonts/liberation/LiberationSans-Regular.ttf"
    }
}

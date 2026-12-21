package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class FontRenderVariantOverridesTest {
    private val red = GlyphColor(255, 0, 0, 255)
    private val green = GlyphColor(0, 255, 0, 255)
    private val blue = GlyphColor(0, 0, 255, 255)

    @Test
    fun overrideFreeSnapshotKeepsTheDefaultKey() {
        assertEquals(FontRenderVariantKey.default, FontRenderVariantSnapshot(cpalPaletteOverrides = emptyList()).key)
    }

    @Test
    fun keyDistinguishesOverrideSetsAndIgnoresTheirOrder() {
        val first = FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red), CpalPaletteOverride(1, blue))).key
        val sameSetOtherOrder = FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = listOf(CpalPaletteOverride(1, blue), CpalPaletteOverride(0, red))).key
        val otherSet = FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = listOf(CpalPaletteOverride(0, blue), CpalPaletteOverride(1, red))).key
        assertEquals(first, sameSetOtherOrder)
        assertNotEquals(first, otherSet)
        assertNotEquals(first, FontRenderVariantSnapshot(cpalPaletteIndex = 0).key)
    }

    @Test
    fun defaultPaletteWithOverridesHasItsOwnKey() {
        val variant = FontRenderVariantSnapshot(cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red)))
        assertNotEquals(FontRenderVariantKey.default, variant.key)
        assertNotEquals(FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red))).key, variant.key)
    }

    @Test
    fun laterOverrideWinsAndOutOfRangeIndexIsIgnored() {
        val palette = listOf(red, green, blue)
        val variant = FontRenderVariantSnapshot(
            cpalPaletteOverrides = listOf(CpalPaletteOverride(1, blue), CpalPaletteOverride(1, red), CpalPaletteOverride(9, green)),
        )
        assertEquals(listOf(red, red, blue), resolveCpalPalette(palette, variant.cpalPaletteOverrides))
        assertEquals(listOf(red, red, blue), variant.resolvePalette(palette))
        assertEquals(listOf(red, green, blue), palette)
    }

    @Test
    fun overrideFreeVariantReturnsThePaletteItself() {
        val palette = listOf(red, green)
        assertEquals(palette, FontRenderVariantSnapshot().resolvePalette(palette))
    }

    @Test
    fun overrideIndexMustBeNonNegative() {
        assertFailsWith<IllegalArgumentException> { CpalPaletteOverride(-1, red) }
    }

    @Test
    fun snapshotCopiesTheCallerOverrideList() {
        val overrides = mutableListOf(CpalPaletteOverride(0, red))
        val variant = FontRenderVariantSnapshot(cpalPaletteOverrides = overrides)
        overrides.clear()
        assertEquals(listOf(CpalPaletteOverride(0, red)), variant.cpalPaletteOverrides)
    }
}

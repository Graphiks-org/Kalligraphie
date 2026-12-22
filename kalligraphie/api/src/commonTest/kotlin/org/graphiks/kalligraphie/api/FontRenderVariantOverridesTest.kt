package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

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
        val palette = mutableListOf(red, green, blue)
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
        assertSame(palette, FontRenderVariantSnapshot().resolvePalette(palette))
        assertSame(palette, resolveCpalPalette(palette, emptyList()))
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

    @Test
    fun laterOverrideOfTheSameEntryIsTheStoredOne() {
        val variant = FontRenderVariantSnapshot(
            cpalPaletteOverrides = listOf(CpalPaletteOverride(1, blue), CpalPaletteOverride(1, red), CpalPaletteOverride(0, green)),
        )

        // The stored overrides are the effective ones: the last of each entry wins, sorted by entry.
        assertEquals(listOf(CpalPaletteOverride(0, green), CpalPaletteOverride(1, red)), variant.cpalPaletteOverrides)
    }

    @Test
    fun snapshotsThatPaintTheSameColorsAreEqualAndShareTheirKey() {
        val first = FontRenderVariantSnapshot(
            cpalPaletteIndex = 1,
            foregroundColor = blue,
            cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red), CpalPaletteOverride(1, green)),
        )
        val sameSelectionOtherOrder = FontRenderVariantSnapshot(
            cpalPaletteIndex = 1,
            foregroundColor = blue,
            cpalPaletteOverrides = listOf(CpalPaletteOverride(1, green), CpalPaletteOverride(0, red)),
        )

        assertEquals(first, sameSelectionOtherOrder)
        assertEquals(first.hashCode(), sameSelectionOtherOrder.hashCode())
        assertEquals(first.key, sameSelectionOtherOrder.key)
        assertNotEquals(first, first.copy(cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red))))
        assertNotEquals(first, first.copy(cpalPaletteIndex = 2))
        assertNotEquals(first, first.copy(foregroundColor = null))
    }

    @Test
    fun emptyOverridesEqualTheDefaultVariant() {
        assertEquals(FontRenderVariantSnapshot.default, FontRenderVariantSnapshot(cpalPaletteOverrides = emptyList()))
        assertEquals(FontRenderVariantSnapshot.default.hashCode(), FontRenderVariantSnapshot(cpalPaletteOverrides = emptyList()).hashCode())
        assertNotEquals(FontRenderVariantSnapshot.default, FontRenderVariantSnapshot(cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red))))
    }

    @Test
    fun copyKeepsEveryComponentAndReplacesOnlyTheGivenOnes() {
        val variant = FontRenderVariantSnapshot(
            cpalPaletteIndex = 1,
            foregroundColor = blue,
            cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red)),
        )

        assertEquals(variant, variant.copy())
        assertEquals(listOf(CpalPaletteOverride(1, green)), variant.copy(cpalPaletteOverrides = listOf(CpalPaletteOverride(1, green))).cpalPaletteOverrides)
        assertEquals(2, variant.copy(cpalPaletteIndex = 2).cpalPaletteIndex)
        assertEquals(blue, variant.copy(cpalPaletteIndex = 2).foregroundColor)
        assertEquals(null, variant.copy(foregroundColor = null).foregroundColor)
        assertEquals(1, variant.copy(foregroundColor = null).cpalPaletteIndex)
    }

    @Test
    fun destructuringYieldsTheThreeComponents() {
        val overrides = listOf(CpalPaletteOverride(0, red))

        val (index, foreground, actualOverrides) =
            FontRenderVariantSnapshot(cpalPaletteIndex = 1, foregroundColor = blue, cpalPaletteOverrides = overrides)

        assertEquals(1, index)
        assertEquals(blue, foreground)
        assertEquals(overrides, actualOverrides)
    }
}

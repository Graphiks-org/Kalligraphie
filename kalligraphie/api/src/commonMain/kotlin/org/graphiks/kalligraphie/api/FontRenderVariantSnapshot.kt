package org.graphiks.kalligraphie.api

/**
 * Immutable palette selected from a CPAL table.
 *
 * Colors are stored in CPAL entry order and copied into an immutable list, so a palette remains
 * stable after its catalog, resolver, or caller-owned source collection has gone away.
 */
public class CpalPaletteSnapshot(
    /** Zero-based palette index in the source CPAL table. */
    public val index: Int,
    colors: List<GlyphColor>,
) {
    /** Palette colors in their declared CPAL order. */
    public val colors: List<GlyphColor> = colors.immutableListSnapshot()

    init {
        require(index >= 0) { "CPAL palette index must be non-negative." }
        require(this.colors.isNotEmpty()) { "CPAL palette must contain at least one color." }
    }

    override fun equals(other: Any?): Boolean = other is CpalPaletteSnapshot && index == other.index && colors == other.colors

    override fun hashCode(): Int = 31 * index + colors.hashCode()

    override fun toString(): String = "CpalPaletteSnapshot(index=$index, colors=$colors)"
}

/**
 * One replacement applied to a selected CPAL palette.
 *
 * An override replaces the palette entry at [index] with [color]. A later override of the same
 * entry replaces an earlier one, and an override whose entry is absent from the palette is not
 * applied — the palette override rule of `SkFontArguments`.
 */
public class CpalPaletteOverride(
    /** Zero-based index of the replaced entry in the selected CPAL palette. */
    public val index: Int,
    /** Color replacing the palette entry. */
    public val color: GlyphColor,
) {
    init {
        require(index >= 0) { "CPAL palette override index must be non-negative." }
    }

    override fun equals(other: Any?): Boolean = other is CpalPaletteOverride && index == other.index && color == other.color

    override fun hashCode(): Int = 31 * index + color.hashCode()

    override fun toString(): String = "CpalPaletteOverride(index=$index, color=$color)"
}

/**
 * Applies [overrides] to [palette] in list order: each override replaces the entry of its index,
 * an override whose index is out of range is ignored, and a later override of the same index wins.
 *
 * Returns [palette] itself when [overrides] is empty, otherwise a new immutable list.
 */
public fun resolveCpalPalette(palette: List<GlyphColor>, overrides: List<CpalPaletteOverride>): List<GlyphColor> {
    if (overrides.isEmpty()) return palette
    val resolved = palette.toMutableList()
    for (entry in overrides) {
        if (entry.index < resolved.size) resolved[entry.index] = entry.color
    }
    return resolved.immutableListSnapshot()
}

/** Effective overrides: the last override of each entry wins, sorted by entry index. */
private fun List<CpalPaletteOverride>.effectiveOverrides(): List<CpalPaletteOverride> =
    associate { entry -> entry.index to entry.color }
        .entries
        .sortedBy { it.key }
        .map { entry -> CpalPaletteOverride(entry.key, entry.value) }
        .immutableListSnapshot()

/**
 * Geometry-neutral visual selection used while materializing a font asset.
 *
 * The snapshot selects one CPAL palette, an exact foreground color, and the overrides applied to
 * that palette, without adding renderer effects such as stroke, shadow, hinting, or device
 * transforms. Its [key] participates in glyph-representation and certificate identity but never
 * in shaping or text geometry.
 *
 * The class is written by hand instead of `data class` so that [cpalPaletteOverrides] can be an
 * immutable copy of the caller's list. Equality, `toString`, `copy`, and the `componentN`
 * functions keep the `data class` contract. Two snapshots that paint the same colors are equal
 * and share the same [key].
 */
public class FontRenderVariantSnapshot(
    /** Zero-based CPAL palette index selected for a color glyph, or `null` for the font default. */
    public val cpalPaletteIndex: Int? = null,
    /** Exact foreground color used where an OpenType paint route requests it, or `null` when absent. */
    public val foregroundColor: GlyphColor? = null,
    cpalPaletteOverrides: List<CpalPaletteOverride> = emptyList(),
) {
    /**
     * Overrides applied to the selected palette, as an immutable list of the effective overrides:
     * the last override of each entry wins, sorted by entry index. Empty by default.
     */
    public val cpalPaletteOverrides: List<CpalPaletteOverride> = cpalPaletteOverrides.effectiveOverrides()

    init {
        require(cpalPaletteIndex == null || cpalPaletteIndex >= 0) { "CPAL palette index must be non-negative." }
    }

    /**
     * Canonical key for this geometry-neutral selection. An override-free selection keeps its
     * historical key; overrides append the effective overrides, sorted by index.
     */
    public val key: FontRenderVariantKey =
        // `this.` matters: inside an initializer the constructor parameter of the same name is still in scope.
        if (cpalPaletteIndex == null && foregroundColor == null && this.cpalPaletteOverrides.isEmpty()) {
            FontRenderVariantKey.default
        } else {
            FontRenderVariantKey(
                buildString {
                    append("cpal:")
                    append(cpalPaletteIndex ?: "default")
                    append(";foreground:")
                    foregroundColor?.let { color -> append("${color.red},${color.green},${color.blue},${color.alpha}") } ?: append("none")
                    if (this@FontRenderVariantSnapshot.cpalPaletteOverrides.isNotEmpty()) {
                        append(";overrides:")
                        append(
                            this@FontRenderVariantSnapshot.cpalPaletteOverrides.joinToString("|") { entry ->
                                "${entry.index}:${entry.color.red},${entry.color.green},${entry.color.blue},${entry.color.alpha}"
                            },
                        )
                    }
                },
            )
        }

    /** Applies [cpalPaletteOverrides] to [palette]; returns [palette] itself when there are none. */
    public fun resolvePalette(palette: List<GlyphColor>): List<GlyphColor> = resolveCpalPalette(palette, cpalPaletteOverrides)

    /** Copies this selection, replacing each component that is given. */
    public fun copy(
        cpalPaletteIndex: Int? = this.cpalPaletteIndex,
        foregroundColor: GlyphColor? = this.foregroundColor,
        cpalPaletteOverrides: List<CpalPaletteOverride> = this.cpalPaletteOverrides,
    ): FontRenderVariantSnapshot = FontRenderVariantSnapshot(cpalPaletteIndex, foregroundColor, cpalPaletteOverrides)

    /** First component: the selected CPAL palette index, or `null` for the font default. */
    public operator fun component1(): Int? = cpalPaletteIndex

    /** Second component: the exact foreground color, or `null` when absent. */
    public operator fun component2(): GlyphColor? = foregroundColor

    /** Third component: the effective overrides applied to the selected palette. */
    public operator fun component3(): List<CpalPaletteOverride> = cpalPaletteOverrides

    override fun equals(other: Any?): Boolean =
        other is FontRenderVariantSnapshot &&
            cpalPaletteIndex == other.cpalPaletteIndex &&
            foregroundColor == other.foregroundColor &&
            cpalPaletteOverrides == other.cpalPaletteOverrides

    override fun hashCode(): Int {
        var result = cpalPaletteIndex.hashCode()
        result = 31 * result + foregroundColor.hashCode()
        return 31 * result + cpalPaletteOverrides.hashCode()
    }

    override fun toString(): String =
        "FontRenderVariantSnapshot(cpalPaletteIndex=$cpalPaletteIndex, foregroundColor=$foregroundColor, cpalPaletteOverrides=$cpalPaletteOverrides)"

    /** Default visual selection with no explicit palette, foreground color, or override. */
    public companion object {
        /** Standard geometry-neutral default variant. */
        public val default: FontRenderVariantSnapshot = FontRenderVariantSnapshot()
    }
}

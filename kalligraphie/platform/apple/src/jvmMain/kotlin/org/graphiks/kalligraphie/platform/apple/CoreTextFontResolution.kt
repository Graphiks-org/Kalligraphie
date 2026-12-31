package org.graphiks.kalligraphie.platform.apple

/**
 * Outcome of resolving a name query against the platform's activated font registry.
 *
 * Resolution reads only the registry descriptors ([CoreTextRegisteredFont]); it never
 * reads font bytes and never creates a platform font handle.
 */
public sealed interface CoreTextFontResolution {
    /** Exactly one registered face matches the query. */
    public data class Unique(val font: CoreTextRegisteredFont) : CoreTextFontResolution

    /**
     * Several registered faces match the query, in registry order. The caller must
     * disambiguate (typically by supplying a more specific query) rather than guess.
     */
    public data class Ambiguous(val candidates: List<CoreTextRegisteredFont>) : CoreTextFontResolution

    /** No registered face matches the query. */
    public data object None : CoreTextFontResolution
}

/**
 * Resolves activated faces by name against this registry.
 *
 * Every provided, non-blank criterion must match (AND semantics):
 * - [postScriptName] is the exact, case-sensitive per-face identifier;
 * - [familyName] and [styleName] are matched exactly as reported by the registry.
 *
 * Because the registry reports one descriptor per face, a bare [familyName] commonly
 * matches several faces and yields [CoreTextFontResolution.Ambiguous]; adding a
 * [styleName] or the exact [postScriptName] narrows to [CoreTextFontResolution.Unique].
 *
 * @throws IllegalArgumentException when no criterion is provided.
 */
public fun CoreTextFontRegistry.resolve(
    familyName: String? = null,
    styleName: String? = null,
    postScriptName: String? = null,
): CoreTextFontResolution {
    val family = familyName?.takeIf(String::isNotBlank)
    val style = styleName?.takeIf(String::isNotBlank)
    val postScript = postScriptName?.takeIf(String::isNotBlank)
    require(family != null || style != null || postScript != null) {
        "At least one of familyName, styleName or postScriptName must be provided."
    }
    val matches = availableFonts().filter { font ->
        (family == null || font.familyName == family) &&
            (style == null || font.styleName == style) &&
            (postScript == null || font.postScriptName == postScript)
    }
    return when (matches.size) {
        0 -> CoreTextFontResolution.None
        1 -> CoreTextFontResolution.Unique(matches[0])
        else -> CoreTextFontResolution.Ambiguous(matches)
    }
}

@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontFaceRecord
import org.graphiks.kalligraphie.api.FontFaceStyle
import org.graphiks.kalligraphie.api.FontSlant
import org.graphiks.kalligraphie.api.immutableListSnapshot
import kotlin.math.abs

/** `meta` script/language tags of one face; both lists are immutable snapshots. */
public class FontLanguageTags(
    /** `dlng`: scripts and languages the font was designed for. */
    designLanguages: List<String> = emptyList(),
    /** `slng`: scripts and languages the font supports. */
    supportedLanguages: List<String> = emptyList(),
) {
    /** Scripts and languages the font was designed for. */
    public val designLanguages: List<String> = designLanguages.immutableListSnapshot()

    /** Scripts and languages the font supports. */
    public val supportedLanguages: List<String> = supportedLanguages.immutableListSnapshot()

    override fun equals(other: Any?): Boolean =
        other is FontLanguageTags && designLanguages == other.designLanguages && supportedLanguages == other.supportedLanguages

    override fun hashCode(): Int = 31 * designLanguages.hashCode() + supportedLanguages.hashCode()

    override fun toString(): String = "FontLanguageTags(designLanguages=$designLanguages, supportedLanguages=$supportedLanguages)"

    public companion object {
        /** Value used for a face without usable `meta` tags. */
        public val empty: FontLanguageTags = FontLanguageTags()
    }
}

/** Caller-owned policy of a [FontCatalogSelector]; nothing here depends on the operating system. */
public class FontCatalogSelectorOptions(
    /** Generic-family aliases keyed by requested family name; each target list keeps its priority order. */
    familyAliases: Map<String, List<String>> = emptyMap(),
    /**
     * Decides which family names are visible. It is called once per stored family name of each face
     * (name ID 1 and the typographic name ID 16) when the selector is built, never with the
     * spelling a caller passes later. A hidden name is neither listed nor matched directly, and a
     * face whose name ID 1 is hidden is never used as a fallback. An alias still reaches its
     * targets, hidden or not.
     */
    public val includeFamily: (String) -> Boolean = { true },
    /** Whether faces that declare no representation route are left out of every result. */
    public val requireRenderRoute: Boolean = true,
    /**
     * Overrides and additions to the default script of a BCP 47 language subtag, keyed by the
     * lowercase subtag and valued with an ISO 15924 script tag such as `Latn`.
     */
    defaultScripts: Map<String, String> = emptyMap(),
) {
    /** Normalized aliases; see [FontCatalogSelector] for the name normalization. */
    public val familyAliases: Map<String, List<String>> =
        familyAliases.entries.associate { (name, targets) ->
            normalizeFamilyName(name) to targets.map(::normalizeFamilyName).immutableListSnapshot()
        }

    /** Default script of each known BCP 47 language subtag, keyed by the lowercase subtag. */
    public val defaultScripts: Map<String, String> =
        DEFAULT_LANGUAGE_SCRIPTS + defaultScripts.entries.associate { it.key.lowercase() to scriptTagCase(it.value) }
}

/**
 * Portable family, style and character matching over face records, with deterministic results.
 *
 * Family names are compared without regard to case and inner whitespace, as style sheets and font
 * managers do. Style matching follows the CSS Fonts 4 search: width first, then posture, then
 * weight. A requested family is resolved through its alias targets in priority order before the
 * family of that name itself; the first one holding a matching face wins. Names rejected by
 * [FontCatalogSelectorOptions.includeFamily] are reachable only through an alias.
 *
 * The selector owns no font data: [languageTags] supplies the `meta` tags of a face and [covers]
 * decides whether a face draws a character, so a catalog can answer from headers alone.
 *
 * @param faces face records in provider order; ties keep that order.
 * @param languageTags `meta` `dlng`/`slng` tags of a face, empty when it declares none.
 * @param covers whether a face maps a Unicode scalar value to a non-zero glyph.
 * @param options aliases, visibility filter and language defaults.
 */
public class FontCatalogSelector(
    faces: List<FontFaceRecord>,
    languageTags: (FontFaceRecord) -> FontLanguageTags,
    covers: (FontFaceRecord, Int) -> Boolean,
    options: FontCatalogSelectorOptions = FontCatalogSelectorOptions(),
) {
    /** One family name of a face: its normalized key, the stored spelling and that spelling's visibility. */
    private class FamilyName(val key: String, val spelling: String, val visible: Boolean)

    private class Face(
        val record: FontFaceRecord,
        /** The family names of the face: name ID 1 first, then the typographic name when one exists. */
        val names: List<FamilyName>,
        /** Whether name ID 1 is visible; it decides whether the face may be used as a fallback. */
        val listed: Boolean,
        /** Whether the face may be returned: it declares a route, or routes were not required. */
        val admitted: Boolean,
        val design: List<LanguageTag>,
        val supported: List<LanguageTag>,
    ) {
        fun carries(key: String): Boolean = names.any { it.key == key }

        fun exposes(key: String): Boolean = names.any { it.key == key && it.visible }
    }

    /** Sort keys of a fallback candidate, computed once per request. */
    private class Ranked(val language: Int, val distance: Int, val face: Face)

    private val aliases: Map<String, List<String>> = options.familyAliases.toMap()
    private val defaultScripts: Map<String, String> = options.defaultScripts.toMap()
    private val covers: (FontFaceRecord, Int) -> Boolean = covers
    private val faces: List<Face> = faces.map { record ->
        val metadata = record.metadata
        val tags = languageTags(record)
        val capabilities = record.capabilities
        val renderable = capabilities.outline || capabilities.paintGraph || capabilities.bitmap || capabilities.platformHandle
        // Every stored name is shown to the visibility filter exactly once.
        val names = listOfNotNull(metadata.familyName, metadata.typographicFamilyName)
            .map { stored -> FamilyName(normalizeFamilyName(stored), stored, options.includeFamily(stored)) }
            .distinctBy { it.key }
        Face(
            record = record,
            names = names,
            listed = names.first().visible,
            admitted = renderable || !options.requireRenderRoute,
            design = tags.designLanguages.mapNotNull { parseLanguageTag(it, defaultScripts) },
            supported = tags.supportedLanguages.mapNotNull { parseLanguageTag(it, defaultScripts) },
        )
    }

    /** Sorted visible family names of the admitted faces, including typographic (name ID 16) names. */
    public fun familyNames(): List<String> {
        val listed = LinkedHashMap<String, String>()
        for (face in faces) {
            if (!face.admitted) continue
            for (name in face.names) {
                if (name.visible && name.key !in listed) listed[name.key] = name.spelling
            }
        }
        return listed.values.sorted()
    }

    /** Faces of [family] in provider order, with alias targets first and in their priority order. */
    public fun facesOfFamily(family: String): List<FontFaceRecord> {
        val name = normalizeFamilyName(family)
        val selected = ArrayList<Face>()
        for (target in aliases[name].orEmpty()) addCarrying(selected, target)
        addExposing(selected, name)
        return selected.map { it.record }
    }

    /**
     * Returns the face of [family] that best matches [style], or `null` when no alias target and
     * no visible family of that name holds one.
     */
    public fun matchFamilyStyle(family: String, style: FontFaceStyle = FontFaceStyle()): FontFaceRecord? {
        val name = normalizeFamilyName(family)
        for (target in aliases[name].orEmpty()) {
            bestStyleMatch(carrying(target), style)?.let { return it.record }
        }
        return bestStyleMatch(exposing(name), style)?.record
    }

    /**
     * Returns the face that draws [codePoint] for [family], or the best fallback in the catalog.
     *
     * Each alias target, then the family itself, is used when one of its faces covers the
     * character; the best style match among those covering faces wins. Otherwise the admitted
     * faces whose name ID 1 is visible are ranked by the earliest matching tag of [bcp47] (a
     * `dlng` match ahead of an `slng` match), then by style proximity. An invalid scalar value, or
     * a character no eligible face draws, returns `null`.
     */
    public fun matchCharacter(
        family: String?,
        bcp47: List<String> = emptyList(),
        codePoint: Int,
        style: FontFaceStyle = FontFaceStyle(),
    ): FontFaceRecord? {
        if (codePoint !in 0..0x10FFFF || codePoint in 0xD800..0xDFFF) return null
        if (family != null) {
            val name = normalizeFamilyName(family)
            for (target in aliases[name].orEmpty()) {
                bestStyleMatch(carrying(target).filter { covers(it.record, codePoint) }, style)?.let { return it.record }
            }
            bestStyleMatch(exposing(name).filter { covers(it.record, codePoint) }, style)?.let { return it.record }
        }
        val requests = bcp47.mapNotNull { parseLanguageTag(it, defaultScripts) }
        val ranked = faces.asSequence()
            .filter { it.admitted && it.listed }
            .map { Ranked(languageRank(it, requests), styleDistance(it.record.metadata.style, style), it) }
            .sortedWith(compareBy({ it.language }, { it.distance }))
        for (candidate in ranked) {
            if (covers(candidate.face.record, codePoint)) return candidate.face.record
        }
        return null
    }

    private fun addCarrying(selected: MutableList<Face>, target: String) {
        for (face in carrying(target)) {
            if (face !in selected) selected += face
        }
    }

    private fun addExposing(selected: MutableList<Face>, name: String) {
        for (face in exposing(name)) {
            if (face !in selected) selected += face
        }
    }

    /** Admitted faces carrying [key], whatever the visibility of that name: an alias reaches hidden names. */
    private fun carrying(key: String): List<Face> = faces.filter { it.admitted && it.carries(key) }

    /** Admitted faces that carry [key] as one of their own names and expose that name. */
    private fun exposing(key: String): List<Face> = faces.filter { it.admitted && it.exposes(key) }

    /** CSS Fonts 4 style matching: width first, then posture, then weight; exact ties keep provider order. */
    private fun bestStyleMatch(candidates: List<Face>, style: FontFaceStyle): Face? {
        if (candidates.isEmpty()) return null
        val widths = candidates.map { it.record.metadata.style.width }.distinct()
        val width = pickWidth(widths, style.width)
        val byWidth = candidates.filter { it.record.metadata.style.width == width }
        val slant = pickSlant(byWidth.map { it.record.metadata.style.slant }.distinct(), style.slant)
        val bySlant = byWidth.filter { it.record.metadata.style.slant == slant }
        val weight = pickWeight(bySlant.map { it.record.metadata.style.weight }.distinct(), style.weight)
        return bySlant.first { it.record.metadata.style.weight == weight }
    }

    /** Rank of a face for the requested languages: lower is better; a non-matching face ranks last. */
    private fun languageRank(face: Face, requests: List<LanguageTag>): Int {
        var best = requests.size * 2
        requests.forEachIndexed { index, request ->
            if (face.design.any { it.matches(request) }) best = minOf(best, index * 2)
            else if (face.supported.any { it.matches(request) }) best = minOf(best, index * 2 + 1)
        }
        return best
    }

    public companion object
}

/**
 * Width search of CSS Fonts 4, expressed in `OS/2.usWidthClass` steps where `5` is normal: an exact
 * width wins; at or below normal, narrower widths are tried first, wider ones afterwards.
 */
private fun pickWidth(widths: List<Int>, desired: Int): Int {
    if (desired in widths) return desired
    val narrower = widths.filter { it < desired }.maxOrNull()
    val wider = widths.filter { it > desired }.minOrNull()
    return if (desired <= 5) narrower ?: wider ?: widths.first() else wider ?: narrower ?: widths.first()
}

/**
 * Posture search of CSS Fonts 4: the requested posture wins; `italic` and `oblique` stand in for
 * each other, and a request for `normal` prefers `oblique`, the posture closest to upright.
 */
private fun pickSlant(slants: List<FontSlant>, desired: FontSlant): FontSlant {
    if (desired in slants) return desired
    // `normal` prefers the oblique posture; italic and oblique stand in for each other.
    val preference = when (desired) {
        FontSlant.UPRIGHT -> listOf(FontSlant.OBLIQUE, FontSlant.ITALIC)
        FontSlant.ITALIC -> listOf(FontSlant.OBLIQUE, FontSlant.UPRIGHT)
        FontSlant.OBLIQUE -> listOf(FontSlant.ITALIC, FontSlant.UPRIGHT)
    }
    return preference.firstOrNull { it in slants } ?: slants.first()
}

/**
 * Weight search of CSS Fonts 4: an exact weight wins; below 400 lighter weights come first, above
 * 500 heavier ones, and in between the weights from the request up to 500 are tried upwards.
 */
private fun pickWeight(weights: List<Int>, desired: Int): Int {
    if (desired in weights) return desired
    val lighter = weights.filter { it < desired }.maxOrNull()
    val heavier = weights.filter { it > desired }.minOrNull()
    return when {
        desired < 400 -> lighter ?: heavier ?: weights.first()
        desired > 500 -> heavier ?: lighter ?: weights.first()
        else -> weights.filter { it in desired..500 }.minOrNull()
            ?: lighter
            ?: weights.filter { it > 500 }.minOrNull()
            ?: weights.first()
    }
}

/** Distance used only to order fallback faces: posture first, then weight, then width. */
private fun styleDistance(left: FontFaceStyle, right: FontFaceStyle): Int =
    slantDistance(left.slant, right.slant) * 1_000_000 + abs(left.weight - right.weight) * 1_000 + abs(left.width - right.width)

private fun slantDistance(left: FontSlant, right: FontSlant): Int =
    if (left == right) 0 else if (left == FontSlant.UPRIGHT || right == FontSlant.UPRIGHT) 2 else 1

/** BCP 47 language and ISO 15924 script of one `meta` entry or requested tag; either may be unknown. */
private class LanguageTag(val language: String?, val script: String?) {
    /**
     * Two tags name the same script when both know it, whatever their languages: a `zh-Hans` font
     * is no preference for `zh-Hant`. When one side does not say which script it means, only an
     * equal language relates them.
     */
    fun matches(other: LanguageTag): Boolean =
        if (script != null && other.script != null) script == other.script
        else language != null && language == other.language
}

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

/**
 * Reads a script tag (`Jpan`) or a BCP 47 language tag (`ja`, `zh-Hans`, `en-US`) following the
 * grammar: language, extended language subtags, script, region. Anything after the region,
 * including `-u-` extensions and `-x-` private use, is ignored. A language without an explicit
 * script takes the script configured for it; the `TW`, `HK` and `MO` regions select `Hant`.
 * Returns `null` for input that names neither a script nor a language.
 */
private fun parseLanguageTag(tag: String, defaultScripts: Map<String, String>): LanguageTag? {
    val subtags = tag.trim().split('-')
    // An empty subtag (a leading, trailing or doubled dash) is malformed input, not a tag.
    if (subtags.any(String::isEmpty)) return null
    val head = subtags.first()
    if (!head.all(Char::isAsciiLetter)) return null
    // A four-letter primary subtag is a script, the form the `meta` table allows beside language tags.
    if (head.length == 4) return LanguageTag(null, scriptTagCase(head))
    if (head.length !in 2..8) return null
    var position = 1
    while (position < subtags.size && position <= 3 && subtags[position].length == 3 && subtags[position].all(Char::isAsciiLetter)) {
        position++
    }
    val explicitScript = subtags.getOrNull(position)
        ?.takeIf { it.length == 4 && it.all(Char::isAsciiLetter) }
        ?.let(::scriptTagCase)
    if (explicitScript != null) position++
    val region = subtags.getOrNull(position)
        ?.takeIf { (it.length == 2 && it.all(Char::isAsciiLetter)) || (it.length == 3 && it.all(Char::isDigit)) }
        ?.uppercase()
    val language = head.lowercase()
    val script = explicitScript ?: if (language == "zh" && region in TRADITIONAL_CHINESE_REGIONS) "Hant" else defaultScripts[language]
    return LanguageTag(language, script)
}

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun scriptTagCase(tag: String): String = tag.lowercase().replaceFirstChar { it.uppercase() }

private val FAMILY_NAME_WHITESPACE = Regex("\\s+")

/** Lowercases and collapses inner whitespace, as font family names are compared in practice. */
private fun normalizeFamilyName(name: String): String =
    name.trim().split(FAMILY_NAME_WHITESPACE).filter(String::isNotEmpty).joinToString(" ").lowercase()

/**
 * Default scripts of common BCP 47 language subtags, from the CLDR likely-subtag data. The table
 * is a baseline, not a complete registry; [FontCatalogSelectorOptions.defaultScripts] extends it.
 */
private val DEFAULT_LANGUAGE_SCRIPTS: Map<String, String> = buildMap {
    fun script(tag: String, languages: String) {
        for (language in languages.split(' ')) put(language, tag)
    }
    script("Arab", "ar fa ur ps sd ug ckb skr glk ks")
    script("Hebr", "he yi lad")
    script("Thaa", "dv")
    script("Deva", "hi mr ne sa kok mai doi brx")
    script("Beng", "bn as mni")
    script("Guru", "pa")
    script("Gujr", "gu")
    script("Orya", "or")
    script("Taml", "ta")
    script("Telu", "te")
    script("Knda", "kn")
    script("Mlym", "ml")
    script("Sinh", "si")
    script("Thai", "th")
    script("Laoo", "lo")
    script("Khmr", "km")
    script("Mymr", "my")
    script("Ethi", "am ti wal")
    script("Armn", "hy")
    script("Geor", "ka")
    script("Grek", "el")
    script("Cyrl", "ru bg uk sr mk be kk ky tg mn tt ba cv os ab sah ce udm chm bua xal lez tab kum krc")
    script("Kore", "ko")
    script("Jpan", "ja")
    script("Hans", "zh hak gan")
    script("Hant", "yue")
    script("Tibt", "bo")
    script("Cher", "chr")
    script("Cans", "iu cr oj")
    script(
        "Latn",
        "en fr de es it pt nl sv da fi no nb nn is pl cs sk hu ro tr id vi ms sw tl ca eu gl af sq lt lv et sl hr bs cy ga br co " +
            "rm fur oc la ht jv su uz az tk yo ig ha zu xh st tn ts ny sn rw lg ln kg ff ay qu gn eo ia ie vo fil pag ast om so",
    )
}

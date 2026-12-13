package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontFaceCapabilities
import org.graphiks.kalligraphie.api.FontFaceId
import org.graphiks.kalligraphie.api.FontFaceMetadata
import org.graphiks.kalligraphie.api.FontFaceRecord
import org.graphiks.kalligraphie.api.FontFaceStyle
import org.graphiks.kalligraphie.api.FontSlant
import org.graphiks.kalligraphie.api.FontSourceId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FontCatalogSelectorTest {
    @Test
    fun followsTheCssFontsFourWeightSearch() {
        assertEquals(500, selectedWeight(intArrayOf(300, 500), 400), "400..500: the weights up to 500 are tried upwards")
        assertEquals(400, selectedWeight(intArrayOf(400, 700), 500), "a request for 500 keeps the regular weight over bold")
        assertEquals(500, selectedWeight(intArrayOf(300, 400, 500, 700), 450))
        assertEquals(700, selectedWeight(intArrayOf(300, 400, 500, 700), 550), "above 500, heavier weights come first")
        assertEquals(300, selectedWeight(intArrayOf(300, 400, 500, 700), 350), "below 400, lighter weights come first")
        assertEquals(300, selectedWeight(intArrayOf(300, 400, 500, 700), 100))
        assertEquals(700, selectedWeight(intArrayOf(300, 400, 500, 700), 900))
    }

    @Test
    fun matchesWidthBeforePostureBeforeWeight() {
        val widths = Catalog()
        val narrowBold = widths.face("X", weight = 700, width = 4)
        val normalLight = widths.face("X", weight = 300, width = 5)
        assertEquals(
            normalLight,
            widths.select(narrowBold, normalLight).matchFamilyStyle("X", FontFaceStyle(weight = 700)),
            "width is matched before weight",
        )
        val postures = Catalog()
        val lightItalic = postures.face("Y", weight = 300, slant = FontSlant.ITALIC)
        val boldUpright = postures.face("Y", weight = 700)
        assertEquals(
            lightItalic,
            postures.select(lightItalic, boldUpright).matchFamilyStyle("Y", FontFaceStyle(weight = 700, slant = FontSlant.ITALIC)),
            "posture is matched before weight",
        )

        assertEquals(4, selectedWidth(intArrayOf(4, 6), 5), "at or below normal, narrower widths come first")
        assertEquals(6, selectedWidth(intArrayOf(6, 9), 5))
        assertEquals(9, selectedWidth(intArrayOf(6, 9), 7), "above normal, wider widths come first")
        assertEquals(6, selectedWidth(intArrayOf(4, 6), 7))
    }

    @Test
    fun followsTheCssFontsFourPostureSearch() {
        assertEquals(
            FontSlant.OBLIQUE,
            selectedSlant(listOf(FontSlant.ITALIC, FontSlant.OBLIQUE), FontSlant.UPRIGHT),
            "normal prefers oblique, the posture closest to upright",
        )
        assertEquals(FontSlant.OBLIQUE, selectedSlant(listOf(FontSlant.UPRIGHT, FontSlant.OBLIQUE), FontSlant.ITALIC))
        assertEquals(FontSlant.ITALIC, selectedSlant(listOf(FontSlant.UPRIGHT, FontSlant.ITALIC), FontSlant.OBLIQUE))
        assertEquals(FontSlant.UPRIGHT, selectedSlant(listOf(FontSlant.UPRIGHT), FontSlant.ITALIC))
    }

    @Test
    fun comparesFamilyNamesWithoutCaseOrInnerWhitespaceAndListsTypographicNames() {
        val catalog = Catalog()
        val plain = catalog.face("Demo Sans")
        val condensed = catalog.face("Demo Sans Condensed", width = 3, typographicFamily = "Demo  Sans")
        val selector = catalog.select(plain, condensed)

        assertEquals(plain, selector.matchFamilyStyle("demo   sans"), "inner whitespace collapses and case is ignored")
        assertEquals(condensed, selector.matchFamilyStyle(" DEMO SANS ", FontFaceStyle(width = 3)), "typographic names match too")
        assertEquals(listOf("Demo Sans", "Demo Sans Condensed"), selector.familyNames())
        assertNull(selector.matchFamilyStyle("Does Not Exist"))
    }

    @Test
    fun aliasTargetsKeepTheirPriorityOrderAndBypassTheVisibilityFilter() {
        val catalog = Catalog()
        val arial = catalog.face("Arial")
        val helvetica = catalog.face("Helvetica")
        val neue = catalog.face("Helvetica Neue")
        val hidden = catalog.face(".Hidden UI", draws = setOf(0x3042))
        val options = FontCatalogSelectorOptions(
            familyAliases = mapOf(
                "Sans-Serif" to listOf("Helvetica Neue", "Helvetica", "Arial"),
                "System UI" to listOf(".Hidden UI"),
            ),
            includeFamily = { name -> !name.startsWith(".") },
        )
        val selector = catalog.select(arial, helvetica, neue, hidden, options = options)

        assertEquals(neue, selector.matchFamilyStyle("sans-serif"), "the first alias target holding a face wins")
        assertEquals(listOf(neue, helvetica, arial), selector.facesOfFamily("sans-serif"), "alias order beats provider order")
        assertEquals(listOf("Arial", "Helvetica", "Helvetica Neue"), selector.familyNames(), "hidden families are not listed")
        assertNull(selector.matchFamilyStyle(".Hidden UI"), "a hidden family is not matched by its own name")
        assertNull(selector.matchFamilyStyle("HIDDEN UI"))
        assertEquals(hidden, selector.matchFamilyStyle("System UI"), "an explicit alias reaches a hidden family")
        assertNull(selector.matchCharacter(family = null, codePoint = 0x3042), "a hidden family is never a fallback")
    }

    @Test
    fun anAliasReachesItsTargetEvenWhenItNamesTheHiddenFamilyItself() {
        val catalog = Catalog()
        val hidden = catalog.face(".Hidden UI")
        val options = FontCatalogSelectorOptions(
            familyAliases = mapOf(".Hidden UI" to listOf(".Hidden UI")),
            includeFamily = { name -> !name.startsWith(".") },
        )
        val selector = catalog.select(hidden, options = options)

        assertEquals(hidden, selector.matchFamilyStyle(".hidden ui"), "an alias always reaches its target")
        assertEquals(listOf(hidden), selector.facesOfFamily(".Hidden UI"), "facesOfFamily and matchFamilyStyle agree")
    }

    @Test
    fun visibilityIsDecidedByTheStoredSpellingOfEachFamilyName() {
        val catalog = Catalog()
        val noto = catalog.face("Noto Sans")
        val other = catalog.face("Other", draws = setOf('A'.code, 0x2500))
        val selector = catalog.select(noto, other, options = FontCatalogSelectorOptions(includeFamily = { name -> name.startsWith("Noto") }))

        assertEquals(listOf("Noto Sans"), selector.familyNames())
        assertEquals(listOf(noto), selector.facesOfFamily("  NOTO   SANS "), "the caller's spelling does not decide visibility")
        assertEquals(noto, selector.matchFamilyStyle("noto sans"))
        assertEquals(noto, selector.matchCharacter(family = "NOTO SANS", codePoint = 'A'.code))
        assertNull(selector.matchFamilyStyle("Other"))
        assertEquals(noto, selector.matchCharacter(family = "other", codePoint = 'A'.code), "a hidden family is skipped, and the visible fallback answers")
        assertNull(selector.matchCharacter(family = null, codePoint = 0x2500), "a character only a hidden family draws has no match")
    }

    @Test
    fun everyQueryAppliesVisibilityAndRouteRequirementsTheSameWay() {
        val catalog = Catalog()
        val bare = catalog.face("Bare", renderable = false)
        assertTrue(catalog.select(bare).familyNames().isEmpty(), "a family without a route is left out of every result")
        assertEquals(listOf("Bare"), catalog.select(bare, options = FontCatalogSelectorOptions(requireRenderRoute = false)).familyNames())

        // The primary name decides fallback; each name decides its own listing and direct lookup.
        val hidden = catalog.face(".Hidden", typographicFamily = "Shown By Typography")
        val visible = { name: String -> !name.startsWith(".") }
        val exposed = catalog.select(hidden, options = FontCatalogSelectorOptions(includeFamily = visible))
        assertEquals(listOf("Shown By Typography"), exposed.familyNames())
        assertEquals(hidden, exposed.matchFamilyStyle("shown by typography"))
        assertEquals(listOf(hidden), exposed.facesOfFamily("shown by typography"))
        assertNull(exposed.matchFamilyStyle(".hidden"))
        assertNull(exposed.matchCharacter(family = null, codePoint = 'A'.code), "a hidden primary name is never a fallback")

        val other = Catalog()
        val shown = other.face("Shown", typographicFamily = ".Hidden Typography")
        val selective = other.select(shown, options = FontCatalogSelectorOptions(includeFamily = visible))
        assertEquals(listOf("Shown"), selective.familyNames())
        assertEquals(shown, selective.matchFamilyStyle("shown"))
        assertNull(selective.matchFamilyStyle(".hidden typography"))
    }

    @Test
    fun skipsFacesWithoutARenderRouteUnlessToldOtherwise() {
        val catalog = Catalog()
        val bare = catalog.face("Bare", renderable = false)
        assertNull(catalog.select(bare).matchFamilyStyle("Bare"))
        assertNull(catalog.select(bare).matchCharacter(family = null, codePoint = 'A'.code))
        val permissive = FontCatalogSelectorOptions(requireRenderRoute = false)
        assertEquals(bare, catalog.select(bare, options = permissive).matchFamilyStyle("Bare"))
    }

    @Test
    fun matchCharacterPrefersTheRequestedFamilyThenRanksFallbackByLanguage() {
        val catalog = Catalog()
        val latin = catalog.face("Latin Only")
        val hans = catalog.face("Han SC", designLanguages = listOf("Hans"), draws = HAN)
        val hant = catalog.face("Han TC", designLanguages = listOf("Hant"), draws = HAN)
        val japanese = catalog.face("Han JP", weight = 700, designLanguages = listOf("Jpan"), draws = HAN)
        val selector = catalog.select(latin, hans, hant, japanese)
        val han = 0x5203

        assertEquals(latin, selector.matchCharacter(family = "Latin Only", codePoint = 'A'.code))
        assertEquals(hant, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("zh-Hant"), codePoint = han))
        assertEquals(hant, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("zh-TW"), codePoint = han), "Traditional Chinese regions select Hant")
        assertEquals(hans, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("zh"), codePoint = han))
        assertEquals(japanese, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("ja"), codePoint = han))
        assertEquals(hans, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("zh-Hans", "ja"), codePoint = han), "the first requested language wins")
        assertEquals(japanese, selector.matchCharacter(family = "Latin Only", bcp47 = listOf("ja", "zh-Hans"), codePoint = han))
        assertEquals(hans, selector.matchCharacter(family = null, codePoint = han), "without a preference, provider order decides")

        assertNull(selector.matchCharacter(family = null, codePoint = 0x1F999), "a character nobody draws")
        assertNull(selector.matchCharacter(family = null, codePoint = 0xD800), "a surrogate is not a scalar value")
        assertNull(selector.matchCharacter(family = null, codePoint = -1))
        assertNull(selector.matchCharacter(family = null, codePoint = 0x110000))
    }

    @Test
    fun languageAndScriptTagsNeverMatchAcrossTwoKnownScripts() {
        val catalog = Catalog()
        val simplified = catalog.face("PingFang SC", designLanguages = listOf("zh-Hans"), draws = HAN)
        val traditional = catalog.face("PingFang TC", designLanguages = listOf("zh-Hant"), draws = HAN)
        val selector = catalog.select(simplified, traditional)

        assertEquals(traditional, selector.matchCharacter(family = null, bcp47 = listOf("zh-Hant"), codePoint = HAN_CHARACTER), "a zh-Hans entry is not preferred for zh-Hant")
        assertEquals(traditional, selector.matchCharacter(family = null, bcp47 = listOf("zh-TW"), codePoint = HAN_CHARACTER))
        assertEquals(simplified, selector.matchCharacter(family = null, bcp47 = listOf("zh-Hans"), codePoint = HAN_CHARACTER))
        assertEquals(simplified, selector.matchCharacter(family = null, bcp47 = listOf("zh"), codePoint = HAN_CHARACTER), "a zh-Hant entry is not preferred for plain zh")
        assertEquals(simplified, selector.matchCharacter(family = null, codePoint = HAN_CHARACTER), "without a request, provider order holds")

        val unspecified = Catalog()
        val plain = unspecified.face("Han Unspecified", designLanguages = listOf("zh"), draws = HAN)
        val cantonese = unspecified.face("Han Cantonese", designLanguages = listOf("yue"), draws = HAN)
        assertEquals(
            cantonese,
            unspecified.select(plain, cantonese).matchCharacter(family = null, bcp47 = listOf("zh-Hant"), codePoint = HAN_CHARACTER),
            "zh defaults to Hans, so an entry that only says zh yields to an explicit Hant entry",
        )
        assertEquals(plain, unspecified.select(plain, cantonese).matchCharacter(family = null, bcp47 = listOf("zh-Hans"), codePoint = HAN_CHARACTER))
    }

    @Test
    fun extensionAndPrivateUseSubtagsAreNotScripts() {
        val catalog = Catalog()
        val hebrew = catalog.face("Hebrew", designLanguages = listOf("Hebr"), draws = setOf(0x25A0))
        val latin = catalog.face("Latin", designLanguages = listOf("Latn"), draws = setOf(0x25A0))
        val selector = catalog.select(hebrew, latin)
        assertEquals(latin, selector.matchCharacter(family = null, bcp47 = listOf("en-US-u-ca-hebr"), codePoint = 0x25A0), "a calendar extension is not a script")
        assertEquals(latin, selector.matchCharacter(family = null, bcp47 = listOf("en-US-x-test"), codePoint = 0x25A0), "a private-use subtag is not a script")

        val chinese = Catalog()
        val simplified = chinese.face("Han SC", designLanguages = listOf("zh-Hans"), draws = HAN)
        val traditional = chinese.face("Han TC", designLanguages = listOf("zh-Hant"), draws = HAN)
        assertEquals(traditional, chinese.select(simplified, traditional).matchCharacter(family = null, bcp47 = listOf("zh-TW-x-test"), codePoint = HAN_CHARACTER), "the region still selects Hant")
        assertEquals(simplified, chinese.select(simplified, traditional).matchCharacter(family = null, bcp47 = listOf("x-private", "12345"), codePoint = HAN_CHARACTER), "tags without a language or a script rank nothing")
    }

    @Test
    fun languageRankingAcceptsScriptAndLanguageTagsAndLetsCallersExtendTheDefaults() {
        val scripts = Catalog()
        val designed = scripts.face("Designed", designLanguages = listOf("Grek"), draws = setOf(0x237))
        val supported = scripts.face("Supported", supportedLanguages = listOf("Grek"), draws = setOf(0x237))
        assertEquals(
            designed,
            scripts.select(supported, designed).matchCharacter(family = null, bcp47 = listOf("el"), codePoint = 0x237),
            "a dlng match outranks an slng match",
        )
        assertEquals(supported, scripts.select(supported, designed).matchCharacter(family = null, codePoint = 0x237), "without a request, provider order holds")

        val forms = Catalog()
        val scriptEntry = forms.face("Script Entry", designLanguages = listOf("Latn"), draws = setOf(0x25A0))
        val languageEntry = forms.face("Language Entry", designLanguages = listOf("en"), draws = setOf(0x25A0))
        val cyrillic = forms.face("Cyrillic Entry", designLanguages = listOf("Cyrl"), draws = setOf(0x25A0))
        assertEquals(
            scriptEntry,
            forms.select(scriptEntry, languageEntry).matchCharacter(family = null, bcp47 = listOf("en"), codePoint = 0x25A0),
            "a script entry matches a language request through its default script",
        )
        assertEquals(
            cyrillic,
            forms.select(languageEntry, scriptEntry, cyrillic).matchCharacter(family = null, bcp47 = listOf("en-Cyrl"), codePoint = 0x25A0),
            "an entry whose default script is known does not match another script of the same language",
        )
        assertEquals(
            cyrillic,
            forms.select(cyrillic, languageEntry, scriptEntry).matchCharacter(
                family = null,
                bcp47 = listOf("-Latn", "Latn-", "en-", "en--US", "--en", "x-", ""),
                codePoint = 0x25A0,
            ),
            "malformed tags rank nothing, so provider order holds",
        )

        val unknown = Catalog()
        val other = unknown.face("Other", draws = setOf(0x2C81))
        val regional = unknown.face("Regional", designLanguages = listOf("qq"), draws = setOf(0x2C81))
        assertEquals(
            regional,
            unknown.select(other, regional).matchCharacter(family = null, bcp47 = listOf("qq-Arab"), codePoint = 0x2C81),
            "a language without a default script still matches by language",
        )

        val extended = Catalog()
        val coptic = extended.face("Coptic", designLanguages = listOf("Copt"), draws = setOf(0x2C81))
        val rest = extended.face("Other", draws = setOf(0x2C81))
        assertEquals(
            coptic,
            extended.select(rest, coptic, options = FontCatalogSelectorOptions(defaultScripts = mapOf("QQ" to "copt")))
                .matchCharacter(family = null, bcp47 = listOf("qq"), codePoint = 0x2C81),
            "a caller can teach the selector a language",
        )
    }

    @Test
    fun fallbackAppliesStyleProximityAfterTheLanguageRank() {
        val catalog = Catalog()
        val regular = catalog.face("Up Regular", draws = setOf(0x2603))
        val bold = catalog.face("Up Bold", weight = 700, draws = setOf(0x2603))
        val italic = catalog.face("Italic", slant = FontSlant.ITALIC, draws = setOf(0x2603))
        val selector = catalog.select(regular, bold, italic)
        val snowman = 0x2603

        assertEquals(bold, selector.matchCharacter(family = null, codePoint = snowman, style = FontFaceStyle(weight = 700)))
        assertEquals(italic, selector.matchCharacter(family = null, codePoint = snowman, style = FontFaceStyle(slant = FontSlant.ITALIC)))
        assertEquals(regular, selector.matchCharacter(family = null, codePoint = snowman), "an exact style keeps provider order")
    }

    @Test
    fun keepsARequestedFamilyOnlyThroughAFaceThatDrawsTheCharacter() {
        val catalog = Catalog()
        val bold = catalog.face("F", weight = 700, draws = setOf('A'.code))
        val regular = catalog.face("F", draws = setOf('A'.code, 0x2500))
        assertEquals(
            regular,
            catalog.select(bold, regular).matchCharacter(family = "F", codePoint = 0x2500, style = FontFaceStyle(weight = 700)),
            "the family is used through the face that covers the character",
        )
    }

    @Test
    fun keepsItsOwnCopiesOfTheCallerOptions() {
        val catalog = Catalog()
        val first = catalog.face("A")
        val second = catalog.face("B")
        val aliases = mutableMapOf<String, List<String>>("g" to listOf("A"))
        val options = FontCatalogSelectorOptions(familyAliases = aliases)
        val selector = catalog.select(first, second, options = options)
        aliases["g"] = listOf("B")
        (options.familyAliases as MutableMap<String, List<String>>).clear()

        assertEquals(first, selector.matchFamilyStyle("g"), "later mutations of the caller maps do not reach the selector")
        assertEquals(FontLanguageTags(emptyList(), emptyList()), FontLanguageTags(emptyList(), emptyList()), "language tags compare by value")
        assertEquals(FontLanguageTags(listOf("Latn")).hashCode(), FontLanguageTags(listOf("Latn")).hashCode())
        val lists = FontCatalogSelectorOptions(familyAliases = mapOf("g" to mutableListOf("A")))
        assertFailsWith<UnsupportedOperationException> { (lists.familyAliases.getValue("g") as MutableList<String>).add("B") }
    }
}

private const val HAN_CHARACTER = 0x5203

private val HAN = setOf(HAN_CHARACTER)

private fun selectedWeight(available: IntArray, desired: Int): Int {
    val catalog = Catalog()
    for (value in available) catalog.face("W", weight = value)
    return assertNotNull(catalog.selectAll().matchFamilyStyle("W", FontFaceStyle(weight = desired))).metadata.style.weight
}

private fun selectedWidth(available: IntArray, desired: Int): Int {
    val catalog = Catalog()
    for (value in available) catalog.face("W", width = value)
    return assertNotNull(catalog.selectAll().matchFamilyStyle("W", FontFaceStyle(width = desired))).metadata.style.width
}

private fun selectedSlant(available: List<FontSlant>, desired: FontSlant): FontSlant {
    val catalog = Catalog()
    for (value in available) catalog.face("S", slant = value)
    return assertNotNull(catalog.selectAll().matchFamilyStyle("S", FontFaceStyle(slant = desired))).metadata.style.slant
}

/** Builds face records and the language and coverage tables a selector reads for them. */
private class Catalog {
    private var next = 0
    private val drawn = HashMap<FontFaceId, Set<Int>>()
    private val languages = HashMap<FontFaceId, FontLanguageTags>()
    val records = ArrayList<FontFaceRecord>()

    fun face(
        family: String,
        weight: Int = 400,
        slant: FontSlant = FontSlant.UPRIGHT,
        width: Int = 5,
        typographicFamily: String? = null,
        renderable: Boolean = true,
        designLanguages: List<String> = emptyList(),
        supportedLanguages: List<String> = emptyList(),
        draws: Set<Int> = setOf('A'.code),
    ): FontFaceRecord {
        val id = FontFaceId(FontSourceId.Opaque("selector-test", "1", (next++).toString()), 0)
        drawn[id] = draws
        languages[id] = FontLanguageTags(designLanguages, supportedLanguages)
        return FontFaceRecord(
            id = id,
            metadata = FontFaceMetadata(
                familyName = family,
                styleName = "style",
                unitsPerEm = 1000,
                glyphCount = 2,
                style = FontFaceStyle(weight = weight, width = width, slant = slant),
                typographicFamilyName = typographicFamily,
            ),
            capabilities = FontFaceCapabilities(
                characterMapping = true,
                shaping = true,
                outline = renderable,
            ),
        ).also { records += it }
    }

    fun selectAll(options: FontCatalogSelectorOptions = FontCatalogSelectorOptions()): FontCatalogSelector =
        select(*records.toTypedArray(), options = options)

    fun select(
        vararg faces: FontFaceRecord,
        options: FontCatalogSelectorOptions = FontCatalogSelectorOptions(),
    ): FontCatalogSelector = FontCatalogSelector(
        faces = faces.toList(),
        languageTags = { languages.getValue(it.id) },
        covers = { record, codePoint -> drawn.getValue(record.id).contains(codePoint) },
        options = options,
    )
}

package org.oceanlive.nova.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LangTest {
    @After fun english() { Lang.loadJson("{}", translated = false) }

    @Test fun looksUpExactAndTemplateLines() {
        Lang.loadJson("""{"Battery":"Батарея","Updated {0} min ago":"Оновлено {0} хв тому"}""")
        assertEquals("Батарея", Lang.t("Battery"))
        assertEquals("Оновлено 3 хв тому", Lang.t("Updated 3 min ago"))
        assertEquals("Unknown", Lang.t("Unknown"))
    }

    /** A link's arrow is no part of its words. */
    @Test fun arrowsStayOutside() {
        Lang.loadJson("""{"Trips":"Fahrten","Pack temperature":"Akkutemperatur","{0} temperature {1}":"Temperatur ({0}): {1}"}""")
        assertEquals("‹  Fahrten", Lang.t("‹  Trips"))
        assertEquals("Fahrten  ›", Lang.t("Trips  ›"))
        assertEquals("Akkutemperatur ↗", Lang.t("Pack temperature ↗"))
    }

    @Test fun staysEnglishWhenUkrainianIsOff() {
        Lang.loadJson("""{"Battery":"Батарея"}""", translated = false)
        assertEquals("Battery", Lang.t("Battery"))
    }

    @Test fun shortTemplatesLeaveLongEnglishSentencesAlone() {
        Lang.loadJson("""{"Opens {0}":"Відкриває {0}","{0} of {1}":"{0} з {1}","Open {0}":"Відкрити {0}","Updated {0} min ago":"Оновлено {0} хв тому"}""")
        assertEquals("Opens your apps by itself when you get in", Lang.t("Opens your apps by itself when you get in"))
        assertEquals("A part of the car's own display", Lang.t("A part of the car's own display"))
        assertEquals("1 з 2", Lang.t("1 of 2"))
        assertEquals("Відкрити Spotify", Lang.t("Open Spotify"))
        assertEquals("Оновлено 3 хв тому", Lang.t("Updated 3 min ago"))
    }

    /** Nobody loses their country, and with it their units, to a language they didn't pick: nothing is set at all. */
    @Test fun everybodyElseKeepsTheirCountry() {
        for (car in listOf("en-US", "de-DE", "fr-FR", "en-GB", "en-CA", "nb-NO", "uk-UA").map(java.util.Locale::forLanguageTag))
            for (choice in listOf(Lang.SYSTEM, Lang.EN)) assertEquals("$car $choice", null, Lang.localeFor(Lang.pick(choice, car), car))
        assertEquals("uk", Lang.pick(Lang.SYSTEM, java.util.Locale.forLanguageTag("uk-UA")))
        assertEquals("de", Lang.pick(Lang.SYSTEM, java.util.Locale.GERMANY)); assertEquals("fr", Lang.pick(Lang.SYSTEM, java.util.Locale.CANADA_FRENCH)); assertEquals("es", Lang.pick(Lang.SYSTEM, java.util.Locale.forLanguageTag("es-419")))
        assertEquals(Lang.EN, Lang.pick(Lang.SYSTEM, java.util.Locale.forLanguageTag("he-IL"))); assertEquals(Lang.EN, Lang.pick(Lang.EN, java.util.Locale.forLanguageTag("uk-UA")))
    }

    /** Ukrainian changes the words, not where the car is: a car in the US keeps its miles. */
    @Test fun ukrainianKeepsTheCountry() {
        fun at(car: String) = Lang.localeFor("uk", java.util.Locale.forLanguageTag(car))!!.toLanguageTag()
        assertEquals("uk-US", at("en-US")); assertEquals("uk-DE", at("de-DE")); assertEquals("uk-UA", at("en")); assertEquals("uk-UA", at("es-419"))
    }

    /** The same line gives the same answer the second time, also one without a translation, and a new table starts afresh. */
    @Test fun whatWasLookedUpIsKept() {
        Lang.loadJson("""{"Updated {0} min ago":"Оновлено {0} хв тому"}""")
        repeat(2) { assertEquals("Оновлено 3 хв тому", Lang.t("Updated 3 min ago")); assertEquals("Key West", Lang.t("Key West")); assertEquals("12:30", Lang.t("12:30")) }
        Lang.loadJson("""{"Updated {0} min ago":"{0} хв"}""")
        assertEquals("3 хв", Lang.t("Updated 3 min ago"))
    }

    private val dir = java.io.File("src/main/assets/lang")
    private fun table(code: String) = org.json.JSONObject(java.io.File(dir, "$code.json").readText())

    /** Every language that can be chosen has all the words, the same as every other, and none of them lost a place for a number or a name. */
    @Test fun everyLanguageHasItsWords() {
        val places = Regex("\\{\\d+\\}"); val counted = Regex("\\{(\\d+):([^{}]*)\\}")
        assertEquals(Tongue.entries.filter { it != Tongue.ENGLISH }.map { "${it.code}.json" }.toSet(), dir.list()!!.toSet())
        val all = table("de").keySet()
        for (t in Tongue.entries) if (t != Tongue.ENGLISH) {
            val o = table(t.code)
            assertEquals("${t.code} lacks", emptySet<String>(), all - o.keySet()); assertEquals("only ${t.code} has", emptySet<String>(), o.keySet() - all)
            for (k in all) {
                val v = o.getString(k); val at = "${t.code}: $k"
                assertEquals(at, places.findAll(k).map { it.value }.sorted().toList(), places.findAll(v).map { it.value }.sorted().toList())
                // " and " between two words: Japanese and Chinese have no spaces there, Arabic none after it
                if (k != " and ") assertEquals(at, k.takeWhile { it.isWhitespace() } to k.takeLastWhile { it.isWhitespace() }, v.takeWhile { it.isWhitespace() } to v.takeLastWhile { it.isWhitespace() })
                assertEquals("$at is empty", k.isBlank(), v.isBlank())
                for (c in counted.findAll(v)) { assertEquals(at, 3, c.groupValues[2].split('|').size); assertEquals(at, true, "{${c.groupValues[1]}}" in k && Plurals.of(t.code) != null) }
            }
        }
    }

    /** Twenty-one languages, each with its own flag and its own name. */
    @Test fun theList() { assertEquals(21, Tongue.entries.size); assertEquals(21, Tongue.entries.map { it.label.substringBefore(' ') }.toSet().size); assertEquals(21, Tongue.entries.map { it.code }.toSet().size) }

    /** Chinese by the script the car names, else by its country; each with its own shapes of the characters. */
    @Test fun twoWaysToWriteChinese() {
        fun at(car: String) = Lang.pick(Lang.SYSTEM, java.util.Locale.forLanguageTag(car))
        for (car in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-US", "zh-Hant-CN")) assertEquals(car, "zh-TW", at(car))
        for (car in listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-HK", "zh-US")) assertEquals(car, "zh", at(car))
        assertEquals("zh-Hant-US", Lang.localeFor("zh-TW", java.util.Locale.US)!!.toLanguageTag()); assertEquals("zh-US", Lang.localeFor("zh", java.util.Locale.US)!!.toLanguageTag())
        assertEquals(null, Lang.localeFor("zh-TW", java.util.Locale.TAIWAN)); assertEquals("zh-Hant-CN", Lang.localeFor("zh-TW", java.util.Locale.CHINA)!!.toLanguageTag())
    }

    /** Arabic has the digits 0 to 9 in every country, and keeps the country. */
    @Test fun arabicHasOurDigits() {
        fun at(car: String) = Lang.localeFor("ar", java.util.Locale.forLanguageTag(car))?.toLanguageTag()
        assertEquals("ar-US-u-nu-latn", at("en-US")); assertEquals("ar-EG-u-nu-latn", at("ar-EG")); assertEquals("ar-SA-u-nu-latn", at("ar")); assertEquals(null, at("ar-EG-u-nu-latn"))
        assertEquals("12.5", String.format(Lang.localeFor("ar", java.util.Locale.forLanguageTag("ar-EG")), "%.1f", 12.5))
    }

    /** A counted word takes the form for its number. */
    @Test fun countedWords() {
        fun said(code: String, words: String, vararg n: String): List<String> { Lang.loadJson(org.json.JSONObject(mapOf("{0} trips" to words)).toString(), code = code); return n.map { Lang.t("$it trips") } }
        assertEquals(listOf("1 поездка", "2 поездки", "5 поездок", "11 поездок", "21 поездка", "112 поездок", "1,234 поездки", "1.5 поездки"), said("ru", "{0} {0:поездка|поездки|поездок}", "1", "2", "5", "11", "21", "112", "1,234", "1.5"))
        assertEquals(listOf("1 przejazd", "3 przejazdy", "12 przejazdów", "21 przejazdów", "22 przejazdy"), said("pl", "{0} {0:przejazd|przejazdy|przejazdów}", "1", "3", "12", "21", "22"))
        assertEquals(listOf("1 jízda", "4 jízdy", "5 jízd", "22 jízd", "0 jízd"), said("cs", "{0} {0:jízda|jízdy|jízd}", "1", "4", "5", "22", "0"))
        assertEquals(listOf("3 رحلات", "11 رحلةً", "100 رحلة", "103 رحلات"), said("ar", "{0} {0:رحلة|رحلات|رحلةً}", "3", "11", "100", "103"))
    }

    /** Arabic runs from the right, a value from the left, also inside an Arabic line: its minus stays before its number. */
    @Test fun fromTheRight() {
        val rtl = androidx.compose.ui.unit.LayoutDirection.Rtl; val ltr = androidx.compose.ui.unit.LayoutDirection.Ltr
        for (page in listOf(rtl, ltr)) { assertEquals(androidx.compose.ui.text.style.TextDirection.Rtl, Reading.direction("CoastPlay غير متصل", page)); assertEquals(androidx.compose.ui.text.style.TextDirection.Ltr, Reading.direction("−5°C", page)) }
        assertEquals(androidx.compose.ui.text.style.TextDirection.Rtl, Reading.direction("›", rtl)); assertEquals(androidx.compose.ui.text.style.TextDirection.Ltr, Reading.direction("›", ltr))
        Lang.loadJson("""{"Outside {0}":"الخارج {0}"}""", code = "ar"); assertEquals(true, Lang.rightToLeft)
        assertEquals("الخارج \u2066−5°C\u2069", Lang.t("Outside −5°C")); assertEquals("الخارج 5", Lang.t("Outside 5"))
        Lang.loadJson("""{"Outside {0}":"Außen {0}"}""", code = "de"); assertEquals(false, Lang.rightToLeft); assertEquals("Außen −5°C", Lang.t("Outside −5°C"))
    }

    /** Android's three codes for Norwegian are one, and a language Driftwood hasn't got is English. */
    @Test fun codesOfTheCar() { assertEquals(Tongue.of("nb"), Tongue.of("no")); assertEquals(null, Tongue.of("xx")); assertEquals("en", Lang.pick("xx", java.util.Locale.forLanguageTag("xx"))) }

    /** Where a setting is: every step in the language, a name without a translation as it is. */
    @Test fun thePlaceOfASettingIsSaidStepByStep() {
        Lang.loadJson("""{"General":"Allgemein","More":"Mehr","{0} of {1}":"{0} von {1}"}""")
        assertEquals("Allgemein › Mehr › ABRP", Lang.t("General › More › ABRP"))
        assertEquals("Mehr", Lang.t("More"))
    }

    @Test fun templatesTranslateKnownCapturedWords() {
        Lang.loadJson("""{"Turn off: {0}":"Вимкнути: {0}","Battery":"Батарея","nobody":"нікого","Choose {0}":"Оберіть {0}","{0} h":"{0} год"}""")
        assertEquals("Вимкнути: Батарея", Lang.t("Turn off: Battery"))
        assertEquals("нікого", Lang.t("nobody"))
        assertEquals("Оберіть 24 год", Lang.t("Choose 24 h"))
    }
}

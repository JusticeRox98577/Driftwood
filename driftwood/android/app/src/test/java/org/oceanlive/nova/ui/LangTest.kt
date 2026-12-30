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
        assertEquals(Lang.EN, Lang.pick(Lang.SYSTEM, java.util.Locale.forLanguageTag("fi-FI"))); assertEquals(Lang.EN, Lang.pick(Lang.EN, java.util.Locale.forLanguageTag("uk-UA")))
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

    /** Every language that can be chosen has its words, and none of them lost a place for a number or a name. */
    @Test fun everyLanguageHasItsWords() {
        val dir = java.io.File("src/main/assets/lang"); val places = Regex("\\{\\d+\\}")
        assertEquals(Tongue.entries.filter { it != Tongue.ENGLISH }.map { "${it.code}.json" }.toSet(), dir.list()!!.toSet())
        for (f in dir.listFiles()!!) {
            val o = org.json.JSONObject(f.readText())
            for (k in o.keys()) assertEquals("${f.name}: $k", places.findAll(k).map { it.value }.sorted().toList(), places.findAll(o.getString(k)).map { it.value }.sorted().toList())
        }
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

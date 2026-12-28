package org.oceanlive.nova.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LangTest {
    @After fun english() { Lang.loadJson("{}", ukrainian = false) }

    @Test fun looksUpExactAndTemplateLines() {
        Lang.loadJson("""{"Battery":"Батарея","Updated {0} min ago":"Оновлено {0} хв тому"}""")
        assertEquals("Батарея", Lang.t("Battery"))
        assertEquals("Оновлено 3 хв тому", Lang.t("Updated 3 min ago"))
        assertEquals("Unknown", Lang.t("Unknown"))
    }

    @Test fun staysEnglishWhenUkrainianIsOff() {
        Lang.loadJson("""{"Battery":"Батарея"}""", ukrainian = false)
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

    @Test fun templatesTranslateKnownCapturedWords() {
        Lang.loadJson("""{"Turn off: {0}":"Вимкнути: {0}","Battery":"Батарея","nobody":"нікого","Choose {0}":"Оберіть {0}","{0} h":"{0} год"}""")
        assertEquals("Вимкнути: Батарея", Lang.t("Turn off: Battery"))
        assertEquals("нікого", Lang.t("nobody"))
        assertEquals("Оберіть 24 год", Lang.t("Choose 24 h"))
    }
}

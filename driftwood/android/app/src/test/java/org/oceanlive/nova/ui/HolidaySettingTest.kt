package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** CoastPlay's holiday effect in Driftwood's Settings (ui/HolidaySetting.kt): what CoastPlay says, and its one line. */
class HolidaySettingTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 953, screenHeight = 620, xdpi = 128, ydpi = 128, density = Density.create(128), orientation = com.android.resources.ScreenOrientation.LANDSCAPE))
    @After fun reset() { CoastHoliday.setForPreview(null); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private val columns = listOf("setting", "value", "label", "emoji", "chosen")
    /** CoastPlay's answer: only what is read of it is there. */
    private fun rows(names: List<String>, vararg rows: List<String>): android.database.Cursor {
        var at = -1
        return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.database.Cursor::class.java)) { _, m, a ->
            when (m.name) { "getColumnIndex" -> names.indexOf(a[0]); "moveToNext" -> ++at < rows.size; "getString" -> rows[at][a[0] as Int]; else -> error(m.name) }
        } as android.database.Cursor
    }
    private fun answer(where: String = "coastplay", access: String = "1") = rows(columns, listOf("theme", "off", "Off", "🚫", "0"), listOf("theme", "auto", "Automatic", "📅", "0"), listOf("theme", "christmas", "Christmas", "🎄", "1"),
        listOf("where", "off", "Off", "", "0"), listOf("where", "menus", "Menus", "", "0"), listOf("where", "coastplay", "CoastPlay", "", if (where == "coastplay") "1" else "0"), listOf("where", "all_apps", "Everywhere", "", if (where == "all_apps") "1" else "0"),
        listOf("access", access, "", "", "1"))

    @Test fun whatCoastPlaySays() {
        val s = CoastHoliday.said(answer())!!
        assertEquals(listOf("off", "auto", "christmas"), s.themes.map { it.value }); assertEquals("christmas", s.theme); assertEquals("🎄", s.themes[2].emoji)
        assertEquals(listOf("Off", "Menus", "CoastPlay", "Everywhere"), s.places.map { it.label }); assertEquals("coastplay", s.where)
        assertFalse("only Everywhere needs to be allowed", CoastHoliday.said(answer(access = "0"))!!.waits)
        assertTrue(CoastHoliday.said(answer("all_apps", "0"))!!.waits); assertFalse(CoastHoliday.said(answer("all_apps"))!!.waits)
        assertNull("nothing chosen", CoastHoliday.said(rows(columns, listOf("theme", "off", "Off", "", "0"))))
        assertNull("other columns", CoastHoliday.said(rows(listOf("live"), listOf("1"))))
    }

    /** Not there without a CoastPlay that has it, nor in the search. */
    @Test fun onlyWhereCoastPlayHasIt() {
        fun there(holiday: Boolean, oops: Boolean) = SettingsHere(false, true, emptyList(), display = false, dev = false, oops = oops, holiday = holiday).let { h -> SettingsIndex.of(h).any { it.row == "Holiday" } }
        for (oops in listOf(true, false)) { assertTrue(there(true, oops)); assertFalse(there(false, oops)) }
    }

    @Test fun theLine() {
        for ((n, l) in listOf("stock" to NovaLooks.Stock, "ocean" to NovaLooks.Ocean)) for (state in listOf("on", "waits", "none")) {
            CoastHoliday.setForPreview(when (state) { "none" -> null; "waits" -> CoastHoliday.said(answer("all_apps", "0")); else -> CoastHoliday.said(answer()) })
            Themes.setForPreview(l, hour = 20f, night = true)
            paparazzi.snapshot("holiday-$n-$state") {
                CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true) {
                    NovaTheme { Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.card else NovaColors.Deep).padding(30.dp)) { HolidaySetting(page = true); LanguageSettings(); FontSetting(page = true) } }
                }
            }
        }
    }
}

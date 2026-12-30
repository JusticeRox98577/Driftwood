package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle

/**
 * The settings search in OV Oops, on the Ocean's own screen upright and turned, day and night: its key on the pages, behind
 * "More", in the one list and over a page that is scrolled; the open field with results, with none, and out of Park; a found
 * row lit up; and Developer tools.
 */
class StockSearchScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar")

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = org.oceanlive.nova.CarSource.current.value
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        org.oceanlive.nova.SecretPrefs.of(context)
        Tour.finish(context)                                // nothing over Settings
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.HEAD_UNIT)
        BuildConfigInfo.preview = Regex("""val driftwoodVersion = "([^"]+)"""").find(java.io.File("build.gradle.kts").readText())!!.groupValues[1] to 20_000_055L
        Hub.setUpdateStatus("Up to date")
        gear(Gear.P)
    }
    @After fun back() {
        cached.set(null, was); org.oceanlive.nova.CarSource.setForPreview(source); BuildConfigInfo.preview = null; Hub.setUpdateStatus("Not checked yet"); Hub.setState(NovaState())
        SettingsFound.target?.let { SettingsFound.done(it) }; SettingsFocus.flow.value?.let { SettingsFocus.done(it) }
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }
    private fun gear(g: Gear) = Hub.setState(NovaState(vehicle = Vehicle(g, 0, true)))

    /** The whole screen with Settings on it: [q] typed (null: the search is closed). */
    private fun shot(name: String, night: Boolean, q: String?, st: StockSettingsState? = null, page: @Composable () -> Unit = { NovaApp(start = Tab.SETTINGS, hardware = false) }) {
        OpenTab.flow.value = null
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
        paparazzi.snapshot("stock-search-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalStockSettings provides st, LocalContext provides context,
                LocalPlatform provides Platform.ICC, LocalHardware provides false, LocalSettingsSearch provides SettingsSearchState(mutableStateOf(q != null), mutableStateOf(q.orEmpty()))) { NovaTheme { page() } }
        }
    }

    private fun all(size: String) {
        for (night in listOf(true, false)) {
            shot("icon-$size", night, null, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL))
            shot("results-$size", night, "camera")
            shot("home-$size", night, "home and work")
            shot("heat-$size", night, "heat")           // one name twice: the switch, and what there is besides
        }
        shot("empty-$size", true, "")
        shot("none-$size", true, "zebra")
        shot("dark-$size", false, "dark")
        shot("ac-$size", true, "A/C")
        shot("more-$size", true, null, StockSettingsState(StockName.DRIVING, 3, more = true))
        shot("scrolled-$size", true, null, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL, down = 150))
        shot("list-$size", true, null, StockSettingsState(StockName.GENERAL, list = true))
        shot("list-display-$size", false, null, StockSettingsState(StockName.DISPLAY, list = true))
        shot("list-results-$size", true, "camera", StockSettingsState(StockName.GENERAL, list = true))
    }

    @Test fun upright() = all("upright")
    @Test fun turned() { paparazzi.unsafeUpdateConfig(screen(1920, 964)); all("turned") }

    /** The least screen there is: no room beside the names, so the search has it all. */
    @Test fun small() {
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
        shot("icon-small", true, null, StockSettingsState(StockName.DRIVING, StockSettingsState.ALL)); shot("results-small", true, "camera")
        shot("list-small", false, null, StockSettingsState(StockName.GENERAL, list = true))
    }

    /** Typing is for Park. */
    @Test fun onTheMove() { gear(Gear.D); shot("driving", true, "camera") }

    /** What was found, lit up: an option of a first view, a row behind "More", and one in the one list. */
    @Test fun found() {
        fun lit(q: String, title: String, list: Boolean) = SettingsFound.open(SettingsSearch.find(q, here(list)).first { it.title == title })
        for (night in listOf(true, false)) {
            lit("miles", "Units", list = false)
            shot("found-option", night, null, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL))
            lit("steering wheel", "Steering wheel too", list = false)
            shot("found-row", night, null, StockSettingsState(StockName.VEHICLE, 6, down = 1100, more = true))
            lit("dark", "Appearance", list = true)
            shot("found-in-list", night, null, StockSettingsState(StockName.DISPLAY, list = true))
            lit("tyres", "Tires", list = false)
            shot("found-section", night, null, StockSettingsState(StockName.DRIVING, StockSettingsState.ALL, down = 9_999, more = true))
            lit("fog", "Dry mode", list = true)
            shot("found-row-in-list", night, null, StockSettingsState(StockName.VEHICLE, list = true, at = 63))
        }
    }

    private fun here(list: Boolean) = SettingsHere(false, true, DockTabs.platformTabs(false, Platform.ICC), display = false, dev = false, oops = true, list = list)
    private fun entry(title: String, list: Boolean) = SettingsIndex.of(here(list)).first { it.title == title }

    /** The first view stays under the open search: what it has too, but was asked for behind "More", isn't taken by it. */
    @Test fun theFirstViewLeavesWhatIsBehindMore() {
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
        for (o in listOf(StockFirst.NATURAL, StockFirst.AUTO_CLIMATE, StockFirst.LIGHTS, StockFirst.AMBIENT)) for (more in listOf(false, true)) {
            SettingsFound.open(SettingsIndex.of(here(false)).single { it.title == o.title && it.section == o.group && (it.first == null) == more })
            val t = SettingsFound.target!!
            shot("same-name-${o.name.lowercase()}${if (more) "-more" else ""}", true, null, StockSettingsState(o.under, StockSettingsState.ALL))
            assertEquals("${o.name}, asked for ${if (more) "behind More" else "here"}", !more, t.taken)
        }
    }

    /** Galaxy stands behind the theme's own "More": it opens for it, on the first view and in the one list. */
    @Test fun galaxy() {
        for (list in listOf(false, true)) {
            SettingsFound.open(entry("Galaxy theme", list))
            shot("found-galaxy${if (list) "-list" else ""}", true, null, StockSettingsState(StockName.DISPLAY, StockSettingsState.ALL, list = list))
        }
    }

    /** The driver's own colours in OV Oops: the switch, and with it the two colours. */
    @Test fun ownColours() {
        try { for (list in listOf(false, true)) for (used in listOf(false, true)) {
            MyColors.setForPreview(0x5CE1E6.takeIf { used }, 0x050F22.takeIf { used })
            SettingsFound.open(entry("Accent color", list))
            shot("own-colors${if (used) "-on" else ""}${if (list) "-list" else ""}", true, null, StockSettingsState(StockName.DISPLAY, StockSettingsState.ALL, list = list))
        } } finally { MyColors.setForPreview() }
    }

    /** Developer tools has the same search, under the car's own header. */
    @Test fun developerTools() {
        val here = SettingsHere(false, true, DockTabs.platformTabs(false, Platform.ICC), display = false, dev = true, oops = true)
        for (night in listOf(true, false)) for (q in listOf(null, "wifi")) shot("tools${if (q == null) "" else "-results"}", night, q) {
            SettingsPage("Developer tools", rememberSettingsSearch(), { here }, toDev = {}, onBack = {}) { Group("Memory") {}; Group("Commands") {}; Group("Camera test") {} }
        }
    }
}

package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys

/**
 * Pictures of the Stock look's own parts: Settings under each of its nine names, in the page's card at the car's own
 * density; its controls; the page behind "More"; and every drawing that stands in for a picture of the car's own.
 */
class StockSettingsScreensTest {
    private fun car(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = car(953, 901), theme = "android:Theme.Material.NoActionBar")

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = org.oceanlive.nova.CarSource.current.value
    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        // ABRP's codes were moved to their own file already: that, once per process, reads the old one whole, which the stand-in for Android can't
        org.oceanlive.nova.SecretPrefs.of(KeptSettings(paparazzi.context))
        // the Ocean's own choices and a Driftwood with a version (the build file's, whose notes whats_new.txt has)
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.HEAD_UNIT)
        BuildConfigInfo.preview = Regex("""val driftwoodVersion = "([^"]+)"""").find(java.io.File("build.gradle.kts").readText())!!.groupValues[1] to 20_000_055L
        Hub.setUpdateStatus("Up to date")
    }
    @After fun back() { cached.set(null, was); org.oceanlive.nova.CarSource.setForPreview(source); BuildConfigInfo.preview = null; Hub.setUpdateStatus("Not checked yet"); Hub.setSignals(emptyMap()); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private fun shot(name: String, night: Boolean = true, w: Int = 953, h: Int = 901, content: @Composable () -> Unit) {
        paparazzi.unsafeUpdateConfig(car(w, h))
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalPlatform provides Platform.get(paparazzi.context), LocalHardware provides false) {
                NovaTheme { Box(Modifier.fillMaxSize().background(Stock.colours.ground).padding(20.dp)) { content() } }
            }
        }
    }

    /**
     * Settings open on [name], all of its sections built at once (on the car they follow one another, a frame apart), and
     * [parts] pictures of it from the top down. [built]: only the first few of its sections, where a later one reads saved
     * settings in a way the pictures' stand-in for Android can't answer (the car buttons, ABRP's codes).
     */
    private fun settings(name: StockName, night: Boolean = true, parts: Int = 1, w: Int = 953, h: Int = 901, extra: String = "", built: Int = StockSettingsState.ALL) {
        for (k in 0 until parts) shot("stock-settings-${name.name.lowercase()}${if (k > 0) "-${k + 1}" else ""}$extra${if (night) "" else "-day"}", night, w, h) {
            // Display asks for the car's screens and Fisker's launcher (its climate bar), which a picture doesn't have
            CompositionLocalProvider(LocalStockSettings provides StockSettingsState(name, built, down = k * 820),
                LocalInspectionMode provides (name == StockName.DISPLAY || LocalInspectionMode.current)) { SettingsScreen() }
        }
    }

    @Test fun display() { settings(StockName.DISPLAY, parts = 3); settings(StockName.DISPLAY, night = false) }
    @Test fun general() { settings(StockName.GENERAL, parts = 2, built = 3) }
    @Test fun driving() { settings(StockName.DRIVING, parts = 5) }
    @Test fun audio() { settings(StockName.AUDIO) }
    @Test fun connectivity() { settings(StockName.CONNECTIVITY, built = 2) }
    @Test fun profile() { settings(StockName.PROFILE) }
    @Test fun voice() { settings(StockName.VOICE, parts = 3) }
    /** Behind its "More": the climate by voice stands among the rest of the voice's options. */
    @Test fun voiceMore() {
        for (k in 0..2) shot("stock-settings-voice-more-${k + 1}") {
            CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.VOICE, StockSettingsState.ALL, down = k * 820, more = true)) { SettingsScreen() }
        }
    }
    @Test fun software() { settings(StockName.SOFTWARE, parts = 3) }
    @Test fun vehicle() { settings(StockName.VEHICLE, parts = 4) }
    /** An AI box: Driftwood and CoastPlay are updated from here too. */
    @Test fun onABox() {
        cached.set(null, Platform.AI_BOX)
        settings(StockName.SOFTWARE, extra = "-box"); settings(StockName.CONNECTIVITY, extra = "-box")
    }
    /** A box with the Demo car: the driver display's own section, its layouts and what is missing for the road. */
    @Test fun driverDisplayOnABox() {
        cached.set(null, Platform.AI_BOX)
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.DEMO)
        fun page(name: String, night: Boolean, list: Boolean) = shot(name, night, h = 1900) {
            CompositionLocalProvider(LocalInspectionMode provides true, LocalStockSettings provides StockSettingsState(StockName.DISPLAY, StockSettingsState.ALL, list = list, more = !list)) {
                StockSettingsFrame { DriverDisplaySettings(org.oceanlive.nova.Prefs(LocalContext.current)) }
            }
        }
        page("stock-settings-driver-display", true, false); page("stock-settings-driver-display-day", false, false); page("stock-settings-driver-display-list", true, true)
    }
    /** The least screen there is, 800 x 480: the frame leaves the page this much. */
    @Test fun small() { settings(StockName.DISPLAY, w = 590, h = 370, extra = "-small") }

    /** All in one list, at each of its names, by day too, and on the least screen there is. */
    private fun list(name: String, at: StockName, night: Boolean = true, w: Int = 953, h: Int = 901, row: Int? = null) = shot("stock-settings-list-$name${if (night) "" else "-day"}", night, w, h) {
        CompositionLocalProvider(LocalStockSettings provides StockSettingsState(at, list = true, at = row), LocalInspectionMode provides true, LocalContext provides context) { SettingsScreen() }
    }
    private val context by lazy { KeptSettings(paparazzi.context) }
    @Test fun oneList() {
        StockSettingsLayout.set(context, true)
        for (n in StockName.entries) list(n.name.lowercase(), n)
        list("general", StockName.GENERAL, night = false); list("display", StockName.DISPLAY, night = false)
        for (row in listOf(4, 6, 9, 12, 14, 26, 30, 38, 42, 46)) list("row-$row", StockName.GENERAL, row = row)
        list("small", StockName.DISPLAY, w = 590, h = 370)
        list("turned", StockName.DISPLAY, w = 1290, h = 900)
        StockSettingsLayout.set(context, false)
    }

    /** Only what is on screen is built: a section further down hasn't been asked for anything yet. */
    @Test fun nothingIsReadBeforeItShows() {
        val drawn = LinkedHashSet<String>()
        val titles = StockName.entries.flatMap { it.groups.toList() }
        shot("stock-settings-list-lazy") {
            CompositionLocalProvider(LocalStockSettings provides StockSettingsState(StockName.GENERAL, list = true)) {
                StockSettingsFrame { for (t in titles) Group(t) { drawn += t; Box(Modifier.size(300.dp, 420.dp)) } }
            }
        }
        org.junit.Assert.assertTrue("$drawn", drawn.size in 2..4)
        org.junit.Assert.assertEquals("from the top down", titles.take(drawn.size), drawn.toList())
    }

    /** The controls by themselves, on and off, day and night. */
    @Test fun controls() {
        for (night in listOf(true, false)) shot("stock-controls${if (night) "" else "-day"}", night) {
            Column(Modifier.fillMaxSize().background(Stock.colours.card, RoundedCornerShape(20.dp)).padding(30.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                StockSwitch(false, {}); StockSwitch(true, {}); StockSwitch(true, {}, enabled = false)
                StockSegments(listOf("Low", "Medium", "High"), 1) {}
                StockChoices(listOf("Off", "10 min", "20 min", "30 min", "Always"), setOf(4)) {}
                StockChoices(listOf("Left-hand drive", "Right-hand drive"), setOf(0)) {}
                StockStepper("20%", canMore = false) {}
                FlowRowOf { StockButton("Open") {}; StockButton("Cancel", filled = false) {}; StockChipBox(true, {}) { androidx.compose.material3.Text("Show first") }; StockChipBox(false, {}) { androidx.compose.material3.Text("In background") } }
                FlowRowOf { ChoiceChip("Bluetooth", on = true) {}; ChoiceChip("Radio", on = false) {}; SegmentChip("Dashboard", true) {}; SegmentChip("Details", false) {} }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun FlowRowOf(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) { content() }

    /** What is behind Battery's "More", and Battery's and Car's plain first views. */
    @Test fun more() {
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.CHARGING to 0.0, CarKeys.LOCKED to 1.0,
            CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 283.0, CarKeys.TIRE_RL to 280.0, CarKeys.TIRE_RR to 276.0))
        shot("stock-more") { StockExtrasPage(StockMore.of(Tab.BATTERY, Tab.entries), {}) {} }
        for ((name, tab) in listOf("stock-battery" to Tab.BATTERY, "stock-car" to Tab.CAR)) shot(name) {
            Box(Modifier.fillMaxSize().background(Stock.colours.body, RoundedCornerShape(20.dp))) { StockPage(tab, Tab.entries, onPick = {}) {} }
        }
    }

    /** Every picture as we draw it, at its own size: what a car without its own launcher's files shows. */
    @OptIn(ExperimentalLayoutApi::class)
    @Test fun drawings() {
        val large = setOf(StockPic.DASH, StockPic.SEATS, StockPic.GLOW_WINDOW, StockPic.GLOW_LEFT, StockPic.GLOW_RIGHT)
        for (night in listOf(true, false)) {
            shot("stock-drawings${if (night) "" else "-day"}", night, w = 1100, h = 900) {
                val c = Stock.colours
                FlowRow(Modifier.fillMaxSize().background(c.body).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (pic in StockPic.entries) if (pic !in large) for (on in if (pic.name in setOf("MENU_KEY", "CLIMATE", "POWER", "WHEEL_HEAT", "KNOB")) listOf(true, false) else listOf(false)) {
                        val p = stockPlace(pic)
                        Box(Modifier.size(p.w.dp, p.h.dp).drawBehind { stockFallback(pic, on, c, Stock.glow(30.0, !night)) })
                    }
                }
            }
            shot("stock-drawings-cabin${if (night) "" else "-day"}", night, w = 1100, h = 800) {
                val c = Stock.colours
                Column(Modifier.fillMaxSize().background(c.body)) {
                    for (pic in listOf(StockPic.DASH, StockPic.SEATS)) { val p = stockPlace(pic); Box(Modifier.size(p.w.dp, p.h.dp).drawBehind { stockFallback(pic, false, c) }) }
                }
            }
        }
    }
}

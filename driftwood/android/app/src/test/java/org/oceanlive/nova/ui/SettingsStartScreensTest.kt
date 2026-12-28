package org.oceanlive.nova.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Source
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavSession
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.guide.GuidanceState
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.NavStep

/**
 * Settings' start page and the pages it opens, on the Ocean's own screen (upright and turned) and on the small screens of
 * AI boxes; and that Android's Back is Settings' on a page and not on the start page (in OV Oops only behind "More"). Record: ./gradlew :app:recordPaparazziDebug
 */
class SettingsStartScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    private val source = CarSource.current.value
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        org.oceanlive.nova.SecretPrefs.of(context)
        Motion.setForPreview(false)
        CarSource.setForPreview(Source.HEAD_UNIT)          // the Ocean reads its own data
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState()); Hub.setSignals(emptyMap())
    }

    @After fun back() {
        cached.set(null, was); CarSource.setForPreview(source)
        developer(false); noFocus(); NavSession.setForPreview(NavUi())
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun noFocus() { SettingsFocus.flow.value?.let { SettingsFocus.done(it) }; SettingsFound.target?.let { SettingsFound.done(it) } }
    private fun developer(on: Boolean) { (DevMode.flow(paparazzi.context) as MutableStateFlow<Boolean>).value = on }

    /** Android's Back, as an activity has it. */
    private val backs = object : OnBackPressedDispatcherOwner {
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
    }

    private fun shot(name: String, look: NovaLook, night: Boolean = false, ours: Boolean, open: StockSettingsState? = null) {
        Themes.setForPreview(look, hour = if (night) 20f else 12f, night = night)
        var taken: Boolean? = null
        paparazzi.snapshot("$name-${look.name.lowercase().replace(' ', '-')}${if (night) "-night" else ""}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalOnBackPressedDispatcherOwner provides backs, LocalStockSettings provides open, LocalContext provides context) {
                NovaTheme { Box(Modifier.drawWithContent { drawContent(); taken = backs.onBackPressedDispatcher.hasEnabledCallbacks() }) { NovaApp(start = Tab.SETTINGS, hardware = false) } }
            }
        }
        assertEquals("$name ${look.name}: Back is Settings'", ours, taken)
    }

    @Test fun startPage() {
        // OV Oops, which has none, opens on a name
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) {
            paparazzi.unsafeUpdateConfig(screen(1080, 1920))
            for (night in listOf(false, true)) shot("start", look, night, ours = false)
            developer(true); shot("start-developer", look, night = true, ours = false); developer(false)
            paparazzi.unsafeUpdateConfig(screen(1920, 1080)); shot("start-turned", look, ours = false)
            for ((w, h) in listOf(1024 to 600, 800 to 480)) { paparazzi.unsafeUpdateConfig(screen(w, h, 160)); shot("start-${w}x$h", look, night = true, ours = false) }
        }
    }

    /** A trip guides: Settings has the map's room, and the next turn stands over the car's foot. */
    @Test fun onATrip() {
        val step = NavStep("right", "Turn right", null, null, null, "Pacific Coast Hwy", 1.0, 1.0, 0, 0, emptyList(), null, null, null)
        val route = NavRoute(doubleArrayOf(33.60, 33.57), doubleArrayOf(-117.88, -117.84), doubleArrayOf(0.0, 3000.0), listOf(step), doubleArrayOf(3000.0), emptyList(), 3.0, 5.0, "", "", "")
        NavSession.setForPreview(NavUi(phase = NavPhase.GUIDING, route = route, guidance = GuidanceState(true, 33.6, -117.88, 180.0, 0.0, 3000.0, 300.0, 0, 640.0, false, false, null, 0.0)))
        shot("trip", NovaLooks.Stock, night = true, ours = false)
        paparazzi.unsafeUpdateConfig(screen(1920, 1080)); shot("trip-turned", NovaLooks.Stock, ours = false)
    }

    @Test fun startPageInEveryLook() { for (look in NovaLooks.all) shot("start-look", look, night = true, ours = false) }

    /** A link opens the page its section is on, with the section open. */
    @Test fun pages() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) for (night in listOf(false, true)) for (section in listOf("Theme", "Dock tabs", "12 V battery")) {
            noFocus(); SettingsFocus.request(section)
            shot("page-${section.lowercase().replace(' ', '-')}", look, night, ours = look != NovaLooks.Stock || section == "Dock tabs")
        }
    }

    /** Every page of the two looks, as a tap on its row opens it; one by day too, and one on the smallest screens. */
    @Test fun everyPage() {
        fun stock(n: StockName, night: Boolean, name: String = "open", list: Boolean = false) { noFocus(); shot("$name-${n.name.lowercase()}", NovaLooks.Stock, night, ours = false,
            open = StockSettingsState(n, StockSettingsState.ALL, list = list)) }
        fun other(c: SettingsCategory, night: Boolean, name: String = "open") { noFocus(); SettingsFocus.request(c.groups.first()); shot("$name-${c.name.lowercase()}", NovaLooks.Driftwood, night, ours = true) }
        for (n in StockName.entries) stock(n, night = true)
        for (c in SettingsCategory.entries) other(c, night = true)
        stock(StockName.GENERAL, night = false); stock(StockName.DISPLAY, night = false); stock(StockName.DISPLAY, night = true, "list", list = true); other(SettingsCategory.LOOK, night = false)
        noFocus(); SettingsFocus.request("Automatic heated seats"); shot("open-climate", NovaLooks.Aurora, night = true, ours = true)
        for ((w, h) in listOf(1024 to 600, 800 to 480)) {
            paparazzi.unsafeUpdateConfig(screen(w, h, 160))
            stock(StockName.DISPLAY, night = true, "open-${w}x$h"); stock(StockName.VEHICLE, night = true, "open-${w}x$h"); stock(StockName.DISPLAY, night = true, "list-${w}x$h", list = true); other(SettingsCategory.NAVIGATION, night = true, "open-${w}x$h")
        }
    }

    /** The search opens the page a result is on, also of a section inside another one. */
    @Test fun aResultOpensItsPage() {
        noFocus(); SettingsFound.open(SettingsIndex.entries.first { it.row == "Turn on below" })
        shot("result", NovaLooks.Driftwood, ours = true)
        noFocus(); SettingsFound.open(SettingsIndex.entries.first { it.outer == "Car data" })
        shot("result-inside", NovaLooks.Driftwood, ours = true)
    }
}

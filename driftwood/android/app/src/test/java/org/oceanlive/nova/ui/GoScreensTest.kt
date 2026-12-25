package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.NearCharger
import org.oceanlive.nova.charge.Plug
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.nav.GoWays
import org.oceanlive.nova.nav.NavPlace
import org.oceanlive.nova.route.Confidence
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.PlanResult
import org.oceanlive.nova.route.PlanStop
import org.oceanlive.nova.route.RouteCharger
import org.oceanlive.nova.route.RouteTestData

/** Pictures of what leads to a place: "Go" at a charger and under a plan, Home and Work; and the climate by voice in Settings and on the panel. */
class GoScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val own = GoWays(offered = true, shown = true, signedIn = true, maps = "Google Maps")
    private val here = LatLon(33.60, -117.90)
    private val both = listOf(NavPlace("Home", "", 33.70, -117.90), NavPlace("Work", "", 33.45, -117.90))

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        gear(Gear.P)
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 1.0))
        StockClimate.setForPreview(StockClimate.Readings())
        goWaysForPreview = own
    }

    @After fun back() {
        cached.set(null, was)
        (DriveSide.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        goWaysForPreview = null; homeWorkForPreview = null; homePlacesForPreview = null
        StockClimate.setForPreview(null); OpenTab.flow.value = null
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap())
    }

    private fun gear(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, 0, true)))

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, preview: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot("go-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides preview) { NovaTheme { content() } }
        }
    }

    /** Home, More: both saved; one still to save; on the road with none; and nothing that leads anywhere but a sign-in. */
    @Test fun homeAndWork() {
        fun more(name: String, state: HomeWork, night: Boolean = true) {
            homeWorkForPreview = state
            shot("home-more-$name", night = night) { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { homeMore = true }) { NovaApp(hardware = false) } }
        }
        more("saved", HomeWork.of(both, here, parked = false)); more("saved", HomeWork.of(both, here, parked = false), night = false)
        more("one", HomeWork.of(both.take(1), here, parked = true)); more("none", HomeWork.of(emptyList(), here, parked = true))
        gear(Gear.D); more("driving", HomeWork.of(emptyList(), here, parked = false)); gear(Gear.P)
        goWaysForPreview = own.copy(signedIn = false, maps = null); more("signed-out", HomeWork.of(both, here, parked = false)); more("signed-out-none", HomeWork.of(emptyList(), here, parked = true)); goWaysForPreview = own
        (DriveSide.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = true; more("rhd", HomeWork.of(both, here, parked = false)); (DriveSide.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); more("turned", HomeWork.of(both.take(1), here, parked = true))
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); more("small", HomeWork.of(emptyList(), here, parked = true))
    }

    /** The other looks: what isn't saved yet of the two, on Navigate. */
    @Test fun saveOnNavigate() {
        org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status(signedIn = true))
        try {
            homeWorkForPreview = HomeWork.of(both.take(1), here, parked = true)
            for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) shot("navigate-${look.name}", look, night = false) { Box(Modifier.fillMaxSize()) { Backdrop(); org.oceanlive.nova.nav.ui.NavigateScreen() } }
        } finally { org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status()) }
    }

    /** Their Home page: a tile for Home, and one for Work where there is room for five. */
    @Test fun theTiles() {
        homePlacesForPreview = both to emptyList()
        shot("tiles", NovaLooks.Driftwood, night = false) { NovaApp(hardware = false) }
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("tiles-turned", NovaLooks.Ocean) { NovaApp(hardware = false) }
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("tiles-small", NovaLooks.Ocean) { NovaApp(hardware = false) }
    }

    private val charger = NearCharger(Charger("1", 33.61, -117.88, "Ionna Newport Beach", operator = "Ionna", maxKw = 400.0, plugs = listOf(Plug.CCS), capacity = 12, fee = true,
        openingHours = "24/7", address = "1 Fashion Island Dr"), km = 5.1, bearing = 40.0)

    /** An open charger, with each thing that can lead there. */
    @Test fun aCharger() {
        for ((name, look) in listOf("" to NovaLooks.Stock, "-ocean" to NovaLooks.Ocean)) for (night in listOf(true, false)) if (night || look.stock) shot("charger$name", look, night) {
            Column(Modifier.fillMaxSize().background(NovaColors.Panel).padding(30.dp)) {
                for (w in listOf(own, own.copy(maps = null), own.copy(signedIn = false), own.copy(signedIn = false, maps = null), own.copy(shown = false, maps = null))) ChargerRow(charger, Units.MI, expanded = true, w) {}
            }
        }
    }

    private fun plan(feasible: Boolean, stops: Boolean) = PlanResult(LatLon(45.0, 5.0), Place("Chicago, Illinois", 45.0, 5.04), RouteTestData.profile(300), 72.0, if (feasible) 24.0 else 0.0, 15.0,
        if (stops) listOf(PlanStop(RouteCharger(RouteTestData.chargerAt(140.0), 140.0, 0.3), 22.0, 80.0, 24.0)) else emptyList(), feasible, 62.0, 5.0, 175.0, if (stops) 24.0 else 0.0, 3.0, Confidence.MEDIUM,
        notes = if (feasible) listOf("Headwind of 15 mph on the way") else listOf("No fast charger within reach of the first 180 miles"))

    @Test fun aPlan() {
        for ((name, ways) in listOf("own" to own, "maps" to own.copy(signedIn = false))) {
            goWaysForPreview = ways
            for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) shot("plan-$name-${look.name}", look) {
                Column(Modifier.fillMaxSize().background(NovaColors.Panel).padding(30.dp)) { ResultCard(plan(true, stops = true), Units.MI, parked = true); Box(Modifier.padding(top = 20.dp)) { ResultCard(plan(false, stops = false), Units.MI, parked = false) } }
            }
        }
    }

    /** What can be said, on the panel: the climate's words among them; and an answer. */
    @Test fun thePanel() {
        for ((name, panel) in listOf("help" to VoiceUi.Panel(open = true, heard = "what can i say", reply = "Here are some things you can say.", help = true), "answer" to VoiceUi.Panel(open = true, heard = "warm up my seat", reply = "Your seat heat is on high."))) {
            VoiceUi.setForPreview(panel)
            try { shot("voice-$name") { Box(Modifier.fillMaxSize()) { Backdrop(); VoicePanelContent() } } } finally { VoiceUi.setForPreview(VoiceUi.Panel()) }
        }
    }
}

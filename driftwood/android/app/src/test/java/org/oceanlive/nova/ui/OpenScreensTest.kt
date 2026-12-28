package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarHealth
import org.oceanlive.nova.car.CarHealth.Check
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.HealthWatch
import org.oceanlive.nova.car.ServiceBook
import org.oceanlive.nova.car.ServiceBook.Job
import org.oceanlive.nova.car.ServiceBook.Plan
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.copilot.Copilot
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.LowTire
import org.oceanlive.nova.icc.LowTire.Wheel
import org.oceanlive.nova.icc.OpenCard
import org.oceanlive.nova.icc.OpenParts
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.nav.guide.CarLimit
import org.oceanlive.nova.nav.ui.carLimitPreview

/**
 * Pictures of what is open and which tire is meant, on the car from above, in words and on the card as the driver gets out;
 * of the car's health with its service jobs; of Home's one line; and of the speed limit the car reads itself.
 */
class OpenScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))
    private val looked = Looked()

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val icc = DockTabs.platformTabs(false, Platform.ICC)
    private val now = PREVIEW_NOW.time
    private val day = 86_400_000L

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null; coastPlaySeen = "com.coastplay"
        car(Gear.P)
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 0.0, CarKeys.ODOMETER_KM to 21_340 * Units.KM_PER_MI))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        StockClimate.setForPreview(StockClimate.Readings(power = true, ac = true, auto = true, driverC = 21.0, passengerC = 21.0, fan = 3), offers = StockClimate.Offers.ALL)
    }

    @After fun back() {
        cached.set(null, was)
        weak12(false); lookPreview = null
        openPreview = null; healthPreview = null; healthOpenPreview = null; homeNotePreview = null; carLimitPreview = null
        ServiceBook.setForPreview(emptyMap()); side(false); Copilot.setForPreview(Copilot.Status())
        OpenTab.flow.value = null; coastPlaySeen = null
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false); StockClimate.setForPreview(null)
    }

    private fun car(g: Gear) = Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(g, if (g == Gear.P) 0 else 4_800, true)))
    private fun side(rhd: Boolean) { (DriveSide.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = rhd }
    private fun open(vararg parts: Part, wheels: List<Wheel> = emptyList(), maybe: List<Part> = emptyList(), tires: String = LowTire.words(wheels) ?: "No warning") {
        openPreview = OpenShown(OpenParts.Now(parts.toList(), maybe, Part.entries.filterNot { it.guess }.toSet() - parts.toSet() - maybe.toSet(), read = true), wheels, tires)
    }
    private fun health(vararg found: Check, read: Int = Check.entries.size) { healthPreview = HealthWatch.Round(CarHealth.Result(found.toList(), read - found.size), now) }
    @Suppress("UNCHECKED_CAST")
    private fun weak12(on: Boolean) {
        val s = org.oceanlive.nova.car.Battery12VGuard
        (s.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(s) as MutableStateFlow<org.oceanlive.nova.car.V12UiState>).value =
            org.oceanlive.nova.car.V12UiState().let { if (on) it.copy(lastVolts = 11.6, verdict = it.verdict.copy(health = org.oceanlive.nova.car.V12Health.Critical)) else it }
    }
    private fun jobs() = ServiceBook.setForPreview(mapOf(
        Job.TIRES to Plan(6_000 * Units.KM_PER_MI, 6, 16_500 * Units.KM_PER_MI, now - 40 * day, true), Job.CABIN_FILTER to Plan(null, 12, 10_000.0, now - 380 * day, true),
        Job.BRAKE_FLUID to Plan(null, 24, 9_000.0, now - 200 * day)))

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context,
                LocalRoadPreview provides RadarPreview.highway().scene) { NovaTheme { content() } }
        }
    }
    private fun app(name: String, tab: Tab, part: String? = null, look: NovaLook = NovaLooks.Stock, night: Boolean = true) {
        OpenTab.flow.value = null
        shot(name, look, night) { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = tab, hardware = false) } }
    }
    private fun both(name: String, block: (String, Boolean) -> Unit) { block(name, true); block("$name-day", false) }

    /** The Car page, and the car over every page. */
    @Test fun theCarPage() {
        open(Part.DRIVER_DOOR, Part.TRUNK, Part.REAR_LEFT, wheels = listOf(Wheel.REAR_RIGHT))
        both("open-car") { n, night -> app(n, Tab.CAR, night = night) }
        open(Part.DRIVER_DOOR, Part.PASSENGER_DOOR, Part.REAR_LEFT_DOOR, Part.REAR_RIGHT_DOOR, Part.TRUNK, Part.FRONT_LEFT, Part.FRONT_RIGHT, Part.REAR_LEFT, Part.REAR_RIGHT, Part.SMALL_LEFT, Part.SMALL_RIGHT, wheels = Wheel.entries.take(3))
        both("open-car-everything") { n, night -> app(n, Tab.CAR, night = night) }
        open(); app("open-car-closed", Tab.CAR)
        // the doggy windows: one half way, one all the way down
        openPreview = OpenShown(OpenParts.Now(listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT), read = true, amount = mapOf(Part.SMALL_LEFT to .5f, Part.SMALL_RIGHT to 1f)), emptyList(), "No warning")
        both("open-car-doggy") { n, night -> app(n, Tab.CAR, night = night) }
        open(maybe = listOf(Part.REAR_RIGHT), tires = TireText.CHECK); app("open-car-maybe", Tab.CAR)
        side(true); open(Part.DRIVER_DOOR, Part.SMALL_RIGHT); app("open-car-rhd", Tab.CAR); side(false)
        open(Part.DRIVER_DOOR, Part.REAR_LEFT, wheels = listOf(Wheel.FRONT_LEFT))
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("open-car-turned", Tab.CAR)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("open-car-800x480", Tab.CAR)
    }

    /** The other looks: the same car in the card of windows and doors, the words in the list. */
    @Test fun theOtherLooks() {
        open(Part.PASSENGER_DOOR, Part.REAR_LEFT, wheels = listOf(Wheel.REAR_LEFT)); health(Check.LEFT_LOW_BEAM, Check.COOLANT)
        both("open-car-driftwood") { n, night -> app(n, Tab.CAR, look = NovaLooks.Driftwood, night = night) }
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("open-car-ocean-turned", Tab.CAR, look = NovaLooks.Ocean)
    }

    /** The card as the driver gets out. */
    @Test fun theCard() {
        paparazzi.unsafeUpdateConfig(screen(760, 380))
        for ((name, look, night) in listOf(Triple("open-card", NovaLooks.Stock, true), Triple("open-card-day", NovaLooks.Stock, false), Triple("open-card-driftwood", NovaLooks.Driftwood, false), Triple("open-card-ocean", NovaLooks.Ocean, true))) {
            Themes.setForPreview(look, hour = 20f, night = night)
            val parts = if (night) listOf(Part.REAR_LEFT) else listOf(Part.TRUNK, Part.REAR_LEFT, Part.SMALL_RIGHT)
            val c = paparazzi.context
            paparazzi.snapshot(android.widget.FrameLayout(c).apply {
                setBackgroundColor(if (night) 0xFF303030.toInt() else 0xFFB0B0B0.toInt())
                addView(OpenCard.build(c, parts) {}, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            }, name)
        }
    }

    /** Home's one line, one thing at a time. */
    @Test fun homesLine() {
        open(wheels = listOf(Wheel.REAR_LEFT)); both("now-tire") { n, night -> app(n, Tab.HOME, night = night) }
        open(Part.REAR_LEFT); app("now-window", Tab.HOME); app("now-window-driftwood", Tab.HOME, look = NovaLooks.Driftwood, night = false)
        car(Gear.D); open(Part.TRUNK, Part.REAR_LEFT); app("now-trunk-driving", Tab.HOME); car(Gear.P)
        open(); homeNotePreview = "The left low beam doesn't work"; app("now-health", Tab.HOME)
        open(Part.REAR_LEFT, wheels = listOf(Wheel.REAR_LEFT))
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("now-turned", Tab.HOME); app("now-turned-driftwood", Tab.HOME, look = NovaLooks.Driftwood)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("now-800x480", Tab.HOME)
        paparazzi.unsafeUpdateConfig(screen(720, 1280, 160)); app("now-720x1280", Tab.HOME)
    }

    /** A tire's warning that has been on for weeks doesn't hide that the 12 V battery is nearly empty. */
    @Test fun aTireAndTheWeak12VBattery() {
        open(wheels = listOf(Wheel.REAR_LEFT)); weak12(true)
        both("now-tire-12v") { n, night -> app(n, Tab.HOME, night = night) }; app("now-tire-12v-driftwood", Tab.HOME, look = NovaLooks.Driftwood, night = false)
        car(Gear.D); open(Part.TRUNK); app("now-trunk-12v", Tab.HOME); car(Gear.P); open(wheels = listOf(Wheel.REAR_LEFT))
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("now-tire-12v-turned", Tab.HOME)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("now-tire-12v-800x480", Tab.HOME); app("now-tire-12v-800x480-driftwood", Tab.HOME, look = NovaLooks.Driftwood)
    }

    /** The first minute after a start: who got in (ui/DriverKnown.kt) and Home's line, each in its place. */
    @Test fun whoGotInOverHome() {
        open(); homeNotePreview = "The left low beam doesn't work"
        val jane = org.oceanlive.nova.profile.Profile("a", "Jane")
        for ((name, look, night) in listOf(Triple("now-known", NovaLooks.Stock, true), Triple("now-known-driftwood", NovaLooks.Driftwood, false))) shot(name, look, night) {
            Box(Modifier.fillMaxSize()) { NovaApp(start = Tab.HOME, hardware = false); KnownLine(jane, org.oceanlive.nova.profile.WhoDrives.By.PHONE, knownPlace()) {} }
        }
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
        shot("now-known-800x480") { Box(Modifier.fillMaxSize()) { NovaApp(start = Tab.HOME, hardware = false); KnownLine(jane, org.oceanlive.nova.profile.WhoDrives.By.PHONE, knownPlace()) {} } }
        // the CoastPlay key was tapped just before the phone connected: both lines can be read
        try {
            CoastPlayKey.sayForPreview(org.oceanlive.nova.icc.CoastPlaySwap.whyNotUp(org.oceanlive.nova.icc.CoastPlaySwap.KeyState(gearRead = false, reverse = false, windowsOnly = true, showing = false, canDrive = true, noPhone = true)))
            shot("known-coastplay-800x480") { Box(Modifier.fillMaxSize()) { NovaApp(start = Tab.HOME, hardware = false); KnownLine(jane, org.oceanlive.nova.profile.WhoDrives.By.PHONE, knownPlace()) {} } }
            paparazzi.unsafeUpdateConfig(screen(1080, 1804))
            for (night in listOf(true, false)) shot("known-coastplay", night = night) { Box(Modifier.fillMaxSize()) { NovaApp(start = Tab.MEDIA, hardware = false); KnownLine(jane, org.oceanlive.nova.profile.WhoDrives.By.PHONE, knownPlace()) {} } }
        } finally { CoastPlayKey.sayForPreview(null) }
    }

    @Test fun carHealth() {
        health(Check.LEFT_LOW_BEAM, Check.COOLANT); jobs()
        both("health") { n, night -> app(n, Tab.CAR, StockMore.HEALTH, night = night) }
        healthOpenPreview = Job.BRAKE_FLUID; app("health-how-often", Tab.CAR, StockMore.HEALTH); healthOpenPreview = null
        for ((name, look) in listOf("driftwood" to NovaLooks.Driftwood, "ocean" to NovaLooks.Ocean)) shot("health-$name", look, night = name == "ocean") {
            Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { CarHealthWhole {} } }
        }
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("health-turned", Tab.CAR, StockMore.HEALTH)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("health-800x480", Tab.CAR, StockMore.HEALTH)
    }

    /** What nobody can judge yet is said and named; and the page says that it looks, that nobody answered, or that nothing here can ask. */
    @Test fun carHealthUnclearAndLooking() {
        jobs(); healthPreview = HealthWatch.Round(CarHealth.Result(quiet = 18, unclear = listOf(Check.BRAKE_PADS, Check.LEFT_LOW_BEAM)), now)
        both("health-unclear") { n, night -> app(n, Tab.CAR, StockMore.HEALTH, night = night) }
        shot("health-unclear-driftwood", NovaLooks.Driftwood, night = false) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { CarHealthWhole {} } } }
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("health-unclear-800x480", Tab.CAR, StockMore.HEALTH); paparazzi.unsafeUpdateConfig(screen(1080, 1804))
        health(); lookPreview = HealthText.Look.LOOKING; app("health-looking", Tab.CAR, StockMore.HEALTH)
        lookPreview = HealthText.Look.NO_ANSWER; app("health-no-answer", Tab.CAR, StockMore.HEALTH)
        healthPreview = null; lookPreview = HealthText.Look.NO_WAY; app("health-no-way", Tab.CAR, StockMore.HEALTH)
    }

    /** Basic never means empty: with nothing found, nothing read and nothing set up the page still ends in the last fifth of its card. */
    @Test fun healthStaysFull() {
        val box = StockSizes.of(1350f, 2255f, StockMenu.keys(icc, true).size, StockSizes.slot(Tab.CAR)).page
        val c = Stock.Night
        for ((name, set) in listOf<Pair<String, () -> Unit>>("found" to { health(Check.BRAKE_PADS); jobs() }, "nothing" to { health(); jobs() }, "part" to { health(read = 14); ServiceBook.setForPreview(emptyMap()) },
                "none" to { healthPreview = null; ServiceBook.setForPreview(emptyMap()); Hub.setSignals(emptyMap()); Hub.setState(NovaState()) })) {
            set(); app("health-full-$name", Tab.CAR, StockMore.HEALTH)
            val f = Fullness.of(looked.last!!, FrameBox(box.x + 22f, box.y, box.w - 44f, box.h - 22f), .8f,
                listOf(c.ground, c.card, c.body).map { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) })
            assertTrue("$name: ends at ${f.end}, ${f.gap} dp empty", f.end >= .8f && f.gap <= 200f)
        }
    }

    /** Settings: the two new sections, on Stock behind More and in the other looks. */
    @Test fun settings() {
        health(Check.LEFT_LOW_BEAM, Check.COOLANT)
        // the page itself when the driver hid Car
        shot("open-settings-inline") { CompositionLocalProvider(LocalPlatform provides Platform.ICC, LocalHardware provides false, LocalTabs provides icc - Tab.CAR) {
            Column(Modifier.fillMaxSize().background(Stock.colours.card).padding(40.dp)) { CompositionLocalProvider(LocalStockGroup provides "Car health") { CarHealthLink() } } } }
        for ((name, look) in listOf("" to NovaLooks.Stock, "-driftwood" to NovaLooks.Driftwood)) shot("open-settings$name", look, night = look.stock) {
            CompositionLocalProvider(LocalPlatform provides Platform.ICC, LocalHardware provides false, LocalTabs provides icc) {
                Box(Modifier.fillMaxSize()) { Backdrop(); Column(Modifier.background(if (Stock.on) Stock.colours.card else NovaColors.Panel).padding(40.dp)) {
                    CompositionLocalProvider(LocalStockGroup provides if (Stock.on) "Car health" else null) { CarHealthLink() }
                } }
            }
        }
    }

    /** The limit the car knows, on the map without a route; in the driver's own unit. */
    @Test fun theSpeedLimit() {
        car(Gear.D); Copilot.setForPreview(Copilot.Status(enabled = true, signedIn = true)); open()
        carLimitPreview = CarLimit.Limit(65, true)
        both("limit-map") { n, night -> app(n, Tab.NAVIGATE, night = night) }
        app("limit-map-driftwood", Tab.NAVIGATE, look = NovaLooks.Driftwood)
        Copilot.setForPreview(Copilot.Status()); side(true); app("limit-map-signed-out-rhd", Tab.NAVIGATE)
    }
}

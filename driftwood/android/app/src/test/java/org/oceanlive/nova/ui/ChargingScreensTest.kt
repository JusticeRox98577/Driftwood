package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.LiveRecording
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.ChargeStartStopRunner
import org.oceanlive.nova.icc.ChargeTireRunner
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.OffPeak
import org.oceanlive.nova.icc.OffPeakRunner
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** Pictures of a car at the charger: Home and Battery in plain words, and the charging history (ui/ChargeWords.kt). */
class ChargingScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))
    private val looked = Looked()

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val engine = LiveCarData.engine
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val hour = 3_600_000L
    private val now = PREVIEW_NOW.time

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(name: String) = TripLog.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(TripLog) as MutableStateFlow<T>

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null; coastPlaySeen = "com.coastplay"
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        StockClimate.setForPreview(StockClimate.Readings(power = true, ac = true, auto = true, driverC = 21.0, passengerC = 21.0, fan = 3), offers = StockClimate.offers(owner = true))
        flow<Double?>("_price").value = .15
    }

    @After fun back() {
        cached.set(null, was)
        LiveCarData.engine = engine; chargingPreview = null; chargeCountsPreview = null; OffPeakRunner.forgetForTest()
        flow<LiveRecording?>("_live").value = null; flow<Double?>("_price").value = null
        flow<List<ChargeSession>>("_charges").value = emptyList(); flow<List<Trip>>("_trips").value = emptyList()
        OpenTab.flow.value = null; coastPlaySeen = null
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false); StockClimate.setForPreview(null)
    }

    /** The car as the bridge reads it, at the cable: [kw] in, the car's own [code], [minutes] left to 80 %. */
    private fun car(kw: Double?, code: Int, minutes: Int = 81, limit: Int? = 80, cable: Int = 2, kwh: Double? = 6.2) {
        val says = buildMap {
            put(LiveCatalog.SOC_SHOWN, "62"); put(LiveCatalog.RANGE, "268"); put(LiveCatalog.RANGE_VALID, "1"); put(LiveCatalog.OUTSIDE, "5"); put(LiveCatalog.OUTSIDE_VALID, "1")
            kw?.let { put(LiveCatalog.CHARGE_KW, "$it") }; put(LiveCatalog.CHARGE_STATE, "$code"); put(LiveCatalog.CABLE, "$cable")
            put(LiveCatalog.TIME_TO_LIMIT, "$minutes"); limit?.let { put(LiveCatalog.CHARGE_LIMIT, "$it") }
        }
        LiveCarData.engine = LiveCarData.Engine(LiveCatalog.ALL, read = { p -> says[p.name]?.let { VhalBridge.Result.Ok(it) } ?: VhalBridge.Result.Err("not available") },
            available = { true }, now = { 1_000L }, launch = {}, sleep = {}).also { it.pollOnce() }
        val state = ChargeStartStop.State(kw, cable, code, null, if (cable == 2) 1 else 0)
        chargingPreview = ChargingReads(true, ChargeStartStopRunner.Snapshot(state, parked = true, demo = false), ChargeTireRunner.Snapshot(limit, null, emptyList(), null, null, parked = true, demo = false))
        val charging = ChargeStartStop.charging(state)
        Hub.setSignals(mapOf(CarKeys.SOC to 62.0, CarKeys.RANGE_KM to 268.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.CHARGING to if (charging) 1.0 else 0.0))
        flow<LiveRecording?>("_live").value = if (charging && kwh != null) LiveRecording(false, now - hour, 0.0, kwh * .9, kw, 62.0, takenKwh = kwh) else null
    }

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context,
                LocalRoadPreview provides RadarPreview.highway().scene) { NovaTheme { content() } }
        }
    }
    private fun app(name: String, tab: Tab, part: String? = null, look: NovaLook = NovaLooks.Stock, night: Boolean = true) {
        OpenTab.flow.value = null
        context.getSharedPreferences("nova", 0).edit().putString("batteryView", part ?: "details").apply()
        shot(name, look, night) { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = tab, hardware = false) } }
    }

    @Test fun charging() {
        car(7.2, 2)
        for (night in listOf(true, false)) { val d = if (night) "" else "-day"; app("charging-home$d", Tab.HOME, night = night); app("charging-battery$d", Tab.BATTERY, night = night) }
        // the other looks: the battery's card on Home, and the charging card of Battery
        for (night in listOf(true, false)) app("charging-home-driftwood${if (night) "" else "-day"}", Tab.HOME, look = NovaLooks.Driftwood, night = night)
        shot("charging-card-driftwood", NovaLooks.Driftwood) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { BatteryChargingCard() } } }
    }

    @Test fun otherStates() {
        car(-.4, 5); app("charging-battery-error", Tab.BATTERY); app("charging-home-error", Tab.HOME)
        shot("charging-card-driftwood-error", NovaLooks.Driftwood) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { BatteryChargingCard() } } }
        car(-.4, 4); app("charging-battery-finished", Tab.BATTERY)
        // no time from the car, no limit, no price
        flow<Double?>("_price").value = null
        car(92.0, 3, minutes = 65535, limit = null); app("charging-battery-no-time", Tab.BATTERY); app("charging-home-no-time", Tab.HOME)
        car(-.4, 0, cable = 1); app("charging-battery-unplugged", Tab.BATTERY)
    }

    /** The owner's car with its cheap hours set: it waits for them, is full, or charges all the same; and the other looks' card. */
    @Test fun cheapHours() {
        OffPeakRunner.setForPreview(OffPeak.State(OffPeak.Settings(on = true)))
        car(-.4, 1); for (night in listOf(true, false)) app("charging-battery-waits${if (night) "" else "-day"}", Tab.BATTERY, night = night)
        shot("charging-card-driftwood-waits", NovaLooks.Driftwood) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { BatteryChargingCard() } } }
        car(-.4, 4); app("charging-battery-waits-full", Tab.BATTERY)
        car(7.2, 2); app("charging-battery-anyway", Tab.BATTERY)
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); car(-.4, 1); app("charging-battery-waits-turned", Tab.BATTERY)
    }

    /** What the car waits for goes before "not charging" only, never before what else it says. */
    @Test fun waitingIsSaidOnlyInPlaceOfNotCharging() {
        val h = CheapHours(OffPeak.State(OffPeak.Settings(on = true)), OffPeak.Does.WAITS, 720, true)
        assertEquals("Plugged in, starts at 23:00", h.over("Plugged in, not charging", ChargeWords.Doing.PLUGGED_IN)); assertEquals("a build that keeps its old words", "Plugged in, starts at 23:00", h.over("Plugged in, not charging", null))
        for (d in ChargeWords.Doing.entries - ChargeWords.Doing.PLUGGED_IN) assertEquals(d.words, h.over(d.words, d))
        assertEquals("the hours, where the page says already when it starts", "23:00 to 06:00, sent to the car", h.under("Plugged in, starts at 23:00"))
        assertEquals("Plugged in. Starts at 23:00", h.under("Charging is finished")); assertEquals("Plugged in. Starts at 23:00", h.under(null))
        assertEquals("Not plugged in", CheapHours(OffPeak.State(), null, 720, true).over("Not plugged in", ChargeWords.Doing.UNPLUGGED))
    }

    @Test fun smallAndTurned() {
        car(7.2, 2)
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); app("charging-home-turned", Tab.HOME); app("charging-battery-turned", Tab.BATTERY)
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); app("charging-home-800x480", Tab.HOME); app("charging-battery-800x480", Tab.BATTERY); app("charging-home-driftwood-800x480", Tab.HOME, look = NovaLooks.Driftwood)
        paparazzi.unsafeUpdateConfig(screen(720, 1280, 160)); app("charging-home-720x1280", Tab.HOME)
    }

    /** The history: one charge seen whole, one the screen slept through; and how often the car charged slow and fast. */
    @Test fun history() {
        chargeCountsPreview = 412 to 87
        flow<List<ChargeSession>>("_charges").value = listOf(
            ChargeSession(now - 12 * hour, now - 4 * hour, 28.4, true, 52.0, 80.0, 7.1, emptyList(), 4.26, unseen = true),
            ChargeSession(now - 40 * hour, now - 39 * hour, 38.5, false, 31.0, 67.0, 92.0, List(40) { 92f - it }, 6.12, takenKwh = 40.8),
            ChargeSession(now - 70 * hour, now - 64 * hour, 30.0, true, 40.0, 70.0, 0.0, emptyList(), null, unseen = true))
        for ((name, look) in listOf("" to NovaLooks.Stock, "-driftwood" to NovaLooks.Driftwood)) shot("charging-history$name", look) {
            Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { TripsPanel(charges = true) } }
        }
    }

    /** The trips of this week and this month, and the one that used most, with how fast and how cold it was. */
    @Test fun trips() {
        fun t(hoursAgo: Int, km: Double, kwh: Double, h: Double, c: Double) = Trip(now - hoursAgo * hour, now - hoursAgo * hour + (h * hour).toLong(), km, true, kwh * 1.15, kwh * .15, 80.0, 80.0 - kwh, c)
        flow<List<Trip>>("_trips").value = listOf(t(5, 21.0, 4.0, .5, 4.0), t(30, 148.0, 38.5, 1.3, -6.0), t(80, 33.0, 5.9, .7, 9.0), t(260, 64.0, 11.0, 1.1, 12.0), t(300, 2.0, .9, .1, 12.0))
        for ((name, look, night) in listOf(Triple("trips-month", NovaLooks.Stock, true), Triple("trips-month-day", NovaLooks.Stock, false), Triple("trips-month-driftwood", NovaLooks.Driftwood, false))) shot(name, look, night) {
            Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { TripsPanel() } }
        }
        app("trips-page", Tab.BATTERY, "trips")
    }

    /** Basic never means empty: Battery ends in the last fifth of its card, with no hole in it, while charging and with an error. */
    @Test fun batteryStaysFull() {
        val icc = DockTabs.platformTabs(false, Platform.ICC)
        val box = StockSizes.of(1350f, 2255f, StockMenu.keys(icc, true).size, StockSizes.slot(Tab.BATTERY)).page
        val c = Stock.Night
        for ((name, set) in listOf<Pair<String, () -> Unit>>("charging" to { car(7.2, 2) }, "error" to { car(-.4, 5) })) {
            set(); app("charging-full-$name", Tab.BATTERY)
            val f = Fullness.of(looked.last!!, FrameBox(box.x + 22f, box.y, box.w - 44f, box.h - 22f), .8f,
                listOf(c.ground, c.card, c.body).map { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) })
            assertTrue("$name: ends at ${f.end}, ${f.gap} dp empty", f.end >= .8f && f.gap <= 200f)
        }
    }
}

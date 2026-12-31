package org.oceanlive.nova.ui

import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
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
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.ChargersState
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.NearCharger
import org.oceanlive.nova.charge.Plug
import org.oceanlive.nova.copilot.Copilot
import org.oceanlive.nova.icc.ParkSensors
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/**
 * Every page of the Stock look on the Ocean's screen, with the car answering and with nothing to show yet: pictures, and
 * a look at each one. Basic never means empty: what is lowest on a page is in the last fifth of its card, and
 * nothing in it stands empty for more than 200 dp (160 px on the car).
 */
class StockPagesTest {
    private val looked = Looked()
    private val W = 1080; private val H = 1804; private val density = .8f

    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = W, screenHeight = H, xdpi = 128, ydpi = 128, orientation = ScreenOrientation.PORTRAIT,
        density = Density.create(128)), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = org.oceanlive.nova.CarSource.current.value
    private val icc = DockTabs.platformTabs(false, Platform.ICC)

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as MutableStateFlow<T>

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        coastPlaySeen = "com.coastplay"
        MusicFound.setForPreview(emptySet())      // read, and none: not left to whichever test ran before
        // the Ocean reads its own data, and this Driftwood is the one of the build file, whose notes whats_new.txt has
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.HEAD_UNIT)
        BuildConfigInfo.preview = VERSION to 20_000_055L
    }

    @After fun back() {
        cached.set(null, was)
        org.oceanlive.nova.CarSource.setForPreview(source); BuildConfigInfo.preview = null
        data(false); coastPlaySeen = null; MusicFound.setForPreview(null); OpenTab.flow.value = null
        Media.setForPreview(null, allowed = false); StockClimate.setForPreview(null); ParkSensors.setForPreview(null)
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    /** Settings that are really kept: the pictures' stand-in for Android has none, and some sections read theirs whole. */
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val results = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {}
        }
    }

    private val hour = 3_600_000L
    private val now = PREVIEW_NOW.time

    /** A car that answers, with trips, charges, chargers, a song, apps and an account; or none of it. */
    private fun data(on: Boolean) {
        Hub.setState(if (on) NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)) else NovaState())
        Hub.setUpdateStatus(if (on) "Up to date" else "Not checked yet")
        Hub.setSignals(if (!on) emptyMap() else mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 1.0, CarKeys.CHARGING to 0.0,
            CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 283.0, CarKeys.TIRE_RL to 280.0, CarKeys.TIRE_RR to 276.0))
        Media.setForPreview(if (on) NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null) else null, allowed = on)
        StockClimate.setForPreview(if (!on) null else StockClimate.Readings(power = true, sync = false, ac = true, auto = true, recirc = false, frontDefrost = false, rearDefrost = true, wheel = true,
            airflow = 2, driverC = 19.0, passengerC = 24.5, fan = 4, driverSeat = 2, passengerSeat = 0, rearLeftSeat = 1, rearRightSeat = 0, rearLocked = true,
            vents = mapOf(StockClimate.Vent.LEFT to StockClimate.VentAt(-40, 30, false), StockClimate.Vent.MID_LEFT to StockClimate.VentAt(0, 0, false),
                StockClimate.Vent.MID_RIGHT to StockClimate.VentAt(null, null, true), StockClimate.Vent.RIGHT to StockClimate.VentAt(55, -45, false))),
            airbag = if (on) false else null, offers = StockClimate.Offers.ALL)
        flow<List<Trip>>(TripLog, "_trips").value = if (!on) emptyList() else List(3) { Trip(now - (it + 1) * 26 * hour, now - (it + 1) * 26 * hour + hour / 2, 21.4 + it, true, 4.2, .6, 80.0, 74.0, 5.0) }
        flow<List<ChargeSession>>(TripLog, "_charges").value = if (!on) emptyList() else listOf(ChargeSession(now - 30 * hour, now - 24 * hour, 38.5, false, 31.0, 80.0, 10.8, List(40) { 10f + it % 3 * .2f }))
        flow<ChargersState>(Chargers, "_state").value = if (!on) ChargersState() else ChargersState(ChargersState.Status.READY, LatLon(37.8, -122.4), List(9) {
            NearCharger(Charger("c$it", 37.8 + it * .01, -122.4, "Harbor Station ${it + 1}", "Coast Electric", maxKw = if (it % 3 == 0) 7.2 else 150.0, plugs = listOf(if (it % 3 == 0) Plug.TYPE2 else Plug.CCS), capacity = 4), 1.2 + it, it * 40.0)
        }, radiusKm = 25.0)
        Copilot.setForPreview(Copilot.Status(enabled = on, signedIn = on))
        AppsList.setForPreview(if (!on) emptyList() else listOf("Browser", "Calendar", "CoastPlay", "Files", "Maps", "Music", "Podcasts", "Weather").map { n ->
            AppsList.Entry(ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "app.${n.lowercase()}"; name = "Main" } }, n)
        })
    }

    private fun shot(name: String, night: Boolean, content: @Composable () -> Unit) {
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context,
                LocalActivityResultRegistryOwner provides results,
                LocalRoadPreview provides RadarPreview.highway().scene) { NovaTheme { content() } }
        }
    }

    /** What isn't as full as it should be, of all pages looked at; told together at the end. */
    private val empty = mutableListOf<String>()
    private fun look(name: String, box: FrameBox, night: Boolean, end: Float = .8f) {
        val c = if (night) Stock.Night else Stock.Day
        // without the edge of the card: its round corners aren't content
        val f = Fullness.of(looked.last!!, FrameBox(box.x + 22f, box.y, box.w - 44f, box.h - 22f), density, listOf(c.ground, c.card, c.body, c.footer).map { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) })
        // the map page's map has the card's own grey by day, and is there down to the foot
        if (f.end < end || f.gap > 200f && !name.startsWith("navigate")) empty += "%s: ends at %.2f, %.0f dp empty".format(name, f.end, f.gap)
    }
    private fun full() = assertTrue(empty.joinToString("\n", "pages that are too empty:\n"), empty.isEmpty())

    private fun card(tab: Tab) = StockSizes.of(W / density, H / density, StockMenu.keys(icc, true).size, StockSizes.slot(tab)).page

    /** A page as the app opens it, or one [part] of it. */
    private fun page(name: String, tab: Tab, part: String? = null, night: Boolean = true) {
        OpenTab.flow.value = null
        // Battery opens on the part it had last; asked for one, it turns to it a moment later (not in a picture)
        context.getSharedPreferences("nova", 0).edit().putString("batteryView", part ?: "details").apply()
        shot("stock-page-$name", night) { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = tab, hardware = false) } }
        val box = if (tab == Tab.BATTERY && part == null)
            StockSizes.of(W / density, H / density, StockMenu.keys(icc, true).size, StockSizes.Slot.WIDE).page
        else card(tab)
        // the trip planner before a trip is a field and four settings, one line each
        look(name, box, night, if (tab == Tab.ROUTE) .7f else .8f)
    }

    private val parts = listOf("trips" to StockMore.TRIPS, "12v" to StockMore.V12, "battery-dash" to StockMore.DASH)

    private fun all(state: String, night: Boolean = true) {
        for (t in icc) if (t != Tab.HOME && t != Tab.SETTINGS) page("${t.name.lowercase()}$state", t, night = night)
        for ((n, e) in parts) page("$n$state", e.tab, e.page, night)
        page("car-data$state", Tab.CAR, StockMore.ALL, night)
    }

    @Test fun projectedRoadKeepsItsWidthWithParkingReadings() {
        data(true)
        fun render(name: String, page: Int): Looked.Shot {
            shot(name, true) { ProjectionOverview(Modifier.size(1160.dp, 430.dp), page, {}, null) }
            return requireNotNull(looked.last)
        }
        ParkSensors.setForPreview(emptyMap())
        val clear = render("road-clear", 1)
        ParkSensors.setForPreview(ParkSensors.Sensor.entries.associateWith { 1 })
        val near = render("road-near", 1)
        assertTrue((0 until 344).all { y -> (0 until 928).all { x -> clear[x, y] == near[x, y] } })
        render("car-near", 0)
    }

    @Test fun dockedThemes() {
        data(true)
        val looks = (NovaLooks.all + NovaLooks.Galaxy).filterNot { it.stock }
        for (look in looks) {
            val pages = listOf(Tab.HOME, Tab.MEDIA, Tab.BATTERY, Tab.CAR, Tab.APPS, Tab.SETTINGS, Tab.CLIMATE, Tab.NAVIGATE)
            for (tab in pages) {
                OpenTab.flow.value = null
                Themes.setForPreview(look, hour = 20f, night = true)
                val panel = ProjectionPanel(android.graphics.Rect(), true) {}
                val label = "docked-" + look.name.replace(" ", "-") + "-" + tab.name
                paparazzi.snapshot(label) {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW,
                        LocalInspectionMode provides true, LocalContext provides context,
                        LocalActivityResultRegistryOwner provides results, LocalPanelPreview provides panel) {
                        NovaTheme { NovaApp(start = tab, hardware = false) }
                    }
                }
                if (tab == Tab.NAVIGATE) assertTrue(label, panel.bounds.isEmpty)
                else assertTrue("$label ${panel.bounds}", panel.bounds == android.graphics.Rect(0, 64, 1080, 864))
            }
        }
    }

    @Test fun everyPageWithTheCarAnswering() { data(true); all(""); full() }
    @Test fun everyPageWithNothingToShowYet() { data(false); all("-none"); full() }
    @Test fun everyPageByDay() { data(true); all("-day", night = false); full() }

    /** OV Oops in the driver's own colours: the same pages, by day and at night. */
    @Test fun inOnesOwnColours() {
        data(true)
        try {
            for ((n, a, g) in listOf(Triple("sea", 0x5CE1E6, 0x050F22), Triple("red", 0xFF4343, null), Triple("cream", 0x7A3A14, 0xFBF4E6))) {
                MyColors.setForPreview(a, g)
                for (t in listOf(Tab.HOME, Tab.CLIMATE, Tab.MEDIA)) page("${t.name.lowercase()}-own-$n", t, night = n != "cream")
            }
        } finally { MyColors.setForPreview() }
    }

    /** Home's climate card, on every screen of the Ocean, and in a car without climate power and SYNC: no hole over or under what isn't there. */
    @Test fun homesClimateCard() {
        for ((w, h) in listOf(W to H, 1920 to 964)) {
            paparazzi.unsafeUpdateConfig(DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128, density = Density.create(128),
                orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT))
            val z = StockSizes.of(w / density, h / density, StockMenu.keys(icc, true).size, StockSizes.Slot.HOME)
            // beside the media card, by the shares of ui/StockHome.kt
            val card = z.page.copy(w = (z.page.w - 13f) * 485f / (485f + 653f))
            for (has in listOf(true, false)) for (on in listOf(true, false)) {
                data(on)
                StockClimate.setForPreview(if (on) StockClimate.Readings(power = true, sync = false, ac = true, auto = true, recirc = false, fan = 4, airflow = 2, driverC = 19.0, passengerC = 24.5)
                    else StockClimate.Readings(), offers = StockClimate.Offers.FIRST.copy(power = has, sync = has))
                OpenTab.flow.value = null
                val name = "home${if (w > h) "-turned" else ""}${if (has) "" else "-less"}${if (on) "" else "-none"}"
                shot("stock-page-$name", true) { NovaApp(hardware = false) }
                look(name, card, true)
            }
        }
        full()
    }

    /** Home's "More", and the climate page's with the drivers' own. */
    @Test fun whatIsBehindMore() {
        for (on in listOf(true, false)) {
            data(on)
            val state = if (on) "" else "-none"
            OpenTab.flow.value = null
            shot("stock-page-home-more$state", true) { CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { homeMore = true }) { NovaApp(hardware = false) } }
            look("home-more$state", card(Tab.CLIMATE), true)
            StockClimate.setForPreview(if (on) StockClimate.Readings(ac = true, auto = true, recirc = false, fan = 4, driverSeat = 2, passengerSeat = 0, driverC = 21.0, passengerC = 21.0) else StockClimate.Readings(),
                offers = StockClimate.Offers.ALL)
            StockClimateAsk.drivers = true
            page("climate-drivers$state", Tab.CLIMATE)
        }
        full()
    }

    /** The nine names of Settings: the first view of each, and its "More". */
    @Test fun everySettingsPage() {
        data(true)
        val z = card(Tab.SETTINGS)
        // beside the names, and without the thin bar that shows how far it is scrolled
        val right = FrameBox(z.x + 330f, z.y, z.w - 350f, z.h)
        // what the first views leave out stands behind "More"; a link shows its section whole (here the shortcuts' own)
        for (n in StockName.entries) for (more in listOf(false, true)) {
            if (more && n == StockName.AUDIO) continue            // all of it is on its first view
            OpenTab.flow.value = null
            val name = "settings-${n.name.lowercase()}${if (more) "-more" else ""}"
            shot("stock-page-$name", true) { CompositionLocalProvider(LocalStockSettings provides StockSettingsState(n, StockSettingsState.ALL, more = more)) { NovaApp(start = Tab.SETTINGS, hardware = false) } }
            // Settings has the map's room too, and its controls stand beside their names: a short page ends earlier
            look(name, right, true, end = .6f)
        }
        OpenTab.flow.value = null
        shot("stock-page-settings-shortcuts", true) {
            Themed { Box(Modifier.fillMaxSize().background(Stock.colours.card).padding(40.dp)) { CompositionLocalProvider(LocalStockGroup provides "Dock shortcuts") { Column { DockShortcutsSettings() } } } }
        }
        full()
    }

    @Composable
    private fun Themed(content: @Composable () -> Unit) = CompositionLocalProvider(LocalPlatform provides Platform.ICC, LocalHardware provides false, content = content)

    private companion object {
        val VERSION = Regex("""val driftwoodVersion = "([^"]+)"""").find(java.io.File("build.gradle.kts").readText())!!.groupValues[1]
    }
}

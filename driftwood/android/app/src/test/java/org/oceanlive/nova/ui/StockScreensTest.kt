package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.ParkSensors
import org.oceanlive.nova.icc.ParkSensors.Sensor
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.BtDevices
import org.oceanlive.nova.media.BtKind
import org.oceanlive.nova.media.CoastPlayPhones
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/**
 * Pictures of the whole of Driftwood in the Stock look (ui/StockFrame.kt): on the Ocean's screen upright (1080 x 1804 px,
 * and all 1920 of it) and turned, by day and at night, on small screens, with the wheel on
 * the right, and with pages hidden.
 */
class StockScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    /** Hot, air to the windshield and the feet. */
    private val hot = StockClimate.Readings(power = true, sync = true, ac = true, auto = false, recirc = false, frontDefrost = false, rearDefrost = false, wheel = true,
        airflow = 4, driverC = 32.5, passengerC = 32.5, fan = 4, driverSeat = 3, passengerSeat = 0, rearLeftSeat = 0, rearRightSeat = 0, rearLocked = true)
    /** Something near in front: left one ring, right two. */
    private val near = mapOf(Sensor.F0 to 4, Sensor.F3 to 3)

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        coastPlaySeen = "com.coastplay"
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        Hub.setSignals(mapOf(CarKeys.SOC to 78.0, CarKeys.RANGE_KM to 344.0, CarKeys.OUTSIDE_C to 5.0, CarKeys.LOCKED to 1.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        StockClimate.setForPreview(hot, airbag = false, offers = StockClimate.Offers.ALL)
        ParkSensors.setForPreview(emptyMap())
    }

    @After fun back() {
        cached.set(null, was)
        side(false); hidden(emptySet()); road(false)
        coastPlaySeen = null; CarPaint.resetForTest()
        OpenTab.flow.value = null
        StockClimate.setForPreview(null); ParkSensors.setForPreview(null)
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
    }

    private fun side(rhd: Boolean) { (DriveSide.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = rhd }
    private fun hidden(tabs: Set<Tab>) { (DockTabs.flow(paparazzi.context) as MutableStateFlow<Set<String>>).value = tabs.map { it.name }.toSet() }
    private fun road(on: Boolean) { (RoadCardPref.flow(paparazzi.context) as MutableStateFlow<Boolean>).value = on }

    private fun shot(name: String, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = night)
        paparazzi.snapshot("stock-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true,
                LocalRoadPreview provides RadarPreview.highway().scene) { NovaTheme { content() } }
        }
    }

    private fun app(name: String, tab: Tab, night: Boolean = true) {
        OpenTab.flow.value = null
        shot(name, night) { if (tab == Tab.CLIMATE) Climate() else NovaApp(start = tab, hardware = false) }
    }

    /** Climate as it is with the car answering (the page itself asks for the bridge, which isn't there on a PC). */
    @Composable
    private fun Climate(tabs: List<Tab> = DockTabs.platformTabs(false, Platform.ICC)) =
        CompositionLocalProvider(LocalTabs provides tabs, LocalHardware provides false) {
            Box(Modifier.fillMaxSize()) {
                Backdrop()
                StockFrame(Tab.CLIMATE, tabs, DriveSide.rhd, DockLift.DEFAULT, {}) { m -> Box(m) { StockClimateScreen(bridge = true) } }
            }
        }

    /** The whole of the Ocean's screen, with something near in front of the car. */
    @Test fun wholeScreen() {
        paparazzi.unsafeUpdateConfig(screen(1080, 1920))
        ParkSensors.setForPreview(near)
        app("whole", Tab.CLIMATE)
        app("whole-home", Tab.HOME)
    }

    @Test fun upright() {
        for (night in listOf(true, false)) for ((name, tab) in listOf("home" to Tab.HOME, "climate" to Tab.CLIMATE, "settings" to Tab.SETTINGS, "media" to Tab.MEDIA,
                "map" to Tab.NAVIGATE, "battery" to Tab.BATTERY, "car" to Tab.CAR, "apps" to Tab.APPS)) app(name, tab, night)
    }

    /** Away from Wi-Fi: the car's own signal, full and weak and gone. */
    @Test fun mobileSignal() {
        for ((name, r) in listOf("4g" to StockRadios(0, true, 4, "4G"), "weak" to StockRadios(null, false, 2, "5G"), "none" to StockRadios(0, null, 0, null),
            "carwifi" to StockRadios(0, true, 0, null, carWifi = 3), "both" to StockRadios(3, true, 4, "4G")))
            for (night in listOf(true, false)) shot("signal-$name", night) {
                CompositionLocalProvider(LocalStockRadios provides r) { NovaApp(start = Tab.HOME, hardware = false) }
            }
    }

    /** What opens under the status bar's signs. */
    private fun drop(name: String, open: StockDrop, night: Boolean = true, on: Boolean = true, ask: StockAsk? = null, flip: StockFlip = StockFlip(on),
                     net: StockInternet = StockInternet(Wifi.Link("Harbor Guest", 5180, 433), StockInternet.Over.WIFI, through = true)) = shot(name, night) {
        CompositionLocalProvider(LocalStockBar provides StockBar().apply { this.open = open; this.ask = ask }, LocalKnownPhones provides known, LocalStockInternet provides net, LocalStockFlip provides flip,
            LocalStockRadios provides if (on) StockRadios(3, true, 3, "4G") else StockRadios(null, null, wifiOff = true, bluetoothOff = true)) { NovaApp(start = Tab.HOME, hardware = false) }
    }
    private val known = mapOf("1" to CoastPlayPhones.Known(BtKind.IPHONE, "iPhone 17 Pro · iOS 27.2"))
    private val phones = listOf(BtDevices.Device("1", "Sam's phone with quite a long name of its own", audio = true, paired = true, calls = true), BtDevices.Device("2", "Pixel 9", false, true, calls = true, kind = BtKind.ANDROID),
        BtDevices.Device("3", "Pulse 21", false, true, kind = BtKind.PULSE, canCall = false), BtDevices.Device("4", "Old phone", false, true))

    @Test fun underTheStatusBar() {
        BtDevices.setForPreview(phones)
        try {
            for (night in listOf(true, false)) { drop("drop-bluetooth", StockDrop.BLUETOOTH, night); drop("drop-wifi", StockDrop.CONNECTION, night) }
            drop("drop-bluetooth-off", StockDrop.BLUETOOTH, on = false); drop("drop-wifi-off", StockDrop.CONNECTION, night = false, on = false)
            drop("drop-bluetooth-ask", StockDrop.BLUETOOTH, ask = StockAsk.bluetoothOff(phones.take(2).map { it.name }, false)); drop("drop-wifi-ask", StockDrop.CONNECTION, on = false, ask = StockAsk.wifiOn(true))
            drop("drop-bluetooth-refused", StockDrop.BLUETOOTH, flip = StockFlip(true, refused = true)); drop("drop-wifi-waiting", StockDrop.CONNECTION, flip = StockFlip(true, want = false))
            drop("drop-wifi-poor", StockDrop.CONNECTION, net = StockInternet(Wifi.Link("A network with a very long name that ends somewhere", 2412, 39), StockInternet.Over.WIFI))
            side(true); drop("drop-bluetooth-rhd", StockDrop.BLUETOOTH); side(false)
            paparazzi.unsafeUpdateConfig(screen(1920, 964))
            drop("drop-bluetooth-turned", StockDrop.BLUETOOTH); drop("drop-wifi-turned", StockDrop.CONNECTION, night = false)
            paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
            drop("drop-bluetooth-800x480", StockDrop.BLUETOOTH); drop("drop-wifi-800x480", StockDrop.CONNECTION)
            drop("drop-bluetooth-ask-800x480", StockDrop.BLUETOOTH, ask = StockAsk.bluetoothOff(phones.map { it.name }, false))
            paparazzi.unsafeUpdateConfig(screen(600, 500))
            shot("bluetooth-panel") { CompositionLocalProvider(LocalKnownPhones provides known) { BluetoothPanel(Modifier.fillMaxSize()) } }
        } finally { BtDevices.setForPreview(emptyList()) }
    }

    /** One chip, two parts: the Wi-Fi and the car's hotspot, in the card and in Settings. */
    @Test fun wifiAndHotspot() {
        val off = StockRadios(null, true, 3, "4G", wifiOff = true)
        for ((name, wifi, hotspot) in listOf(Triple("hotspot", false, true), Triple("wifi", true, false), Triple("off", false, false))) for (night in listOf(true, false)) shot("parts-$name", night) {
            CompositionLocalProvider(LocalStockBar provides StockBar().apply { open = StockDrop.CONNECTION }, LocalStockFlip provides StockFlip(wifi), LocalHotspotFlip provides StockFlip(hotspot),
                LocalStockInternet provides if (wifi) StockInternet(Wifi.Link("Harbor Guest", 5180, 433), StockInternet.Over.WIFI, through = true) else StockInternet(null, StockInternet.Over.OTHER, through = true),
                LocalStockRadios provides if (wifi) StockRadios(3, true, 3, "4G") else off) { NovaApp(start = Tab.HOME, hardware = false) }
        }
        for ((name, ask, hotspot) in listOf(Triple("ask-wifi", StockAsk.wifiOn(true), StockFlip(true)), Triple("ask-hotspot", StockAsk.hotspot(false, session = true), StockFlip(true)), Triple("refused", null, StockFlip(true, refused = true)))) shot("parts-$name") {
            CompositionLocalProvider(LocalStockBar provides StockBar().apply { open = StockDrop.CONNECTION; this.ask = ask }, LocalStockFlip provides StockFlip(false), LocalHotspotFlip provides hotspot,
                LocalStockRadios provides off) { NovaApp(start = Tab.HOME, hardware = false) }
        }
        for (look in listOf(NovaLooks.Stock, NovaLooks.Ocean)) for ((name, wifi, hotspot) in listOf(Triple("hotspot", false, true), Triple("wifi", true, false), Triple("off", false, false))) {
            Themes.setForPreview(look, hour = 20f, night = true)
            paparazzi.snapshot("wifi-panel-${look.name.lowercase()}-$name") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalHotspotFlip provides StockFlip(hotspot),
                    LocalWifiSeen provides WifiSeen(wifi, if (wifi) "Harbor Guest" else null)) {
                    NovaTheme { Column(Modifier.fillMaxSize().background(NovaColors.Deep).padding(30.dp)) { WifiPanel() } }
                }
            }
        }
    }

    /** The media bar while nothing plays. */
    @Test fun nothingPlays() {
        Media.setForPreview(null)
        for (night in listOf(true, false)) app("settings-quiet", Tab.SETTINGS, night)
    }

    /** What is behind "More": Home's own, and a page with its way back. */
    @Test fun more() {
        shot("home-more") {
            CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { homeMore = true }) { NovaApp(hardware = false) }
        }
        app("watch", Tab.WATCH)
        app("chargers", Tab.CHARGE)
    }

    @Test fun homeWithTheRoadCard() {
        road(true)
        app("home-road", Tab.HOME)
        paparazzi.unsafeUpdateConfig(screen(1920, 964))
        app("home-road-turned", Tab.HOME)
    }

    @Test fun turned() {
        paparazzi.unsafeUpdateConfig(screen(1920, 964))
        for (night in listOf(true, false)) app("home-turned", Tab.HOME, night)
        for ((name, tab) in listOf("climate" to Tab.CLIMATE, "settings" to Tab.SETTINGS, "map" to Tab.NAVIGATE, "media" to Tab.MEDIA, "apps" to Tab.APPS,
                "battery" to Tab.BATTERY, "car" to Tab.CAR, "chargers" to Tab.CHARGE, "watch" to Tab.WATCH)) app("$name-turned", tab)
    }

    @Test fun small() {
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160))
        for ((name, tab) in listOf("home" to Tab.HOME, "climate" to Tab.CLIMATE, "settings" to Tab.SETTINGS, "media" to Tab.MEDIA,
                "apps" to Tab.APPS, "battery" to Tab.BATTERY, "car" to Tab.CAR, "map" to Tab.NAVIGATE, "watch" to Tab.WATCH)) app("$name-800x480", tab)
        app("home-800x480", Tab.HOME, night = false)
        paparazzi.unsafeUpdateConfig(screen(1024, 600, 160))
        app("home-1024x600", Tab.HOME)
        paparazzi.unsafeUpdateConfig(screen(720, 1280, 160))
        app("home-720x1280", Tab.HOME)
    }

    @Test fun rightHandDrive() {
        side(true)
        for ((name, tab) in listOf("home" to Tab.HOME, "climate" to Tab.CLIMATE)) app("$name-rhd", tab)
    }

    /** The owner hid Climate, the map pages and Apps; no CoastPlay on this car. */
    @Test fun withPagesHidden() {
        hidden(setOf(Tab.CLIMATE, Tab.NAVIGATE, Tab.ROUTE, Tab.APPS, Tab.STORE)); coastPlaySeen = null
        app("home-hidden", Tab.HOME)
    }

    /** Nothing known: no car, no temperature, no song and no access to it, and the Demo car, which says so. */
    @Test fun nothingKnown() {
        Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
        StockClimate.setForPreview(StockClimate.Readings())
        app("home-no-data", Tab.HOME)
        org.oceanlive.nova.Demo.setForPreview(true)
        val source = org.oceanlive.nova.CarSource.current.value
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.DEMO)
        try { app("media-demo", Tab.MEDIA) } finally {
            org.oceanlive.nova.Demo.setForPreview(false); org.oceanlive.nova.CarSource.setForPreview(source)
        }
    }

    /** The parking sensors round the car: something near in front, everything right at the car, all clear; and the cameras' keys. */
    @Test fun sensors() {
        paparazzi.unsafeUpdateConfig(screen(1080, 512))
        for ((name, zones) in listOf("near" to near, "all-near" to Sensor.entries.associateWith { 1 }, "all-far" to Sensor.entries.associateWith { it.zones }, "clear" to emptyMap())) {
            ParkSensors.setForPreview(zones)
            for (night in if (name == "all-near") listOf(true, false) else listOf(true)) shot("sensors-$name", night) { Car(cameras = false) }
        }
        ParkSensors.setForPreview(near)
        shot("sensors-cameras") { Car(cameras = true) }
    }

    /** The car in its paint, the lightest and the darkest too, by night and by day. */
    @Test fun painted() {
        paparazzi.unsafeUpdateConfig(screen(1080, 512))
        for ((name, colour) in listOf("blue" to 0xFF115399, "white" to 0xFFF5F6F5, "black" to 0xFF171717)) {
            CarPaint.resetForTest(colour.toInt())
            for (night in listOf(true, false)) shot("painted-$name", night) { Car(cameras = true) }
        }
    }

    @Composable
    private fun Car(cameras: Boolean) = CompositionLocalProvider(LocalTabs provides DockTabs.platformTabs(false, Platform.ICC)) {
        Box(Modifier.fillMaxSize()) { Backdrop(); StockCarArea(Modifier.fillMaxSize(), cameras = cameras) }
    }
}

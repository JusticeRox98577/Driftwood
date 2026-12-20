package org.oceanlive.nova.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.ScreenOrientation
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.Card
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Tap
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** The time on the home clock in every picture (the time the first pictures were made), so they don't change with the clock. */
internal val PREVIEW_NOW: java.util.Date = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.NOVEMBER, 28, 8, 39) }.time

/** Pictures of the screens, made on the PC. Record: ./gradlew :app:recordPaparazziDebug */
class ScreensTest {
    // The Ocean's center screen: 17.1 in, 1920 x 1080 (landscape) or turned to portrait (Revolve), at the
    // density the Nova image sets (hdpi: 1280 x 720 dp), so text is big enough to read while driving.
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(screenWidth = 1920, screenHeight = 1080, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.HIGH),
        theme = "android:Theme.Material.NoActionBar",
    )

    /**
     * Pictures at rest. NovaApp reads Motion effects from its setting (default on with Nova hardware), which overrides the
     * LocalMotion the shots give: left on, the battery ring is caught at the start of its sweep (0 %) and the car half
     * drawn in. The setting is one per process, so it is set here for every test, whatever ran before.
     */
    @Before fun still() {
        Motion.setForPreview(false)
        // the screens themselves (not the first-start tour over them), each opening on its own start page
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
    }

    private fun sample() {
        Hub.setState(NovaState(
            linkUp = true, supervisorVersion = 1,
            status = Status(PowerState.RUN, true, Why.NONE, 12650, 0x6F),
            vehicle = Vehicle(Gear.P, 0, true),
            card = Card(0x6F, 0x00, 148500, 2),   // relays on, wake line held at 12 V and read back high
            tap = Tap(4, 3, 3, 2, 500000, listOf(2480, 2510, 3), 99, listOf(7, 7, 1), 2000000, 1234, 0),
            goodFrames = 18234, badFrames = 0,
        ))
        Hub.setSignals(mapOf("soc" to 78.0, "range_km" to 344.0, "tire_fl" to 283.0, "tire_fr" to 283.0, "tire_rl" to 248.0, "tire_rr" to 276.0, "locked" to 1.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        Hub.clearTap()
        Hub.addTap(listOf(
            CanFrame(4, 0, 0x2F1, 81234, byteArrayOf(0, 0x12, 0x34, 0x01, 0, 0, 0, 0)),
            CanFrame(4, 0, 0x2F1, 81260, byteArrayOf(1, 0x12, 0x38, 0x01, 0, 0, 0, 0)),
            CanFrame(4, 2, 0x18A, 81302, ByteArray(16) { it.toByte() }),
        ))
    }

    /** At rest: no animations, so the pictures show the finished state. */
    private fun shot(content: @Composable () -> Unit) =
        paparazzi.snapshot { CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { content() } } }

    @Test fun home() { sample(); shot { NovaApp(hardware = true) } }

    /** Home in every look (Settings, Theme): background, cards, dock and light bar follow the look. */
    @Test fun homeInEveryLook() {
        sample()
        // the home screen itself, not the first-start tour over it
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        val was = tour.value
        tour.value = false
        try {
            for (look in NovaLooks.all) {
                // Night Sky's accent at a fixed time of day (dusk into night); Driftwood by day (its night shot follows)
                Themes.setForPreview(look, hour = 20f, night = false)
                paparazzi.snapshot("home-${look.name.replace(' ', '-')}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { NovaApp(hardware = true) } }
                }
            }
            // Driftwood after dark (the night palette and the moonlit beach)
            Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = true)
            paparazzi.snapshot("home-Driftwood-night") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { NovaApp(hardware = true) } }
            }
            Themes.setForPreview(NovaLooks.Driftwood, night = false)
        } finally { Themes.setForPreview(NovaLooks.Ocean); tour.value = was }
    }

    /** Driftwood by day and at night on the other tabs: light cards, dark text, the controls in the brand's colours. */
    @Test fun driftwoodTabs() {
        sample()
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        val was = tour.value
        tour.value = false
        try {
            val screens: List<Pair<String, @Composable () -> Unit>> = listOf(
                "media" to { MediaScreen() }, "car" to { CarScreen() }, "apps" to { AppsScreen() },
                "settings" to { SettingsScreen() }, "climate" to { ClimateScreen() },   // (Battery hosts a View: not drawn here)
                "watch" to { WatchScreen() }, "navigate" to {
                    // as a preview: no GPS and no live map here (the screen draws the map's ground instead)
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalInspectionMode provides true) { org.oceanlive.nova.nav.ui.NavigateScreen() }
                },
            )
            // Navigate's planner, not its sign-in card
            org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status(signedIn = true))
            for (night in listOf(false, true)) for ((name, screen) in screens) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                paparazzi.snapshot("driftwood-$name${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                        NovaTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) { Backdrop(); screen() } }
                    }
                }
            }
        } finally {
            org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status())
            Themes.setForPreview(NovaLooks.Ocean, night = false); tour.value = was
        }
    }

    /** A trip under way for the Drive shots: three turns to Crystal Cove, 61 % at arrival. */
    private fun guiding(): org.oceanlive.nova.nav.NavUi {
        fun step(type: String, text: String, street: String, km: Double) = org.oceanlive.nova.nav.guide.NavStep(type, text, null, null, null,
            street, km, km * 1.5, 0, 0, emptyList(), null, null, null)
        val steps = listOf(step("start", "Head south", "Bayside Dr", 0.6), step("right", "Turn right onto Pacific Coast Hwy", "Pacific Coast Hwy", 3.2),
            step("slight_left", "Keep left onto CA-1 S", "CA-1 S", 15.8), step("right", "Turn right onto Los Trancos", "Los Trancos", 1.0),
            step("destination", "Arrive at Crystal Cove", "Crystal Cove", 0.0))
        val stepM = doubleArrayOf(0.0, 600.0, 3800.0, 19600.0, 20600.0)
        val route = org.oceanlive.nova.nav.guide.NavRoute(doubleArrayOf(33.60, 33.57), doubleArrayOf(-117.88, -117.84), doubleArrayOf(0.0, 20600.0),
            steps, stepM, emptyList(), 20.6, 26.0, "Crystal Cove", "", "")
        val g = org.oceanlive.nova.nav.guide.GuidanceState(true, 33.6, -117.88, 180.0, 0.0, 20600.0, 26 * 60.0, 1, 640.0, false, false, null, 0.0)
        return org.oceanlive.nova.nav.NavUi(phase = org.oceanlive.nova.nav.NavPhase.GUIDING, destination = org.oceanlive.nova.nav.NavPlace("Crystal Cove", "", 33.57, -117.84),
            route = route, guidance = g,
            energy = org.oceanlive.nova.nav.LiveEnergy(61.0, null, 61.0, org.oceanlive.nova.nav.energy.ReserveLevel.OK, null))
    }

    /**
     * The redesign's five spaces (design canvas R*.dc.html) through the whole app, by day and at night: the side dock,
     * the segments, and each space's page. Drive is shown on a trip (turn card, next steps, arrival bar).
     */
    @Test fun spaces() {
        sample()
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        val was = tour.value
        tour.value = false
        CabinTemp.setForPreview(21.1)
        org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status(signedIn = true))
        try {
            for (night in listOf(false, true)) for ((name, tab) in listOf("home" to Tab.HOME, "drive" to Tab.NAVIGATE, "drive-idle" to Tab.NAVIGATE,
                    "media" to Tab.MEDIA, "car" to Tab.CAR, "car-battery" to Tab.BATTERY, "apps" to Tab.APPS)) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                org.oceanlive.nova.nav.NavSession.setForPreview(if (name == "drive") guiding() else org.oceanlive.nova.nav.NavUi())
                OpenTab.flow.value = null
                paparazzi.snapshot("space-$name${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW,
                        androidx.compose.ui.platform.LocalInspectionMode provides true) {
                        NovaTheme { NovaApp(start = tab, hardware = false) }
                    }
                }
            }
        } finally {
            org.oceanlive.nova.nav.NavSession.setForPreview(org.oceanlive.nova.nav.NavUi())
            org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status())
            OpenTab.flow.value = null
            Themes.setForPreview(NovaLooks.Ocean, night = false); tour.value = was
        }
    }

    /** The "move to the regular Driftwood (formerly Nova)" card (handover/SwitchCardUi.kt), first and second question, by day and at night. */
    @Test fun switchCard() {
        val offer = org.oceanlive.nova.handover.SwitchOut.State()
        try {
            for (night in listOf(false, true)) for (confirm in listOf(false, true)) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                paparazzi.snapshot("switch${if (confirm) "-confirm" else ""}${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                        NovaTheme { org.oceanlive.nova.handover.SwitchCard(offer.copy(confirm = confirm), {}, {}, {}, {}) }
                    }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    /** Driftwood turned to portrait (Revolve, 720 x 1280 dp): the car's text sizes still fit. */
    @Test fun driftwoodPortrait() {
        sample()
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        val was = tour.value
        tour.value = false
        paparazzi.unsafeUpdateConfig(DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.PORTRAIT, density = com.android.resources.Density.HIGH))
        try {
            for (night in listOf(false, true)) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                paparazzi.snapshot("home-portrait${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { NovaApp(hardware = true) } }
                }
            }
            Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = false)
            paparazzi.snapshot("settings-portrait") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                    NovaTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) { Backdrop(); SettingsScreen() } }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false); tour.value = was }
    }

    /**
     * The owner's redesigned Road view (owner build only; RadarScreen.kt): a highway with four vehicles (one closing in
     * fast), a city street with a pedestrian and a cyclist, at night, a camera fault, in landscape, and the floating
     * mini radar. Portrait 1080 x 1920 unless named landscape (1920 x 1080).
     */
    @Test fun radarOwner() {
        val portrait = DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.PORTRAIT, density = com.android.resources.Density.HIGH)
        val landscape = DeviceConfig(screenWidth = 1920, screenHeight = 1080, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.HIGH)
        data class Shot(val name: String, val config: DeviceConfig, val night: Boolean, val scene: RadarPreview.Scene, val mini: Boolean = false)
        val shots = listOf(
            Shot("radarHighway", portrait, false, RadarPreview.highway()),
            Shot("radarCity", portrait, false, RadarPreview.city()),
            Shot("radarHighway-night", portrait, true, RadarPreview.highway()),
            Shot("radarCameraFault-night", portrait, true, RadarPreview.cameraFault()),
            Shot("radarLandscape", landscape, false, RadarPreview.highway()),
            Shot("radarLandscapeCity-night", landscape, true, RadarPreview.city()),
            Shot("miniRadar-night", landscape, true, RadarPreview.highway(), mini = true),
        )
        try {
            for (s in shots) {
                paparazzi.unsafeUpdateConfig(s.config)
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = s.night)
                paparazzi.snapshot(s.name) {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                        NovaTheme {
                            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                                Backdrop()
                                if (s.mini) {
                                    // the mini radar's window (340 x 230 dp) in its corner, over a plain page
                                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopEnd)
                                        .padding(top = 48.dp, end = 12.dp).size(340.dp, 230.dp)
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))) {
                                        RadarCanvas(s.scene.scene, androidx.compose.ui.Modifier.fillMaxSize(), compact = true, previewShown = s.scene.shown)
                                    }
                                } else androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().padding(24.dp)) {
                                    RoadScreen(ownerDesign = true, ownerPreview = s.scene)
                                }
                            }
                        }
                    }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    /** The Road view (beta) in portrait, Driftwood by day and at night: a fixed scene (nothing is polled here) and the empty road. */
    @Test fun roadView() {
        paparazzi.unsafeUpdateConfig(DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.PORTRAIT, density = com.android.resources.Density.HIGH))
        try {
            for (night in listOf(false, true)) for ((name, scene) in listOf("roadDemo" to RoadPreview.demo(), "roadEmpty" to RoadPreview.empty())) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                paparazzi.snapshot("$name${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) {
                        NovaTheme {
                            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                                Backdrop()
                                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().padding(24.dp),
                                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(18.dp)) {
                                    RoadCard(androidx.compose.ui.Modifier.fillMaxWidth().height(200.dp), previewScene = scene, ownerDesign = false)
                                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f)) { RoadScreen(previewScene = scene, ownerDesign = false) }
                                }
                            }
                        }
                    }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    /** The Theme picker's miniatures. */
    @Test fun themePicker() {
        Themes.setForPreview(NovaLooks.Ocean, hour = 20f)   // Night Sky's miniature at a fixed time of day
        shot { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().glass()) { ThemePicker() } }
    }

    @Test fun homeNoData() { Hub.setState(NovaState()); Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false); shot { NovaApp(hardware = true) } }

    @Test fun car() {
        sample()
        org.oceanlive.nova.car.CarControls.set(org.oceanlive.nova.car.Glass.FRONT, 1f)   // one window rolled down
        shot { NovaApp(start = Tab.CAR, hardware = true) }
        org.oceanlive.nova.car.CarControls.california(false)
    }

    /** A box with no Nova hardware (an Android head unit) in demo mode: sample data, no Status tab or screen switch. */
    @Test fun demoNoHardware() {
        Hub.setState(org.oceanlive.nova.Demo.sampleState(0.0))
        Hub.setSignals(org.oceanlive.nova.Demo.sampleSignals(0.0))
        org.oceanlive.nova.Demo.setForPreview(true)
        org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.DEMO)
        try {
            shot { NovaApp(hardware = false) }
        } finally {
            org.oceanlive.nova.Demo.setForPreview(false)
            org.oceanlive.nova.CarSource.setForPreview(org.oceanlive.nova.Source.NOVA)
        }
    }

    @Test fun carTurned() {
        sample()
        shot {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                Backdrop()
                TouchCar(androidx.compose.ui.Modifier.fillMaxWidth(.6f), animate = false, startTurn = androidx.compose.ui.geometry.Offset(.55f, .2f))
            }
        }
    }

    @Test fun media() { sample(); shot { NovaApp(start = Tab.MEDIA, hardware = true) } }

    @Test fun status() { sample(); shot { StatusScreenPreview() } }

    @Test fun homePortrait() {
        sample()
        paparazzi.unsafeUpdateConfig(DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.PORTRAIT, density = com.android.resources.Density.HIGH))
        shot { NovaApp(hardware = true) }
    }
}

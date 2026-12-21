package org.oceanlive.nova.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** Galaxy (ui/Galaxy.kt) on the car's screen: Home, Drive, Settings and the May 4 greeting. Record: ./gradlew :app:recordPaparazziDebug */
class GalaxyScreensTest {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(screenWidth = 1920, screenHeight = 1080, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.HIGH),
        theme = "android:Theme.Material.NoActionBar",
    )

    private var tourWas: Boolean? = null

    @Before fun setUp() {
        Motion.setForPreview(false)
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        tourWas = tour.value
        tour.value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState(
            linkUp = true, supervisorVersion = 1,
            status = Status(PowerState.RUN, true, Why.NONE, 12650, 0x6F),
            vehicle = Vehicle(Gear.P, 0, true),
        ))
        Hub.setSignals(mapOf("soc" to 78.0, "range_km" to 344.0, "tire_fl" to 283.0, "tire_fr" to 283.0, "tire_rl" to 248.0, "tire_rr" to 276.0, "locked" to 1.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
        // Galaxy over the owner's Driftwood, as on May 4
        Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = false)
        Themes.setGalaxyForPreview(true)
    }

    @After fun tearDown() {
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = tourWas
        org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status())
    }

    private fun shot(name: String, content: @Composable () -> Unit) = paparazzi.snapshot(name) {
        CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { content() } }
    }

    @Test fun home() = shot("galaxy-home") { NovaApp(hardware = true) }

    @Test fun drive() {
        org.oceanlive.nova.copilot.Copilot.setForPreview(org.oceanlive.nova.copilot.Copilot.Status(signedIn = true))
        // as a preview: no GPS and no live map (the planner over the map's ground)
        shot("galaxy-drive") {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalInspectionMode provides true) { NovaApp(start = Tab.NAVIGATE, hardware = true) }
        }
    }

    @Test fun car() = shot("galaxy-car") { NovaApp(start = Tab.CAR, hardware = true) }

    @Test fun settings() = shot("galaxy-settings") { NovaApp(start = Tab.SETTINGS, hardware = true) }

    /** Settings, Theme: the picker and the Galaxy theme row (Off / On / Only on May 4). */
    @Test fun settingsTheme() = shot("galaxy-settings-theme") {
        Box(Modifier.fillMaxSize()) {
            Backdrop()
            Column(Modifier.align(Alignment.Center).width(1150.dp).glass(rounded(30.dp)).padding(28.dp)) {
                ThemePicker()
                GalaxySettings()
            }
        }
    }

    @Test fun intro() = shot("galaxy-intro") {
        Box(Modifier.fillMaxSize()) { NovaApp(hardware = true); GalaxyIntroCard(onDone = {}, onNotToday = {}) }
    }

    /** The tab change streak, halfway (it runs for a third of a second in Park). */
    @Test fun streak() = shot("galaxy-streak") {
        Box(Modifier.fillMaxSize()) {
            NovaApp(hardware = true)
            val look = LocalNovaLook.current
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawStreak(look, .45f) }
        }
    }
}

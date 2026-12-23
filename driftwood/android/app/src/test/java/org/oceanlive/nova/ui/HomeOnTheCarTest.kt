package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/**
 * Pictures of Home and the climate controls at the size of the Ocean's own center screen: 1080 x 1804 px of it are the
 * apps', at 128 dpi (its ro.sf.lcd_density), so 1350 x 2255 dp upright, and the same turned.
 */
class HomeOnTheCarTest {
    private fun car(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = car(1080, 1804), theme = "android:Theme.Material.NoActionBar")

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState())
        Hub.setSignals(mapOf("soc" to 78.0, "range_km" to 344.0))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
    }

    @After fun back() {
        cached.set(null, was)
        (RoadCardPref.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = false
        Themes.setForPreview(NovaLooks.Ocean, night = false)
        Hub.setSignals(emptyMap()); Media.setForPreview(null, allowed = false)
    }

    private fun shot(name: String, night: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true,
                LocalRoadPreview provides RadarPreview.highway().scene) { NovaTheme { content() } }
        }
    }

    @Test fun home() {
        for ((way, c) in listOf("upright" to car(1080, 1804), "turned" to car(1920, 964))) {
            paparazzi.unsafeUpdateConfig(c)
            for (road in listOf(true, false)) for (night in listOf(false, true)) {
                if (!road && night) continue
                (RoadCardPref.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = road
                shot("car-home-$way${if (road) "-road" else ""}${if (night) "-night" else ""}", night) { NovaApp(hardware = false) }
            }
        }
    }

    /** Everyone else's Road card (not the owner's drawing) at the sizes Home now gives it, upright and turned. */
    @Test fun roadCardForEveryone() {
        for (night in listOf(false, true)) shot("car-road-card${if (night) "-night" else ""}", night) {
            Box(Modifier.fillMaxSize()) {
                Backdrop()
                androidx.compose.foundation.layout.Column(Modifier.padding(24.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(18.dp)) {
                    RoadCard(Modifier.fillMaxWidth().height(510.dp), previewScene = RoadPreview.demo(), ownerDesign = false)
                    RoadCard(Modifier.fillMaxWidth(.8f).height(380.dp), previewScene = RoadPreview.demo(), ownerDesign = false)
                    RoadCard(Modifier.fillMaxWidth().height(510.dp), previewScene = RoadPreview.empty(), ownerDesign = false)
                }
            }
        }
    }

    @Test fun climate() {
        val live = org.oceanlive.nova.icc.LiveCatalog.CLIMATE_STATUS
        fun v(raw: String) = org.oceanlive.nova.icc.LiveCarData.Value(raw, raw.toDoubleOrNull(), raw, 0L)
        val on = live.entries.associate { (c, p) -> p to v(if (c.name == "AC" || c.name == "AUTO") "1" else "0") } + mapOf(
            org.oceanlive.nova.icc.ClimateControl.Temp.DRIVER.status to v("21.0"),
            org.oceanlive.nova.icc.ClimateControl.Temp.PASSENGER.status to v("20.5"),
            org.oceanlive.nova.icc.LiveCatalog.FAN to v("3"),
            org.oceanlive.nova.icc.ClimateControl.AIRFLOW_DRIVER_STATUS to v("2"),
        )
        for (night in listOf(false, true)) shot("car-climate${if (night) "-night" else ""}", night) {
            Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { ClimateFullPanel(on, true, Modifier.fillMaxWidth()) } }
        }
    }
}

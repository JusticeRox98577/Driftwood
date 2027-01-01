package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Source
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.Mode
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdMapping
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot

/**
 * A box without Nova hardware (a CarPlay "AI box" showing Android inside the car's CarPlay area, or an
 * Android head unit) reading the car through an OBD adapter, at the screen sizes such boxes use.
 * Record: ./gradlew :app:recordPaparazziDebug
 */
class AiBoxScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = size(1920, 720, Density.HIGH), theme = "android:Theme.Material.NoActionBar")

    private fun size(w: Int, h: Int, d: Density) = DeviceConfig(
        screenWidth = w, screenHeight = h, xdpi = d.dpiValue, ydpi = d.dpiValue,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = d,
    )

    /** An Ocean on the adapter: parked, 78 %, 12.6 V, pack at 21 °C. */
    private fun obd() {
        val snap = Snapshot(soc = 78.0, packV = 402.0, packA = -0.6, tempAvg = 21.0, aux12v = 12.62, odometerKm = 18342.0, time = 1)
        Obd.setForPreview(ObdState(ObdStatus.Live, adapterName = "vLinker MC-IOS", adapterAddress = "AA:BB:CC:DD:EE:01", snapshot = snap))
        CarSource.setForPreview(Source.OBD)
        Hub.setState(ObdMapping.novaState(true, snap))
        Hub.setSignals(ObdMapping.signals(snap, Mode.Parked, Battery.BIG))
        Media.setForPreview(NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", "com.spotify.music", true, 84_000, 0, 1f, 221_000, null))
    }

    /** The screens themselves, not the first-start tour over them. */
    private var tourWas: Boolean? = null
    @org.junit.Before fun noTour() {
        val tour = Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>
        tourWas = tour.value; tour.value = false
        OpenTab.flow.value = null   // each shot opens on its own start page
        org.oceanlive.nova.voice.VoiceNav.requests.value?.let { org.oceanlive.nova.voice.VoiceNav.consumed(it.id) }   // and not on one another test asked for a moment ago
        Themes.setForPreview(NovaLooks.Driftwood, hour = 12f, night = false)
    }

    @After fun reset() {
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = tourWas
        CarSource.setForPreview(Source.NOVA)
        Obd.setForPreview(ObdState())
    }

    private fun shot(content: @Composable () -> Unit) =
        paparazzi.snapshot { CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW) { NovaTheme { content() } } }

    /** 1920 x 720 ultra-wide at hdpi (1280 x 480 dp). */
    @Test fun obdHomeUltraWide() { obd(); shot { NovaApp(hardware = false) } }

    /** 1024 x 600 at mdpi, a common head-unit and AI-box size. */
    @Test fun obdHome1024x600() { obd(); paparazzi.unsafeUpdateConfig(size(1024, 600, Density.MEDIUM)); shot { NovaApp(hardware = false) } }

    /** 800 x 480 at mdpi, the smallest. */
    @Test fun obdHome800x480() { obd(); paparazzi.unsafeUpdateConfig(size(800, 480, Density.MEDIUM)); shot { NovaApp(hardware = false) } }

    /** The Car screen without hardware: no window taps, no tire row (OBD has none), the SuperNova note. 1280 x 720 at mdpi. */
    @Test fun carNoHardware() { obd(); paparazzi.unsafeUpdateConfig(size(1280, 720, Density.MEDIUM)); shot { NovaApp(start = Tab.CAR, hardware = false) } }

    // Checked by eye while making the layouts fit; kept so a change that breaks a small screen shows up.
    @Test fun carNoHardware800x480() { obd(); paparazzi.unsafeUpdateConfig(size(800, 480, Density.MEDIUM)); shot { NovaApp(start = Tab.CAR, hardware = false) } }

    @Test fun obdHome1280x720() { obd(); paparazzi.unsafeUpdateConfig(size(1280, 720, Density.MEDIUM)); shot { NovaApp(hardware = false) } }
}

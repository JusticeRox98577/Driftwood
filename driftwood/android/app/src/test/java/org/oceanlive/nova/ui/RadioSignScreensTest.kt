package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.media.CarRadio
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** Pictures of a station of the car's radio without a logo (NovaIcon.RADIO), and of a song without a cover beside it. */
class RadioSignScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 128, ydpi = 128, orientation = ScreenOrientation.PORTRAIT, density = Density.create(128)),
        theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val station = NowPlaying("Harbor FM", "Midnight Coastline", "Radio", CarRadio.PACKAGE, true, 0, 0, 1f, 0, null)
    private val song = station.copy(packageName = "com.spotify.music")

    @After fun back() { Media.setForPreview(null, allowed = false); Themes.setForPreview(NovaLooks.Ocean, night = false) }

    @Test fun covers() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) for (night in listOf(true, false)) {
            Themes.setForPreview(look, hour = if (night) 22f else 12f, night = night)
            paparazzi.snapshot("radio-${look.name.lowercase().filter { it.isLetter() }}-${if (night) "night" else "day"}") {
                CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true) { NovaTheme {
                    Column(Modifier.fillMaxSize().background(NovaColors.Deep)) { for (size in listOf(60.dp, 84.dp, 200.dp, 340.dp)) Row { for (n in listOf(station, song))
                        Column(Modifier.padding(20.dp)) { if (look.stock) StockCover(n, size, 12.dp) else Artwork(n, size, 22.dp) } } }
                } }
            }
        }
    }

    @Test fun pages() {
        Media.setForPreview(station)
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) {
            Themes.setForPreview(look, hour = 22f, night = true)
            paparazzi.snapshot("radio-page-${look.name.lowercase().filter { it.isLetter() }}") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) { NovaTheme { NovaApp(start = Tab.MEDIA, hardware = false) } }
            }
        }
    }
}

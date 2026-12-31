package org.oceanlive.nova.ui

import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.*
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

class StockPlayerTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 921, screenHeight = 990,
        xdpi = 128, ydpi = 128, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)
    private val track = NowPlaying("Midnight Coastline", "Harbor Lights", "CoastPlay", "com.coastplay", false, 82000, 0, 1f, 225000, null)

    @Before fun setup() {
        Themes.setForPreview(NovaLooks.Stock, hour = 20f, night = true)
        Media.setForPreview(track)
        coastPlaySeen = track.packageName
    }

    @After fun reset() {
        coastPlaySeen = null
        Media.setForPreview(null, allowed = false)
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    @Test fun sourceSheet() {
        screen.snapshot("player-source") {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                NovaTheme {
                    Box(Modifier.fillMaxSize().background(Stock.colours.card)) {
                        StockMediaPage(Modifier.fillMaxSize())
                        StockSources(track) {}
                    }
                }
            }
        }
    }

    /** CoastPlay's songs can't be played from a list: none is offered beside them, and the other buttons take the room. */
    @Test fun noListsBesideCoastPlay() {
        val finger = Fingers(screen)
        finger.frames("music-coastplay", {}, {
            for (name in listOf("Source", "Karaoke", "More")) Assert.assertTrue(finger.part(name).width > 0)
            for (name in listOf("Last played", "Favorites")) Assert.assertTrue(name, runCatching { finger.part(name) }.isFailure)
        }, {}) {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                NovaTheme { Box(Modifier.fillMaxSize().background(Stock.colours.card)) { StockMediaPage(Modifier.fillMaxSize()) } }
            }
        }
    }

    @Test fun sourceAndHistoryReturnToTheSamePlayer() {
        Media.setForPreview(track.copy(app = "Spotify", packageName = "com.spotify.music"))
        val finger = Fingers(screen)
        fun tap(name: String) {
            val p = finger.part(name).center
            finger.touch(MotionEvent.ACTION_DOWN, p)
            finger.touch(MotionEvent.ACTION_UP, p)
        }
        var opened = false
        finger.frames("music-controls",
            {}, { tap("Source") }, {}, {}, {
                for (item in MusicSource.entries) Assert.assertTrue(finger.part(item.title).width > 0)
                tap("Done")
            }, {}, {}, { tap("Last played") }, {}, {}, { tap("Back") }, {}, {},
            { tap("Favorites") }, {}, {}, { tap("Back") }, {}, {}, { tap("More") }, {}, {}
        ) {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                NovaTheme { StockMediaPage(Modifier.fillMaxSize(), onMore = { opened = true }) }
            }
        }
        Assert.assertTrue(opened)
    }
}

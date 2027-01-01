package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.media.Played
import org.oceanlive.nova.media.PlayedStore
import org.oceanlive.nova.media.SleepTimer

/** Pictures of Media and of what is behind its "More": the sleep timer, the songs played last and the favorites. */
class MediaMoreScreensTest {
    private val looked = Looked()
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1804), theme = "android:Theme.Material.NoActionBar", snapshotHandler = looked.handler, useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val context by lazy { KeptSettings(paparazzi.context) }
    private val music = "com.spotify.music"
    private val songs = listOf("Midnight Coastline" to "Harbor Lights", "Low Tide" to "The Saltwater Sisters", "Coast FM" to "", "Paper Boats" to "Anna Vale", "A Very Long Song Title That Runs on and on Until the End of the Row" to "The Orchestra of the Northern Harbour",
        "Lanterns" to "Harbor Lights", "Driftwood Fire" to "Miles Away", "Undertow" to "Anna Vale", "Northbound" to "Grey Whale").mapIndexed { i, (t, a) ->
            Played.Song(t, a, if (i == 3) "Bluetooth" else if (i == 2) "TuneIn" else "Spotify", if (i == 3) "com.android.bluetooth" else if (i == 2) "tunein.player" else music, 1_000L - i, station = i == 2, star = if (i in setOf(1, 2, 6)) 10L + i else 0L) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        coastPlaySeen = "com.coastplay"
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
        song(true); PlayedStore.setForPreview(songs)
        AppsList.setForPreview(listOf("Podcasts", "Radio").map { n -> AppsList.Entry(android.content.pm.ResolveInfo().apply { activityInfo = android.content.pm.ActivityInfo().apply { packageName = "app.$n"; name = "Main" } }, n) })
        MusicFound.setForPreview(setOf("app.Podcasts", "app.Radio"))
    }

    @After fun back() {
        cached.set(null, was); coastPlaySeen = null; OpenTab.flow.value = null
        PlayedStore.setForPreview(emptyList()); SleepTimer.setForPreview(SleepTimer.State()); AppsList.setForPreview(null); MusicFound.setForPreview(null)
        Media.setForPreview(null, allowed = false); Hub.setState(NovaState()); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun song(on: Boolean, allowed: Boolean = true) =
        Media.setForPreview(if (on) NowPlaying("Midnight Coastline", "Harbor Lights", "Spotify", music, true, 84_000, 0, 1f, 221_000, null) else null, allowed = allowed)
    /** Asked again for each picture: the pictures' clock doesn't stand still between them. */
    private var choice = SleepTimer.Choice.OFF
    private fun timer(c: SleepTimer.Choice) { choice = c }
    private fun run(c: SleepTimer.Choice) = SleepTimer.setForPreview(if (c == SleepTimer.Choice.OFF) SleepTimer.State() else SleepTimer.State(c, android.os.SystemClock.elapsedRealtime() + 14 * 60_000L - 5_000))

    private fun shot(name: String, look: NovaLook = NovaLooks.Stock, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        OpenTab.flow.value = null
        paparazzi.snapshot("media-$name${if (night) "" else "-day"}") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalContext provides context) { androidx.compose.runtime.remember { run(choice) }; NovaTheme { content() } }
        }
    }

    private fun page(part: String? = "more"): @Composable () -> Unit = {
        CompositionLocalProvider(LocalStockFrame provides StockFrameState().apply { this.part = part }) { NovaApp(start = Tab.MEDIA, hardware = false) }
    }

    private fun full(name: String) {
        val z = StockSizes.of(1080 / .8f, 1804 / .8f, StockMenu.keys(DockTabs.platformTabs(false, Platform.ICC), true).size, StockSizes.slot(Tab.MEDIA)).forPage(Tab.MEDIA).page
        val c = Stock.Night
        val f = Fullness.of(looked.last!!, FrameBox(z.x + 22f, z.y, z.w - 44f, z.h - 22f), .8f, listOf(c.ground, c.card, c.body, c.footer).map { android.graphics.Color.argb(255, (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) })
        assertTrue("$name: ends at ${f.end}, ${f.gap} dp empty", f.end >= .8f && f.gap <= 200f)
    }

    @Test fun behindMore() {
        shot("more", content = page()); full("more")
        shot("more", night = false, content = page())
        timer(SleepTimer.Choice.M15); shot("more-timer", content = page()); shot("page-timer", content = page(null)); full("page"); timer(SleepTimer.Choice.OFF)
        shot("page", content = page(null)); shot("page", night = false, content = page(null))
        PlayedStore.setForPreview(emptyList()); song(false); shot("more-none", content = page()); full("more-none")
        song(false, allowed = false); shot("more-no-access", content = page()); full("more-no-access")
    }

    @Test fun otherScreens() {
        paparazzi.unsafeUpdateConfig(screen(1920, 964)); shot("more-turned", content = page()); shot("page-turned", content = page(null))
        paparazzi.unsafeUpdateConfig(screen(800, 480, 160)); shot("more-small", content = page()); shot("page-small", content = page(null))
    }

    @Test fun otherLooks() {
        timer(SleepTimer.Choice.M15)
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Ocean)) {
            shot("page-${look.name}", look, night = look != NovaLooks.Driftwood) { NovaApp(start = Tab.MEDIA, hardware = false) }
            shot("more-${look.name}", look, night = look != NovaLooks.Driftwood) { Box(Modifier.fillMaxSize()) { Backdrop(); Box(Modifier.padding(24.dp)) { PlayedPage {} } } }
        }
    }
}

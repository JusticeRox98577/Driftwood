package org.oceanlive.nova.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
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
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.CarRadio
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying

/** The car's radio on the screens: a station CoastPlay knows (its name and logo are invented here), and one it doesn't. */
class RadioStationScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 160, ydpi = 160, density = Density.MEDIUM, orientation = ScreenOrientation.PORTRAIT),
        theme = "android:Theme.Material.NoActionBar")
    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
        Hub.setState(NovaState(linkUp = true, vehicle = Vehicle(Gear.P, 0, true)))
    }

    @After fun back() {
        cached.set(null, was); OpenTab.flow.value = null
        Hub.setState(NovaState()); Media.setForPreview(null, allowed = false); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    /** A lighthouse in a square. */
    private fun logo(): Bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFF17456B.toInt())
        p.color = 0xFFFFC857.toInt(); c.drawCircle(256f, 150f, 62f, p)
        p.color = 0xFFFFFFFF.toInt(); c.drawPath(Path().apply { moveTo(212f, 210f); lineTo(300f, 210f); lineTo(330f, 420f); lineTo(182f, 420f); close() }, p)
        p.color = 0xFFE4572E.toInt(); c.drawRect(RectF(200f, 290f, 312f, 340f), p)
    }

    private fun radio(known: Boolean) = Media.setForPreview(if (known) NowPlaying("Harbor 98.7", "Low Tide - The Pilots", "Radio", CarRadio.PACKAGE, true, 0, 0, 1f, 0, logo())
        else NowPlaying("", "", "Radio", CarRadio.PACKAGE, true, 0, 0, 1f, 0, null))

    @Test fun theStation() {
        for ((name, look) in listOf("stock" to NovaLooks.Stock, "driftwood" to NovaLooks.Driftwood, "ocean" to NovaLooks.Ocean))
            for ((page, tab) in listOf("home" to Tab.HOME, "media" to Tab.MEDIA, "settings" to Tab.SETTINGS)) for (known in listOf(true, false)) {
                if (page == "settings" && look != NovaLooks.Stock) continue
                radio(known)
                Themes.setForPreview(look, hour = 20f, night = true)
                OpenTab.flow.value = null
                paparazzi.snapshot("radio-$name-$page${if (known) "" else "-unknown"}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) { NovaTheme { NovaApp(start = tab, hardware = false) } }
                }
            }
    }

    @Test fun theCard() {
        paparazzi.unsafeUpdateConfig(DeviceConfig(screenWidth = 640, screenHeight = 640, xdpi = 160, ydpi = 160, density = Density.MEDIUM, orientation = ScreenOrientation.PORTRAIT))
        for (known in listOf(true, false)) {
            radio(known)
            for ((name, look) in listOf("stock" to NovaLooks.Stock, "ocean" to NovaLooks.Ocean)) {
                Themes.setForPreview(look, hour = 20f, night = true)
                paparazzi.snapshot("radio-card-$name${if (known) "" else "-unknown"}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true) {
                        NovaTheme { Box(Modifier.fillMaxSize().padding(20.dp)) { if (Stock.on) StockMediaCard(Modifier.fillMaxSize()) else MediaCard(Modifier.fillMaxSize()) } }
                    }
                }
            }
        }
    }
}

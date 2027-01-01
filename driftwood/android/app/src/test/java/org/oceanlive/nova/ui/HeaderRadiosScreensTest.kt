package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Source

/** Pictures of the header's radio signs (ui/HeaderRadios.kt): every look, every state, and the places with the least room. */
class HeaderRadiosScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920, 128), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = CarSource.current.value

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        Motion.setForPreview(false); (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false; CarSource.setForPreview(Source.HEAD_UNIT)
    }

    @After fun back() {
        cached.set(null, was); CarSource.setForPreview(source)
        Lang.loadJson("{}", translated = false); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun speak(lang: String) = if (lang == "en") Lang.loadJson("{}", translated = false) else Lang.loadJson(java.io.File("src/main/assets/lang/$lang.json").readText(), code = lang)

    private val states = listOf("wifi-4g" to StockRadios(3, false, 3, "4G"), "4g" to StockRadios(0, false, 4, "4G"),
        "off" to StockRadios(null, null, wifiOff = true, bluetoothOff = true), "phone" to StockRadios(4, true, 4, "5G"))

    private fun app(name: String, look: NovaLook, night: Boolean, r: StockRadios, tab: Tab = Tab.HOME) {
        Themes.setForPreview(look, hour = if (night) 22f else 12f, night = night)
        paparazzi.snapshot("header-$name") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalStockRadios provides r) {
                NovaTheme { NovaApp(start = tab, hardware = false) }
            }
        }
    }

    @Test fun everyLook() {
        for (look in NovaLooks.all + NovaLooks.Galaxy) if (!look.stock) for (night in listOf(false, true)) app("look-${look.name.lowercase().filter { it.isLetterOrDigit() }}-${if (night) "night" else "day"}", look, night, states[3].second)
    }

    @Test fun everyState() {
        for (night in listOf(false, true)) for ((name, r) in states) app("state-$name-${if (night) "night" else "day"}", NovaLooks.Driftwood, night, r)
    }

    @Test fun smallScreens() {
        for ((w, h) in listOf(1024 to 600, 800 to 480)) { paparazzi.unsafeUpdateConfig(screen(w, h, 160))
            for (lang in listOf("en", "de", "uk")) { speak(lang); for (tab in listOf(Tab.HOME, Tab.SETTINGS)) app("small-$w-$lang-${tab.name.lowercase()}", NovaLooks.Driftwood, false, states[3].second, tab) } }
    }

    /** The header by itself as wide as it gets on each screen in the longest languages: what gives way for want of room. */
    @Test fun leastRoom() {
        for (lang in listOf("en", "de", "uk", "fr", "fi", "ru", "ar")) { speak(lang); Themes.setForPreview(NovaLooks.Driftwood, hour = 12f, night = false)
            paparazzi.snapshot("header-room-$lang") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides false, LocalStockRadios provides states[3].second) {
                    NovaTheme { Column(Modifier.fillMaxSize().background(NovaColors.Deep)) {
                        for (w in listOf(1302, 1100, 1000, 900, 868, 800, 756, 700, 644)) for (s in listOf(Space.CAR, Space.APPS))
                            Box(Modifier.padding(6.dp).fillMaxWidth(w / 1350f)) { SpaceHeader(s, s.tabs, s.tabs[0], brand = w == 1302) {} }
                    } }
                }
            }
        }
    }
}

package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Source
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.SecondButton
import org.oceanlive.nova.ui.kit.TextButton

/** Pictures of Settings with the signs before the names (ui/SettingSigns.kt): the longest languages, the two layouts of OV Oops, another look, and small screens. */
class SettingSignsScreensTest {
    private fun screen(w: Int, h: Int, dpi: Int = 128) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = dpi, ydpi = dpi,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(dpi))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = CarSource.current.value
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        org.oceanlive.nova.SecretPrefs.of(context)
        Motion.setForPreview(false); CarSource.setForPreview(Source.HEAD_UNIT)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
    }

    @After fun back() {
        cached.set(null, was); CarSource.setForPreview(source); noFocus()
        Lang.loadJson("{}", translated = false); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun noFocus() { SettingsFocus.flow.value?.let { SettingsFocus.done(it) }; SettingsFound.target?.let { SettingsFound.done(it) } }
    private fun speak(lang: String) = if (lang == "en") Lang.loadJson("{}", translated = false) else Lang.loadJson(java.io.File("src/main/assets/lang/$lang.json").readText(), code = lang)

    private fun shot(name: String, look: NovaLook, night: Boolean, open: StockSettingsState? = null) {
        Themes.setForPreview(look, hour = if (night) 20f else 12f, night = night)
        paparazzi.snapshot("signs-$name") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalStockSettings provides open, LocalContext provides context) {
                NovaTheme { NovaApp(start = Tab.SETTINGS, hardware = false) }
            }
        }
    }

    private fun page(name: StockName) = StockSettingsState(name, StockSettingsState.ALL, list = false)

    @Test fun stock() {
        for (lang in listOf("en", "de")) { speak(lang)
            for (n in listOf(StockName.DISPLAY, StockName.SOFTWARE)) shot("stock-$lang-${n.name.lowercase()}", NovaLooks.Stock, true, page(n))
            shot("stock-$lang-list", NovaLooks.Stock, true, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL, list = true, at = 20)) }
        speak("en"); shot("stock-day", NovaLooks.Stock, false, page(StockName.DISPLAY))
    }

    /** "Add a driver" and its like are names in a button: their sign would lie across its edge. */
    @Test fun noneInAButton() {
        for (look in listOf(NovaLooks.Stock, NovaLooks.Driftwood)) { Themes.setForPreview(look, hour = 20f, night = true)
            val room = mutableMapOf<String, Boolean>()
            val say: @Composable (String) -> Unit = { room[it] = LocalSignRoom.current; RowTitle("Add a driver") }
            paparazzi.snapshot("signs-button-${look.name}") {
                CompositionLocalProvider(LocalInspectionMode provides true, LocalContext provides context, LocalSignRoom provides true) { NovaTheme { Column(Modifier.padding(80.dp)) {
                    say("row")
                    Button({}) { say("button") }; OutlinedButton({}) { say("outlined") }; SecondButton({}) { say("second") }; TextButton({}) { say("text") }
                } } }
            }
            assertEquals(look.name, mapOf("row" to true, "button" to false, "outlined" to false, "second" to false, "text" to false), room)
        }
    }

    @Test fun otherLook() {
        for (night in listOf(false, true)) for (g in listOf("Theme", "Map")) { noFocus(); SettingsFocus.request(g); shot("other-${g.lowercase()}-${if (night) "night" else "day"}", NovaLooks.Driftwood, night) }
    }

    /** No margin for the signs there; the choices keep theirs where they fit. */
    @Test fun small() {
        speak("de")
        for ((w, h) in listOf(1024 to 600, 800 to 480)) { paparazzi.unsafeUpdateConfig(screen(w, h, 160))
            shot("small-$w", NovaLooks.Stock, true, page(StockName.DISPLAY))
            shot("small-$w-list", NovaLooks.Stock, true, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL, list = true, at = 20)) }
    }
}

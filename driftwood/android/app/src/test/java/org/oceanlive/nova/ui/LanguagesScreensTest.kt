package org.oceanlive.nova.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Source

/** Pictures of the main pages in the languages with the longest words, in those with letters of their own, and in Arabic, which is read from the right (ui/Reading.kt). */
class LanguagesScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1920, xdpi = 128, ydpi = 128,
        orientation = ScreenOrientation.PORTRAIT, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    private val cached = Platform::class.java.getDeclaredField("cached").apply { isAccessible = true }
    private var was: Any? = null
    private val source = CarSource.current.value
    private val own = java.util.Locale.getDefault()
    private val context by lazy { KeptSettings(paparazzi.context) }

    @Before fun onTheCar() {
        was = cached.get(null); cached.set(null, Platform.ICC)
        org.oceanlive.nova.SecretPrefs.of(context)
        Motion.setForPreview(false); CarSource.setForPreview(Source.HEAD_UNIT)
        (Tour.flow(paparazzi.context) as MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
    }

    @After fun back() {
        cached.set(null, was); CarSource.setForPreview(source); java.util.Locale.setDefault(own); noFocus()
        Lang.loadJson("{}", translated = false); Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun noFocus() { SettingsFocus.flow.value?.let { SettingsFocus.done(it) }; SettingsFound.target?.let { SettingsFound.done(it) } }

    private fun shot(name: String, look: NovaLook, tab: Tab, open: StockSettingsState? = null) {
        Themes.setForPreview(look, hour = 20f, night = true); OpenTab.flow.value = null       // or it stays on the tab of the picture before
        paparazzi.snapshot("lang-$name") {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true, LocalStockSettings provides open, LocalContext provides context) {
                NovaTheme { NovaApp(start = tab, hardware = false) }
            }
        }
    }

    private fun pages(lang: String) {
        Lang.loadJson(java.io.File("src/main/assets/lang/$lang.json").readText(), code = lang)
        Lang.localeFor(lang, java.util.Locale.GERMANY)?.let { java.util.Locale.setDefault(it) }
        for (tab in listOf(Tab.HOME, Tab.CLIMATE, Tab.CAR, Tab.BATTERY)) { shot("$lang-stock-${tab.name.lowercase()}", NovaLooks.Stock, tab); shot("$lang-driftwood-${tab.name.lowercase()}", NovaLooks.Driftwood, tab) }
        for (n in listOf(StockName.GENERAL, StockName.DISPLAY)) shot("$lang-stock-settings-${n.name.lowercase()}", NovaLooks.Stock, Tab.SETTINGS, StockSettingsState(n, StockSettingsState.ALL, list = false))
        shot("$lang-stock-settings-list", NovaLooks.Stock, Tab.SETTINGS, StockSettingsState(StockName.GENERAL, StockSettingsState.ALL, list = true, at = 20))
        for (g in listOf("Theme", "Driving side")) { noFocus(); SettingsFocus.request(g); shot("$lang-driftwood-settings-${g.lowercase().replace(' ', '-')}", NovaLooks.Driftwood, Tab.SETTINGS) }
    }

    @Test fun finnish() = pages("fi")
    @Test fun czech() = pages("cs")
    @Test fun polish() = pages("pl")
    @Test fun russian() = pages("ru")
    @Test fun turkish() = pages("tr")
    @Test fun arabic() = pages("ar")
    @Test fun traditionalChinese() = pages("zh-TW")
}

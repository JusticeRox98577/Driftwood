package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.icc.ScreenLightRunner
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.StockClimate.VentAt
import org.oceanlive.nova.icc.VentsAtStartRunner

/** The vents of the looks without the car's own climate page, and "Automatic brightness" where it is switched. */
class VentsAndBrightnessScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1100, xdpi = 128, ydpi = 128, density = Density.create(128)), theme = "android:Theme.Material.NoActionBar")

    private val c by lazy { KeptSettings(paparazzi.context) }

    @After fun back() {
        StockClimate.setForPreview(null); ScreenLightRunner.setForPreview(ScreenLightRunner.Shown())
        Themes.setForPreview(NovaLooks.Ocean, night = false)
    }

    private fun shot(name: String, look: NovaLook, night: Boolean, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalInspectionMode provides true, androidx.compose.ui.platform.LocalContext provides c) {
                NovaTheme { Box(Modifier.fillMaxSize().background(NovaColors.Deep).padding(24.dp)) { content() } }
            }
        }
    }

    @Test fun vents() {
        StockClimate.setForPreview(StockClimate.Readings(vents = mapOf(StockClimate.Vent.LEFT to VentAt(20, -40, false), StockClimate.Vent.MID_LEFT to VentAt(null, null, true),
            StockClimate.Vent.MID_RIGHT to VentAt(0, 0, false))))
        shot("vents-night", NovaLooks.Driftwood, true) { VentsCard(Modifier.fillMaxWidth()) }
        VentsAtStartRunner.setOn(c, true)
        shot("vents-at-start-day", NovaLooks.Ocean, false) { VentsCard(Modifier.fillMaxWidth()) }
        shot("vents-at-start-oops", NovaLooks.Stock, true) { VentsAtStartSetting() }
    }

    @Test fun brightness() {
        val on = ScreenLightRunner.Shown(on = true, here = true, seen = true, lux = 900, level = 58)
        for ((name, s) in listOf("on" to on, "waiting" to ScreenLightRunner.Shown(here = true), "launcher" to ScreenLightRunner.Shown())) {
            ScreenLightRunner.setForPreview(s)
            shot("auto-brightness-$name", NovaLooks.Driftwood, true) { Column(verticalArrangement = Arrangement.spacedBy(20.dp)) { AutoBrightnessSetting() } }
        }
        ScreenLightRunner.setForPreview(on.copy(allowed = false))
        shot("brightness-access", NovaLooks.Driftwood, true) { AutoBrightnessSetting() }
        shot("brightness-access-oops", NovaLooks.Stock, true) { StockFirstView(listOf(StockFirst.BRIGHTNESS), {}) }
        ScreenLightRunner.setForPreview(on)
        shot("auto-brightness-oops", NovaLooks.Stock, true) { AutoBrightnessSetting() }
        for (auto in listOf(true, false)) shot("quick-settings-auto-$auto", NovaLooks.Driftwood, true) {
            QuickSheetPreview(QsSnapshot(now = PREVIEW_NOW, brightness = .58f, canBrightness = true, volume = .3f, autoLight = auto))
        }
    }
}

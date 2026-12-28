package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.cluster.ClusterLayout
import org.oceanlive.nova.cluster.ClusterSettings
import org.oceanlive.nova.cluster.RoadUse
import org.oceanlive.nova.cluster.Units

/** Settings, Driver display: the layouts to pick from, each a small picture of itself, and why it isn't for the road yet. */
class ClusterSettingsScreensTest {
    private fun car(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128, orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))

    @get:Rule val paparazzi = Paparazzi(deviceConfig = car(1060, 1100), theme = "android:Theme.Material.NoActionBar")

    @After fun back() = Themes.setForPreview(NovaLooks.Ocean, night = false)

    private fun shot(name: String, look: NovaLook, night: Boolean, content: @Composable () -> Unit) {
        if (look.nightPalette != null) Themes.setForPreview(look, hour = 20f, night = night) else Themes.setForPreview(look)
        paparazzi.snapshot(name) {
            CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalInspectionMode provides true) {
                NovaTheme { Box(Modifier.fillMaxSize()) { Backdrop(); Column(Modifier.padding(30.dp)) { content() } } }
            }
        }
    }

    @Test fun picking() {
        for ((look, night) in listOf(NovaLooks.Stock to true, NovaLooks.Stock to false, NovaLooks.Ocean to true)) shot("cluster-settings-${look.name}${if (night) "" else "-day"}", look, night) {
            LayoutPick(if (look.stock) ClusterLayout.THIRDS else ClusterLayout.GAUGES, ClusterSettings(Units.MI)) {}
            RoadNote()
        }
    }

    /** The settings name every missing thing by its own name. */
    @Test fun theMissingOnesAreNamed() {
        val labels = RoadUse.missing().let { it.numbers + it.lamps }
        assertTrue(labels.size == labels.toSet().size && labels.none { it.isBlank() })
    }
}

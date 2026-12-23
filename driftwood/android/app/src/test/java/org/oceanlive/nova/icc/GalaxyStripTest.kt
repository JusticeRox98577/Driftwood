package org.oceanlive.nova.icc

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.Themes

/** The climate strip on the ICC's climate display (1280 x 66 px shown) in every look's colours, Driftwood's teal first. */
class GalaxyStripTest {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(screenWidth = ClimatePages.Sizes.WIDTH, screenHeight = ClimatePages.Sizes.STRIP_H, xdpi = 160, ydpi = 160,
            orientation = com.android.resources.ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.MEDIUM),
        theme = "android:Theme.Material.NoActionBar",
    )

    @Test fun strip() {
        try {
            Themes.setForPreview(NovaLooks.Driftwood, night = false)
            paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-own")
            Themes.setForPreview(NovaLooks.Driftwood, night = true)
            paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-own-night")
            for (l in NovaLooks.all.drop(1)) {
                Themes.setForPreview(l, hour = 20f)
                paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-${l.name.replace(' ', '-')}")
            }
            Themes.setGalaxyForPreview(true)
            paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-galaxy")
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }
}

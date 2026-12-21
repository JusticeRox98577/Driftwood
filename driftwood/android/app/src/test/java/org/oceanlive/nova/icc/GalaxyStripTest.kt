package org.oceanlive.nova.icc

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.Themes

/** The climate strip on the ICC's climate display (1280 x 66 px shown): its own look, and with Galaxy's glowing rim. */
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
            Themes.setGalaxyForPreview(true)
            paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-galaxy")
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }
}

package org.oceanlive.nova.icc

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.ui.BarText
import org.oceanlive.nova.ui.MyFont
import org.oceanlive.nova.ui.MyLook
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
            // the designs a theme of the driver's own can have, each on all three pages
            ClimateOverlay.setForPreview(ClimatePages.Readings(driverT = 21.0, passengerT = 21.5, fan = 3, volume = 12, volumeMax = 30, seats = mapOf(true to 2, false to 0), airflow = 1,
                toggles = mapOf(ClimateControl.Control.FRONT_DEFROST to true, ClimateControl.Control.AC to true, ClimateControl.Control.AUTO to true, ClimateControl.Control.WHEEL_HEAT to true)))
            val page = ClimateOverlay.previewStrip(paparazzi.context).javaClass.getDeclaredField("page").apply { isAccessible = true }
            for (d in StripDesign.entries) {
                Themes.setForPreview(MyLook("a", "A", "Ocean").withStrip(d).copy(stripSize = BarText.LARGEST, stripText = 0xF2C14E, stripFont = MyFont.HEAVY).look(), hour = 20f)
                paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context), "strip-design-${d.name.lowercase()}-large")
                Themes.setForPreview(MyLook("a", "A", "Ocean").withStrip(d).look(), hour = 20f)
                for (p in 0 until ClimatePages.PAGES) paparazzi.snapshot(ClimateOverlay.previewStrip(paparazzi.context).also { page.setInt(it, p) }, "strip-design-${d.name.lowercase()}-$p")
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false); ClimateOverlay.setForPreview() }
    }
}

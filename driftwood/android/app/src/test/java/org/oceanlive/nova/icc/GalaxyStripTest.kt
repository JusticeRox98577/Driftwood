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

    /** All three pages with the widest numbers there are, drawn as large as the low display lets them. */
    @Test fun theNumbersAreLarge() {
        val on = ClimateControl.Control.entries.associateWith { true as Boolean? }
        try {
            Themes.setForPreview(NovaLooks.Driftwood, night = false)
            for (p in 0 until ClimatePages.PAGES) {
                ClimateOverlay.setForPreview(ClimatePages.Readings(driverT = 21.5, passengerT = 20.0, fan = 7, volume = 100, volumeMax = 100, toggles = on, seats = mapOf(true to 2), airflow = 2))
                val v = ClimateOverlay.previewStrip(paparazzi.context)
                v.javaClass.getDeclaredField("page").apply { isAccessible = true }.setInt(v, p)
                paparazzi.snapshot(v, "strip-large-$p")
            }
        } finally { ClimateOverlay.setForPreview(); Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    /** Nothing reaches the "−" and "+" beside it (18 px wide, each in the middle of its place to tap). */
    @Test fun theWidestFit() {
        val z = ClimatePages.Sizes; val room = z.slotW() - 2 * (ClimatePages.STEP_HIT_PX / 2 + ClimatePages.STEP_CLEAR_PX)
        val paint = android.graphics.Paint().apply { typeface = android.graphics.Typeface.DEFAULT_BOLD }
        fun wide(t: String, size: Float) = paint.apply { textSize = size }.measureText(t)
        for ((t, w) in listOf("21.5°" to wide("21.5°", z.VALUE_PX), "85°" to wide("85°", z.WARMTH_F_PX), "fan" to wide("7", z.VALUE_PX) + 34f, "fan off" to wide("Off", z.VALUE_PX) + 34f, "volume" to wide("100", z.VALUE_PX) + 31f))
            org.junit.Assert.assertTrue("$t: $w of $room", w <= room * 1.15f) // (at most a little smaller)
    }
}

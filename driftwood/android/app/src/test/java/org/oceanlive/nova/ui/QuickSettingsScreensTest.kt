package org.oceanlive.nova.ui

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.ScreenOrientation
import androidx.compose.runtime.CompositionLocalProvider
import com.android.resources.Density
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Why
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp

/**
 * The quick settings sheet (swipe down from the top), open over Home, by day and at night, and at the other screen sizes
 * Driftwood runs on (portrait phones, AI boxes, a 1600x900 head unit) with four notifications, so a sheet taller than
 * the screen shows its scrolling middle, pinned handle and the columns each width gets. Record: ./gradlew :app:recordPaparazziDebug
 */
class QuickSettingsScreensTest {
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig(screenWidth = 1920, screenHeight = 1080, xdpi = 240, ydpi = 240,
            orientation = ScreenOrientation.LANDSCAPE, density = com.android.resources.Density.HIGH),
        theme = "android:Theme.Material.NoActionBar",
    )

    @Before fun still() {
        Motion.setForPreview(false)
        (Tour.flow(paparazzi.context) as kotlinx.coroutines.flow.MutableStateFlow<Boolean?>).value = false
        OpenTab.flow.value = null
    }

    private val sheet = QsSnapshot(
        now = PREVIEW_NOW, outsideC = 17.4, fahrenheit = false, socPct = 78.0, v12mV = 12650,
        inputs = QsInputs(wifiOn = true, wifiNetwork = "Pixel hotspot", bluetoothOn = true, bluetoothDevice = "Anna's iPhone", dndOn = false,
            look = QsLook.AUTO, carData = "Both", driverDisplay = true),
        brightness = .62f, canBrightness = true, volume = .4f,
        notes = listOf(
            QsNote("a", "Messages", "Sam", "Running 10 minutes late, see you at the beach", PREVIEW_NOW.time - 4 * 60_000),
            QsNote("b", "Calendar", "Surf lesson", "Crystal Cove, 10:30", PREVIEW_NOW.time - 50 * 60_000),
        ),
    )

    private val fourNotes = sheet.copy(notes = sheet.notes + listOf(
        QsNote("c", "Phone", "Missed call: Mum", "", PREVIEW_NOW.time - 2 * 3_600_000L),
        QsNote("d", "Driftwood", "Update ready", "Driftwood 2.0.1 installs in Park", PREVIEW_NOW.time - 26 * 3_600_000L),
    ))

    private fun size(w: Int, h: Int, d: Density) = DeviceConfig(
        screenWidth = w, screenHeight = h, xdpi = d.dpiValue, ydpi = d.dpiValue,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = d,
    )

    private fun shot(name: String, s: QsSnapshot, night: Boolean = false, detail: (@androidx.compose.runtime.Composable () -> Unit)? = null,
                     hint: String? = null, look: NovaLook = NovaLooks.Driftwood) {
        Hub.setState(NovaState(linkUp = true, supervisorVersion = 1, status = Status(PowerState.RUN, true, Why.NONE, 12650, 0x6F)))
        Hub.setSignals(mapOf("soc" to 78.0, "range_km" to 344.0, "outside_c" to 17.4))
        Themes.setForPreview(look, hour = 20f, night = night)
        try {
            paparazzi.snapshot(name) {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW,
                    androidx.compose.ui.platform.LocalInspectionMode provides true) {
                    NovaTheme { QuickSheetPreview(s, detail = detail, hint = hint) { NovaApp(start = Tab.HOME, hardware = false) } }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }

    /** A phone upright (720 dp wide): three columns, the sliders stacked, the notes scrolling. */
    @Test fun portrait() { paparazzi.unsafeUpdateConfig(size(1080, 1920, Density.HIGH)); shot("quick-settings-portrait", fourNotes) }

    /** The small AI-box screens: the middle scrolls under the pinned clock, the handle stays in sight. */
    @Test fun aiBox1024x600() { paparazzi.unsafeUpdateConfig(size(1024, 600, Density.MEDIUM)); shot("quick-settings-1024x600", fourNotes) }
    @Test fun aiBox800x480() { paparazzi.unsafeUpdateConfig(size(800, 480, Density.MEDIUM)); shot("quick-settings-800x480-night", fourNotes, night = true) }

    /** The Stock look on the Ocean's upright screen: its larger words still fit their tiles. */
    @Test fun stock() {
        paparazzi.unsafeUpdateConfig(size(1080, 1804, Density.create(128)))
        for (night in listOf(true, false)) shot("stock-quick-settings${if (night) "" else "-day"}", fourNotes, night, look = NovaLooks.Stock)
        paparazzi.unsafeUpdateConfig(size(800, 480, Density.MEDIUM)); shot("stock-quick-settings-800x480", fourNotes, night = true, look = NovaLooks.Stock)
    }

    /** A wide head unit: four columns and the sliders side by side. */
    @Test fun wide1600x900() { paparazzi.unsafeUpdateConfig(size(1600, 900, Density.MEDIUM)); shot("quick-settings-1600x900", fourNotes) }

    /** Four notes on the ICC's own size, and Wi-Fi waiting for its second tap. */
    @Test fun iccFourNotesArmed() {
        shot("quick-settings-four-notes", fourNotes.copy(armed = QsTileId.WIFI), hint = QsConfirm.hint(QsTileId.WIFI))
    }

    /** "Restart screen" on the Ocean's upright screen, and waiting for its second tap. */
    @Test fun restartScreen() {
        paparazzi.unsafeUpdateConfig(size(1080, 1920, Density.HIGH))
        val s = sheet.copy(inputs = sheet.inputs.copy(sendToCar = true, restartScreen = org.oceanlive.nova.icc.ScreenPower.Action.RESTART.idle))
        for (night in listOf(false, true)) {
            val end = if (night) "-night" else ""
            shot("quick-settings-restart$end", s, night)
            shot("quick-settings-restart-armed$end", s.copy(armed = QsTileId.RESTART_SCREEN), night, hint = QsConfirm.hint(QsTileId.RESTART_SCREEN))
        }
    }

    /** The Wi-Fi tile while the screen is the car's hotspot, its question, and with both off. */
    @Test fun hotspotOnTheTile() {
        val hot = sheet.copy(inputs = sheet.inputs.copy(wifiOn = false, wifiNetwork = null, hotspot = true))
        for (look in listOf(NovaLooks.Driftwood, NovaLooks.Stock)) {
            shot("quick-settings-hotspot-${look.name.lowercase()}", hot, look = look)
            shot("quick-settings-hotspot-armed-${look.name.lowercase()}", hot.copy(armed = QsTileId.WIFI), hint = QsConfirm.hint(QsTileId.WIFI, on = false), look = look)
            shot("quick-settings-both-off-${look.name.lowercase()}", hot.copy(inputs = hot.inputs.copy(hotspot = false)), look = look)
            shot("quick-settings-wifi-on-${look.name.lowercase()}", sheet, look = look)
        }
    }

    /** A long press on Bluetooth: the car's phones in place of the tiles. */
    @Test fun bluetoothDetail() {
        shot("quick-settings-bluetooth", sheet.copy(driving = true), night = true, detail = {
            androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                ChoiceChip("‹  Back to quick settings", on = false) {}
                BluetoothPanel(androidx.compose.ui.Modifier.fillMaxWidth())
            }
        })
    }

    @Test fun sheet() {
        Hub.setState(NovaState(linkUp = true, supervisorVersion = 1, status = Status(PowerState.RUN, true, Why.NONE, 12650, 0x6F)))
        Hub.setSignals(mapOf("soc" to 78.0, "range_km" to 344.0, "outside_c" to 17.4))
        try {
            for (night in listOf(false, true)) {
                Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = night)
                paparazzi.snapshot("quick-settings${if (night) "-night" else ""}") {
                    CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW,
                        androidx.compose.ui.platform.LocalInspectionMode provides true) {
                        NovaTheme { QuickSheetPreview(sheet) { NovaApp(start = Tab.HOME, hardware = false) } }
                    }
                }
            }
            // the brightness hint (no permission) and no notifications, at night
            Themes.setForPreview(NovaLooks.Driftwood, hour = 20f, night = true)
            paparazzi.snapshot("quick-settings-no-permission-night") {
                CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW,
                    androidx.compose.ui.platform.LocalInspectionMode provides true) {
                    NovaTheme { QuickSheetPreview(sheet.copy(canBrightness = false, notes = emptyList(), inputs = sheet.inputs.copy(dndOn = null, driverDisplay = null))) {
                        NovaApp(start = Tab.HOME, hardware = false) } }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean, night = false) }
    }
}

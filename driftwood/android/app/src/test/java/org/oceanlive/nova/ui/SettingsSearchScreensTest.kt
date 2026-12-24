package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.Platform
import org.oceanlive.nova.link.Vehicle

/**
 * The settings search on the Ocean's screen (portrait and turned) and on the small screens of AI boxes: the icon on both
 * pages, the results, and out of Park. Record: ./gradlew :app:recordPaparazziDebug
 */
class SettingsSearchScreensTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = size(1080, 1920, Density.MEDIUM), theme = "android:Theme.Material.NoActionBar")

    private fun size(w: Int, h: Int, d: Density) = DeviceConfig(
        screenWidth = w, screenHeight = h, xdpi = d.dpiValue, ydpi = d.dpiValue,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = d,
    )

    private val here by lazy { SettingsHere(false, true, DockTabs.platformTabs(false, Platform.ICC), display = false, dev = true) }

    @Test fun search() {
        val was = Hub.state.value
        try {
            for ((w, h) in listOf(1080 to 1920, 1920 to 1080, 1024 to 600, 800 to 480)) for (night in listOf(false, true)) {
                paparazzi.unsafeUpdateConfig(size(w, h, Density.MEDIUM))
                Themes.setForPreview(NovaLooks.Driftwood, hour = 12f, night = night)
                for (page in listOf("settings", "developer", "results", "driving")) {
                    Hub.setState(NovaState(vehicle = Vehicle(if (page == "driving") Gear.D else Gear.P, 0, true)))
                    paparazzi.snapshot("search-$page-${w}x$h${if (night) "-night" else ""}") {
                        CompositionLocalProvider(LocalMotion provides false, LocalNow provides PREVIEW_NOW, LocalHardware provides false, LocalPlatform provides Platform.ICC) {
                            NovaTheme { Box(Modifier.fillMaxSize()) {
                                Backdrop()
                                Box(Modifier.padding(24.dp)) { Page(page) }
                            } }
                        }
                    }
                }
            }
        } finally { Themes.setForPreview(NovaLooks.Ocean); Hub.setState(was) }
    }

    @androidx.compose.runtime.Composable
    private fun Page(page: String) {
        val search = rememberSettingsSearch()
        when (page) {
            "settings" -> SettingsScreen()
            "developer" -> SettingsPage("Developer tools", search, { here }, toDev = {}, onBack = {}) { AdbSettings() }
            else -> {
                if (!search.open) { search.show(); search.query = "wifi" }
                Column(Modifier.fillMaxSize().glass().padding(horizontal = 28.dp)) {
                    SearchPane(search, here, SettingsSearch.find(search.query, here))
                }
            }
        }
    }
}

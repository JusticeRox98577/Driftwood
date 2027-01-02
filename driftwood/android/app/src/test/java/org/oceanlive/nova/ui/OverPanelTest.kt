package org.oceanlive.nova.ui

import android.graphics.Rect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** The update card lay over CoastPlay's panel and its Install button couldn't be pressed (seen on a car, 2026-12-30). */
class OverPanelTest {
    @get:Rule val screen = Paparazzi(deviceConfig = DeviceConfig(screenWidth = 1080, screenHeight = 1920,
        xdpi = 160, ydpi = 160, density = Density.create(160)), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true)

    @Test fun aCardSaysWhereItIsWhileItIsThere() {
        val over = OverPanel(); val shown = mutableStateOf(true)
        Fingers(screen).frames("over-panel", {}, { assertEquals(listOf(Rect(780, 74, 1080, 194)), over.areas); shown.value = false },
            {}, { assertEquals("CoastPlay has the touches again", emptyList<Rect>(), over.areas) }) {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                Box(Modifier.fillMaxSize()) {
                    if (shown.value) Box(Modifier.align(Alignment.TopEnd).padding(top = 74.dp).overPanel(over).size(300.dp, 120.dp))
                    // a frame with nothing in it takes no touches
                    Column(Modifier.align(Alignment.TopCenter).padding(top = 72.dp).overPanel(over)) {}
                }
            }
        }
    }

    /** The Wi-Fi and Bluetooth cards under the status bar are part of the page: the opening for CoastPlay was cut through them too. */
    @Test fun aCardOfThePageIsLeftOutOfTheOpening() {
        val over = OverPanel(); val shown = mutableStateOf(true); val slot = Rect(0, 64, 1080, 864)
        Fingers(screen).frames("over-panel-page", {}, { assertEquals(listOf(Rect(380, 70, 1080, 470)), over.onPage); assertEquals(over.onPage, over.areas) }, {}) {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                // red: CoastPlay under it; blue: the page; green: its card
                Box(Modifier.fillMaxSize().background(Color.Red)) {
                    Box(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent { drawContent(); cutOut(slot, Offset.Zero, over.onPage) }.background(Color.Blue)) {
                        if (shown.value) Box(Modifier.align(Alignment.TopEnd).padding(top = 70.dp).overPanel(over, page = true).size(700.dp, 400.dp).background(Color.Green))
                    }
                }
            }
        }
    }

    /** The place given to Android is the card's own, after its margins, and the window's touch area takes it in. */
    @Test fun theUpdateCardIsOne() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui")
        assertTrue("Modifier.width(width).overPanel()" in java.io.File(src, "InstallProgress.kt").readText())
        assertTrue("overPanel(page = true)" in java.io.File(src, "StockDropdown.kt").readText())
        assertTrue("fillMaxSize().overPanel().stockTap(label = \"Close\")" in java.io.File(src, "StockFrame.kt").readText())
        val host = java.io.File(src, "PanelWindow.kt").readText()
        assertTrue(host.indexOf("Region.Op.DIFFERENCE") in 0 until host.indexOf("for (card in panel.over.areas)"))
    }

    /** The window of Home's screen is made anew each time the floating Driftwood goes: a CoastPlay that was hidden stays hidden. */
    @Test fun hiddenStaysHiddenInANewWindow() {
        if (android.os.Looper.myLooper() == null) android.os.Looper.prepare()
        val activity = android.app.Activity()
        val first = PanelWindow(activity, homeId = 1); var open: Boolean? = null
        try {
            first.dismissed = false; assertFalse(PanelWindow(activity, homeId = 1).dismissed)
            first.dismiss { open = it }; assertEquals(false, open)
            val next = PanelWindow(activity, homeId = 1); assertTrue(next.dismissed)
            next.dismissed = false; assertFalse("asked for again", PanelWindow(activity, homeId = 1).dismissed)
        } finally { first.dismissed = false }
    }
}

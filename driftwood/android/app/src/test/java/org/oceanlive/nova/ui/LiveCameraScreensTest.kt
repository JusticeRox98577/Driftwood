package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.icc.CameraPlace
import org.oceanlive.nova.icc.DriveGuard
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.State
import org.oceanlive.nova.icc.LiveCamera.View
import org.oceanlive.nova.icc.LiveSession
import org.oceanlive.nova.icc.SideCamera
import org.oceanlive.nova.icc.TurnCamera
import org.oceanlive.nova.icc.Watched

/** The Cameras page on the Ocean's own screen, 1080 x 1920 at 128 dpi. The car's picture itself isn't Driftwood's: its place stays black here. */
class LiveCameraScreensTest {
    private fun screen(w: Int, h: Int) = DeviceConfig(screenWidth = w, screenHeight = h, xdpi = 128, ydpi = 128,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT, density = Density.create(128))
    private val looked = Looked()
    @get:Rule val paparazzi = Paparazzi(deviceConfig = screen(1080, 1920), theme = "android:Theme.Material.NoActionBar", useDeviceResolution = true, snapshotHandler = looked.handler)

    @After fun back() { Themes.setForPreview(NovaLooks.Ocean, night = false) }

    private fun shot(name: String, look: NovaLook = NovaLooks.Ocean, night: Boolean = true, content: @Composable () -> Unit) {
        Themes.setForPreview(look, hour = 20f, night = night)
        paparazzi.snapshot(name) { NovaTheme { content() } }
    }
    private fun page(name: String, st: State, look: NovaLook = NovaLooks.Ocean, rhd: Boolean = false, corner: IntOffset = IntOffset.Zero, lift: Int = DockLift.DEFAULT, driving: Boolean = false) =
        shot("cameras-$name", look) { LiveCameraScreen(st, rhd, lift, corner, {}, {}, driving) }

    private val black = 0xFF000000.toInt()
    /** The black place in the last picture begins and ends exactly at [s], and nothing is drawn in it when [empty]. */
    private fun place(name: String, s: CameraPlace.Spot, empty: Boolean) {
        val p = looked.last!!
        for (x in listOf(s.left, s.right - 1)) for (y in listOf(s.top, s.bottom - 1)) assertEquals("$name: inside at $x,$y", black, p[x, y])
        for (y in listOf(s.top, (s.top + s.bottom) / 2, s.bottom - 1)) { if (s.left > 0) assertTrue("$name: left of it", p[s.left - 1, y] != black); if (s.right < p.w) assertTrue("$name: right of it", p[s.right, y] != black) }
        for (x in listOf(s.left, (s.left + s.right) / 2, s.right - 1)) { assertTrue("$name: above it", p[x, s.top - 1] != black); assertTrue("$name: below it", p[x, s.bottom] != black) }
        if (empty) for (y in s.top until s.bottom step 3) for (x in s.left until s.right step 3) assertEquals("$name: something is under the picture at $x,$y", black, p[x, y])
    }

    private val states = listOf(
        "opening" to State(View.LEFT, Phase.OPENING), "asked" to State(View.LEFT, Phase.ASKED), "shown" to State(View.LEFT, Phase.SHOWN),
        "missing" to State(View.RIGHT, Phase.MISSING), "too-fast" to State(View.LEFT, Phase.OFF, LiveSession.TOO_FAST), "no-bridge" to State(View.LEFT, Phase.OFF, LiveSession.NO_BRIDGE),
        "other-side" to State(View.RIGHT, Phase.SHOWN, "Careful: the car says this is the left side", doubt = true), "call" to State(View.RIGHT, Phase.SHOWN, LiveSession.IN_CALL),
        "signal" to State(View.LEFT, Phase.SHOWN, signal = true), "changing" to State(View.RIGHT, Phase.ASKED),
        "bridge-gone" to State(phase = Phase.CLOSING, note = SideCamera.Left.OWED.words), "still-up" to State(phase = Phase.CLOSING, note = SideCamera.Left.STILL.words, leftOver = true),
    )
    /** The car may be drawing: nothing to read or tap in its place. */
    private val drawn = setOf(Phase.SHOWN, Phase.CLOSING)

    /** Every build but the owner's says that nobody has seen it in a car yet. */
    @Test fun thePageSaysThatItIsNew() {
        assertTrue(parkingAid(guess = true).endsWith("Not confirmed in a car yet. Try it in Park first.")); assertTrue("confirmed" !in parkingAid(guess = false))
        for (g in listOf(true, false)) assertTrue(parkingAid(g).startsWith("A parking aid, not a blind-spot camera."))
    }

    @Test fun projectionCameraKeepsSideKeysOutsideVideo() {
        for (rhd in listOf(false, true)) {
            val name = if (rhd) "panel-right" else "panel-left"
            shot(name, NovaLooks.Stock) {
                LiveCameraScreen(State(View.LEFT, Phase.SHOWN), rhd, corner = IntOffset.Zero,
                    onView = {}, onClose = {}, driving = true)
            }
            val spot = CameraPlace.onScreen(rhd)
            val p = looked.last!!
            val railX = if (rhd) 1010 else 70
            assertTrue(p[railX, spot.top + 80] != p[railX, spot.bottom - 80])
            for (x in spot.left until spot.right step 4) for (y in spot.top until spot.bottom step 4)
                assertEquals(black, p[x,y])
        }
    }

    @Test fun everyStateInBothLooks() {
        for (look in listOf(NovaLooks.Ocean, NovaLooks.Stock)) for ((name, st) in states) {
            val n = "$name-${look.name.lowercase()}"
            page(n, st, look); place(n, CameraPlace.onScreen(rhd = false), empty = st.phase in drawn)
        }
    }

    /** The same place on the screen in a right-hand-drive car, and where the window doesn't begin at the screen's corner. */
    @Test fun thePlaceStaysTheScreensOwn() {
        val shown = State(View.RIGHT, Phase.SHOWN)
        page("rhd", shown, rhd = true); place("rhd", CameraPlace.onScreen(rhd = true), empty = true)
        for (rhd in listOf(false, true)) {
            paparazzi.unsafeUpdateConfig(screen(1080, 1880))
            page("window${if (rhd) "-rhd" else ""}", shown, NovaLooks.Stock, rhd, IntOffset(0, 40)); place("window", CameraPlace.from(0, 40, rhd), empty = true)
        }
        paparazzi.unsafeUpdateConfig(screen(1080, 1920))
        // with the dock at its highest everything under the picture still has room
        for (dp in listOf(0, 240)) { page("lift-$dp", State(View.RIGHT, Phase.SHOWN, LiveSession.IN_CALL, signal = true), lift = dp); place("lift $dp", CameraPlace.onScreen(rhd = false), empty = true) }
    }

    /** With "Side cameras while driving": the mirrors come first in its words, and why a view closed has room. */
    @Test fun whileDriving() {
        val shut = DriveGuard(SideCamera.Side.LEFT, SideCamera.By.SIGNAL, Watched.entries.associateWith { 0 }, 0, 50.0).look(400, 50.0, Watched.entries.associateWith { if (it == Watched.BLIND_SPOT) 4 else 0 }, 2)!!
        for (look in listOf(NovaLooks.Ocean, NovaLooks.Stock)) for ((name, st) in listOf("shown" to State(View.LEFT, Phase.SHOWN, LiveSession.IN_CALL, signal = true), "shut" to State(View.LEFT, Phase.OFF, shut.page, passing = true),
            "closed" to State(View.LEFT, Phase.OFF, DriveGuard.byTheCar(64.0).page, passing = true))) {
            val n = "driving-$name-${look.name.lowercase()}"
            page(n, st, look, lift = 240, driving = true); place(n, CameraPlace.onScreen(rhd = false), empty = st.phase in drawn)
        }
        assertTrue("Mirrors" in MIRRORS_FIRST)
    }

    /** As in the car: the page finds out itself, in its first frame, where it begins on the screen, and takes the side and the lift from the settings. */
    @Test fun thePageFindsItsOwnPlace() {
        val side = DriveSide.flow(paparazzi.context).let { @Suppress("UNCHECKED_CAST") (DriveSide::class.java.getDeclaredField("state").apply { isAccessible = true }.get(DriveSide) as MutableStateFlow<Boolean?>) }
        val lift = DockLift.flow(paparazzi.context) as MutableStateFlow<Int>; val was = side.value to lift.value
        try {
            for (rhd in listOf(false, true)) for ((x, y) in listOf(0 to 0, 0 to 40, 8 to 24)) {
                side.value = rhd; lift.value = if (y == 0) 0 else 200; val n = "own-place-${if (rhd) "rhd" else "lhd"}-$x-$y"
                shot("cameras-$n") { Layout({ LiveCameraHere(State(View.LEFT, Phase.SHOWN)) }, Modifier.fillMaxSize()) { m, c -> val p = m[0].measure(Constraints.fixed(c.maxWidth - x, c.maxHeight - y)); layout(c.maxWidth, c.maxHeight) { p.place(x, y) } } }
                place(n, CameraPlace.onScreen(rhd), empty = true)
            }
        } finally { side.value = was.first; lift.value = was.second }
    }

    @Test fun aTurnedScreen() { paparazzi.unsafeUpdateConfig(screen(1920, 1080)); for (look in listOf(NovaLooks.Ocean, NovaLooks.Stock)) page("turned-${look.name.lowercase()}", State(View.LEFT, Phase.OFF, LiveSession.TURNED), look) }

    /** While the picture is up nothing stands in its place; before and without it, one line does. */
    @Test fun theWords() {
        for ((name, st) in states) if (st.phase in drawn) assertNull(name, cameraWords(st)) else assertTrue(name, cameraWords(st)!!.isNotBlank())
        assertEquals("The car isn't sending this camera", cameraWords(State(View.RIGHT, Phase.MISSING))); assertEquals("Tap a camera", cameraWords(State()))
        assertEquals("Opening the left camera…", cameraWords(State(View.LEFT, Phase.OPENING)))
        // a side's name stands over the picture only once the car says that this side is what it draws
        assertEquals(listOf("Opening left…", "Opening left…", "Left camera", "Right camera", "Cameras", "Cameras", "Cameras", "Right camera", "Left camera", "Opening right…", "Cameras", "Cameras"), states.map { cameraTitle(it.second) })
        for (t in listOf(TurnCameraText.ENDS, TurnCameraText.LINE)) assertTrue(t, "km/h" in t && "mph" in t)
        for (t in listOf(TurnCameraText.what(true), TurnCameraText.line(true), TurnCameraText.ends(true))) for (gone in listOf("14 km/h", "16 km/h")) assertFalse(t, gone in t)
        assertEquals(listOf(TurnCameraText.WHAT, TurnCameraText.LINE, TurnCameraText.ENDS), listOf(TurnCameraText.what(false), TurnCameraText.line(false), TurnCameraText.ends(false)))
        assertTrue(TurnCameraText.what(true), TurnCameraText.what(true).startsWith("Signal left or right and that side's camera opens over Driftwood. It closes 2 seconds after the signal, and while"))
        for (t in listOf(TurnCameraText.DRIVING_LINE, TurnCameraText.DRIVING_WHAT, TurnCameraText.DRIVING_RISK, TurnCameraText.DRIVING_UNTRIED, TurnCameraText.DRIVING_MIRRORS, TurnCameraText.DRIVING_GUARD, DrivingCameras.IN_PARK, DrivingCameras.NOT_SAID)) assertTrue(t, listOf("VHAL", "ICC", "bridge", "ADAS").none { it in t })
        // the one known risk stands first under the switch, and in Help
        assertTrue("emergency braking. Nobody knows yet" in TurnCameraText.DRIVING_RISK)
        java.io.File("src/main/java/org/oceanlive/nova/ui/TurnCameraSettings.kt").readText().substringAfter("SettingSwitch(DrivingCameras.TITLE").let { code -> assertEquals(code.indexOf("SettingStatus("), code.indexOf("SettingStatus(TurnCameraText.DRIVING_RISK")) }
        for (f in listOf("src/main/assets/help/nova_help.json", "../../tools/help/nova-help-extra.json")) assertTrue(f, "goes on in Park only. ${TurnCameraText.DRIVING_RISK}" in java.io.File(f).readText())
        assertEquals(listOf("The car's own side views, while you drive too", "The car's own side views, at parking speed"), listOf(camerasLine(true), camerasLine(false)))
        for (t in listOf(TurnCameraText.LINE, TurnCameraText.WHAT, TurnCameraText.NOT, TurnCameraText.AID)) assertTrue(t, listOf("VHAL", "ICC", "bridge", "ADAS").none { it in t })
        assertEquals("said once", 1, Regex("phone call").findAll(TurnCameraText.WHAT + TurnCameraText.NOT + TurnCameraText.AID).count())
    }

    /** Car's card, and the switch in Settings, on and off. */
    @Test fun theCardAndTheSwitch() {
        val on = TurnCamera.on(paparazzi.context) as MutableStateFlow<Boolean>; val last = TurnCamera::class.java.getDeclaredField("lastFlow").apply { isAccessible = true }.get(TurnCamera).let { @Suppress("UNCHECKED_CAST") (it as MutableStateFlow<String?>) }
        try {
            for (night in listOf(true, false)) shot("cameras-card${if (night) "" else "-day"}", if (night) NovaLooks.Ocean else NovaLooks.Driftwood, night) { Box(Modifier.fillMaxSize().background(NovaColors.Deep).padding(40.dp)) { Box(Modifier.width(520.dp)) { CamerasBox() } } }
            shot("cameras-keys-stock", NovaLooks.Stock) { Box(Modifier.fillMaxSize().background(Stock.colours.card).padding(40.dp)) { StockOption("Cameras", camerasLine(false)) { StockCameraKeys() } } }
            for (look in listOf(NovaLooks.Ocean, NovaLooks.Stock)) for (o in listOf(false, true)) {
                on.value = o; last.value = if (o) "left: closed, the signal ended" else null
                shot("turn-camera-${look.name.lowercase()}${if (o) "-on" else ""}", look) {
                    Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.card else NovaColors.Deep).padding(40.dp)) {
                        if (Stock.on) TurnCameraSwitch() else TurnCameraSettings()
                    }
                }
            }
            // the owner's second switch: on, and gone off by itself
            for (look in listOf(NovaLooks.Ocean, NovaLooks.Stock)) for (off in listOf(false, true)) {
                on.value = true; DrivingCameras.resetForTest(on = !off)
                if (off) (DrivingCameras.shut as MutableStateFlow<String?>).value = "Side cameras while driving turned itself off at 52 km/h (32 mph): the blind-spot warning changed what it reports while the left camera was open. Turn it on again in Park."
                shot("driving-cameras-${look.name.lowercase()}${if (off) "-shut" else "-on"}", look) {
                    Column(Modifier.fillMaxSize().background(if (Stock.on) Stock.colours.card else NovaColors.Deep).padding(40.dp)) {
                        if (Stock.on) TurnCameraSwitch() else TurnCameraSettings()
                    }
                }
            }
        } finally { on.value = false; last.value = null; DrivingCameras.resetForTest() }
    }

    @Test fun thePageHasOneLayout() = assertFalse("compact" in java.io.File("src/main/java/org/oceanlive/nova/ui/LiveCameraPage.kt").readText())
}

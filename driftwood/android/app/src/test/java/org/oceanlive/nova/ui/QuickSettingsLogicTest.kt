package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.QuickStrip

/** Quick settings: the swipe from the top, the tiles and what they say, the notifications list, the ICC's strip. */
class QuickSettingsLogicTest {
    // ---- the gesture ----

    @Test fun aPullDownFromTheTopOpens() {
        val g = QsGesture()
        assertTrue(g.down(4f, 0))
        assertEquals(QsGesture.Phase.WAITING, g.move(1f, 6f, 16))
        assertEquals(QsGesture.Phase.DRAGGING, g.move(2f, 20f, 32))
        g.move(3f, 140f, 200)
        assertEquals(128f, g.pullDp, .01f)
        assertEquals(QsGesture.Release.OPEN, g.up(400))
        assertEquals(QsGesture.Phase.IDLE, g.phase)
    }

    @Test fun aTouchBelowTheBandIsNeverTaken() {
        val g = QsGesture()
        assertFalse(g.down(QsGesture.ZONE_DP + 1f, 0))
        assertEquals(QsGesture.Phase.PASS, g.move(0f, 200f, 100))
        assertEquals(QsGesture.Release.PASS, g.up(200))
    }

    @Test fun aTapAtTheTopGoesThrough() {
        val g = QsGesture()
        assertTrue(g.down(10f, 0))
        assertEquals(QsGesture.Phase.WAITING, g.move(2f, 3f, 60))
        assertEquals(QsGesture.Release.PASS, g.up(90))
    }

    @Test fun sidewaysOrUpwardSwipesAndLongPressesGoThrough() {
        QsGesture().apply { down(5f, 0); assertEquals(QsGesture.Phase.PASS, move(30f, 8f, 50)); assertEquals(QsGesture.Release.PASS, up(80)) }
        QsGesture().apply { down(15f, 0); assertEquals(QsGesture.Phase.PASS, move(0f, -14f, 50)) }
        // more sideways than down: not a pull, even past the slop
        QsGesture().apply { down(5f, 0); assertEquals(QsGesture.Phase.PASS, move(40f, 30f, 50)) }
        // held still: the app's long press
        QsGesture().apply { down(5f, 0); assertEquals(QsGesture.Phase.PASS, move(1f, 2f, QsGesture.HOLD_MS)) }
    }

    @Test fun aShortSlowPullFallsBackAndAFlickOpens() {
        QsGesture().apply {
            down(2f, 0); move(0f, 20f, 100); move(0f, 50f, 400); move(0f, 50f, 800)
            assertEquals(QsGesture.Release.FALL_BACK, up(900))
        }
        QsGesture().apply {
            down(2f, 0); move(0f, 20f, 10); move(0f, 60f, 50)   // 1 dp/ms
            assertEquals(QsGesture.Release.OPEN, up(60))
        }
    }

    @Test fun onceDraggingItStaysTheSheets() {
        val g = QsGesture()
        g.down(2f, 0); g.move(0f, 30f, 20)
        assertEquals(QsGesture.Phase.DRAGGING, g.move(200f, 30f, 40))   // wandering sideways after does not give it back
        assertEquals(QsGesture.Release.FALL_BACK, g.cancel())
    }

    @Test fun fractionAndClosing() {
        assertEquals(.5f, QsGesture.fraction(200f, 400f), .001f)
        assertEquals(1f, QsGesture.fraction(900f, 400f), .001f)
        assertEquals(0f, QsGesture.fraction(10f, 0f), .001f)
        assertTrue(QsGesture.closes(120f, 400f, 0f))
        assertFalse(QsGesture.closes(60f, 400f, 0f))
        assertTrue(QsGesture.closes(40f, 400f, 1f))       // a flick up
        assertFalse(QsGesture.closes(5f, 400f, 2f))       // within the slop: not a drag at all
    }

    // ---- the tiles ----

    @Test fun everythingThereGivesEveryTileInOrder() {
        val t = QsTiles.build(QsInputs(wifiOn = true, wifiNetwork = "Pixel hotspot", bluetoothOn = true, bluetoothDevice = "Anna's iPhone",
            dndOn = false, look = QsLook.NIGHT, carData = "Both (recommended)", driverDisplay = true))
        assertEquals(listOf(QsTileId.WIFI, QsTileId.BLUETOOTH, QsTileId.DND, QsTileId.LOOK, QsTileId.DRIVER_DISPLAY, QsTileId.CAR_DATA,
            QsTileId.SETTINGS, QsTileId.HOME), t.map { it.id })
        assertEquals("Pixel hotspot", t[0].state); assertEquals(true, t[0].on); assertTrue(t[0].more)
        assertEquals("Anna's iPhone", t[1].state)
        assertEquals("Off", t[2].state); assertEquals(false, t[2].on); assertFalse(t[2].more)
        assertEquals("Always night", t[3].state); assertNull(t[3].on)
        assertEquals("Directions on", t[4].state)
        assertEquals("Both (recommended)", t[5].state); assertNull(t[5].on)
        assertEquals("Wi-Fi, Pixel hotspot", t[0].spoken)
    }

    @Test fun missingThingsLeaveTheirTilesOut() {
        val t = QsTiles.build(QsInputs())
        assertEquals(listOf(QsTileId.LOOK, QsTileId.SETTINGS, QsTileId.HOME), t.map { it.id })
        assertEquals("Auto (by the sun)", t[0].state)
    }

    @Test fun wifiAndBluetoothStatesInPlainWords() {
        assertEquals("Off", QsTiles.build(QsInputs(wifiOn = false, wifiNetwork = "x"))[0].state)
        assertEquals("On, not connected", QsTiles.build(QsInputs(wifiOn = true))[0].state)
        assertEquals("Online through the car", QsTiles.build(QsInputs(wifiOn = true, throughCar = true))[0].state)
        assertEquals("Home", QsTiles.build(QsInputs(wifiOn = true, wifiNetwork = "Home", throughCar = true))[0].state)
        assertEquals("On", QsTiles.build(QsInputs(bluetoothOn = true))[0].state)
        assertEquals("Off", QsTiles.build(QsInputs(bluetoothOn = false, bluetoothDevice = "x"))[0].state)
        assertEquals("Directions off", QsTiles.build(QsInputs(driverDisplay = false)).first { it.id == QsTileId.DRIVER_DISPLAY }.state)
    }

    @Test fun lookCyclesAutoDayNight() {
        assertEquals(QsLook.DAY, QsLook.AUTO.next())
        assertEquals(QsLook.NIGHT, QsLook.DAY.next())
        assertEquals(QsLook.AUTO, QsLook.NIGHT.next())
    }

    @Test fun columnsLevelsAndPercent() {
        // from the room tiles get (sheet less 56 dp): every tile at least ~230 dp
        assertEquals(4, QsTiles.columns(1064f))           // the ICC
        assertEquals(4, QsTiles.columns(968f))            // 1024x600
        assertEquals(3, QsTiles.columns(744f))            // 800x480
        assertEquals(2, QsTiles.columns(664f))            // 720 dp portrait: not 4 (or 3) cut-off tiles
        assertEquals(2, QsTiles.columns(400f))
        assertEquals(.5f, QsTiles.level(15, 30), .001f)
        assertEquals(0f, QsTiles.level(3, 0), .001f)
        assertEquals(1f, QsTiles.level(40, 30), .001f)
        assertEquals(128, QsTiles.toLevel(.5f, 255))
        assertEquals(0, QsTiles.toLevel(-1f, 15))
        assertEquals("45 %", QsTiles.percent(.452f))
        // the volume in the climate bar's steps: the last one can be reached, and a level stays where it was put
        assertEquals(0, QsTiles.toStep(0f, 40)); assertEquals(40, QsTiles.toStep(.98f, 40)); assertEquals(40, QsTiles.toStep(1f, 40))
        for (v in 0..40) assertEquals(v, QsTiles.toLevel(QsTiles.level(v, 40), 40))
    }

    @Test fun slidersSideBySideOnlyWithUsableTracks() {
        assertTrue(QsTiles.slidersSideBySide(1064f))      // the ICC: 1120 dp sheet, each track ~250 dp
        assertFalse(QsTiles.slidersSideBySide(944f))      // a 1000 dp sheet: tracks would be ~190 dp
        assertFalse(QsTiles.slidersSideBySide(664f))      // portrait 720 dp: stacked, never a 20 dp track
        assertFalse(QsTiles.slidersSideBySide(744f))
    }

    @Test fun armedTileSaysTapAgain() {
        val i = QsInputs(wifiOn = true, wifiNetwork = "Pixel hotspot", bluetoothOn = true, bluetoothDevice = "Anna's iPhone")
        assertEquals(QsConfirm.AGAIN, QsTiles.build(i, armed = QsTileId.WIFI)[0].state)
        assertEquals("Anna's iPhone", QsTiles.build(i, armed = QsTileId.WIFI)[1].state)
        assertEquals(QsConfirm.AGAIN, QsTiles.build(i, armed = QsTileId.BLUETOOTH)[1].state)
        assertEquals("Off", QsTiles.build(i.copy(wifiOn = false), armed = QsTileId.WIFI)[0].state)   // off: nothing to confirm
    }

    // ---- turning Wi-Fi or Bluetooth off takes a second tap ----

    @Test fun offTakesTwoTapsOnTakesOne() {
        val c = QsConfirm()
        assertEquals(QsConfirm.Do.SWITCH, c.tap(QsTileId.WIFI, on = false, atMs = 0))       // turning on: at once
        assertEquals(QsConfirm.Do.ASK, c.tap(QsTileId.BLUETOOTH, on = true, atMs = 100))
        assertEquals(QsTileId.BLUETOOTH, c.armed)
        assertEquals(QsConfirm.Do.SWITCH, c.tap(QsTileId.BLUETOOTH, on = true, atMs = 1_500))
        assertNull(c.armed)
    }

    @Test fun theSecondTapMustComeSoonAndOnTheSameTile() {
        val c = QsConfirm()
        assertEquals(QsConfirm.Do.ASK, c.tap(QsTileId.WIFI, true, 0))
        assertEquals(QsConfirm.Do.ASK, c.tap(QsTileId.WIFI, true, QsConfirm.WINDOW_MS + 1))   // too late: asks again
        assertEquals(QsConfirm.Do.ASK, c.tap(QsTileId.BLUETOOTH, true, QsConfirm.WINDOW_MS + 10)) // another tile: its own ask
        assertEquals(QsTileId.BLUETOOTH, c.armed)
        assertEquals(QsConfirm.Do.SWITCH, c.tap(QsTileId.DND, true, QsConfirm.WINDOW_MS + 20))  // others: one tap, and the wait ends
        assertNull(c.armed)
        c.tap(QsTileId.WIFI, true, 0)
        assertFalse(c.expire(QsConfirm.WINDOW_MS)); assertTrue(c.expire(QsConfirm.WINDOW_MS + 1)); assertNull(c.armed)
        c.tap(QsTileId.WIFI, true, 0); c.reset(); assertNull(c.armed)
        assertTrue(QsConfirm.hint(QsTileId.BLUETOOTH).contains("Calls"))
    }

    /** Restarting the screen: every first tap asks, the second one within the wait sends it. */
    @Test fun restartingTheScreenTakesTwoTaps() {
        for (id in QsConfirm.ALWAYS) {
            val c = QsConfirm()
            assertEquals(QsConfirm.Do.ASK, c.tap(id, on = false, atMs = 0)); assertEquals(id, c.armed)
            assertEquals(QsConfirm.Do.SWITCH, c.tap(id, on = false, atMs = QsConfirm.WINDOW_MS)); assertNull(c.armed)
            assertEquals(QsConfirm.Do.ASK, c.tap(id, on = false, atMs = QsConfirm.WINDOW_MS + 1))
            assertEquals("too late: asks again", QsConfirm.Do.ASK, c.tap(id, on = false, atMs = 2 * QsConfirm.WINDOW_MS + 2))
            assertTrue(c.expire(3 * QsConfirm.WINDOW_MS + 3)); assertNull(c.armed)
            c.tap(QsTileId.WIFI, on = true, atMs = 0)
            assertEquals("another tile's wait doesn't count", QsConfirm.Do.ASK, c.tap(id, on = false, atMs = 10))
        }
        assertTrue("music and calls stop" in QsConfirm.hint(QsTileId.RESTART_SCREEN, on = false))
    }

    @Test fun theRestartTileIsLastAndSaysTapAgain() {
        assertFalse(QsTiles.build(QsInputs()).any { it.id in QsConfirm.ALWAYS })
        val i = QsInputs(restartScreen = "Takes about a minute")
        val t = QsTiles.build(i).last()
        assertEquals("Restart screen, Takes about a minute", t.spoken); assertNull(t.on); assertFalse(t.more)
        assertEquals("Tap again to restart", QsTiles.build(i, armed = QsTileId.RESTART_SCREEN).last().state)
        assertFalse(QsTiles.build(i).any { it.id == QsTileId.POWER_OFF_SCREEN })
    }

    // ---- notifications ----

    @Test fun notesFitTheHeightLeft() {
        assertEquals(1, QsNotes.fit(-200f))               // the newest always (the middle scrolls)
        assertEquals(1, QsNotes.fit(100f))
        assertEquals(2, QsNotes.fit(196f))
        assertEquals(QsNotes.MAX, QsNotes.fit(2_000f))
        assertEquals(2, QsNotes.visible((1..6).map { QsNote("k$it", "A", "T", "", it.toLong()) }, QsNotes.fit(196f)).size)
    }

    @Test fun newestFirstEmptyOnesOutAtMostFour() {
        val n = (1..6).map { QsNote("k$it", "App", "Title $it", "", it * 1000L) } + QsNote("blank", "App", " ", "", 99_000)
        assertEquals(listOf("k6", "k5", "k4", "k3"), QsNotes.visible(n).map { it.key })
    }

    @Test fun whileDrivingOnlyTheTitleShows() {
        val n = QsNote("k", "Messages", "Sam", "On my way", 0)
        assertEquals("On my way", QsNotes.line(n, driving = false))
        assertNull(QsNotes.line(n, driving = true))
        assertNull(QsNotes.line(n.copy(text = ""), driving = false))
    }

    @Test fun ages() {
        assertEquals("now", QsNotes.age(0, 30_000))
        assertEquals("5 min", QsNotes.age(0, 5 * 60_000))
        assertEquals("2 h", QsNotes.age(0, 2 * 3_600_000L + 5))
        assertEquals("1 d", QsNotes.age(0, 25 * 3_600_000L))
        assertEquals("now", QsNotes.age(10_000, 0))      // a clock that went back
    }

    // ---- the ICC's strip over other apps ----

    @Test fun stripOnlyWhereItShould() {
        assertTrue(QuickStrip.wanted(swipe = true, overApps = true, novaInFront = false, overlayShowing = false, reverse = false, sheetOpen = false))
        assertFalse(QuickStrip.wanted(false, true, false, false, false, false))
        assertFalse(QuickStrip.wanted(true, false, false, false, false, false))
        assertFalse("Driftwood's own band does it", QuickStrip.wanted(true, true, true, false, false, false))
        assertFalse("the floating Driftwood's own band does it", QuickStrip.wanted(true, true, false, true, false, false))
        assertFalse("never over the camera", QuickStrip.wanted(true, true, false, false, true, false))
        assertFalse(QuickStrip.wanted(true, true, false, false, false, true))
        assertFalse("not over the car's driving lock", QuickStrip.wanted(true, true, false, false, false, false, lock = true))
        assertFalse("never without the gesture capability: it would swallow taps",
            QuickStrip.wanted(true, true, false, false, false, false, gestures = false))
        assertFalse("never over CoastPlay: CarPlay and Android Auto need every touch live",
            QuickStrip.wanted(true, true, false, false, false, false, coast = true))
    }

    @Test fun aFailedReplayTakesTheStripDown() {
        assertFalse(QuickStrip.replayBroken(sent = true, cancelsInARow = 0))
        assertFalse("one cancel is normal (a real touch arrived)", QuickStrip.replayBroken(true, 1))
        assertTrue(QuickStrip.replayBroken(true, 2))
        assertTrue("Android refused it", QuickStrip.replayBroken(sent = false, cancelsInARow = 0))
    }

    @Test fun stripSizeAndReplay() {
        assertEquals(960, QuickStrip.widthPx(1920, 1.5f))
        assertEquals(480, QuickStrip.widthPx(800, 1.5f))      // at least 320 dp
        assertEquals(400, QuickStrip.widthPx(400, 1.5f))      // never wider than the screen
        assertEquals(1L, QuickStrip.replayMs(0))
        assertEquals(650L, QuickStrip.replayMs(650))          // a long press stays a long press
        assertEquals(5_000L, QuickStrip.replayMs(60_000))
        assertTrue(QuickStrip.STRIP_DP in 16..24)
    }

    /** One chip: the car's hotspot shows on the Wi-Fi tile, and is never ended by one stray tap. */
    @Test fun theHotspotOnTheWifiTile() {
        val i = QsInputs(wifiOn = false, hotspot = true)
        val t = QsTiles.build(i)[0]; assertEquals("Hotspot on", t.state); assertEquals(false, t.on)
        assertEquals(QsConfirm.AGAIN_ON, QsTiles.build(i, armed = QsTileId.WIFI)[0].state)
        val c = QsConfirm()
        assertEquals(QsConfirm.Do.ASK, c.tap(QsTileId.WIFI, false, 0, cuts = true)); assertEquals(QsConfirm.Do.SWITCH, c.tap(QsTileId.WIFI, false, 500, cuts = true))
        assertTrue("hotspot" in QsConfirm.hint(QsTileId.WIFI, on = false))
    }
}

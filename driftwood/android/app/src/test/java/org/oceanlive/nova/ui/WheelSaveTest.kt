package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.PositionAxis
import org.oceanlive.nova.icc.PositionValues

/** When a driver is asked whether the steering wheel's new place is to be kept for them. */
class WheelSaveTest {
    private fun at(tilt: Int, reach: Int): PositionValues = mapOf(PositionAxis.TILT to tilt, PositionAxis.REACH to reach)

    @Test fun onlyForAPlaceThatIsNotTheirsYet() {
        assertTrue("none saved yet", WheelSave.asks(emptyMap(), at(40, 50)))
        assertFalse("there already", WheelSave.asks(at(40, 50), at(41, 48)))
        assertTrue(WheelSave.asks(at(40, 50), at(44, 50))); assertTrue(WheelSave.asks(at(40, 50), at(40, 46)))
        assertFalse("not read", WheelSave.asks(emptyMap(), emptyMap())); assertFalse("half read", WheelSave.asks(emptyMap(), at(40, 50) - PositionAxis.REACH))
    }

    /** Done saves by itself: not while the buttons are still there, and with time to call it off. */
    @Test fun doneSavesUnlessItIsCalledOff() {
        val host = java.io.File("src/main/java/org/oceanlive/nova/ui/WheelSave.kt").readText()
        assertTrue(host.indexOf("if (session.active) return@LaunchedEffect") in 0 until host.indexOf("WheelSave.Saving(who, now,"))
        assertTrue("no = \"Don't save\"" in host && "onNo = { WheelSave.saving = null }" in host); assertEquals(6_000L, WheelSave.UNDO_MS)
        assertTrue("a tap in the last moment counts", host.indexOf("if (WheelSave.saving !== s) return") in 0 until host.indexOf("toast(saveMyWheel("))
        assertTrue("another driver meanwhile: for nobody", "if (driver?.id != s.id) { WheelSave.saving = null" in host)
    }

    /** A move is asked about once, of the driver who made it. */
    @Test fun neverOfAnotherDriver() {
        val host = java.io.File("src/main/java/org/oceanlive/nova/ui/WheelSave.kt").readText()
        assertTrue("WheelSave.elsewhere || driver?.id != who" in host); assertTrue("saveMyWheel(context, s.id, s.at)" in host)
        assertTrue("driver?.takeIf { it.id == id } ?: return@withContext" in java.io.File("src/main/java/org/oceanlive/nova/ui/DriverKnown.kt").readText())
    }

    /** What isn't saved now stays as it was written, also a seat reading the page can't show. */
    @Test fun theWheelAloneLeavesTheRest() {
        val p = org.oceanlive.nova.icc.CarProfileModel.Profile("c1", "A", seat = org.oceanlive.nova.icc.CarProfileModel.Seat(300, 20, null), mirrorAndWheel = mapOf(PositionAxis.LEFT_X to 7))
        val q = org.oceanlive.nova.icc.DriverPositions.update(p, setOf(org.oceanlive.nova.icc.PositionGroup.WHEEL), at(40, 50))!!
        assertEquals(p.seat, q.seat); assertEquals(at(40, 50) + (PositionAxis.LEFT_X to 7), q.mirrorAndWheel)
    }
}

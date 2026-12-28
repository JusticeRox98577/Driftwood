// Ported from Fisker-Ocean-Apps: android/app/src/test/java/com/justicemw/oceanlive/ObdTest.kt (at 3a41b91).
// The decoder and Tracker tests; the fault-code (DTC) and VIN tests stay in Ocean Live, as Nova reads neither.
package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdTest {
    @Test fun packVoltage() = assertEquals(380.0, Elm.read("622003 0ED8\r\r>", Pids.packV)!!, 0.01)
    @Test fun socMultiFrameNoise() = assertEquals(76.5, Elm.read("005\r0:622050\r1:02FD\r", Pids.soc)!!, 0.01)
    @Test fun socMatchesDash() = assertEquals(71.0, Elm.read("62205002C6", Pids.soc)!!, 0.01)

    // Raw 0x4E20 = 20000 -> 2000.0 - 2000 = 0 A. Raw 0x4DBE = 19902 -> -9.8 -> negated +9.8 A (charging).
    @Test fun currentZero() = assertEquals(0.0, Elm.read("6220044E20", Pids.packA)!!, 0.01)
    @Test fun currentCharging() = assertEquals(9.8, Elm.read("6220044DBE", Pids.packA)!!, 0.01)
    @Test fun currentDriving() = assertEquals(-50.0, Elm.read("6220045014", Pids.packA)!!, 0.01)
    @Test fun currentFourBytes() = assertEquals(9.8, Elm.read("62200400004DBE", Pids.packA)!!, 0.01)
    @Test fun currentFourBytesLastWord() = assertEquals(9.8, Elm.read("62200412344DBE", Pids.packA)!!, 0.01)
    @Test fun balanceTempHalfDegree() = assertEquals(25.0, Elm.read("622031" + "0096", Pids.balanceTempMax)!!, 0.01)

    // Temps are uint16 x0.5 - 50: 0x004B = 75 -> -12.5 C; 0x0096 = 150 -> 25 C.
    @Test fun batteryTemp() = assertEquals(25.0, Elm.read("6220380096", Pids.tempAvg)!!, 0.01)
    @Test fun coldBattery() = assertEquals(-12.5, Elm.read("622038004B", Pids.tempAvg)!!, 0.01)
    @Test fun cellMillivolts() = assertEquals(3937.0, Elm.read("6221370F61", Pids.cellMax)!!, 0.01)
    /** Issue 17: the page showed 3944.000 V and a spread of 20000 mV. */
    @Test fun cellsAreVoltsOnThePage() {
        val s = Snapshot().withValue("cellMax", 3944.0).withValue("cellMin", 3924.0).withValue("cellAvg", 3937.0)
        assertEquals(3.944, s.cellMax!!, 1e-9); assertEquals(3.924, s.cellMin!!, 1e-9); assertEquals(3.937, s.cellAvg!!, 1e-9)
        assertEquals("20 mV", org.oceanlive.nova.ui.BatteryText.mv(s.cellSpread)); assertEquals(0, org.oceanlive.nova.ui.BatteryText.spreadLevel(s.cellSpread))
        assertNull(s.withValue("cellMax", null).cellMax)
    }
    @Test fun twelveVolt() = assertEquals(12.6, Elm.read("6221303138", Pids.aux12v)!!, 0.001)
    @Test fun odometer() = assertEquals(12345.67, Elm.read("6234090012D687", Pids.odometer)!!, 0.001)
    @Test fun outOfRangeRejected() = assertNull(Elm.read("622050FFFF", Pids.soc))
    @Test fun noData() = assertNull(Elm.read("NO DATA\r\r>", Pids.soc))
    @Test fun wrongDidIgnored() = assertNull(Elm.read("62200302C6", Pids.soc))
    @Test fun carAnsweredValue() = assertTrue(Elm.carAnswered("62205002C6\r\r>"))
    @Test fun carAnsweredRefusal() = assertTrue(Elm.carAnswered("7F2231\r\r>"))
    @Test fun asleepIsNotAnAnswer() {
        assertFalse(Elm.carAnswered("NO DATA\r\r>"))
        assertFalse(Elm.carAnswered("CAN ERROR\r\r>"))
        assertFalse(Elm.carAnswered("?\r>"))
        assertFalse(Elm.carAnswered("12.6V\r>"))
        assertFalse(Elm.carAnswered(""))
        assertFalse(Elm.carAnswered(null))
    }
    @Test fun atrv() = assertEquals(12.6, Elm.adapterVoltage("12.6V")!!, 0.001)
    @Test fun atrvGarbage() = assertNull(Elm.adapterVoltage("?"))
}

class TrackerTest {
    private fun snap(t: Long, soc: Double, amps: Double, odo: Double?) =
        Snapshot(soc = soc, packV = 400.0, packA = amps, odometerKm = odo, time = t)

    @Test fun detectsChargeAndCountsEnergy() {
        val tr = Tracker()
        var t = 0L
        // 400 V * 25 A = 10 kW for 30 minutes.
        repeat(901) { tr.update(snap(t, 50.0 + it * 0.005, 25.0, 1000.0)); t += 2_000 }
        assertEquals(Mode.Charging, tr.mode)
        val done = (0..3).flatMap { tr.update(snap(t + it * 2_000L, 54.5, 0.0, 1000.0)) }
        assertEquals(1, done.size)
        assertEquals(EntryKind.Charge, done[0].kind)
        assertEquals(5.0, done[0].kwh, 0.1)
        assertFalse(done[0].fast)
        assertEquals(Mode.Parked, tr.mode)
    }

    @Test fun detectsDrive() {
        val tr = Tracker()
        var t = 0L
        var odo = 1000.0
        // 15 minutes at 60 km/h, -50 A (20 kW out of the pack).
        repeat(450) { odo += 60.0 / 3600 * 2; tr.update(snap(t, 80.0, -50.0, odo)); t += 2_000 }
        assertEquals(Mode.Driving, tr.mode)
        var finished = emptyList<HistoryEntry>()
        repeat(100) { finished = finished + tr.update(snap(t, 76.0, -1.0, odo)); t += 2_000 }
        assertEquals(1, finished.size)
        assertEquals(15.0, finished[0].distanceKm!!, 0.2)
        assertTrue(finished[0].kwh > 4.5)
    }

    @Test fun regenWhileMovingIsNotCharging() {
        val tr = Tracker()
        var t = 0L
        var odo = 1000.0
        repeat(20) { odo += 0.03; tr.update(snap(t, 80.0, 40.0, odo)); t += 2_000 }
        assertEquals(Mode.Driving, tr.mode)
    }

    @Test fun longRegenWithoutTheOdometerIsNotCharging() {
        val tr = Tracker()
        var t = 0L
        // down a pass at 60 km/h, +15 kW, the odometer not answering
        repeat(60) { tr.update(snap(t, 80.0, 37.5, null).copy(speedKmh = 60.0)); t += 2_000 }
        assertEquals(Mode.Driving, tr.mode)
        assertNull(tr.currentCharge)
    }

    @Test fun aClockJumpDoesNotFreezeTheTracker() {
        val tr = Tracker()
        var mono = 0L
        var wall = 1_800_000_000_000L
        repeat(5) { tr.update(snap(wall, 80.0, -50.0, 1000.0 + it), mono); mono += 2_000; wall += 2_000 }
        assertEquals(Mode.Driving, tr.mode)
        wall -= 86_400_000L                                   // the clock is set back a day
        repeat(100) { tr.update(snap(wall, 80.0, 0.0, 1004.0), mono); mono += 2_000; wall += 2_000 }
        assertEquals(Mode.Parked, tr.mode)
    }

}

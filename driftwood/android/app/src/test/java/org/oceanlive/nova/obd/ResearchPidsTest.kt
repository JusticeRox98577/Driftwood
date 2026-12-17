package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchPidsTest {
    @Test fun everyPollCommandIsARead() {
        for (slow in listOf(true, false)) for (d in Pids.cycle(slow) + Pids.aux12vVcu) {
            assertTrue(d.command, ReadOnly.allowed(d.command))
            assertTrue(ReadOnly.allowed("ATSH${d.ecu.request}"))
            assertTrue(ReadOnly.allowed("ATCRA${d.ecu.response}"))
        }
    }

    @Test fun eachModuleIsSelectedOncePerCycle() {
        for (slow in listOf(true, false)) {
            val ecus = Pids.cycle(slow).map { it.ecu }
            val changes = ecus.zipWithNext().count { (a, b) -> a != b }
            assertEquals(ecus.distinct().size - 1, changes)
        }
        assertEquals(Pids.fast.size + Pids.slow.size + 1, Pids.cycle(true).size)
    }

    // Values as the sources saw them on a car.
    @Test fun cellSocs() {
        assertEquals(73.9, Elm.read("622047 02E3 02DD 02E0", Pids.socMaxCell)!!, 1e-9)
        assertEquals(73.3, Elm.read("622049 02DD 02DD 02DD", Pids.socAvgCell)!!, 1e-9)
        assertNull(Elm.read("622048 FFFF FFFF FFFF", Pids.socMinCell))
    }
    @Test fun packVoltageAt2107() {
        assertEquals(402.5, Elm.read("622107 0FB9", Pids.packVIso)!!, 1e-9)
        assertNull(Elm.read("622107 FFFF", Pids.packVIso))
        assertNull(Elm.read("622107 FF00", Pids.packVIso))
    }
    @Test fun limits() {
        assertEquals(598.9, Elm.read("622009 1765 1765 1765", Pids.chargeLimitA)!!, 1e-9)
        assertEquals(524.4, Elm.read("622008 147C 147C 147C", Pids.dischargeLimitA)!!, 1e-9)
    }
    @Test fun boardTemps() {
        assertEquals(30.0, Elm.read("622031 00A0", Pids.balanceTempMax)!!, 1e-9)   // 160 x 0.5 - 50
        assertNull(Elm.read("622033 FFFF", Pids.chipTempMax))
    }
    @Test fun isolationNegative() = assertEquals(2750.0, Elm.read("622070 0ABE", Pids.isolationNeg)!!, 1e-9)
    @Test fun speedFromVcu() {
        assertEquals(Ecus.VCU, Pids.speed.ecu)
        assertEquals(87.3, Elm.read("62EFF7 0369", Pids.speed)!!, 1e-9)
        assertNull(Elm.read("62EFF7 FFFF", Pids.speed))
    }
    @Test fun vcu12v() = assertEquals(14.1, Elm.read("62EFF9 3714", Pids.aux12vVcu)!!, 1e-9)

    @Test fun snapshotTakesTheNewValues() {
        var s = Snapshot()
        for ((k, v) in listOf("packVIso" to 400.0, "socAvgCell" to 73.3, "socMaxCell" to 73.9, "socMinCell" to 72.8, "dischargeLimitA" to 500.0,
            "chargeLimitA" to 250.0, "balanceTempMax" to 16.0, "chipTempMax" to 20.0, "isolationNeg" to 2750.0, "speed" to 50.0)) s = s.withValue(k, v)
        assertEquals(400.0, s.packVolts!!, 1e-9)
        assertEquals(200.0, s.dischargeLimitKw!!, 1e-9)
        assertEquals(100.0, s.chargeLimitKw!!, 1e-9)
        assertEquals(50.0, s.speedKmh!!, 1e-9)
        assertEquals(2750.0, s.isolationNeg!!, 1e-9)
        assertEquals(73.3, s.socAvgCell!!, 1e-9)
    }
}

package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.link.Gear

class AuxHistoryTest {
    private val now = 1800000000000L
    private fun sample(t: Long, v: Double) = V12UiState(lastVolts = v, lastAt = now + t, lastSource = "OBD")
    @Test fun voltageLowsAndLatestSurviveRestartAndExpire() {
        val log = AuxHistory()
        for ((i, v) in listOf(12.5, 11.9, 13.8).withIndex()) log.observe(now + i*30000, Gear.P, sample(i*30000L, v))
        val loaded = AuxHistory()
        loaded.restore(log.checkpoint())
        val s = loaded.snapshot(now+60000)
        assertEquals(listOf(11.9, 13.8), s.points.map { it.volts })
        assertEquals(AuxPark(now, now+60000, 12.5, 13.8), s.park)
        assertNull(log.checkpoint())
        assertTrue(loaded.snapshot(now+31*V12Rules.DAY_MS).points.isEmpty())
        loaded.observe(now+90000, Gear.P, sample(90000, 12.0))
        assertEquals(s.park, loaded.snapshot(now+90000).park)
    }
    @Test fun aWrongClockAfterABootErasesNothing() {
        val log = AuxHistory()
        val step = AuxHistory.BUCKET
        for (i in 0L until 1000) log.observe(now + i*step, Gear.D, sample(i*step, 12.5))
        val saved = log.checkpoint()!!
        val end = now + 999*step
        for (clock in listOf(1514764800000L, end - 3*V12Rules.DAY_MS)) {
            val h = AuxHistory()
            h.restore(saved)
            h.observe(clock, Gear.P, sample(clock - now, 9.0))
            assertNull(h.checkpoint())
            h.observe(end + step, Gear.P, sample(1000*step, 12.4))
            val points = h.snapshot(end + step).points
            assertEquals(1001, points.size)
            assertEquals(12.4, points.minOf { it.volts }, .001)
        }
        // ahead for one reading: nothing is lost, and recording goes on once the clock has stayed right for a while
        val h = AuxHistory()
        h.restore(saved)
        h.observe(end + 400*V12Rules.DAY_MS, Gear.D, sample(999*step + 400*V12Rules.DAY_MS, 12.0))
        for (i in 1000L..1020) h.observe(now + i*step, Gear.D, sample(i*step, 12.3))
        assertTrue(h.snapshot(now + 1020*step).points.size > 1000)
        assertEquals(12.3, h.snapshot(now + 1020*step).points.last().volts, .001)
    }
    @Test fun gapsAndSourceChangesCannotCreateParkedLoss() {
        val h = AuxHistory()
        h.restore("bad|data|broken")
        h.observe(now, Gear.P, sample(0,12.5))
        h.observe(now+30000, Gear.P, sample(30000,12.4).copy(lastSource = "ICC"))
        h.observe(now+60000, Gear.P, sample(60000,12.3))
        h.observe(now+90000, Gear.D, sample(90000,12.1))
        h.observe(now+120000, Gear.P, sample(120000,12.1))
        h.observe(now+300000, Gear.P, sample(300000,12.1))
        h.observe(now+330000, Gear.P, sample(0,10.1))
        val s = h.snapshot(now+330000)
        assertNull(s.park)
        assertEquals(12.1, s.points.minOf { it.volts }, .001)
    }
}

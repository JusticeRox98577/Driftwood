package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.MaxAc.Snapshot
import org.oceanlive.nova.icc.MaxAc.Step

/** MAX A/C: engage and restore plans, the cancel rule, unread values left alone, and only sendable temperatures. */
class MaxAcTest {
    private val before = Snapshot(ac = false, recirc = false, fan = 3, driverT = 22.0, passengerT = 21.5, auto = true)

    @Test fun engageRemembersAndGoesToMax() {
        val p = MaxAc.press(MaxAc.State(), before, 1_000) as MaxAc.Press.Engage
        assertEquals(before, p.state.saved); assertEquals(1_000L, p.state.since)
        assertEquals(listOf(Step.Toggle(Control.AUTO), Step.Toggle(Control.AC), Step.Toggle(Control.RECIRC), Step.Fan(7),
            Step.Temp(ClimateControl.Temp.DRIVER, 18.0), Step.Temp(ClimateControl.Temp.PASSENGER, 18.0)), p.steps)
    }

    @Test fun restorePutsItAllBackAutoLast() {
        val engaged = MaxAc.State(before, 1_000)
        val atMax = Snapshot(ac = true, recirc = true, fan = 7, driverT = 18.0, passengerT = 18.0, auto = false)
        val p = MaxAc.press(engaged, atMax, 3_000) as MaxAc.Press.Restore
        assertFalse(p.state.engaged)
        assertEquals(listOf(Step.Toggle(Control.AC), Step.Toggle(Control.RECIRC), Step.Fan(3),
            Step.Temp(ClimateControl.Temp.DRIVER, 22.0), Step.Temp(ClimateControl.Temp.PASSENGER, 21.5),
            Step.Toggle(Control.AUTO)), p.steps)
    }

    @Test fun onlySendableTemperatures() {
        // a remembered HI / LO goes back as 32 / 18 (the car's ends are never sent)
        val hiLo = before.copy(driverT = 32.5, passengerT = 17.5)
        val now = Snapshot(true, true, 7, 18.0, 18.0, false)
        val steps = MaxAc.plan(now, hiLo)
        assertTrue(Step.Temp(ClimateControl.Temp.DRIVER, 32.0) in steps)
        assertFalse(steps.any { it is Step.Temp && it.t == ClimateControl.Temp.PASSENGER })   // LO is already ~18
        for (s in MaxAc.plan(before, MaxAc.TARGET) + steps)
            if (s is Step.Temp) assertNull(ClimateControl.checkTemp(s.t, s.celsius, false))
    }

    @Test fun unreadValuesAreLeftAlone() {
        val partial = Snapshot(ac = null, recirc = true, fan = 7, driverT = 18.0, passengerT = 18.0, auto = null)
        assertEquals(emptyList<Step>(), MaxAc.plan(partial, MaxAc.TARGET))
        // a toggle is only pressed when both sides are read and differ
        assertEquals(emptyList<Step>(), MaxAc.plan(partial, before.copy(ac = null, recirc = true, fan = 7, driverT = 18.0, passengerT = 18.0, auto = null)))
    }

    @Test fun refusesWithoutAReading() {
        val none = Snapshot(null, null, null, null, null, null)
        assertTrue(MaxAc.press(MaxAc.State(), none, 0) is MaxAc.Press.Refuse)
        assertTrue(MaxAc.press(MaxAc.State(), before.copy(passengerT = null), 0) is MaxAc.Press.Refuse)
        assertTrue(MaxAc.press(MaxAc.State(), before.copy(fan = null), 0) is MaxAc.Press.Refuse)
        assertTrue(MaxAc.press(MaxAc.State(), before.copy(ac = null, auto = null), 0) is MaxAc.Press.Engage)
    }

    @Test fun cancelledWhenTheOwnerChangesSomethingAfterTheGrace() {
        val s = MaxAc.State(before, 1_000)
        val atMax = Snapshot(true, true, 7, 18.0, 18.0, false)
        // within the grace the car may lag: kept whatever it reads
        assertSame(s, MaxAc.observe(s, before, 1_000 + MaxAc.GRACE_MS))
        // at MAX: kept
        assertSame(s, MaxAc.observe(s, atMax, 10_000))
        assertSame(s, MaxAc.observe(s, atMax.copy(driverT = 17.5), 10_000))        // LO counts as cold
        // the owner changed one: dropped
        for (changed in listOf(atMax.copy(fan = 5), atMax.copy(ac = false), atMax.copy(recirc = false),
            atMax.copy(driverT = 21.0), atMax.copy(passengerT = 19.0), atMax.copy(auto = true)))
            assertFalse("$changed", MaxAc.observe(s, changed, 10_000).engaged)
        // unread readings never cancel
        assertSame(s, MaxAc.observe(s, Snapshot(null, null, null, null, null, null), 10_000))
        // not engaged: nothing to do
        assertEquals(MaxAc.State(), MaxAc.observe(MaxAc.State(), before, 10_000))
    }

    @Test fun aFailedRunKeepsTheRememberedClimate() {
        val engage = MaxAc.press(MaxAc.State(), before, 1_000)
        val held = MaxAc.failed(engage, MaxAc.State(), 2_000)
        assertTrue(held.engaged && held.hold); assertEquals(before, held.saved)
        // held: the owner's changes don't drop it, and the next press restores
        assertSame(held, MaxAc.observe(held, before, 60_000))
        assertTrue(MaxAc.press(held, before.copy(fan = 7), 60_000) is MaxAc.Press.Restore)
        val restoring = MaxAc.State(before, 1_000)
        val r = MaxAc.press(restoring, before, 5_000)
        assertEquals(restoring.copy(hold = true), MaxAc.failed(r, restoring, 6_000))
    }

    @Test fun aFanThatWasOffGoesBackAsTheLowestLevel() {
        val off = before.copy(fan = 0)
        val atMax = Snapshot(true, true, 7, 18.0, 18.0, false)
        assertTrue(Step.Fan(MaxAc.LOWEST_FAN) in MaxAc.plan(atMax, off))
        assertTrue(MaxAc.plan(off, off).isEmpty())
        assertTrue(MaxAc.restoredNote(off).isNotEmpty())
        assertEquals("", MaxAc.restoredNote(before))
    }

    /** The car's readings lag: a second press within the grace plans from what was sent, not from the old readings. */
    @Test fun aQuickSecondPressPlansFromWhatWasSent() {
        val engage = MaxAc.press(MaxAc.State(), before, 1_000) as MaxAc.Press.Engage
        assertEquals(Snapshot(true, true, 7, 18.0, 18.0, false), engage.state.sent)
        val restore = MaxAc.press(engage.state, before, 2_000) as MaxAc.Press.Restore      // still reads the old climate
        assertEquals(listOf(Step.Toggle(Control.AC), Step.Toggle(Control.RECIRC), Step.Fan(3),
            Step.Temp(ClimateControl.Temp.DRIVER, 22.0), Step.Temp(ClimateControl.Temp.PASSENGER, 21.5),
            Step.Toggle(Control.AUTO)), restore.steps)
        // and engaging again right after it remembers the owner's climate, not the MAX still read
        val again = MaxAc.press(restore.state, Snapshot(true, true, 7, 18.0, 18.0, false), 3_000) as MaxAc.Press.Engage
        assertEquals(before, again.state.saved)
        // later the readings count
        val late = MaxAc.press(MaxAc.State(null, 3_000, sent = before), before.copy(fan = 5), 3_000 + MaxAc.GRACE_MS + 1) as MaxAc.Press.Engage
        assertEquals(5, late.state.saved!!.fan)
    }

    @Test fun aRunThatFailedPartwayIsUndoneFromWhereItGot() {
        val steps = MaxAc.plan(before, MaxAc.TARGET)               // AUTO, A/C, recirculation, fan, both temperatures
        assertEquals(before.copy(auto = false), MaxAc.reached(before, steps, 1))                       // the A/C toggle failed: not counted
        assertEquals(before.copy(auto = false, ac = true, recirc = true, fan = 7), MaxAc.reached(before, steps, 3))   // the fan may have arrived
        val held = MaxAc.failed(MaxAc.press(MaxAc.State(), before, 1_000), MaxAc.State(), 2_000, sent = MaxAc.reached(before, steps, 1))
        val p = MaxAc.press(held, before, 2_500) as MaxAc.Press.Restore
        assertEquals(listOf<Step>(Step.Toggle(Control.AUTO)), p.steps)
    }

    @Test fun atMax() {
        assertTrue(MaxAc.atMax(Snapshot(true, true, 7, 18.0, 17.5, false)))
        assertFalse(MaxAc.atMax(Snapshot(true, true, 6, 18.0, 18.0, false)))
        assertFalse(MaxAc.atMax(Snapshot(null, null, null, null, null, null)))
        assertTrue(MaxAc.atMax(Snapshot(true, null, null, null, null, null)))
    }
}

package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.OffPeak.Settings
import org.oceanlive.nova.icc.OffPeak.State
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.KeptSettings

/** Charging in the cheap hours: what goes out, where it may, and what the page says about it. */
class OffPeakTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sets get() = synchronized(sent) { sent.filter { it.startsWith("SET") } }
    private val night = Settings(on = true, start = 23 * 60 + 15, end = 6 * 60)
    private val context = KeptSettings(android.content.ContextWrapper(null))

    @Before fun bridge() {
        VhalBridge.resetForTest(); VhalBridge.ownerBuild = { true }; VhalBridge.gear = { Gear.P }
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }
        OffPeakRunner.forgetForTest(); OwnerPreview.setNewControlsForTest(true)
    }
    @After fun away() { VhalBridge.resetForTest(); OffPeakRunner.forgetForTest(); OwnerPreview.setNewControlsForTest(false) }

    @Test fun theHoursFirstThenTheSwitch() {
        assertTrue(VhalBridge.writeOffPeak(OffPeak.commands(night)).isOk)
        assertEquals(listOf("SETI 557847188 23", "SETI 557847186 15", "SETI 557847187 6", "SETI 557847185 0", "SETI 557844327 1"), sets)
        sent.clear(); assertTrue(VhalBridge.writeOffPeak(OffPeak.commands(night.copy(on = false))).isOk)
        assertEquals("off is always the 2, and nothing else", listOf("SETI 557844327 2"), sets)
    }

    /** Park, the owner's car with its switch, never Demo; an hour that isn't one never goes out, on any way there is. */
    @Test fun onlyWhereItMay() {
        val plan = OffPeak.commands(night)
        for (g in listOf(null, Gear.D, Gear.R, Gear.N)) { VhalBridge.gear = { g }; assertFalse("$g", VhalBridge.writeOffPeak(plan).isOk) }
        VhalBridge.gear = { Gear.P }
        VhalBridge.ownerBuild = { false }; assertFalse(VhalBridge.writeOffPeak(plan).isOk); VhalBridge.ownerBuild = { true }
        VhalBridge.demo = { true }; assertFalse(VhalBridge.writeOffPeak(plan).isOk); VhalBridge.demo = { false }
        assertTrue(sets.isEmpty())
        fun p(n: String) = VhalProps.byName.getValue(n)
        for ((n, good, bad) in listOf(Triple(WriteRules.OFFPEAK_START_HR, 0..23, listOf(-1, 24)), Triple(WriteRules.OFFPEAK_END_HR, 0..23, listOf(24)), Triple(WriteRules.OFFPEAK_START_MIN, 0..59, listOf(60)),
            Triple(WriteRules.OFFPEAK_END_MIN, 0..59, listOf(60, 255)), Triple(WriteRules.OFFPEAK_SET, 1..2, listOf(0, 3)))) {
            for (v in good) assertNull("$n $v", WriteRules.checkProp(p(n), "$v", Gear.P)); for (v in bad) assertNotNull("$n $v", WriteRules.checkProp(p(n), "$v", Gear.P))
            assertNotNull(n, WriteRules.checkProp(p(n), "1", Gear.D))
        }
        // nothing else gets in by this way, and "keep to them" never without all four numbers
        for (bad in listOf(emptyList(), plan.dropLast(1), plan.drop(1), listOf(plan.last()), plan.reversed(), plan + (WriteRules.CHARGE_LIMIT_SET to 80), listOf(WriteRules.CHARGE_START_BTN to 1)))
            assertNotNull("$bad", WriteRules.checkOffPeak(bad, owner = true, gear = Gear.P))
    }

    @Test fun stepsAndMidnight() {
        var s = Settings(start = 23 * 60 + 45, end = 0)
        assertEquals("the two never meet", 15, OffPeak.start(s, up = true).start); assertEquals(23 * 60 + 30, OffPeak.start(s, up = false).start)
        s = Settings(start = 0, end = 15); assertEquals(23 * 60 + 45, OffPeak.end(s, up = false).end)
        for (start in 0 until 1440 step 15) for (up in listOf(true, false)) OffPeak.start(Settings(start = start, end = 6 * 60), up).let { assertTrue(it.start in 0..1425 && it.start != it.end && it.start % 15 == 0) }
        assertTrue(OffPeak.inside(night, 23 * 60 + 15) && OffPeak.inside(night, 0) && OffPeak.inside(night, 359)); assertFalse(OffPeak.inside(night, 360) || OffPeak.inside(night, 23 * 60 + 14))
        val day = Settings(true, 10 * 60, 14 * 60); assertTrue(OffPeak.inside(day, 600) && OffPeak.inside(day, 839)); assertFalse(OffPeak.inside(day, 840) || OffPeak.inside(day, 0))
        assertEquals(405, OffPeak.lasts(night)); assertEquals(240, OffPeak.lasts(day))
        assertEquals("23:15", OffPeak.clock(1395, true)); assertEquals("11:15 PM", OffPeak.clock(1395, false)); assertEquals("12:00 AM", OffPeak.clock(0, false)); assertEquals("12:30 PM", OffPeak.clock(750, false))
        assertEquals(night, OffPeak.decode(OffPeak.encode(night))); for (bad in listOf(null, "", "true,1", "true,60,60", "true,1440,0", "yes,0,15")) assertNull("$bad", OffPeak.decode(bad))
    }

    private fun car(kw: Double?, cable: Int? = 2, code: Int? = null) = ChargeStartStop.State(kw, cable, code, null)
    /** By the charging power, as no reading says what the car keeps. */
    @Test fun whatTheCarDoes() {
        val s = State(night); val noon = 720
        assertEquals(OffPeak.Does.WAITS, OffPeak.does(s, car(-1.2), noon)); assertEquals("Plugged in. Starts at 23:15", OffPeak.line(s, OffPeak.Does.WAITS, true))
        assertEquals(OffPeak.Does.STARTED_ANYWAY, OffPeak.does(s, car(6.0), noon)); assertEquals("The car started anyway", OffPeak.line(s, OffPeak.Does.STARTED_ANYWAY, true))
        assertNull("in the cheap hours", OffPeak.does(s, car(6.0), 30)); assertNull("started on purpose", OffPeak.does(s.copy(byHand = true), car(6.0), noon))
        assertNull("a fast charger, or no cable", OffPeak.does(s, car(120.0, cable = 0), noon)); assertNull(OffPeak.does(s, car(-.5, cable = 1), noon))
        assertNull("not read", OffPeak.does(s, car(null), noon)); assertNull(OffPeak.does(s, null, noon)); assertNull(OffPeak.does(s, car(6.0, cable = null), noon))
        for (code in listOf(ChargeCodes.FINISHED, ChargeCodes.ERROR)) assertNull("full, or gone wrong: it waits for nothing", OffPeak.does(s, car(-.5, code = code), noon))
        assertEquals(OffPeak.Does.WAITS, OffPeak.does(s, car(-.5, code = 1), noon))
        // off, or it never reached the car: nothing is claimed
        for (x in listOf(State(night.copy(on = false)), s.copy(open = true))) assertNull(OffPeak.does(x, car(-1.2), noon))
        assertEquals("Not sent to the car yet", OffPeak.line(s.copy(open = true), null, true)); assertEquals("Not sent to the car yet", OffPeak.line(State(night.copy(on = false), open = true), null, true))
        assertEquals("23:15 to 06:00, sent to the car", OffPeak.line(s, null, true)); assertEquals("Lets the car wait for your night rate", OffPeak.line(State(), null, true)); assertTrue("Sending" in OffPeak.line(s.copy(busy = true, open = true), null, true))
    }

    /** Everyone else's build, the testers' too: not there, and nothing goes out whatever is asked. */
    @Test fun otherBuildsSendNothing() {
        org.junit.Assume.assumeFalse(OwnerPreview.untriedCommands)
        var why: String? = null
        assertFalse(OffPeakRunner.here); OffPeakRunner.set(context, Settings(true, 60, 300)) { why = it }; OffPeakRunner.settleForTest()
        assertNotNull(why); assertTrue(sets.isEmpty())
    }

    @Test fun sentOncePerChange() {
        org.junit.Assume.assumeTrue(OwnerPreview.untriedCommands)
        // the hours alone, while it is off, are nothing for the car
        OffPeakRunner.set(context, Settings(false, 60, 300)); OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty()); assertFalse(OffPeakRunner.flow.value.open)
        OffPeakRunner.set(context, Settings(true, 60, 300)); OffPeakRunner.settleForTest()
        assertEquals(5, sets.size); assertFalse(OffPeakRunner.flow.value.open)
        // a few taps on the hours: one send, of the last
        sent.clear(); for (m in listOf(75, 90, 105)) OffPeakRunner.set(context, Settings(true, m, 300)); OffPeakRunner.settleForTest()
        assertEquals(listOf("SETI 557847188 1", "SETI 557847186 45"), sets.take(2)); assertEquals(5, sets.size)
        // it doesn't answer: said, kept over a restart, and sent again only when asked
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; if (l.startsWith("SETI 557844327")) "ERR no" else "OK" }
        var why: String? = null
        OffPeakRunner.set(context, Settings(false, 105, 300)) { why = it }; OffPeakRunner.settleForTest()
        assertEquals("no", why); assertTrue(OffPeakRunner.flow.value.open)
        OffPeakRunner.forgetForTest(); OffPeakRunner.load(context); assertEquals(State(Settings(false, 105, 300), open = true), OffPeakRunner.flow.value)
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }; sent.clear()
        OffPeakRunner.again(context); OffPeakRunner.settleForTest(); assertEquals(listOf("SETI 557844327 2"), sets); assertFalse(OffPeakRunner.flow.value.open)
        // the switch for new controls off, or not in Park: nothing goes out
        sent.clear(); OwnerPreview.setNewControlsForTest(false); OffPeakRunner.set(context, Settings(true, 105, 300)); OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty() && OffPeakRunner.flow.value.open)
        OwnerPreview.setNewControlsForTest(true); VhalBridge.gear = { Gear.D }; OffPeakRunner.again(context) { why = it }; OffPeakRunner.settleForTest(); assertTrue(sets.isEmpty()); assertEquals("In Park only", why)
        OffPeakRunner.started(); OffPeakRunner.observe(car(5.0)); assertTrue(OffPeakRunner.flow.value.byHand); OffPeakRunner.observe(car(0.0, cable = 1)); assertFalse(OffPeakRunner.flow.value.byHand)
    }
}

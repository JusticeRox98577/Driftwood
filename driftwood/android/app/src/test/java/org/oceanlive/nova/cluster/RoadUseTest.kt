package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why

/** Driftwood is the driver display on the road only when it reads everything that must be on it, and the box can take it back. */
class RoadUseTest {
    private val none = RoadUse.Missing(emptyList(), emptyList())
    private val some = RoadUse.Missing(emptyList(), listOf(Telltale.AIRBAG))
    private fun car(g: Gear, kmh: Double = 0.0) = Vehicle(g, (kmh * 100).toInt(), true)

    /** Every name a complete car would give, and a box that knows the driver display's heartbeat. */
    private val all = Telltales.NEEDED + setOf(CarKeys.SOC, CarKeys.SPEED_KMH)
    private fun missing(names: Set<String>, speedSent: Boolean = false) = RoadUse.missing(names, speedSent, version = 7, since = 7)

    /** Asks the gate ten times a second, as the screen does, from [from] until [to]; what it said last. */
    private fun RoadGate.drive(from: Long, to: Long, car: Vehicle? = car(Gear.D, 50.0), unread: (Long) -> RoadUse.Missing = { none }): Boolean {
        var last = false
        for (t in from..to step 100) last = may(t, false, car, none, unread(t))
        return last
    }

    @Test fun todayTheCarsLightsArentKnownSoItIsNotForTheRoad() {
        val m = RoadUse.missing()
        assertFalse("signals are missing until they are found on a car", m.none)
        assertEquals("what the box measures itself is known, the rest isn't", (Telltales.MANDATORY - Telltale.LOW_12V).size, m.lights.size)
        assertFalse(Telltale.LOW_12V in m.lights)
        assertEquals(LampPart.entries.toList(), m.parts)
        assertTrue("the box doesn't send the speed yet", RoadUse.Reading.SPEED in m.readings)
        assertTrue(m.numbers.containsAll(listOf("Speed", "Battery percent")) && m.lamps.containsAll(listOf("Brake fault", "Left turn signal", "Brake power fault")))
        assertTrue("no box firmware knows the message yet", m.box)
    }

    /** With every signal found the road still waits for a box that puts the car's own display back by itself. */
    @Test fun theBoxMustBeAbleToTakeItBack() {
        assertNull("no firmware knows it yet; when one does, this is its version", Msg.CLUSTER_SINCE)
        for (v in listOf(null, 1, 5, 0xFFFF)) assertFalse("$v", RoadUse.canSwitchBack(v, since = null))
        assertTrue(RoadUse.canSwitchBack(5, since = 5)); assertFalse(RoadUse.canSwitchBack(4, since = 5)); assertFalse("no HELLO heard", RoadUse.canSwitchBack(null, since = 5))
        assertTrue(missing(all).none)
        val m = RoadUse.missing(all, true, version = 4, since = 5)
        assertFalse(m.none); assertTrue(m.readings.isEmpty() && m.lights.isEmpty() && m.parts.isEmpty())
        val g = RoadGate(box = true)
        assertTrue(g.may(0, false, car(Gear.P), m, none)); assertFalse(g.may(100, false, car(Gear.D), m, none))
    }

    @Test fun oneMissingLightIsEnough() {
        assertTrue(missing(all).none)
        for (t in Telltales.MANDATORY) {
            val m = missing(all - t.key)
            // what can be told from something else has a source all the same
            val other = t in setOf(Telltale.LOW_12V, Telltale.LOW_SOC, Telltale.HAZARD)
            assertEquals(t.label, other, m.none)
            if (!other) assertEquals(listOf(t.label), m.lamps)
        }
        // four tire pressures stand for the light, three don't
        val tires = setOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR)
        assertTrue(missing(all - CarKeys.TT_TPMS + tires).none)
        assertFalse(missing(all - CarKeys.TT_TPMS + tires - CarKeys.TIRE_RR).none)
        assertFalse(missing(all - CarKeys.SPEED_KMH).none)
        assertFalse(missing(all - CarKeys.SOC).none)
    }

    /** The brake light has four sources, the drive system's three: each is asked for by its own name, and lights it by itself. */
    @Test fun aLightWithSeveralSourcesNeedsThemAll() {
        val on = NovaState(linkUp = true, status = Status(PowerState.RUN, true, Why.NONE, 12_600, 0), vehicle = Vehicle(Gear.D, 5_000, true))
        val sig = Telltales.NEEDED.associateWith { 0.0 } + (CarKeys.SOC to 60.0)
        for (p in LampPart.entries) {
            assertEquals(listOf(p.label), missing(all - p.key).lamps)
            assertTrue("${p.label} lights ${p.light}", p.light in ClusterModel.view(on, sig + (p.key to 1.0), null).lights)
            val v = ClusterModel.view(on, sig - p.key, null)
            assertEquals(listOf(p.light), v.unread); assertTrue(v.lights.isEmpty())
        }
        assertEquals(setOf(Telltale.BRAKE_FAULT, Telltale.POWERTRAIN_FAULT), LampPart.entries.map { it.light }.toSet())
    }

    @Test fun inParkAlwaysOnTheRoadOnlyWithEverything() {
        val g = RoadGate(box = true)
        assertTrue(g.may(0, false, car(Gear.P), some, some))
        assertFalse("out of Park with a light nobody can read: the car's own at once", g.may(100, false, car(Gear.D), some, none))
        assertFalse(g.may(200, false, car(Gear.D, 30.0), some, none))
        assertTrue("in Park again", g.may(300, false, car(Gear.P), some, some))
        val h = RoadGate(box = true)
        assertTrue(h.may(0, false, car(Gear.P), none, none))
        assertTrue(h.may(100, false, car(Gear.D, 50.0), none, none))
        assertTrue(h.may(200, false, car(Gear.R, 3.0), none, none))
    }

    @Test fun neverTakenOverOnTheRoad() {
        val g = RoadGate(box = true)
        assertFalse("started while driving", g.may(0, false, car(Gear.D, 80.0), none, none))
        assertFalse("nothing known of the car", g.may(100, false, null, none, none))
        assertFalse("no gear read", g.may(200, false, car(Gear.UNKNOWN), none, none))
        assertFalse("P, but it rolls", g.may(300, false, car(Gear.P, 5.0), none, none))
        assertTrue(g.may(400, false, car(Gear.P), none, none))
    }

    @Test fun aReadingThatGoesQuietGivesTheRoadBackForTheDrive() {
        val g = RoadGate(box = true)
        g.may(0, false, car(Gear.P), none, none)
        assertTrue("one beat missed", g.drive(100, 3_000) { if (it == 1_000L) some else none })
        assertTrue("with that one just under a second of it", g.drive(3_100, 3_800) { some })
        assertFalse("a second without it", g.may(3_900, false, car(Gear.D, 50.0), none, some))
        assertFalse("back only in Park, not in the middle of the road", g.drive(4_000, 12_000))
        assertTrue(g.may(12_100, false, car(Gear.P), none, none))
        // the box itself gone: the same
        assertTrue(g.drive(12_200, 13_000, car = null) { some }); assertFalse(g.may(13_100, false, null, none, some))
    }

    /** One good beat doesn't wipe out what was missing before it: a reading that comes and goes gives the road back too. */
    @Test fun aReadingThatComesAndGoesAddsUp() {
        val g = RoadGate(box = true); g.may(0, false, car(Gear.P), none, none)
        assertTrue(g.drive(100, 1_000) { if (it % 1_000 == 0L) none else some })
        assertFalse("missing nine beats of every ten", g.drive(1_100, 1_300) { if (it % 1_000 == 0L) none else some })
        // one beat in ten is a hiccup, however long it goes on
        val h = RoadGate(box = true); h.may(0, false, car(Gear.P), none, none)
        assertTrue(h.drive(100, 60_000) { if (it % 1_000 == 0L) some else none })
    }

    /** This screen hung: the box has switched to the car's own display, and it stays that instead of changing back at speed. */
    @Test fun afterAFreezeTheCarKeepsTheRoad() {
        val g = RoadGate(box = true); g.may(0, false, car(Gear.P), none, none)
        assertTrue(g.drive(100, 2_000))
        assertFalse("half a second without a word", g.may(2_500, false, car(Gear.D, 50.0), none, none))
        assertFalse(g.drive(2_600, 9_000)); assertTrue(g.may(9_100, false, car(Gear.P), none, none)); assertTrue(g.may(9_200, false, car(Gear.D), none, none))
        assertTrue("asked again before the link calls it a hang", RoadGate.LATE_MS < Session.CLUSTER_STALE_MS)
        val h = RoadGate(box = true); h.may(0, false, car(Gear.P), none, none); h.may(100, false, car(Gear.D), none, none)
        assertTrue("a slow frame is none", h.may(100 + RoadGate.LATE_MS - 1, false, car(Gear.D), none, none)); assertFalse(h.may(99 + 2 * RoadGate.LATE_MS, false, car(Gear.D), none, none))
        val p = RoadGate(box = true); assertTrue(p.may(0, false, car(Gear.P), none, none)); assertTrue("in Park a pause doesn't matter", p.may(60_000, false, car(Gear.P), none, none))
    }

    @Test fun theDemoIsForTheTable() {
        val g = RoadGate(box = false)
        assertTrue("no box, no car", g.may(0, true, null, some, none))
        assertTrue("in Park", g.may(100, true, car(Gear.P), some, none))
        for (c in listOf(car(Gear.D, 40.0), car(Gear.D), car(Gear.UNKNOWN), car(Gear.N))) assertFalse("sample numbers in a car that may move: $c", g.may(200, true, c, none, none))
        assertFalse("a car was heard and has gone quiet: it is still there", g.may(300, true, null, none, none))
        // on a box there is a car, also before its first word
        val h = RoadGate(box = true)
        assertFalse("just started", h.may(0, true, null, none, none))
        assertTrue(h.may(100, true, car(Gear.P), none, none)); assertFalse("the last word was P, and now silence", h.may(200, true, null, none, none))
        assertFalse("the Demo switched off on the road", h.may(300, false, car(Gear.D, 40.0), none, none))
    }

    @Test fun whatIsntReadNow() {
        val on = NovaState(linkUp = true, status = Status(PowerState.RUN, true, Why.NONE, 12_600, 0), vehicle = Vehicle(Gear.D, 5_000, true))
        val sig = all.associateWith { 0.0 } + (CarKeys.SOC to 60.0) + (CarKeys.SPEED_KMH to 50.0)
        assertTrue(RoadUse.unread(ClusterModel.view(on, sig, null)).none)
        assertEquals(listOf("Gear"), RoadUse.unread(ClusterModel.view(on.copy(vehicle = Vehicle(Gear.UNKNOWN, 0, true)), sig, null)).numbers)
        assertEquals(listOf(Telltale.AIRBAG), RoadUse.unread(ClusterModel.view(on, sig - CarKeys.TT_AIRBAG, null)).lights)
        assertEquals("an error code is no reading", listOf(Telltale.AIRBAG), RoadUse.unread(ClusterModel.view(on, sig + (CarKeys.TT_AIRBAG to 3.0), null)).lights)
        val gone = RoadUse.unread(ClusterModel.view(NovaState(), emptyMap(), null))
        assertEquals(RoadUse.Reading.entries, gone.readings)
        assertEquals(Telltales.MANDATORY, gone.lights.toSet())
    }
}

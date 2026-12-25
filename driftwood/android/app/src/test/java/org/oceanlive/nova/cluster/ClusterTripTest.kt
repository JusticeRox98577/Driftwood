package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.nav.LiveEnergy
import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.guide.GuidanceState
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.NavStep
import org.oceanlive.nova.nav.guide.SpeedLimitAt

class ClusterTripTest {
    private fun step(type: String, street: String) = NavStep(type, "", null, null, null, street, 1.0, 1.0, 0, 0, emptyList(), null, null, null)
    private val route = NavRoute(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 40_000.0), listOf(step("start", "A St"), step("right", "Main St"), step("destination", "")),
        doubleArrayOf(0.0, 900.0, 40_000.0), emptyList(), 40.0, 40.0, null, "", "")
    private fun fix(limit: Int? = 80) = GuidanceState(true, 0.0, 0.0, 0.0, 400.0, 39_600.0, 2_280.0, 1, 500.0, false, false, limit?.let { SpeedLimitAt(0.0, it) }, 20.0)
    private fun guiding(g: GuidanceState? = fix(), e: LiveEnergy? = LiveEnergy(41.4, null, 41.4, ReserveLevel.OK, null)) =
        NavUi(NavPhase.GUIDING, route = route, guidance = g, energy = e)

    @Test fun ourOwnTripSaysEverything() {
        val t = ClusterTrip.of(guiding(), null, Units.KM, nowMs = 1_000_000)!!
        assertEquals(Turn.RIGHT, t.turn); assertEquals("500 m", t.distance); assertEquals("Main St", t.street); assertEquals("80", t.limit)
        assertEquals(1_000_000 + 2_280_000L, t.arrivalMs); assertEquals("38 min", t.left); assertEquals("40 km", t.far); assertEquals(41, t.arrivalPct)
        assertEquals("50", ClusterTrip.of(guiding(), null, Units.MI, 0)!!.limit)
        // the charging still to come counts, and a stop is named as one
        val s = ClusterTrip.of(guiding(e = LiveEnergy(12.0, "Harbor Charge", 40.0, ReserveLevel.BELOW_RESERVE, null)).copy(chargeMinLeft = 20.0), null, Units.KM, 0)!!
        assertEquals(2_280_000L + 1_200_000, s.arrivalMs); assertEquals("Harbor Charge", s.stop); assertTrue(s.low)
    }

    /** No new position while the car moves: what was worked out from the last one is gone, not left standing. */
    @Test fun anOldPositionSaysSo() {
        val t = ClusterTrip.of(guiding(), null, Units.KM, 0, old = true)!!
        assertNull(t.distance); assertNull(t.limit); assertNull(t.arrivalMs); assertNull(t.arrivalPct); assertEquals("No position now", t.street)
        assertTrue("the turn may be behind the car by now: no arrow", t.lost); assertNull("nothing before the first position", ClusterTrip.of(guiding(g = null), null, Units.KM, 0))
        assertFalse(ClusterTrip.of(guiding(), null, Units.KM, 0)!!.lost)
        assertNull("an unknown limit is none", ClusterTrip.of(guiding(fix(null)), null, Units.KM, 0)!!.limit)
    }

    @Test fun anotherAppsTurnOnlyWhileOursIsQuiet() {
        val other = Maneuver(Turn.LEFT, "350 ft", "", "Waze")
        assertEquals("Main St", ClusterTrip.of(guiding(), other, Units.MI, 0)!!.street)
        val t = ClusterTrip.of(NavUi(), other, Units.MI, 0)!!
        assertEquals("350 ft", t.distance); assertEquals("", t.street); assertEquals("not as if the street were called so", "From Waze", t.where); assertNull(t.arrivalMs)
        assertNull(ClusterTrip.of(NavUi(), null, Units.MI, 0))
        assertEquals(Turn.ARRIVE, ClusterTrip.of(NavUi(NavPhase.ARRIVED), null, Units.MI, 0)!!.turn)
    }

    @Test fun theOneLine() {
        fun view(gear: Gear, vararg s: Pair<String, Double>) = ClusterModel.view(NovaState(linkUp = true, vehicle = Vehicle(gear, 0, true)), mapOf(*s), null)
        val trip = ClusterTrip(Turn.RIGHT, "0.3 mi", "Main St")
        val cruise = arrayOf(CarKeys.CRUISE_STATE to 2.0, CarKeys.CRUISE_SET_KMH to 104.6)
        assertEquals(Matter.Turn(trip), Matter.of(view(Gear.D, *cruise), trip, "Song"))
        assertTrue((Matter.of(view(Gear.D, *cruise), trip, "Song", turn = false) as Matter.Words).text.contains("65 mph"))
        assertEquals(Matter.Words("Song"), Matter.of(view(Gear.D), null, "Song"))
        assertEquals(Matter.Nothing, Matter.of(view(Gear.D), null, null))
        assertEquals(Matter.Words("Charging with 48 kW"), Matter.of(view(Gear.P, CarKeys.CHARGING to 1.0, CarKeys.POWER_KW to 48.0), null, "Song"))
        assertEquals("the power has its own card", Matter.Nothing, Matter.of(view(Gear.P, CarKeys.CHARGING to 1.0, CarKeys.POWER_KW to 48.0), null, null, power = false))
        assertEquals(Matter.Words("Charging"), Matter.of(view(Gear.P, CarKeys.CHARGING to 1.0), null, null))
        assertEquals(Matter.Words("12,340 mi driven"), Matter.of(view(Gear.P, CarKeys.ODOMETER_KM to 19_860.0), null, null))
    }
}

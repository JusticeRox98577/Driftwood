package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why

class TelltalesTest {
    private fun state(speedKmh: Double = 50.0, v12mV: Int = 12_600, gear: Gear = Gear.D) = NovaState(
        linkUp = true, status = Status(PowerState.RUN, true, Why.NONE, v12mV, 0),
        vehicle = Vehicle(gear, (speedKmh * 100).toInt(), true),
    )

    /** Every light's own signal switched on. */
    private val everything = Telltale.entries.associate { it.key to 1.0 }

    /** The lights we want besides the required ones, and those (docs/driver-display.md). */
    @Test fun theSafetyFloorIsExactlyThis() {
        assertEquals(
            setOf("brake", "abs", "airbag", "belt", "esc", "eps", "powertrain", "reduced", "12v", "lowsoc",
                "left", "right", "hazard", "highbeam", "door", "tpms",
                "park", "escoff", "aeb", "collision", "handson", "rearfog"),
            Telltales.MANDATORY.map { it.id }.toSet(),
        )
        assertTrue(Telltale.TPMS.mandatory)  // the owner wants TPMS kept
        assertTrue(Telltales.OPTIONAL.none { it.mandatory })
        assertEquals(Telltale.entries.size, Telltales.MANDATORY.size + Telltales.OPTIONAL.size)
    }

    @Test fun mandatoryLightsShowEvenWhenSettingsSayOff() {
        // a tampered prefs file that switches every light off, mandatory ones included
        val tampered = Telltale.entries.map { it.id }.toSet()
        val shown = Telltales.shown(Telltale.entries.toSet(), tampered)
        assertEquals(Telltales.MANDATORY, shown.toSet())
        for (t in Telltales.MANDATORY) assertTrue(t.label, Telltales.enabled(t, tampered))
    }

    @Test fun mandatoryLightsReachTheScreenModelWithTamperedSettings() {
        val tampered = Telltale.entries.map { it.id }.toSet()
        val view = ClusterModel.view(state(), everything + (CarKeys.DOOR_OPEN to 1.0), null, ClusterSettings(disabledLights = tampered))
        val drawn = view.allShown.toSet()
        for (t in Telltales.MANDATORY - Telltale.HAZARD) assertTrue("${t.label} must be drawn", t in drawn)
        // hazards are drawn as both arrows
        assertTrue(view.turnLeft && view.turnRight)
        // and no optional light got through
        assertTrue(drawn.none { !it.mandatory })
    }

    @Test fun optionalLightsDefaultOnAndCanBeHidden() {
        val active = Telltales.OPTIONAL.toSet()
        assertEquals(Telltales.OPTIONAL, Telltales.shown(active, emptySet()))
        assertFalse(Telltale.AUTO_HIGH_BEAM in Telltales.shown(active, setOf("autobeam")))
        assertTrue(Telltale.EARTH_MODE in Telltales.shown(active, setOf("autobeam")))
    }

    @Test fun savingDropsMandatoryIds() {
        assertEquals(setOf("autobeam", "frost"), Telltales.sanitize(setOf("autobeam", "brake", "tpms", "frost", "nonsense")))
    }

    @Test fun inactiveLightsAreNotDrawn() {
        assertTrue(Telltales.shown(emptySet(), emptySet()).isEmpty())
        val view = ClusterModel.view(state(), emptyMap(), null)
        assertTrue(view.allShown.isEmpty())
    }

    @Test fun lightsWorkedOutFromOtherValues() {
        // 12 V low from the supervisor
        assertTrue(Telltale.LOW_12V in Telltales.active(state(v12mV = 11_500), emptyMap()))
        assertFalse(Telltale.LOW_12V in Telltales.active(state(v12mV = 12_500), emptyMap()))
        // low HV battery
        assertTrue(Telltale.LOW_SOC in Telltales.active(state(), mapOf(CarKeys.SOC to 9.0)))
        assertFalse("no percent a battery has", Telltale.LOW_SOC in Telltales.active(state(), mapOf(CarKeys.SOC to -1.0)))
        assertFalse(Telltale.LOW_SOC in Telltales.active(state(), mapOf(CarKeys.SOC to 40.0)))
        // a soft tire
        assertTrue(Telltale.TPMS in Telltales.active(state(), mapOf(CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_RR to 190.0)))
        assertFalse(Telltale.TPMS in Telltales.active(state(), mapOf(CarKeys.TIRE_FL to 283.0)))
        // a door open counts only while moving
        assertTrue(Telltale.DOOR_OPEN in Telltales.active(state(speedKmh = 20.0), mapOf(CarKeys.DOOR_OPEN to 1.0)))
        assertFalse(Telltale.DOOR_OPEN in Telltales.active(state(speedKmh = 0.0, gear = Gear.P), mapOf(CarKeys.DOOR_OPEN to 1.0)))
        // hazards light both arrows
        assertTrue(Telltales.active(state(), mapOf(CarKeys.TT_HAZARD to 1.0)).containsAll(listOf(Telltale.TURN_LEFT, Telltale.TURN_RIGHT)))
    }
}

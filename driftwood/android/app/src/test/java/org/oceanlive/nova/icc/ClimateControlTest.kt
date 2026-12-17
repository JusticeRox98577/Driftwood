package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.link.Gear

class ClimateControlTest {
    private val sent = mutableListOf<String>()

    private fun bridge(reply: (String) -> String? = { "OK" }) {
        VhalBridge.resetForTest()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; reply(l) }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    @Test fun everyControlIsAKnownHeadUnitCommand() {
        for (c in Control.entries) {
            val p = VhalProps.byName[c.prop]
            assertNotNull(c.prop, p)
            assertTrue(c.prop, VhalBridge.WriteRules.writable(p!!))
        }
        assertTrue(VhalBridge.WriteRules.writable(VhalProps.byName.getValue(ClimateControl.MARKER)))
    }

    @Test fun pressIsMarkerThenControl() {
        assertEquals(listOf("SETI 557843898 1", "SETI 557843872 1"), ClimateControl.commands(Control.FRONT_DEFROST, 1))
        assertEquals(listOf("SETI 557843898 1", "SETI 557843869 4"), ClimateControl.commands(Control.FAN, 4))
    }

    @Test fun valuesAndDemo() {
        assertNull(ClimateControl.check(Control.AC, 1, demo = false))
        assertNotNull(ClimateControl.check(Control.AC, 0, demo = false))       // a toggle is only ever pressed
        assertNotNull(ClimateControl.check(Control.FAN, 0, demo = false))
        assertNotNull(ClimateControl.check(Control.FAN, 8, demo = false))
        assertNull(ClimateControl.check(Control.DRIVER_SEAT_HEAT, 0, demo = false))
        assertNotNull(ClimateControl.check(Control.DRIVER_SEAT_HEAT, 4, demo = false))
        assertNotNull(ClimateControl.check(Control.AC, 1, demo = true))
    }

    @Test fun worksInAnyGearButNotInDemoOrOnTheMainThread() {
        bridge()
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeClimate(Control.AC, 1).isOk)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843868 1"), sent.filter { it.startsWith("SET") })
        sent.clear()
        VhalBridge.demo = { true }
        assertTrue(VhalBridge.writeClimate(Control.AC, 1) is VhalBridge.Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertTrue(VhalBridge.writeClimate(Control.AC, 1) is VhalBridge.Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
    }

    @Test fun stopsWhenTheMarkerFails() {
        bridge { l -> if (l.startsWith("SETI 557843898")) "ERR busy" else "OK" }
        assertTrue(VhalBridge.writeClimate(Control.AC, 1) is VhalBridge.Result.Err)
        assertEquals(listOf("SETI 557843898 1"), sent.filter { it.startsWith("SET") })
    }
}

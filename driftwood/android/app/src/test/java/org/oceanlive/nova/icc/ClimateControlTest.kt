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

    @Test fun temperaturesAreHeadUnitCommandsWithAReadableStatus() {
        for (t in ClimateControl.Temp.entries) {
            val p = VhalProps.byName.getValue(t.prop)
            assertTrue(t.prop, VhalBridge.WriteRules.writable(p))
            assertEquals("F", p.t)
            assertNotNull(t.status, VhalProps.byName[t.status])
        }
        // never one of the any-gear climate controls
        for (t in ClimateControl.Temp.entries) assertNull(t.prop, ClimateControl.of(t.prop))
    }

    @Test fun temperatureStepsAndLimits() {
        fun step(b: Double, d: Int) = ClimateControl.stepTemp(b, d)
        assertEquals(22.0, step(21.5, 1)!!, 0.0)
        assertEquals(21.0, step(21.5, -1)!!, 0.0)
        assertEquals(21.5, step(21.3, 1)!!, 0.0)       // between half degrees: the next one that way
        assertEquals(21.0, step(21.3, -1)!!, 0.0)
        assertNull(step(32.0, 1))                     // never past the ends: nothing to send
        assertNull(step(18.0, -1))
        assertEquals(18.0, step(10.0, 1)!!, 0.0)
        // a reading outside 18..32 (LO / HI) never makes a press go the wrong way
        assertNull(step(16.0, -1))
        assertNull(step(17.5, -1))
        assertNull(step(33.0, 1))
        assertNull(step(35.0, 1))
        assertEquals(18.0, step(16.0, 1)!!, 0.0)
        assertEquals(32.0, step(33.0, -1)!!, 0.0)
        assertNull(step(Double.NaN, 1))
        for (b in listOf(15.0, 16.0, 17.5, 18.0, 18.5, 21.3, 31.5, 32.0, 33.0, 35.0)) {
            step(b, -1)?.let { assertTrue("cooler from $b gave $it", it < b) }
            step(b, 1)?.let { assertTrue("warmer from $b gave $it", it > b) }
        }
        val d = ClimateControl.Temp.DRIVER
        assertNull(ClimateControl.checkTemp(d, 21.5, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, 21.5, demo = true))
        assertNotNull(ClimateControl.checkTemp(d, 21.3, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, 33.0, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, Double.NaN, demo = false))
    }

    @Test fun fanSteps() {
        assertEquals(4, ClimateControl.stepFan(3, 1))
        assertEquals(2, ClimateControl.stepFan(3, -1))
        assertNull(ClimateControl.stepFan(7, 1))          // already fastest: nothing to send
        assertNull(ClimateControl.stepFan(1, -1))         // never off from a button (the fan control takes 1..7)
        assertEquals(1, ClimateControl.stepFan(0, 1))
        assertNull(ClimateControl.stepFan(0, -1))
        assertNull(ClimateControl.stepFan(null, 1))       // not read: nothing sent
    }

    @Test fun temperatureIsParkOnlyThroughTheHeadUnitPath() {
        bridge()
        // driving (or gear unknown): refused, nothing sent
        for (g in listOf(Gear.D, Gear.R, Gear.N, null)) {
            VhalBridge.gear = { g }
            val r = ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5)
            assertTrue("$g", r is VhalBridge.Result.Err && "only in Park" in r.message)
        }
        assertTrue(sent.none { it.startsWith("SET") })
        // Park: one SETF, no climate marker (WriteRules.propCommand)
        VhalBridge.gear = { Gear.P }
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5).isOk)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.PASSENGER, 22.0).isOk)
        assertEquals(listOf("SETF 559941015 21.5", "SETF 559941016 22.0"), sent.filter { it.startsWith("SET") })
        sent.clear()
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 40.0) is VhalBridge.Result.Err)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.3) is VhalBridge.Result.Err)
        VhalBridge.demo = { true }
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5) is VhalBridge.Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5) is VhalBridge.Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
    }
}

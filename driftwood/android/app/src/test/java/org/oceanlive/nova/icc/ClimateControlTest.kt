package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** The car's seat codes run the other way: 4 off, 3 low, 2 middle, 1 high (the owner's car, 2026-12-24). */
    @Test fun seatHeatGoesOutAsTheCarsOwnCode() {
        for ((c, id) in listOf(Control.DRIVER_SEAT_HEAT to 557843836, Control.PASSENGER_SEAT_HEAT to 557843843))
            assertEquals(listOf(4, 3, 2, 1).map { listOf("SETI 557843898 1", "SETI $id $it") }, (0..3).map { ClimateControl.commands(c, it) })
        // the same scale as the status readings shown in Car data
        val shown = LiveCatalog.ALL.first { it.prop == "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS" }
        assertEquals("Off", LiveCatalog.format(shown, "${ClimateControl.seatCode(0)}"))
        for (l in 1..3) assertEquals("Level $l", LiveCatalog.format(shown, "${ClimateControl.seatCode(l)}"))
        // no other control's value is turned round
        assertEquals("SETI 557843869 1", ClimateControl.commands(Control.FAN, 1).last())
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

    /** The rear defrost has a value for on and one for off (seen in the car): a press goes the other way than it is. */
    @Test fun rearDefrostTurnsOffToo() {
        val on = listOf("SETI 557843898 1", "SETI 557843809 1"); val off = listOf("SETI 557843809 2")
        assertEquals(on, ClimateControl.rearDefrostCommands(false))
        assertEquals(on, ClimateControl.rearDefrostCommands(null))
        assertEquals(off, ClimateControl.rearDefrostCommands(true))
        for ((status, want) in listOf("OK 0" to on, "OK 1" to off, "ERR x" to on, "OK 7" to on)) {
            bridge { l -> if (l == "GETI 557842914") status else "OK" }
            sent.clear()
            assertTrue(VhalBridge.writeClimate(Control.REAR_DEFROST, 1).isOk)
            assertEquals(status, want, sent.filter { it.startsWith("SET") })
        }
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
        // a float, sent alone with SETF: never one of the marker-and-int climate controls
        for (t in ClimateControl.Temp.entries) assertNull(t.prop, ClimateControl.of(t.prop))
    }

    /** A car in Denmark sent "21,5" (2027-01-01): Android 8.1 writes Locale.ROOT the way of the car's region, which no test here can show. So no format at all. */
    @Test fun aTemperatureIsSentWithAPointEverywhere() {
        val was = java.util.Locale.getDefault()
        try {
            for (l in listOf("en-DK", "da-DK", "de-DE", "ar-EG", "en-US")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(l))
                for (n in 36..64) assertEquals(l, "${n / 2}.${if (n % 2 == 0) 0 else 5}", ClimateControl.tempText(n / 2.0))
            }
        } finally { java.util.Locale.setDefault(was) }
        val source = java.io.File("src/main/java/org/oceanlive/nova/icc/ClimateControl.kt").readText().substringAfter("fun tempText(").substringBefore("\n")
        assertTrue(source, "format" !in source)
    }

    @Test fun temperatureStepsStayInTheSentRange() {
        fun step(b: Double, d: Int) = ClimateControl.stepTemp(b, d)
        assertEquals(22.0, step(21.5, 1)!!, 0.0)
        assertEquals(21.0, step(21.5, -1)!!, 0.0)
        assertEquals(21.5, step(21.3, 1)!!, 0.0)       // between half degrees: the next one that way
        assertEquals(21.0, step(21.3, -1)!!, 0.0)
        // the ends: only 18..32 is sent (the car's LO 17.5 / HI 32.5 are read, never written until confirmed)
        assertNull(step(32.0, 1)); assertNull(step(18.0, -1))
        assertEquals(32.0, step(31.5, 1)!!, 0.0); assertEquals(18.0, step(18.5, -1)!!, 0.0)
        // never past them: nothing to send
        assertNull(step(32.5, 1)); assertNull(step(33.0, 1)); assertNull(step(35.0, 1))
        assertNull(step(17.5, -1)); assertNull(step(16.0, -1))
        assertNull(step(32.2, 1)); assertNull(step(17.9, -1))
        // from LO or HI back into the range
        assertEquals(18.0, step(16.0, 1)!!, 0.0)
        assertEquals(18.0, step(17.5, 1)!!, 0.0)
        assertEquals(18.0, step(10.0, 1)!!, 0.0)
        assertEquals(32.0, step(32.5, -1)!!, 0.0)
        assertEquals(32.0, step(33.0, -1)!!, 0.0)
        assertNull(step(Double.NaN, 1)); assertNull(step(21.0, 0))
        // direction safety: a press never goes the wrong way, and every step is a value the car accepts
        for (b in listOf(10.0, 15.0, 16.0, 17.5, 18.0, 18.5, 21.3, 31.5, 32.0, 32.5, 33.0, 35.0)) {
            step(b, -1)?.let { assertTrue("cooler from $b gave $it", it < b); assertNull(ClimateControl.checkTemp(ClimateControl.Temp.DRIVER, it, false)) }
            step(b, 1)?.let { assertTrue("warmer from $b gave $it", it > b); assertNull(ClimateControl.checkTemp(ClimateControl.Temp.DRIVER, it, false)) }
        }
        val d = ClimateControl.Temp.DRIVER
        assertNull(ClimateControl.checkTemp(d, 21.5, demo = false))
        assertNull(ClimateControl.checkTemp(d, 18.0, demo = false))
        assertNull(ClimateControl.checkTemp(d, 32.0, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, 17.5, demo = false))        // LO: read only, never sent
        assertNotNull(ClimateControl.checkTemp(d, 32.5, demo = false))        // HI: read only, never sent
        assertNotNull(ClimateControl.checkTemp(d, 21.5, demo = true))
        assertNotNull(ClimateControl.checkTemp(d, 21.3, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, 33.0, demo = false))
        assertNotNull(ClimateControl.checkTemp(d, 16.0, demo = false))        // read as LO, never sent
        assertNotNull(ClimateControl.checkTemp(d, Double.NaN, demo = false))
    }

    @Test fun sendableTemperatures() {
        assertEquals(18.0, ClimateControl.sendableTemp(17.5)!!, 0.0)          // LO goes back as 18
        assertEquals(18.0, ClimateControl.sendableTemp(16.0)!!, 0.0)
        assertEquals(32.0, ClimateControl.sendableTemp(32.5)!!, 0.0)          // HI as 32
        assertEquals(21.5, ClimateControl.sendableTemp(21.4)!!, 0.0)
        assertNull(ClimateControl.sendableTemp(null)); assertNull(ClimateControl.sendableTemp(Double.NaN))
        for (c in listOf(10.0, 17.5, 18.0, 21.3, 32.0, 32.5, 40.0))
            assertNull(ClimateControl.checkTemp(ClimateControl.Temp.DRIVER, ClimateControl.sendableTemp(c)!!, false))
    }

    @Test fun fahrenheitStepsFromLoAndHi() {
        // from LO warmer: 18 (64°F); from HI cooler: 32 (90°F)
        assertEquals(18.0, ClimateControl.stepTempShown(17.5, 1, fahrenheit = true)!!, 0.0)
        assertEquals("64°", ClimateControl.tempDisplay(18.0, true))
        assertEquals(32.0, ClimateControl.stepTempShown(32.5, -1, fahrenheit = true)!!, 0.0)
        assertEquals("90°", ClimateControl.tempDisplay(32.0, true))
        // the wrong way from an end: nothing
        assertNull(ClimateControl.stepTempShown(17.5, -1, fahrenheit = true))
        assertNull(ClimateControl.stepTempShown(32.5, 1, fahrenheit = true))
        assertNull(ClimateControl.stepTempShown(18.0, -1, fahrenheit = false))
    }

    @Test fun loHiReadings() {
        assertTrue(ClimateControl.isHi(32.5)); assertTrue(ClimateControl.isHi(33.0)); assertFalse(ClimateControl.isHi(32.0))
        assertTrue(ClimateControl.isLo(16.0)); assertTrue(ClimateControl.isLo(17.5)); assertFalse(ClimateControl.isLo(18.0))
    }

    @Test fun temperatureShowsInTheCarsUnit() {
        assertEquals("72°", ClimateControl.tempDisplay(22.0, fahrenheit = true))
        assertEquals("68°", ClimateControl.tempDisplay(20.0, fahrenheit = true))
        assertEquals("71°", ClimateControl.tempDisplay(21.5, fahrenheit = true))  // 70.7
        assertEquals("22°", ClimateControl.tempDisplay(22.0, fahrenheit = false))
        assertEquals("21.5°", ClimateControl.tempDisplay(21.5, fahrenheit = false))
        assertEquals("HI", ClimateControl.tempDisplay(32.5, fahrenheit = true))
        assertEquals("HI", ClimateControl.tempDisplay(33.0, fahrenheit = false))
        assertEquals("LO", ClimateControl.tempDisplay(16.0, fahrenheit = false))
        assertEquals("LO", ClimateControl.tempDisplay(17.5, fahrenheit = true))
        assertEquals("--°", ClimateControl.tempDisplay(null, fahrenheit = true))
        // a step always changes what the owner sees in Fahrenheit (half a degree C is about 1 F)
        for (dir in listOf(1, -1)) {
            var c = if (dir > 0) 17.5 else 32.5
            var n = 0
            while (true) {
                val next = ClimateControl.stepTempShown(c, dir, fahrenheit = true) ?: break
                assertTrue("$c -> $next", ClimateControl.tempDisplay(next, true) != ClimateControl.tempDisplay(c, true))
                assertTrue(if (dir > 0) next > c else next < c)
                assertNull(ClimateControl.checkTemp(ClimateControl.Temp.DRIVER, next, false))
                c = next; n++
            }
            assertEquals(if (dir > 0) 32.0 else 18.0, c, 0.0)                 // all the way to the ends sent
            assertTrue(n > 20)
        }
        // in Celsius it is the plain half-degree step
        assertEquals(23.0, ClimateControl.stepTempShown(22.5, 1, fahrenheit = false)!!, 0.0)
        assertEquals(23.5, ClimateControl.stepTempShown(22.5, 1, fahrenheit = true)!!, 0.0)   // 73° -> 74°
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

    @Test fun temperatureWorksInAnyGearButNotInDemoOrOnTheMainThread() {
        bridge()
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.P, null)) {
            VhalBridge.gear = { g }
            assertTrue("$g", ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 22.0).isOk)
        }
        // one SETF each, no climate marker, exactly as tested in the car
        assertEquals(List(5) { "SETF 559941015 22.0" }, sent.filter { it.startsWith("SET") })
        sent.clear()
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.PASSENGER, 32.0).isOk)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 18.0).isOk)
        assertEquals(listOf("SETF 559941016 32.0", "SETF 559941015 18.0"), sent.filter { it.startsWith("SET") })
        sent.clear()
        // the car's LO / HI ends are never sent
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.PASSENGER, 32.5) is VhalBridge.Result.Err)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 17.5) is VhalBridge.Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 40.0) is VhalBridge.Result.Err)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.3) is VhalBridge.Result.Err)
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 16.0) is VhalBridge.Result.Err)
        VhalBridge.demo = { true }
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5) is VhalBridge.Result.Err)
        VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }
        assertTrue(ClimateControl.setTemp(ClimateControl.Temp.DRIVER, 21.5) is VhalBridge.Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
    }

    // ---- airflow mode ----

    @Test fun airflowIsTheConfirmedPropertyAloneWithFiveModes() {
        val a = Control.AIRFLOW
        assertEquals("FISKER_BUS1_ICC_DRVRBLOWMODREQ", a.prop)
        assertEquals(557843899, VhalProps.byName.getValue(a.prop).id)
        assertEquals(1..5, a.values)
        assertFalse(a.toggle)
        assertFalse(a in ClimateControl.TOGGLES)
        // as tested in the car: SETI alone, no marker
        assertEquals(listOf("SETI 557843899 3"), ClimateControl.commands(a, 3))
        assertNull(ClimateControl.check(a, 1, demo = false)); assertNull(ClimateControl.check(a, 5, demo = false))
        assertNotNull(ClimateControl.check(a, 0, demo = false)); assertNotNull(ClimateControl.check(a, 6, demo = false))
        // the untested passenger request is never one of Driftwood's controls
        assertNull(ClimateControl.of("FISKER_BUS1_ICC_PASSBLOWMODREQ"))
        assertTrue(Control.entries.none { it.prop.contains("PASSBLOWMOD") })
        // its readings exist
        assertNotNull(VhalProps.byName[ClimateControl.AIRFLOW_DRIVER_STATUS])
        assertNotNull(VhalProps.byName[ClimateControl.AIRFLOW_PASSENGER_STATUS])
        assertEquals(557842716, VhalProps.byName.getValue(ClimateControl.AIRFLOW_DRIVER_STATUS).id)
        assertEquals(557842717, VhalProps.byName.getValue(ClimateControl.AIRFLOW_PASSENGER_STATUS).id)
    }

    @Test fun airflowCyclesOneToFive() {
        assertEquals(2, ClimateControl.airflowNext(1))
        assertEquals(3, ClimateControl.airflowNext(2))
        assertEquals(4, ClimateControl.airflowNext(3))
        assertEquals(5, ClimateControl.airflowNext(4))
        assertEquals(1, ClimateControl.airflowNext(5))
        assertEquals(1, ClimateControl.airflowNext(null))
        assertEquals(1, ClimateControl.airflowNext(0))
        assertEquals(1, ClimateControl.airflowNext(9))
        assertEquals((1..5).toSet(), generateSequence(1) { ClimateControl.airflowNext(it) }.take(5).toSet())
        assertEquals("Face", ClimateControl.airflowLabel(1))
        assertEquals("Windshield", ClimateControl.airflowLabel(5))
        assertNull(ClimateControl.airflowLabel(7))
    }

    @Test fun airflowWorksInAnyGear() {
        bridge()
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeClimate(Control.AIRFLOW, 4).isOk)
        assertEquals(listOf("SETI 557843899 4"), sent.filter { it.startsWith("SET") })
    }

    /** Quick taps on the temperature: each counts, also those that came while the one before was being sent (seen in the car: five moved it by one). */
    @Test fun quickTapsAddUp() {
        assertEquals(24.5, ClimateControl.stepsTempShown(22.0, +1, 5, false)!!, .0); assertEquals(21.0, ClimateControl.stepsTempShown(22.0, -1, 2, false)!!, .0)
        assertEquals("as far as it goes", 32.0, ClimateControl.stepsTempShown(31.5, +1, 6, false)!!, .0); assertNull(ClimateControl.stepsTempShown(32.0, +1, 3, false))
        fun f(c: Double) = Math.round(c * 9 / 5 + 32)
        for (n in 1..5) { val c = ClimateControl.stepsTempShown(22.0, +1, n, true)!!; assertTrue("$n taps: ${f(c)}", f(c) - f(22.0) >= n) }
        val r = AmpVolume.Roll(8); assertTrue(r.press(1)); repeat(5) { assertFalse(r.press(1)) }; assertEquals(6, r.take()); assertTrue(r.press(-1)); assertEquals(-1, r.take())
    }

    /** Quick taps that were gathered: the end they reach is sent, and only a press at 1 turns the A/C off (2026-12-30). */
    @Test fun quickFanTaps() {
        fun plan(level: Int?, dir: Int, n: Int) = ClimateControl.fanPlan(ClimateControl.fanBase(level, dir, n), dir, true)
        assertEquals(ClimateControl.FanPlan.Send(1), plan(2, -1, 2)); assertEquals(ClimateControl.FanPlan.Send(1), plan(4, -1, 9))
        assertEquals(ClimateControl.FanPlan.Send(7), plan(6, +1, 2)); assertEquals(ClimateControl.FanPlan.Send(5), plan(2, +1, 3))
        assertEquals(ClimateControl.FanPlan.AcOff, plan(1, -1, 1)); assertEquals(ClimateControl.FanPlan.AcOff, plan(1, -1, 3))
        assertTrue(plan(7, +1, 2) is ClimateControl.FanPlan.Shown); assertTrue(plan(null, +1, 2) is ClimateControl.FanPlan.Shown)
        assertEquals(ClimateControl.FanPlan.Send(1), plan(0, +1, 1)); assertEquals(ClimateControl.FanPlan.Send(3), plan(0, +1, 3))
        for (l in 0..7) for (d in listOf(-1, 1)) assertEquals("one press as ever", ClimateControl.fanPlan(l, d, true), plan(l, d, 1))
    }
}

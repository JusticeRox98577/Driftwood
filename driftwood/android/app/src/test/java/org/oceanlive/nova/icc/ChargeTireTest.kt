package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ChargeTire.Outcome
import org.oceanlive.nova.icc.ChargeTire.Step
import org.oceanlive.nova.icc.ChargeTire.Target
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear

class ChargeTireTest {
    private fun prop(n: String) = VhalProps.byName.getValue(n)

    @Test fun statusIsReadAsIntOrFloat() {
        assertEquals(16, ChargeTire.parseStatus(Result.Ok("16")))
        assertEquals(16, ChargeTire.parseStatus(Result.Ok("16.0")))
        assertEquals(16, ChargeTire.parseStatus(Result.Ok(" 15.6 ")))
        assertEquals(80, ChargeTire.parseStatus(Result.Ok("80")))
        assertNull(ChargeTire.parseStatus(Result.Ok(null)))
        assertNull(ChargeTire.parseStatus(Result.Ok("NaN")))
        assertNull(ChargeTire.parseStatus(Result.Ok("abc")))
        assertNull(ChargeTire.parseStatus(Result.Err("bridge not available")))
        assertNull(ChargeTire.parseStatus(null))
    }

    @Test fun rateMovesOneAmpWithin6To48() {
        assertEquals(Step.Go(16, 17), ChargeTire.plan(Target.RATE, 16, 1))
        assertEquals(Step.Go(16, 15), ChargeTire.plan(Target.RATE, 16, -1))
        assertEquals(Step.Go(16, 17), ChargeTire.plan(Target.RATE, 16, 5))      // one step, whatever the size
        assertEquals(Step.AtEnd(48), ChargeTire.plan(Target.RATE, 48, 1))
        assertEquals(Step.AtEnd(6), ChargeTire.plan(Target.RATE, 6, -1))
        assertEquals(Step.Go(48, 47), ChargeTire.plan(Target.RATE, 48, -1))
        assertEquals(Step.AtEnd(20), ChargeTire.plan(Target.RATE, 20, 0))
        // a reported value outside the range: nothing is changed (it couldn't be written back)
        assertEquals(Step.Unsupported(64), ChargeTire.plan(Target.RATE, 64, -1))
        assertEquals(Step.Unsupported(0), ChargeTire.plan(Target.RATE, 0, 1))
        assertEquals(Step.NotRead, ChargeTire.plan(Target.RATE, null, 1))
    }

    @Test fun limitMovesFivePercentWithin50To100() {
        assertEquals(Step.Go(80, 85), ChargeTire.plan(Target.LIMIT, 80, 1))
        assertEquals(Step.Go(80, 75), ChargeTire.plan(Target.LIMIT, 80, -1))
        assertEquals(Step.AtEnd(100), ChargeTire.plan(Target.LIMIT, 100, 1))
        assertEquals(Step.AtEnd(50), ChargeTire.plan(Target.LIMIT, 50, -1))
        assertEquals(Step.Unsupported(82), ChargeTire.plan(Target.LIMIT, 82, 1))   // off the 5 % grid
        assertEquals(Step.Unsupported(40), ChargeTire.plan(Target.LIMIT, 40, 1))
        assertEquals(Step.NotRead, ChargeTire.plan(Target.LIMIT, null, -1))
        // every planned value is one WriteRules allows
        for (c in 0..110) for (d in listOf(-1, 1)) {
            val s = ChargeTire.plan(Target.LIMIT, c, d) as? Step.Go ?: continue
            assertNull(WriteRules.checkProp(prop(Target.LIMIT.setProp), s.to.toString(), Gear.P))
            assertNull(WriteRules.checkProp(prop(Target.LIMIT.setProp), s.from.toString(), Gear.P))   // and the restore
        }
        for (c in 0..110) for (d in listOf(-1, 1)) {
            val s = ChargeTire.plan(Target.RATE, c, d) as? Step.Go ?: continue
            assertNull(WriteRules.checkProp(prop(Target.RATE.setProp), s.to.toString(), Gear.P))
            assertNull(WriteRules.checkProp(prop(Target.RATE.setProp), s.from.toString(), Gear.P))
        }
    }

    @Test fun followedWhenAnySampleMatches() {
        assertTrue(ChargeTire.followed(17, listOf(16, null, 17)))
        assertFalse(ChargeTire.followed(17, listOf(16, 16, null)))
        assertFalse(ChargeTire.followed(17, emptyList()))
    }

    @Test fun disabledReasons() {
        assertEquals("not read", ChargeTire.disabledWhy(null, parked = true, demo = false))
        assertEquals("Not in Demo", ChargeTire.disabledWhy(16, parked = true, demo = true))
        assertEquals("Park to change", ChargeTire.disabledWhy(16, parked = false, demo = false))
        assertNull(ChargeTire.disabledWhy(16, parked = true, demo = false))
    }

    @Test fun texts() {
        assertEquals("Charge rate not confirmed on this car yet", ChargeTire.outcomeText(Target.RATE, Outcome.NotConfirmed(16, 17, true)))
        assertTrue(ChargeTire.outcomeText(Target.RATE, Outcome.NotConfirmed(16, 17, false)).contains("Couldn't put back 16 A"))
        assertEquals("Charge limit set to 85 %", ChargeTire.outcomeText(Target.LIMIT, Outcome.Confirmed(85)))
        assertEquals("Only in Park", ChargeTire.outcomeText(Target.LIMIT, Outcome.Refused("Only in Park")))
        assertEquals("not read", ChargeTire.statusText(Target.RATE, null))
        assertEquals("16 A", ChargeTire.statusText(Target.RATE, 16))
        assertEquals("not read", ChargeTire.stepText(Target.RATE, Step.NotRead))
        assertNull(ChargeTire.stepText(Target.RATE, Step.Go(1, 2)))
        assertTrue(ChargeTire.stepText(Target.LIMIT, Step.Unsupported(82))!!.contains("5 % steps"))
        assertEquals("Calibration started", ChargeTire.tpmsText(true))
        assertEquals("The car didn't confirm the reset (not confirmed on this car yet)", ChargeTire.tpmsText(false))
        assertEquals("Set all four tires to the pressure on the door sticker first. The car relearns while you drive.",
            ChargeTire.TPMS_CONFIRM_TEXT)
        assertEquals("not read", ChargeTire.lampText(null))
        assertEquals("Off", ChargeTire.lampText(0))
        assertEquals("On (1)", ChargeTire.lampText(1))
        assertEquals("code 2", ChargeTire.calText(2))
    }

    @Test fun pulseIsOneThenZero() {
        val p = ChargeTire.pulsePlan()
        assertEquals(listOf(1, 0), p.map { it.value })
        assertEquals(ChargeTire.TPMS_PULSE_MS, p[0].holdMs)
        assertEquals(1_000L, ChargeTire.TPMS_PULSE_MS)
    }

    @Test fun calibrationStartsOnlyOnAReadChange() {
        assertTrue(ChargeTire.calibrationStarted(listOf(0, 0), listOf(listOf(0, 0), listOf(1, 0))))
        assertTrue(ChargeTire.calibrationStarted(listOf(0, 3), listOf(listOf(0, 4))))
        assertFalse(ChargeTire.calibrationStarted(listOf(0, 0), listOf(listOf(0, 0), listOf(null, null))))
        assertFalse(ChargeTire.calibrationStarted(listOf(null, null), listOf(listOf(1, 1))))     // never read before
        assertFalse(ChargeTire.calibrationStarted(listOf(0, 0), emptyList()))
    }

    // ---- WriteRules ----

    @Test fun writeRulesTakeOnlyTheExactValuesInPark() {
        val rate = prop(WriteRules.CHARGE_RATE_SET)
        val limit = prop(WriteRules.CHARGE_LIMIT_SET)
        val tpms = prop(WriteRules.TPMS_RESET)
        assertEquals(557843916, rate.id)
        assertEquals(557843918, limit.id)
        assertEquals(557843829, tpms.id)
        for (p in listOf(rate, limit, tpms)) assertTrue(p.name, WriteRules.writable(p))
        for (v in 0..200) {
            assertEquals("rate $v", v in 6..48, WriteRules.checkProp(rate, "$v", Gear.P) == null)
            assertEquals("limit $v", v in 50..100 && v % 5 == 0, WriteRules.checkProp(limit, "$v", Gear.P) == null)
            assertEquals("tpms $v", v == 0 || v == 1, WriteRules.checkProp(tpms, "$v", Gear.P) == null)
        }
        // Park only (unknown is not Park), except the release 0 and a pending charge write-back
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
            assertNotNull(WriteRules.checkProp(rate, "16", g))
            assertNotNull(WriteRules.checkProp(limit, "80", g))
            assertNotNull(WriteRules.checkProp(tpms, "1", g))
            assertNull("$g", WriteRules.checkProp(tpms, "0", g))
            assertNotNull(WriteRules.checkProp(tpms, "1", g, restore = "1"))
        }
        assertNotNull(WriteRules.checkProp(limit, "80.5", Gear.P))
        assertNotNull(WriteRules.checkProp(rate, "-1", Gear.P))
    }

    @Test fun aPendingChargeWriteBackIsAllowedInAnyGearButNothingElse() {
        val rate = prop(WriteRules.CHARGE_RATE_SET)
        val limit = prop(WriteRules.CHARGE_LIMIT_SET)
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
            assertNull("$g", WriteRules.checkProp(limit, "80", g, restore = "80"))
            assertNull("$g", WriteRules.checkProp(rate, "16", g, restore = "16"))
            // only that exact value
            assertNotNull(WriteRules.checkProp(limit, "85", g, restore = "80"))
            assertNotNull(WriteRules.checkProp(rate, "17", g, restore = "16"))
            // and still only allowed values (a pending value outside the rule doesn't widen it)
            assertNotNull(WriteRules.checkProp(limit, "81", g, restore = "81"))
            assertNotNull(WriteRules.checkProp(rate, "60", g, restore = "60"))
            // other head-unit commands never get it
            assertNotNull(WriteRules.checkProp(prop("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1", g, restore = "1"))
        }
    }

    @Test fun readableStatusesAreInVhalPropsAndForbiddenOnesAreNot() {
        // readable: the charge limit status and the power limit
        assertEquals(557847180, VhalProps.byName[ChargeTire.LIMIT_STATUS]?.id)
        assertEquals(557847438, VhalProps.byName[ChargeTire.POWER_LIMIT]?.id)
        // forbidden-classified (VCU / ESP): never added to the readable list, so never asked for
        for (n in listOf(ChargeTire.RATE_STATUS, ChargeTire.TPMS_CAL, ChargeTire.TPMS_CAL_PREV) + ChargeTire.TPMS_LAMPS.map { it.second }) {
            assertNull(n, VhalProps.byName[n])
            assertNull(n, VhalProps.adasViewByName[n])
        }
        for (id in listOf(557843206, 557843118, 557843119, 557843120, 557843121, 557843122, 557843123))
            assertFalse("$id", VhalBridge.readable(id))
    }
}

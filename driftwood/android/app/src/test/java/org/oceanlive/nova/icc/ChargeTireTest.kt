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

    @Test fun rateIsThreeCodesForEightSixteenAndThirtyTwoAmps() {
        assertEquals(listOf(1, 2, 3), ChargeTire.Rate.entries.map { it.code })
        assertEquals(listOf("8 A", "16 A", "32 A"), ChargeTire.Rate.entries.map { it.label })
        assertEquals(ChargeTire.Rate.A16, ChargeTire.Rate.ofCode(2))
        assertNull(ChargeTire.Rate.ofCode(0))
        assertNull(ChargeTire.Rate.ofCode(16))
        // every code the screen sends is one WriteRules allows in Park
        for (r in ChargeTire.Rate.entries) assertNull(WriteRules.checkProp(prop(WriteRules.CHARGE_RATE_SET), "${r.code}", Gear.P))
    }

    @Test fun anOldSavedAmpsValueBecomesTheNearestCode() {
        assertEquals(1, ChargeTire.migrateRatePref(1))
        assertEquals(2, ChargeTire.migrateRatePref(2))
        assertEquals(3, ChargeTire.migrateRatePref(3))
        assertEquals(1, ChargeTire.migrateRatePref(6))
        assertEquals(1, ChargeTire.migrateRatePref(8))
        assertEquals(1, ChargeTire.migrateRatePref(12))      // a tie goes to the lower rate
        assertEquals(2, ChargeTire.migrateRatePref(16))
        assertEquals(2, ChargeTire.migrateRatePref(24))
        assertEquals(3, ChargeTire.migrateRatePref(25))
        assertEquals(3, ChargeTire.migrateRatePref(32))
        assertEquals(3, ChargeTire.migrateRatePref(48))
        assertNull(ChargeTire.migrateRatePref(0))
        assertNull(ChargeTire.migrateRatePref(-5))
        assertNull(ChargeTire.migrateRatePref(null))
        for (v in -10..200) ChargeTire.migrateRatePref(v)?.let { assertTrue("$v", it in WriteRules.CHARGE_RATE_RANGE) }
    }

    @Test fun rateTexts() {
        assertEquals("Not in Demo", ChargeTire.rateDisabledWhy(parked = true, demo = true))
        assertEquals("Park to change", ChargeTire.rateDisabledWhy(parked = false, demo = false))
        assertNull(ChargeTire.rateDisabledWhy(parked = true, demo = false))
        assertEquals("Charge rate set to 16 A (not confirmed on this car yet)",
            ChargeTire.rateOutcomeText(ChargeTire.RateOutcome.Set(ChargeTire.Rate.A16, null, null)))
        assertEquals("Charge rate set to 16 A (not confirmed on this car yet). Charging power 5.6 kW → 2.7 kW",
            ChargeTire.rateOutcomeText(ChargeTire.RateOutcome.Set(ChargeTire.Rate.A16, 5.6, 2.7)))
        assertEquals("Only in Park", ChargeTire.rateOutcomeText(ChargeTire.RateOutcome.Refused("Only in Park")))
        assertNull(ChargeTire.rateHint(ChargeTire.Rate.A16, null, 2.0))
        assertNull(ChargeTire.rateHint(ChargeTire.Rate.A16, -1.5, 2.0))       // plugged in but stopped: not charging
        assertEquals("Charge rate 16 A: charging power 5.6 kW before, 2.7 kW after (a hint; the rate status isn't read)",
            ChargeTire.rateHint(ChargeTire.Rate.A16, 5.6, 2.7))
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
        assertEquals("Charge limit not confirmed on this car yet", ChargeTire.outcomeText(Target.LIMIT, Outcome.NotConfirmed(80, 85, true)))
        assertTrue(ChargeTire.outcomeText(Target.LIMIT, Outcome.NotConfirmed(80, 85, false)).contains("Couldn't put back 80 %"))
        assertEquals("Charge limit set to 85 %", ChargeTire.outcomeText(Target.LIMIT, Outcome.Confirmed(85)))
        assertEquals("Only in Park", ChargeTire.outcomeText(Target.LIMIT, Outcome.Refused("Only in Park")))
        assertEquals("not read", ChargeTire.statusText(Target.LIMIT, null))
        assertEquals("80 %", ChargeTire.statusText(Target.LIMIT, 80))
        assertEquals("not read", ChargeTire.stepText(Target.LIMIT, Step.NotRead))
        assertNull(ChargeTire.stepText(Target.LIMIT, Step.Go(80, 85)))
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
            assertEquals("rate $v", v in 1..3, WriteRules.checkProp(rate, "$v", Gear.P) == null)   // codes only, never 0
            assertEquals("limit $v", v in 50..100 && v % 5 == 0, WriteRules.checkProp(limit, "$v", Gear.P) == null)
            assertEquals("tpms $v", v == 0 || v == 1, WriteRules.checkProp(tpms, "$v", Gear.P) == null)
        }
        // Park only (unknown is not Park), except the release 0 and a pending charge write-back
        for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
            assertNotNull(WriteRules.checkProp(rate, "2", g))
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
            // the rate is never written back (its status isn't read), so it gets no write-back outside Park
            assertNotNull("$g", WriteRules.checkProp(rate, "2", g, restore = "2"))
            assertNotNull("$g", WriteRules.checkProp(rate, "16", g, restore = "16"))
            // only that exact value
            assertNotNull(WriteRules.checkProp(limit, "85", g, restore = "80"))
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
        // once forbidden-classified (VCU / ESP), now in the owner-approved read-only tier: readable, never written
        for (n in listOf(ChargeTire.RATE_STATUS, ChargeTire.TPMS_CAL, ChargeTire.TPMS_CAL_PREV) + ChargeTire.TPMS_LAMPS.map { it.second }) {
            val p = VhalProps.byName.getValue(n)
            assertEquals(n, "read-only", p.category)
            assertTrue(n, p.id in VhalProps.READ_ONLY_IDS)
            assertFalse(n, WriteRules.writable(p))
            assertNull(n, VhalProps.adasViewByName[n])
        }
        for (id in listOf(557843206, 557843118, 557843119, 557843120, 557843121, 557843122, 557843123)) {
            assertTrue("$id", VhalBridge.readable(id))
            assertTrue("$id", id in VhalProps.READ_ONLY_IDS)
        }
    }
}

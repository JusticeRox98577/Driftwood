package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ChargeStartStop.Action
import org.oceanlive.nova.icc.ChargeStartStop.Outcome
import org.oceanlive.nova.icc.ChargeStartStop.State
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.QsInputs
import org.oceanlive.nova.ui.QsTileId
import org.oceanlive.nova.ui.QsTiles

class ChargeStartStopTest {
    private fun st(kw: Double?, cable: Int? = 2, status: Int? = 2, lamp: Int? = 3) = State(kw, cable, status, lamp)
    private fun prop(n: String) = VhalProps.byName.getValue(n)

    @Test fun theSignalsAreTheCatalogOnesAndReadable() {
        assertEquals(557843913, prop(WriteRules.CHARGE_STOP_BTN).id)
        assertEquals(557843919, prop(WriteRules.CHARGE_START_BTN).id)
        assertEquals(559944444, prop(ChargeStartStop.POWER).id)
        assertEquals(557847179, prop(ChargeStartStop.STATUS).id)
        assertEquals(557843253, prop(ChargeStartStop.LAMP).id)
        for (n in listOf(ChargeStartStop.POWER, ChargeStartStop.CABLE, ChargeStartStop.STATUS, ChargeStartStop.LAMP)) {
            assertTrue(n, VhalBridge.readable(prop(n)))
            assertNotNull(n, VhalBridge.readCommand(prop(n), 0))
        }
        assertEquals("GETF 559944444", VhalBridge.readCommand(prop(ChargeStartStop.POWER), 0))
    }

    @Test fun parseNumberTakesIntsAndFloatsOnly() {
        assertEquals(7.25, ChargeStartStop.parseNumber(VhalBridge.Result.Ok("7.25"))!!, 1e-9)
        assertEquals(-3.0, ChargeStartStop.parseNumber(VhalBridge.Result.Ok("-3"))!!, 1e-9)
        assertNull(ChargeStartStop.parseNumber(VhalBridge.Result.Ok(null)))
        assertNull(ChargeStartStop.parseNumber(VhalBridge.Result.Ok("NaN")))
        assertNull(ChargeStartStop.parseNumber(VhalBridge.Result.Ok("abc")))
        assertNull(ChargeStartStop.parseNumber(VhalBridge.Result.Err("x")))
        assertNull(ChargeStartStop.parseNumber(null))
    }

    // ---- which button shows ----

    @Test fun stopShowsOnlyWhilePowerFlowsIntoTheBattery() {
        assertEquals(Action.STOP, ChargeStartStop.button(st(7.2)))
        assertEquals(Action.START, ChargeStartStop.button(st(-7.2)))              // signed: out of the battery isn't charging
        assertEquals(Action.START, ChargeStartStop.button(st(-1.5)))              // plugged in but stopped
        assertEquals(Action.STOP, ChargeStartStop.button(st(1.0)))
        assertEquals(Action.STOP, ChargeStartStop.button(st(7.2, cable = null)))  // cable not read: Stop is the safe way
        assertEquals(Action.STOP, ChargeStartStop.button(st(7.2, cable = 0)))     // 0 is the AC gun on a DC charger (seen 2026-12-20); Park-only, so never regen
        assertNull(ChargeStartStop.button(st(7.2, cable = 1)))                    // 1 is not plugged in either
        assertNull(ChargeStartStop.button(st(-7.2, cable = 0)))                   // driving
    }

    @Test fun startShowsPluggedInAndNotCharging() {
        assertEquals(Action.START, ChargeStartStop.button(st(0.0)))
        assertEquals(Action.START, ChargeStartStop.button(st(0.9, cable = 2)))
        assertNull(ChargeStartStop.button(st(0.0, cable = 0)))      // not plugged in
        assertNull(ChargeStartStop.button(st(0.0, cable = 1)))      // 1: not fully connected
        assertNull(ChargeStartStop.button(st(0.0, cable = 3)))      // only 2 is plugged in
        assertNull(ChargeStartStop.button(st(0.0, cable = null)))   // cable not read
        assertNull(ChargeStartStop.button(st(null)))                // power not read: neither
        assertNull(ChargeStartStop.button(st(null, cable = null)))
    }

    @Test fun parkOnlyUnknownGearIsNotPark() {
        assertNull(ChargeStartStop.disabledWhy(parked = true, demo = false))
        assertEquals("Park to use", ChargeStartStop.disabledWhy(parked = false, demo = false))
        assertEquals("Not in Demo", ChargeStartStop.disabledWhy(parked = true, demo = true))
    }

    @Test fun theStopTileShowsOnlyWhileChargingInPark() {
        assertTrue(ChargeStartStop.showStopTile(st(7.0), parked = true, demo = false))
        assertFalse(ChargeStartStop.showStopTile(st(7.0), parked = false, demo = false))
        assertFalse(ChargeStartStop.showStopTile(st(7.0), parked = true, demo = true))
        assertFalse(ChargeStartStop.showStopTile(st(0.0), parked = true, demo = false))
        assertFalse(ChargeStartStop.showStopTile(st(null), parked = true, demo = false))
        assertFalse(ChargeStartStop.showStopTile(null, parked = true, demo = false))
    }

    @Test fun theQuickSettingsTileIsFirstAndOnlyWhenAsked() {
        assertTrue(QsTiles.build(QsInputs()).none { it.id == QsTileId.STOP_CHARGING })
        val t = QsTiles.build(QsInputs(stopCharging = "Charging, 7.2 kW"))
        assertEquals(QsTileId.STOP_CHARGING, t.first().id)
        assertEquals("Stop charging", t.first().label)
        assertEquals("Charging, 7.2 kW", t.first().state)
        assertEquals(1, t.count { it.id == QsTileId.STOP_CHARGING })
    }

    @Test fun aPressMustFitTheState() {
        assertNull(ChargeStartStop.notApplicable(Action.STOP, st(7.0)))
        assertNull(ChargeStartStop.notApplicable(Action.START, st(0.0)))
        assertEquals("The car isn't charging", ChargeStartStop.notApplicable(Action.STOP, st(0.0)))
        assertEquals("The car is already charging", ChargeStartStop.notApplicable(Action.START, st(7.0)))
        assertEquals("The car isn't plugged in", ChargeStartStop.notApplicable(Action.START, st(0.0, cable = 0)))
        assertEquals("The car isn't plugged in", ChargeStartStop.notApplicable(Action.START, st(0.0, cable = 1)))
        assertEquals("Charge cable not read", ChargeStartStop.notApplicable(Action.START, st(0.0, cable = null)))
        assertNull(ChargeStartStop.notApplicable(Action.STOP, st(7.0, cable = null)))    // Stop still allowed
        assertEquals("The car isn't charging", ChargeStartStop.notApplicable(Action.STOP, st(-1.5)))
        assertEquals("Charging power not read", ChargeStartStop.notApplicable(Action.STOP, st(null)))
    }

    // ---- the press ----

    @Test fun thePressIsOneThenZero() {
        val plan = ChargeStartStop.pulsePlan()
        assertEquals(listOf(1, 0), plan.map { it.value })
        assertEquals(ChargeStartStop.PRESS_HOLD_MS, plan[0].holdMs)
        assertEquals(0, plan.last().value)
    }

    // ---- verification ----

    @Test fun stopIsConfirmedWhenPowerFallsToAboutZero() {
        val before = st(7.0, status = 2)
        assertTrue(ChargeStartStop.followed(Action.STOP, before, st(0.0, status = 2)))
        assertTrue(ChargeStartStop.followed(Action.STOP, before, st(-0.3, status = 2)))
        assertTrue(ChargeStartStop.followed(Action.STOP, before, st(-1.5, status = 2)))        // negatives count as stopped
        assertTrue(ChargeStartStop.followed(Action.STOP, before, st(0.4, status = 2)))
        assertFalse(ChargeStartStop.followed(Action.STOP, before, st(6.8, status = 2)))
        assertFalse(ChargeStartStop.followed(Action.STOP, before, st(0.8, status = 2)))        // low, state unchanged
        assertFalse(ChargeStartStop.followed(Action.STOP, before, st(null, status = 1)))       // power not read
    }

    @Test fun stopIsConfirmedByAStateChangeOnlyWithoutChargingPower() {
        val before = st(7.0, status = 2)
        assertTrue(ChargeStartStop.followed(Action.STOP, before, st(0.8, status = 1)))
        assertFalse(ChargeStartStop.followed(Action.STOP, before, st(6.0, status = 1)))        // still charging
        assertFalse(ChargeStartStop.followed(Action.STOP, st(7.0, status = null), st(0.8, status = 1)))
        assertFalse(ChargeStartStop.followed(Action.STOP, before, st(0.8, status = null)))
    }

    @Test fun startIsConfirmedWhenPowerRises() {
        val before = st(0.0, status = 1)
        assertTrue(ChargeStartStop.followed(Action.START, before, st(3.5)))
        assertFalse(ChargeStartStop.followed(Action.START, before, st(-3.5)))                  // out of the battery
        assertTrue(ChargeStartStop.followed(Action.START, before, st(1.0)))
        assertFalse(ChargeStartStop.followed(Action.START, before, st(0.9)))
        assertFalse(ChargeStartStop.followed(Action.START, before, st(0.4, status = 2)))       // a state change isn't enough
        assertFalse(ChargeStartStop.followed(Action.START, before, st(null)))
        assertTrue(ChargeStartStop.confirmed(Action.START, before, listOf(st(0.0), st(null), st(7.0))))
        assertFalse(ChargeStartStop.confirmed(Action.START, before, emptyList()))
    }

    @Test fun codesSeenKeepsTheOrderWithoutRepeats() {
        assertEquals(listOf(2, 1, 4), ChargeStartStop.codesSeen(listOf(st(1.0, status = 2), st(1.0, status = 2),
            st(0.0, status = 1), st(0.0, status = 4), st(0.0, status = 4))))
        assertEquals(listOf(2, null, 2), ChargeStartStop.codesSeen(listOf(st(1.0, status = 2), st(1.0, status = null), st(1.0, status = 2))))
        assertEquals(emptyList<Int?>(), ChargeStartStop.codesSeen(emptyList()))
    }

    @Test fun texts() {
        assertEquals("Charging stopped", ChargeStartStop.outcomeText(Action.STOP, Outcome.Sent(true, true, 2, listOf(1))))
        assertEquals("The car didn't stop charging (not confirmed on this car yet)",
            ChargeStartStop.outcomeText(Action.STOP, Outcome.Sent(false, true, 2, listOf(2))))
        assertEquals("Charging started", ChargeStartStop.outcomeText(Action.START, Outcome.Sent(true, true, 1, listOf(2))))
        assertEquals("The car didn't start charging (not confirmed on this car yet)",
            ChargeStartStop.outcomeText(Action.START, Outcome.Sent(false, true, 1, listOf(1))))
        assertTrue(ChargeStartStop.outcomeText(Action.STOP, Outcome.Sent(true, false, 2, listOf(1))).endsWith("check the car"))
        assertEquals("Only in Park", ChargeStartStop.outcomeText(Action.STOP, Outcome.Refused("Only in Park")))
        assertTrue(ChargeStartStop.outcomeText(Action.START, Outcome.WriteFailed("x", released = false)).endsWith("check the car"))
        assertEquals("Charging, 7.2 kW", ChargeStartStop.stateText(st(7.2)))
        assertEquals("Plugged in, not charging", ChargeStartStop.stateText(st(-1.5)))
        assertEquals("Not plugged in", ChargeStartStop.stateText(st(0.0, cable = 1)))
        assertEquals("Plugged in, not charging", ChargeStartStop.stateText(st(0.0)))
        assertEquals("Not plugged in", ChargeStartStop.stateText(st(0.0, cable = 0)))
        assertEquals("Charging power not read", ChargeStartStop.stateText(st(null)))
    }

    // ---- WriteRules ----

    @Test fun writeRulesTakeOnlyZeroAndOneInParkAndTheReleaseAnywhere() {
        for (n in listOf(WriteRules.CHARGE_STOP_BTN, WriteRules.CHARGE_START_BTN)) {
            val p = prop(n)
            assertTrue(n, WriteRules.writable(p))
            for (v in 0..300) assertEquals("$n $v", v == 0 || v == 1, WriteRules.checkProp(p, "$v", Gear.P) == null)
            assertNotNull(WriteRules.checkProp(p, "1.5", Gear.P))
            assertNotNull(WriteRules.checkProp(p, "-1", Gear.P))
            for (g in listOf(null, Gear.UNKNOWN, Gear.D, Gear.R, Gear.N)) {
                assertNotNull("$n $g", WriteRules.checkProp(p, "1", g))
                assertNull("$n $g", WriteRules.checkProp(p, "0", g))
                assertNotNull("$n $g", WriteRules.checkProp(p, "2", g))
                assertNotNull("$n $g", WriteRules.checkProp(p, "1", g, restore = "1"))
            }
            assertEquals("SETI ${p.id} 1", WriteRules.propCommand(p, WriteRules.value(p, "1")!!))
        }
    }

    @Test fun dcFastChargingWithTheAcGunReadingZero() {
        // seen 2026-12-20: DC fast charging at 35 kW, VCU_CHRGGUNSTRT 0, the connection lamp 1, VCU_CHRGSTS 3
        val dc = ChargeStartStop.State(35.0, 0, 3, 0, connectLamp = 1)
        assertTrue(ChargeStartStop.charging(dc))
        assertEquals(ChargeStartStop.Action.STOP, ChargeStartStop.button(dc))
        assertTrue(ChargeStartStop.pluggedIn(dc))
        // stopped on the DC charger: Start
        assertEquals(ChargeStartStop.Action.START, ChargeStartStop.button(dc.copy(powerKw = -1.5)))
        // the AC gun 0 alone isn't "unplugged": power flowing still shows Stop
        assertTrue(ChargeStartStop.charging(ChargeStartStop.State(35.0, 0, null, null)))
        // the AC gun 1 and no lamp: unplugged
        assertTrue(ChargeStartStop.unplugged(ChargeStartStop.State(0.0, 1, null, null, connectLamp = 0)))
    }
}

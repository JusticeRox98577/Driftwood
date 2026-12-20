package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ChargeStartStop.State
import org.oceanlive.nova.ui.BatteryCharging.Kind

class BatteryChargingTest {
    private fun st(kw: Double?, cable: Int?, lamp: Int? = null) = State(kw, cable, null, null, lamp)

    @Test fun kinds() {
        assertEquals(Kind.NO_BRIDGE, BatteryCharging.kind(false, st(5.0, 2)))
        assertEquals(Kind.CHECKING, BatteryCharging.kind(null, null))
        assertEquals(Kind.CHECKING, BatteryCharging.kind(true, null))
        assertEquals(Kind.CHARGING, BatteryCharging.kind(true, st(5.5, 2)))
        // a cable not read still counts as charging when power flows in (ChargeStartStop's rule)
        assertEquals(Kind.CHARGING, BatteryCharging.kind(true, st(5.5, null)))
        // negative power is never charging
        assertEquals(Kind.PLUGGED_IN, BatteryCharging.kind(true, st(-1.4, 2)))
        assertEquals(Kind.PLUGGED_IN, BatteryCharging.kind(true, st(0.6, 2)))
        assertEquals(Kind.NOT_PLUGGED_IN, BatteryCharging.kind(true, st(-0.3, 1)))
        assertEquals(Kind.NOT_PLUGGED_IN, BatteryCharging.kind(true, st(0.0, 0)))
        assertEquals(Kind.NOT_READ, BatteryCharging.kind(true, st(null, null)))
    }

    @Test fun dcConnectionLamp() {
        // DC fast charger: the AC gun reads 0, the connection lamp is lit
        assertEquals(Kind.CHARGING, BatteryCharging.kind(true, st(80.0, 0, 1)))
        assertEquals(Kind.PLUGGED_IN, BatteryCharging.kind(true, st(-1.0, 0, 1)))
        // the AC gun reads 1 (unplugged) but power flows and the lamp is lit: still charging
        assertEquals(Kind.CHARGING, BatteryCharging.kind(true, st(50.0, 1, 1)))
        // AC gun 1 and the lamp off: known unplugged, so not charging even with power
        assertEquals(Kind.NOT_PLUGGED_IN, BatteryCharging.kind(true, st(5.0, 1, 0)))
        assertEquals(Kind.NOT_PLUGGED_IN, BatteryCharging.kind(true, st(null, null, 0)))
    }

    @Test fun stateText() {
        assertEquals("Charging", BatteryCharging.stateText(Kind.CHARGING, st(5.0, 2)))
        assertEquals("Plugged in, not charging", BatteryCharging.stateText(Kind.PLUGGED_IN, st(-1.0, 2)))
        assertEquals("Plugged in (charging power not read)", BatteryCharging.stateText(Kind.PLUGGED_IN, st(null, 2)))
        assertEquals("Not plugged in", BatteryCharging.stateText(Kind.NOT_PLUGGED_IN, st(0.0, 1)))
        assertEquals("Needs the vehicle-data bridge", BatteryCharging.stateText(Kind.NO_BRIDGE, null))
        assertEquals("Checking…", BatteryCharging.stateText(Kind.CHECKING, null))
        assertEquals("Charging state not read", BatteryCharging.stateText(Kind.NOT_READ, st(null, null)))
    }

    @Test fun openWhilePluggedInOrCharging() {
        assertTrue(BatteryCharging.open(Kind.CHARGING))
        assertTrue(BatteryCharging.open(Kind.PLUGGED_IN))
        for (k in listOf(Kind.NOT_PLUGGED_IN, Kind.NO_BRIDGE, Kind.CHECKING, Kind.NOT_READ)) assertFalse(BatteryCharging.open(k))
    }

    @Test fun figures() {
        assertEquals("+5.2 kW", BatteryCharging.powerText(5.24))
        assertEquals("−1.4 kW", BatteryCharging.powerText(-1.4))
        assertEquals("0.0 kW", BatteryCharging.powerText(0.01))
        assertEquals("–", BatteryCharging.powerText(null))
        assertEquals("72%", BatteryCharging.socText(71.6))
        assertEquals("310 km", BatteryCharging.rangeText(310.2, true))
        assertEquals("193 mi", BatteryCharging.rangeText(310.0, false))
        assertEquals("–", BatteryCharging.rangeText(null, true))
        assertEquals("80 %", BatteryCharging.limitText(80))
        assertNull(BatteryCharging.limitText(null))
    }

    @Test fun timeLeftOnlyWhileCharging() {
        assertEquals("1 h 20 min to the limit · 2 h 5 min to full (unconfirmed)", BatteryCharging.timeText(Kind.CHARGING, 80.0, 125.0))
        assertEquals("40 min to full (unconfirmed)", BatteryCharging.timeText(Kind.CHARGING, null, 40.0))
        assertNull(BatteryCharging.timeText(Kind.CHARGING, null, null))
        assertNull(BatteryCharging.timeText(Kind.PLUGGED_IN, 80.0, 125.0))
    }

    @Test fun compact() {
        assertEquals("Not plugged in · 72% · 310 km · limit 80 %",
            BatteryCharging.compactText(Kind.NOT_PLUGGED_IN, st(0.0, 1), 72.0, 310.0, true, 80))
        assertEquals("Needs the vehicle-data bridge · 72%",
            BatteryCharging.compactText(Kind.NO_BRIDGE, null, 72.0, null, true, null))
    }

    @Test fun whichControlsShow() {
        val none = BatteryCharging.controls(false, Kind.NO_BRIDGE)
        assertFalse(none.startStop || none.limit || none.rate)
        assertEquals("Needs the vehicle-data bridge", none.note)
        val checking = BatteryCharging.controls(null, Kind.CHECKING)
        assertFalse(checking.startStop || checking.limit || checking.rate)
        assertEquals(BatteryCharging.CHECKING_BRIDGE, checking.note)
        val charging = BatteryCharging.controls(true, Kind.CHARGING)
        assertTrue(charging.startStop && charging.limit && charging.rate)
        assertNull(charging.note)
        assertTrue(BatteryCharging.controls(true, Kind.PLUGGED_IN).startStop)
        val unplugged = BatteryCharging.controls(true, Kind.NOT_PLUGGED_IN)
        assertFalse(unplugged.startStop)
        assertTrue(unplugged.limit && unplugged.rate)
    }
}

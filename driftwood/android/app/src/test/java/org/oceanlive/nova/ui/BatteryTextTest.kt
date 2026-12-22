package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.obd.ObdStatus

class BatteryTextTest {
    @Test fun values() {
        assertEquals("4.8 kW", BatteryText.kw(4.75))
        assertEquals("398 V", BatteryText.v(398.2, 0))
        assertEquals("3.912 V", BatteryText.v(3.912, 3))
        assertEquals("15 mV", BatteryText.mv(0.015))
        assertEquals("2.5 MΩ", BatteryText.kohm(2500.0))
        assertEquals("–", BatteryText.c(null))
    }
    @Test fun spread() {
        assertEquals(0, BatteryText.spreadLevel(0.020))
        assertEquals(1, BatteryText.spreadLevel(0.050))
        assertEquals(2, BatteryText.spreadLevel(0.120))
        assertEquals(0, BatteryText.spreadLevel(null))
    }
    @Test fun status() {
        assertEquals("Live from the OBD adapter", BatteryText.status(true, ObdStatus.Live, null))
        assertEquals("No OBD adapter connected", BatteryText.status(false, ObdStatus.Idle, null))
        assertEquals("Bluetooth is off", BatteryText.status(false, ObdStatus.Error, "Bluetooth is off"))
        assertEquals("never", BatteryText.age(0, 5_000))
        assertEquals("just now", BatteryText.age(2_000, 5_000))
        assertEquals("30 s ago", BatteryText.age(1_000, 31_000))
        assertEquals("2 min ago", BatteryText.age(1_000, 121_000))
        assertEquals("5 h ago", BatteryText.age(1_000, 5 * 3_600_000L + 1_000))
        assertEquals("3 days ago", BatteryText.age(1_000, 3 * 86_400_000L + 1_000))
    }

    @Test fun distanceAndSpeedInTheChosenUnits() {
        val mi = org.oceanlive.nova.cluster.Units.MI; val km = org.oceanlive.nova.cluster.Units.KM
        assertEquals("100 mi", BatteryText.odometer(160.9344, mi)); assertEquals("161 km", BatteryText.odometer(160.9344, km))
        assertEquals("62 mph", BatteryText.speed(100.0, mi)); assertEquals("100 km/h", BatteryText.speed(100.0, km))
        assertEquals("–", BatteryText.odometer(null, mi)); assertEquals("–", BatteryText.speed(null, km))
    }
}

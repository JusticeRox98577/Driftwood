package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.car.CarKeys

class AbrpLinkTest {
    @Test fun buildsAbrpsRecord() {
        val r = AbrpLink.record(mapOf(CarKeys.SOC to 84.0, CarKeys.POWER_KW to -12.5, CarKeys.ODOMETER_KM to 21034.0,
            CarKeys.RANGE_KM to 300.0), speedKmh = 88.0, loc = null, nowMs = 1_796_600_000_000)!!
        assertEquals(1_796_600_000L, r.getLong("utc"))
        assertEquals(84.0, r.getDouble("soc"), 0.0)
        assertEquals(12.5, r.getDouble("power"), 0.0)          // driving: ABRP's power is positive when used
        assertEquals(0, r.getInt("is_charging"))
        assertEquals(300.0, r.getDouble("est_battery_range"), 0.0)
        val charging = AbrpLink.record(mapOf(CarKeys.SOC to 50.0, CarKeys.POWER_KW to 11.0), 0.0, null, 0)!!
        assertEquals(1, charging.getInt("is_charging"))
        assertEquals(-11.0, charging.getDouble("power"), 0.0)
        val estimate = AbrpLink.record(mapOf(CarKeys.SOC to 50.0, CarKeys.RANGE_KM to 80.0, CarKeys.RANGE_ESTIMATED to 1.0), null, null, 0)!!
        assertEquals(false, estimate.has("est_battery_range"))   // only the car's own range is sent
        assertNull(AbrpLink.record(emptyMap(), 10.0, null, 0))
    }
}

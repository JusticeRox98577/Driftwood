package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys

class DrivePowerTest {
    @Test fun aChargeRateIsNotTheDrivePower() {
        val driving = mapOf(CarKeys.POWER_KW to 120.0, CarKeys.SOC to 60.0)
        assertFalse(CarKeys.POWER_KW in ClusterModel.drivePower(driving, chargeRate = true))      // left over from the last charge
        assertEquals(driving, ClusterModel.drivePower(driving, chargeRate = false))
        val charging = driving + (CarKeys.CHARGING to 1.0)
        assertTrue(CarKeys.POWER_KW in ClusterModel.drivePower(charging, chargeRate = true))
    }

    @Test fun fahrenheitByCountryNotByMiles() {
        assertTrue(Units.fahrenheit(Units.MI, "US")); assertFalse(Units.fahrenheit(Units.KM, "US"))
        assertFalse(Units.fahrenheit(Units.MI, "GB")); assertFalse(Units.fahrenheit(Units.KM, "DE")); assertFalse(Units.fahrenheit(Units.MI, "DE"))
        assertTrue(Units.fahrenheit(Units.MI, "")); assertFalse(Units.fahrenheit(Units.KM, null))
    }
}

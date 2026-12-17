package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.cluster.CruiseView
import org.oceanlive.nova.cluster.Units

/**
 * The factory adaptive cruise as the ICC logs it. The line shape is Fisker's (`event=on<Name>Changed(<value>)`,
 * as in HeadUnitLogTest); the cruise event names are examples until "Listen to cruise" confirms the real ones.
 */
class CruiseTest {
    private fun line(event: String) = "D/FiskerVehicleVHALServiceBase( 3660): event=$event, context=Global"

    @Test fun onlyCruiseNamesCount() {
        assertTrue(Cruise.isCruiseName("AccStatus"))
        assertTrue(Cruise.isCruiseName("ACC_SET_SPEED"))
        assertTrue(Cruise.isCruiseName("AdaptiveCruiseState"))
        assertTrue(Cruise.isCruiseName("adasAccTimeGap"))
        assertFalse(Cruise.isCruiseName("Acceleration"))
        assertFalse(Cruise.isCruiseName("AccessoryPower"))
        assertFalse(Cruise.isCruiseName("ACCESSORY_MODE"))
        assertFalse(Cruise.isCruiseName("AccountChanged"))
        assertFalse(Cruise.isCruiseName("BatteryChargeRatePlugged"))
    }

    @Test fun readsStateSetSpeedGapAndLead() {
        assertEquals(2.0, Cruise.parseLog(line("onAccStatusChanged(ACTIVE)"))[CarKeys.CRUISE_STATE]!!, 0.0)
        assertEquals(1.0, Cruise.parseLog(line("onAdaptiveCruiseStateChanged(AccState.STANDBY)"))[CarKeys.CRUISE_STATE]!!, 0.0)
        assertEquals(0.0, Cruise.parseLog(line("onAccStatusChanged(0)"))[CarKeys.CRUISE_STATE]!!, 0.0)
        assertEquals(105.0, Cruise.parseLog(line("onAccSetSpeedChanged(105.0)"))[CarKeys.CRUISE_SET_KMH]!!, 1e-9)
        assertEquals(104.6, Cruise.parseLog(line("onAccSetSpeedMphChanged(65)"))[CarKeys.CRUISE_SET_KMH]!!, 0.1)
        assertEquals(3.0, Cruise.parseLog(line("onAccTimeGapChanged(3)"))[CarKeys.CRUISE_GAP]!!, 0.0)
        assertEquals(31.5, Cruise.parseLog(line("onAccLeadVehicleDistanceChanged(31.5)"))[CarKeys.LEAD_DISTANCE_M]!!, 1e-9)
        assertEquals(1.0, Cruise.parseLog(line("onAccLeadVehicleDetectedChanged(true)"))[CarKeys.LEAD_SEEN]!!, 0.0)
        assertEquals(4.0, Cruise.parseLog(line("onAccFaultChanged(true)"))[CarKeys.CRUISE_STATE]!!, 0.0)
    }

    @Test fun offWordsNeverReadAsOn() {
        assertEquals(Cruise.Status.OFF, Cruise.status("INACTIVE"))
        assertEquals(Cruise.Status.OFF, Cruise.status("AccState.OFF"))
        assertEquals(Cruise.Status.FAULT, Cruise.status("UNAVAILABLE"))
        assertEquals(Cruise.Status.OVERRIDE, Cruise.status("DRIVER_OVERRIDE"))
        assertEquals(Cruise.Status.ACTIVE, Cruise.status("Engaged"))
        assertEquals(Cruise.Status.STANDBY, Cruise.status("ready"))
        assertNull(Cruise.status("1.0"))      // codes other than 0 aren't guessed
        assertNull(Cruise.status("7"))
    }

    @Test fun ignoresOtherLinesAndNonsenseValues() {
        assertEquals(emptyMap<String, Double>(), Cruise.parseLog(line("onAccelerationChanged(1.2)")))
        assertEquals(emptyMap<String, Double>(), Cruise.parseLog(line("onBatteryChargeRatePluggedChanged(-1.9)")))
        assertEquals(emptyMap<String, Double>(), Cruise.parseLog(line("onAccSetSpeedChanged(9999)")))
        assertEquals(emptyMap<String, Double>(), Cruise.parseLog("I/FSR: cruise control is great"))
        // HeadUnit's reader passes cruise lines through
        assertEquals(2.0, HeadUnit.parseLog(line("onAccStatusChanged(ACTIVE)"))[CarKeys.CRUISE_STATE]!!, 0.0)
    }

    @Test fun remembersWhatItSaw() {
        Cruise.note(line("onAccTimeGapChanged(2)"))
        Cruise.note(line("onAccelerationChanged(1.2)"))
        assertEquals("2", Cruise.seen()["AccTimeGap"])
        assertFalse(Cruise.seen().containsKey("Acceleration"))
    }

    @Test fun driverDisplayLine() {
        val sig = mapOf(CarKeys.CRUISE_STATE to 2.0, CarKeys.CRUISE_SET_KMH to 104.6, CarKeys.CRUISE_GAP to 3.0,
            CarKeys.LEAD_SEEN to 1.0, CarKeys.LEAD_DISTANCE_M to 32.0)
        assertEquals("Cruise on · 65 mph · gap 3 · car ahead 105 ft", CruiseView.of(sig, Units.MI)!!.text(Units.MI))
        assertEquals("Cruise on · 105 km/h · gap 3 · car ahead 32 m", CruiseView.of(sig, Units.KM)!!.text(Units.KM))
        assertEquals("Cruise ready · 65 mph", CruiseView.of(mapOf(CarKeys.CRUISE_STATE to 1.0, CarKeys.CRUISE_SET_KMH to 104.6), Units.MI)!!.text(Units.MI))
        assertEquals("Cruise unavailable", CruiseView.of(sig + (CarKeys.CRUISE_STATE to 4.0), Units.MI)!!.text(Units.MI))
        assertNull(CruiseView.of(mapOf(CarKeys.CRUISE_STATE to 0.0), Units.MI))   // off: nothing shown
        assertNull(CruiseView.of(emptyMap(), Units.MI))                        // not reported: nothing shown
    }
}

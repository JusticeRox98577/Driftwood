package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.DriveConfirm
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Gear

/**
 * Each gear source and the software-version patterns seen or possible on the Ocean's ICC, for the report "Driftwood
 * thinks I am in neutral when I am in park" (an owner without the bridge, so the Car API's sensor 7 and, with ADB,
 * the car's log are the only gear sources). The rule throughout: P only on proof; N, R, D never become P.
 */
class HeadUnitGearSourcesTest {
    private val rolling = HeadUnit.MOVING_CENTI_KMH + 500   // 8 km/h

    // ---- the Car API (CarSensorManager sensor 7 = GEAR_SELECTION, converted by the car service) ----

    @Test fun rawZeroStandingStillWithNoOtherEvidenceIsUnknownNotParkNotNeutral() {
        // Fisker 2.x HALs that don't send PARK as 0x4: the car service answers 0 (the HAL's NEUTRAL) while parked
        val v = HeadUnit.toState(0f, 0, 0).vehicle!!
        assertEquals(Gear.UNKNOWN, v.gear)
        assertFalse(Driving.parked(v))
        assertFalse(DriveConfirm.evidence(v.gear, v.speedCentiKmh))
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.N, null, 0))
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.N, Gear.UNKNOWN, HeadUnit.MOVING_CENTI_KMH))   // stale/initial log
    }

    @Test fun realNeutralWhileRollingStaysNeutral() {
        val v = HeadUnit.toState(rolling / 360f, 0, 0).vehicle!!            // m/s for 8 km/h
        assertEquals(Gear.N, v.gear)
        assertFalse(Driving.parked(v))
        assertEquals(Gear.N, HeadUnit.bestGear(Gear.N, null, rolling))
        assertEquals(Gear.N, HeadUnit.sensorGear(Gear.N, HeadUnit.MOVING_CENTI_KMH + 1))
    }

    @Test fun theCarApisDriveAndReverseAreUnchangedStandingOrMoving() {
        for (speed in listOf(0, rolling)) {
            assertEquals(Gear.D, HeadUnit.bestGear(HeadUnit.gearOf(100), null, speed))
            assertEquals(Gear.R, HeadUnit.bestGear(HeadUnit.gearOf(102), null, speed))
        }
    }

    @Test fun theCarApisProperParkIsParkStanding() {
        // a HAL that sends PARK as 0x4 (AOSP table: 0x4 -> 101)
        assertEquals(Gear.P, HeadUnit.toState(0f, 101, 0).vehicle!!.gear)
    }

    @Test fun aCarApiThatReadsParkWhileMovingIsNotBelievedForPark() {
        // a HAL that encodes the gear some other way (e.g. the VCU's raw values: D=4 would read as 101)
        assertTrue(HeadUnit.sensorPContradicted(Gear.P, rolling))
        assertFalse(HeadUnit.sensorPContradicted(Gear.P, 0))
        assertFalse(HeadUnit.sensorPContradicted(Gear.D, rolling))
        // once contradicted, its P standing (at a light in D, under that HAL) is unknown, never Park
        assertEquals(Gear.UNKNOWN, HeadUnit.toState(0f, 101, 0, sensorPTrusted = false).vehicle!!.gear)
        assertEquals(Gear.UNKNOWN, HeadUnit.sensorGear(Gear.P, 0, pTrusted = false))
        // the car's own signal still proves Park
        assertEquals(Gear.P, HeadUnit.toState(0f, 101, 0, logGear = Gear.P, sensorPTrusted = false).vehicle!!.gear)
    }

    @Test fun noSensorValueEverBecomesParkOtherThan101() {
        for (raw in -5..5000) for (speed in listOf(0, 100, rolling)) for (trusted in listOf(true, false)) {
            val g = HeadUnit.toState(speed / 360f, raw, 0, sensorPTrusted = trusted).vehicle!!.gear
            if (raw != 101 || !trusted || speed > HeadUnit.MOVING_CENTI_KMH) assertNotEquals("raw $raw at $speed", Gear.P, g)
        }
    }

    // ---- the car's own gear signal (VCU_GEARSIG 0x2140019a, GearSignalState) from its log ----

    @Test fun parkFromTheCarsSignalIsParkEvenWhenTheCarApiSaysZero() {
        val v = HeadUnit.toState(0f, 0, 0, logGear = Gear.P).vehicle!!
        assertEquals(Gear.P, v.gear)
        assertTrue(Driving.parked(v))
    }

    @Test fun neutralFromTheCarsSignalIsNeutralStanding() {
        // the car's signal can tell P from N: a real N while standing stays N (never P, never unknown)
        assertEquals(Gear.N, HeadUnit.toState(0f, 0, 0, logGear = Gear.N).vehicle!!.gear)
        assertEquals(Gear.N, HeadUnit.toState(0f, 101, 0, logGear = Gear.N).vehicle!!.gear)
    }

    @Test fun gearSignalStateTableFromFiskersCode() {
        // GearSignalState(raw): 0 Undefined_initial_value, 1 gear_P, 2 gear_N, 3 R_gear, 4 D_gear, 5 Reserved, 6 gear_E,
        // 7 gear_S, 8 ReservedFuture
        val names = listOf("Undefined_initial_value", "gear_P", "gear_N", "R_gear", "D_gear", "Reserved", "gear_E", "gear_S", "ReservedFuture")
        val want = listOf(Gear.UNKNOWN, Gear.P, Gear.N, Gear.R, Gear.D, Gear.UNKNOWN, Gear.D, Gear.D, Gear.UNKNOWN)
        assertEquals(want, names.map { HeadUnit.signalGear(it) })
        assertEquals(Gear.UNKNOWN, HeadUnit.signalGear("null"))
    }

    @Test fun eachSoftwareVersionsLogLineIsRead() {
        // the vehicle service's own change event
        assertEquals(Gear.P, HeadUnit.gearFromLog("12-14 08:01:02.345 D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_P), context=Global"))
        // the system UI's update check
        assertEquals(Gear.P, HeadUnit.gearFromLog("12-14 08:01:02.345 I/FSR: FiskerSystemUiHost( 3730): ota-timer-gear-change: vhal-update: vhal gear position: gear_P, in park?: true, otaCountDownTimer: null"))
        // newer FiskerHome: RotationMediator, with and without the pid in the tag. Its observer only runs while
        // FiskerHome is on screen, so its last line can be a stale P after a shift to D: its P is never taken (null)
        assertEquals(null, HeadUnit.gearFromLog("12-14 08:01:02.345 I/FSR: RotationMediator( 3730): init: gearSignal: gear_P "))
        assertEquals(null, HeadUnit.gearFromLog("I/FSR: RotationMediator: init: gearSignal: gear_P "))
        assertEquals(Gear.N, HeadUnit.gearFromLog("I/FSR: RotationMediator: init: gearSignal: gear_N "))
        assertEquals(Gear.R, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: R_gear "))
        assertEquals(Gear.D, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: D_gear "))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: null "))
        // FiskerHome's own decode, logged right after
        assertEquals(null, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = PARK"))
        assertEquals(Gear.N, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = NEUTRAL"))
        assertEquals(Gear.R, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = REVERSE"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = SPORT"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = ECHO"))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearFromLog("I/FSR: RotationMediator( 3730): init: gearSignal: carState.gearPosition = NONE"))
        // not the signal
        assertEquals(null, HeadUnit.gearFromLog("I/FSR: RotationMediator: setupObservers: gearSignal, DriveMode.ECO"))
    }

    @Test fun noLogLineFromAnotherAppThanTheVehicleServiceOrSystemUiEverReadsPark() {
        for (tag in listOf("FiskerSystemUiViewModel", "DrivingFragment", "RotationMediator", "Whatever"))
            for (body in listOf("init: gearSignal: gear_P", "init: gearSignal: gearSignalState: gear_P",
                    "setupObservers: gearSignal: gear_P, OPD: true", "init: gearSignal: carState.gearPosition = PARK"))
                assertNotEquals(Gear.P, HeadUnit.gearFromLog("12-14 08:01:02.345 I/FSR: $tag( 3730): $body"))
    }

    // ---- the Drive log line ----

    @Test fun theDriveLogLineCarriesEverySourcesRawValue() {
        val line = HeadUnit.gearReport(0, 4, true, null, false, 0, true, Gear.UNKNOWN)
        assertEquals("gear sources: car api raw=0 (N) current_gear raw=4 parking brake=true | car log=not read | standing -> shown Gear unknown", line)
        val withLog = HeadUnit.gearReport(0, null, null, Gear.P, true, 0, false, Gear.P)
        assertTrue(withLog, withLog.contains("car log=P") && withLog.contains("car api P not trusted") && withLog.endsWith("-> shown P"))
        assertTrue(HeadUnit.gearReport(null, null, null, null, true, rolling, true, Gear.UNKNOWN).contains("car log=no gear line | moving"))
    }
}

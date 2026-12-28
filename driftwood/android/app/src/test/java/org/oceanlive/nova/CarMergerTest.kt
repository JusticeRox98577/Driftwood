package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.icc.HeadUnit
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.Mode
import org.oceanlive.nova.obd.ObdMapping
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot

/** The "Both" mode: the head unit and the OBD adapter merged field by field (CarFeed.kt), and what reads it. */
class CarMergerTest {
    private val sec = 1_000L

    /** Forgets the reading, so its freshness watch doesn't write to Hub during another test. */
    @org.junit.After fun forget() = CarFeed.setCombined(false)

    // What the two readers really publish: HeadUnit.toState/toSignals (+ its log values), ObdMapping.
    private val huState = HeadUnit.toState(speedMs = 10f, gear = 100, ignition = 0, volts12 = 13.9)
    private val huSig = HeadUnit.toSignals(10f, 12000f, 100) + mapOf(
        CarKeys.SOC to 80.0, CarKeys.RANGE_KM to 400.0, CarKeys.RANGE_ESTIMATED to 0.0, CarKeys.POWER_KW to 7.2,
        HeadUnit.ENERGY_KWH to 85.0,
    )
    private val snap = Snapshot(soc = 79.0, packV = 400.0, packA = -25.0, tempAvg = 21.5, aux12v = 12.62, odometerKm = 11999.0, time = 1)
    private val obdState = ObdMapping.novaState(true, snap)
    private val obdSig = ObdMapping.signals(snap, Mode.Driving, Battery.BIG)

    @Test fun headUnitWinsFieldsItHasAndAdapterFillsTheRest() {
        val m = CarMerger()
        m.headUnit(huState, huSig, 0)
        val r = m.obd(obdState, obdSig, 1 * sec)
        // the head unit's own values
        assertEquals(80.0, r.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarKeys.SOC])
        assertEquals(12000.0, r.signals[CarKeys.ODOMETER_KM]!!, 0.0)
        assertEquals(85.0, r.signals[HeadUnit.ENERGY_KWH]!!, 0.0)
        // what only the adapter has
        assertEquals(21.5, r.signals[CarKeys.HV_TEMP]!!, 0.0)
        assertEquals(FieldSource.OBD, r.from[CarKeys.HV_TEMP])
        assertEquals(0.0, r.signals[CarKeys.CHARGING]!!, 0.0)
        assertEquals(FieldSource.OBD, r.from[CarKeys.CHARGING])
        // the pack's power is the adapter's (the head unit's is a latched charge rate)
        assertEquals(-10.0, r.signals[CarKeys.POWER_KW]!!, 1e-9)
        assertEquals(FieldSource.OBD, r.from[CarKeys.POWER_KW])
        // gear, speed and ignition from the head unit; the 12 V from the adapter
        assertEquals(Gear.D, r.state.vehicle!!.gear)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarMerger.VEHICLE])
        assertEquals(12620, r.state.status!!.v12mV)
        assertEquals(FieldSource.OBD, r.from[CarMerger.V12])
        assertTrue(r.state.linkUp)
    }

    @Test fun rangeComesWholeFromOneReader() {
        val m = CarMerger()
        m.headUnit(huState, huSig, 0)
        val r = m.obd(obdState, obdSig, 0)
        // the car's own range, not marked estimated, never the adapter's "estimated" mark on the car's number
        assertEquals(400.0, r.signals[CarKeys.RANGE_KM]!!, 0.0)
        assertEquals(0.0, r.signals[CarKeys.RANGE_ESTIMATED]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarKeys.RANGE_ESTIMATED])
        // the head unit has no range: the adapter's estimate, with its mark
        val m2 = CarMerger()
        m2.headUnit(huState, huSig - CarKeys.RANGE_KM - CarKeys.RANGE_ESTIMATED, 0)
        val r2 = m2.obd(obdState, obdSig, 0)
        assertEquals(obdSig[CarKeys.RANGE_KM]!!, r2.signals[CarKeys.RANGE_KM]!!, 0.0)
        assertEquals(1.0, r2.signals[CarKeys.RANGE_ESTIMATED]!!, 0.0)
        assertEquals(FieldSource.OBD, r2.from[CarKeys.RANGE_KM])
        assertEquals(FieldSource.OBD, r2.from[CarKeys.RANGE_ESTIMATED])
    }

    @Test fun headUnitFillsAdapterFirstFieldsWhileTheAdapterHasNone() {
        val m = CarMerger()
        m.obd(NovaState(), emptyMap(), 0)          // adapter not reading the car: it publishes nothing
        val r = m.headUnit(huState, huSig, 0)
        assertEquals(7.2, r.signals[CarKeys.POWER_KW]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarKeys.POWER_KW])
        assertEquals(13900, r.state.status!!.v12mV)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarMerger.V12])
        assertNull(r.signals[CarKeys.HV_TEMP])
    }

    @Test fun staleHeadUnitIsTakenOverAndRecovers() {
        val m = CarMerger(headUnitFreshMs = 10 * sec, obdFreshMs = 60 * sec)
        m.headUnit(huState, huSig, 0)
        assertEquals(FieldSource.HEAD_UNIT, m.obd(obdState, obdSig, 9 * sec).from[CarKeys.SOC])
        // the head unit went quiet for more than 10 s: the adapter takes the battery % over
        val stale = m.obd(obdState, obdSig, 11 * sec)
        assertEquals(79.0, stale.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.OBD, stale.from[CarKeys.SOC])
        assertEquals(FieldSource.OBD, stale.from[CarKeys.ODOMETER_KM])
        // nothing the adapter can't read stands from the stale head unit: no gear, no car-log values
        assertNull(stale.state.vehicle)
        assertNull(stale.from[CarMerger.VEHICLE])
        assertNull(stale.signals[HeadUnit.ENERGY_KWH])
        assertTrue(stale.state.linkUp)               // the adapter still reads the car
        // the head unit is back: its values win again at once
        val back = m.headUnit(huState, huSig, 12 * sec)
        assertEquals(80.0, back.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, back.from[CarKeys.SOC])
        assertEquals(Gear.D, back.state.vehicle!!.gear)
    }

    @Test fun staleAdapterDropsOutAndAFieldTheReaderLeftOutIsGone() {
        val m = CarMerger(headUnitFreshMs = 10 * sec, obdFreshMs = 60 * sec)
        m.obd(obdState, obdSig, 0)
        assertEquals(FieldSource.OBD, m.headUnit(huState, huSig, 30 * sec).from[CarKeys.HV_TEMP])
        val r = m.headUnit(huState, huSig, 61 * sec)
        assertNull(r.signals[CarKeys.HV_TEMP])
        assertEquals(13900, r.state.status!!.v12mV)  // back to the head unit's 12 V
        // the head unit's next reading has no battery %: it's gone, and the adapter fills it
        m.obd(obdState, obdSig, 62 * sec)
        val r2 = m.headUnit(huState, huSig - CarKeys.SOC, 62 * sec)
        assertEquals(79.0, r2.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.OBD, r2.from[CarKeys.SOC])
    }

    @Test fun staleLogFieldsAreTakenOverWhileTheHeadUnitKeepsReading() {
        val m = CarMerger()
        m.obd(obdState, obdSig, 0)
        // the log reader stopped: its battery % and range are stale, the Car API's odometer and gear are not
        val stale = HeadUnit.logStaleKeys(setOf(CarKeys.SOC, HeadUnit.ENERGY_KWH), aliveAtMs = 1, nowMs = 1 + HeadUnit.LOG_STALE_MS + 1)
        val r = m.headUnit(huState, huSig, 0, stale)
        assertEquals(79.0, r.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.OBD, r.from[CarKeys.SOC])
        assertEquals(FieldSource.OBD, r.from[CarKeys.RANGE_KM])
        assertEquals(1.0, r.signals[CarKeys.RANGE_ESTIMATED]!!, 0.0)          // the adapter's range comes with its own mark
        assertEquals(12000.0, r.signals[CarKeys.ODOMETER_KM]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarKeys.ODOMETER_KM])
        // a stale value the adapter doesn't have stays, as with the car's own data alone
        assertEquals(85.0, r.signals[HeadUnit.ENERGY_KWH]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, r.from[HeadUnit.ENERGY_KWH])
        // the log reader reads again: the head unit's values win at once
        val back = m.headUnit(huState, huSig, 1 * sec, HeadUnit.logStaleKeys(setOf(CarKeys.SOC), aliveAtMs = 900, nowMs = 1 * sec))
        assertEquals(80.0, back.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, back.from[CarKeys.SOC])
        assertEquals(400.0, back.signals[CarKeys.RANGE_KM]!!, 0.0)
    }

    @Test fun logStaleKeysOnlyOnceTheReaderStopped() {
        val keys = setOf(CarKeys.SOC)
        assertTrue(HeadUnit.logStaleKeys(keys, aliveAtMs = 1_000, nowMs = 1_000 + HeadUnit.LOG_STALE_MS).isEmpty())
        assertEquals(setOf(CarKeys.SOC, CarKeys.RANGE_KM, CarKeys.RANGE_ESTIMATED),
            HeadUnit.logStaleKeys(keys, aliveAtMs = 1_000, nowMs = 1_001 + HeadUnit.LOG_STALE_MS))
        assertTrue(CarKeys.SOC in HeadUnit.logStaleKeys(keys, aliveAtMs = 0, nowMs = 5))   // never read
        assertTrue(CarKeys.SOC in HeadUnit.logStaleKeys(keys, aliveAtMs = 10_000, nowMs = 5_000))   // clock went back
    }

    @Test fun aSlowLogReadDoesNotHandTheRangeToTheAdapter() {
        // ADB path: a 10 s pause plus a 15 s command, and then some: still the head unit's (no flapping range)
        assertTrue(HeadUnit.LOG_STALE_MS > HeadUnit.LOG_FRESH_MS)
        assertTrue(HeadUnit.logStaleKeys(setOf(CarKeys.SOC), aliveAtMs = 1_000, nowMs = 1_000 + 45_000).isEmpty())
        val m = CarMerger()
        m.obd(obdState, obdSig, 0)
        val r = m.headUnit(huState, huSig, 0, HeadUnit.logStaleKeys(setOf(CarKeys.SOC), aliveAtMs = 1_000, nowMs = 1_000 + 45_000))
        assertEquals(FieldSource.HEAD_UNIT, r.from[CarKeys.RANGE_KM])
        assertEquals(400.0, r.signals[CarKeys.RANGE_KM]!!, 0.0)
    }

    @Test fun aReaderStampedInTheFutureCountsAsStale() {
        // a feed whose time is ahead of now (a clock that went back) must not stay fresh and keep beating the other
        val m = CarMerger()
        m.headUnit(huState, huSig, 100 * sec)
        val r = m.obd(obdState, obdSig, 50 * sec)
        assertEquals(79.0, r.signals[CarKeys.SOC]!!, 0.0)
        assertEquals(FieldSource.OBD, r.from[CarKeys.SOC])
        assertNull(r.from[CarMerger.VEHICLE])
    }

    @Test fun headUnitWithoutReadingsGivesNoVehicle() {
        // Car API bound but polling nothing (no speed, gear or log gear): not "Car connected", Home uses the adapter's words
        val m = CarMerger()
        val empty = HeadUnit.toState(null, null, 1)
        assertFalse(empty.linkUp)
        m.obd(obdState, obdSig, 0)
        val r = m.headUnit(empty, HeadUnit.toSignals(null, 12000f, null), 0)
        assertNull(r.state.vehicle)
        assertNull(r.from[CarMerger.VEHICLE])
        assertTrue(r.state.linkUp)                 // the adapter reads the car
        assertEquals("OBD adapter connected", CarSource.label(Source.HEAD_UNIT_OBD, r.state.linkUp,
            ObdState(status = ObdStatus.Live), headUnitUp = CarMerger.VEHICLE in r.from))
    }

    @Test fun leavingBothDropsTheAdaptersLastReading() {
        CarFeed.setCombined(true)
        CarFeed.headUnit(huState, huSig, 0)
        CarFeed.obd(obdState, obdSig, 0)
        assertTrue(CarFeed.viaObd(CarFeed.from.value, CarKeys.HV_TEMP))
        // Both -> the car's own data: CarSource stops the adapter (Obd.deactivate) and turns the merge off
        CarFeed.setCombined(false)
        CarFeed.headUnit(huState, huSig, 0)
        assertEquals(huSig, Hub.signals.value)
        assertNull(Hub.signals.value[CarKeys.HV_TEMP])
        assertEquals(huState.status, Hub.state.value.status)   // the head unit's 12 V, not the adapter's
        assertTrue(CarFeed.from.value.isEmpty())
        // and back to Both: the adapter's old reading is not brought back
        CarFeed.setCombined(true)
        CarFeed.headUnit(huState, huSig, 0)
        assertNull(Hub.signals.value[CarKeys.HV_TEMP])
        assertEquals(FieldSource.HEAD_UNIT, CarFeed.from.value[CarMerger.V12])
        CarFeed.setCombined(false)
    }

    @Test fun aHeadUnitThatStoppedIsNoLongerInPark() {
        val lost = CarFeed.HEAD_UNIT_LOST_MS
        try {
            CarFeed.setCombined(false)
            CarFeed.headUnit(huState, huSig, 0)
            CarFeed.expire(lost - 1)
            assertNotNull(Hub.state.value.vehicle)
            CarFeed.expire(lost)
            assertNull(Hub.state.value.vehicle)
            CarFeed.headUnit(huState, huSig, lost + 1)       // back: known again
            assertNotNull(Hub.state.value.vehicle)
            // with both: the adapter's values stay, the gear goes
            CarFeed.setCombined(true)
            CarFeed.headUnit(huState, huSig, 0)
            CarFeed.obd(obdState, obdSig, 0)
            CarFeed.expire(lost)
            assertNull(Hub.state.value.vehicle)
            assertNotNull(Hub.signals.value[CarKeys.HV_TEMP])
        } finally { CarFeed.setCombined(false) }
    }

    @Test fun theDemoCarHidesTheRealCarButNotItsReverse() {
        fun gear(raw: Int) = HeadUnit.toState(1f, raw, 0)
        try {
            CarFeed.setCombined(false)
            CarFeed.headUnit(gear(100), huSig, 0)                        // the real car in D, then Demo is switched on
            val before = CarFeed.lastHeadUnitVehicle()
            Demo.setForPreview(true)
            Hub.setState(Demo.sampleState(0.0)); Hub.setSignals(Demo.sampleSignals(0.0))
            CarFeed.expire(CarFeed.HEAD_UNIT_LOST_MS)                    // the watch of before leaves the Demo car alone
            CarFeed.headUnit(gear(102), huSig, 1_000)
            assertEquals(Gear.P, Hub.state.value.vehicle!!.gear)         // the screens stay the Demo car's
            assertEquals(Demo.sampleSignals(0.0), Hub.signals.value)
            assertEquals(before, CarFeed.lastHeadUnitVehicle())          // and nothing else goes by the real reading
            assertTrue(CarFeed.reverseBehindDemo(1_000))
            assertTrue(CarFeed.reverseBehindDemo(999 + CarFeed.HEAD_UNIT_LOST_MS))
            assertFalse(CarFeed.reverseBehindDemo(1_000 + CarFeed.HEAD_UNIT_LOST_MS))      // no reading any more: not known
            for (raw in listOf(100, 101, 0)) { CarFeed.headUnit(gear(raw), huSig, 2_000); assertFalse(CarFeed.reverseBehindDemo(2_000)) }
            CarFeed.headUnit(gear(102), huSig, 3_000)
            Demo.setForPreview(false)
            assertFalse(CarFeed.reverseBehindDemo(3_000))                // the real car on the screens: its own gear says it
            CarFeed.headUnit(gear(102), huSig, 3_500)
            assertEquals(Gear.R, Hub.state.value.vehicle!!.gear)
        } finally { Demo.setForPreview(false); CarFeed.setCombined(false) }
    }

    @Test fun staleFieldsArePassedThroughWithTheCarsOwnDataAlone() {
        CarFeed.setCombined(false)
        CarFeed.headUnit(huState, huSig, 0, stale = setOf(CarKeys.SOC))
        assertEquals(huSig, Hub.signals.value)
    }

    @Test fun headUnitParkedWithAdapterChargingReadsCharging() {
        val m = CarMerger()
        val parked = HeadUnit.toSignals(0f, 12000f, 101)
        assertEquals(0.0, parked[CarKeys.DRIVE_STATE]!!, 0.0)
        m.headUnit(HeadUnit.toState(0f, 101, 0), parked, 0)
        val r = m.obd(obdState, ObdMapping.signals(snap, Mode.Charging, Battery.BIG), 0)
        assertEquals(2.0, r.signals[CarKeys.DRIVE_STATE]!!, 0.0)
        assertEquals(FieldSource.OBD, r.from[CarKeys.DRIVE_STATE])
        // driving per the head unit stays driving whatever the adapter says
        m.headUnit(huState, huSig, 0)
        assertEquals(1.0, m.merge(0).signals[CarKeys.DRIVE_STATE]!!, 0.0)
        assertEquals(FieldSource.HEAD_UNIT, m.merge(0).from[CarKeys.DRIVE_STATE])
    }

    @Test fun resetForgetsBothReaders() {
        val m = CarMerger()
        m.headUnit(huState, huSig, 0); m.obd(obdState, obdSig, 0)
        m.reset()
        val r = m.merge(0)
        assertTrue(r.signals.isEmpty()); assertTrue(r.from.isEmpty()); assertFalse(r.state.linkUp); assertNull(r.state.status)
    }

    @Test fun feedPassesStraightThroughUnlessCombined() {
        CarFeed.setCombined(false)
        CarFeed.headUnit(huState, huSig, 0)
        assertEquals(huSig, Hub.signals.value)
        CarFeed.obd(obdState, obdSig, 0)
        assertEquals(obdSig, Hub.signals.value)        // one source at a time: the last one written, as before
        assertTrue(CarFeed.from.value.isEmpty())

        CarFeed.setCombined(true)
        CarFeed.headUnit(huState, huSig, 0)
        CarFeed.obd(obdState, obdSig, 0)
        assertEquals(80.0, Hub.signals.value[CarKeys.SOC]!!, 0.0)
        assertEquals(21.5, Hub.signals.value[CarKeys.HV_TEMP]!!, 0.0)
        assertEquals(Gear.D, Hub.state.value.vehicle!!.gear)
        assertTrue(CarFeed.viaObd(CarFeed.from.value, CarKeys.HV_TEMP))
        assertFalse(CarFeed.viaObd(CarFeed.from.value, CarKeys.SOC))
        CarFeed.setCombined(false)
        assertTrue(CarFeed.from.value.isEmpty())
    }

    // ── TripLog in the "Both" mode ──

    @Test fun tripLogTreatsTheHeadUnitsPowerAsAChargeRate() {
        assertTrue(TripLog.powerIsChargeRate(Source.HEAD_UNIT, emptyMap()))
        assertFalse(TripLog.powerIsChargeRate(Source.OBD, emptyMap()))
        assertFalse(TripLog.powerIsChargeRate(Source.NOVA, emptyMap()))
        assertFalse(TripLog.powerIsChargeRate(Source.DEMO, emptyMap()))
        assertTrue(TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, mapOf(CarKeys.POWER_KW to FieldSource.HEAD_UNIT)))
        assertTrue(TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, emptyMap()))
        assertFalse(TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, mapOf(CarKeys.POWER_KW to FieldSource.OBD)))
    }

    @Test fun tripSampleInBothMode() {
        val v = Vehicle(Gear.D, 3600, true)
        // adapter live: the merged pack power counts as energy, the head unit's gear and odometer are used
        val m = CarMerger()
        m.headUnit(huState, huSig, 0)
        val r = m.obd(obdState, obdSig, 0)
        val live = TripLog.sampleOf(r.signals, v, snap.copy(speedKmh = 36.0), TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, r.from), 5, 5)
        assertEquals(-10.0, live.powerKw!!, 1e-9)
        assertNull(live.chargeRateKw)
        assertEquals(Gear.D, live.gear)
        assertEquals(12000.0, live.odometerKm!!, 0.0)
        assertEquals(80.0, live.soc!!, 0.0)
        // adapter not reading: the head unit's latched charge rate is only a sign of charging, never energy
        val m2 = CarMerger()
        m2.obd(NovaState(), emptyMap(), 0)
        val r2 = m2.headUnit(huState, huSig, 0)
        val alone = TripLog.sampleOf(r2.signals, v, null, TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, r2.from), 5, 5)
        assertNull(alone.powerKw)
        assertEquals(7.2, alone.chargeRateKw!!, 0.0)
        // the same with the car's own data alone, as before
        val before = TripLog.sampleOf(huSig, v, null, TripLog.powerIsChargeRate(Source.HEAD_UNIT, emptyMap()), 5, 5)
        assertNull(before.powerKw)
        assertEquals(7.2, before.chargeRateKw!!, 0.0)
    }

    @Test fun bothModeLabel() {
        val saved = ObdState(adapterName = "vLinker MC-IOS", adapterAddress = "AA:BB:CC:DD:EE:01")
        val live = saved.copy(status = ObdStatus.Live)
        assertEquals("Car + OBD", CarSource.label(Source.HEAD_UNIT_OBD, true, live, headUnitUp = true))
        assertEquals("Car connected", CarSource.label(Source.HEAD_UNIT_OBD, true, saved.copy(resting = true), headUnitUp = true))
        assertEquals("OBD adapter connected", CarSource.label(Source.HEAD_UNIT_OBD, true, live, headUnitUp = false))
        assertEquals("Reading the car", CarSource.label(Source.HEAD_UNIT_OBD, false, saved, headUnitUp = false))
    }

    /** Read through the bridge the head unit's power is the pack's own: its mark goes with it, and the adapter still comes first. */
    @Test fun powerComesWithItsMark() {
        val bridge = huSig + mapOf(CarKeys.POWER_KW to -12.0, CarKeys.POWER_IS_PACK to 1.0)
        val m = CarMerger()
        val alone = m.headUnit(huState, bridge, 0)
        assertEquals(-12.0, alone.signals[CarKeys.POWER_KW]!!, 0.0); assertEquals(1.0, alone.signals[CarKeys.POWER_IS_PACK]!!, 0.0)
        assertFalse(TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, alone.from, alone.signals))
        val both = m.obd(obdState, obdSig, 1 * sec)
        assertEquals(-10.0, both.signals[CarKeys.POWER_KW]!!, 1e-9); assertEquals(FieldSource.OBD, both.from[CarKeys.POWER_KW])
        assertNull("the mark is of the other's", both.signals[CarKeys.POWER_IS_PACK])
        assertFalse(TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, both.from, both.signals))
        // the log's rate has no mark: no energy from it, as before
        assertTrue(CarMerger().headUnit(huState, huSig, 0).let { TripLog.powerIsChargeRate(Source.HEAD_UNIT_OBD, it.from, it.signals) })
    }
}

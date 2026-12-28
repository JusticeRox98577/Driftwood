package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.link.Gear

class HeadUnitTest {
    /** CarSensorEvent's gear values on the Ocean's ICC (Android 8.1): checked in the car, D and R. */
    @Test
    fun gears() {
        assertEquals(Gear.P, HeadUnit.gearOf(101))
        assertEquals(Gear.D, HeadUnit.gearOf(100))
        assertEquals(Gear.R, HeadUnit.gearOf(102))
        assertEquals(Gear.N, HeadUnit.gearOf(0))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(null))
    }

    /**
     * The ICC's car service converts the vehicle HAL's gear (VehicleGear bits) to these sensor values before Nova sees
     * them (its conversion table, from the owner's software): NEUTRAL 0x1 -> 0, REVERSE 0x2 -> 102, PARK 0x4 -> 101,
     * DRIVE 0x8 -> 100, GEAR_1..GEAR_9 (0x10..0x1000) -> 1..9.
     */
    @Test
    fun theCarServicesConvertedValues() {
        val converted = mapOf(0x1 to 0, 0x2 to 102, 0x4 to 101, 0x8 to 100, 0x10 to 1, 0x20 to 2, 0x40 to 3, 0x80 to 4,
            0x100 to 5, 0x200 to 6, 0x400 to 7, 0x800 to 8, 0x1000 to 9)
        assertEquals(Gear.N, HeadUnit.gearOf(converted[0x1]))
        assertEquals(Gear.R, HeadUnit.gearOf(converted[0x2]))
        assertEquals(Gear.P, HeadUnit.gearOf(converted[0x4]))
        assertEquals(Gear.D, HeadUnit.gearOf(converted[0x8]))
        assertEquals(Gear.D, HeadUnit.gearOf(converted[0x10]))     // the low gear (GEAR_LOW is GEAR_1)
    }

    /**
     * The car service never passes the HAL's raw bits through, so 2, 4 and 8 (a raw R, P, D, or the converted gears
     * 2, 4, 8) are UNKNOWN: never Park. The other converted gears read as D, never Park either.
     */
    @Test
    fun rawHalBitsAreNeverPark() {
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x4))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x2))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x8))
        assertEquals(Gear.D, HeadUnit.gearOf(0x1))       // never Park, whichever scheme it is
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x10))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x1000))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(-1))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(103))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearOf(0x3000))
        for (v in -5..5000) org.junit.Assert.assertTrue("$v reads as P", HeadUnit.gearOf(v) != Gear.P || v == 101)
    }

    /** The car's own gear signal, in the two log lines that carry it (formats as the ICC writes them). */
    @Test
    fun gearFromTheCarsLog() {
        assertEquals(Gear.P, HeadUnit.gearFromLog("12-14 08:01:02.345 D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_P), context=Global"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(D_gear), context=Global"))
        assertEquals(Gear.R, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(R_gear), context=Global"))
        assertEquals(Gear.N, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_N), context=Global"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_E), context=Global"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_S), context=Global"))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(Undefined_initial_value), context=Global"))
        assertEquals(Gear.UNKNOWN, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(null), context=Global"))
        assertEquals(Gear.P, HeadUnit.gearFromLog("I/FSR: FiskerSystemUiHost( 3730): ota-timer-gear-change: vhal-update: vhal gear position: gear_P, in park?: true, otaCountDownTimer: null"))
        assertEquals(Gear.D, HeadUnit.gearFromLog("I/FSR: FiskerSystemUiHost( 3730): ota-timer-gear-change: vhal-update: vhal gear position: D_gear, in park?: false"))
        // Other gear lines are not the signal itself.
        assertEquals(null, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalValidtyChanged(Valid), context=Global"))
        assertEquals(null, HeadUnit.gearFromLog("I/FSR: RotationMediator: setupObservers: gearSignal, DriveMode.ECO"))
        assertEquals(null, HeadUnit.gearFromLog("D/FiskerVehicleVHALServiceBase( 3660): event=onBatteryChargeRatePluggedChanged(-1.9), context=Global"))
        // Nothing gear-related reaches the battery values.
        assertEquals(emptyMap<String, Double>(), HeadUnit.parseLog("D/FiskerVehicleVHALServiceBase( 3660): event=onGearSignalChanged(gear_P), context=Global"))
    }

    @Test
    fun theLogGearCountsOnlyWhileTheReaderReads() {
        assertEquals(Gear.P, HeadUnit.logGearIfFresh(Gear.P, 1_000L, 1_000L + HeadUnit.LOG_FRESH_MS))
        assertEquals(null, HeadUnit.logGearIfFresh(Gear.P, 1_000L, 1_001L + HeadUnit.LOG_FRESH_MS))
        assertEquals(null, HeadUnit.logGearIfFresh(Gear.P, 0L, 5_000L))         // never read
        assertEquals(null, HeadUnit.logGearIfFresh(null, 1_000L, 2_000L))
    }

    @Test
    fun theCarsSignalComesFirst() {
        // Parked: the car service still answers with the last gear (D) or 0; the car's signal says P.
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.D, Gear.P, 0))
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.N, Gear.P, 0))
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.UNKNOWN, Gear.P, 0))
        // Driving away: the signal says D while the car service still says P.
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.P, Gear.D, 0))
        // No signal (no log, stale, or not known yet): the Car API's gear.
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.D, null, 0))
        assertEquals(Gear.R, HeadUnit.bestGear(Gear.R, Gear.UNKNOWN, 0))
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.P, null, 0))
        // A P at speed is stale, from either source: never Park while moving.
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.P, null, 2_000))
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.D, Gear.P, 2_000))
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.P, Gear.P, HeadUnit.MOVING_CENTI_KMH))
    }

    /** A shift out of Park the Car API saw AFTER the log's P wins at once, even at walking pace. */
    @Test
    fun aNewerShiftBeatsTheLogsPark() {
        // log P, then sensor 7 changes to 100 (D) or 102 (R): drive/reverse at once, at any speed
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.D, Gear.P, 0, sensorNewer = true))
        assertEquals(Gear.R, HeadUnit.bestGear(Gear.R, Gear.P, 100, sensorNewer = true))
        // the owner's case: a D left over from before parking is older than the log's P
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.D, Gear.P, 0, sensorNewer = false))
        // a newer sensor P or N never beats the log's D (only the safe direction)
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.P, Gear.D, 0, sensorNewer = true))
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.N, Gear.D, 0, sensorNewer = true))
        // which one is newer
        assertEquals(true, HeadUnit.sensorNewer(sensorChangedAtMs = 5_000, logGearAtMs = 1_000))
        assertEquals(false, HeadUnit.sensorNewer(sensorChangedAtMs = 1_000, logGearAtMs = 5_000))
        assertEquals(false, HeadUnit.sensorNewer(sensorChangedAtMs = 0, logGearAtMs = 0))      // no change since start
        assertEquals(true, HeadUnit.sensorNewer(sensorChangedAtMs = 5_000, logGearAtMs = 0))
        // through the state: log P, sensor changed to 100 -> D, not parked
        val v = HeadUnit.toState(0f, 100, 0, logGear = Gear.P, sensorNewer = true).vehicle!!
        assertEquals(Gear.D, v.gear)
        assertEquals(false, org.oceanlive.nova.car.Driving.parked(v))
    }

    /** The stale-P speed line is DriveConfirm's: no speed where a wrong P keeps "parked" and blocks the guard. */
    @Test
    fun theStalePSpeedMatchesTheDriveGuard() {
        assertEquals(org.oceanlive.nova.car.DriveConfirm.SPEED_CENTI_KMH, HeadUnit.MOVING_CENTI_KMH)
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.D, Gear.P, HeadUnit.MOVING_CENTI_KMH + 1))
    }

    @Test
    fun theStateUsesTheBestGear() {
        val parked = HeadUnit.toState(0f, 100, 0, logGear = Gear.P)
        assertEquals(Gear.P, parked.vehicle!!.gear)
        assertEquals(true, org.oceanlive.nova.car.Driving.parked(parked.vehicle))
        assertEquals(false, org.oceanlive.nova.car.Driving.knownDriving(parked.vehicle))
        val moving = HeadUnit.toState(10f, 101, 0)                       // 36 km/h with a stale P
        assertEquals(Gear.UNKNOWN, moving.vehicle!!.gear)
        assertEquals(false, org.oceanlive.nova.car.Driving.parked(moving.vehicle))
        assertEquals(true, org.oceanlive.nova.car.Driving.knownDriving(moving.vehicle))
        assertEquals(Gear.D, HeadUnit.toState(0f, 0, 0, logGear = Gear.D).vehicle!!.gear)
        assertEquals(0.0, HeadUnit.toSignals(0f, null, 100, Gear.P)[org.oceanlive.nova.car.CarKeys.DRIVE_STATE]!!, 0.0)
        assertEquals(1.0, HeadUnit.toSignals(0f, null, 101, Gear.D)[org.oceanlive.nova.car.CarKeys.DRIVE_STATE]!!, 0.0)
        assertEquals(true, HeadUnit.toState(null, null, null, logGear = Gear.P).linkUp)
    }
}

class HeadUnitLogTest {
    /** Lines as the ICC's log had them (car data dump, 6 Dec 2026). */
    @Test
    fun readsFiskerLogLines() {
        val soc = HeadUnit.parseLog("I/FSR: FiskerVehicleElectricEngineService( 3730): updateBatteryChargeLevel VHAL battery capacity: 106.3 [kWh] VHAL derived batteryCharge: 34.016 [kWh] levelPercentage: 32 [%]")
        assertEquals(32.0, soc[org.oceanlive.nova.car.CarKeys.SOC]!!, 0.0)
        assertEquals(34.016, soc[HeadUnit.ENERGY_KWH]!!, 1e-9)
        assertEquals(-1.9, HeadUnit.parseLog("D/FiskerVehicleVHALServiceBase( 3660): event=onBatteryChargeRatePluggedChanged(-1.9), context=Global")[org.oceanlive.nova.car.CarKeys.POWER_KW]!!, 1e-9)
        assertEquals(372.1, HeadUnit.parseLog("D/FiskerVehicleVHALServiceBase( 3660): event=onDcDCInputVoltageChanged(372.1), context=Global")[HeadUnit.HV_VOLTS]!!, 1e-9)
        assertEquals(54.5, HeadUnit.parseLog("I/FSR: FiskerVehicleVHALServiceBuilder: batterRangeMetersOut: updated: 54500.0 lastChargeStartTimeUTCSecs=0")[org.oceanlive.nova.car.CarKeys.RANGE_KM]!!, 1e-9)
        // The navigation app's own range guess is not the car's range: kept apart, never RANGE_KM.
        val nav = HeadUnit.parseLog("I/VehicleApiKtx: vehicle updated successfully: Vehicle[Type:kCar RemainingRange:54500 isCommercial:0]")
        assertEquals(null, nav[org.oceanlive.nova.car.CarKeys.RANGE_KM])
        assertEquals(54.5, nav[HeadUnit.NAV_RANGE_KM]!!, 1e-9)
        val est = HeadUnit.withEstimate(mapOf(HeadUnit.ENERGY_KWH to 32.953))
        assertEquals(156.9, est[org.oceanlive.nova.car.CarKeys.RANGE_KM]!!, 0.1)
        assertEquals(1.0, est[org.oceanlive.nova.car.CarKeys.RANGE_ESTIMATED]!!, 0.0)
        // Cold day: Fisker says 54.5 km with 35.079 kWh left; the estimate then follows the car, not 210 Wh/km.
        val k = HeadUnit.learnedKmPerKwh(mapOf(org.oceanlive.nova.car.CarKeys.RANGE_KM to 54.5, HeadUnit.ENERGY_KWH to 35.079))!!
        assertEquals(1.554, k, 0.001)
        assertEquals(52.8, HeadUnit.withEstimate(mapOf(HeadUnit.ENERGY_KWH to 34.0), k)[org.oceanlive.nova.car.CarKeys.RANGE_KM]!!, 0.1)
        assertEquals(null, HeadUnit.learnedKmPerKwh(mapOf(org.oceanlive.nova.car.CarKeys.RANGE_KM to 54.5,
            org.oceanlive.nova.car.CarKeys.RANGE_ESTIMATED to 1.0, HeadUnit.ENERGY_KWH to 35.0)))
        assertEquals(emptyMap<String, Double>(), HeadUnit.parseLog("D/FiskerAudioMgrServiceLiveDataApi( 3660): event=getVolumeMute(#21D)"))
    }

    /** The log is read again from when the last good read started, a little earlier; never from "now" after a clock change. */
    @org.junit.Test fun readsTheLogOnFromTheLastGoodRead() {
        assertEquals(1_000_000L - 2_000, HeadUnit.readFrom(1_000_000, 50_000, 1_060_000, 110_000))
        // the clock was set forward by an hour in between: the time by today's clock would skip nothing, the earlier one counts
        assertEquals(1_000_000L - 2_000, HeadUnit.readFrom(1_000_000, 50_000, 1_060_000 + 3_600_000, 110_000))
        // set back by an hour: the lines since carry the earlier time
        assertEquals(1_000_000L - 3_600_000 - 2_000, HeadUnit.readFrom(1_000_000, 50_000, 1_060_000 - 3_600_000, 110_000))
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L), (1..6).map { HeadUnit.logRetryMs(it) })
    }

    /** Only the car maker's own software may say which gear the car is in: any app can write a line to the log. */
    @org.junit.Test fun aGearLineCountsOnlyFromTheCarsOwnSoftware() {
        val makers = { uid: Int -> uid == 1000 || uid == 10043 }
        val real = "12-14 08:01:02.345 D/FiskerVehicleVHALServiceBase(10043: 3660): event=onGearSignalChanged(gear_P), context=Global"
        assertEquals(true, HeadUnit.gearLineTrusted(real, uids = true, trusted = makers))
        // the same text from another app's uid
        assertEquals(false, HeadUnit.gearLineTrusted(real.replace("10043", "10101"), uids = true, trusted = makers))
        assertEquals(false, HeadUnit.gearLineTrusted(real.replace("10043: ", " "), uids = true, trusted = makers))   // no writer given
        // a tag that pretends to be the car's line, with a made-up writer in it
        assertEquals(false, HeadUnit.gearLineTrusted(
            "12-14 08:01:02.345 D/FiskerVehicleVHALServiceBase(10043: 1): event=onGearSignalChanged(gear_P), context=Global(10101: 77): x", true, makers))
        // another line that only mentions the signal
        assertEquals(false, HeadUnit.gearLineTrusted(
            "12-14 08:01:02.345 D/MyApp   (10043: 3660): event=onGearSignalChanged(gear_P), context=Global", true, makers))
        assertEquals(true, HeadUnit.gearLineTrusted(
            "12-14 08:01:02.345 I/FSR     ( 1000: 3730): FiskerSystemUiHost: ota-timer-gear-change: vhal-update: vhal gear position: gear_P, in park?: true", true, makers))
        // a logcat that can't write uids: the form only
        assertEquals(true, HeadUnit.gearLineTrusted(real.replace("10043: ", " "), uids = false, trusted = makers))
        assertEquals(1000, HeadUnit.uidOf("system"))
        assertEquals(0, HeadUnit.uidOf("root"))
        assertEquals(2000, HeadUnit.uidOf("shell"))
        assertEquals(10007, HeadUnit.uidOf("u0_a7"))
        assertEquals(1010043, HeadUnit.uidOf("u10_a43"))
        assertEquals(10043, HeadUnit.uidOf("10043"))
        assertEquals(null, HeadUnit.uidOf(""))
        // an app's isolated process, and any other name of a user's own: never the car's
        for (n in listOf("u0_i3", "u0_i0", "u10_i")) assertEquals(n, HeadUnit.OTHER_UID, HeadUnit.uidOf(n))
        assertEquals(false, HeadUnit.gearLineTrusted(real.replace("10043", "u0_i3"), uids = true, trusted = makers))
        assertEquals(true, HeadUnit.gearLineTrusted(real.replace("10043", "radio"), uids = true, trusted = makers))
        assertEquals(true, HeadUnit.writesUids("--------- beginning of main\n$real\n"))
        assertEquals(false, HeadUnit.writesUids(real.replace("10043: ", " ")))
    }

    /** An app's message with a carriage return and a whole made-up line in it: one line, and the app's own. */
    @org.junit.Test fun aMadeUpGearLineInsideAnAppsOwnIsNeverRead() {
        val makers = { uid: Int -> uid == 1000 || uid == 10043 }
        val real = "12-14 08:01:02.345 D/FiskerVehicleVHALServiceBase(10043: 3660): event=onGearSignalChanged(D_gear), context=Global"
        for (made in listOf("12-14 08:01:03.000 I/FiskerSystemUiHost( 1000: 900): vhal gear position: gear_P, in park?: true",
            "12-14 08:01:03.000 D/FiskerVehicleVHALServiceBase(10043: 3660): event=onGearSignalChanged(gear_P), context=Global")) {
            assertEquals(true, HeadUnit.gearLineTrusted(made, uids = true, trusted = makers))          // by itself it would do
            val log = "$real\r\n12-14 08:01:03.000 D/x(10123: 99): Fisker\r$made\n12-14 08:01:03.001 D/x(10123: 99): $made\r\n"
            // as the car's ADB gives it, and as Driftwood's own logcat does, piece by piece
            val live = ArrayList<String>().also { l -> LogText.follow(log.byteInputStream()) { l += it } }
            assertEquals(LogText.lines(log).dropLast(1), live)
            assertEquals(3, live.size)
            assertEquals(org.oceanlive.nova.link.Gear.D, HeadUnit.gearAfter(live.asSequence(), LinkedHashSet(), 0, 1_000_000, 100_000) { HeadUnit.gearLineTrusted(it, true, makers) }!!.first)
            assertEquals(listOf(true, false, false), live.map { HeadUnit.gearLineTrusted(it, true, makers) })
            // also where this logcat can't say who wrote a line
            assertEquals(false, HeadUnit.gearLineTrusted(live[1], uids = false, trusted = makers))
            assertEquals(false, HeadUnit.fromFisker(live[1], ownUid = 10101))
        }
    }

    /** Driftwood's own notes about its commands are not the car's answers. */
    @org.junit.Test fun ownLogLinesNeverReadAsTheCars() {
        assertEquals(false, HeadUnit.fromFisker("12-14 08:01:02.345 I/VhalBridge(10101: 77): write FISKER_BUS1_ICC_ITPMSRESETSIG=1 (Fisker) gear=P -> OK"))
        assertEquals(false, HeadUnit.fromFisker("12-14 08:01:02.345 I/Other(10101: 77): Fisker TPMS warning cleared", ownUid = 10101))
        assertEquals(true, HeadUnit.fromFisker("12-14 08:01:02.345 I/FSR     ( 1000: 3730): TPMS warning cleared", ownUid = 10101))
        assertEquals(false, HeadUnit.fromFisker("12-14 08:01:02.345 I/Chrome  (10050: 3730): something else", ownUid = 10101))
    }

    @org.junit.Test fun theGearLinesAgeAndTheSensorsChange() {
        // a line written 5 s ago, read now
        assertEquals(95_000L, HeadUnit.lineSinceBootMs(1_000_000, 1_005_000, 100_000))
        assertEquals(100_000L, HeadUnit.lineSinceBootMs(null, 1_005_000, 100_000))
        assertEquals(1L, HeadUnit.lineSinceBootMs(1_000, 1_005_000, 100_000))              // from before this start
        assertEquals(false, HeadUnit.gearChanged(Int.MIN_VALUE, 101))                       // the first reading is no change
        assertEquals(true, HeadUnit.gearChanged(101, 100))
        assertEquals(false, HeadUnit.gearChanged(101, 101))
        assertEquals(false, HeadUnit.gearChanged(101, null))                                // a failed one neither
    }

    /** Started in Park, the car service has no gear to give (its log says P): the first one it gives is the shift out of Park. */
    @org.junit.Test fun theFirstGearAfterNoneIsAShift() {
        val logP = 20_000L                                                                  // when the log's P was written, since boot
        fun gear(noneFor: Long, changedAt: Long) = HeadUnit.bestGear(HeadUnit.gearOf(100), Gear.P, 0,
            HeadUnit.sensorNewer(if (HeadUnit.gearChanged(Int.MIN_VALUE, 100, noneFor)) changedAt else 0L, logP))
        assertEquals(Gear.D, gear(noneFor = 3_000, changedAt = 60_000))
        assertEquals(Gear.P, gear(noneFor = 0, changedAt = 60_000))                         // an old D, there from the start
        assertEquals(Gear.P, gear(noneFor = 500, changedAt = 60_000))                       // one late first answer
        // the car service restarted in Park: the same D as before it is a new one
        assertEquals(true, HeadUnit.gearChanged(100, 100, HeadUnit.NO_GEAR_MS))
        assertEquals(false, HeadUnit.gearChanged(100, null, HeadUnit.NO_GEAR_MS))
    }

    /** The log's own order says which gear line is the newest, whatever the clock did in between. */
    @org.junit.Test fun theLastGearLineOfTheLogCounts() {
        fun line(time: String, gear: String) = "12-14 $time D/FiskerVehicleVHALServiceBase(10043: 3660): event=onGearSignalChanged($gear), context=Global"
        fun wall(time: String) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US).parse("2026-12-14 $time")!!.time
        val all = { _: String -> true }
        fun read(seen: LinkedHashSet<String>, last: Long, now: String, sinceBoot: Long, vararg lines: String) =
            HeadUnit.gearAfter(sequenceOf(*lines), seen, last, wall(now), sinceBoot, all)
        val hour = 3_600_000L
        // P at 10:50, then the clock was set back an hour, then D: one read finds both
        val p = line("10:50:00.000", "gear_P"); val d = line("09:56:00.000", "D_gear")
        assertEquals(Gear.D to 5 * hour - 120_000, read(LinkedHashSet(), 0, "09:58:00.000", 5 * hour, p, d))
        // or two reads: the P from the future is no newer than the start, and the D after it still counts
        val seen = LinkedHashSet<String>()
        assertEquals(Gear.P to 1L, read(seen, 0, "09:55:00.000", 5 * hour, p))
        assertEquals(Gear.D to 5 * hour - 4_000, read(seen, 1, "09:56:04.000", 5 * hour, p, d))
        // the clock was set forward between a line and its read: its old time doesn't make it old
        val q = line("08:00:05.000", "gear_P")
        assertEquals(Gear.P to 40_000L, read(LinkedHashSet(setOf(d)), 40_000, "09:00:10.000", 50_000, q))
        // lines read before, read again after a failed read: nothing new, so a later change of the Car API still counts
        assertEquals(null, read(seen, 5 * hour, "09:59:00.000", 5 * hour + 180_000, p, d))
        // an ordinary line has its own time; one that isn't trusted, or says nothing about the gear, is passed over
        assertEquals(Gear.R to 95_000L, HeadUnit.gearAfter(
            sequenceOf(line("12:00:00.000", "R_gear"), "12-14 12:00:01.000 D/FSR(1000: 1): x", line("12:00:02.000", "gear_P")),
            LinkedHashSet(), 0, wall("12:00:05.000"), 100_000) { "gear_P" !in it })
        // only the latest lines are remembered
        val many = LinkedHashSet<String>()
        read(many, 0, "12:00:00.000", hour, *Array(700) { line("11:%02d:%02d.000".format(it / 60, it % 60), "gear_P") })
        assertEquals(500, many.size)
        assertEquals(true, line("11:11:39.000", "gear_P") in many)
    }

    @org.junit.Test fun readsTheTireWarningAndIgnition() {
        org.junit.Assert.assertEquals(true, HeadUnit.tireWarning("D/FiskerVehicleVHALServiceBase: event=onTpmsWarningChanged(true)"))
        org.junit.Assert.assertEquals(false, HeadUnit.tireWarning("I/FSR: TPMS warning cleared"))
        org.junit.Assert.assertEquals(null, HeadUnit.tireWarning("I/Foo: the entire retirement plan is active"))
        org.junit.Assert.assertEquals(1.0, HeadUnit.parseLog("W/Fisker: tire pressure low warning")[HeadUnit.TIRE_WARNING]!!, 0.0)
        org.junit.Assert.assertTrue(HeadUnit.ignitionOn(0))
        org.junit.Assert.assertTrue(HeadUnit.ignitionOn(4))
        org.junit.Assert.assertFalse(HeadUnit.ignitionOn(2))
    }

    /** The two lines seen live on the owner's car (13 Dec 2026): the nav app said 753 km, the car 150.5 km at 61 %. */
    @org.junit.Test fun onlyTheCarsOwnRangeLineSetsTheRange() {
        val k = org.oceanlive.nova.car.CarKeys.RANGE_KM
        val nav = HeadUnit.parseLog("12-13 04:12:23.101 I/VehicleApiKtx( 2210): vehicle updated successfully: Vehicle[Type:kCar RemainingRange:752958 isCommercial:0]")
        assertEquals(null, nav[k])
        val car = HeadUnit.parseLog("12-13 04:12:29.442 I/FSR     ( 3730): FiskerVehicleVHALServiceBuilder: batterRangeMetersOut: updated: 150500.0")
        assertEquals(150.5, car[k]!!, 1e-9)
        assertEquals(0.0, car[org.oceanlive.nova.car.CarKeys.RANGE_ESTIMATED]!!, 0.0)
        // a "no reading" code or an impossible value never becomes a range
        assertEquals(null, HeadUnit.parseLog("I/FSR: batterRangeMetersOut: updated: 4294967295")[k])
        // a real 65.535 km is not a "no reading" code here (the log gives metres, not a raw field)
        assertEquals(65.535, HeadUnit.parseLog("I/FSR: batterRangeMetersOut: updated: 65535")[k]!!, 1e-9)
        assertEquals(null, HeadUnit.parseLog("I/FSR: batterRangeMetersOut: updated: 900000.0")[k])
    }

    @org.junit.Test fun publishesTheCarsRangeWhileFreshThenTheEstimate() {
        val k = org.oceanlive.nova.car.CarKeys.RANGE_KM
        val est = org.oceanlive.nova.car.CarKeys.RANGE_ESTIMATED
        val soc = org.oceanlive.nova.car.CarKeys.SOC
        val t0 = 1_800_000_000_000L
        val car = org.oceanlive.nova.car.CarRange(150.5, t0, 61.0)
        val sig = mapOf(soc to 61.0, HeadUnit.ENERGY_KWH to 64.843)
        val now = HeadUnit.publishRange(sig, car, 2.32, t0 + 60_000)
        assertEquals(150.5, now[k]!!, 1e-9); assertEquals(0.0, now[est]!!, 0.0)
        // 16 minutes later: stale, so the estimate (energy x learned km/kWh), marked as one
        val later = HeadUnit.publishRange(sig, car, 2.32, t0 + 16 * 60_000)
        assertEquals(64.843 * 2.32, later[k]!!, 0.01); assertEquals(1.0, later[est]!!, 0.0)
        // the battery moved 3 points (charging): stale too
        val charged = HeadUnit.publishRange(mapOf(soc to 64.0), car, null, t0 + 60_000)
        assertEquals(1.0, charged[est]!!, 0.0)
        // the 753 km nav value can't get in even as a "car" reading: rejected at 61 %
        val bad = HeadUnit.publishRange(sig, org.oceanlive.nova.car.CarRange(752.958, t0, 61.0), null, t0)
        assertEquals(1.0, bad[est]!!, 0.0)
        org.junit.Assert.assertTrue(bad[k]!! < 400)
        // a stray range in the signals is replaced, never passed on
        assertEquals(1.0, HeadUnit.publishRange(sig + (k to 752.958), null, null, t0)[est]!!, 0.0)
    }

    @org.junit.Test fun readsTheLineTime() {
        val tz = java.util.TimeZone.getTimeZone("UTC")
        val now = java.util.Calendar.getInstance(tz).apply { clear(); set(2026, 11, 13, 4, 20, 0) }.timeInMillis
        val t = HeadUnit.lineTimeMs("12-13 04:12:29.442 I/FSR: x", now, tz)!!
        assertEquals(now - (7 * 60 + 30) * 1000L - 558, t)
        // December's line read on 1 January is last year's
        val jan = java.util.Calendar.getInstance(tz).apply { clear(); set(2027, 0, 1, 0, 5, 0) }.timeInMillis
        assertEquals(true, HeadUnit.lineTimeMs("12-31 23:59:00.000 I/FSR: x", jan, tz)!! < jan)
        assertEquals(null, HeadUnit.lineTimeMs("I/FSR: no time", now, tz))
    }

    /** What the bridge read just now goes before what the log said some time ago; without it everything is as before. */
    @Test fun theBridgesReadingsGoBeforeTheLogs() {
        val t0 = 1_700_000_000_000L
        val own = mapOf(org.oceanlive.nova.car.CarKeys.ODOMETER_KM to 1000.0)
        val soc = org.oceanlive.nova.car.CarKeys.SOC; val km = org.oceanlive.nova.car.CarKeys.RANGE_KM; val est = org.oceanlive.nova.car.CarKeys.RANGE_ESTIMATED
        val kw = org.oceanlive.nova.car.CarKeys.POWER_KW; val pack = org.oceanlive.nova.car.CarKeys.POWER_IS_PACK
        val log = mapOf(soc to 61.0, kw to 11.0, HeadUnit.ENERGY_KWH to 63.0, HeadUnit.HV_VOLTS to 398.0)
        val range = org.oceanlive.nova.car.CarRange(250.0, t0, 61.0)
        assertEquals(HeadUnit.publishRange(own + log, range, 2.3, t0), HeadUnit.publishWith(emptyMap(), own, log, range, 2.3, t0, t0))

        val bridge = mapOf(soc to 60.0, km to 240.0, est to 0.0, kw to -14.0, pack to 1.0)
        val s = HeadUnit.publishWith(bridge, own, log, range, 2.3, t0, t0)
        assertEquals(60.0, s[soc]!!, 0.0); assertEquals(240.0, s[km]!!, 0.0); assertEquals(0.0, s[est]!!, 0.0)
        assertEquals(-14.0, s[kw]!!, 0.0); assertEquals(1.0, s[pack]!!, 0.0); assertEquals(1000.0, s[org.oceanlive.nova.car.CarKeys.ODOMETER_KM]!!, 0.0); assertEquals(63.0, s[HeadUnit.ENERGY_KWH]!!, 0.0)
        // the power not read: the log's stays what it was, a charge rate without the mark
        assertNull(HeadUnit.publishWith(bridge - kw - pack, own, log, range, 2.3, t0, t0)[pack])
        // an energy from long ago doesn't belong to the battery % of now, and no range is worked out from it
        val later = HeadUnit.publishWith(bridge - km - est, own, log + (HeadUnit.ENERGY_KWH to 90.0), range, 2.3, t0 + 3 * 3_600_000L, t0)
        assertNull(later[HeadUnit.ENERGY_KWH]); assertEquals(1.0, later[est]!!, 0.0); assertEquals(.6 * 106.3 * 2.3, later[km]!!, .5)
        // a range no Ocean has at that battery isn't one
        assertEquals(1.0, HeadUnit.publishWith(bridge + (km to 590.0) + (soc to 10.0), own, emptyMap(), null, null, t0, 0L)[est]!!, 0.0)
    }
}

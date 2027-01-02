package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import java.io.File

class TripLogTest {
    private val sec = 1_000L
    private val min = 60_000L

    private class Rec {
        val trips = ArrayList<Trip>()
        val charges = ArrayList<ChargeSession>()
        val det = TripDetector(100.0).also { d -> d.onTrip = { trips.add(it) }; d.onCharge = { charges.add(it) } }
    }

    /** Feeds a sample every [step] ms from [from] to [to] (exclusive) built by [f]. */
    private fun Rec.run(from: Long, to: Long, step: Long = 2 * sec, f: (Long) -> TripSample) {
        var t = from
        while (t < to) { det.feed(f(t)); t += step }
    }

    @Test fun energyIntegratesPowerOverTime() {
        val e = EnergyIntegrator()
        // 36 kW out of the pack for 10 s = 0.1 kWh, then 18 kW in for 10 s = 0.05 kWh
        e.add(0, -36.0); e.add(10 * sec, 18.0); e.add(20 * sec, 0.0)
        assertEquals(0.1, e.outKwh, 1e-9)
        assertEquals(0.05, e.inKwh, 1e-9)
    }

    @Test fun energySkipsGapsAndNulls() {
        val e = EnergyIntegrator(maxGapMs = 30 * sec)
        e.add(0, -36.0)
        e.add(10 * sec, -36.0)          // 0.1 kWh
        e.add(10 * min, -36.0)          // gap: not counted
        e.add(10 * min + 10 * sec, null) // 0.1 kWh
        e.add(10 * min + 20 * sec, -36.0) // after an unknown reading: nothing
        e.add(10 * min + 20 * sec, -36.0) // same time: nothing
        e.add(10 * min + 15 * sec, -36.0) // time going back: ignored
        assertEquals(0.2, e.outKwh, 1e-9)
        assertEquals(0.0, e.inKwh, 1e-9)
        e.add(Long.MAX_VALUE / 2, Double.NaN)
        assertEquals(0.2, e.outKwh, 1e-9)
    }

    @Test fun tripFromGearAndSpeedEndsAfterParking() {
        val r = Rec()
        // parked a while: nothing
        r.run(0, 1 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, powerKw = -0.5, odometerKm = 1000.0, soc = 80.0) }
        // drive 10 min at 60 km/h using 12 kW, odometer counts whole km
        r.run(1 * min, 11 * min) { t ->
            val km = 1000.0 + Math.floor((t - min) / 60_000.0)
            TripSample(t, gear = Gear.D, speedKmh = 60.0, powerKw = -12.0, odometerKm = km, soc = 80.0 - (t - min) / 60_000.0 * 0.2, outsideC = 10.0)
        }
        assertTrue(r.trips.isEmpty())
        assertNotNull(r.det.live())
        // parked: the trip ends 3 minutes later, dated when it parked
        r.run(11 * min, 15 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, powerKw = -0.3, odometerKm = 1010.0, soc = 78.0) }
        assertEquals(1, r.trips.size)
        val t = r.trips[0]
        assertEquals(1 * min, t.start)
        assertEquals(11 * min, t.end)
        assertEquals(10.0, t.distanceKm, 0.01)
        assertTrue(t.fromOdometer)
        assertEquals(2.0, t.usedKwh, 0.01)   // 12 kW x 10 min
        assertEquals(80.0, t.socStart!!, 1e-9)
        assertEquals(78.0, t.socEnd!!, 1e-9)
        assertEquals(10.0, t.outsideC!!, 1e-9)
        assertEquals(200.0, t.whPerKm!!, 2.0)
        assertEquals(60.0, t.avgKmh!!, 0.5)
        assertNull(r.det.live())
    }

    @Test fun shortStopsDontSplitATripAndRegenIsSeparate() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 50.0, powerKw = -10.0, driveState = 1) }
        // a traffic light: 2 minutes stopped, regen in the first 20 s
        r.run(5 * min, 7 * min) { TripSample(it, speedKmh = 0.0, powerKw = if (it < 5 * min + 20 * sec) 5.0 else -0.5, driveState = 0) }
        r.run(7 * min, 10 * min) { TripSample(it, speedKmh = 50.0, powerKw = -10.0, driveState = 1) }
        r.run(10 * min, 14 * min) { TripSample(it, speedKmh = 0.0, powerKw = 0.0, driveState = 0) }
        assertEquals(1, r.trips.size)
        val t = r.trips[0]
        assertFalse(t.fromOdometer)            // no odometer: from speed
        assertEquals(50.0 * 8 / 60, t.distanceKm, 0.05)
        assertEquals(10.0 * 8 / 60 + 0.5 * 100 / 3600, t.usedKwh, 0.02)
        assertEquals(5.0 * 20 / 3600, t.regenKwh, 0.005)
        assertEquals(10 * min, t.end)
        assertTrue(r.charges.isEmpty())        // the regen while stopped was too short to look like charging
    }

    @Test fun shuntingInADrivewayIsNotATrip() {
        val r = Rec()
        r.run(0, 30 * sec) { TripSample(it, gear = Gear.R, speedKmh = 3.0) }
        r.run(30 * sec, 5 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0) }
        assertTrue(r.trips.isEmpty())
    }

    @Test fun silenceClosesATripAtItsLastReading() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, odometerKm = 500.0 + it / 60_000.0) }
        // the car (and Nova) went off; readings come back the next day
        r.det.feed(TripSample(24 * 60 * min, gear = Gear.P, speedKmh = 0.0, odometerKm = 505.0))
        assertEquals(1, r.trips.size)
        assertTrue(r.trips[0].end < 5 * min)
        assertEquals(5.0, r.trips[0].distanceKm, 0.1)
        // empty samples (no source live) close it too, via tick
        val r2 = Rec()
        r2.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0) }
        r2.run(5 * min, 20 * min, step = 30 * sec) { TripSample(it) }
        assertEquals(1, r2.trips.size)
    }

    @Test fun odometerZeroAndJumpsAreIgnored() {
        val r = Rec()
        // the source reports 0 km at first, then the real odometer; a bad frame jumps 900 km mid-drive
        r.run(0, 10 * min) { t ->
            val odo = when {
                t < 30 * sec -> 0.0
                t in 5 * min until 5 * min + 10 * sec -> 2100.0
                else -> 1200.0 + t / 60_000.0
            }
            TripSample(t, gear = Gear.D, speedKmh = 60.0, odometerKm = odo)
        }
        r.run(10 * min, 14 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, odometerKm = 1210.0) }
        assertEquals(1, r.trips.size)
        assertTrue(r.trips[0].fromOdometer)
        assertEquals(9.3, r.trips[0].distanceKm, 0.3)   // from the first real reading, the jump left out
        assertTrue(TripDetector.odoJumped(1000.0, 1006.0, 0))
        assertFalse(TripDetector.odoJumped(1000.0, 1006.0, 5 * min))
    }

    @Test fun staleOdometerAtShiftDoesNotDoubleSinceCharge() {
        val r = Rec()
        val start = 1_700_000_000_000L
        r.run(0, 10 * sec) { t ->
            driveReading(start + t, 0.0, if (t < 6 * sec) 998.0 else 1000.0)
        }
        assertEquals(0.0, r.det.live()!!.km, 0.001)
        r.run(10 * sec, 130 * sec) { t -> driveReading(start + t, 60.0, 1000.0 + (t - 10000) / 60000.0) }
        r.run(130 * sec, 330 * sec) { t ->
            TripSample(start + t, gear = Gear.P, speedKmh = 0.0, odometerKm = 1002.0)
        }
        val zone = java.time.ZoneOffset.UTC
        val day = java.time.Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val stats = tripWindow(r.trips, day, zone, "Since charge", start - sec).stats
        assertEquals(1, stats.drives.size)
        assertEquals(2.0, stats.km, 0.001)
        assertTrue(r.trips.single().fromOdometer)
    }

    private fun driveReading(at: Long, speed: Double, odo: Double) =
        TripSample(at, gear = Gear.D, speedKmh = speed, odometerKm = odo)

    @Test fun earlyCorrectionRetainsDistanceAlreadyDriven() {
        val r = Rec()
        r.run(0, 2 * min + sec) { t ->
            driveReading(t, 60.0, if (t < 6 * sec) 998.0 else 1000.0 + t / 60000.0)
        }
        assertEquals(2.0, r.det.live()!!.km, 0.001)
    }

    @Test fun roundedOdometerAndDelayedUpdatesStillCount() {
        for (step in listOf(1.0, 1.609344)) {
            val r = Rec()
            r.det.feed(driveReading(0, 30.0, 1000.0))
            r.det.feed(driveReading(2 * sec, 30.0, 1000.0 + step))
            r.det.feed(driveReading(3 * min, 30.0, 1000.0 + 2 * step))
            assertEquals(2 * step, r.det.live()!!.km, 0.001)
        }
    }

    @Test fun exactDuplicatesCountOnceAndOverlapsKeepBothDrives() {
        val a = Trip(1000, 9000, 2.0, true, 0.5, 0.1)
        val b = a.copy(start = 2000, end = 3000, distanceKm = 1.0)
        val c = a.copy(distanceKm = 3.0)
        val next = a.copy(start = 9000, end = 11000)
        val data = TripStore.Data(listOf(next, b, a, c, a.copy()))
        val saved = TripStore.decode(TripStore.encode(data)).trips
        assertEquals(listOf(next, b, a, c), saved)
        assertEquals(setOf(a, b, c), overlappingDrives(saved))
        assertEquals(8.0, DriveStats(saved).km, 0.001)
    }

    @Test fun briefParkRemainsOneDriveWithBothLegs() {
        val r = Rec()
        r.run(0, min) { driveReading(it, 60.0, 1000.0 + it / 60000.0) }
        r.run(min, 2 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, odometerKm = 1001.0) }
        r.run(2 * min, 3 * min) { driveReading(it, 60.0, 1001.0 + (it - 2 * min) / 60000.0) }
        r.run(3 * min, 7 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, odometerKm = 1002.0) }
        assertEquals(2.0, r.trips.single().distanceKm, 0.001)
    }

    @Test fun pickDistancePrefersOdometerForLongTrips() {
        assertEquals(12.0 to true, TripDetector.pickDistance(12.0, 11.6))
        assertEquals(0.8 to false, TripDetector.pickDistance(0.0, 0.8))   // odometer counts whole km
        assertEquals(1.0 to true, TripDetector.pickDistance(1.0, 0.0))    // no speed at all
        assertEquals(3.2 to false, TripDetector.pickDistance(null, 3.2))
    }

    @Test fun chargingSessionFromTheCarsFlag() {
        val r = Rec()
        r.run(0, 1 * min) { TripSample(it, gear = Gear.P, powerKw = 0.0, soc = 40.0, charging = false) }
        // 1 hour at 7.2 kW AC, SOC 40 -> 47
        r.run(1 * min, 61 * min, step = 5 * sec) { t ->
            TripSample(t, gear = Gear.P, powerKw = 7.2, soc = 40.0 + (t - min) / 60_000.0 * 7 / 60, charging = true)
        }
        r.run(61 * min, 65 * min) { TripSample(it, gear = Gear.P, powerKw = 0.0, soc = 47.0, charging = false) }
        assertEquals(1, r.charges.size)
        val c = r.charges[0]
        assertEquals(1 * min, c.start)
        assertEquals(7.2, c.addedKwh, 0.02)
        assertFalse(c.estimated)
        assertEquals(7.2, c.peakKw, 1e-9)
        assertFalse(c.dc)
        assertEquals(40.0, c.socStart!!, 1e-9)
        assertEquals(47.0, c.socEnd!!, 0.01)
        assertTrue(c.curveKw.size in 2..TripDetector.CURVE_POINTS)
        assertTrue(c.curveKw.all { it in 7.0f..7.3f })
        assertNull(c.cost)
    }

    @Test fun dcChargingFromPowerAloneWithCostAndLongCurve() {
        val r = Rec()
        r.det.pricePerKwh = 0.5
        // no charging flag at all (supervisor path): power in while parked; 3 hours to test the curve cap
        r.run(0, 180 * min, step = 2 * sec) { t -> TripSample(t, powerKw = if (t < 30 * min) 150.0 else 20.0, soc = 10.0 + t / 180.0 / 60_000.0 * 80) }
        r.run(180 * min, 185 * min) { TripSample(it, powerKw = 0.0, soc = 90.0) }
        assertEquals(1, r.charges.size)
        val c = r.charges[0]
        assertTrue(c.dc)
        assertEquals(150.0, c.peakKw, 1e-9)
        // the first 30 s only counts once it's clearly charging; the energy still mostly counts
        assertEquals(150.0 * 0.5 + 20.0 * 2.5, c.addedKwh, 1.5)
        assertEquals(c.addedKwh * 0.5, c.cost!!, 1e-9)
        assertTrue(c.curveKw.size <= TripDetector.CURVE_POINTS)
        assertTrue(c.curveKw.size >= 40)
        assertEquals(150f, c.curveKw.first(), 1f)
        assertEquals(20f, c.curveKw.last(), 1f)
    }

    @Test fun chargingWithoutPowerIsEstimatedFromSoc() {
        val r = Rec()
        r.run(0, 30 * min) { t -> TripSample(t, soc = 50.0 + t / 60_000.0 / 3, driveState = 2) }
        r.run(30 * min, 35 * min) { TripSample(it, soc = 60.0, driveState = 0) }
        assertEquals(1, r.charges.size)
        assertTrue(r.charges[0].estimated)
        assertEquals(10.0, r.charges[0].addedKwh, 0.3)   // ~10 % of 100 kWh
    }

    @Test fun drivingOffEndsChargingAndStartsATrip() {
        val r = Rec()
        r.run(0, 10 * min) { TripSample(it, gear = Gear.P, powerKw = 11.0, charging = true) }
        r.run(10 * min, 20 * min) { TripSample(it, gear = Gear.D, speedKmh = 40.0, powerKw = -8.0, charging = false) }
        assertEquals(1, r.charges.size)
        assertNotNull(r.det.live()?.takeIf { it.trip })
        // plugging in ends the drive at once
        r.run(20 * min, 21 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, powerKw = 0.0, charging = false) }
        r.run(21 * min, 40 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, powerKw = 7.0, charging = true) }
        assertEquals(1, r.trips.size)
        assertEquals(20 * min, r.trips[0].end)
        assertEquals(false, r.det.live()?.trip)
    }

    @Test fun openRecordsSurviveARestart() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, odometerKm = 100.0 + it / 60_000.0) }
        val saved = TripStore.decode(TripStore.encode(TripStore.Data(open = r.det.openToJson()))).open
        assertNotNull(saved)
        // back within minutes: the trip carries on
        val r2 = Rec()
        r2.det.restoreOpen(saved, 5 * min + 30 * sec)
        r2.run(5 * min + 30 * sec, 10 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, odometerKm = 100.0 + it / 60_000.0) }
        r2.run(10 * min, 14 * min) { TripSample(it, speedKmh = 0.0, odometerKm = 110.0, driveState = 0) }
        assertEquals(1, r2.trips.size)
        assertEquals(0L, r2.trips[0].start)
        assertEquals(10.0, r2.trips[0].distanceKm, 0.1)
        assertEquals(12.0 * (9.5 / 60), r2.trips[0].usedKwh, 0.05)   // the 30 s off isn't guessed
        // back the next day: closed at its last reading
        val r3 = Rec()
        r3.det.restoreOpen(saved, 24 * 60 * min)
        assertEquals(1, r3.trips.size)
        assertNull(r3.det.live())
    }

    @Test fun storeRoundTripKeepsRecordsAndCaps() {
        val trips = List(TripStore.MAX_TRIPS + 20) { i ->
            Trip(1_700_000_000_000 + i, 1_700_000_600_000 + i, 12.345, i % 2 == 0, 2.5, 0.4, 80.0, 75.5, if (i % 3 == 0) null else -3.2)
        }
        val charges = List(TripStore.MAX_CHARGES + 5) { i ->
            ChargeSession(1_700_000_000_000 + i, 1_700_003_600_000, 33.333, i == 1, 20.0, null, 55.55, List(120) { it * 0.5f }, if (i == 0) 9.99 else null)
        }
        val text = TripStore.encode(TripStore.Data(trips, charges))
        assertTrue("compact: ${text.length}", text.length < 400_000)
        val back = TripStore.decode(text)
        assertEquals(TripStore.MAX_TRIPS, back.trips.size)
        assertEquals(TripStore.MAX_CHARGES, back.charges.size)
        assertEquals(trips[0], back.trips[0])
        assertEquals(trips[3], back.trips[3])
        assertEquals(charges[0].copy(curveKw = emptyList()), back.charges[0].copy(curveKw = emptyList()))
        assertEquals(charges[0].curveKw, back.charges[0].curveKw)
        assertEquals(charges[1], back.charges[1])
        assertNull(back.open)

        val f = File.createTempFile("trips", ".json")
        try {
            TripStore.save(f, back)
            assertEquals(back.trips, TripStore.load(f).trips)
            assertFalse(File(f.parentFile, f.name + ".tmp").exists())
        } finally { f.delete() }
    }

    @Test fun storeSurvivesDamage() {
        assertTrue(TripStore.decode(null).trips.isEmpty())
        assertTrue(TripStore.decode("{not json").trips.isEmpty())
        val d = TripStore.decode("""{"v":1,"trips":[{"s":1,"e":2,"km":3.0},{"s":"x"}],"charges":[{"s":1}]}""")
        assertEquals(1, d.trips.size)
        assertEquals(3.0, d.trips[0].distanceKm, 0.0)
        assertTrue(d.charges.isEmpty())
        assertTrue(TripStore.load(File("/nonexistent/trips.json")).trips.isEmpty())
    }

    @Test fun curveBuilderStaysUnderCap() {
        val b = CurveBuilder(max = 10, bucketMs = 1000)
        for (i in 0 until 1000) b.add(i * 1000L, i.toDouble())
        val c = b.result()
        assertTrue(c.size in 5..10)
        assertTrue(c.zipWithNext().all { (a, b) -> b >= a })   // still rising, in order
    }

    @Test fun wallClockJumpAtALightDoesNotSplitTheTrip() {
        val r = Rec()
        val jump = 60 * min   // the ICC sets its clock from GPS while the car waits at a light
        var mono = 0L
        fun at(t: Long) = if (t < 6 * min) t else t + jump
        r.run(0, 5 * min) { t -> mono = t; TripSample(at(t), mono = t, speedKmh = 50.0, powerKw = -10.0) }
        r.run(5 * min, 6 * min + 30 * sec) { t -> TripSample(at(t), mono = t, gear = Gear.D, speedKmh = 0.0) }
        r.run(6 * min + 30 * sec, 10 * min) { t -> TripSample(at(t), mono = t, speedKmh = 50.0, powerKw = -10.0) }
        r.run(10 * min, 14 * min) { t -> TripSample(at(t), mono = t, gear = Gear.P, speedKmh = 0.0) }
        assertEquals(1, r.trips.size)
        // ten minutes long, placed on the corrected clock
        assertEquals(10 * min, r.trips[0].durationMs)
        assertEquals(jump, r.trips[0].start)
        assertEquals(jump + 10 * min, r.trips[0].end)
    }

    /** Drives 20 min with the clock [ahead] of the never-jumping one; the starts it showed on the way, then the finished trip's. */
    private fun startsWith(ahead: (mono: Long, reading: Int) -> Long): List<Long> {
        val r = Rec()
        val starts = ArrayList<Long>()
        var t = 0L
        while (t < 20 * min) {
            r.det.feed(TripSample(t + ahead(t, starts.size), mono = t, gear = Gear.D, speedKmh = 60.0))
            starts += r.det.live()!!.also { assertEquals(0L, it.sinceMono) }.since
            t += 2 * sec
        }
        // what a restart takes back, and the finished trip, have the same start
        starts += r.det.openToJson()!!.getJSONObject("trip").getLong("s")
        r.det.closeAll(Long.MAX_VALUE)
        starts += r.trips.single().start
        return starts
    }

    /** The start names the trip's route (TripRoutes): it moves once when the clock is set, not with every reading. */
    @Test fun aClockSetInMidTripMovesTheStartOnce() {
        // the two clocks don't tick over at the same moment, so what is worked out from them wavers by 1 ms
        val s = startsWith { mono, i -> (if (mono < 10 * min) 0L else 60 * min) + i % 2 }
        assertEquals("$s", listOf(0L, 60 * min), s.distinct())
        assertEquals("never moves back", s.sorted(), s)
        // a jump right at the edge of what counts as one: once at most
        val edge = startsWith { mono, i -> if (mono < min) 0L else 4_999L + i % 2 }
        assertTrue("${edge.distinct()}", edge.distinct().size <= 2 && edge.sorted() == edge)
        assertEquals("no jump, no move", listOf(0L), startsWith { _, i -> (i % 2).toLong() }.distinct())
    }

    /** TripRoutes deletes routes without a trip once this is loaded: the drive the car's sleep cut off must be back by then. */
    @Test fun loadedOnlyOnceTheOpenTripIsBack() {
        val start = File("src/main/java/org/oceanlive/nova/car/TripLog.kt").readText().substringAfter("fun start(context: Context) {").substringBefore("while (true)")
        assertEquals(1, start.split("loaded = true").size - 1)
        assertTrue(start.indexOf("restoreOpen(") in 0 until start.indexOf("loaded = true"))
    }

    @Test fun clockSetRightWhileChargingKeepsTheSessionsLength() {
        val r = Rec()
        val jump = 90 * min
        fun at(t: Long) = if (t < 20 * min) t else t + jump
        r.run(0, 60 * min, step = 5 * sec) { TripSample(at(it), mono = it, gear = Gear.P, powerKw = 7.2, charging = true) }
        r.run(60 * min, 65 * min) { TripSample(at(it), mono = it, gear = Gear.P, powerKw = 0.0, charging = false) }
        assertEquals(1, r.charges.size)
        assertEquals(60 * min - 5 * sec, r.charges[0].durationMs)
        assertEquals(jump, r.charges[0].start)
    }

    private fun charging(at: Long, kw: Double = 7.2, mono: Long = at) = TripSample(at, mono = mono, gear = Gear.P, powerKw = kw, charging = kw > 0)

    /** What is said on the card is for the charge of its plug: before it is recorded, while it runs, once it ended, and never for another. */
    @Test fun eachPlugHasItsOwnCharge() {
        val done = mutableListOf<ChargeSession>(); val det = TripDetector(100.0).also { it.onCharge = { c -> done += c } }
        fun run(from: Long, to: Long, kw: Double) { var t = from; while (t < to) { det.feed(charging(t, kw)); det.matchPlug(t); t += 5 * sec } }
        run(0, min, 0.0)
        val a = det.plugged(min); assertEquals("not recorded yet", a, det.pendingPlug); assertFalse(det.plugSaid(a, null, .3))
        run(min, 20 * min, 7.2)
        assertNull(det.pendingPlug); assertTrue(det.plugSaid(a, null, .3)); assertEquals(.3, det.live()!!.session!!.detail.rate!!, 1e-9); assertEquals(listOf(a), det.live()!!.plugs)
        assertEquals("a pause is no new plug", a, det.plugged(20 * min))
        run(20 * min, 60 * min, 0.0)
        assertEquals(1, done.size); assertFalse(det.plugSaid(a, null, .5)); assertEquals(done[0].start, det.plugStart(a))
        val b = det.plugged(60 * min); assertNotEquals(a, b); run(60 * min, 70 * min, 7.2)
        assertFalse("the first card's price isn't the second charge's", det.plugSaid(a, null, .9)); assertNull(det.live()!!.session!!.detail.rate); assertTrue(det.plugSaid(b, null, .4))
    }

    /** From one charger to the next within the two minutes a pause may take: two charges, each with its price. */
    @Test fun theCableOutEndsTheCharge() {
        val done = mutableListOf<ChargeSession>(); val det = TripDetector(100.0).also { it.onCharge = { c -> done += c } }
        fun run(from: Long, to: Long, kw: Double, out: Boolean = false) { var t = from; while (t < to) { det.feed(charging(t, kw)); if (out) det.unplugged(); det.matchPlug(t); t += 5 * sec } }
        run(0, min, 0.0); val a = det.plugged(min); run(min, 20 * min, 7.2); det.plugSaid(a, null, .3)
        det.unplugged(); assertTrue("it still charges", done.isEmpty())
        run(20 * min, 20 * min + 30 * sec, 0.0); assertTrue("only a pause", done.isEmpty())
        run(20 * min + 30 * sec, 20 * min + 40 * sec, 0.0, out = true); assertEquals(1, done.size); assertEquals(.3, done[0].detail.rate!!, 1e-9)
        val b = det.plugged(20 * min + 40 * sec); assertNotEquals(a, b); run(20 * min + 40 * sec, 40 * min, 7.2)
        assertTrue(det.plugSaid(b, null, .6)); assertEquals(.3, done[0].detail.rate!!, 1e-9); assertEquals(.6, det.live()!!.session!!.detail.rate!!, 1e-9)
    }

    /** The adapter still says "charging" for a while after the cable is out. */
    @Test fun theAdapterDoesntKeepAChargeWithoutItsCable() {
        val done = mutableListOf<ChargeSession>(); val det = TripDetector(100.0).also { it.onCharge = { c -> done += c } }
        fun both(at: Long, kw: Double, on: Boolean) = TripSample(at, mono = at, gear = Gear.P, powerKw = kw, charging = on, driveState = 2)
        var t = 0L; while (t < 10 * min) { det.feed(both(t, 7.2, true)); if (t == 0L) det.plugged(t); t += 5 * sec }
        det.feed(both(t, 0.0, false).cableOut()); det.unplugged(); assertEquals(1, done.size)
        det.feed(both(t + 5 * sec, 0.0, false).cableOut()); assertNull("none begins of it", det.live())
    }

    @Test fun aPlugWithoutAChargeIsGivenUp() {
        val gone = mutableListOf<Long>(); val det = TripDetector(100.0).also { it.onPlugGone = { p -> gone += p } }
        det.feed(charging(0, 0.0)); val a = det.plugged(0); det.matchPlug(4 * min); assertNull(det.pendingPlug); assertEquals(listOf(a), gone)
        det.feed(charging(5 * min)); det.matchPlug(5 * min); assertFalse(det.plugSaid(a, null, .3)); assertEquals(emptyList<Long>(), det.live()!!.plugs)
        // cut out at once: too little to keep, and its card goes too
        val b = det.plugged(5 * min); det.feed(charging(5 * min + 5 * sec, 0.0)); det.unplugged(); assertEquals(listOf(a, b), gone); assertNull(det.plugStart(b))
        // pulled before the recorder had it, and in again: another plug with a charge of its own
        val c = det.plugged(6 * min); det.unplugged(); assertEquals(listOf(a, b, c), gone); val d = det.plugged(6 * min + 20 * sec); assertNotEquals(c, d)
        det.feed(charging(6 * min + 20 * sec)); det.matchPlug(6 * min + 20 * sec); assertFalse(det.plugSaid(c, null, .9)); assertTrue(det.plugSaid(d, null, .4))
    }

    /** The clock is set right while a price is typed: it is still this charge's. */
    @Test fun aPriceOutlivesAClockSetRight() {
        val det = TripDetector(100.0); det.feed(charging(0)); val a = det.plugged(0); det.feed(charging(90 * min, mono = 5 * sec))
        assertNotEquals(0L, det.live()!!.since); assertTrue(det.plugSaid(a, null, .3)); assertEquals(.3, det.live()!!.session!!.detail.rate!!, 1e-9)
    }

    @Test fun standingWithTheAdaptersDrivingFlagIsParked() {
        // the adapter says "driving" for three minutes after the car last moved; the speed knows better
        assertFalse(TripSample(0, speedKmh = 0.0, driveState = 1).moving)
        assertTrue(TripSample(0, driveState = 1).moving)
        assertTrue(TripSample(0, gear = Gear.D, speedKmh = 0.0, driveState = 1).moving)
    }

    @Test fun regenThatLooksLikeChargingDoesNotEndTheTrip() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, driveState = 1) }
        r.run(5 * min, 7 * min) { TripSample(it, speedKmh = 60.0, powerKw = 15.0, charging = true, driveState = 2) }
        assertEquals(0, r.trips.size)
        assertEquals(true, r.det.live()?.trip)
        assertTrue(r.charges.isEmpty())
    }

    @Test fun aGapInALatchedRateGivesTwoSessionsThatDontOverlap() {
        val r = Rec()
        fun soc(t: Long) = 40.0 + t / 60_000.0 / 6
        r.run(0, 30 * min, step = 10 * sec) { TripSample(it, gear = Gear.P, speedKmh = 0.0, soc = soc(it), chargeRateKw = 11.0) }
        r.run(45 * min, 75 * min, step = 10 * sec) { TripSample(it, gear = Gear.P, speedKmh = 0.0, soc = soc(it), chargeRateKw = 11.0) }
        r.run(75 * min, 80 * min, step = 10 * sec) { TripSample(it, gear = Gear.P, speedKmh = 0.0, soc = soc(75 * min), chargeRateKw = 0.0) }
        assertEquals(2, r.charges.size)
        assertTrue(r.charges[1].start >= 45 * min)
        assertTrue(r.charges[0].end <= 30 * min)
    }

    @Test fun batterySizeChangedWhileRecording() {
        val r = Rec()
        r.run(0, 30 * min) { t -> TripSample(t, soc = 50.0 + t / 60_000.0 / 3, driveState = 2) }
        r.det.capacityKwh = 50.0
        r.run(30 * min, 35 * min) { TripSample(it, soc = 60.0, driveState = 0) }
        assertEquals(5.0, r.charges[0].addedKwh, 0.2)
    }

    @Test fun aFailedWriteIsReported() {
        val gone = File("/nonexistent/trips.json")
        assertFalse(TripStore.save(gone, TripStore.Data()))
        assertFalse(TripStore.saveOpen(gone, org.json.JSONObject().put("trip", 1)))
        assertTrue(TripStore.saveOpen(gone, null))   // nothing to remove
    }

    @Test fun latchedHeadUnitRateIsNoEnergyAndEndsWhenSocStopsRising() {
        val r = Rec()
        // driving with the last logged plugged rate still latched: no regen from it
        r.run(0, 10 * min) { TripSample(it, speedKmh = 50.0, gear = Gear.D, odometerKm = 100.0 + it / 72_000.0, soc = 60.0, chargeRateKw = 11.0) }
        r.run(10 * min, 14 * min) { TripSample(it, gear = Gear.P, speedKmh = 0.0, odometerKm = 108.3, soc = 60.0, chargeRateKw = 11.0) }
        assertEquals(1, r.trips.size)
        assertEquals(0.0, r.trips[0].regenKwh, 1e-9)
        // the log said 11 kW, SOC rises for an hour, then the car is unplugged without a "0" line: flat SOC for 2 h
        r.det.feed(TripSample(14 * min, gear = Gear.P, speedKmh = 0.0, soc = 60.0, chargeRateKw = 0.0))
        r.run(15 * min, 75 * min, step = 10 * sec) { t -> TripSample(t, gear = Gear.P, speedKmh = 0.0, soc = 60.0 + (t - 15 * min) / 60_000.0 / 6, chargeRateKw = 11.0) }
        r.run(75 * min, 200 * min, step = 10 * sec) { TripSample(it, gear = Gear.P, speedKmh = 0.0, soc = 70.0, chargeRateKw = 11.0) }
        assertEquals(1, r.charges.size)
        val c = r.charges[0]
        assertTrue(c.estimated)                      // from the SOC, not the latched rate
        assertEquals(10.0, c.addedKwh, 0.3)          // 10 % of 100 kWh
        assertTrue(c.end <= 76 * min)                // ended where the SOC last rose
        assertNull(r.det.live())                     // and the stale rate doesn't open a new session
    }

    @Test fun restoredStateFromTheFutureIsClosed() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, odometerKm = 500.0 + it / 60_000.0) }
        val saved = r.det.openToJson()
        val r2 = Rec()
        r2.det.restoreOpen(saved, now = -60 * min)   // booted with the clock an hour behind
        assertEquals(1, r2.trips.size)
        assertNull(r2.det.live())
    }

    @Test fun openStateAlreadyInTheHistoryIsNotReopened() {
        val r = Rec()
        r.run(0, 5 * min) { TripSample(it, speedKmh = 60.0, powerKw = -12.0, odometerKm = 500.0 + it / 60_000.0) }
        val open = r.det.openToJson()
        val done = TripStore.Data(trips = listOf(Trip(0, 5 * min, 5.0, true, 1.0, 0.0)))
        assertNull(TripStore.withoutFinished(open, done))
        assertNotNull(TripStore.withoutFinished(open, TripStore.Data()))
        val f = File.createTempFile("trips_open", ".json")
        try {
            TripStore.saveOpen(f, open)
            assertEquals(open.toString(), TripStore.loadOpen(f).toString())
            TripStore.saveOpen(f, null)
            assertFalse(f.exists())
        } finally { f.delete() }
    }

    // ---- with the bridge's readings (icc/BackgroundCar.kt): no adapter

    /** The car as the bridge reads it, standing at [odo] with [soc] %. */
    private fun still(at: Long, soc: Double, kw: Double = -0.4, charging: Boolean = false, count: Double = 20.0, odo: Double = 1000.0, mono: Long = at) =
        TripSample(at, mono = mono, gear = Gear.P, speedKmh = 0.0, powerKw = kw, odometerKm = odo, soc = soc, charging = charging, driveState = 0, chargerKwh = count)
    /** The head unit alone, the bridge asleep: gear and odometer, nothing of the battery. */
    private fun dark(at: Long) = TripSample(at, gear = Gear.P, speedKmh = 0.0, odometerKm = 1000.0, driveState = 0)

    private fun Rec.grows(): Rec = apply { det.onChargeGrown = { old, c -> assertEquals(charges.last(), old); charges[charges.lastIndex] = c }; det.pricePerKwh = .5 }

    @Test fun thePowersMarkTellsThePackFromAChargeRate() {
        val from = mapOf(CarKeys.POWER_KW to org.oceanlive.nova.FieldSource.HEAD_UNIT)
        val pack = mapOf(CarKeys.POWER_KW to -15.0, CarKeys.POWER_IS_PACK to 1.0)
        for (source in listOf(org.oceanlive.nova.Source.HEAD_UNIT, org.oceanlive.nova.Source.HEAD_UNIT_OBD)) {
            assertTrue(TripLog.powerIsChargeRate(source, from, mapOf(CarKeys.POWER_KW to 11.0)))
            assertFalse(TripLog.powerIsChargeRate(source, from, pack))
        }
        assertFalse(TripLog.powerIsChargeRate(org.oceanlive.nova.Source.HEAD_UNIT_OBD, mapOf(CarKeys.POWER_KW to org.oceanlive.nova.FieldSource.OBD), mapOf(CarKeys.POWER_KW to -9.0)))
        val s = TripLog.sampleOf(pack + (CarKeys.CHARGER_KWH to 4.5), null, null, chargeRate = false, at = 1, mono = 1)
        assertEquals(-15.0, s.powerKw!!, 0.0); assertNull(s.chargeRateKw); assertEquals(4.5, s.chargerKwh!!, 0.0)
    }

    @Test fun aCountsGrowth() {
        val c = GrowingCount()
        assertNull(c.grown)
        c.add(null); c.add(Double.NaN); c.add(-1.0); assertNull(c.grown)
        c.add(20.0); assertEquals(0.0, c.grown!!, 0.0)
        c.add(21.5); assertEquals(1.5, c.grown!!, 1e-9)
        // the car starts it anew with the session
        c.add(0.0); c.add(2.0); assertEquals(3.5, c.grown!!, 1e-9)
    }

    @Test fun theChargersOwnCountOnlyWhenItMakesSense() {
        fun charged(count: (Double) -> Double): ChargeSession {
            val r = Rec().grows()
            r.run(0, 60 * min) { still(it, 50.0 + it / 60_000.0 / 60 * 10, 10.0, true, count(it / 3_600_000.0)) }
            r.run(60 * min, 65 * min) { still(it, 60.0, count = count(1.0)) }
            return r.charges.single()
        }
        val good = charged { 20.0 + 11.5 * it }
        assertEquals(10.0, good.addedKwh, .05); assertEquals(11.5, good.takenKwh!!, .05); assertEquals(5.75, good.cost!!, .05)
        // a count that stands still, or runs away, isn't one of kWh from the charger
        for (bad in listOf(charged { 20.0 }, charged { 20.0 + 400 * it })) { assertNull(bad.takenKwh); assertEquals(5.0, bad.cost!!, .05) }
    }

    /** The screen sleeps in the locked car while it charges at home all night: one charge, roughly, with what was seen of it. */
    @Test fun aChargeWhileTheScreenSleptIsWrittenDown() {
        val r = Rec().grows()
        r.run(0, 5 * min) { still(it, 50.0, 7.0, true, 20.0 + it / 3_600_000.0 * 7) }
        // seven hours without a word; then still charging, and unplugged a while later
        r.run(425 * min, 435 * min) { still(it, 80.0, 7.0, true, 50.0 + (it - 425 * min) / 3_600_000.0 * 7) }
        r.run(435 * min, 440 * min) { still(it, 81.0, count = 51.2) }
        assertEquals(1, r.charges.size)
        val c = r.charges[0]
        assertEquals(0L, c.start); assertEquals(435 * min, c.end, 10 * sec)
        assertEquals(50.0, c.socStart!!, 0.0); assertEquals(81.0, c.socEnd!!, 0.0)
        assertEquals("30 % of 100 kWh, and what was measured", 31.7, c.addedKwh, .3)
        assertTrue(c.estimated && c.unseen); assertEquals(7.0, c.peakKw, 0.0); assertNull(c.takenKwh)
        assertTrue("no curve with a hole in it", c.curveKw.isEmpty())
        assertEquals(c.addedKwh * .5, c.cost!!, .15)
    }

    @Test fun pluggedInAfterTheScreenWentDark() {
        val r = Rec().grows()
        r.run(0, 5 * min) { still(it, 50.0) }
        r.run(5 * min, 300 * min, step = 60 * sec) { dark(it) }          // awake enough for the gear, the bridge isn't asked
        assertTrue(r.charges.isEmpty())
        r.run(300 * min, 305 * min) { still(it, 78.0) }
        val c = r.charges.single()
        assertEquals(28.0, c.addedKwh, .01); assertTrue(c.unseen); assertEquals(0.0, c.peakKw, 0.0)
        assertEquals(300 * min, c.end); assertNull(r.det.live())
    }

    @Test fun nothingIsMadeUp() {
        fun after(soc: Double, odo: Double = 1000.0, bridge: Boolean = true): Int {
            val r = Rec().grows()
            r.run(0, 5 * min) { still(it, 50.0) }
            r.run(300 * min, 305 * min) { t -> still(t, soc, odo = odo).let { if (bridge) it else it.copy(chargerKwh = null) } }
            return r.charges.size
        }
        assertEquals(1, after(60.0))
        assertEquals("the battery settled", 0, after(52.0))
        assertEquals("emptier", 0, after(48.0))
        assertEquals("somebody drove it meanwhile", 0, after(60.0, odo = 1008.0))
        assertEquals("another source, a few percent apart", 0, after(60.0, bridge = false))
        // the bridge read a drive in between: what was before it doesn't count any more
        val r = Rec().grows()
        r.run(0, 5 * min) { still(it, 50.0) }
        r.run(5 * min, 6 * min) { still(it, 50.0, -9.0).copy(gear = Gear.D, speedKmh = 30.0) }
        assertNull(r.det.rest)
        r.run(6 * min, 8 * min) { dark(it) }; r.run(8 * min, 20 * min) { still(it, 60.0) }
        assertTrue(r.charges.isEmpty())
    }

    /** Off in the morning before the bridge is up: the night's charge ends where the drive begins. */
    @Test fun aChargeTheDriverDroveOffFrom() {
        val r = Rec().grows()
        r.run(0, 5 * min) { still(it, 50.0) }
        r.run(600 * min, 603 * min) { TripSample(it, gear = Gear.D, speedKmh = 40.0, odometerKm = 1000.0 + (it - 600 * min) / 90_000.0, driveState = 1) }
        assertTrue(r.charges.isEmpty())
        r.run(603 * min, 615 * min) { still(it, 79.0, -9.0, odo = 1002.0 + (it - 603 * min) / 90_000.0).copy(gear = Gear.D, speedKmh = 40.0) }
        val c = r.charges.single()
        assertEquals(29.0, c.addedKwh, .01); assertEquals(600 * min, c.end); assertTrue(c.unseen)
        assertNotNull("the drive goes on", r.det.live()); assertTrue(r.det.live()!!.trip)
    }

    /** The head unit restarts between the two: what it last read is kept with the open state, also when nothing is open. */
    @Test fun aChargeAcrossARestart() {
        val r = Rec().grows()
        r.run(0, 5 * min) { still(it, 50.0) }
        val saved = org.json.JSONObject(r.det.openToJson()!!.toString())
        assertFalse(saved.has("trip") || saved.has("charge"))
        val kept = TripStore.withoutFinished(saved, TripStore.Data())!!
        val r2 = Rec().grows()
        r2.det.restoreOpen(kept, now = 400 * min)
        r2.run(400 * min, 401 * min) { dark(it).copy(mono = it - 399 * min, soc = null) }          // the bridge isn't up yet
        r2.run(401 * min, 405 * min) { still(it, 70.0, mono = it - 399 * min) }
        assertEquals(20.0, r2.charges.single().addedKwh, .01)
        // cut off on the way home: the trip's own last readings stand for it
        val r3 = Rec()
        r3.run(0, 5 * min) { TripSample(it, gear = Gear.D, speedKmh = 60.0, powerKw = -12.0, odometerKm = 995.0 + it / 60_000.0, soc = 50.0, chargerKwh = 20.0) }
        val r4 = Rec().grows()
        r4.det.restoreOpen(org.json.JSONObject(r3.det.openToJson()!!.toString()), now = 400 * min)
        r4.run(400 * min, 402 * min) { still(it, 75.0, odo = 1000.0) }
        assertEquals(1, r4.trips.size); assertEquals(25.0, r4.charges.single().addedKwh, .01)
    }

    @Test fun theNewFieldsAreKeptAndOldFilesStillRead() {
        val c = ChargeSession(1_000, 5_000, 30.5, true, 50.0, 80.0, 0.0, emptyList(), 4.5, takenKwh = 33.25, unseen = true)
        assertEquals(listOf(c), TripStore.decode(TripStore.encode(TripStore.Data(charges = listOf(c)))).charges)
        val old = TripStore.decode("""{"v":1,"charges":[{"s":1,"e":2,"kwh":3.0,"est":false,"pk":7.2,"c":[]}]}""").charges.single()
        assertNull(old.takenKwh); assertFalse(old.unseen)
        // a charge that runs keeps its count over a restart
        val r = Rec(); r.run(0, 30 * min) { still(it, 50.0, 10.0, true, 20.0 + it / 3_600_000.0 * 11) }
        assertEquals(5.5, r.det.live()!!.takenKwh!!, .1)
        val r2 = Rec(); r2.det.restoreOpen(org.json.JSONObject(r.det.openToJson()!!.toString()), now = 30 * min)
        r2.run(30 * min, 40 * min) { still(it, 55.0, 10.0, true, 20.0 + it / 3_600_000.0 * 11) }
        assertEquals(20 * 11 / 30.0, r2.det.live()!!.takenKwh!!, .1)
    }

    private fun assertEquals(want: Long, got: Long, off: Long) = assertTrue("$got, not $want", kotlin.math.abs(got - want) <= off)
}

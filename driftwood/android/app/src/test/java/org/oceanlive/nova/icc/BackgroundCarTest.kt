package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.ChargeSession
import org.oceanlive.nova.car.Trip
import org.oceanlive.nova.car.TripDetector
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.icc.BackgroundCar.Doing
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/** The one reader of the car in the background (icc/BackgroundCar.kt), with a pretend car and clock. */
class BackgroundCarTest {
    private var now = 10_000_000L
    private val batches = mutableListOf<List<String>>()
    private val at = mutableListOf<Long>()
    private var bridge = true
    private var asked = 0
    private var demo = false
    private var screen = true
    private var moving: BackgroundCar.Moving? = BackgroundCar.Moving(Gear.P, 0.0)
    private val page = HashMap<String, Pair<String, Long>>()
    private val car = hashMapOf(
        LiveCatalog.SOC_SHOWN to "71.9", LiveCatalog.RANGE to "310.4", LiveCatalog.RANGE_VALID to "1", LiveCatalog.CHARGE_KW to "-0.6",
        LiveCatalog.CHARGE_STATE to "0", LiveCatalog.CABLE to "0", ChargeStartStop.CONNECT_LAMP to "0", LiveCatalog.CHARGE_ADDED to "23.4",
        LiveCatalog.TIME_TO_LIMIT to "65535", LiveCatalog.CHARGE_LIMIT to "80", LiveCatalog.OUTSIDE to "4.0", LiveCatalog.OUTSIDE_VALID to "1",
    ).apply { BackgroundCar.TIRE_LAMPS.forEach { put(it, "0") } }

    private val reader = BackgroundCar.Reader(
        readBatch = { ps -> batches += ps.map { it.name }; at += now; ps.map { p -> car[p.name]?.let { VhalBridge.Result.Ok(it) } ?: VhalBridge.Result.Err("not available") } },
        available = { asked++; bridge }, moving = { moving }, screenOn = { screen }, demo = { demo }, page = { page[it] }, now = { now },
    )

    /** Looks as the thread does, for [ms]. */
    private fun run(ms: Long, each: () -> Unit = {}) { val end = now + ms; while (now < end) { each(); now += reader.look() } }
    private fun gaps() = at.zipWithNext { a, b -> b - a }
    private fun drive(kmh: Double = 60.0) { moving = BackgroundCar.Moving(Gear.D, kmh) }

    @Test fun oneRequestOfAtMostSixteenReadableNames() {
        assertTrue(BackgroundCar.NAMES.size <= VhalBridge.MAX_BATCH)
        assertEquals(BackgroundCar.NAMES.size, BackgroundCar.NAMES.toSet().size)
        for (n in BackgroundCar.NAMES) assertTrue(n, VhalProps.byName[n]?.let { VhalBridge.readable(it) && it.global } == true)
        assertTrue(VhalBridge.batchCommands(BackgroundCar.NAMES.map { VhalProps.byName.getValue(it) })!!.all { it.startsWith("GET") })
        reader.look()
        assertEquals(listOf(BackgroundCar.NAMES), batches)
    }

    /** Every build reads, and the trips say that it is a guess until it was compared on the road. */
    @Test fun aGuessUntilItWasComparedOnTheRoad() {
        assertFalse(BackgroundCar.CONFIRMED); assertEquals(!OwnerPreview.untriedCommands, OwnerPreview.tellsGuess(BackgroundCar.CONFIRMED))
        assertTrue("OwnerPreview.tellsGuess(org.oceanlive.nova.icc.BackgroundCar.CONFIRMED)" in java.io.File("src/main/java/org/oceanlive/nova/ui/TripsScreen.kt").readText())
        // without its thread it knows nothing
        assertTrue(BackgroundCar.signals().isEmpty()); assertNull(BackgroundCar.raw(LiveCatalog.SOC_SHOWN)); assertNull(BackgroundCar.doing)
    }

    @Test fun everyHalfMinuteInParkAndEveryFiveSecondsDriving() {
        run(5 * 60_000L)
        assertEquals(10, batches.count { LiveCatalog.SOC_SHOWN in it })
        // only whether it is plugged in is asked more often
        assertTrue(batches.count { LiveCatalog.CABLE in it } >= 60); assertTrue(batches.filter { LiveCatalog.SOC_SHOWN !in it }.all { it.size == 4 && LiveCatalog.CABLE in it })
        batches.clear(); at.clear(); drive()
        run(60_000L)
        assertTrue("at once, not at the next half minute", at.first() - now + 60_000 <= BackgroundCar.TICK_MS)
        assertTrue(gaps().toString(), gaps().all { it == BackgroundCar.BUSY_MS })
        // the tires and the weather only every half minute
        assertTrue(batches.count { BackgroundCar.TIRE_LAMPS[0] in it } in 2..3)
        assertTrue(batches.all { LiveCatalog.CHARGE_KW in it })
    }

    @Test fun everyFiveSecondsWhileCharging() {
        car[LiveCatalog.CABLE] = "2"; car[LiveCatalog.CHARGE_KW] = "7.2"
        run(35_000L)
        assertEquals(Doing.CHARGING, reader.doing)
        assertTrue(gaps().toString(), gaps().drop(1).all { it == BackgroundCar.BUSY_MS })
        // also with nobody in the car; and once it is done, that goes to sleep too
        screen = false; batches.clear()
        run(20 * 60_000L)
        assertEquals(20 * 12, batches.size)
        car[LiveCatalog.CHARGE_KW] = "0.0"
        run(60_000L); batches.clear(); asked = 0
        run(10 * 60_000L)
        assertEquals(Doing.ASLEEP, reader.doing); assertTrue(batches.isEmpty()); assertEquals(0, asked)
    }

    /** The driver gets out, the screen goes dark, and only then the cable goes in. */
    @Test fun aDarkScreenIsAsleepOnlyAfterAWhile() {
        run(60_000L); screen = false; batches.clear()
        run(BackgroundCar.DARK_MS)
        // (the plug is asked for no more often than the rest then: nobody is there to be told)
        assertEquals(10, batches.count { LiveCatalog.SOC_SHOWN in it }); assertTrue(batches.count { LiveCatalog.CABLE in it } <= 11)
        batches.clear(); asked = 0
        run(3_600_000L)
        assertTrue("nothing read, not even whether the bridge is there", batches.isEmpty() && asked == 0)
        assertTrue("and what was read is too old", reader.signals().isEmpty())
        screen = true; run(1_000L)
        assertEquals(1, batches.size)
    }

    @Test fun drivingIsNeverAsleep() {
        screen = false; drive()
        run(20 * 60_000L)
        assertEquals(Doing.DRIVING, reader.doing); assertEquals(240, batches.size)
        assertEquals(Doing.DRIVING, BackgroundCar.doingOf(Gear.N, 0.0, charging = true, darkMs = 9_000_000))
        assertEquals(Doing.DRIVING, BackgroundCar.doingOf(Gear.UNKNOWN, 30.0, charging = false, darkMs = null))
        assertEquals(Doing.PARKED, BackgroundCar.doingOf(null, null, charging = false, darkMs = null))
    }

    @Test fun nothingInDemoAndNothingLeftFromBefore() {
        run(1_000L); assertTrue(reader.signals().isNotEmpty())
        demo = true; batches.clear(); asked = 0
        run(60_000L)
        assertTrue(batches.isEmpty()); assertEquals(0, asked); assertTrue(reader.signals().isEmpty())
    }

    @Test fun withoutTheBridgeItOnlyAsksNowAndThen() {
        bridge = false
        run(60_000L)
        assertTrue(batches.isEmpty()); assertEquals(12, asked); assertTrue(reader.signals().isEmpty())
        bridge = true; run(BackgroundCar.ABSENT_MS)
        assertEquals(1, batches.count { LiveCatalog.SOC_SHOWN in it })
    }

    /** An open page polls the battery and the charging already: only what it doesn't have is asked for. */
    @Test fun aPageThatPollsIsNotAskedForTwice() {
        for (n in BackgroundCar.NAMES) if (n in LiveCatalog.byProp) page[n] = car.getValue(n) to 1_500L
        page[LiveCatalog.SOC_SHOWN] = "55.0" to 1_500L
        drive(); run(60_000L)
        assertTrue(batches.toString(), batches.all { it == BackgroundCar.TIRE_LAMPS }); assertTrue(batches.size in 2..3)
        assertEquals(55.0, reader.signals()[CarKeys.SOC]!!, 0.0)
        // the page goes: read again at once, not when its last values got old
        page.clear(); batches.clear(); run(BackgroundCar.BUSY_MS + 1)
        assertTrue(batches.any { LiveCatalog.SOC_SHOWN in it })
    }

    @Test fun oldValuesAreDropped() {
        run(1_000L)
        assertEquals(71.0, reader.signals()[CarKeys.SOC]!!, 0.0)
        bridge = false
        now += BackgroundCar.STALE_MS - 2_000L; assertTrue(CarKeys.SOC in reader.signals())
        now += 5_000L; assertTrue(reader.signals().isEmpty())
        // on the road the last power isn't held on over a gap
        bridge = true; drive(); run(10_000L); bridge = false; now += BackgroundCar.POWER_STALE_MS + 1
        assertFalse(CarKeys.POWER_KW in reader.signals()); assertTrue(CarKeys.SOC in reader.signals())
    }

    @Test fun theReadingsAsTheRestKnowsThem() {
        run(1_000L)
        val s = reader.signals()
        assertEquals(mapOf(CarKeys.SOC to 71.0, CarKeys.RANGE_KM to 310.4, CarKeys.RANGE_ESTIMATED to 0.0, CarKeys.OUTSIDE_C to 4.0, CarKeys.POWER_KW to -0.6,
            CarKeys.POWER_IS_PACK to 1.0, CarKeys.CHARGING to 0.0, CarKeys.CHARGER_KWH to 23.4), s)
        assertEquals("0", reader.raw(BackgroundCar.TIRE_LAMPS[2]))
        // a range or a temperature the car itself doesn't stand by, a battery over 100 %: left out, never 0
        car[LiveCatalog.RANGE_VALID] = "0"; car[LiveCatalog.OUTSIDE_VALID] = "0"; car[LiveCatalog.SOC_SHOWN] = "102.3"; car[LiveCatalog.CHARGE_KW] = "6553.5"; car -= LiveCatalog.CHARGE_ADDED
        run(BackgroundCar.STALE_MS + 1_000L)
        assertEquals(emptyMap<String, Double>(), reader.signals())
    }

    @Test fun chargingOnlyWithPowerInAndACable() {
        fun s(kw: Double?, cable: Int?, lamp: Int?) = ChargeStartStop.State(kw, cable, null, null, lamp)
        assertEquals(true, BackgroundCar.chargingOf(false, s(7.0, 2, 0)))
        assertEquals("fast charger: only the lamp", true, BackgroundCar.chargingOf(false, s(80.0, 0, 1)))
        assertEquals("braking", false, BackgroundCar.chargingOf(true, s(60.0, 0, 0)))
        assertEquals(false, BackgroundCar.chargingOf(false, s(-0.5, 2, 1)))
        assertEquals(false, BackgroundCar.chargingOf(false, s(7.0, 1, 0)))
        assertNull("no cable seen", BackgroundCar.chargingOf(false, s(7.0, 0, 0)))
        assertNull(BackgroundCar.chargingOf(false, s(null, 2, 1)))
    }

    @Test fun othersReadAlong() {
        val got = mutableListOf<Map<String, String>>()
        val doors = LiveCatalog.DOORS + "FISKER_NOT_A_SIGNAL"
        car[LiveCatalog.DOORS[0]] = "1"
        // as after getting out: every 2 s for the first minute in Park, then not any more
        val h = reader.also(doors, { d, ms -> if (d == Doing.PARKED && ms < 60_000L) 2_000L else null }) { got += it }
        run(60_000L)
        assertEquals(30, got.size)
        assertEquals("what isn't answered isn't there", mapOf(LiveCatalog.DOORS[0] to "1"), got.last())
        run(5 * 60_000L); assertEquals(30, got.size)
        drive(); run(20_000L); moving = BackgroundCar.Moving(Gear.P, 0.0); run(10_000L)
        assertTrue("and again at the next stop", got.size in 34..36)
        h.close(); h.close(); val n = got.size; run(20_000L); assertEquals(n, got.size)
        // sixteen at a time, whatever is asked for
        batches.clear()
        reader.also(VhalProps.ALL.filter { it.global && it.t == "I" }.take(40).map { it.name }, { _, _ -> 1_000L }) { }.use { run(500L) }
        assertTrue(batches.all { it.size <= 16 }); assertTrue(batches.size >= 3)
    }

    /** A drive and a charge the way the car says them, through HeadUnit's join and the recorder: nothing is plugged into the car. */
    @Test fun aDriveAndAChargeAreRecordedWithoutAnAdapter() {
        val trips = mutableListOf<Trip>(); val charges = mutableListOf<ChargeSession>()
        val det = TripDetector(100.0).apply { onTrip = { trips += it }; onCharge = { charges += it }; pricePerKwh = .15 }
        var odo = 1000.0
        fun go(ms: Long, gear: Gear, kmh: Double, kw: () -> Double) {
            val end = now + ms; var next = now; var feed = now
            moving = BackgroundCar.Moving(gear, kmh)
            while (now < end) {
                car[LiveCatalog.CHARGE_KW] = "${kw()}"
                if (now >= next) next = now + reader.look()
                if (now >= feed) {
                    val own = HeadUnit.toSignals((kmh / 3.6).toFloat(), odo.toFloat(), if (gear == Gear.D) 100 else 101)
                    val sig = HeadUnit.publishWith(reader.signals(), own, mapOf(CarKeys.POWER_KW to 50.0), null, null, now, 0L)
                    det.feed(TripLog.sampleOf(sig, Vehicle(gear, (kmh * 100).toInt(), true), null,
                        TripLog.powerIsChargeRate(org.oceanlive.nova.Source.HEAD_UNIT, emptyMap(), sig), now, now))
                    feed = now + 2_000L
                }
                now += 500L; odo += kmh / 7200
            }
        }
        go(60_000L, Gear.P, 0.0) { -0.4 }
        car[LiveCatalog.SOC_SHOWN] = "71.2"
        go(10 * 60_000L, Gear.D, 60.0) { if (now % 60_000 < 6_000) 20.0 else -15.0 }
        car[LiveCatalog.SOC_SHOWN] = "69.0"
        go(4 * 60_000L, Gear.P, 0.0) { -0.4 }
        assertEquals(1, trips.size)
        val t = trips[0]
        assertEquals(10.0, t.distanceKm, .1); assertEquals(71.0, t.socStart!!, 0.0); assertEquals(69.0, t.socEnd!!, 0.0); assertEquals(4.0, t.outsideC!!, 0.0)
        assertTrue("${t.usedKwh}", t.usedKwh in 2.0..2.6); assertTrue("${t.regenKwh}", t.regenKwh in .1..0.6)

        var count = 23.4
        car[LiveCatalog.CABLE] = "2"
        go(30 * 60_000L, Gear.P, 0.0) { count += 8.0 / 7200; car[LiveCatalog.CHARGE_ADDED] = "${Math.round(count * 10) / 10.0}"; 7.2 }
        car[LiveCatalog.CABLE] = "0"
        go(5 * 60_000L, Gear.P, 0.0) { -0.4 }
        assertEquals(1, charges.size)
        val c = charges[0]
        assertEquals(3.6, c.addedKwh, .15); assertEquals("with what is lost on the way", 4.0, c.takenKwh!!, .2)
        assertEquals("the price is for what the charger gave", c.takenKwh!! * .15, c.cost!!, 1e-9)
        assertFalse(c.estimated); assertFalse(c.dc); assertFalse(c.unseen)
    }
}

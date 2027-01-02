package org.oceanlive.nova.car

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.charge.LatLon

/** Where a charge is, what that makes it cost, and what driving costs with it. */
class ChargePlaceTest {
    private val h = 3_600_000L
    private val rates = ChargeRates(.30, null, publicAc = .50, fast = .60)
    private fun charge(home: Boolean?, kwh: Double = 10.0, input: ChargeInput = ChargeInput.AC, start: Long = 0, rate: Double? = null, cost: Double? = null) =
        ChargeSession(start, start + h, kwh, peakKw = 7.0, cost = cost, detail = ChargeDetail(input = input, home = home, rate = rate, manual = rate != null))

    @Test fun nearHomeIsAtHome() {
        val home = LatLon(37.0, -122.0)
        assertEquals(true, ChargePlace.atHome(home, LatLon(37.0005, -122.0), 10f))        // 55 m
        assertEquals(false, ChargePlace.atHome(home, LatLon(37.01, -122.0), 10f))         // 1.1 km
        assertEquals("as good as the position is", true, ChargePlace.atHome(home, LatLon(37.002, -122.0), 100f))
        assertNull("too vague", ChargePlace.atHome(home, home, 400f))
        assertNull(ChargePlace.atHome(null, home, 10f)); assertNull(ChargePlace.atHome(home, null, 10f))
    }

    /** At home the home plan, elsewhere public AC, a fast charger wherever it stands; where nobody knows, what the driver chose for AC, else the home plan. */
    @Test fun thePlaceDecidesTheRate() {
        fun cost(c: ChargeSession, r: ChargeRates = rates) = r.recorded(c).cost
        assertEquals(3.0, cost(charge(true))!!, .001); assertEquals(5.0, cost(charge(false))!!, .001)
        assertEquals(6.0, cost(charge(true, input = ChargeInput.DC))!!, .001)
        assertEquals("the home plan, unless the driver chose", 3.0, cost(charge(null))!!, .001); assertEquals(5.0, cost(charge(null), rates.copy(ac = ChargeSource.Public))!!, .001)
        assertNull("no plan either", cost(charge(null), rates.copy(home = Tariff.simple())))
        assertEquals("the place comes before the choice", 5.0, cost(charge(false), rates.copy(ac = ChargeSource.Home))!!, .001)
        assertEquals("the driver's own price stays", 9.9, cost(charge(true, rate = .99, cost = 9.9))!!, .001)
    }

    private fun sample(at: Long, kw: Double, soc: Double) = TripSample(at, powerKw = kw, soc = soc, charging = kw > 0, speedKmh = 0.0)

    /** What is said of a charge that runs is there when it ends, also across a restart. */
    @Test fun whatIsSaidWhileItRunsIsKept() {
        for (restart in listOf(false, true)) {
            var done: ChargeSession? = null
            var d = TripDetector(100.0).apply { onCharge = { done = it }; pricePerKwh = .2 }
            for (i in 0..60) d.feed(sample(i * 10_000L, 7.2, 50.0))
            val start = d.live()!!.session!!.start
            assertNull(d.chargeHome)
            d.chargeFound(true); d.chargeFound(false); assertEquals("found once", true, d.chargeHome)
            assertFalse("another charge", d.chargeSaid(start + h, null, 1.0))
            assertTrue(d.chargeSaid(start, false, null)); d.chargeFound(true); assertEquals("the driver knows best", false, d.chargeHome)
            assertTrue(d.chargeSaid(start, null, .45))
            if (restart) { val o = JSONObject(d.openToJson().toString()); d = TripDetector(100.0).apply { onCharge = { done = it }; pricePerKwh = .2; restoreOpen(o, 610_000L) } }
            for (i in 61..120) d.feed(sample(i * 10_000L, 7.2, 52.0))
            for (i in 121..140) d.feed(sample(i * 10_000L, 0.0, 52.0))
            val c = done!!
            assertEquals(false, c.detail.home); assertEquals(.45, c.detail.rate!!, 1e-9); assertTrue(c.detail.ownPrice)
            assertEquals(.45 * c.billedKwh, c.cost!!, .001); assertEquals(c.cost, rates.recorded(c).cost)
            assertEquals(c.detail, ChargeDetail.read(JSONObject(c.detail.json().toString())))
        }
    }

    @Test fun aPriceGivenOnceTheCarIsSeenAgainIsTheWholeCharges() {
        val a = ChargeSession(0, h, 10.0, cost = 2.0, unseen = true)
        val all = TripDetector.joined(a, charge(true, 5.0, start = h, rate = .4, cost = 2.0), .2)
        assertEquals(.4 * 15, all.cost!!, .001); assertEquals(.4, all.detail.rate!!, 1e-9); assertTrue(all.detail.ownPrice); assertEquals(true, all.detail.home)
        // one paid for already stays as it was
        val paid = TripDetector.joined(a.copy(detail = ChargeDetail(paid = true, manual = true)), charge(true, 5.0, start = h, rate = .4, cost = 2.0), .2)
        assertEquals(2.0, paid.cost!!, .001); assertNull(paid.detail.rate)
    }

    /** Driving costs what the charges did, each by its energy; the older ones only while there is nothing newer. */
    @Test fun drivingCostsWhatTheChargesDid() {
        val day = 24 * h
        val list = listOf(charge(true, 30.0, start = 100 * day, cost = 9.0), charge(false, 10.0, start = 99 * day, cost = 5.0),
            charge(null, 10.0, ChargeInput.DC, start = 98 * day, cost = 6.0), charge(true, 50.0, start = 97 * day), charge(true, 40.0, start = 10 * day, cost = 40.0))
        val p = DrivingPrice.of(list, 101 * day)!!
        assertEquals(.4, p.rate, 1e-9); assertEquals(3, p.charges)
        assertEquals(.6, p.home, 1e-9); assertEquals(.2, p.public, 1e-9); assertEquals(.2, p.fast, 1e-9)
        assertEquals("nothing in the month before", 4, DrivingPrice.of(list, 300 * day)!!.charges)
        assertNull(DrivingPrice.of(listOf(charge(true)), 0)); assertNull(DrivingPrice.of(emptyList(), 0))
    }

    /** A drive costs what was charged before it, never what came later. */
    @Test fun aDriveKnowsNothingOfLaterCharges() {
        val day = 24 * h
        val list = listOf(charge(false, 20.0, start = 50 * day, cost = 20.0), charge(true, 20.0, start = 10 * day, cost = 4.0))
        fun trip(at: Long) = Trip(at, at + h, 10.0, false, 3.0, 1.0)
        assertEquals(mapOf(5 * day to .3, 12 * day to .2, 51 * day to 1.0), drivingRates(listOf(trip(5 * day), trip(12 * day), trip(51 * day)), list, .3))
        assertTrue(drivingRates(listOf(trip(5 * day)), list, null).isEmpty())
        assertNull("still charging as the drive begins", DrivingPrice.of(listOf(charge(true, start = 10 * day, cost = 4.0)), 10 * day + h / 2))
        assertEquals(2, DrivingPrice.of(list, 12 * day, 51 * day)!!.charges); assertEquals(1, DrivingPrice.of(list, 12 * day)!!.charges)
    }

    /** A position counts when it was taken as the car came to stand, or after; an older one is from somewhere on the way. */
    @Test fun onlyAPositionFromTheParkedCarTells() {
        assertTrue(ChargePlace.tells(taken = 10 * h, parked = 10 * h + 60_000, now = 20 * h)); assertTrue(ChargePlace.tells(11 * h, 10 * h, 20 * h))
        assertFalse(ChargePlace.tells(9 * h, 10 * h, 10 * h + 60_000))
        assertTrue(ChargePlace.tells(10 * h, null, 10 * h + 60_000)); assertFalse(ChargePlace.tells(10 * h, null, 11 * h))
    }

    /** What the driver said of the place stays, whatever is found for the other part of the charge. */
    @Test fun theDriversPlaceWinsAsPartsAreJoined() {
        fun d(home: Boolean?, said: Boolean = false) = ChargeDetail(home = home, homeSaid = said)
        assertEquals(false, d(false, true).merge(d(true)).home); assertEquals(false, d(true).merge(d(false, true)).home)
        assertEquals(true, d(true).merge(d(false)).home); assertEquals(true, d(null).merge(d(true)).home); assertEquals(true, d(true).merge(d(null)).home)
        assertTrue(d(false, true).merge(d(true)).homeSaid)
        val c = charge(false, rate = null).copy(detail = d(false, true)); assertEquals(c.detail, ChargeDetail.read(JSONObject(c.detail.json().toString())))
    }

    /** Said just as the charge ended: it is put on the finished one. */
    @Test fun aFinishedChargeTakesWhatWasSaid() {
        val done = rates.recorded(charge(true)); assertEquals(3.0, done.cost!!, .001)
        rates.said(done, false, null).let { assertEquals(5.0, it.cost!!, .001); assertTrue(it.detail.homeSaid) }
        // no price for the new place: the standard rate, or none at all, never the old place's
        val bare = rates.copy(publicAc = null)
        assertEquals(2.0, bare.said(done, false, null, .2).cost!!, .001); assertNull(bare.said(done, false, null).cost)
        assertEquals("the driver's own price stays", 9.9, bare.said(charge(true, rate = .99, cost = 9.9), false, null, .2).cost!!, .001)
        // joined with an earlier part, it is still found by the start of its own
        val all = TripDetector.joined(charge(true, start = 0), charge(true, start = 5 * h), .2); assertTrue(all.holds(5 * h)); assertTrue(all.holds(0)); assertFalse(all.holds(7 * h))
        // the one that began then, before one that only reaches over it
        val own = charge(true, start = 5 * h); assertSame(own, listOf(all, own).saidOf(5 * h + 1_000)); assertSame(all, listOf(all).saidOf(5 * h)); assertNull(listOf(own).saidOf(20 * h))
        rates.said(done, null, .11).let { assertEquals(1.1, it.cost!!, .001); assertTrue(it.detail.ownPrice); assertEquals(it, rates.recorded(it)) }
    }

    /** Seen only as a fuller battery: the place is looked at where the car hasn't moved since, and only there. */
    @Test fun aChargeNobodySawIsPlacedWhereTheCarStayed() {
        fun stays(km: Double): Boolean {
            val d = TripDetector(100.0)
            fun at(t: Long, soc: Double, odo: Double) = TripSample(t, speedKmh = 0.0, soc = soc, odometerKm = odo, chargerKwh = 1.0)
            d.feed(at(0, 40.0, 1000.0)); d.feed(at(8 * h, 80.0, 1000.0 + km))
            return d.stayed
        }
        assertTrue(stays(0.0)); assertFalse(stays(3.0))
    }

    /** Each time the plug goes in, also soon after it came out; not for one that was in before, nor for a charger's short pause. */
    @Test fun thePlugIsSeenEachTimeItGoesIn() {
        val w = PlugWatch()
        assertFalse("in before the first look", w.see(true, 0)); assertFalse(w.see(null, 1_000)); assertFalse(w.see(false, 10_000)); assertFalse(w.see(false, 20_000))
        assertTrue(w.see(true, 24_000)); assertFalse("once", w.see(true, 26_000))
        assertFalse(w.see(false, 30_000)); assertFalse("a pause", w.see(true, 31_000))
        assertFalse(w.see(false, 40_000)); assertFalse("not read says nothing", w.see(null, 44_000)); assertTrue("plugged in again", w.see(true, 46_000))
    }

    /** Plugged in again while a price is typed for the charge before: that card stays, and the new one comes after it. */
    @Test fun aNewPlugWaitsForThePriceBeingTyped() {
        val ask = org.oceanlive.nova.ui.ChargeAsk; fun up() = ask.due.value?.plug
        ask.plugged(1, 1); assertEquals(1L, up()); ask.plugged(2, 2); assertEquals("nothing is typed: the new one", 2L, up())
        ask.typing = true; ask.plugged(3, 3); assertEquals(2L, up()); ask.done(org.oceanlive.nova.ui.ChargeAsk.Ask(2, 2), 9); assertEquals(org.oceanlive.nova.ui.ChargeAsk.Ask(3, 9), ask.due.value); assertFalse(ask.typing)
        ask.done(org.oceanlive.nova.ui.ChargeAsk.Ask(2, 2), 10); assertEquals("the old card's time, told late", 3L, up())
        ask.typing = true; ask.plugged(4, 10); ask.gone(4); ask.done(ask.due.value!!, 11); assertNull(ask.due.value)
        ask.plugged(5, 12); ask.typing = true; ask.plugged(6, 13); ask.typing = false; ask.plugged(7, 14); ask.done(ask.due.value!!, 15); assertNull("the sixth was overtaken", ask.due.value)
    }

    /** Out and in again within the three seconds of a pause: a new plug all the same, also with the charging unread in between. */
    @Test fun aCableKnownToBeOutIsNoPause() {
        val w = PlugWatch(); w.see(false, 0); assertTrue(w.see(true, 5_000))
        w.see(null, 6_000); w.out(6_000); assertTrue(w.see(true, 7_000)); w.see(false, 8_000); assertFalse("only a pause", w.see(true, 9_000))
    }

    /** The card goes for good once the car leaves Park or the plug is out, or after its time; typing a price has more of it. */
    @Test fun theCardDoesNotOutliveItsCharge() {
        fun over(after: Long, stands: Boolean = true, idle: Long = 0, typing: Boolean = false) = org.oceanlive.nova.ui.ChargeAsk.over(1_000, 1_000 + after, stands, idle, typing)
        assertFalse(over(59_000)); assertFalse("only a pause", over(9_000, idle = 9_000)); assertTrue(over(61_000)); assertFalse(over(61_000, typing = true)); assertTrue(over(301_000, typing = true))
        assertTrue(over(1_000, stands = false)); assertTrue(over(11_000, idle = 10_500)); assertFalse(over(11_000, idle = 10_500, typing = true)); assertTrue(over(1_000, stands = false, typing = true))
    }

    /** Said as the plug went in, before the recorder has the charge: it is for the one that runs. */
    @Test fun whatIsSaidAtOnceIsForTheChargeThatRuns() {
        val d = TripDetector(100.0)
        assertFalse(d.chargeSaid(null, true, null))
        for (i in 0..3) d.feed(sample(i * 10_000L, 7.2, 50.0))
        assertTrue(d.chargeSaid(null, true, .2)); assertEquals(true, d.chargeHome); assertEquals(.2, d.live()!!.session!!.detail.rate!!, 1e-9)
    }

    /** With years of history each drive looks only at the charges round it, and gets what it got before. */
    @Test fun manyDrivesAreQuick() {
        val day = 86_400_000L
        val charges = (1..1_500).map { ChargeSession(it * day, it * day + 3_600_000, if (it % 7 == 0) 1.0 else 30.0, cost = if (it % 5 == 0) null else it % 11 * 1.0) }
        val drives = (1..14_600).map { Trip(it * day / 10 + 7, it * day / 10 + 600_007, 12.0, true, 3.0, .3) }
        fun plain(at: Long): Double? {
            val priced = charges.filter { it.cost != null && it.end <= at }.sortedByDescending { it.start }; val near = priced.filter { it.start >= at - 30 * day }
            val used = if (near.sumOf { it.addedKwh } >= 5) near else priced.take(maxOf(near.size, 5))
            return if (used.isEmpty()) null else used.sumOf { it.cost!! } / used.sumOf { it.addedKwh }
        }
        val t = System.nanoTime(); val all = drivingRates(drives, charges, null); val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("$ms ms", ms < 1_500)
        for (d in drives.filterIndexed { i, _ -> i % 97 == 0 }) assertEquals(plain(d.start) ?: -1.0, all[d.start] ?: -1.0, 1e-9)
    }
}

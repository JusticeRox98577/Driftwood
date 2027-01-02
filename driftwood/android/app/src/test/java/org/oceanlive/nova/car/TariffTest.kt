package org.oceanlive.nova.car

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.OffPeak
import java.time.*

/** What a kWh costs at home, by hour, day and season; and what a charge costs by it. */
class TariffTest {
    private val ny = ZoneId.of("America/New_York")
    // three prices in summer (June to October), three in winter; other hours at weekends
    private val hours = Tariff.hoursOf("aaaaabbbbbaa|f0d360f600d840b960d1260/f0d840b960d1260;e0c360e600c840a960c1260/e0c840a960c1260", 6)!!
    private val plan = Tariff(listOf(.79321, .52292, .49613, .46639, .12852, .12115), hours.first, hours.second, setOf(Holiday.INDEPENDENCE, Holiday.NEW_YEAR), true, "A utility", "EV plan", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 1))
    private fun t(y: Int, mo: Int, d: Int, h: Int, m: Int = 0) = ZonedDateTime.of(y, mo, d, h, m, 0, 0, ny).toInstant().toEpochMilli()
    private fun mean(from: Long, to: Long) = plan.mean(from, to, ny)!!

    @Test fun byHourDayAndSeason() {
        val h = 3_600_000L
        assertEquals(.12852, mean(t(2026, 7, 1, 0), t(2026, 7, 1, 6)), 0.0)                      // Wednesday
        assertEquals(.49613, mean(t(2026, 7, 1, 6), t(2026, 7, 1, 10)), 0.0); assertEquals(.12852, mean(t(2026, 7, 1, 10), t(2026, 7, 1, 14)), 0.0)
        assertEquals(.79321, mean(t(2026, 7, 1, 16), t(2026, 7, 1, 21)), 0.0); assertEquals(.52292, mean(t(2026, 12, 2, 16), t(2026, 12, 2, 21)), 0.0)
        assertEquals("Saturday morning", .12852, mean(t(2026, 7, 11, 6), t(2026, 7, 11, 14)), 0.0)
        assertEquals("half and half", (.49613 + .12852) / 2, mean(t(2026, 7, 1, 23), t(2026, 7, 2, 1)), 1e-9)
        assertEquals("into the summer over midnight", (.46639 + .12852) / 2, mean(t(2026, 5, 31, 23), t(2026, 6, 1, 1)), 1e-9)
        // the 4th of July 2027 is a Sunday: the Monday is a holiday as well, and Tuesday isn't
        assertEquals(.12852, mean(t(2027, 7, 5, 8), t(2027, 7, 5, 9)), 0.0); assertEquals(.49613, mean(t(2027, 7, 6, 8), t(2027, 7, 6, 9)), 0.0)
        assertEquals(.49613, plan.copy(onMonday = false).mean(t(2027, 7, 5, 8), t(2027, 7, 5, 9), ny)!!, 0.0)
        // summer time begins on March 8, 2026: from 1:00 to 7:00 there are five hours, four of them cheap; in November seven and six
        assertEquals((4 * .12115 + .12115) / 5, mean(t(2026, 3, 8, 1), t(2026, 3, 8, 1) + 5 * h), 1e-9)
        assertEquals("a Monday after it", (5 * .12115 + .46639) / 6, mean(t(2026, 3, 9, 1), t(2026, 3, 9, 7)), 1e-9)
        val night = Tariff.simple(.30, .10, 60, 180)
        assertEquals("one cheap hour is missing", (.10 + 2 * .30) / 3, night.mean(t(2026, 3, 8, 1), t(2026, 3, 8, 1) + 3 * h, ny)!!, 1e-9)
        assertEquals("one is there twice", .10, night.mean(t(2026, 11, 1, 1), t(2026, 11, 1, 1) + 3 * h, ny)!!, 1e-9)
        assertNull("no such long charge", plan.mean(0, 8 * 24 * h, ny))
    }

    @Test fun holidays() {
        fun on(h: Holiday, y: Int) = h.of(y).let { "${it.monthValue}/${it.dayOfMonth}" }
        assertEquals(listOf("1/1", "1/18", "2/15", "5/31", "6/19", "7/4", "9/6", "10/11", "11/11", "11/25", "11/26", "12/25"), Holiday.entries.map { on(it, 2027) })
        assertEquals("1/19 2/16 5/25 9/7 11/26", listOf(Holiday.KING, Holiday.PRESIDENTS, Holiday.MEMORIAL, Holiday.LABOR, Holiday.THANKSGIVING).joinToString(" ") { on(it, 2026) })
        assertTrue("a New Year's Day on a Sunday", Holiday.NEW_YEAR.on(LocalDate.of(2034, 1, 2), true)); assertFalse(Holiday.NEW_YEAR.on(LocalDate.of(2034, 1, 2), false))
        for (h in Holiday.entries) assertEquals(setOf(h) to false, Tariff.daysOf(Tariff.days(setOf(h), false)))
    }

    @Test fun keptAndRead() {
        assertEquals(plan, Tariff.read(JSONObject(plan.json().toString())))
        val own = Tariff.simple(.3, null, 1410, 330); assertEquals(own, Tariff.read(JSONObject(own.json().toString())))
        for (bad in listOf("", "aaaaaaaaaaaa|", "aaaaaaaaaaaa|a0c60", "aaaaaaaaaaa|a0", "aaaaaaaaaaab|a0", "aaaaaaaaaaaa|a60", "aaaaaaaaaaaa|a0b0", "aaaaaaaaaaaa|a0b1440", "aaaaaaaaaaaa|a0x")) if (bad.isNotEmpty()) assertNull(bad, Tariff.hoursOf(bad, 2))
        assertNull(Tariff.read(JSONObject("{}"))); assertNull(Tariff.read(null))
    }

    /** Every price and window that was saved before the plans still gives the same cost at every hour. */
    @Test fun whatWasSavedBefore() {
        for ((peak, off) in listOf(.3 to .1, .3 to null, null to .1, null to null)) for ((start, end) in listOf(1380 to 360, 0 to 360, 600 to 840, 1380 to 0, 300 to 300)) {
            val old = JSONObject().putOpt("peak", peak).putOpt("off", off).put("public", .4).put("fast", .5).put("start", start).put("end", end).put("ac", "Home").toString()
            val now = ChargeRates.decode(ChargeRates.decode(old).json())
            assertEquals(.4, now.publicAc); assertEquals(.5, now.fast); assertEquals(ChargeSource.Home, now.ac)
            for (q in 0 until 96) {
                val m = q * 15; val at = m * 60_000L
                val cheap = off != null && start != end && if (start < end) m in start until end else m >= start || m < end
                assertEquals("$peak $off $start $end $m", if (cheap) off else peak, now.rate(ChargeSource.Home, at, at + 60_000, ZoneOffset.UTC))
            }
        }
        assertEquals(ChargeRates(), ChargeRates.decode(null)); assertEquals(ChargeRates(), ChargeRates.decode("x"))
    }

    @Test fun aChargeByThePlan() {
        val r = ChargeRates(plan, .4, .6, ChargeSource.Home)
        fun c(from: Long, to: Long, kw: Double = 7.0, unseen: Boolean = false, kwh: Double = 20.0) = ChargeSession(from, to, kwh - 2, takenKwh = kwh, peakKw = kw, unseen = unseen)
        val night = r.recorded(c(t(2026, 7, 1, 1), t(2026, 7, 1, 4)), zone = ny)
        assertEquals(20 * .12852, night.cost!!, 1e-9); assertEquals(20 * (.79321 - .12852), night.detail.saving!!, 1e-9); assertFalse(night.detail.likely)
        assertEquals("a fast charger has its own", 12.0, r.recorded(c(t(2026, 7, 1, 1), t(2026, 7, 1, 2), 90.0), zone = ny).cost!!, 1e-9)
        val typed = c(t(2026, 7, 1, 1), t(2026, 7, 1, 4)).copy(cost = 1.0, detail = ChargeDetail(manual = true)); assertEquals(typed, r.recorded(typed, zone = ny))
        // the screen slept from 18:00 to 8:00, and the car was set to 0:00 to 6:00
        val set = OffPeak.Settings(true, 0, 360); val slept = c(t(2026, 7, 1, 18), t(2026, 7, 2, 8), 0.0, unseen = true)
        r.recorded(slept, set, ny).let { assertEquals(20 * .12852, it.cost!!, 1e-9); assertTrue(it.detail.likely); assertEquals(it.copy(cost = 2.57), TripStore.decode(TripStore.encode(TripStore.Data(charges = listOf(it)))).charges.single()) }
        val even = plan.mean(slept.start, slept.end, ny)!! * 20
        assertEquals("not set: any time of it", even, r.recorded(slept, null, ny).cost!!, 1e-9); assertEquals(even, r.recorded(slept, set.copy(on = false), ny).cost!!, 1e-9)
        assertEquals("too much for these hours", plan.mean(slept.start, slept.end, ny)!! * 80, r.recorded(slept.copy(takenKwh = 80.0), set, ny).cost!!, 1e-9)
        assertEquals("it charged at 18:00 already", even, r.recorded(slept.copy(peakKw = 7.0), set, ny).cost!!, 1e-9)
        assertNull("too quick for AC", r.source(c(t(2026, 7, 1, 1), t(2026, 7, 1, 2), 0.0, unseen = true, kwh = 40.0)))
    }

    @Test fun changedByHand() {
        val d = plan.seasons[0].week
        assertEquals(375, d.move(1, true).parts[1].from); assertEquals(d, d.move(0, true))
        var x = d; repeat(50) { x = x.move(1, true) }; assertEquals("never over the next one", 585, x.parts[1].from); repeat(90) { x = x.move(1, false) }; assertEquals(15, x.parts[1].from)
        assertEquals("the same price twice is one part", d.parts.size - 2, d.priced(1, d.parts[0].price).parts.size)
        assertEquals(0, d.without(0).parts[0].from); assertEquals(d.parts.size - 2, d.without(1).parts.size)
        assertEquals(listOf(0 to 0, 720 to 1), Tariff.Day(listOf(Tariff.Day.Part(0, 0))).split(2).parts.map { it.from to it.price })
        // months and seasons: none is ever without a month, nor a month without a season
        var t = Tariff.simple(.3, .1).moreSeasons(0); assertEquals(2, t.seasons.size); assertEquals(List(6) { 0 } + List(6) { 1 }, t.months)
        for (m in 6..11) t = t.withMonth(m, 0); assertEquals(1, t.seasons.size); assertEquals(Tariff.simple(.3, .1), t)
        assertEquals(listOf(5, 6, 7, 8, 9), plan.inOrder(1)); assertEquals(listOf(10, 11, 0, 1, 2, 3, 4), plan.inOrder(0))
        assertEquals(1, plan.withoutSeason(0).seasons.size); assertEquals(plan.seasons[1], plan.withoutSeason(0).seasons[0])
        assertEquals(plan, plan.withoutPrice(2)); assertEquals(plan, plan.morePrices().withoutPrice(6))
        val less = plan.withoutSeason(0).let { p -> (1..5).fold(p) { a, _ -> a.prices.indices.lastOrNull { it > 0 && !a.used(it) }?.let(a::withoutPrice) ?: a } }
        assertEquals(.12852, less.mean(t(2026, 12, 2, 1), t(2026, 12, 2, 2), ny)!!, 0.0); assertEquals(listOf(.79321, .49613, .12852), less.numbers(less.seasons[0]).map(less::price))
        assertFalse(plan.old(LocalDate.of(2027, 12, 31))); assertTrue(plan.old(LocalDate.of(2028, 1, 2))); assertFalse(Tariff.simple().old(LocalDate.MAX))
    }

    /** The home plan's price where no hours are known: a day's mean; the one rate from before is a plan with one price. */
    @Test fun whatAKwhUsuallyCosts() {
        val day = java.time.LocalDate.of(2027, 1, 4); val zone = java.time.ZoneId.of("America/Los_Angeles")
        org.junit.Assert.assertEquals(.27219, Tariff.one(.27219).usual(day, zone)!!, 0.0)
        org.junit.Assert.assertEquals((.40 * 18 + .20 * 6) / 24, Tariff.simple(.40, .20, 0, 6 * 60).usual(day, zone)!!, 1e-9)
        org.junit.Assert.assertNull(Tariff.simple().usual(day, zone)); org.junit.Assert.assertFalse(Tariff.simple().priced)
        // the old rate fills in a plan that has only its cheap hours, and takes nothing from it
        val night = Tariff.simple(null, .12, 23 * 60, 6 * 60)
        org.junit.Assert.assertEquals(night.copy(prices = listOf(.30, .12)), night.withBase(.30)); org.junit.Assert.assertEquals(Tariff.one(.30), Tariff.simple().withBase(.30))
        val hours = Tariff.simple(null, null, 0, 7 * 60); org.junit.Assert.assertEquals("hours without a price yet", hours.withPrice(0, .30), hours.withBase(.30))
    }
}

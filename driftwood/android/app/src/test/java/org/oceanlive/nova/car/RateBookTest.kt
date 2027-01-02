package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

/** The utilities' plans that come with Driftwood (tools/energy-rates/make_rates.py). */
class RateBookTest {
    private val file = File("src/main/assets/${RateBook.FILE}")
    private fun <T> open(read: (java.io.BufferedReader) -> T) = file.bufferedReader().use(read)
    private val all = open(RateBook::utilities)

    /** As many as the file says, each of them whole, and small enough to come with every build. */
    @Test fun everyPlanIsRead() {
        assertTrue(all.size > 2_000); assertTrue("${file.length()}", file.length() < 1_000_000)
        val text = file.readLines(); var at = text.indexOf("") + 1
        for (u in all) {
            assertEquals("=${u.place}", text[at])
            val plans = (listOf(text[at]) + text.subList(at + 1, at + 1 + u.plans)).joinToString("\n").reader().buffered().use { RateBook.plans(it, u) }
            assertEquals(u.name, u.plans, plans.size)
            for (p in plans) { assertEquals(u.name, p.tariff.utility); assertTrue("${u.name} ${p.name}", p.tariff.prices.all { it!! in 0.0..1.5 } && p.tariff.priced && p.tariff.months.toSet() == p.tariff.seasons.indices.toSet()) }
            assertEquals(u.updated, plans.maxOf { it.updated!! }); at += 1 + u.plans
            assertEquals(u.name, u.checked, plans.filter { it.tariff.checked }.mapNotNull { it.updated }.maxOrNull())
            assertEquals("${u.name}: the checked ones first, then by year", plans.sortedWith(compareBy({ !it.tariff.checked }, { -it.updated!!.year })), plans)
        }
        assertEquals(text.size, at)
    }

    /** One plan against the utility's own table: three prices a season, twice a day cheap on weekdays, and its eight holidays. */
    @Test fun aPlanWithEverything() {
        val u = RateBook.find(all, "SDG&E").first(); assertEquals("San Diego Gas & Electric Co", u.name)
        val p = open { RateBook.plans(it, u) }.single { it.name.startsWith("EV-TOU-5 ") }.tariff
        assertEquals(LocalDate.of(2027, 1, 1), p.since); assertFalse(p.tiered); assertTrue(p.checked && p.untouched)
        fun at(m: Int, d: Int, h: Int) = p.at(LocalDate.of(2027, m, d).atTime(h, 0))
        assertEquals(listOf(.1456, .48576, .1456, .48576, .75609, .48576), listOf(0, 6, 10, 14, 16, 21).map { at(7, 1, it) })
        assertEquals(listOf(.1389, .4587, .1389, .4587, .51013, .4587), listOf(5, 9, 13, 15, 20, 23).map { at(12, 2, it) })
        assertEquals(.1456, at(10, 31, 8)); assertEquals(.4587, at(11, 1, 8)); assertEquals(.48576, at(10, 29, 8))
        assertEquals(8, p.holidays.size); assertEquals("Veterans Day, a Thursday", .1389, at(11, 11, 8))
        assertEquals(listOf(0..359, 600..839), p.cheap(LocalDate.of(2026, 7, 1))); assertEquals(listOf(0..839), p.cheap(LocalDate.of(2026, 7, 4)))
        assertEquals(.1456, p.mean(1782889200000, 1782889200000 + 3600000, ZoneOffset.ofHours(-7))!!, 0.0)
    }

    private fun plans(typed: String) = RateBook.find(all, typed).first().let { u -> open { RateBook.plans(it, u) } }

    /** A plan that was checked against the utility's rate sheet takes the other one's place; recent ones first; what holds only a part of the price says so. */
    @Test fun checkedPlansAndParts() {
        val sce = plans("sce"); val prime = sce.first { it.name.startsWith("TOU-D-PRIME") }.tariff
        assertEquals(LocalDate.of(2026, 7, 1), prime.updated); assertEquals(.60133, prime.at(LocalDate.of(2026, 7, 1).atTime(17, 0))!!, 1e-9); assertEquals(8, prime.holidays.size)
        assertEquals("its tariff has none", 0, plans("pge").first { "EV2" in it.name }.tariff.holidays.size)
        assertFalse("read by Ratebook, not in the utility's tariff", prime.checked); assertTrue(plans("pge").first().tariff.checked)
        assertTrue("discontinued", plans("massachusetts electric").none { it.name == "R-4 Residential Time-of-Use" && !it.tariff.part })
        assertFalse(plans("peco").first { it.name == "Residential Service (R)" }.tariff.part); plans("commonwealth edison").let { p -> assertTrue(p.any { it.tariff.part && it.name.startsWith("Retail Delivery Service") }); assertTrue(p.any { !it.tariff.part && it.name.startsWith("Basic Electric Service") }) }
        for (u in all) { val p = open { RateBook.plans(it, u) }; assertEquals(u.name, p.size, p.map { it.name to it.tariff.part }.toSet().size) }
    }

    private fun book(vararg plans: String) = ("=0\n" + plans.joinToString("\n") + "\n").reader().buffered().use { RateBook.plans(it, RateBook.Utility(0, "A utility", plans.size, null)) }

    /** What a saved plan is offered: the new prices of an untouched one, also under its new name; nothing for what the driver changed, or saved before that was known. */
    @Test fun newPricesForASavedPlan() {
        val saved = Tariff.read(org.json.JSONObject(book("EV Rate\t20260101\t20260201\t\t0.3,0.1\taaaaaaaaaaaa|a0b600a900\tNY").single().tariff.json().toString()))!!
        assertTrue(saved.untouched)
        val now = book("EV Plan\t20270101\t20270102\tc\t0.35,0.12\taaaaaaaaaaaa|a0b600a900\tNY\tEV Rate|EV Rate B", "Other\t\t20270102\t\t0.2"); assertEquals(2, now.size)
        val new = RateBook.same(now, saved)!!; assertEquals("EV Plan", new.plan); assertTrue(saved.changedIn(new)); assertTrue(new.untouched); assertFalse(new.changedIn(new))
        assertNull("no longer listed", RateBook.same(now, saved.copy(plan = "EV Rate C")))
        for (own in listOf(saved.withPrice(1, .11), saved.copy(holidays = emptySet()), saved.withSeason(0, saved.seasons[0].copy(week = saved.seasons[0].week.move(1, true))))) assertFalse(own.untouched)
        assertTrue("changed back", saved.withPrice(1, .11).withPrice(1, .1).untouched)
        assertFalse("saved before", saved.copy(listed = null).untouched)
        assertFalse("a rounding", saved.changedIn(saved.withPrice(1, .10001))); assertFalse("weekends are like weekdays, so holidays are nothing", saved.changedIn(saved.copy(onMonday = true)))
        assertTrue("other hours", saved.changedIn(saved.withSeason(0, saved.seasons[0].copy(weekend = Tariff.Day(listOf(Tariff.Day.Part(0, 1)))))))
        // one for the delivery alone stays that one
        val both = book("R\t\t20270102\t\t0.3", "R\t\t20260102\tp\t0.1"); assertEquals(.1, RateBook.same(both, both[1].tariff)!!.prices[0])
    }

    /** Where the utility sets its prices anew, a check says nothing from that day on. */
    @Test fun aCheckEndsWhenThePriceChanges() {
        val p = book("R\t20261201\t20270102\tc\t0.3\t\t\t\t20270201").single().tariff; val end = LocalDate.of(2027, 2, 1)
        assertEquals(end, p.changes); assertEquals(p, Tariff.read(org.json.JSONObject(p.json().toString())))
        assertTrue(p.surelyNow(end.minusDays(1))); assertFalse(p.surelyNow(end)); assertFalse(p.over(end.minusDays(1))); assertTrue(p.over(end))
        assertTrue("no such day known", p.copy(changes = null).surelyNow(LocalDate.of(2027, 12, 31))); assertFalse("not checked", p.copy(checked = false).surelyNow(end.minusDays(1))); assertFalse("old", p.copy(changes = null).surelyNow(LocalDate.of(2028, 8, 1)))
        for (u in all.filter { it.checked != null }) { val ends = open { RateBook.plans(it, u) }.filter { it.tariff.checked }.map { it.tariff.changes }; assertEquals(u.name, if (null in ends) null else ends.maxOf { it!! }, u.changes) }
        assertTrue(all.any { it.changes != null })
    }

    /** Seattle's Saturdays have the weekday's hours, its holidays Sunday's. */
    @Test fun aSaturdayLikeAWeekday() {
        val p = plans("seattle").first { it.name.startsWith("Residential Time of Use") }.tariff; assertTrue(p.workSaturday)
        assertEquals(listOf(0..359), p.cheap(LocalDate.of(2027, 3, 6))); assertEquals(p.week(LocalDate.of(2027, 3, 5)), p.week(LocalDate.of(2027, 3, 6)))
        assertNotEquals(p.week(LocalDate.of(2027, 3, 6)), p.week(LocalDate.of(2027, 3, 7))); assertEquals("Christmas 2027 is a Saturday", p.week(LocalDate.of(2027, 3, 7)), p.week(LocalDate.of(2027, 12, 25)))
    }
    private fun Tariff.week(d: LocalDate) = day(d)

    @Test fun foundByWhatPeopleType() {
        for ((typed, name) in listOf("sdge" to "San Diego Gas", "pg&e" to "Pacific Gas", "SCE" to "Southern California Edison", "con ed" to "Consolidated Edison", "coned" to "Consolidated Edison", "ladwp" to "Los Angeles Department",
            "FPL" to "Florida Power & Light", "san diego" to "San Diego Gas", "austin" to "Austin Energy")) assertTrue("$typed: ${RateBook.find(all, typed).take(3).map { it.name }}", RateBook.find(all, typed).take(4).any { it.name.startsWith(name) })
        assertTrue(RateBook.find(all, "zzzz").isEmpty()); assertEquals(all.size, RateBook.find(all, " ").size)
    }
}

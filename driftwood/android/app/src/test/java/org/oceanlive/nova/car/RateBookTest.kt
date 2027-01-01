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
        }
        assertEquals(text.size, at)
    }

    /** One plan against the utility's own table: three prices a season, twice a day cheap on weekdays, and its eight holidays. */
    @Test fun aPlanWithEverything() {
        val u = RateBook.find(all, "SDG&E").first(); assertEquals("San Diego Gas & Electric Co", u.name)
        val p = open { RateBook.plans(it, u) }.single { it.name.startsWith("EV-TOU-5 ") }.tariff
        assertEquals(LocalDate.of(2026, 6, 1), p.since); assertFalse(p.tiered)
        fun at(m: Int, d: Int, h: Int) = p.at(LocalDate.of(2026, m, d).atTime(h, 0))
        assertEquals(listOf(.12852, .49613, .12852, .49613, .79321, .49613), listOf(0, 6, 10, 14, 16, 21).map { at(7, 1, it) })
        assertEquals(listOf(.12115, .46639, .12115, .46639, .52292, .46639), listOf(5, 9, 13, 15, 20, 23).map { at(12, 2, it) })
        assertEquals(.12852, at(10, 31, 8)); assertEquals(.12115, at(11, 1, 8)); assertEquals(.49613, at(10, 30, 8))
        assertEquals(8, p.holidays.size); assertTrue(p.onMonday); assertEquals("Veterans Day, a Wednesday", .12115, at(11, 11, 8))
        assertEquals(listOf(0..359, 600..839), p.cheap(LocalDate.of(2026, 7, 1))); assertEquals(listOf(0..839), p.cheap(LocalDate.of(2026, 7, 4)))
        assertEquals(.12852, p.mean(1782889200000, 1782889200000 + 3600000, ZoneOffset.ofHours(-7))!!, 0.0)
    }

    private fun plans(typed: String) = RateBook.find(all, typed).first().let { u -> open { RateBook.plans(it, u) } }

    /** A plan that was checked against the utility's rate sheet takes the other one's place; recent ones first; what holds only a part of the price says so. */
    @Test fun checkedPlansAndParts() {
        val sce = plans("sce"); val prime = sce.single { it.name.startsWith("TOU-D-PRIME") && !it.name.endsWith("CPP") }.tariff
        assertEquals(LocalDate.of(2026, 7, 1), prime.updated); assertEquals(.60133, prime.at(LocalDate.of(2026, 7, 1).atTime(17, 0))!!, 1e-9); assertEquals(8, prime.holidays.size)
        assertEquals("checked on the sheet, which has none", 0, plans("pge").single { "EV2" in it.name }.tariff.holidays.size)
        assertEquals(sce.sortedByDescending { it.updated }.map { it.updated }, sce.map { it.updated })
        assertTrue("discontinued", plans("massachusetts electric").none { it.name == "R-4 Residential Time-of-Use" })
        assertFalse(plans("peco").first { it.name == "Residential Service (R)" }.tariff.part); plans("commonwealth edison").let { p -> assertTrue(p.any { it.tariff.part && it.name.startsWith("RDS ") }); assertTrue(p.any { !it.tariff.part && it.name.startsWith("BES ") }) }
        for (u in all) { val p = open { RateBook.plans(it, u) }; assertEquals(u.name, p.size, p.map { it.name to it.tariff.part }.toSet().size) }
    }

    @Test fun foundByWhatPeopleType() {
        for ((typed, name) in listOf("sdge" to "San Diego Gas", "pg&e" to "Pacific Gas", "SCE" to "Southern California Edison", "con ed" to "Consolidated Edison", "coned" to "Consolidated Edison", "ladwp" to "Los Angeles Department",
            "FPL" to "Florida Power & Light", "san diego" to "San Diego Gas", "austin" to "Austin Energy")) assertTrue("$typed: ${RateBook.find(all, typed).take(3).map { it.name }}", RateBook.find(all, typed).take(4).any { it.name.startsWith(name) })
        assertTrue(RateBook.find(all, "zzzz").isEmpty()); assertEquals(all.size, RateBook.find(all, " ").size)
    }
}

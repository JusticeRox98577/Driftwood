package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.car.CarHealth.Check
import org.oceanlive.nova.car.CarHealth.Seen
import org.oceanlive.nova.icc.BackgroundCar.Doing
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps

/** What the car noticed itself (car/CarHealth.kt), and when it is asked (car/HealthWatch.kt). */
class CarHealthTest {
    private val quiet = Seen(Check.entries.toSet())
    private fun result(seen: Seen = quiet, vararg wrong: Pair<Check, String?>) = CarHealth.result(seen) { c -> if (c in wrong.toMap()) wrong.toMap()[c] else "0" }

    @Test fun twoRequestsReadOnly() {
        assertEquals(20, CarHealth.NAMES.toSet().size); assertEquals(17, CarHealth.NAMES.count { it.endsWith("FLT") })
        for (n in CarHealth.NAMES) assertTrue(n, VhalProps.byName[n]?.let { VhalBridge.readable(it) && it.global } == true)
        assertFalse(CarHealth.CONFIRMED)
        // in every build, and the page says what it is worth
        assertTrue("OwnerPreview.tellsGuess(CarHealth.CONFIRMED)" in java.io.File("src/main/java/org/oceanlive/nova/ui/CarHealthPage.kt").readText())
    }

    @Test fun eachSignalsSentence() {
        assertEquals("The left low beam doesn't work", Check.LEFT_LOW_BEAM.found); assertEquals("The high brake light doesn't work", Check.HIGH_BRAKE_LIGHT.found)
        for (c in Check.entries) {
            assertEquals(c.name, listOf(c), result(quiet, c to "1").found)
            assertTrue(c.found, c.found.length < 60 && c.found.first().isUpperCase() && !c.found.endsWith("."))
            // left and right as the signal has them
            if ("_LE" in c.prop.removePrefix("FISKER_BUS2_BCM")) assertTrue(c.found, "left" in c.found)
            if (Regex("_BCM_RI").containsMatchIn(c.prop)) assertTrue(c.found, "right" in c.found)
        }
    }

    @Test fun onlyWhatThisCarHasSaidNothingForBefore() {
        // one that has always read 1 may mean something else here, or a lamp that was dead before: neither broken nor nothing
        result(Seen(), Check.PLATE to "1").let { assertTrue(it.found.isEmpty()); assertEquals(listOf(Check.PLATE), it.unclear); assertEquals("it was read", 20, it.read) }
        // the key battery's two values are known
        assertEquals(listOf(Check.KEY), result(Seen(), Check.KEY to "1").found)
        var seen = Seen().with { "0" }
        assertEquals(Check.entries.toSet(), seen.quiet); assertEquals(seen, Seen.of(seen.text())); assertEquals(Seen(), Seen.of("x,,"))
        seen = Seen().with { if (it == Check.COOLANT) "1" else null }; assertTrue("1 isn't quiet", seen.quiet.isEmpty())
    }

    /** Worn pads from the first day on: the page must not say that nothing was found. */
    @Test fun whatNobodyCanJudgeYetIsSaid() {
        val r = result(Seen(), Check.BRAKE_PADS to "1")
        assertEquals("One thing isn't clear yet", CarHealth.headline(r)); assertEquals("The car says something about the brake pads that Driftwood can't judge yet. Have them checked", CarHealth.unclear(r))
        assertEquals("Lights, brake pads, coolant and the key's battery", CarHealth.line(r)); assertEquals("Look at Car health: brake pads", CarHealth.note(r))
        assertEquals("The car says something about the coolant that Driftwood can't judge yet. Have it checked", CarHealth.unclear(result(Seen(), Check.COOLANT to "1")))
        result(Seen(), Check.COOLANT to "1", Check.PLATE to "1").let { assertEquals("2 things aren't clear yet", CarHealth.headline(it)); assertTrue("the coolant and license plate light that" in CarHealth.unclear(it)!!) }
        // beside something that is wrong for sure, that comes first
        result(Seen(), Check.KEY to "1", Check.PLATE to "1").let { assertEquals("One thing to look at", CarHealth.headline(it)); assertTrue(CarHealth.unclear(it) != null); assertEquals("The battery in your key is weak", CarHealth.note(it)) }
        // all lamps at 1: the car says it another way, so Home doesn't make a case of it
        val many = CarHealth.result(Seen()) { if (it.prop.endsWith("FLT")) "1" else "0" }
        assertTrue(CarHealth.unclear(many)!!.contains("and 14 more")); assertNull(CarHealth.note(many)); assertNull(CarHealth.unclear(result())); assertNull(CarHealth.unclear(null))
    }

    @Test fun whatWasntReadIsLeftOut() {
        val r = result(quiet, Check.KEY to null, Check.PLATE to "3", Check.BRAKE_PADS to "x")
        assertEquals(17, r.read); assertEquals("Nothing found", CarHealth.headline(r)); assertTrue(CarHealth.line(r).endsWith("17 of 20 could be read"))
        for (none in listOf(null, CarHealth.result(quiet) { null })) { assertEquals("Not read yet", CarHealth.headline(none)); assertTrue("once it answers" in CarHealth.line(none)) }
        assertEquals("Lights, brake pads, coolant and the key's battery", CarHealth.line(result()))
        assertEquals("One thing to look at", CarHealth.headline(result(quiet, Check.PLATE to "1")))
        // the worst first
        val two = result(quiet, Check.PLATE to "1", Check.BRAKE_PADS to "1")
        assertEquals(listOf(Check.BRAKE_PADS, Check.PLATE), two.found); assertEquals("2 things to look at", CarHealth.headline(two))
        // never that the car is fine
        for (t in listOf(CarHealth.headline(result()), CarHealth.line(result()))) for (w in listOf("fine", "OK", "good", "healthy")) assertFalse(t, w in t)
    }

    // ---- when ----

    private var now = 1_000_000L
    private var wall = 1_700_000_000_000L
    private val told = mutableListOf<Long>()
    private var says: (Check) -> String? = { "0" }
    private var asked = 0
    private var answers = true
    private val watch = HealthWatch.Engine({ now }, { wall }, {}, { told += it })
    private fun run(ms: Long, doing: Doing = Doing.PARKED) { val end = now + ms; while (now < end) {
        if (watch.every(doing) != null) { asked++; watch.got(if (!answers) emptyMap() else Check.entries.mapNotNull { c -> says(c)?.let { c.prop to it } }.toMap()) }
        now += 2_000; wall += 2_000
    } }

    @Test fun oneRoundPerStartAndOneWhenThePageAsks() {
        run(18_000); assertEquals("the car wakes up first", 0, asked)
        run(3_600_000); assertEquals(1, asked); assertEquals("Nothing found", CarHealth.headline(watch.last.value?.result))
        watch.ask(); run(60_000); assertEquals(2, asked)
        // the car slept
        now += 8 * 3_600_000L; wall += 8 * 3_600_000L; run(60_000); assertEquals(3, asked)
        run(60_000, Doing.DRIVING); assertEquals(3, asked)
    }

    @Test fun aFewTriesWithoutAnAnswer() {
        answers = false; run(600_000); assertEquals(HealthWatch.TRIES, asked); assertNull("nothing read is nothing known", watch.last.value)
        answers = true; watch.ask(); run(4_000); assertEquals(HealthWatch.TRIES + 1, asked); assertTrue(watch.last.value != null)
    }

    @Test fun oneQuietLineInParkOnceAWeek() {
        run(60_000); assertNull(watch.note.value)
        says = { if (it == Check.LEFT_LOW_BEAM) "1" else "0" }
        fun sleep(ms: Long) { now += ms; wall += ms; run(60_000) }
        sleep(8 * 3_600_000L); assertEquals("The left low beam doesn't work", watch.note.value)
        // as long as Home hasn't shown it, it is said again
        sleep(8 * 3_600_000L); assertTrue(watch.note.value != null)
        watch.shown(); watch.shown(); assertEquals(1, told.size); assertTrue("it stands until the car is driven", watch.note.value != null)
        run(4_000, Doing.DRIVING); assertNull(watch.note.value)
        sleep(24 * 3_600_000L); assertNull("told this week", watch.note.value)
        sleep(7 * 24 * 3_600_000L); assertTrue(watch.note.value != null)
        watch.ask(); assertNull("the page says it now", watch.note.value)
        // what was seen on the page needn't be said on Home as well
        run(60_000); sleep(8 * 3_600_000L); assertNull(watch.note.value)
        assertEquals("The brake pads are worn", CarHealth.note(result(quiet, Check.BRAKE_PADS to "1"))); assertNull(CarHealth.note(null as CarHealth.Result?))
        assertTrue(CarHealth.mayTell(null, wall)); assertTrue("a clock set back", CarHealth.mayTell(wall + 1, wall)); assertFalse(CarHealth.mayTell(wall - 1, wall))
    }

    /** Who drives off within twenty seconds hears of it at the next stop that day. */
    @Test fun atTheNextStopWhenTheDriverHadLeft() {
        says = { if (it == Check.COOLANT) "1" else "0" }; watch.recall(quiet, null)
        run(60_000, Doing.DRIVING); assertEquals(1, asked); assertNull(watch.note.value)
        run(4_000); assertEquals("The coolant is low", watch.note.value); watch.shown(); run(4_000, Doing.DRIVING); assertNull(watch.note.value)
        run(4_000); assertNull("once a week", watch.note.value); assertEquals(1, asked)
        // not a day later: a start has its own round
        val other = HealthWatch.Engine({ now }, { wall }, {}, {}).also { it.recall(quiet, null); it.every(Doing.DRIVING) }
        now += 30_000; wall += 30_000; other.every(Doing.DRIVING); other.got(Check.entries.associate { it.prop to (if (it == Check.COOLANT) "1" else "0") })
        now += 60_000; wall += 13 * 3_600_000L; other.every(Doing.PARKED); assertNull(other.note.value)
    }

    /** A service job needs the date or the odometer, not the bridge: its own line, its own week. */
    @Test fun aJobThatIsDueIsToldByItself() {
        val kept = mutableListOf<Long>(); val jobs = HealthWatch.Told({ wall }) { kept += it }
        val words = CarHealth.note(ServiceBook.Job.TIRES); assertEquals("Rotate the tires: due now", words)
        assertNull("in Park only", jobs.of(words, false)); assertNull(jobs.of(null, true)); assertEquals(words, jobs.of(words, true)); jobs.shown(); jobs.shown(); assertEquals(1, kept.size)
        assertEquals("until the car is driven", words, jobs.of(words, true)); assertNull(jobs.of(words, false)); assertNull("told this week", jobs.of(words, true))
        wall += CarHealth.WEEK_MS; assertEquals(words, jobs.of(words, true)); assertNull("done today", jobs.of(null, true))
    }

    /** "Look again" always ends in a word: the answer, or that there was none. */
    @Test fun theQuestionOfThePage() {
        run(60_000); assertNull(watch.question.value)
        watch.ask(); assertEquals(HealthWatch.Asked.LOOKING, watch.question.value); run(4_000); assertNull(watch.question.value)
        answers = false; watch.ask(); run(4_000); assertEquals(HealthWatch.Asked.LOOKING, watch.question.value); run(60_000); assertEquals(HealthWatch.Asked.NO_ANSWER, watch.question.value); assertTrue("what was read before stays", watch.last.value != null)
        watch.ask(); watch.giveUp(); assertEquals(HealthWatch.Asked.NO_ANSWER, watch.question.value); val n = asked; run(60_000); assertEquals("and nobody goes on asking", n, asked)
    }
}

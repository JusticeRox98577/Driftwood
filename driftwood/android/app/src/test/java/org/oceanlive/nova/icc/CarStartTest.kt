package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** An update of Driftwood isn't a car start: nothing meant for one, and so nothing that touches the climate, runs then. */
class CarStartTest {
    /** The head unit: what Driftwood kept, and whether the run that begins now counts as the car start. */
    private class Screen(var saved: CarStart.First?, var boot: String, var apk: Long) {
        fun run(at: Long): Boolean {
            val f = CarStart.first(saved, boot, apk, at)
            saved = f
            return CarStart.belongs(f, apk, at)
        }
    }

    /** A Driftwood installed as [apk] 100, last run in an earlier boot; the screen has just started. */
    private fun started() = Screen(CarStart.First("boot 1", apk = 100, at = 20_000), boot = "boot 2", apk = 100)

    @Test fun theScreenStartedIsACarStart() {
        assertTrue(started().run(25_000))
        // and the next one too
        val s = started()
        s.run(25_000); s.boot = "boot 3"
        assertTrue(s.run(30_000))
    }

    @Test fun anUpdateNeverIs() {
        val s = started()
        assertTrue(s.run(25_000))
        s.apk = 200
        assertFalse(s.run(20 * 60_000L))
        // Driftwood ends itself once or twice more after an update (Grants.kt: permissions, the compiled code)
        assertFalse(s.run(20 * 60_000L + 5_000)); assertFalse(s.run(27 * 60_000L))
        // the next start of the screen is a car start again
        s.boot = "boot 3"
        assertTrue(s.run(25_000))
    }

    @Test fun norRightAfterTheCarStarted() {
        val s = started()
        assertTrue(s.run(25_000))
        s.apk = 200
        assertFalse(s.run(60_000)); assertFalse(s.run(61_000))
    }

    /** The run at the car start wasn't kept (no boot id, or an older Driftwood without this ran in between): the update isn't one all the same. */
    @Test fun anUpdateSoonAfterAStartThatWasNotKept() {
        for (at in listOf(150_000L, 240_000L, 9 * 60_000L)) { val s = started(); s.apk = 200; assertFalse("$at", s.run(at)); assertFalse(s.run(at + 5_000)) }
        // put in as the car went off, and run for the first time as the screen comes on
        val s = started(); s.apk = 200; assertTrue(s.run(40_000))
    }

    /** The settings can't be read yet as the process begins: not a start for now, but asked again. */
    @Test fun aLookThatFailsIsNotKept() {
        var looks = 0
        val a = CarStart.Answer { if (++looks < 3) error("locked") else true }
        assertFalse(a.get()); assertFalse(a.get()); assertTrue(a.get()); assertTrue(a.get())
        assertEquals("once known it stays", 3, looks)
        looks = 0; val no = CarStart.Answer { looks++; false }
        assertFalse(no.get()); assertFalse(no.get()); assertEquals(1, looks)
    }

    @Test fun aCrashCountsOnlyRightAfterTheCarStart() {
        val s = started()
        assertTrue(s.run(25_000))
        assertTrue("what it was about to do may go on", s.run(25_000 + CarStart.AGAIN_MS))
        assertFalse(s.run(25_001 + CarStart.AGAIN_MS))
        assertFalse(s.run(3_600_000))
    }

    @Test fun justInstalledOrUpdatedFromAnOlderDriftwoodIsNot() {
        val s = Screen(null, "boot 2", 200)
        assertFalse(s.run(40_000)); assertFalse(s.run(41_000))
        s.boot = "boot 3"
        assertTrue(s.run(25_000))
    }

    @Test fun startedLongAfterTheScreenIsNot() {
        val s = started()
        assertFalse(s.run(CarStart.LATE_MS + 1)); assertFalse(s.run(CarStart.LATE_MS + 2))
    }

    /** Why each feature's own "once per car start" isn't enough: a start that was left out isn't kept, so it would still be due. */
    @Test fun aStartThatWasLeftOutWouldStillBeDue() {
        val waited = ClimateAutoOnStart.startCheck(enabled = true, learned = true, gearKnown = false, parked = false, bootId = "b", lastBootId = null,
            waitedMs = ClimateAutoOnStart.GEAR_WAIT_MS)
        assertTrue(waited is ClimateAutoOnStart.StartCheck.Skip)
        assertEquals(ClimateAutoOnStart.StartCheck.Run, ClimateAutoOnStart.startCheck(enabled = true, learned = true, gearKnown = true, parked = true,
            bootId = "b", lastBootId = null, waitedMs = 0))
        assertEquals(FiPilotShortcut.Start.RUN, FiPilotShortcut.startCheck(enabled = true, gearKnown = true, parked = true, bootId = "b", lastBootId = null, waitedMs = 0))
    }

    /** After an update the watcher starts without the kept key: the one that is in is learned, a real change still applies. */
    @Test fun theKeyThatWasInAlreadyAppliesNothing() {
        var s = FobTrigger.State(baseline = null)
        val applied = ArrayList<Int>()
        for (r in listOf(1, 1, 1, 2, 2, 2)) {
            val step = FobTrigger.step(s, r, parked = true, demo = false, autoSlots = setOf(1, 2))
            s = step.state
            step.apply?.let { applied += it }
        }
        assertEquals(listOf(2), applied)
    }

    /** The process runs from the start, Driftwood's first window comes when somebody opens it: after two minutes nobody gets in any more. */
    @Test fun aFirstWindowLongAfterTheStart() {
        assertTrue(CarStart.recent(20_000, 20_000)); assertTrue(CarStart.recent(20_000, 20_000 + CarStart.AGAIN_MS))
        assertFalse(CarStart.recent(20_000, 20_001 + CarStart.AGAIN_MS)); assertFalse(CarStart.recent(20_000, 40 * 60_000L))
        assertFalse(CarStart.recent(CarStart.NOT_A_START, 0)); assertFalse("the clock starts anew", CarStart.recent(20_000, 10_000))
    }

    /** Everything set for a car start asks first, before anything of it runs. */
    @Test fun whatIsSetForACarStartAsks() {
        val root = File("src/main/java/org/oceanlive/nova").let { if (it.exists()) it else File("app/src/main/java/org/oceanlive/nova") }
        fun code(f: String) = File(root, f).readText()
        fun ordered(what: String, src: String, vararg parts: String) {
            var from = 0
            for (p in parts) {
                val i = src.indexOf(p, from)
                assertTrue("$what: $p", i >= 0)
                from = i + p.length
            }
        }
        ordered("noted at every start", code("DriftwoodApp.kt"), "override fun onCreate()", "CarStart.isStart(this)")
        val service = code("icc/BackButtonService.kt")
        ordered("climate AUTO and the FiPilot page", service, "if (startOver || !CarStart.isStart(this))", "else if (ClimateAutoOnStart.enabled(this)) ClimateAutoOnStart.atStart(",
            "else if (FiPilotShortcut.enabled(this))", "main.postDelayed({ startOver = true }, START_OVER_MS)")
        ordered("once in a process, not in each new service", service, "companion object {", "private var startOver = false")
        ordered("the centre screen's turn", code("icc/ScreenAtStart.kt").substringAfter("fun start(context: Context)"), "if (CarStart.isStart(c)) begin(c, \"Driftwood started\")")
        ordered("which still turns when the car woke", code("icc/ScreenAtStart.kt").substringAfter("private fun tick()"), "begin(c, \"car woke\")")
        assertEquals(1, Regex("""ClimateAutoOnStart\.atStart\(""").findAll(service).count())
        ordered("heated seats", code("icc/AutoSeatHeatRunner.kt").substringAfter("fun atServiceStart("), "saved != null -> AutoSeatHeat.takenUp(saved, CarStart.isStart(c))", "!CarStart.isStart(c) -> return", "AutoSeatHeat.start(")
        ordered("the owner's apps", code("icc/StartWithCar.kt").substringAfter("fun atServiceStart("), "if (!CarStart.isStart(c)) return", "main.postDelayed(check, wait)")
        ordered("the key's profile", code("icc/CarProfiles.kt").substringAfter("fun startWatch("), "if (CarStart.justNow(app) && p.contains(KEY_FOB))", "watchLoop(app)")
    }
}

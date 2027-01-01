package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.StartWithCar.AppFacts
import org.oceanlive.nova.icc.StartWithCar.Config
import org.oceanlive.nova.icc.StartWithCar.Entry
import org.oceanlive.nova.icc.StartWithCar.How
import org.oceanlive.nova.icc.StartWithCar.Svc

class StartWithCarTest {
    private val nova = "org.oceanlive.nova"
    private val coast = "com.coastplay"
    private val music = "com.example.music"
    private val tracker = "com.example.tracker"
    private val video = "org.videolan.vlc"
    private val apps = mapOf(
        coast to AppFacts(launchable = true),
        music to AppFacts(launchable = true, service = "com.example.music.Sync"),
        tracker to AppFacts(launchable = true),
        video to AppFacts(launchable = true),
        nova to AppFacts(launchable = true),
    )
    private fun isVideo(p: String) = p == video
    private fun mayDrive(p: String) = p == coast || p == nova
    private fun plan(c: Config, parked: Boolean = true, busy: Boolean = false) =
        StartWithCar.plan(c, apps, nova, parked, ::isVideo, ::mayDrive, busy)

    @Test fun defaultChangesNothing() {
        val p = plan(Config())
        assertTrue(p.steps.isEmpty())
        assertTrue(p.skipped.isEmpty())
        // apps in the list but switched off: nothing either
        assertTrue(plan(Config(listOf(Entry(coast), Entry(tracker)))).steps.isEmpty())
        assertTrue(StartWithCar.decode(null).isEmpty())
    }

    @Test fun startsInOrderStaggeredThenDriftwoodInFront() {
        val c = Config(listOf(Entry(tracker, on = true), Entry(coast, on = true), Entry(music, on = true)))
        val p = plan(c)
        assertEquals(listOf(tracker, coast, music, nova), p.steps.map { it.pkg })
        assertEquals(listOf(How.OPEN, How.OPEN, How.SERVICE, How.NOVA), p.steps.map { it.how })
        assertEquals(listOf(0L, 1_500L, 3_000L, 4_500L), p.steps.map { it.atMs })
        assertEquals("com.example.music.Sync", p.steps[2].service)
    }

    @Test fun backgroundOffOpensTheScreenEvenWithAService() {
        val p = plan(Config(listOf(Entry(music, on = true, background = false))))
        assertEquals(listOf(How.OPEN, How.NOVA), p.steps.map { it.how })
    }

    @Test fun onlyServicesLeaveTheScreenAlone() {
        val p = plan(Config(listOf(Entry(music, on = true))))
        assertEquals(listOf(How.SERVICE), p.steps.map { it.how })
    }

    @Test fun showFirstOpensLastAndStays() {
        val c = Config(listOf(Entry(coast, on = true), Entry(tracker, on = true), Entry(music, on = true)), front = coast)
        val p = plan(c)
        assertEquals(listOf(tracker, music, coast), p.steps.map { it.pkg })
        assertEquals(How.FRONT, p.steps.last().how)
        assertTrue(p.steps.none { it.how == How.NOVA })
    }

    @Test fun showFirstNotInstalledOrDriftwoodFallsBackToDriftwood() {
        val gone = plan(Config(listOf(Entry(tracker, on = true), Entry("com.gone.app", on = true)), front = "com.gone.app"))
        assertEquals(listOf(tracker, nova), gone.steps.map { it.pkg })
        assertTrue(gone.skipped.any { it.first == "com.gone.app" })
        val self = plan(Config(listOf(Entry(tracker, on = true)), front = nova))
        assertEquals(How.NOVA, self.steps.last().how)
    }

    @Test fun neverDriftwoodItselfNorTwice() {
        val p = plan(Config(listOf(Entry(nova, on = true), Entry(tracker, on = true), Entry(tracker, on = true))))
        assertEquals(listOf(tracker, nova), p.steps.map { it.pkg })
    }

    @Test fun noVideoAppOutsidePark() {
        val c = Config(listOf(Entry(video, on = true), Entry(coast, on = true), Entry(tracker, on = true), Entry(music, on = true)))
        val p = plan(c, parked = false)
        // CoastPlay may open while driving; the video app and the Park-only app don't; services still start;
        // Driftwood isn't raised outside Park (the driving logic owns the screen)
        // CoastPlay for a moment outside Park: left out (it opens there only as Show first, its drive window)
        assertEquals(listOf(music to How.SERVICE), p.steps.map { it.pkg to it.how })
        assertTrue(p.skipped.any { it.first == coast && it.second.startsWith("not in Park") })
        assertTrue(p.skipped.contains(video to "video app, not in Park"))
        assertTrue(p.skipped.contains(tracker to "not in Park"))
        // a video app shown first outside Park: not shown
        val f = plan(Config(listOf(Entry(video, on = true)), front = video), parked = false)
        assertTrue(f.steps.isEmpty())
        // in Park the video app starts
        assertEquals(listOf(video, nova), plan(Config(listOf(Entry(video, on = true)))).steps.map { it.pkg })
    }

    @Test fun coastPlayOutsideParkOnlyAsShowFirst() {
        // not as an ordinary step (no plain launch while driving), nor as a refused service's fallback screen
        val p = plan(Config(listOf(Entry(coast, on = true), Entry(music, on = true))), parked = false)
        assertEquals(listOf(music to How.SERVICE), p.steps.map { it.pkg to it.how })
        assertFalse(StartWithCar.allowed(How.OPEN, coast, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
        assertTrue(StartWithCar.allowed(How.FRONT, coast, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
        assertTrue(StartWithCar.allowed(How.OPEN, coast, parked = true, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
        // shown first: still opens outside Park
        val f = plan(Config(listOf(Entry(coast, on = true), Entry(music, on = true)), front = coast), parked = false)
        assertEquals(listOf(music to How.SERVICE, coast to How.FRONT), f.steps.map { it.pkg to it.how })
        // in Park: an ordinary step, then Driftwood
        assertEquals(listOf(How.OPEN, How.NOVA), plan(Config(listOf(Entry(coast, on = true)))).steps.map { it.how })
    }

    @Test fun refusedServiceThatOpenedItsScreenStillEndsWithDriftwood() {
        // only services planned, but one fell back to its screen: Driftwood comes back
        assertTrue(StartWithCar.closeWithNova(opened = true, endShown = false))
        // nothing opened, or a show-first / Driftwood step already put a screen in front: nothing more
        assertFalse(StartWithCar.closeWithNova(opened = false, endShown = false))
        assertFalse(StartWithCar.closeWithNova(opened = true, endShown = true))
        assertFalse(StartWithCar.closeWithNova(opened = false, endShown = true))
    }

    @Test fun videoServiceNotOutsidePark() {
        assertFalse(StartWithCar.allowed(How.SERVICE, video, parked = false, isVideo = true, mayOpenDriving = false, screenBusy = false, reverse = false))
        assertTrue(StartWithCar.allowed(How.SERVICE, video, parked = true, isVideo = true, mayOpenDriving = false, screenBusy = true, reverse = false))
    }

    @Test fun busyScreenOnlyLetsServicesThrough() {
        val p = plan(Config(listOf(Entry(tracker, on = true), Entry(music, on = true))), busy = true)
        assertEquals(listOf(music to How.SERVICE), p.steps.map { it.pkg to it.how })
        assertFalse(StartWithCar.allowed(How.NOVA, nova, parked = true, isVideo = false, mayOpenDriving = true, screenBusy = true, reverse = false))
        assertFalse(StartWithCar.allowed(How.NOVA, nova, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
    }

    /** The camera shows: no screen of any kind, in any reading of Park, only a service without one. */
    @Test fun nothingOpensInReverse() {
        for (pkg in listOf(coast, music, tracker, video, nova)) for (how in How.entries) for (parked in listOf(true, false)) for (may in listOf(true, false)) {
            val ok = StartWithCar.allowed(how, pkg, parked, isVideo(pkg), may, screenBusy = false, reverse = true)
            assertEquals("$how $pkg", how == How.SERVICE && (parked || !isVideo(pkg)), ok)
        }
        // out of Reverse, and not in Park, the same apps open: an ordinary one, and CoastPlay as "show first"
        assertTrue(StartWithCar.allowed(How.OPEN, music, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
        assertTrue(StartWithCar.allowed(How.FRONT, coast, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false, reverse = false))
    }

    /** Backing out while the apps start: the step waits and the ones after it with it, none is lost and none comes early. */
    @Test fun theRunWaitsOutReverse() {
        var now = 0L; var reverse = false
        val due = ArrayList<Pair<Long, () -> Unit>>()
        fun runTo(end: Long) {
            while (true) {
                val next = due.filter { it.first <= end }.minByOrNull { it.first } ?: break
                due.remove(next); now = next.first; next.second()
            }
            now = end
        }
        val ran = ArrayList<Pair<String, Long>>()
        fun go(steps: List<String>) {
            StartWithCar.outOfReverse(StartWithCar.GAP_MS, { reverse }, { ms, a -> due += (now + ms) to a }) {
                assertFalse(reverse); ran += steps.first() to now
                if (steps.size > 1) go(steps.drop(1))
            }
        }
        go(listOf(tracker, music, coast))
        runTo(2_000); assertEquals(listOf(tracker to 1_500L), ran)
        reverse = true; runTo(600_000); assertEquals("nothing, however long it takes", 1, ran.size)
        reverse = false; runTo(602_000); assertEquals(listOf(tracker, music), ran.map { it.first })
        assertEquals("one at a time after it too", 1, due.size)
        runTo(610_000); assertEquals(listOf(tracker, music, coast), ran.map { it.first })
        assertEquals(StartWithCar.GAP_MS, ran[2].second - ran[1].second); assertTrue(due.isEmpty())
    }

    @Test fun everyStepGoesThroughTheWait() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/StartWithCar.kt").readText()
        val start = src.substringAfter("fun atServiceStart(").substringBefore("/** Settings, \"Run now\"")
        assertTrue("before the start counts as done", start.indexOf("if (Driving.reversing(v)) { main.postDelayed(this, 1_000); return }") in
            0 until start.indexOf("putString(KEY_BOOT, bootId)"))
        assertTrue("and after the apps were looked up", "later(0) { if (alive()) run(c, \"car start\", apps) }" in start)
        val run = src.substringAfter("private fun run(c: Context").substringBefore("/** One step, checked again first.")
        assertFalse("no timer of its own", "postDelayed" in run)
        assertTrue(src.contains("outOfReverse(delayMs, { Driving.reversing(vehicle()) }"))
        val step = src.substringAfter("private fun step(c: Context").substringBefore("private fun open(")
        assertEquals("the step, and a refused service's screen", 2, Regex("screenBusy\\(\\), reverse\\)").findAll(step).count())
    }

    @Test fun picksOnlyOneStartableService() {
        assertEquals("a.S", StartWithCar.pickService(listOf(Svc("a.S", true, true, null), Svc("a.P", true, true, "x.PERM"), Svc("a.I", false, true, null))))
        assertNull(StartWithCar.pickService(listOf(Svc("a.S", true, true, null), Svc("a.T", true, true, ""))))
        assertNull(StartWithCar.pickService(listOf(Svc("a.S", true, false, null))))
        assertNull(StartWithCar.pickService(emptyList()))
    }

    @Test fun rowsKeepSavedOrderThenOtherInstalledAppsOff() {
        val c = Config(listOf(Entry(music, on = true), Entry("com.gone.app", on = true), Entry(coast)))
        val rows = StartWithCar.rows(c, listOf(coast, tracker, music, nova), nova)
        assertEquals(listOf(music, coast, tracker), rows.map { it.pkg })
        assertEquals(listOf(true, false, false), rows.map { it.on })
    }

    @Test fun moveUpAndDown() {
        val rows = listOf(Entry("a.a"), Entry("b.b"), Entry("c.c"))
        assertEquals(listOf("b.b", "a.a", "c.c"), StartWithCar.move(rows, "b.b", up = true).map { it.pkg })
        assertEquals(listOf("a.a", "c.c", "b.b"), StartWithCar.move(rows, "b.b", up = false).map { it.pkg })
        assertEquals(rows, StartWithCar.move(rows, "a.a", up = true))
        assertEquals(rows, StartWithCar.move(rows, "c.c", up = false))
        assertEquals(rows, StartWithCar.move(rows, "x.x", up = true))
    }

    @Test fun frontAndOnSwitches() {
        val c = Config(listOf(Entry(coast), Entry(tracker, on = true)))
        val f = StartWithCar.setFront(c, coast)
        assertEquals(coast, f.front)
        assertTrue(f.entries.first { it.pkg == coast }.on)
        assertNull(StartWithCar.setOn(f, coast, false).front)
        assertEquals(coast, StartWithCar.setOn(f, tracker, false).front)
        assertNull(StartWithCar.setFront(f, null).front)
    }

    @Test fun savedFormRoundTrips() {
        val e = listOf(Entry(coast, on = true, background = false), Entry(music, on = false, background = true))
        assertEquals(e, StartWithCar.decode(StartWithCar.encode(e)))
        // broken lines and repeats are dropped; a missing background flag means background
        assertEquals(listOf(Entry(coast, on = true, background = true)),
            StartWithCar.decode("$coast\t1\n\nnot a package\t1\t1\n$coast\t0\t0"))
    }

    /** "BridgeTester" was picked for Driftwood's bridge: it opens no more, not even where it is saved. */
    @Test fun theMakersTestToolsStayShut() {
        val tool = "com.harman.bridgetester"; val other = "org.example.music"
        val c = StartWithCar.withoutTools(StartWithCar.Config(listOf(StartWithCar.Entry(tool, on = true), StartWithCar.Entry(other, on = true)), front = tool))
        assertEquals(StartWithCar.Config(listOf(StartWithCar.Entry(other, on = true))), c)
        assertEquals("the rest stays", c.copy(front = other), StartWithCar.withoutTools(c.copy(front = other)))
        val main = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("ui/AppsScreen.kt", "ui/DockStrip.kt", "icc/StartWithCar.kt")) org.junit.Assert.assertTrue(f, "WorkshopTools.isOne" in java.io.File(main, f).readText())
        val named = main.walkTopDown().filter { it.extension == "kt" && tool in it.readText() }.map { it.name }.toList()
        assertEquals("nothing opens it", listOf("WorkshopTools.kt"), named)
    }

    /** Driftwood's bridge is on in the list, once for everybody, and stays off for who switches it off after that. */
    @Test fun theBridgeIsOnInTheList() {
        val b = StartWithCar.BRIDGE; val other = StartWithCar.Entry("org.example.music", on = true)
        val fresh = StartWithCar.withBridge(StartWithCar.Config(), again = false)
        assertEquals(listOf(StartWithCar.Entry(b, on = true)), fresh.entries); assertTrue(StartWithCar.bridgeOn(fresh))
        val saved = StartWithCar.Config(listOf(other, StartWithCar.Entry(b, on = false)), front = b)
        assertEquals("the order stays", listOf(other, StartWithCar.Entry(b, on = true)), StartWithCar.withBridge(saved, again = true).entries)
        assertFalse("switched off since", StartWithCar.bridgeOn(StartWithCar.withBridge(saved, again = false)))
        assertNull("it has nothing to show first", StartWithCar.withBridge(saved, again = false).front)
        assertEquals("not where it isn't installed", listOf(other), StartWithCar.rows(StartWithCar.withBridge(StartWithCar.Config(listOf(other)), true), listOf(other.pkg), "nova"))
        // started by the one who knows its rules, never as an app of the list
        val apps = mapOf(b to StartWithCar.AppFacts(true, "Service"), other.pkg to StartWithCar.AppFacts(true))
        val p = StartWithCar.plan(StartWithCar.Config(listOf(StartWithCar.Entry(b, on = true), other), front = b), apps, "nova", true, { false }, { true })
        assertEquals(listOf(other.pkg, "nova"), p.steps.map { it.pkg })
    }

    /** The old bridge app is taken off the car by Driftwood: the bridge's switch stays, and what it says is kept. */
    @Test fun theBridgeKeepsItsSwitchWithoutTheOldApp() {
        val b = StartWithCar.BRIDGE; val music = StartWithCar.Entry("org.example.music", on = false)
        val off = listOf(StartWithCar.Entry(b, on = false), music)
        for (apps in listOf(listOf(music.pkg), listOf(b, music.pkg)))
            assertEquals("its own switch, never a second one in the list", listOf(music), StartWithCar.rows(StartWithCar.Config(off), apps, "org.oceanlive.nova"))
        // another app switched on: the bridge stays off, and on again it is on
        val saved = StartWithCar.Config(StartWithCar.kept(listOf(music.copy(on = true)), off))
        assertFalse(StartWithCar.bridgeOn(StartWithCar.withBridge(saved, again = false)))
        assertTrue(StartWithCar.bridgeOn(StartWithCar.setOn(saved, b, true)))
        assertTrue(saved.entries.first { it.pkg == music.pkg }.on)
        val src = java.io.File("src/main/java/org/oceanlive/nova/ui/StartWithCarSettings.kt").readText()
        assertTrue("if (BridgeSetup.installed(context)) Row(" in src)
    }
}

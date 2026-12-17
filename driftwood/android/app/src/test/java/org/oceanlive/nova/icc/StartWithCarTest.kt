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
        assertFalse(StartWithCar.allowed(How.OPEN, coast, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false))
        assertTrue(StartWithCar.allowed(How.FRONT, coast, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false))
        assertTrue(StartWithCar.allowed(How.OPEN, coast, parked = true, isVideo = false, mayOpenDriving = true, screenBusy = false))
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
        assertFalse(StartWithCar.allowed(How.SERVICE, video, parked = false, isVideo = true, mayOpenDriving = false, screenBusy = false))
        assertTrue(StartWithCar.allowed(How.SERVICE, video, parked = true, isVideo = true, mayOpenDriving = false, screenBusy = true))
    }

    @Test fun busyScreenOnlyLetsServicesThrough() {
        val p = plan(Config(listOf(Entry(tracker, on = true), Entry(music, on = true))), busy = true)
        assertEquals(listOf(music to How.SERVICE), p.steps.map { it.pkg to it.how })
        assertFalse(StartWithCar.allowed(How.NOVA, nova, parked = true, isVideo = false, mayOpenDriving = true, screenBusy = true))
        assertFalse(StartWithCar.allowed(How.NOVA, nova, parked = false, isVideo = false, mayOpenDriving = true, screenBusy = false))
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
}

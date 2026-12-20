package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CoastPlaySwap.Front
import org.oceanlive.nova.icc.CoastPlaySwap.Route
import org.oceanlive.nova.link.Gear

class CoastPlaySwapTest {
    @Test fun tapGoesToTheOtherApp() {
        assertEquals(Front.COASTPLAY, CoastPlaySwap.target(Front.NOVA))
        assertEquals(Front.COASTPLAY, CoastPlaySwap.target(Front.FISKER))
        assertEquals(Front.NOVA, CoastPlaySwap.target(Front.COASTPLAY))
    }

    @Test fun novaOverlayOnlyWhenNovaChosen() {
        assertTrue(CoastPlaySwap.novaOverlayOnLock(Front.NOVA, true))
        assertFalse(CoastPlaySwap.novaOverlayOnLock(Front.COASTPLAY, true))
        assertFalse(CoastPlaySwap.novaOverlayOnLock(Front.FISKER, true))
    }

    @Test fun novaCoversLockWhenCoastPlayCannotShowWhileDriving() {
        assertTrue(CoastPlaySwap.novaOverlayOnLock(Front.COASTPLAY, false))
        assertFalse(CoastPlaySwap.novaOverlayOnLock(Front.FISKER, false))
    }

    @Test fun otherAppsEndTheChoice() {
        val nova = "org.oceanlive.nova"; val fisker = "com.tomtom.ivi.fisker.product.fiskerapp"
        assertTrue(CoastPlaySwap.otherApp("org.organicmaps", nova, fisker))
        assertFalse(CoastPlaySwap.otherApp(nova, nova, fisker))
        assertFalse(CoastPlaySwap.otherApp(fisker, nova, fisker))
        assertFalse(CoastPlaySwap.otherApp("com.coastplay", nova, fisker))
        assertFalse(CoastPlaySwap.otherApp(null, nova, fisker))
    }

    @Test fun recognisesCoastPlayActivitiesOnly() {
        assertTrue(CoastPlaySwap.isCoastPlay("com.coastplay", "com.shilapi.xcertplay.MainActivity"))
        assertTrue(CoastPlaySwap.isCoastPlay("com.coastplay.hudtest", "com.shilapi.xcertplay.CarPlayActivity"))
        assertFalse(CoastPlaySwap.isCoastPlay("com.coastplay", "android.widget.FrameLayout"))
        assertFalse(CoastPlaySwap.isCoastPlay("org.oceanlive.nova", "org.oceanlive.nova.MainActivity"))
        assertFalse(CoastPlaySwap.isCoastPlay(null, "x.Activity"))
    }

    @Test fun novaStaysBehindCoastPlay() {
        assertFalse(CoastPlaySwap.novaMayTakeFront("com.coastplay"))
        assertFalse(CoastPlaySwap.novaMayTakeFront("com.coastplay.hudtest"))
        assertTrue(CoastPlaySwap.novaMayTakeFront("com.tomtom.ivi.fisker.product.fiskerapp"))
        assertTrue(CoastPlaySwap.novaMayTakeFront("org.oceanlive.nova"))
        assertTrue(CoastPlaySwap.novaMayTakeFront(null))
    }

    /** Just out of Park (driving isn't confirmed yet, no lock): a gear that is read counts at once, an unread one doesn't. */
    @Test fun aGearThatIsReadLetsOnlyWindowsShow() {
        for (g in listOf(Gear.D, Gear.R, Gear.N)) assertTrue("$g", CoastPlaySwap.onlyWindowsShow(g, 0, lockUp = false))
        assertFalse(CoastPlaySwap.onlyWindowsShow(Gear.UNKNOWN, 0, lockUp = false))
        assertFalse(CoastPlaySwap.onlyWindowsShow(null, null, lockUp = false))
        assertTrue(CoastPlaySwap.onlyWindowsShow(Gear.UNKNOWN, 0, lockUp = true))       // the car's lock is up
        assertTrue(CoastPlaySwap.onlyWindowsShow(Gear.UNKNOWN, 400, lockUp = false))    // it moves
        for (lock in listOf(true, false)) for (kmh in listOf(0, 20)) assertFalse(CoastPlaySwap.onlyWindowsShow(Gear.P, kmh, lock))
    }

    @Test fun openingCoastPlayFromNovaGoesTheSwapWayWhenItCanDrive() {
        val c = "com.coastplay"
        // any gear but Reverse, with the service running
        assertEquals(Route.SWAP, CoastPlaySwap.route(c, serviceRunning = true, canDrive = true, parked = false, reverse = false))
        assertEquals(Route.SWAP, CoastPlaySwap.route(c, serviceRunning = true, canDrive = true, parked = true, reverse = false))
        assertEquals(Route.SWAP, CoastPlaySwap.route("com.coastplay.hudtest", true, true, false, false))
        // Reverse: unchanged (the camera shows)
        assertEquals(Route.PLAIN, CoastPlaySwap.route(c, true, true, false, reverse = true))
        // no service: as before
        assertEquals(Route.PLAIN, CoastPlaySwap.route(c, serviceRunning = false, canDrive = true, parked = false, reverse = false))
    }

    @Test fun oldCoastPlayOpensAsBeforeWithTheNoticeWhileDriving() {
        assertEquals(Route.PLAIN_UPDATE, CoastPlaySwap.route("com.coastplay", true, canDrive = false, parked = false, reverse = false))
        assertEquals(Route.PLAIN_UPDATE, CoastPlaySwap.route("com.coastplay", false, canDrive = false, parked = false, reverse = false))
        assertEquals(Route.PLAIN, CoastPlaySwap.route("com.coastplay", true, canDrive = false, parked = true, reverse = false))
    }

    @Test fun otherAppsAreNeverRouted() {
        // every other app keeps its own path (Driving.mayOpen still decides there)
        for (p in listOf("com.netflix.mediaclient", "org.oceanlive.nova", "com.coastplayer", "com.spotify.music"))
            assertEquals(Route.PLAIN, CoastPlaySwap.route(p, true, true, false, false))
    }

    @Test fun lockOverCoastPlayShowsItsDriveWindow() {
        assertTrue(CoastPlaySwap.shouldDriveWindow(true, "com.coastplay", canDrive = true, reverse = false))
        assertTrue(CoastPlaySwap.shouldDriveWindow(true, "com.coastplay.hudtest", canDrive = true, reverse = false))
        // a repeat of the lock, another app under it, an old CoastPlay, Reverse: no
        assertFalse(CoastPlaySwap.shouldDriveWindow(false, "com.coastplay", true, false))
        assertFalse(CoastPlaySwap.shouldDriveWindow(true, "org.oceanlive.nova", true, false))
        assertFalse(CoastPlaySwap.shouldDriveWindow(true, "com.tomtom.ivi.fisker.product.fiskerapp", true, false))
        assertFalse(CoastPlaySwap.shouldDriveWindow(true, null, true, false))
        assertFalse(CoastPlaySwap.shouldDriveWindow(true, "com.coastplay", canDrive = false, reverse = false))
        assertFalse(CoastPlaySwap.shouldDriveWindow(true, "com.coastplay", canDrive = true, reverse = true))
    }

    @Test fun updateNoticeOnlyForAnOldCoastPlayUnderANewLock() {
        assertTrue(CoastPlaySwap.needsUpdateNotice(true, "com.coastplay", canDrive = false))
        assertFalse(CoastPlaySwap.needsUpdateNotice(true, "com.coastplay", canDrive = true))
        assertFalse(CoastPlaySwap.needsUpdateNotice(false, "com.coastplay", canDrive = false))
        assertFalse(CoastPlaySwap.needsUpdateNotice(true, "org.oceanlive.nova", canDrive = false))
    }

    @Test fun updateNoticeOncePerLockAndNeverLooping() {
        assertTrue(CoastPlaySwap.noticeDue(lockSeq = 1, shownSeq = -1, nowMs = 1000, shownAtMs = null))
        assertFalse(CoastPlaySwap.noticeDue(1, 1, 999_999, 1000))                    // same lock event
        assertFalse(CoastPlaySwap.noticeDue(2, 1, 1000 + CoastPlaySwap.NOTICE_GAP_MS - 1, 1000))   // a new lock right after
        assertTrue(CoastPlaySwap.noticeDue(2, 1, 1000 + CoastPlaySwap.NOTICE_GAP_MS, 1000))
    }
    @Test fun lockOverCoastPlayWaitsForTheGearWhileItStillReadsPark() {
        val c = "com.coastplay"
        // the gear lags the lock: still Park decides nothing yet (backing out must never put a window over the camera)
        assertEquals(CoastPlaySwap.LockStep.WAIT, CoastPlaySwap.lockStep(true, c, canDrive = true, parked = true, reverse = false))
        assertEquals(CoastPlaySwap.LockStep.AFTER_REVERSE, CoastPlaySwap.lockStep(true, c, canDrive = true, parked = false, reverse = true))
        assertEquals(CoastPlaySwap.LockStep.DRIVE_WINDOW, CoastPlaySwap.lockStep(true, c, canDrive = true, parked = false, reverse = false))
        assertEquals(CoastPlaySwap.LockStep.UPDATE_NOTICE, CoastPlaySwap.lockStep(true, c, canDrive = false, parked = true, reverse = false))
        assertEquals(CoastPlaySwap.LockStep.NONE, CoastPlaySwap.lockStep(false, c, true, false, false))
        assertEquals(CoastPlaySwap.LockStep.NONE, CoastPlaySwap.lockStep(true, "org.oceanlive.nova", true, false, false))
        assertEquals(CoastPlaySwap.LockStep.NONE, CoastPlaySwap.lockStep(true, null, true, false, false))
    }

    @Test fun coastPlayWindowStepsAsideInReverseAndComesBackWhileDriving() {
        assertTrue(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = true, pending = false))
        assertTrue(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = false, pending = true))
        assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = false, pending = false))
        assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = false, coastChosen = true, showing = true, pending = false))
        assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = false, showing = true, pending = true))
        assertTrue(CoastPlaySwap.coastBackAfterReverse(reverse = false, afterReverse = true, parked = false, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastBackAfterReverse(reverse = true, afterReverse = true, parked = false, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastBackAfterReverse(reverse = false, afterReverse = false, parked = false, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastBackAfterReverse(reverse = false, afterReverse = true, parked = true, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastBackAfterReverse(reverse = false, afterReverse = true, parked = false, fiskerChosen = true))
        // straight into Park: no drive window there, CoastPlay opens as an app
        assertTrue(CoastPlaySwap.coastAppAfterReverse(reverse = false, afterReverse = true, parked = true, coastChosen = true, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastAppAfterReverse(reverse = false, afterReverse = true, parked = false, coastChosen = true, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastAppAfterReverse(reverse = true, afterReverse = true, parked = true, coastChosen = true, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastAppAfterReverse(reverse = false, afterReverse = true, parked = true, coastChosen = false, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastAppAfterReverse(reverse = false, afterReverse = true, parked = true, coastChosen = true, fiskerChosen = true))
    }

    @Test fun onlyTheMaintainersCoastPlayCounts() {
        assertTrue(CoastPlaySwap.genuineOf("com.coastplay", maintainer = true, debug = false))
        assertFalse(CoastPlaySwap.genuineOf("com.coastplay", maintainer = false, debug = false))     // another app with its name
        assertFalse(CoastPlaySwap.genuineOf("com.coastplay", maintainer = false, debug = true))
        assertTrue(CoastPlaySwap.genuineOf("com.coastplay.hudtest", maintainer = false, debug = true))
        assertFalse(CoastPlaySwap.genuineOf("com.coastplay.hudtest", maintainer = false, debug = false))
        assertFalse(CoastPlaySwap.genuineOf("com.other", maintainer = true, debug = true))
    }

    @Test fun showWatchdogAsksAgainOnlyWhenTheChainBroke() {
        fun due(chosen: Boolean = true, driving: Boolean = true, reverse: Boolean = false, pending: Boolean = false,
                afterReverse: Boolean = false, showing: Boolean = false, since: Long = 60_000L) =
            CoastPlaySwap.showDue(chosen, driving, reverse, pending, afterReverse, showing, since)
        assertTrue(due())                                          // restarted while driving: no window confirmed yet
        assertTrue(due(since = Long.MAX_VALUE / 2))                // never asked in this service (lastShowAt 0)
        assertFalse(due(since = 2_000L))                           // just asked
        assertFalse(due(chosen = false))
        assertFalse(due(driving = false))                          // Park or an unknown gear: never
        assertFalse(due(reverse = true))                           // the camera shows
        assertFalse(due(pending = true))                           // an answer is awaited
        assertFalse(due(afterReverse = true))                      // the Reverse path brings it back
        // window up: the heartbeat repeats every 3 s from the answer (answer <= 4 s), so only a gap past that counts
        assertFalse(due(showing = true, since = CoastPlaySwap.HEARTBEAT_MS + CoastPlaySwap.SHOW_TIMEOUT_MS))
        assertTrue(due(showing = true, since = 10_000L))           // "no SHOW for 10 s" (15 Dec): asked again
    }

    @Test fun afterARestartHideOnlyOnAParkThatHolds() {
        assertEquals(CoastPlaySwap.Restore.WAIT, CoastPlaySwap.restoreStep(false, false, false, 0))
        assertEquals(CoastPlaySwap.Restore.SHOW, CoastPlaySwap.restoreStep(true, true, false, 0))
        assertEquals(CoastPlaySwap.Restore.WAIT, CoastPlaySwap.restoreStep(true, false, true, 0))          // a P just read: may be stale
        assertEquals(CoastPlaySwap.Restore.HIDE, CoastPlaySwap.restoreStep(true, false, true, CoastPlaySwap.PARK_HOLD_MS))
        assertEquals(CoastPlaySwap.Restore.WAIT, CoastPlaySwap.restoreStep(true, false, false, 0))         // unknown gear, still
    }

    @Test fun aDeclinedDriveWindowIsAskedForAgainForAWhile() {
        // CoastPlay had no phone session yet when chosen while driving: keep the choice and ask again
        assertEquals(CoastPlaySwap.Declined.ASK_AGAIN, CoastPlaySwap.declinedStep(parked = false, reverse = false, declinedForMs = 0))
        assertEquals(CoastPlaySwap.Declined.ASK_AGAIN, CoastPlaySwap.declinedStep(false, false, CoastPlaySwap.DECLINED_RETRY_MS - 1))
        // too long: the choice ends, as before
        assertEquals(CoastPlaySwap.Declined.GIVE_UP, CoastPlaySwap.declinedStep(false, false, CoastPlaySwap.DECLINED_RETRY_MS))
        // Reverse: the camera shows, the choice ends as before; Park: the Park path decides
        assertEquals(CoastPlaySwap.Declined.GIVE_UP, CoastPlaySwap.declinedStep(parked = false, reverse = true, declinedForMs = 0))
        assertEquals(CoastPlaySwap.Declined.PARK, CoastPlaySwap.declinedStep(parked = true, reverse = false, declinedForMs = 0))
        assertEquals(CoastPlaySwap.Declined.PARK, CoastPlaySwap.declinedStep(true, false, CoastPlaySwap.DECLINED_RETRY_MS))
        // asked again at the heartbeat's pace, well within the time kept
        assertTrue(CoastPlaySwap.DECLINED_RETRY_MS / CoastPlaySwap.HEARTBEAT_MS >= 10)
    }

    /** The phone session ends while CoastPlay's window is up: the heartbeat's SHOW is declined, and the retry must start. */
    @Test fun aDeclineWhileTheWindowIsUpStartsTheRetry() {
        val w = CoastPlaySwap.DriveWindow()
        w.answered(ok = true, now = 1_000)
        assertTrue(w.showing); assertFalse(w.declined)
        w.answered(ok = false, now = 4_000)
        assertFalse("not up any more", w.showing)
        assertTrue("the retry is due", w.declined)
        // asked every 3 s, the time counts from the first decline
        w.answered(ok = false, now = 7_000)
        assertEquals(6_000L, w.declinedForMs(10_000))
        w.answered(ok = true, now = 13_000)
        assertTrue(w.showing); assertFalse(w.declined)
        // a later decline has its own time
        w.answered(ok = false, now = 60_000)
        assertEquals(0L, w.declinedForMs(60_000))
        w.settled()
        assertFalse(w.declined)
    }
}

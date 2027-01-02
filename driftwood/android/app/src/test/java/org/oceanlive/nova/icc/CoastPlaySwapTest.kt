package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CoastPlaySwap.Front
import org.oceanlive.nova.icc.CoastPlaySwap.Route
import org.oceanlive.nova.link.Gear

class CoastPlaySwapTest {
    @org.junit.Test fun coveredPlayerIsNotAnAvailableForegroundApp() {
        val player = CoastPlaySwap.PACKAGES.first()
        org.junit.Assert.assertTrue(CoastPlaySwap.openAsApp(player, false))
        org.junit.Assert.assertFalse(CoastPlaySwap.openAsApp(player, false, covered = true))
    }

    /** Out of Reverse into Park CoastPlay flashed up as an app, over its own window in Driftwood's screen. */
    @Test fun aPanelThatStandsKeepsCoastPlay() {
        assertTrue(CoastPlaySwap.panelKeeps(held = true, covered = false, lockUp = false, ownInFront = true))
        assertTrue("covered for a moment: it goes back there", CoastPlaySwap.panelKeeps(held = false, covered = true, lockUp = false, ownInFront = true))
        assertFalse("the car's lock hides it", CoastPlaySwap.panelKeeps(held = true, covered = true, lockUp = true, ownInFront = true))
        assertFalse("another app is in front", CoastPlaySwap.panelKeeps(held = true, covered = false, lockUp = false, ownInFront = false))
        assertFalse(CoastPlaySwap.panelKeeps(held = false, covered = false, lockUp = false, ownInFront = true))
    }

    @Test fun tapGoesToTheOtherApp() {
        assertEquals(Front.COASTPLAY, CoastPlaySwap.target(Front.NOVA))
        assertEquals(Front.COASTPLAY, CoastPlaySwap.target(Front.FISKER))
        assertEquals(Front.NOVA, CoastPlaySwap.target(Front.COASTPLAY))
    }

    @Test fun aCoastPlayInHomesPanelGetsTheWholeScreenEvenWhenTouchedLast() {
        Front.values().forEach { assertEquals(Front.COASTPLAY, CoastPlaySwap.target(it, inPanel = true)) }
    }

    /** The swap button follows the screen, whichever way the app came there. */
    @Test fun theSwapButtonFollowsTheScreen() {
        val nova = "org.oceanlive.nova"; val coast = "com.coastplay"; val now = 100_000L
        fun look(app: String?, window: Boolean = false, whole: Boolean = true, at: Long = now) = CoastPlaySwap.Look(app, window, whole, at)
        fun shown(l: CoastPlaySwap.Look?, chosen: Front, chosenAt: Long = 0L, novaWindow: Boolean = false, coastShowing: Boolean = false) =
            CoastPlaySwap.shown(l, chosen, chosenAt, now, novaWindow, coastShowing, nova)
        // opened some way Driftwood didn't notice
        assertEquals(Front.COASTPLAY, shown(look(coast), Front.NOVA))
        assertEquals(Front.NOVA, shown(look(nova), Front.COASTPLAY))
        assertEquals(Front.FISKER, shown(look("com.spotify.music"), Front.COASTPLAY))
        assertEquals(Front.COASTPLAY, shown(look(nova, window = true), Front.NOVA))
        // the windows for driving, whatever app is under them; CoastPlay still asked for: Driftwood is what shows
        assertEquals(Front.NOVA, shown(look(coast), Front.COASTPLAY, novaWindow = true))
        assertEquals(Front.COASTPLAY, shown(look(nova), Front.NOVA, coastShowing = true))
        // just tapped: the old screen is still there
        assertEquals(Front.COASTPLAY, shown(look(nova), Front.COASTPLAY, chosenAt = now - 1_000))
        assertEquals(Front.NOVA, shown(look(nova), Front.COASTPLAY, chosenAt = now - CoastPlaySwap.CHOICE_HOLDS_MS))
        // Android doesn't say, or not any more
        for (l in listOf(null, look(null), look(nova, at = now - CoastPlaySwap.LOOK_COUNTS_MS - 1))) assertEquals(Front.COASTPLAY, shown(l, Front.COASTPLAY))
        // CoastPlay over the whole height isn't in Home's panel, whatever Home thinks
        assertFalse(CoastPlaySwap.inPanel(look(coast), now, panel = true))
        assertTrue(CoastPlaySwap.inPanel(look(coast, whole = false), now, panel = true))
        assertFalse("its window for driving", CoastPlaySwap.inPanel(look(coast, whole = false), now, panel = true, coastShowing = true))
        assertFalse(CoastPlaySwap.inPanel(look(nova, window = true), now, panel = true))
        assertTrue(CoastPlaySwap.inPanel(null, now, panel = true)); assertFalse(CoastPlaySwap.inPanel(look(coast, whole = false), now, panel = false))
    }

    /** Android tells a second late which screen came up. */
    @Test fun aHomeFromBeforeThePressDoesNotEndCoastPlay() {
        assertFalse(CoastPlaySwap.homeEndsCoast(homeAt = 9_000, pressedAt = 9_800))
        assertTrue(CoastPlaySwap.homeEndsCoast(homeAt = 10_400, pressedAt = 9_800))
        assertTrue("never pressed", CoastPlaySwap.homeEndsCoast(homeAt = 10_400, pressedAt = 0))
    }

    @Test fun homeComesBackUnderACoastPlayLeftAloneInItsWindow() {
        assertTrue(CoastPlaySwap.homeMissing(true, "com.coastplay", 800, 1920))
        assertTrue("Android's default window", CoastPlaySwap.homeMissing(true, "com.coastplay", 902, 1920))
        assertFalse("on the whole screen", CoastPlaySwap.homeMissing(true, "com.coastplay", 1920, 1920))
        assertFalse("not in Park", CoastPlaySwap.homeMissing(false, "com.coastplay", 800, 1920))
        assertFalse("another app", CoastPlaySwap.homeMissing(true, "com.fisker.example", 800, 1920))
        assertFalse("nothing known", CoastPlaySwap.homeMissing(true, "com.coastplay", null, 1920))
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
        for (hidden in listOf(true, false)) {      // (HIDE went already, the heartbeat came first: the window goes all the same)
            assertTrue(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = true, pending = false, hidden = hidden))
            assertTrue(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = false, pending = true, hidden = hidden))
            assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = false, coastChosen = true, showing = true, pending = false, hidden = hidden))
            assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = false, showing = true, pending = true, hidden = hidden))
        }
        // none that Nova knows of (it crashed and came back in Reverse, the old window may be up): once per Reverse
        assertTrue(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = false, pending = false, hidden = false))
        assertFalse(CoastPlaySwap.coastAsideInReverse(reverse = true, coastChosen = true, showing = false, pending = false, hidden = true))
        // that HIDE alone brings CoastPlay back after a crash, but not over another app that is in front
        assertTrue(CoastPlaySwap.coastReturns(wanted = false, otherInFront = false))
        assertFalse(CoastPlaySwap.coastReturns(wanted = false, otherInFront = true))
        for (other in listOf(true, false)) assertTrue(CoastPlaySwap.coastReturns(wanted = true, otherInFront = other))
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
        // Reverse: the camera shows, the choice waits for the end of it, however long it was asked; Park: CoastPlay as an app
        assertEquals(CoastPlaySwap.Declined.AFTER_REVERSE, CoastPlaySwap.declinedStep(parked = false, reverse = true, declinedForMs = 0))
        assertEquals(CoastPlaySwap.Declined.AFTER_REVERSE, CoastPlaySwap.declinedStep(false, true, CoastPlaySwap.DECLINED_RETRY_MS))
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

    @Test fun parkWhileAskingOpensCoastPlayAsAnApp() {
        val w = CoastPlaySwap.DriveWindow()
        assertFalse("an app already, or never asked: nothing to open", w.wanted)
        w.answered(ok = false, now = 0)
        assertTrue(w.wanted)
        assertEquals(CoastPlaySwap.Declined.PARK, CoastPlaySwap.declinedStep(parked = true, reverse = false, declinedForMs = w.declinedForMs(3_000)))
        w.answered(ok = true, now = 3_000)
        assertTrue(w.wanted)
        // opened as an app: nothing left to open, and no retry due that would end the choice under it
        w.showing = false; w.settled()
        assertFalse(w.wanted); assertFalse(w.declined)
    }

    /** In Park with an unread gear CoastPlay's own app is in front: nothing to ask for, and the choice doesn't end under it. */
    @Test fun coastPlaysOwnAppInFrontEndsTheAsking() {
        assertEquals(CoastPlaySwap.Declined.IS_APP, CoastPlaySwap.declinedStep(parked = false, reverse = false, declinedForMs = 0, asApp = true))
        assertEquals(CoastPlaySwap.Declined.IS_APP, CoastPlaySwap.declinedStep(false, false, CoastPlaySwap.DECLINED_RETRY_MS, asApp = true))
        assertEquals("the camera first", CoastPlaySwap.Declined.AFTER_REVERSE, CoastPlaySwap.declinedStep(false, true, 0, asApp = true))
    }

    @Test fun novaCoversTheLockButNotFiskersScreenWhileAsking() {
        fun cover(fromFisker: Boolean, fiskerInFront: Boolean, lockUp: Boolean, windowsOnly: Boolean = true) =
            CoastPlaySwap.coverWhileAsking(windowsOnly, fromFisker, fiskerInFront, lockUp)
        assertTrue(cover(fromFisker = false, fiskerInFront = false, lockUp = true))
        assertTrue(cover(fromFisker = false, fiskerInFront = true, lockUp = false))
        assertFalse("Fisker's screen stays", cover(fromFisker = true, fiskerInFront = true, lockUp = false))
        assertTrue("declined later on, the lock in front", cover(fromFisker = true, fiskerInFront = true, lockUp = true))
        assertTrue("another app came up before the answer", cover(fromFisker = true, fiskerInFront = false, lockUp = false))
        // in Park with an unread gear apps can show: Nova's window would lie over CoastPlay's own app
        assertFalse(CoastPlaySwap.onlyWindowsShow(Gear.UNKNOWN, 0, lockUp = false))
        for (a in listOf(true, false)) for (b in listOf(true, false)) for (c in listOf(true, false)) assertFalse(cover(a, b, c, windowsOnly = false))
    }

    /** CoastPlay's app in front with the lock gone is on screen, whatever the gear reads (P comes late): no window of Nova's over it. */
    @Test fun nothingCoversCoastPlaysOwnApp() {
        for (c in CoastPlaySwap.PACKAGES) { assertTrue(CoastPlaySwap.openAsApp(c, lockUp = false)); assertFalse("the lock is over it", CoastPlaySwap.openAsApp(c, lockUp = true)) }
        for (o in listOf(null, NOVA, FISKER, "org.videolan.vlc")) assertFalse(CoastPlaySwap.openAsApp(o, lockUp = false))
        for (a in listOf(true, false)) for (b in listOf(true, false))
            assertFalse(CoastPlaySwap.coverWhileAsking(windowsOnly = true, fromFisker = a, fiskerInFront = b, lockUp = false, asApp = true))
        // the service: the decline, the cover and a CoastPlay that doesn't answer all ask that, and none of them the gear
        assertTrue("CoastPlaySwap.openAsApp(lastPkg, lockUp, DriveOverlay.showing)" in service.substringAfter("private fun coastIsApp()").substringBefore("\n"))
        assertTrue("asApp = coastIsApp())" in body("private fun declinedNext("))
        assertTrue("lockUp, coastIsApp())) showOverlay()" in body("private fun coverAsking("))
        assertTrue("onlyWindowsShow() && !coastIsApp()" in body("private fun coastFailed("))
        // a CoastPlay already in front changes no window: the service takes Nova's away itself once CoastPlay is started
        assertTrue("runCatching { startMain(it) }.onSuccess { DriveOverlay.hide(this) }" in body("private fun coastAsApp("))
    }

    /** Android's Settings, allowed while driving, has screens not named "...Activity"; its pairing question is no screen. */
    @Test fun settingsIsAnotherAppButItsQuestionsArent() {
        val s = "com.android.settings"
        for (c in listOf("$s.Settings", "$s.SubSettings", "$s.Settings\$BluetoothSettingsActivity")) {
            assertTrue(c, CoastPlaySwap.settingsScreen(s, c)); assertFalse(c, CoastPlaySwap.settingsDialog(s, c))
        }
        for (c in listOf("$s.bluetooth.BluetoothPairingDialog", "android.app.Dialog", "android.app.AlertDialog")) {
            assertFalse(c, CoastPlaySwap.settingsScreen(s, c)); assertTrue(c, CoastPlaySwap.settingsDialog(s, c))
        }
        for (c in listOf(null, "android.widget.Toast\$TN", "android.widget.FrameLayout")) {
            assertFalse(CoastPlaySwap.settingsScreen(s, c)); assertFalse(CoastPlaySwap.settingsDialog(s, c))
        }
        assertFalse(CoastPlaySwap.settingsScreen("com.other", "$s.Settings")); assertFalse(CoastPlaySwap.settingsDialog("com.other", "android.app.Dialog"))
        val event = body("override fun onAccessibilityEvent(")
        assertTrue("Nova's window goes for both", "coastAsked() && (settings || settingsAsks)" in event)
        assertTrue("if (floating()) alwaysFront == false else askedUnderSettings || DriveOverlay.endsOverlay(" in event)
        assertTrue("only a screen ends the choice", "if (askedUnderSettings && settings) leaveCoastPlay()" in event)
        assertTrue("CoastPlay's own window stays over it", "coastChosen && !coastShowing && " in service.substringAfter("private fun coastAsked()").substringBefore("\n"))
    }

    /** The Settings page the notice names has that button (an old CoastPlay may have none of its own). */
    @Test fun theUpdateNoticeNamesAButtonThatIsThere() {
        assertTrue("(Settings, Update CoastPlay now)" in CoastPlaySwap.UPDATE_NOTICE)
        assertTrue("\"Update CoastPlay now\"" in java.io.File("src/main/java/org/oceanlive/nova/ui/SettingsScreen.kt").readText())
    }

    @Test fun aGearStillReadingParkJustAfterTheLockIsNotPark() {
        val settle = CoastPlaySwap.LOCK_SETTLE_MS
        // the car leaves Park: the lock is up, the gear still reads P, CoastPlay has no phone session yet and declines
        fun step(gearP: Boolean, lockUp: Boolean, now: Long) =
            CoastPlaySwap.declinedStep(CoastPlaySwap.parkHeld(gearP, showing = false, lockUp = lockUp, sinceLockMs = now), reverse = false, declinedForMs = now)
        assertEquals("the choice is kept", CoastPlaySwap.Declined.ASK_AGAIN, step(true, true, 0))
        assertEquals(CoastPlaySwap.Declined.ASK_AGAIN, step(true, true, settle - 1))
        assertEquals("D by the next SHOW", CoastPlaySwap.Declined.ASK_AGAIN, step(false, true, CoastPlaySwap.HEARTBEAT_MS))
        // P that holds, a lock from earlier in the drive, or no lock at all: Park
        assertEquals(CoastPlaySwap.Declined.PARK, step(true, true, settle))
        assertEquals(CoastPlaySwap.Declined.PARK, step(true, true, 100_000))
        assertEquals(CoastPlaySwap.Declined.PARK, step(true, false, 0))
        assertTrue("settled before the next SHOW goes", settle < CoastPlaySwap.HEARTBEAT_MS)
        // CoastPlay's window is up: gone at once on any P, as before (backing out must never leave it over the camera)
        assertTrue(CoastPlaySwap.parkHeld(parked = true, showing = true, lockUp = true, sinceLockMs = 0))
        assertFalse(CoastPlaySwap.parkHeld(parked = false, showing = true, lockUp = true, sinceLockMs = 0))
    }

    @Test fun anotherAppEndsTheChoiceInParkOrWhileOnlyAskedFor() {
        val nova = "org.oceanlive.nova"; val fisker = "com.tomtom.ivi.fisker.product.fiskerapp"
        fun ends(pkg: String?, parked: Boolean, asking: Boolean) = CoastPlaySwap.otherAppEnds(pkg, nova, fisker, parked, asking)
        for (app in listOf("cn.manstep.phonemirrorBox", "org.videolan.vlc")) {
            assertTrue(ends(app, parked = true, asking = false))
            assertTrue(ends(app, parked = false, asking = true))
            assertFalse("CoastPlay's window is up over it", ends(app, parked = false, asking = false))
        }
        for (own in listOf(nova, fisker, "com.coastplay", "com.coastplay.hudtest", null)) for (p in listOf(true, false))
            assertFalse(ends(own, p, asking = true))
    }

    /** Nova's screen coming up by itself as the car's lock goes doesn't end a choice still asked for, or waiting out Reverse. */
    @Test fun novaComingUpByItselfKeepsTheChoice() {
        assertTrue(CoastPlaySwap.choiceStays(wanted = true, pending = false, afterReverse = false, parked = true))
        assertTrue(CoastPlaySwap.choiceStays(wanted = false, pending = true, afterReverse = false, parked = true))
        assertTrue(CoastPlaySwap.choiceStays(wanted = false, pending = false, afterReverse = true, parked = true))
        assertTrue(CoastPlaySwap.choiceStays(wanted = false, pending = false, afterReverse = false, parked = false))
        assertFalse("CoastPlay closed in Park: the owner is on Nova now",
            CoastPlaySwap.choiceStays(wanted = false, pending = false, afterReverse = false, parked = true))
    }

    private val service = java.io.File("src/main/java/org/oceanlive/nova/icc/BackButtonService.kt").readText()
    private fun body(start: String) = service.substringAfter(start, "").substringBefore("\n    }\n").also { assertTrue(start, it.isNotEmpty()) }

    /** The service side: every way it sees Park while asking opens CoastPlay, once, and never on a P the lock came up with. */
    @Test fun theServiceOpensCoastPlayInParkWhateverItCameFrom() {
        val next = body("private fun declinedNext(")
        assertTrue("CoastPlaySwap.declinedStep(coastParked(), reversing()," in next)
        assertTrue("Declined.PARK -> coastAsApp()" in next)
        for (f in listOf("private fun coastDeclined(", "private val askAgain: Runnable")) assertTrue(f, "declinedNext()" in body(f))
        for (f in listOf("private val watchParkCoast: Runnable", "private val watchPark: Runnable")) {
            assertTrue(f, "if (!coastParked())" in body(f))
            assertTrue(f, "coastAsApp()" in body(f))
        }
        assertTrue("parked out of Reverse", "coastAsApp()" in
            body("private val alwaysWatch: Runnable").substringAfter("CoastPlaySwap.coastAppAfterReverse(").substringBefore("}"))
        val app = body("private fun coastAsApp(")
        assertTrue("startMain(it)" in app)
        assertTrue("driveWindow.settled()" in app)
        assertTrue("the watch after Reverse doesn't open it a second time", "coastAfterReverse = false" in app)
        for (r in listOf("watchPark", "watchParkCoast", "askAgain", "heartbeat")) assertTrue(r, "main.removeCallbacks($r)" in app)
        assertTrue("Fisker's screen is not what is under the lock on the next drive", "coastFromFisker = false" in app)
    }

    /** The service side of Reverse: HIDE whoever finds out first, and no app opened. */
    @Test fun theServiceKeepsTheCameraFree() {
        val aside = body("private fun coastAside("); val watch = body("private val alwaysWatch: Runnable")
        for (x in listOf("sendHide()", "coastShowing = false", "showPending = 0", "coastAfterReverse = true")) assertTrue(x, x in aside)
        val ask = body("private fun coastWindow(")
        assertTrue("coastAside()" in ask.substringAfter("if (reversing()) {").substringBefore("return"))
        assertTrue("an answer that comes in Reverse", "if (reversing()) { coastAside(); return }" in ask.substringAfter("driveWindow.answered("))
        assertTrue("Declined.AFTER_REVERSE -> coastAside()" in body("private fun declinedNext("))
        assertTrue("coastAside()" in watch.substringAfter("CoastPlaySwap.coastAsideInReverse(").substringBefore("if (reverse && DriveOverlay.showing"))
        val failed = body("private fun coastFailed(")
        assertTrue(failed.indexOf("!reversing()") in 0 until failed.indexOf("openFisker()"))
        // with Demo on the gear is the sample car's P: Reverse is asked as well, so no app opens over the camera
        assertTrue("return reversing() || CoastPlaySwap.onlyWindowsShow(" in body("private fun onlyWindowsShow("))
    }

    /**
     * In Reverse CoastPlay's window steps aside and comes back after it, but not once the driver went back to Nova meanwhile
     * (the swap button, CoastPlay's "back to Nova", a destination CoastPlay handed over): Nova comes up after Reverse then.
     */
    @Test fun coastPlayLeftInReverseStaysAway() {
        assertTrue(CoastPlaySwap.coastBackAfterReverse(false, afterReverse = true, parked = false, fiskerChosen = false))
        assertFalse(CoastPlaySwap.coastBackAfterReverse(false, afterReverse = false, parked = false, fiskerChosen = false))
        val leave = body("private fun leaveCoastPlay(")
        assertTrue("also with CoastPlay not chosen yet (the lock came up over it in Reverse)",
            leave.indexOf("coastAfterReverse = false") in 0 until leave.indexOf("return"))
        assertTrue(body("private fun novaFromCoast(").let { it.indexOf("leaveCoastPlay()") in 0 until it.indexOf("showOverlay()") })
    }

    /**
     * What is asked for in Reverse waits for its end, in any gear: Nova (the swap button, "back to Nova", a destination) and
     * Fisker's screen. The last wish counts, and so does an app the owner opens meanwhile.
     */
    @Test fun whatIsAskedForInReverseIsDoneAfterIt() {
        assertTrue("askedInReverse = if (reversing()) CoastPlaySwap.Front.NOVA else null" in body("private fun novaFromCoast("))
        assertTrue("if (s.reversing()) s.askedInReverse = CoastPlaySwap.Front.NOVA" in service.substringAfter("fun backToNova()").substringBefore("/**"))
        val fisker = body("private fun openFisker(askedBy: String? = null) {")
        val wait = fisker.indexOf("if (reversing() && (askedBy != null || coastPackage() != null)) {")
        assertTrue("HIDE goes at once", fisker.indexOf("sendHide(askedBy)") in 0 until wait)
        assertTrue("the start waits", wait < fisker.indexOf("startMain(i)") && "return" in fisker.substring(wait, fisker.indexOf("startMain(i)")))
        assertTrue("askedInReverse = CoastPlaySwap.Front.FISKER; askedInReverseBy = askedBy" in fisker)
        val done = body("private fun doneAfterReverse(")
        assertTrue("once", done.indexOf("askedInReverse = null") in 0 until done.indexOf("openFisker(by)"))
        assertTrue("DriveOverlay.enabled(this), org.oceanlive.nova.SafeStart.paused)) novaFromCoast()" in done)
        val watch = body("private val alwaysWatch: Runnable")
        assertTrue("before CoastPlay would come back", watch.indexOf("if (!reverse && !ClimateAutoOnStart.busy()) doneAfterReverse()") in
            0 until watch.indexOf("CoastPlaySwap.coastBackAfterReverse("))
        for (f in listOf("private fun prepareNova(", "private fun openCoastPlay(")) assertTrue(f, "askedInReverse = null" in body(f))
        val event = body("override fun onAccessibilityEvent(")
        assertTrue("CoastPlay's app comes up by itself as the lock goes: that ends nothing",
            "if (CoastPlaySwap.otherApp(pkg, packageName, FISKER) || (pkg == packageName && askedInReverse == CoastPlaySwap.Front.NOVA)) askedInReverse = null" in event)
        assertTrue("if (settings) askedInReverse = null" in event)
        // one HIDE per Reverse is counted apart from "CoastPlay comes back", which an opened app ends
        assertTrue("showPending != 0, hiddenThisReverse)" in watch)
        assertTrue("if (!reverse) { reversedAway = false; coastAfterReverse = false; hiddenThisReverse = false }" in watch)
        assertTrue("hiddenThisReverse = true" in body("private fun coastAside("))
        assertFalse("never by a window", "hiddenThisReverse" in event)
    }

    /**
     * Driftwood coming up by itself (a Home rotation waited for, a phone paired) waits for the end of Reverse too, and stays an
     * automatic raise then: past its one gate it would fight a home screen that isn't Driftwood.
     */
    @Test fun anAutomaticRaiseWaitsForTheEndOfReverse() {
        val open = body("private fun openNova(")
        val check = open.indexOf("if (auto && reversing()) {")
        assertTrue("before anything changes", check in 0 until minOf(open.indexOf("ownerTapped("), open.indexOf("prepareNova("), open.indexOf("NovaLaunch.auto(")))
        assertTrue("what the owner asked for comes first",
            "if (askedInReverse == null) {" in open && "askedInReverse = CoastPlaySwap.Front.NOVA; raisedInReverse = reason" in open)
        assertTrue("return true" in open.substring(check, open.indexOf("ownerTapped(")))
        assertTrue("a later wish is the owner's", service.substringAfter("private var askedInReverse: CoastPlaySwap.Front? = null")
            .trimStart().startsWith("set(v) { field = v; raisedInReverse = null }"))
        val done = body("private fun doneAfterReverse(")
        assertTrue("read before it is cleared", done.indexOf("val byItself = raisedInReverse") in 0 until done.indexOf("askedInReverse = null"))
        val auto = done.substringAfter("else if (byItself != null) {").substringBefore("} else if")
        assertTrue(auto.indexOf("if (coastChosen) return") in 0 until auto.indexOf("NovaLaunch.auto("))
        assertTrue("if (onlyWindowsShow()) NovaLaunch.auto(this, byItself) { prepareNova(byItself); showOverlay() }" in auto)
        assertTrue("else openNova(byItself, auto = true)" in auto)
        // everything that comes up by itself goes this way
        for (f in listOf("private fun waitForRotation(", "fun showNova(reason: String)")) assertTrue(f, "auto = true)" in service.substringAfter(f).substringBefore("\n    }\n"))
    }

    // ---- P-D-R-D-P: BackButtonService's CoastPlay part, played with the same pure functions ----

    /**
     * One car. [coast] and [nova]: whose window is really on screen; [front]: the last app in front; [opened]: the apps
     * started, by the gear they were started in. CoastPlay answers at once: OK with a [phone], else it declines.
     */
    private class Car(var phone: Boolean, val overlayOn: Boolean = true, val safeStart: Boolean = false,
                      var fromFisker: Boolean = false, var front: String = COAST) {
        var chosen = true; var coast = false; var nova = false
        val opened = mutableListOf<Pair<String, Gear>>()
        val window = CoastPlaySwap.DriveWindow()
        var gear = Gear.P; var lockUp = false; var afterReverse = false
        private var hidden = false; private var byItself = false
        private var asked: Front? = null
            set(v) { field = v; byItself = false }
        private var fisker = false; private var dialogAt: Long? = null
        private var t = 1_000_000L; private var lockAt = 0L; private var novaWaits = false
        private var askAt: Long? = null; private var beatAt: Long? = null; private var lastShow = 0L
        private var confirm = org.oceanlive.nova.car.DriveConfirm.State()
        private val reverse get() = gear == Gear.R
        private val parked get() = gear == Gear.P
        private val coastParked get() = CoastPlaySwap.parkHeld(parked, window.showing, lockUp, t - lockAt)
        private val windowsOnly get() = reverse || CoastPlaySwap.onlyWindowsShow(gear, 0, lockUp)

        fun show() {
            if (reverse) { aside(); return }
            lastShow = t; window.answered(phone, t)
            if (!phone) { beatAt = null; coast = false; if (next() == CoastPlaySwap.Declined.ASK_AGAIN) { cover(); askAt = t + CoastPlaySwap.HEARTBEAT_MS }; return }
            coast = true; askAt = null
            if (parked) asApp() else { nova = false; beatAt = t + CoastPlaySwap.HEARTBEAT_MS }
        }
        private fun next(): CoastPlaySwap.Declined {
            val step = CoastPlaySwap.declinedStep(coastParked, reverse, window.declinedForMs(t), asApp = CoastPlaySwap.openAsApp(front, lockUp))
            when (step) {
                CoastPlaySwap.Declined.ASK_AGAIN -> {}
                CoastPlaySwap.Declined.PARK -> asApp()
                CoastPlaySwap.Declined.AFTER_REVERSE -> aside()
                CoastPlaySwap.Declined.IS_APP -> { window.settled(); fromFisker = false; askAt = null }
                CoastPlaySwap.Declined.GIVE_UP -> {
                    leave(keepFisker = true)
                    if (fromFisker && !parked && !reverse) open(FISKER) else if (windowsOnly && !CoastPlaySwap.openAsApp(front, lockUp)) overlay()
                    fromFisker = false
                }
            }
            return step
        }
        private fun cover() {
            if (dialogAt?.let { t - it < 30_000 } == true) return
            if (CoastPlaySwap.coverWhileAsking(lockUp || windowsOnly, fromFisker, front == FISKER, lockUp, CoastPlaySwap.openAsApp(front, lockUp))) overlay()
        }
        private fun overlay() { if (reverse) novaWaits = true else if (overlayOn && !safeStart) nova = true }
        private fun aside() { coast = false; window.showing = false; askAt = null; beatAt = null; hidden = true; afterReverse = true }
        /** An app started. Its window takes Driftwood's away, but one already in front (no lock over it) changes no window. */
        private fun open(app: String) {
            opened += app to gear
            if (app == front && !lockUp) return
            front = app; nova = false; lockUp = false
        }
        private fun asApp() {
            open(COAST); nova = false; coast = false; window.showing = false; window.settled()
            afterReverse = false; fromFisker = false; askAt = null; beatAt = null
        }
        private fun leave(keepFisker: Boolean = false) {
            afterReverse = false
            if (!chosen) return
            chosen = false; coast = false; window.showing = false; window.settled(); askAt = null; beatAt = null
            if (!keepFisker) fromFisker = false
        }

        /** The car's driving lock comes up. */
        fun lock() {
            dialogAt = null
            if (!lockUp) { lockUp = true; lockAt = t }
            if (CoastPlaySwap.novaOverlayOnLock(if (chosen) Front.COASTPLAY else Front.NOVA, true)) overlay()
            else if (!window.showing) show()
        }
        /** [app]'s screen comes to the front, the lock gone. */
        fun inFront(app: String) {
            if (app == COAST && !chosen) { chosen = true; fisker = false; window.settled(); askAt = null }   // opened as an app: the choice
            nova = false; lockUp = false; afterReverse = false; dialogAt = null; front = app
            if (CoastPlaySwap.otherApp(app, NOVA, FISKER) || (app == NOVA && asked == Front.NOVA)) asked = null
            if (chosen && CoastPlaySwap.otherAppEnds(app, NOVA, FISKER, parked, window.declined)) leave()
        }
        /** A window of Android's Settings, [cls], comes up (its screens aren't named "...Activity": the last app in front stays what it was). */
        fun settings(cls: String) {
            val asking = chosen && !window.showing && window.declined
            val screen = CoastPlaySwap.settingsScreen("com.android.settings", cls); val question = CoastPlaySwap.settingsDialog("com.android.settings", cls)
            if (question) dialogAt = t else if (screen) dialogAt = null
            if (asking && (screen || question)) nova = false
            if (screen) asked = null
            if (asking && screen) leave()
        }
        /** CoastPlay hands over a destination: Driftwood asked to the front (backToNova). */
        fun destination() {
            if (reverse) asked = Front.NOVA
            if (CoastPlaySwap.novaCanShow(windowsOnly, overlayOn, safeStart)) novaFromCoast()
        }
        private fun novaFromCoast() {
            val asApp = !windowsOnly
            leave(); fisker = false
            asked = if (reverse) Front.NOVA else null
            if (asApp) open(NOVA) else overlay()
        }
        /** Driftwood comes up by itself (a Home rotation waited for): openNova(auto), the default home being Driftwood. */
        fun raisedByItself() {
            if (reverse) { if (asked == null) { asked = Front.NOVA; byItself = true } } else { leave(); fisker = false; open(NOVA) }
        }
        /** CoastPlay asks for Fisker's screen (show_fisker). */
        fun fiskersScreen() {
            leave(); fisker = true; nova = false
            asked = if (reverse) Front.FISKER else null
            if (!reverse) open(FISKER)
        }
        /** The car reads [to] now; what follows in the next [forMs]. */
        fun shift(to: Gear, forMs: Long = 2_000) { gear = to; run(forMs) }
        fun run(ms: Long) { val end = t + ms; while (t < end) tick() }

        private fun tick() {
            t += 500
            val startedBefore = opened.size
            confirm = org.oceanlive.nova.car.DriveConfirm.step(confirm, gear, 0, t)
            val auto = byItself
            if (!reverse) when (asked.also { asked = null }) {
                Front.FISKER -> fiskersScreen()
                Front.NOVA -> if (auto) { if (!chosen) { if (windowsOnly) overlay() else raisedByItself() } } else if (CoastPlaySwap.novaCanShow(windowsOnly, overlayOn, safeStart)) novaFromCoast()
                else -> {}
            }
            if (CoastPlaySwap.coastAsideInReverse(reverse, chosen, window.showing, false, hidden)) {
                val wanted = window.wanted || afterReverse
                aside()
                if (!CoastPlaySwap.coastReturns(wanted, otherInFront = !lockUp && CoastPlaySwap.otherApp(front, NOVA, FISKER))) afterReverse = false
            }
            if (reverse && nova) { nova = false; novaWaits = true }
            else if (CoastPlaySwap.coastBackAfterReverse(reverse, afterReverse, parked, fisker)) { afterReverse = false; chosen = true; show() }
            else if (novaWaits && !reverse && !nova && !parked && !chosen && !fisker) overlay()
            if (CoastPlaySwap.showDue(chosen, confirm.driving, reverse, false, afterReverse, window.showing, t - lastShow)) show()
            if (CoastPlaySwap.coastAppAfterReverse(reverse, afterReverse, parked, chosen, fisker)) asApp()
            if (!reverse) { novaWaits = false; afterReverse = false; hidden = false }
            if (askAt?.let { t >= it } == true) { askAt = null; if (chosen && window.declined && !afterReverse && next() == CoastPlaySwap.Declined.ASK_AGAIN) show() }
            if (beatAt?.let { t >= it } == true && window.showing && !parked) show()
            if (chosen && coastParked && window.wanted) asApp()                  // the Park watches
            if (reverse) {
                assertFalse("CoastPlay over the camera", coast); assertFalse("Driftwood over the camera", nova)
                assertEquals("nothing opens in Reverse", startedBefore, opened.size)
            }
        }
    }

    private fun Car.leavePark(to: Gear = Gear.D, gearLagsMs: Long = 0) { if (gearLagsMs == 0L) gear = to; lock(); run(gearLagsMs); shift(to) }

    @Test fun walkWithCoastPlayUp() {
        val c = Car(phone = true)
        c.leavePark(); assertTrue(c.coast); assertFalse(c.nova)
        c.shift(Gear.R, 30_000); assertTrue(c.chosen)
        c.shift(Gear.D, 500); assertTrue("back after Reverse", c.coast)
        c.run(60_000); assertTrue(c.coast)
        c.shift(Gear.P); assertFalse(c.coast); assertTrue("still the choice", c.chosen)
        assertEquals("as an app, once", listOf(COAST to Gear.P), c.opened)
        // backing into the parking spot: out of Reverse straight into Park
        c.leavePark(); assertTrue(c.coast)
        c.shift(Gear.R, 10_000); c.shift(Gear.P, 10_000)
        assertFalse(c.coast); assertTrue(c.chosen); assertEquals(2, c.opened.size)
        // the gear lags the lock: a window that comes up on a P goes at once (the car may be backing out), and again in D
        val l = Car(phone = true); l.leavePark(gearLagsMs = 1_000); assertFalse(l.coast)
        l.run(6_000); assertTrue(l.coast); assertTrue(l.chosen)
    }

    @Test fun walkWithThePhoneStillConnecting() {
        val c = Car(phone = false)
        c.leavePark(gearLagsMs = 1_000)                     // the lock is up before the gear changes: P isn't Park
        assertTrue(c.chosen); assertTrue("Driftwood covers the lock", c.nova); assertEquals(emptyList<Any>(), c.opened)
        c.shift(Gear.R, 15_000); assertTrue("Reverse doesn't end the choice", c.chosen)
        c.shift(Gear.D, 1_000); assertTrue(c.nova)
        c.phone = true; c.run(3_500); assertTrue("asked again", c.coast); assertFalse(c.nova)
        c.shift(Gear.P); assertTrue(c.chosen); assertEquals(listOf(COAST to Gear.P), c.opened)
        // backing out of the parking spot while it connects: P, R, D
        c.phone = false; c.opened.clear()
        c.leavePark(Gear.R, gearLagsMs = 1_000); c.shift(Gear.D); assertTrue(c.chosen); assertTrue(c.nova)
        // parked again without the phone: CoastPlay's app, and no retry left that ends the choice under it
        c.shift(Gear.P, 200_000); assertTrue(c.chosen); assertFalse(c.nova); assertEquals(listOf(COAST to Gear.P), c.opened)
        // the next drive has its own time to wait, and a phone that never comes ends the choice
        c.leavePark(); c.run(100_000); assertTrue(c.chosen)
        c.run(60_000); assertFalse(c.chosen); assertTrue(c.nova)
    }

    @Test fun walkWithCoastPlayChosenFromFiskersScreen() {
        val c = Car(phone = false, fromFisker = true, front = FISKER)
        c.gear = Gear.D; c.show(); c.run(10_000)
        assertFalse("Fisker's screen, allowed while driving, stays", c.nova)
        c.shift(Gear.R, 150_000)                            // longer than the choice is kept: nothing opens there
        c.shift(Gear.D); assertFalse(c.chosen); assertEquals("back to Fisker's screen after it", listOf(FISKER to Gear.D), c.opened)
        // and the next drive starts from CoastPlay's app, not from Fisker's screen: the lock is covered
        val d = Car(phone = false, fromFisker = true, front = FISKER)
        d.gear = Gear.D; d.show(); d.shift(Gear.P); assertEquals(listOf(COAST to Gear.P), d.opened)
        d.leavePark(); assertTrue(d.nova)
    }

    @Test fun walkWithDriftwoodPicked() {
        val c = Car(phone = true, front = NOVA); c.chosen = false
        c.leavePark(); assertTrue(c.nova)
        c.shift(Gear.R, 30_000); c.shift(Gear.D, 500); assertTrue(c.nova)
        c.shift(Gear.P, 10_000)
        assertFalse(c.coast); assertFalse(c.chosen); assertEquals(emptyList<Any>(), c.opened)
    }

    @Test fun walkWithAnotherAppInFront() {
        val c = Car(phone = false)
        c.leavePark(); assertTrue(c.nova)
        c.inFront("cn.manstep.phonemirrorBox")              // AutoKit, allowed while driving
        assertFalse(c.chosen); c.run(200_000); assertFalse("Driftwood doesn't come back over it", c.nova)
        c.phone = true; c.shift(Gear.R); c.shift(Gear.D); c.shift(Gear.P)
        assertFalse(c.coast); assertFalse(c.nova); assertEquals(emptyList<Any>(), c.opened)
    }

    @Test fun walkWithAnUnreadGear() {
        // parked, the gear unread, no phone: the swap button, then CoastPlay's own app to connect one
        val c = Car(phone = false, fromFisker = true, front = FISKER); c.gear = Gear.UNKNOWN
        c.show(); c.run(6_000); assertFalse("nothing covers a parked screen", c.nova)
        c.inFront(COAST); c.run(200_000)
        assertFalse(c.nova); assertTrue("the choice doesn't end under the open app", c.chosen)
        assertEquals("nor does Fisker's screen come up", emptyList<Any>(), c.opened)
        c.leavePark(); assertTrue(c.nova)
        c.phone = true; c.run(3_500); assertTrue(c.coast)
        c.shift(Gear.R, 10_000); c.shift(Gear.D, 500); assertTrue(c.coast)
        // the gear stays unread the whole way, only the lock tells
        val u = Car(phone = false); u.gear = Gear.UNKNOWN
        u.lock(); u.run(2_000); assertTrue(u.nova)
        u.phone = true; u.run(3_500); assertTrue(u.coast)
    }

    @Test fun walkInASafeStart() {
        val c = Car(phone = false, safeStart = true)
        c.leavePark(gearLagsMs = 1_000); assertTrue(c.chosen); assertFalse("Driftwood's own window stays away", c.nova)
        c.phone = true; c.run(3_500); assertTrue(c.coast)
        c.destination(); c.run(2_000); assertTrue("taken away it would leave just the lock", c.coast)
        c.shift(Gear.R); c.destination(); c.shift(Gear.D, 500); assertTrue(c.coast)
        c.phone = false; c.run(4_000); assertTrue(c.chosen)
        c.shift(Gear.P); assertEquals("no Driftwood window whose watch opens it", listOf(COAST to Gear.P), c.opened)
    }

    /** Driftwood crashed with CoastPlay's window up and comes back in Reverse: it knows of no window, and HIDE goes all the same. */
    @Test fun walkAfterACrash() {
        val c = Car(phone = true); c.gear = Gear.R; c.lockUp = true; c.coast = true
        c.run(500); assertFalse(c.coast)
        c.shift(Gear.D, 500); assertTrue(c.coast)
    }

    /** Backed into a spot, P read late (the car's log, every 10 s): an app opened before that isn't covered by CoastPlay's. */
    @Test fun walkWithAnAppOpenedWhileReverseIsStillRead() {
        for (phone in listOf(true, false)) {
            val c = Car(phone); c.leavePark()
            c.shift(Gear.R, 5_000); c.inFront("com.spotify.music"); c.run(8_000)
            c.shift(Gear.P, 10_000); assertEquals("nothing opens over it", emptyList<Any>(), c.opened); assertEquals("com.spotify.music", c.front)
            // and a reading that flickers is no second Reverse that brings it up
            val f = Car(phone); f.leavePark(); f.shift(Gear.R, 5_000); f.inFront("com.spotify.music")
            f.shift(Gear.UNKNOWN, 500); f.shift(Gear.R, 5_000); f.shift(Gear.P, 10_000); assertEquals(emptyList<Any>(), f.opened)
        }
    }

    /** Parked while the phone connects, P read late: CoastPlay's app comes up as the lock goes, and Driftwood's window stays off it. */
    @Test fun walkWithParkReadLate() {
        val c = Car(phone = false); c.leavePark(); assertTrue(c.nova)
        c.inFront(COAST); assertFalse(c.nova)
        repeat(20) { c.run(500); assertFalse("over CoastPlay's app", c.nova) }
        c.shift(Gear.P, 10_000); assertFalse(c.nova); assertTrue(c.chosen); assertEquals("open already", emptyList<Any>(), c.opened)
        c.leavePark(); assertTrue("the next drive asks again", c.nova); c.phone = true; c.run(3_500); assertTrue(c.coast)
        // out of Reverse the same way
        val r = Car(phone = false); r.leavePark(); r.shift(Gear.R, 5_000); r.inFront(COAST); r.run(8_000); r.shift(Gear.P, 5_000)
        assertFalse(r.nova); assertTrue(r.chosen)
    }

    @Test fun walkIntoAndroidsSettings() {
        val c = Car(phone = false); c.leavePark(); assertTrue(c.nova)
        c.settings("com.android.settings.SubSettings"); assertFalse("not behind Driftwood's window", c.nova); assertFalse("the owner is there now", c.chosen)
        c.run(200_000); assertFalse(c.nova); assertFalse(c.coast)
        // the pairing question shows too, but the choice waits for the phone
        val q = Car(phone = false); q.leavePark()
        q.settings("com.android.settings.bluetooth.BluetoothPairingDialog"); q.run(20_000); assertFalse(q.nova); assertTrue(q.chosen)
        q.lock(); q.run(500); assertTrue("answered: the lock is covered again", q.nova)
        q.settings("android.app.Dialog"); q.run(40_000); assertTrue("or its end was missed", q.nova)
        q.phone = true; q.run(3_500); assertTrue(q.coast)
        // CoastPlay's own window stays over Settings, as over any app
        val w = Car(phone = true); w.leavePark(); w.settings("com.android.settings.Settings"); w.run(10_000); assertTrue(w.coast); assertTrue(w.chosen)
    }

    @Test fun walkWithADestinationInReverse() {
        for (phone in listOf(true, false)) for (lockGoesFirst in listOf(true, false)) {
            val c = Car(phone); c.leavePark(); c.shift(Gear.R, 5_000); c.destination(); c.run(10_000)
            if (lockGoesFirst) { c.inFront(COAST); c.run(5_000) }         // CoastPlay's app was under the lock
            assertEquals(emptyList<Any>(), c.opened)
            c.shift(Gear.P, 10_000); assertEquals("in Park, once", listOf(NOVA to Gear.P), c.opened); assertFalse(c.chosen); assertFalse(c.coast)
        }
        // another app opened meanwhile stays, and so does a CoastPlay chosen again
        val o = Car(phone = true); o.leavePark(); o.shift(Gear.R); o.destination(); o.inFront("com.spotify.music"); o.shift(Gear.P, 10_000)
        assertEquals(emptyList<Any>(), o.opened)
        // "Use Driftwood while driving" off, a safe start: CoastPlay's window comes back while driving, in Park Driftwood opens
        for (off in listOf(true, false)) {
            fun car() = Car(phone = true, overlayOn = !off, safeStart = off).also { it.leavePark(); it.shift(Gear.R) }
            if (off) { val d = car(); d.destination(); d.shift(Gear.D, 5_000); assertTrue(d.coast); d.shift(Gear.P); assertEquals(listOf(COAST to Gear.P), d.opened) }
            val p = car(); p.destination(); p.shift(Gear.P, 5_000); assertEquals(listOf(NOVA to Gear.P), p.opened)
        }
    }

    /** Fisker's home came up as the car left Park, and the wait for a Home rotation ends in Reverse. */
    @Test fun walkWithAnAutomaticRaiseInReverse() {
        fun car() = Car(phone = true, front = FISKER).also { it.chosen = false; it.gear = Gear.R; it.run(5_000); it.raisedByItself(); it.run(30_000) }
        val p = car(); assertEquals("nothing over the camera", emptyList<Any>(), p.opened)
        p.shift(Gear.P, 10_000); assertEquals("in Park, once", listOf(NOVA to Gear.P), p.opened)
        val d = car(); d.shift(Gear.D, 10_000); assertTrue("driving: its window", d.nova); assertEquals(emptyList<Any>(), d.opened)
        // what the owner did meanwhile stays: an app, CoastPlay, Fisker's screen (asked for before or after)
        val o = car(); o.inFront("com.spotify.music"); o.shift(Gear.P, 10_000); assertEquals(emptyList<Any>(), o.opened)
        val c = car(); c.inFront(COAST); c.shift(Gear.P, 10_000); assertEquals(emptyList<Any>(), c.opened); assertTrue(c.chosen)
        val f = car(); f.fiskersScreen(); f.shift(Gear.P, 10_000); assertEquals(listOf(FISKER to Gear.P), f.opened)
        val b = Car(phone = true, front = FISKER); b.chosen = false; b.gear = Gear.R
        b.fiskersScreen(); b.raisedByItself(); b.shift(Gear.P, 10_000); assertEquals(listOf(FISKER to Gear.P), b.opened)
        // and a destination that comes after it is a wish of its own
        val n = car(); n.destination(); n.shift(Gear.D, 10_000); assertTrue(n.nova)
    }

    @Test fun walkWithFiskersScreenAskedInEachGear() {
        for (g in listOf(Gear.P, Gear.D, Gear.UNKNOWN)) {
            val c = Car(phone = true); c.leavePark(); c.shift(g); c.opened.clear(); c.fiskersScreen()
            assertEquals("at once", listOf(FISKER to g), c.opened); assertFalse(c.coast)
        }
        for (to in listOf(Gear.D, Gear.P)) for (lockGoesFirst in listOf(true, false)) {
            val c = Car(phone = true); c.leavePark(); c.shift(Gear.R); c.fiskersScreen(); c.run(10_000)
            assertFalse("CoastPlay's window goes at once", c.coast); assertEquals("nothing opens over the camera", emptyList<Any>(), c.opened)
            if (lockGoesFirst) { c.inFront(COAST); c.run(5_000) }
            c.shift(to, 10_000); assertEquals(listOf(FISKER to to), c.opened); assertFalse(c.coast); assertFalse(c.nova); assertFalse(c.chosen)
        }
        // the driver changed his mind in Reverse
        val n = Car(phone = true); n.leavePark(); n.shift(Gear.R); n.fiskersScreen(); n.destination(); n.shift(Gear.D); assertTrue(n.nova)
        assertEquals(emptyList<Any>(), n.opened)
    }

    @Test fun walkWithADestinationInEachGear() {
        for (phone in listOf(true, false)) {
            val p = Car(phone); p.destination()
            assertEquals("in Park as an app", listOf(NOVA to Gear.P), p.opened); assertFalse(p.chosen)
            p.leavePark(); assertTrue(p.nova); assertFalse(p.coast)

            val d = Car(phone); d.leavePark(); d.destination()
            assertTrue(d.nova); assertFalse(d.coast)
            d.shift(Gear.R); d.shift(Gear.D); d.run(30_000); assertTrue(d.nova); assertFalse("it stays away", d.coast)

            val r = Car(phone); r.leavePark(); r.shift(Gear.R); r.destination(); r.run(30_000)
            r.shift(Gear.D, 30_000); assertTrue("Driftwood after Reverse, not CoastPlay", r.nova); assertFalse(r.coast); assertEquals(emptyList<Any>(), r.opened)

            val u = Car(phone); u.gear = Gear.UNKNOWN; u.destination()
            assertEquals("standing with an unread gear: as an app", listOf(NOVA to Gear.UNKNOWN), u.opened)
        }
        // "Use Driftwood while driving" off: CoastPlay's window stays, in Park Driftwood opens
        val off = Car(phone = true, overlayOn = false); off.leavePark(); off.destination(); assertTrue(off.coast)
        off.shift(Gear.R); off.destination(); off.shift(Gear.D, 500); assertTrue(off.coast)
        off.shift(Gear.P); off.inFront(COAST); off.destination(); assertEquals(NOVA to Gear.P, off.opened.last())
    }

    /** Without the floating buttons' service nothing is asked of CoastPlay, and a tap in Driftwood opens it as an app. */
    @Test fun walkWithTheFloatingButtonsOff() {
        for (g in listOf(Gear.P, Gear.D, Gear.R, Gear.UNKNOWN))
            assertEquals("$g", Route.PLAIN, CoastPlaySwap.route(COAST, serviceRunning = false, canDrive = true, parked = g == Gear.P, reverse = g == Gear.R))
        // what CoastPlay asks for then is refused, so it does it its own way (UpdateBridge); a destination: NavigateProviderTest
        assertEquals("failed", UpdateBridge.showNovaAnswer(opened = false).first)
        assertEquals("failed", UpdateBridge.showFiskerAnswer(opened = false).first)
    }

    // ---- the Stock menu's CoastPlay key: never nothing ----

    private fun key(gearRead: Boolean = true, reverse: Boolean = false, windowsOnly: Boolean = false, showing: Boolean = false, canDrive: Boolean = true, noPhone: Boolean = false,
                    pending: Boolean = false, floating: Boolean = false) = CoastPlaySwap.KeyState(gearRead, reverse, windowsOnly, showing, canDrive, noPhone, pending, floating)
    private fun says(s: CoastPlaySwap.KeyState, ms: Long, here: Boolean = true, came: Boolean = false) = CoastPlaySwap.keySays(s, here, came, ms)

    @Test fun theKeySaysWhyAndWhatToDo() {
        val all = listOf(true, false).let { b -> b.flatMap { g -> b.flatMap { r -> b.flatMap { w -> b.flatMap { c -> b.map { p -> key(g, r, w, false, c, p) } } } } } }
        for (s in all) {
            // CoastPlay is there, or was: nothing to say. Else always one line, plain and short enough to read at a glance
            for (ms in listOf(250L, 2_500L, 8_000L)) for (here in listOf(true, false)) { assertNull(says(s, ms, here, came = true)); assertNull(says(s.copy(showing = true), ms, here)) }
            val line = CoastPlaySwap.whyNotUp(s)
            assertTrue("$s: $line", line.length in 40..110 && !line.endsWith(".") && "CoastPlay" in line)
            assertEquals(CoastPlaySwap.KEY_OPENING, says(s, 250)); assertEquals(line, says(s, 2_500)); assertNull("not for ever", says(s, CoastPlaySwap.KEY_DONE_MS))
        }
        fun says(s: CoastPlaySwap.KeyState, vararg words: String) = CoastPlaySwap.whyNotUp(s).let { l -> for (w in words) assertTrue("$w: $l", w in l) }
        says(key(windowsOnly = true, noPhone = true), "driving window", "retry")
        says(key(windowsOnly = true), "didn't answer", "in Park")
        says(key(windowsOnly = true, canDrive = false), "in Park only", "Update it")
        says(key(gearRead = false), "gear isn't known", "vehicle-data bridge", "in Park")
        says(key(gearRead = false, windowsOnly = true, noPhone = true), "window", "gear isn't known", "vehicle-data bridge")
        says(key(reverse = true, windowsOnly = true), "Reverse")
        assertTrue("in good time", CoastPlaySwap.KEY_CHECK_MS in 2_000L..3_000L)
    }

    /** No reason before it is one: CoastPlay may still answer, or still be starting. */
    @Test fun theKeyWaitsForTheAnswer() {
        val drive = key(windowsOnly = true)
        for (ms in listOf(250L, 2_500L, 3_900L)) assertEquals("$ms", CoastPlaySwap.KEY_OPENING, says(drive.copy(pending = true), ms))
        assertTrue("it had its time", "didn't answer" in says(drive, CoastPlaySwap.SHOW_TIMEOUT_MS + 250)!!)
        // up at 3 s: nothing false was said before
        assertNull(says(drive.copy(showing = true), 3_000))
        assertTrue("the line has to stay long enough to be read", CoastPlaySwap.KEY_DONE_MS - CoastPlaySwap.SHOW_TIMEOUT_MS >= 8_000 && CoastPlaySwap.KEY_DONE_MS - CoastPlaySwap.KEY_CHECK_FLOATING_MS >= 6_000)
        // the floating Nova stays over an app that is still starting; in a gear that is read it is CoastPlay's window that is asked for
        for (gear in listOf(true, false)) {
            assertEquals(CoastPlaySwap.KEY_OPENING, says(key(gearRead = gear, floating = true), 5_000)); assertTrue("didn't open" in says(key(gearRead = gear, floating = true), CoastPlaySwap.KEY_CHECK_FLOATING_MS)!!)
        }
        assertTrue("didn't answer" in says(drive.copy(floating = true), 4_250)!!)
        // gone from here and not seen yet: it is starting. Back here without it, as after a crash at its start: it says so
        assertEquals(CoastPlaySwap.KEY_OPENING, says(key(), 6_000, here = false)); assertTrue("didn't open" in says(key(), 6_250)!!)
        // the phone is missing: that stays said while the window is asked for again every few seconds
        val state = service.substringAfter("fun coastState(): CoastPlaySwap.KeyState {").substringBefore("\n        }\n")
        assertTrue("pending = s != null && s.showPending != 0 && !s.driveWindow.declined" in state && "floating = DriveOverlay.showing" in state)
        // looked at from the tap on, so that a driver who is back after a second isn't told that it didn't open
        val tap = java.io.File("src/main/java/org/oceanlive/nova/ui/CoastPlayKey.kt").readText()
        assertTrue("LOOK_MS = 250L" in tap && "BackButtonService.coastCame(at) ?: !here" in tap)
        assertTrue("coastSeenAt = " in service.substringAfter("if (CoastPlaySwap.isCoastPlay(pkg, cls)) {").substringBefore("} else if"))
    }

    /**
     * Back from CoastPlay's app that the key opened with the gear unread: the driver is on Nova, as in Park, and the swap
     * button and the next lock go by that. But not while the car may be leaving Park, and never with a window of CoastPlay's.
     */
    /** A page's way to CoastPlay asks for the car's camera at the start and again before each kind of launch. */
    @Test fun aPageNeverOpensItOverTheCarsCamera() {
        val open = body("private fun openCoastPlay(unreadAsPark: Boolean = false, fromPage: Boolean = false) {"); val ask = "if (fromPage && carsCamera()) { askedAt = 0L; return }"
        assertEquals(2, open.split(ask).size - 1)
        assertTrue(open.indexOf(ask) < open.indexOf("startMain(i)")); assertTrue(open.lastIndexOf(ask) in open.indexOf("startMain(i)")..open.indexOf("coastWindow()"))
    }

    @Test fun backOnNovaWithTheGearUnread() {
        assertTrue("no lock, no window wanted", CoastPlaySwap.backOnNova(unreadApp = true, windowsOnly = false, wanted = false, pending = false, afterReverse = false))
        val b = listOf(true, false)
        for (unread in b) for (windows in b) for (wanted in b) for (pending in b) for (reverse in b)
            assertEquals(unread && !(windows || wanted || pending || reverse), CoastPlaySwap.backOnNova(unread, windows, wanted, pending, reverse))
        // the service: looked at again a moment later, because the car sends "home" as it leaves Park, before its lock
        val up = service.substringAfter("if (coastChosen && !novaAsked && CoastPlaySwap.choiceStays(").substringBefore("return\n")
        assertTrue("else if (leftUnreadApp()) { main.removeCallbacks(novaOverCoast); main.postDelayed(novaOverCoast, CoastPlaySwap.HOME_SETTLE_MS) }" in up)
        val then = body("private val novaOverCoast = Runnable {")
        assertTrue(then.indexOf("!leftUnreadApp()) return@Runnable") in 0 until then.indexOf("leaveCoastPlay()") && then.indexOf("leaveCoastPlay()") < then.indexOf("nowInFront(packageName, "))
        assertTrue("lastPkg = pkg; frontPackage = pkg" in body("private fun nowInFront(pkg: String, cls: String?) {"))
        assertTrue("CoastPlay again", "main.removeCallbacks(novaOverCoast)" in body("private fun chooseCoast() {") && service.indexOf("main.removeCallbacks(novaOverCoast)                  //") in 0 until service.indexOf("nowInFront(pkg!!, cls)"))
        assertTrue("another app ends it too", "CoastPlaySwap.otherAppEnds(pkg, packageName, FISKER, parked || leftUnreadApp(), driveWindow.declined)" in service)
        // only the Stock look's own keys open it so: with the swap button and on the other looks all stays as it was
        assertTrue("coastUnreadApp = unreadAsPark && !parked() && !windowOnly()" in body("private fun openCoastPlay(unreadAsPark: Boolean = false, fromPage: Boolean = false) {"))
        assertEquals("set nowhere else", 1, Regex("""coastUnreadApp = (?!false)""").findAll(service).count())
    }

    /**
     * An unread gear: the key opens the app as in Park, unless the car is known to drive or its lock is up. Only the Stock
     * look's own keys ask for that; the swap button and every other way in stay as they were.
     */
    @Test fun anUnreadGearOpensTheAppFromTheKeyAlone() {
        for (g in listOf(Gear.UNKNOWN, null)) {
            assertFalse("$g, standing: apps show", CoastPlaySwap.onlyWindowsShow(g, 0, lockUp = false)); assertFalse(CoastPlaySwap.onlyWindowsShow(g, null, lockUp = false))
            assertTrue("$g, moving", CoastPlaySwap.onlyWindowsShow(g, 500, lockUp = false)); assertTrue("$g, the lock is up", CoastPlaySwap.onlyWindowsShow(g, 0, lockUp = true))
            // and if it does drive off, the lock over the app brings its window, as ever
            assertEquals(CoastPlaySwap.LockStep.DRIVE_WINDOW, CoastPlaySwap.lockStep(true, COAST, canDrive = true, parked = false, reverse = false))
        }
        fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()
        assertTrue("coastUnreadApp = unreadAsPark && !parked() && !windowOnly()\n        if (parked() || coastUnreadApp) {" in service && "private fun windowOnly() = lockUp || onlyWindowsShow()" in service)
        assertTrue("the swap button as before", "novaFromCoast() else openCoastPlay()" in service)
        for (f in listOf("ui/StockFrame.kt", "ui/StockFirst.kt")) { assertTrue(f, "CoastPlayKey.tap(context, " in src(f)); assertFalse(f, "openFromNova(" in src(f)) }
        val asks = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" && "unreadAsPark = true" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("CoastPlayKey.kt"), asks)
    }

    /** The ICC, 2026-12-30: the swap button brought a running CoastPlay to the front, and the floating Nova stayed over it. */
    @Test fun theFloatingNovaGoesForTheChosenCoastPlay() {
        assertTrue(CoastPlaySwap.stepsAside(overlay = true, chosen = true, parked = true))
        assertFalse(CoastPlaySwap.stepsAside(overlay = false, chosen = true, parked = true))
        assertFalse(CoastPlaySwap.stepsAside(overlay = true, chosen = false, parked = true))
        assertFalse("its drive window says when it is up", CoastPlaySwap.stepsAside(overlay = true, chosen = true, parked = false))
        val aside = service.substringAfter("private fun stepAsideFor(").substringBefore("\n    }\n")
        assertFalse("\"floating\" is never true once CoastPlay is chosen", "floating()" in aside)
        assertTrue("one that ran already sends no Activity's event", "pkg == coastPkg && CoastPlaySwap.stepsAside(" in service)
    }

    private companion object {
        const val COAST = "com.coastplay"
        const val NOVA = "org.oceanlive.nova"
        const val FISKER = "com.tomtom.ivi.fisker.product.fiskerapp"
    }
}

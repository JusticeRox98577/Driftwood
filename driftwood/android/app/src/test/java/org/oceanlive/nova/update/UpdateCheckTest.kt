package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a check leads to: the next check's time, the "Checking…" card's end, the status line. Never stuck on "Checking…". */
class UpdateCheckTest {
    private val min = 60_000L

    @Test fun theNextCheckFollowsTheOutcome() {
        assertEquals(Updater.CHECK_MS, nextCheckDelay(listOf(CheckResult.UpToDate), 0))
        assertEquals(Updater.CHECK_MS, nextCheckDelay(listOf(CheckResult.Downloaded("0.1.2"), CheckResult.UpToDate), 0))
        assertEquals(Updater.CHECK_MS, nextCheckDelay(emptyList(), 0))
        assertEquals(Updater.CHECK_MS, nextCheckDelay(listOf(CheckResult.Refused("bad image")), 0))
        // no network at the car's start: again soon, then less often
        assertEquals(5 * min, nextCheckDelay(listOf(CheckResult.Failed("timeout")), 1))
        assertEquals(15 * min, nextCheckDelay(listOf(CheckResult.Failed("timeout")), 2))
        assertEquals(30 * min, nextCheckDelay(listOf(CheckResult.Failed("timeout")), 3))
        assertEquals(60 * min, nextCheckDelay(listOf(CheckResult.Failed("timeout")), 8))
        // a cancelled download: an hour, not six
        assertEquals(60 * min, nextCheckDelay(listOf(CheckResult.Cancelled), 0))
        // the soonest of the targets
        assertEquals(5 * min, nextCheckDelay(listOf(CheckResult.UpToDate, CheckResult.Failed("x")), 1))
    }

    @Test fun aCheckingCardAlwaysEnds() {
        assertEquals(InstallPhase.Done("Up to date ✓"), checkingEnd(CheckResult.UpToDate))
        assertEquals(InstallPhase.Failed("Couldn't check: HTTP 502"), checkingEnd(CheckResult.Failed("HTTP 502")))
        assertEquals(InstallPhase.Failed(Updater.CANCELLED_TEXT), checkingEnd(CheckResult.Cancelled))
        assertEquals(InstallPhase.Queued, checkingEnd(CheckResult.Downloaded("0.1.2")))
        assertEquals(InstallPhase.Queued, checkingEnd(CheckResult.AlreadyWaiting("0.1.2")))
        assertTrue(checkingEnd(CheckResult.Available("0.1.2")) is InstallPhase.Done)
        val all = listOf(CheckResult.UpToDate, CheckResult.Failed("x"), CheckResult.Cancelled, CheckResult.Downloaded("1"),
            CheckResult.AlreadyWaiting("1"), CheckResult.Available("1"), CheckResult.Refused("y"))
        for (r in all) assertFalse("$r", checkingEnd(r) == InstallPhase.Checking)
        // the cancel text reads as a failure on the card, as written
        assertEquals(Updater.CANCELLED_TEXT, InstallText.failedText(Updater.CANCELLED_TEXT))
    }

    @Test fun theStatusLineAlwaysSaysWhereThingsAre() {
        assertEquals("No update: this is the newest Driftwood app", afterCheckStatus(CheckResult.UpToDate, null, Updater.CHECK_MS))
        // the installed CoastPlay asked to check for its own update: its answer follows
        assertEquals("No update: this is the newest Driftwood app. CoastPlay is checking for its update",
            afterCheckStatus(CheckResult.UpToDate, null, Updater.CHECK_MS, "CoastPlay is checking for its update"))
        assertEquals("CoastPlay is checking for its update", afterCheckStatus(null, null, Updater.CHECK_MS, "CoastPlay is checking for its update"))
        assertEquals("Checked for updates", afterCheckStatus(null, null, Updater.CHECK_MS))
        // the server sent the move instead of updates: the row says updates are paused, never "up to date"
        assertEquals(org.oceanlive.nova.handover.UPDATES_PAUSED,
            afterCheckStatus(CheckResult.Refused(org.oceanlive.nova.handover.UPDATES_PAUSED), null, Updater.CHECK_MS))
        assertEquals(InstallPhase.Failed(org.oceanlive.nova.handover.UPDATES_PAUSED),
            checkingEnd(CheckResult.Refused(org.oceanlive.nova.handover.UPDATES_PAUSED)))
        assertEquals("Update check failed: timeout. Trying again in 15 min", afterCheckStatus(CheckResult.Failed("timeout"), null, 15 * min))
        assertEquals("Driftwood app 0.1.2 is downloaded: it installs in Park: tap Install on Android's screen",
            afterCheckStatus(CheckResult.AlreadyWaiting("0.1.2"), null, Updater.CHECK_MS))
        assertEquals("Driftwood app 0.1.2 is downloaded: it installs in Park: tap Install on Android's screen",
            afterCheckStatus(CheckResult.Downloaded("0.1.2"), CheckResult.UpToDate, Updater.CHECK_MS))
        assertTrue(afterCheckStatus(CheckResult.Cancelled, null, 60 * min).startsWith("Driftwood app download cancelled; next try in about 1 h"))
        assertTrue(afterCheckStatus(CheckResult.Available("0.1.2"), null, Updater.CHECK_MS).contains("Install updates by themselves"))
        // Nova up to date, CoastPlay waiting: CoastPlay's line stays
        assertEquals("CoastPlay 5.1 is downloaded: Install CoastPlay now installs it in Park",
            afterCheckStatus(CheckResult.UpToDate, CheckResult.AlreadyWaiting("5.1"), Updater.CHECK_MS))
        // an update for a CoastPlay that can't update itself: the button has its other name
        assertEquals("CoastPlay 5.1 is downloaded: Update CoastPlay now installs it in Park",
            afterCheckStatus(CheckResult.UpToDate, CheckResult.Downloaded("5.1"), Updater.CHECK_MS, coastUpdate = true))
        val results = listOf(null, CheckResult.UpToDate, CheckResult.Failed("x"), CheckResult.Cancelled, CheckResult.Downloaded("1"),
            CheckResult.AlreadyWaiting("1"), CheckResult.Available("1"), CheckResult.Refused("y"))
        for (a in results) for (c in results) {
            val s = afterCheckStatus(a, c, 5 * min)
            assertFalse("$a/$c: $s", s.contains("Checking", ignoreCase = true) || s.isBlank() || s.contains("quiet", ignoreCase = true))
        }
    }

    @Test fun installCoastPlayNowSaysWhatCoastPlaysOwnCheckFound() {
        assertEquals("CoastPlay is up to date", coastCheckStatus(CheckResult.UpToDate))
        assertEquals("CoastPlay check failed: HTTP 502", coastCheckStatus(CheckResult.Failed("HTTP 502")))
        // no room for the download: never "up to date"
        assertEquals("CoastPlay wasn't downloaded: not enough free space", coastCheckStatus(CheckResult.Refused("not enough free space")))
        assertEquals("CoastPlay download cancelled", coastCheckStatus(CheckResult.Cancelled))
    }

    @Test fun anInstallThatWaitedBehindALongCheckIsDecidedAgain() {
        assertTrue(decisionHolds(1_000, 1_000))
        assertTrue(decisionHolds(1_000, 1_000 + Updater.DECISION_FRESH_MS))
        assertFalse(decisionHolds(1_000, 1_001 + Updater.DECISION_FRESH_MS))   // the car may drive by now
        assertFalse(decisionHolds(2_000, 1_000))
    }

    @Test fun theBoxSaysUpToDateOrWhyNot() {
        assertEquals("Up to date", boxCheckStatus(listOf(CheckResult.UpToDate, CheckResult.UpToDate), Updater.CHECK_MS))
        assertEquals("Update check failed: x. Trying again in 5 min", boxCheckStatus(listOf(CheckResult.UpToDate, CheckResult.Failed("x")), 5 * min))
        assertNull(boxCheckStatus(listOf(CheckResult.Downloaded("1")), Updater.CHECK_MS))   // the download said "ready to install"
    }

    @Test fun checkNowLeavesARunningCardAlone() {
        assertTrue(mayShowChecking(null))
        assertTrue(mayShowChecking(InstallPhase.Queued))
        assertTrue(mayShowChecking(InstallPhase.Checking))
        assertTrue(mayShowChecking(InstallPhase.WaitingForPark("x")))
        assertTrue(mayShowChecking(InstallPhase.Done()))
        assertTrue(mayShowChecking(InstallPhase.Failed("Not installed: declined")))
        assertFalse(mayShowChecking(InstallPhase.Downloading(10, 100)))
        assertFalse(mayShowChecking(InstallPhase.Verifying))
        assertFalse(mayShowChecking(InstallPhase.Installing))
        assertFalse(mayShowChecking(InstallPhase.WaitingForYou))
    }

    @Test fun waitingForParkNeverCoversAnActiveCard() {
        assertTrue(parkWaitApplies(null))
        assertTrue(parkWaitApplies(InstallPhase.Queued))
        assertTrue(parkWaitApplies(InstallPhase.Checking))
        assertTrue(parkWaitApplies(InstallPhase.WaitingForPark()))
        assertFalse(parkWaitApplies(InstallPhase.WaitingForYou))          // Android's screen is open
        assertFalse(parkWaitApplies(InstallPhase.Downloading(1, 2)))      // a newer download keeps its Cancel
        assertFalse(parkWaitApplies(InstallPhase.Installing))
        assertFalse(parkWaitApplies(InstallPhase.Failed("why")))          // the reason stays until the next try
    }

    @Test fun failedInstallsWaitLongerEachTime() {
        assertEquals(listOf(5 * min, 15 * min, 30 * min, 60 * min, 60 * min), (1..5).map { installRetryDelay(it) })
    }

    @Test fun aDownloadNeedsRoomForAndroidsCopyToo() {
        val mb = 1024L * 1024
        assertTrue(downloadFits(150 * mb, 42 * mb))
        assertFalse(downloadFits(100 * mb, 42 * mb))
        assertFalse(downloadFits(0, 1))
    }

    @Test fun onlyWaitingCardsAreDropped() {
        for (p in listOf(InstallPhase.Queued, InstallPhase.WaitingForPark(), InstallPhase.ReadyToInstall)) assertTrue(waitsToInstall(p))
        for (p in listOf(InstallPhase.Checking, InstallPhase.Installing, InstallPhase.WaitingForYou, InstallPhase.Failed("x"))) assertFalse(waitsToInstall(p))
    }

    /** CoastPlay's install screen held for a tap (another app came to the front, or the car left Park): its card doesn't go at the next tick. */
    @Test fun aHeldInstallScreenKeepsItsCard() {
        assertTrue(keepsHeldCard("coastplay-icc", held = true, coastOn = true))
        assertFalse(keepsHeldCard("coastplay-icc", held = false, coastOn = true))      // offered before: only the button installs it
        assertFalse(keepsHeldCard("coastplay-icc", held = true, coastOn = false))      // "Install CoastPlay" switched off
        assertFalse(keepsHeldCard("app-icc", held = true, coastOn = true))             // the Nova app's cards go as before
    }

    @Test fun waitsInWords() {
        assertEquals("5 min", waitText(5 * min))
        assertEquals("1 min", waitText(10_000))
        assertEquals("about 1 h", waitText(60 * min))
        assertEquals("about 6 h", waitText(Updater.CHECK_MS))
    }
}

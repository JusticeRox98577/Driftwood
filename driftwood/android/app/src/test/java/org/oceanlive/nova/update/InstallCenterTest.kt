package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallCenterTest {
    private var now = 1_000L
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val board = InstallBoard({ now }, { delay, block -> timers += (now + delay) to block })

    /** Runs the timers due by [now]. */
    private fun tick(ms: Long) {
        now += ms
        val due = timers.filter { it.first <= now }
        timers.removeAll(due)
        due.forEach { it.second() }
    }

    @Test fun startReportFinishAutoClears() {
        val job = board.start("CoastPlay", InstallKind.COAST_PLAY, id = "coastplay")
        assertEquals(InstallPhase.Queued, board.job("coastplay")!!.phase)
        job.downloading(0, 20_000_000)
        tick(1_000); job.downloading(4_000_000, 20_000_000)
        val d = board.job("coastplay")!!
        assertEquals(InstallPhase.Downloading(4_000_000, 20_000_000), d.phase)
        assertEquals(4_000_000.0, d.bytesPerSecond, 1.0)
        job.verifying(); job.waitingForYou(); job.installing()
        assertEquals(InstallPhase.Installing, board.job("coastplay")!!.phase)
        job.done()
        assertTrue(board.job("coastplay")!!.phase is InstallPhase.Done)
        tick(7_000); assertNotNull(board.job("coastplay"))
        tick(1_000); assertNull(board.job("coastplay"))
    }

    @Test fun failedStaysAndRetryRestarts() {
        var retried = 0
        board.start("Nova", InstallKind.NOVA_APP, id = "nova").fail("No connection", retry = { retried++; board.start("Nova", InstallKind.NOVA_APP, id = "nova") })
        tick(60_000)
        val j = board.job("nova")!!
        assertEquals(InstallPhase.Failed("No connection"), j.phase)
        // after Failed, phase changes are ignored until a new start
        board.phase("nova", InstallPhase.Installing)
        assertEquals(InstallPhase.Failed("No connection"), board.job("nova")!!.phase)
        board.retry("nova")
        assertEquals(1, retried)
        assertEquals(InstallPhase.Queued, board.job("nova")!!.phase)
        assertEquals(1, board.jobs.value.size)
    }

    @Test fun retryGivenAtStartIsKeptForFail() {
        var retried = false
        board.start("App", InstallKind.STORE_APP, id = "a", retry = { retried = true }).fail("Hash mismatch")
        assertNotNull(board.job("a")!!.retry)
        board.retry("a")
        assertTrue(retried)
        // the card stays in place (no flash), back to waiting, without the Retry button
        assertEquals(InstallPhase.Queued, board.job("a")!!.phase)
        assertNull(board.job("a")!!.retry)
        board.retry("a")   // nothing to retry now
        assertEquals(InstallPhase.Queued, board.job("a")!!.phase)
    }

    @Test fun aDeclinedInstallAfterATapOnTheReadyCardStillOffersRetry() {
        var again = 0
        val retry: () -> Unit = { again++ }
        board.start("App", InstallKind.NOVA_APP, id = "n", retry = retry)
        val kept = board.job("n")!!.retry
        board.ready("n") { board.phase("n", InstallPhase.WaitingForYou, kept) }   // Updater.openConfirm
        board.retry("n")                                                          // the Install tap
        assertEquals(InstallPhase.WaitingForYou, board.job("n")!!.phase)
        board.fail("n", "declined")                                               // InstallResult knows no retry
        assertNotNull(board.job("n")!!.retry)
        board.retry("n")
        assertEquals(1, again)
    }

    @Test fun cancelGoesAwayOnceTheDownloadIsChecked() {
        var cancelled = 0
        val job = board.start("App", InstallKind.STORE_APP, id = "s", cancel = { cancelled++ })
        job.downloading(10, 100)
        assertNotNull(board.job("s")!!.cancel)
        job.verifying()
        assertNull(board.job("s")!!.cancel)
        board.cancel("s")
        assertEquals(0, cancelled)
        assertNotNull(board.job("s"))
        // started straight into a phase that can't be stopped: no Cancel either
        board.start("App", InstallKind.STORE_APP, id = "t", phase = InstallPhase.Installing, cancel = { cancelled++ })
        assertNull(board.job("t")!!.cancel)
    }

    @Test fun eachStartIsANewRun() {
        val a = board.start("A", InstallKind.OTHER, id = "x").let { board.job("x")!!.run }
        board.start("A", InstallKind.OTHER, id = "x")
        assertTrue(board.job("x")!!.run != a)
    }

    @Test fun restartWithSameIdDoesNotStackAndOldTimerDoesNotClearIt() {
        board.start("A", InstallKind.STORE_APP, id = "x").done()
        tick(4_000)
        board.start("A", InstallKind.STORE_APP, id = "x").installing()
        tick(5_000)   // the first Done's timer fires: the new job stays
        assertEquals(InstallPhase.Installing, board.job("x")!!.phase)
        assertEquals(1, board.jobs.value.size)
    }

    @Test fun cancelRemovesAndRunsAction() {
        var cancelled = false
        board.start("Firmware", InstallKind.FIRMWARE, id = "fw", cancel = { cancelled = true })
        board.cancel("fw")
        assertTrue(cancelled)
        assertNull(board.job("fw"))
        board.start("B", InstallKind.OTHER, id = "b").done()
        assertNull(board.job("b")!!.cancel)
    }

    @Test fun progressIsThrottledButCompletionAlwaysLands() {
        val job = board.start("Big", InstallKind.ANDROID_OTA)
        job.downloading(0, 1_000)
        tick(50); job.downloading(100, 1_000)
        assertEquals(InstallPhase.Downloading(0, 1_000), board.job(job.id)!!.phase)
        tick(50); job.downloading(1_000, 1_000)
        assertEquals(InstallPhase.Downloading(1_000, 1_000), board.job(job.id)!!.phase)
    }

    @Test fun aClockSetBackDoesntFreezeTheBar() {
        val job = board.start("CoastPlay", InstallKind.COAST_PLAY, id = "coastplay")
        now = 10_000_000
        job.downloading(1_000, 20_000)
        now = 5_000                                      // GPS time arrived
        job.downloading(2_000, 20_000)
        assertEquals(InstallPhase.Downloading(2_000, 20_000), board.job("coastplay")!!.phase)
        tick(1_000)
        job.downloading(4_000, 20_000)
        assertEquals(2_000.0, board.job("coastplay")!!.bytesPerSecond, 1.0)
    }

    @Test fun unknownIdsAreIgnoredAndIdsAreUnique() {
        board.progress("nope", 1, 2); board.done("nope"); board.fail("nope", "x"); board.dismiss("nope")
        val a = board.start("A", InstallKind.OTHER); val b = board.start("B", InstallKind.OTHER)
        assertTrue(a.id != b.id)
        assertEquals(listOf("A", "B"), board.jobs.value.map { it.title })
    }

    @Test fun percentAndFraction() {
        assertEquals(50, InstallText.percent(10, 20))
        assertEquals(100, InstallText.percent(30, 20))
        assertNull(InstallText.percent(10, -1))
        assertEquals(.25f, InstallText.fraction(InstallPhase.Downloading(5, 20))!!, .001f)
        assertNull(InstallText.fraction(InstallPhase.Downloading(5, -1)))
        assertNull(InstallText.fraction(InstallPhase.Installing))
        assertEquals(1f, InstallText.fraction(InstallPhase.Done())!!, 0f)
        // downloaded and waiting: stays full instead of emptying; waiting to start / checking: a moving bar
        assertEquals(1f, InstallText.fraction(InstallPhase.WaitingForYou)!!, 0f)
        assertEquals(1f, InstallText.fraction(InstallPhase.WaitingForPark())!!, 0f)
        assertNull(InstallText.fraction(InstallPhase.Queued))
        assertNull(InstallText.fraction(InstallPhase.Checking))
    }

    @Test fun sizes() {
        assertEquals("12.3 of 20.5 MB", InstallText.sizeText(12_300_000, 20_500_000))
        assertEquals("12.3 MB", InstallText.sizeText(12_300_000, -1))
        assertEquals("300 of 800 KB", InstallText.sizeText(300_000, 800_000))
        assertEquals("0.50 of 1.24 GB", InstallText.sizeText(500_000_000, 1_240_000_000))
        assertEquals("0 KB", InstallText.size(0))
    }

    @Test fun speedAndEta() {
        assertNull(InstallText.speedText(0.0))
        assertEquals("350 KB/s", InstallText.speedText(350_000.0))
        assertEquals("2.4 MB/s", InstallText.speedText(2_400_000.0))
        assertEquals("10 s left", InstallText.etaText(0, 10_000_000, 1_000_000.0))
        assertEquals("about 3 min left", InstallText.etaText(0, 180_000_000, 1_000_000.0))
        assertEquals("about 1 h 5 min left", InstallText.etaText(0, 3_900_000_000, 1_000_000.0))
        assertNull(InstallText.etaText(0, -1, 1_000_000.0))
        assertNull(InstallText.etaText(5, 10, 0.0))
    }

    @Test fun rateSmoothing() {
        assertNull(InstallText.nextRate(0.0, 0, 1_000, 100, 1_200))
        assertEquals(1_000.0, InstallText.nextRate(0.0, 0, 0, 1_000, 1_000)!!, .01)
        assertEquals(1_300.0, InstallText.nextRate(1_000.0, 0, 0, 2_000, 1_000)!!, .01)
        assertEquals(0.0, InstallText.nextRate(1_000.0, 5_000, 0, 10, 1_000)!!, .01)
    }

    @Test fun plainWords() {
        assertEquals("Waiting for Park", InstallText.phaseLabel(InstallPhase.WaitingForPark(), InstallKind.NOVA_APP))
        assertEquals("Waiting for Park", InstallText.phaseLabel(InstallPhase.WaitingForPark("Nova updates when the car is in Park"), InstallKind.NOVA_APP))
        assertEquals("Waiting", InstallText.phaseLabel(InstallPhase.WaitingForPark("Waiting for CoastPlay to be closed"), InstallKind.STORE_APP))
        assertEquals("Tap Install on Android's screen", InstallText.phaseLabel(InstallPhase.WaitingForYou, InstallKind.STORE_APP))
        assertEquals("Installing…", InstallText.phaseLabel(InstallPhase.Installing, InstallKind.STORE_APP))
        assertEquals("Updated ✓", InstallText.phaseLabel(InstallPhase.Done(), InstallKind.NOVA_APP))
        assertEquals("Installed ✓", InstallText.phaseLabel(InstallPhase.Done(), InstallKind.FROM_FILE))
        assertEquals("Updated to 0.1.4", InstallText.phaseLabel(InstallPhase.Done("Updated to 0.1.4"), InstallKind.NOVA_APP))
        assertEquals("Failed: No connection", InstallText.phaseLabel(InstallPhase.Failed("No connection"), InstallKind.NOVA_APP))
        // never "Failed: Download failed: …"
        assertEquals("Download failed: HTTP 404", InstallText.phaseLabel(InstallPhase.Failed("Download failed: HTTP 404"), InstallKind.STORE_APP))
        assertEquals("Couldn't check: timeout", InstallText.phaseLabel(InstallPhase.Failed("Couldn't check: timeout"), InstallKind.NOVA_APP))
        assertEquals("Not installed: cancelled", InstallText.phaseLabel(InstallPhase.Failed("not installed: cancelled"), InstallKind.FROM_FILE))
        assertEquals("Failed: something went wrong", InstallText.phaseLabel(InstallPhase.Failed(" "), InstallKind.OTHER))
        assertEquals("Checking for updates…", InstallText.phaseLabel(InstallPhase.Checking, InstallKind.NOVA_APP))
    }

    @Test fun progressAndDetailLines() {
        val j = InstallJob("a", "A", InstallKind.STORE_APP, InstallPhase.Downloading(10_000_000, 20_000_000), 0, 0,
            detail = "v2", bytesPerSecond = 2_000_000.0)
        assertEquals("10.0 of 20.0 MB · 2.0 MB/s · 5 s left", InstallText.progressLine(j))
        assertNull(InstallText.progressLine(j.copy(phase = InstallPhase.Installing)))
        assertEquals("v2", InstallText.detailLine(j))
        assertEquals("Nova installs when parked", InstallText.detailLine(j.copy(phase = InstallPhase.WaitingForPark("Nova installs when parked"))))
    }
}

class InstallHeadlineTest {
    private fun j(id: String, p: InstallPhase, at: Long) = InstallJob(id, id, InstallKind.OTHER, p, 0, at)

    @Test fun attentionFirst() {
        val run = j("run", InstallPhase.Installing, 5)
        val tap = j("tap", InstallPhase.WaitingForYou, 1)
        val bad = j("bad", InstallPhase.Failed("x"), 9)
        val ok = j("ok", InstallPhase.Done(), 10)
        assertEquals("tap", InstallText.headline(listOf(run, bad, ok, tap))!!.id)
        assertEquals("bad", InstallText.headline(listOf(run, bad, ok))!!.id)
        assertEquals("run", InstallText.headline(listOf(ok, run))!!.id)
        assertEquals(listOf("tap", "bad", "run", "ok"), InstallText.ordered(listOf(ok, run, bad, tap)).map { it.id })
        assertNull(InstallText.headline(emptyList()))
    }
}

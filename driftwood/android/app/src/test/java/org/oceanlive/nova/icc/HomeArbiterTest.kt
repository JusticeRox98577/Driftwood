package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one gate for automatic raises of Driftwood (HomeArbiter.kt, NovaLaunch.auto): the centre screen used to strobe
 * between Driftwood and Fisker's home on cars where Fisker's home was still the default HOME.
 */
class HomeArbiterTest {
    private val nova = "org.oceanlive.nova"
    private val fisker = BackButtonService.FISKER

    /**
     * What BackButtonService does on each window change, with the arbiter in the loop: Fisker's home coming up unasked in
     * Park asks for Driftwood (DriveOverlay.fiskerHomeReaction -> OPEN_NOVA -> openNova(auto)); a launch that goes brings
     * Driftwood's screen; Fisker's app then sends the car "home" again, which is [homeComesBackAs]. Returns how many
     * raises went over [events] Fisker-home events, [stepMs] apart.
     */
    private fun simulate(arbiter: HomeArbiter, owner: HomeOwner, events: Int, stepMs: Long, start: Long = 1_000_000,
                         pickedNova: Boolean = false, raisedAt: MutableList<Long>? = null): Int {
        var raises = 0
        var now = start
        repeat(events) {
            // Fisker's home is in front (the default home came back): the service sees it first
            arbiter.front(now, novaInFront = false)
            val reaction = DriveOverlay.fiskerHomeReaction(drivingKnown = false, floating = false, replacesHome = true,
                novaWasInFront = false)
            assertEquals(DriveOverlay.HomeReaction.OPEN_NOVA, reaction)
            if (arbiter.autoRaise(now, owner, pickedNova) == HomeArbiter.Verdict.GO) {
                arbiter.raised(now); raises++; raisedAt?.add(now)
                // Driftwood's screen comes up a moment later
                arbiter.front(now + 100, novaInFront = true)
            }
            now += stepMs
        }
        return raises
    }

    @Test fun fiskerDefaultHomeNeverGetsFought() {
        // the stock car: Fisker's home is the default HOME, no ADB to change it; Fisker's home keeps coming up
        val a = HomeArbiter()
        assertEquals(0, simulate(a, HomeOwner.FISKER, events = 200, stepMs = 600))
        assertEquals(HomeArbiter.Verdict.NOT_HOME, a.autoRaise(5_000_000, HomeOwner.FISKER, pickedNova = false))
        // nor another launcher, nor before the default home has ever been read
        assertEquals(HomeArbiter.Verdict.NOT_HOME, a.autoRaise(5_000_000, HomeOwner.OTHER, pickedNova = false))
        assertEquals(HomeArbiter.Verdict.NOT_HOME, a.autoRaise(5_000_000, HomeOwner.UNKNOWN, pickedNova = false))
    }

    @Test fun aPickInTheChooserCountsOnlyWhileNoDefaultIsSet() {
        val a = HomeArbiter()
        assertEquals(HomeArbiter.Verdict.NOT_HOME, a.autoRaise(0, HomeOwner.CHOOSER, pickedNova = false))
        assertEquals(HomeArbiter.Verdict.GO, a.autoRaise(0, HomeOwner.CHOOSER, pickedNova = true))
        // picked once, but Fisker's home was made the default since: Home brings Fisker back, no raise
        assertEquals(HomeArbiter.Verdict.NOT_HOME, a.autoRaise(0, HomeOwner.FISKER, pickedNova = true))
    }

    @Test fun aFightStopsAfterThreeBouncesThenQuietForTwoMinutes() {
        // Driftwood IS the default home, yet something keeps putting Fisker's home back (the fight that strobed)
        val a = HomeArbiter()
        val at = mutableListOf<Long>()
        val raises = simulate(a, HomeOwner.DRIFTWOOD, events = 100, stepMs = 600, raisedAt = at)   // 60 s of strobing
        // the first raise, plus the three that bounced: the third bounce is the fight, then nothing for the rest
        assertEquals(HomeFightDetector.BOUNCES, raises)
        assertTrue(at.last() - at.first() < HomeFightDetector.WINDOW_MS)
        assertTrue(a.quiet(at.last() + 1_000 + 60_000))
        assertEquals(HomeArbiter.Verdict.QUIET, a.autoRaise(at.last() + 60_000, HomeOwner.DRIFTWOOD, false))
    }

    @Test fun atMostThreeRaisesPerQuietPeriodEvenIfTheFightGoesOn() {
        val a = HomeArbiter()
        // 10 minutes of Fisker's home coming back every 600 ms: at most 3 raises in each 2-minute (+ fight) cycle
        val raises = simulate(a, HomeOwner.DRIFTWOOD, events = 1_000, stepMs = 600)
        val cycles = (1_000 * 600L) / HomeFightDetector.QUIET_MS + 1
        assertTrue("raises=$raises", raises <= HomeFightDetector.BOUNCES * cycles)
        assertTrue(raises >= HomeFightDetector.BOUNCES)
    }

    @Test fun quietEndsAfterTwoMinutes() {
        val d = HomeFightDetector()
        var now = 10_000L
        repeat(3) { d.onAutoRaise(now); assertEquals(it == 2, d.onFront(now + 500, novaInFront = false)); now += 2_000 }
        val fightAt = now - 2_000 + 500
        assertTrue(d.quiet(fightAt + HomeFightDetector.QUIET_MS - 1))
        assertFalse(d.quiet(fightAt + HomeFightDetector.QUIET_MS))
    }

    @Test fun slowOrOwnerDrivenChangesAreNoFight() {
        val d = HomeFightDetector()
        var now = 0L
        // Driftwood raised at car start, the owner opens another app a minute later, three times: no fight
        repeat(5) { d.onAutoRaise(now); assertFalse(d.onFront(now + 60_000, novaInFront = false)); now += 120_000 }
        assertFalse(d.quiet(now))
        // other apps coming and going without any automatic raise: nothing counted
        repeat(20) { assertFalse(d.onFront(now + it * 100L, novaInFront = false)) }
        assertFalse(d.quiet(now + 5_000))
        // quick bounces spread wider than 30 s (three never within WINDOW_MS): no fight either
        repeat(6) { d.onAutoRaise(now); assertFalse(d.onFront(now + 200, novaInFront = false)); now += 16_000 }
        assertFalse(d.quiet(now))
        // a raise lost only after QUICK_MS (the owner looked at Driftwood, then opened something): not a bounce
        repeat(6) { d.onAutoRaise(now); assertFalse(d.onFront(now + HomeFightDetector.QUICK_MS + 1, novaInFront = false)); now += 6_000 }
        assertFalse(d.quiet(now))
    }

    /**
     * The loop BackButtonService really produces once Driftwood's window has been seen (lastPkg == Driftwood): Fisker's
     * home comes back -> fiskerHomeReaction(novaWasInFront = true) = WAIT_ROTATION -> waitForRotation raises Driftwood
     * once homeWaitDone (5 s without a rotation) -> Fisker's home again a moment later -> ... Losses land ~5 s apart,
     * so three never fit in 10 s: this used to flip every 5 s forever on a car where Driftwood IS the default home.
     */
    private fun simulateRotationLoop(a: HomeArbiter, minutes: Int, landMs: Long = 300, backMs: Long = 400): List<Long> {
        val raisedAt = mutableListOf<Long>()
        var now = 1_000_000L
        var novaWasInFront = false
        // the first: Fisker's home at car start, nothing in front yet -> OPEN_NOVA
        val end = now + minutes * 60_000L
        while (now < end) {
            a.front(now, novaInFront = false)                     // Fisker's home is in front
            val reaction = DriveOverlay.fiskerHomeReaction(drivingKnown = false, floating = false, replacesHome = true,
                novaWasInFront = novaWasInFront)
            var raiseAt = now
            if (reaction == DriveOverlay.HomeReaction.WAIT_ROTATION) {
                // waitForRotation polls every 500 ms; no rotation: done at 5 s
                var waited = 0L
                while (!DriveOverlay.homeWaitDone(waited, rotated = false, sinceChangeMs = waited)) waited += 500
                raiseAt = now + waited
            } else assertEquals(DriveOverlay.HomeReaction.OPEN_NOVA, reaction)
            val v = a.autoRaise(raiseAt, HomeOwner.DRIFTWOOD, pickedNova = false)
            if (v == HomeArbiter.Verdict.GO) {
                a.raised(raiseAt); raisedAt += raiseAt
                a.front(raiseAt + landMs, novaInFront = true)      // Driftwood's screen comes up
                novaWasInFront = true
                now = raiseAt + landMs + backMs                    // and Fisker's app sends the car home again
            } else {
                // refused: Fisker's home stays; nothing comes to the front until the next event (a minute later here)
                novaWasInFront = false
                now = raiseAt + 60_000
            }
        }
        return raisedAt
    }

    @Test fun theRotationPacedLoopIsCaughtToo() {
        val a = HomeArbiter()
        val at = simulateRotationLoop(a, minutes = 1)
        // the first raise plus the ones that bounced: quiet after a handful, not one every 5 s for the whole minute
        assertTrue("raises=${at.size} at $at", at.size <= HomeFightDetector.BOUNCES + 1)
        assertTrue(a.quiet(at.last() + 30_000))
        // over 10 minutes: at most a handful per 2-minute quiet period (it used to be ~120 raises)
        val b = HomeArbiter()
        val all = simulateRotationLoop(b, minutes = 10)
        val cycles = 10 * 60_000L / HomeFightDetector.QUIET_MS + 1
        assertTrue("raises=${all.size}", all.size <= (HomeFightDetector.BOUNCES + 1) * cycles)
    }

    @Test fun aRaiseBurstIsAFightWhateverCameToTheFront() {
        // Driftwood keeps being raised and nothing counted comes in front between (its own dark start window, Android's
        // chooser or fallback home: not counted Activities), e.g. a car with Fisker's launcher hidden
        val a = HomeArbiter()
        var now = 0L
        var went = 0
        var fight = false
        repeat(30) {
            when (a.autoRaise(now, HomeOwner.DRIFTWOOD, pickedNova = false)) {
                HomeArbiter.Verdict.GO -> { a.raised(now); went++ }
                HomeArbiter.Verdict.FIGHT -> fight = true
                else -> {}
            }
            now += 1_000
        }
        assertEquals(HomeFightDetector.MAX_RAISES, went)
        assertTrue(fight)
        assertEquals(HomeArbiter.Verdict.QUIET, a.autoRaise(now, HomeOwner.DRIFTWOOD, false))
        // raises spread out (one per drive, or every 6 s) are never a burst
        val b = HomeArbiter()
        repeat(20) { assertEquals(HomeArbiter.Verdict.GO, b.autoRaise(it * 6_000L, HomeOwner.DRIFTWOOD, false)); b.raised(it * 6_000L) }
    }

    @Test fun theFirstDecisionBeforeAnyReadReadsTheHomeNow() {
        // the first run of this build on the owner's car: nothing read yet, nothing saved -> read it inline, not UNKNOWN
        var reads = 0
        val owner = HomeArbiter.ownerForDecision(HomeOwner.UNKNOWN, saved = null) { reads++; HomeOwner.DRIFTWOOD }
        assertEquals(HomeOwner.DRIFTWOOD, owner)
        assertEquals(1, reads)
        // so the reopen after the update goes on the owner's car
        assertEquals(HomeArbiter.Verdict.GO, HomeArbiter().autoRaise(0, owner, pickedNova = false))
        // a saved or cached read is used without reading again
        assertEquals(HomeOwner.FISKER, HomeArbiter.ownerForDecision(HomeOwner.UNKNOWN, HomeOwner.FISKER) { reads++; HomeOwner.DRIFTWOOD })
        assertEquals(HomeOwner.DRIFTWOOD, HomeArbiter.ownerForDecision(HomeOwner.DRIFTWOOD, HomeOwner.FISKER) { reads++; HomeOwner.FISKER })
        assertEquals(1, reads)
        // a saved UNKNOWN is no answer: read
        assertEquals(HomeOwner.FISKER, HomeArbiter.ownerForDecision(HomeOwner.UNKNOWN, HomeOwner.UNKNOWN) { reads++; HomeOwner.FISKER })
        assertEquals(2, reads)
    }

    @Test fun aRaiseCountsAsLostOnce() {
        val d = HomeFightDetector()
        d.onAutoRaise(0)
        assertFalse(d.onFront(100, novaInFront = false))
        assertFalse(d.onFront(200, novaInFront = false))     // the same raise: not a second bounce
        assertFalse(d.onFront(300, novaInFront = false))
        assertFalse(d.quiet(400))
    }

    @Test fun aClockGoingBackEndsTheQuiet() {
        val d = HomeFightDetector()
        repeat(3) { d.onAutoRaise(1_000_000L + it); d.onFront(1_000_100L + it, false) }
        assertTrue(d.quiet(1_001_000))
        assertFalse(d.quiet(5))      // a reboot: a new clock
    }

    @Test fun aUserTapStillOpensDriftwood() {
        val a = HomeArbiter()
        // a fight was just seen (automatic raises paused): a tap on the Home button still opens Driftwood, and so it does
        // with Fisker's home the default (the arbiter is never asked for a tap: NovaLaunch.start / openNova(auto = false))
        simulate(a, HomeOwner.DRIFTWOOD, events = 20, stepMs = 600)
        assertTrue(a.quiet(1_000_000 + 20 * 600L))
        assertEquals(HomeArbiter.Verdict.GO, a.userRaise())
        // and the user's tap resets nothing: automatic raises stay paused
        assertEquals(HomeArbiter.Verdict.QUIET, a.autoRaise(1_000_000 + 20 * 600L, HomeOwner.DRIFTWOOD, false))
        // the Home button's tap passes only the half-second coalescing (NovaLaunch.start), never the arbiter
        val tap = LaunchDebounce(NovaLaunch.WINDOW_MS)
        assertTrue(tap.allow(2_000_000))
    }

    @Test fun ownersCarIsUnchanged() {
        // Driftwood is the default home (Fisker's launcher hidden): every unasked Fisker home is answered, once each
        val a = HomeArbiter()
        var now = 0L
        repeat(10) {
            a.front(now, novaInFront = false)                          // the car left Park / started: Fisker's home
            assertEquals(HomeArbiter.Verdict.GO, a.autoRaise(now, HomeOwner.DRIFTWOOD, false))
            a.raised(now); a.front(now + 300, novaInFront = true)      // Driftwood stays
            now += 5 * 60_000L                                         // the next drive
        }
        assertFalse(a.quiet(now))
    }

    @Test fun homeOwnerOfTheResolvedPackage() {
        assertEquals(HomeOwner.DRIFTWOOD, HomeOwner.of(nova, nova))
        assertEquals(HomeOwner.FISKER, HomeOwner.of(fisker, nova))
        assertEquals(HomeOwner.CHOOSER, HomeOwner.of("android", nova))
        assertEquals(HomeOwner.OTHER, HomeOwner.of("com.example.launcher", nova))
        assertEquals(HomeOwner.UNKNOWN, HomeOwner.of(null, nova))
    }

    @Test fun theHomeHintShowsOnceWhenFiskerIsHome() {
        assertTrue(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.FISKER, shownBefore = false, tourShowing = false))
        assertTrue(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.CHOOSER, shownBefore = false, tourShowing = false))
        assertFalse(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.FISKER, shownBefore = true, tourShowing = false))
        assertFalse(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.FISKER, shownBefore = false, tourShowing = true))
        assertFalse(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.DRIFTWOOD, shownBefore = false, tourShowing = false))
        assertFalse(HomeArbiter.showHomeHint(icc = true, owner = HomeOwner.UNKNOWN, shownBefore = false, tourShowing = false))
        assertFalse(HomeArbiter.showHomeHint(icc = false, owner = HomeOwner.FISKER, shownBefore = false, tourShowing = false))
    }
}

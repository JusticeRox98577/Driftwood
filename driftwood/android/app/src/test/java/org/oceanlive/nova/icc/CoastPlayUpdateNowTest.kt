package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CoastPlayUpdateNow.Answer
import org.oceanlive.nova.icc.CoastPlayUpdateNow.Step
import org.oceanlive.nova.link.Gear as G
import org.oceanlive.nova.update.InstallPhase

class CoastPlayUpdateNowTest {
    private val follow = CoastPlayUpdateNow.Follower(before = 10, startedAt = 0)
    private fun show(phase: InstallPhase) = Step.Show(phase)

    @Test fun theCardFollowsCoastPlayToTheNewVersion() {
        assertEquals(show(InstallPhase.Checking), follow.next(Answer("checking"), 10, 1_000))
        assertEquals(show(InstallPhase.Downloading(5, 30)), follow.next(Answer("downloading", 5, 30), 10, 2_000))
        assertEquals(show(InstallPhase.Verifying), follow.next(Answer("verifying"), 10, 3_000))
        assertEquals(show(InstallPhase.WaitingForYou), follow.next(Answer("confirm"), 10, 4_000))
        assertEquals(show(InstallPhase.Installing), follow.next(Answer("installing"), 10, 5_000))
        // CoastPlay is being replaced: no answer, and no failure
        assertEquals(Step.Wait, follow.next(null, 10, 60_000))
        assertEquals(Step.Wait, follow.next(null, 0, 61_000))
        assertEquals(Step.Done(""), follow.next(null, 11, 62_000))
    }

    @Test fun theOtherEnds() {
        assertEquals(Step.Done("Up to date"), follow.next(Answer("up_to_date"), 10, 1))
        assertEquals(Step.Failed("No internet"), follow.next(Answer("failed", reason = "no internet"), 10, 1))
        assertEquals(Step.Failed("The update failed"), follow.next(Answer("failed"), 10, 1))
        // started again with the old version
        assertTrue(follow.next(Answer("idle"), 10, 1) is Step.Failed)
    }

    /** The install would end a running CarPlay or Android Auto session: asked for in Park only (an unknown gear standing still is fine). */
    @Test fun coastPlayIsAskedToUpdateInParkOnly() {
        fun out(g: G?, speed: Int?, reversing: Boolean = false) = org.oceanlive.nova.update.outOfPark(g, speed, reversing)
        for (g in listOf(G.D, G.R, G.N)) for (speed in listOf(0, null, 120)) assertTrue("$g", out(g, speed))
        for (g in listOf(G.P, G.UNKNOWN, null)) { assertTrue("$g moving", out(g, 120)); assertFalse("$g", out(g, 0)); assertFalse("$g", out(g, null)) }
        assertTrue(out(G.P, 0, reversing = true))                                 // the real gear behind the Demo car's P
        assertEquals(CoastPlayUpdateNow.IN_PARK, org.oceanlive.nova.update.InstallText.failedText(CoastPlayUpdateNow.IN_PARK))   // no "Failed:" before it
    }

    @Test fun aCoastPlayThatHangsIsGivenUpOn() {
        follow.next(Answer("downloading", 5, 30), 10, 0)
        assertEquals(Step.Wait, follow.next(null, 10, CoastPlayUpdateNow.GONE_MS - 1))
        assertTrue(follow.next(null, 10, CoastPlayUpdateNow.GONE_MS) is Step.Failed)
        val stuck = CoastPlayUpdateNow.Follower(10, 0)
        stuck.next(Answer("downloading", 5, 30), 10, 0)
        assertTrue(stuck.next(Answer("downloading", 6, 30), 10, CoastPlayUpdateNow.STALLED_MS - 1) is Step.Show)
        assertTrue(stuck.next(Answer("downloading", 6, 30), 10, CoastPlayUpdateNow.STALLED_MS) is Step.Show)
        assertTrue(stuck.next(Answer("downloading", 6, 30), 10, 2 * CoastPlayUpdateNow.STALLED_MS) is Step.Failed)
    }
}

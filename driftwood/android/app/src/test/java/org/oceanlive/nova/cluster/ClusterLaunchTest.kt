package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only a launch of the driver display still on its way holds another back (ClusterDisplay.PendingLaunch). */
class ClusterLaunchTest {
    @Test fun aSecondRefreshWhileTheLaunchIsOnItsWayWaits() {
        val p = ClusterDisplay.PendingLaunch(3_000)
        assertFalse(p.pending(2, 10_000))
        p.begin(2, 10_000)
        assertTrue(p.pending(2, 10_500))
        assertTrue(p.pending(2, 12_999))
        assertFalse(p.pending(2, 13_000))      // never arrived: the next refresh launches again
    }

    @Test fun theDisplayGoingAndComingBackLaunchesAgain() {
        val p = ClusterDisplay.PendingLaunch(3_000)
        p.begin(2, 10_000)
        p.clear()                               // closeOnCluster: the display was removed
        assertFalse(p.pending(2, 10_400))       // added again moments later: shown
    }

    @Test fun arrivedOrAnotherDisplayIsNotHeldBack() {
        val p = ClusterDisplay.PendingLaunch(3_000)
        p.begin(2, 10_000)
        assertFalse(p.pending(3, 10_100))       // moved to another display
        p.clear()                               // ClusterActivity.onCreate ran
        assertFalse(p.pending(2, 10_200))
    }

    @Test fun aClockGoingBackDoesNotBlock() {
        val p = ClusterDisplay.PendingLaunch(3_000)
        p.begin(2, 1_000_000)
        assertFalse(p.pending(2, 5))
    }

    @Test fun aDisplayThatNeverTakesTheClusterIsLeftAlone() {
        val p = ClusterDisplay.PendingLaunch(3_000)
        p.begin(2, 0); val first = p.lookAfterMs()!!
        p.begin(2, 5_000); assertTrue(p.lookAfterMs()!! > first)
        p.begin(2, 20_000); assertNull(p.lookAfterMs())
        p.fresh()                               // a display changed: tried again
        p.begin(2, 60_000); assertEquals(first, p.lookAfterMs())
    }
}

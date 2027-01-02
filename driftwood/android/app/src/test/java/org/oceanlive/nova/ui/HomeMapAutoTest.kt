package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.oceanlive.nova.ui.HomeMapAuto.Step.CLOSE
import org.oceanlive.nova.ui.HomeMapAuto.Step.NOTHING
import org.oceanlive.nova.ui.HomeMapAuto.Step.OPEN

class HomeMapAutoTest {
    private val auto = HomeMapAuto()
    private var window = false
    private var had = false

    /** One look, and what it asks for is done. */
    private fun look(session: Int?, parked: Boolean = true, ready: Boolean = true): HomeMapAuto.Step {
        val step = auto.step(session, had, window, parked, ready)
        had = window
        if (step == OPEN) window = true else if (step == CLOSE) window = false
        return step
    }

    @Test fun aSessionHasTheMapsPlaceAndGivesItBack() {
        assertEquals(NOTHING, look(null))
        assertEquals(OPEN, look(1)); assertEquals(NOTHING, look(1))
        assertEquals(CLOSE, look(null)); assertEquals(NOTHING, look(null))
        assertEquals(OPEN, look(2))
    }

    @Test fun itWaitsForHome() {
        assertEquals(NOTHING, look(1, ready = false)); assertEquals(OPEN, look(1))
        assertEquals("the map comes back wherever Driftwood is", CLOSE, look(null, ready = false))
    }

    /** parked: false while driving, in Reverse and over a camera ([OreoPanel.parked]). */
    @Test fun nothingMovesOutOfPark() {
        assertEquals(NOTHING, look(1, parked = false)); assertEquals(OPEN, look(1))
        assertEquals(NOTHING, look(null, parked = false)); assertEquals(NOTHING, look(null, parked = false))
        assertEquals(CLOSE, look(null))
    }

    @Test fun closedByHandStaysClosedInThatSession() {
        look(1); look(1)
        window = false
        assertEquals(NOTHING, look(1)); assertEquals(NOTHING, look(1, parked = false)); assertEquals(NOTHING, look(1))
        assertEquals(NOTHING, look(null)); assertEquals(OPEN, look(2))
    }

    /** Both apps started again: Home waited behind CoastPlay for a player that no longer ran. */
    @Test fun aWindowWhosePlayerStoppedIsOpenedAgainOnce() {
        look(1); look(1)
        auto.lost(); window = false
        assertEquals(OPEN, look(1)); assertEquals(NOTHING, look(1))
        window = false
        assertEquals("closed by hand after that", NOTHING, look(1))
    }

    @Test fun aLostWindowOfAnEndedSessionSaysNothingAboutTheNext() {
        look(1); look(1)
        auto.lost(); window = false
        assertEquals(NOTHING, look(null)); assertEquals(OPEN, look(2)); assertEquals(NOTHING, look(2))
        window = false
        assertEquals(NOTHING, look(2))
    }

    /** The next session began before Driftwood looked again: its number says so. */
    @Test fun aSessionMissedInBetweenIsANewOne() {
        look(1); look(1); window = false; look(1)
        assertEquals(OPEN, look(2))
    }

    @Test fun openedAgainByHandItStillGivesTheMapBack() {
        look(1); look(1); window = false; look(1)
        window = true
        assertEquals(NOTHING, look(1)); assertEquals(CLOSE, look(null))
    }

    @Test fun aWindowThatWentWhileDrivingComesBackInPark() {
        look(1); look(1)
        window = false
        assertEquals(NOTHING, look(1, parked = false)); assertEquals(OPEN, look(1))
    }

    /** The floating Driftwood never has the window itself: it asks each time it is on Home in Park, until one is closed by hand. */
    @Test fun theFloatingDriftwoodHandsOver() {
        fun floating(session: Int?, parked: Boolean = true) = auto.step(session, had = false, window = false, parked = parked, ready = true)
        assertEquals(NOTHING, floating(null)); assertEquals(OPEN, floating(1))
        assertEquals("the screen under it opened it", NOTHING, look(1).also { window = true }.let { look(1) })
        assertEquals(NOTHING, floating(1, parked = false)); assertEquals("parked again", OPEN, floating(1))
        window = true; look(1); window = false; look(1)
        assertEquals("closed by hand", NOTHING, floating(1)); assertEquals(OPEN, floating(2))
    }

    @Test fun oneOpenedWithoutASessionIsLeftAlone() {
        look(null)
        window = true
        assertEquals(NOTHING, look(null)); assertEquals(NOTHING, look(null))
    }

    @Test fun theMapIsThereWhenAutomaticIsChosenWithoutASession() {
        window = true; had = true
        assertEquals(CLOSE, look(null))
    }

    /** Hidden while driving it stays hidden in Park too, until the next phone. */
    @Test fun hiddenOnTheRoadStaysHiddenInPark() {
        val a = HomeMapAuto()
        assertEquals(HomeMapAuto.Step.NOTHING, a.step(1, had = true, window = true, parked = false, ready = false))
        assertEquals(HomeMapAuto.Step.NOTHING, a.step(1, had = true, window = false, parked = false, ready = false, hidden = true))
        assertEquals(HomeMapAuto.Step.NOTHING, a.step(1, had = false, window = false, parked = true, ready = true, hidden = true))
        assertEquals(HomeMapAuto.Step.OPEN, a.step(2, had = false, window = false, parked = true, ready = true, hidden = true))
    }
}

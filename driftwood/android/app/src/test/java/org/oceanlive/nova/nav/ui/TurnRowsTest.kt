package org.oceanlive.nova.nav.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnRowsTest {
    @Test fun fromTheNextTurnAtMostMax() {
        assertEquals(listOf(1, 2, 3, 4), turnRows(10, null, 4))
        assertEquals(listOf(3, 4, 5, 6), turnRows(10, 3, 4))
        assertEquals(listOf(8, 9), turnRows(10, 8, 40))
    }

    @Test fun afterTheLastTurnOnlyTheArrival() {
        assertEquals(listOf(9), turnRows(10, -1, 4))
        assertEquals(emptyList<Int>(), turnRows(1, -1, 4))
    }

    @Test fun widePanelSkipsTheManeuverTheTurnCardShows() {
        assertEquals(listOf(4, 5, 6), turnRows(10, 3, 3, skipNext = true))
        assertEquals(listOf(9), turnRows(10, 8, 40, skipNext = true))
        assertEquals(emptyList<Int>(), turnRows(10, 9, 3, skipNext = true))
        assertEquals(emptyList<Int>(), turnRows(10, -1, 3, skipNext = true))
        // no fix yet: the card waits for GPS, so the list starts at the first maneuver
        assertEquals(listOf(1, 2, 3), turnRows(10, null, 3, skipNext = true))
    }
}

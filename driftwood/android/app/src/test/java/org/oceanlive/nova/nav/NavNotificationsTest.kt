package org.oceanlive.nova.nav

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which Google Maps and Waze notifications count as guidance (while one does, Driftwood's own voice is quiet). */
class NavNotificationsTest {
    private val maps = "com.google.android.apps.maps"
    private val waze = "com.waze"

    @After fun clear() = NavNotifications.disconnected()

    @Test fun aTipThatCanBeSwipedAwayIsNotGuidance() {
        NavNotifications.posted("a", maps, "Take a photo of Joe's Diner", "Help others decide", null, ongoing = false)
        NavNotifications.posted("b", waze, "Time to head to work", null, null, ongoing = false)
        assertFalse(NavNotifications.externalActive)
        assertNull(NavNotifications.maneuver.value)
    }

    @Test fun ongoingGuidanceShowsAndEndsWithItsNotification() {
        NavNotifications.posted("a", maps, "350 ft", "Turn right onto Main St", null, ongoing = true)
        assertTrue(NavNotifications.externalActive)
        assertEquals(Turn.RIGHT, NavNotifications.maneuver.value!!.turn)
        NavNotifications.posted("b", maps, "Location sharing is on", "Tap to manage", null, ongoing = true)   // another one
        assertTrue(NavNotifications.externalActive)
        NavNotifications.removed("a")
        assertFalse(NavNotifications.externalActive)
    }

    @Test fun guidanceThatTurnsIntoSomethingElseEnds() {
        NavNotifications.posted("a", maps, "350 ft", "Turn right onto Main St", null, ongoing = true)
        NavNotifications.posted("a", maps, "Location sharing is on", "Tap to manage", null, ongoing = true)
        assertFalse(NavNotifications.externalActive)
        assertNull(NavNotifications.maneuver.value)
        NavNotifications.posted("a", maps, "350 ft", "Turn right onto Main St", null, ongoing = true)
        NavNotifications.posted("a", maps, "350 ft", "Turn right onto Main St", null, ongoing = false)
        assertFalse(NavNotifications.externalActive)
    }
}

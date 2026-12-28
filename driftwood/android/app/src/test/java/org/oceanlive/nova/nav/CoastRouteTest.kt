package org.oceanlive.nova.nav

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CoastRouteTest {
    private val sample = mapOf<String, Any>(
        "com.coastplay.route.version" to 1,
        "com.coastplay.route.state" to "active",
        "com.coastplay.route.destination" to "Example Park",
        "com.coastplay.route.current_road" to "Sample Ave",
        "com.coastplay.route.remaining_m" to 18400L,
        "com.coastplay.route.remaining_s" to 1260L,
        "com.coastplay.route.arrival_kind" to "stop",
    )

    private fun read(values: Map<String, Any> = sample) = CoastRoute.read("navigation", values::get)
    @After fun clear() = NavNotifications.disconnected()

    @Test fun betaFieldsAndStopEstimate() {
        val route = requireNotNull(read())
        assertEquals(CoastRoute("Example Park", "Sample Ave", 18400L, 1260L, true, false), route)
        assertEquals(72.0, route.arrivalPercent(80.0, 184.0)!!, .0001)
        assertTrue(route.arrivalPercent(80.0, 10.0)!! < 0)
        assertNull(route.arrivalPercent(null, 184.0))
        assertNull(route.arrivalPercent(80.0, 0.0))
        assertNull(route.arrivalPercent(80.0, Double.NaN))
    }

    @Test fun missingFieldsReplaceOldValuesAndZeroIsValid() {
        NavNotifications.coastPosted("a", read())
        val sparse = mapOf("com.coastplay.route.version" to 1, "com.coastplay.route.state" to "active")
        NavNotifications.coastPosted("a", read(sparse))
        val route = requireNotNull(NavNotifications.coastRoute)
        assertEquals(CoastRoute(null, null, null, null, false, false), route)
        assertNull(route.arrivalPercent(80.0, 184.0))
        assertEquals(80.0, read(sparse + ("com.coastplay.route.remaining_m" to 0L))!!.arrivalPercent(80.0, 184.0)!!, 0.0)
    }

    @Test fun invalidOrUnsupportedFieldsAreIgnored() {
        assertNull(CoastRoute.read("service", sample::get))
        assertNull(read(sample + ("com.coastplay.route.version" to 2)))
        assertNull(read(sample - "com.coastplay.route.state"))
        assertNull(read(sample + ("com.coastplay.route.remaining_m" to "18400"))!!.remainingMeters)
        assertNull(read(sample + ("com.coastplay.route.remaining_s" to -1L))!!.remainingSeconds)
    }

    @Test fun reroutingAndArrival() {
        val recalculating = read(sample + ("com.coastplay.route.state" to "recalculating"))!!
        assertNull(recalculating.arrivalPercent(80.0, 184.0))
        NavNotifications.coastPosted("a", recalculating)
        NavNotifications.coastPosted("a", read(sample + ("com.coastplay.route.state" to "arrived")))
        assertNull(NavNotifications.coastRoute)
    }

    @Test fun onlyMatchingRemovalClearsRouteAndTurnsStayIndependent() {
        NavNotifications.posted("maps", "com.google.android.apps.maps", "350 ft", "Turn right onto Main St", null, true)
        NavNotifications.coastPosted("a", read())
        NavNotifications.coastPosted("b", read())
        NavNotifications.coastPosted("connection", null)
        NavNotifications.removed("a")
        assertEquals(read(), NavNotifications.coastRoute)
        NavNotifications.removed("b")
        assertNull(NavNotifications.coastRoute)
        assertEquals(Turn.RIGHT, NavNotifications.maneuver.value?.turn)
        NavNotifications.coastPosted("b", read())
        NavNotifications.disconnected()
        assertNull(NavNotifications.coastRoute)
    }
    @Test fun etaIsAnchoredToTheNotification() {
        val route = CoastRoute(null, null, null, 60, false, false, 1000L)
        org.junit.Assert.assertEquals(61000L, route.etaMs()!!)
        org.junit.Assert.assertNull(route.copy(postedAtMs = null).etaMs())
        org.junit.Assert.assertNull(route.copy(remainingSeconds = Long.MAX_VALUE).etaMs())
    }
}

package org.oceanlive.nova.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsStatusTest {
    private fun c(fine: Boolean = true, coarse: Boolean = true, gps: Boolean = true, fix: Boolean = false) =
        GpsStatus.classify(fine, coarse, gps, fix)

    @Test fun noPermissionComesFirst() {
        assertEquals(GpsState.NO_PERMISSION, c(fine = false, coarse = false))
        assertEquals(GpsState.NO_PERMISSION, c(fine = false, coarse = false, gps = false))
        // even a position seeded earlier doesn't hide that updates are refused
        assertEquals(GpsState.NO_PERMISSION, c(fine = false, coarse = false, fix = true))
    }

    @Test fun eitherPermissionIsEnough() {
        assertEquals(GpsState.NO_FIX_YET, c(fine = true, coarse = false))
        assertEquals(GpsState.NO_FIX_YET, c(fine = false, coarse = true))
    }

    @Test fun locationOffWhenGpsProviderDisabledAndNoFix() {
        assertEquals(GpsState.LOCATION_OFF, c(gps = false))
        // a position (e.g. from the network provider) is still a position
        assertEquals(GpsState.OK, c(gps = false, fix = true))
    }

    @Test fun locationOffOnlyWhenNoProviderGivesFixes() {
        // GPS off (or no GPS provider at all) but the network provider on: "battery saving" mode still gives fixes
        assertTrue(GpsStatus.locationOn(gpsOn = false, networkOn = true))
        assertEquals(GpsState.NO_FIX_YET, c(gps = GpsStatus.locationOn(gpsOn = false, networkOn = true)))
        assertTrue(GpsStatus.locationOn(gpsOn = true, networkOn = false))
        assertFalse(GpsStatus.locationOn(gpsOn = false, networkOn = false))
        assertEquals(GpsState.LOCATION_OFF, c(gps = GpsStatus.locationOn(gpsOn = false, networkOn = false)))
    }

    @Test fun okWithAFixElseWaiting() {
        assertEquals(GpsState.OK, c(fix = true))
        assertEquals(GpsState.NO_FIX_YET, c())
    }

    @Test fun messagesAndButtons() {
        assertEquals("Driftwood doesn't have location access.", GpsStatus.message(GpsState.NO_PERMISSION))
        assertEquals("Allow location", GpsStatus.action(GpsState.NO_PERMISSION))
        assertEquals("Location is turned off.", GpsStatus.message(GpsState.LOCATION_OFF))
        assertNotNull(GpsStatus.action(GpsState.LOCATION_OFF))
        assertNotNull(GpsStatus.message(GpsState.NO_FIX_YET))
        assertNull(GpsStatus.message(GpsState.OK))
        assertNull(GpsStatus.action(GpsState.OK))
        assertEquals("Getting a GPS fix… 12 s", GpsStatus.waitingLine(12_400))
        assertEquals("Getting a GPS fix… 0 s", GpsStatus.waitingLine(-5))
    }

    private val min = 60_000L

    @Test fun lastKnownTakesTheFreshest() {
        val gps = GpsStatus.LastKnown("gps", 10 * min, 5f)
        val net = GpsStatus.LastKnown("network", 2 * min, 800f)
        assertEquals(net, GpsStatus.pickLastKnown(listOf(gps, net)))
    }

    @Test fun lastKnownWithinTheSameMinutePrefersAccuracy() {
        val gps = GpsStatus.LastKnown("gps", 50_000, 6f)
        val net = GpsStatus.LastKnown("network", 10_000, 900f)
        val passive = GpsStatus.LastKnown("passive", 20_000, null)
        assertEquals(gps, GpsStatus.pickLastKnown(listOf(net, passive, gps)))
    }

    @Test fun lastKnownRefusesOldUnknownAndFutureAges() {
        assertNull(GpsStatus.pickLastKnown(listOf(GpsStatus.LastKnown("gps", 31 * min, 5f))))
        assertNull(GpsStatus.pickLastKnown(listOf(GpsStatus.LastKnown("gps", null, 5f))))
        assertNull(GpsStatus.pickLastKnown(listOf(GpsStatus.LastKnown("gps", -1_000, 5f))))
        assertNull(GpsStatus.pickLastKnown(emptyList()))
        val edge = GpsStatus.LastKnown("passive", 30 * min, null)
        assertEquals(edge, GpsStatus.pickLastKnown(listOf(edge, GpsStatus.LastKnown("gps", 40 * min, 3f))))
        // a tighter limit
        assertNull(GpsStatus.pickLastKnown(listOf(GpsStatus.LastKnown("gps", 5 * min, 3f)), maxAgeMs = 4 * min))
    }

    @Test fun theFreshestPositionWins() {
        // Navigate's own last fix is 20 min old, the live map's a minute, Android's last known 5 min
        assertEquals(1, GpsStatus.freshestOf(listOf(20 * min, 1 * min, 5 * min)))
        assertEquals(2, GpsStatus.freshestOf(listOf(null, -1_000L, 5 * min)))        // unknown or impossible ages last
        assertEquals(0, GpsStatus.freshestOf(listOf(null)))
        assertNull(GpsStatus.freshestOf(emptyList()))
    }

    @Test fun aNetworkGuessDoesNotReplaceAGpsFixOfTheSameSeconds() {
        // the network's position is a second newer than the GPS's: the GPS one is where the car is
        assertEquals(0, GpsStatus.freshestOf(listOf(2_000L, 1_000L), listOf(true, false)))
        assertEquals(2, GpsStatus.freshestOf(listOf(9_000L, 1_000L, 3_000L), listOf(true, false, true)))
        // the GPS has been quiet for 10 s and more: the network's
        assertEquals(1, GpsStatus.freshestOf(listOf(11_000L, 1_000L), listOf(true, false)))
        assertEquals(1, GpsStatus.freshestOf(listOf(null, 1_000L), listOf(true, false)))
        // a GPS fix that is the newest wins anyway
        assertEquals(1, GpsStatus.freshestOf(listOf(5_000L, 1_000L), listOf(false, true)))
    }

    @Test fun aRouteStartsAtAFixOfJustNow() {
        assertTrue(GpsStatus.startNow(1_000L, 0L))
        // half a minute old (Driftwood wasn't on screen): the GPS gets 2 s to give a newer one, then this one is used
        assertFalse(GpsStatus.startNow(30_000L, 0L))
        assertFalse(GpsStatus.startNow(30_000L, 1_500L))
        assertTrue(GpsStatus.startNow(30_000L, 2_000L))
        // too old, or no telling how old: never without being marked approximate
        assertFalse(GpsStatus.startNow(GpsStatus.FRESH_MS + 1, 60_000L))
        assertFalse(GpsStatus.startNow(null, 60_000L))
    }

    @Test fun networkFixesWaitTenSecondsAfterGpsByTheBootClock() {
        val s = 1_000_000_000L
        assertTrue(NavLocation.gpsFresh(100 * s, 105 * s))
        assertFalse(NavLocation.gpsFresh(100 * s, 110 * s))
    }

    @Test fun approximateStart() {
        assertFalse(GpsStatus.isApproximate(0))
        assertFalse(GpsStatus.isApproximate(GpsStatus.FRESH_MS))
        assertTrue(GpsStatus.isApproximate(GpsStatus.FRESH_MS + 1))
        assertTrue(GpsStatus.isApproximate(null))
        assertTrue(GpsStatus.isApproximate(-1))
    }

    @Test fun waitsAboutFortyFiveSeconds() {
        assertEquals(45_000L, GpsStatus.FIX_WAIT_MS)
        assertEquals(30 * min, GpsStatus.LAST_KNOWN_MAX_AGE_MS)
    }
}

class ChargersNoLocationLineTest {
    @Test fun saysWhyThereIsNoPosition() {
        assertTrue(org.oceanlive.nova.ui.noLocationLine(GpsState.NO_PERMISSION).startsWith("Driftwood doesn't have location access."))
        assertTrue(org.oceanlive.nova.ui.noLocationLine(GpsState.LOCATION_OFF).startsWith("Location is turned off."))
        assertTrue(org.oceanlive.nova.ui.noLocationLine(GpsState.NO_FIX_YET).startsWith("No location yet."))
    }
}

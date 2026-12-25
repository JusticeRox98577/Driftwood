package org.oceanlive.nova.nav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.guide.NavRoute

/** The search for charging stops: why it looks, and that it always ends with a result or a plain word. */
class StopsSearchTest {
    private val o = RouteOption(OptionKind.FASTEST, NavRoute(doubleArrayOf(47.0, 47.1), doubleArrayOf(-117.0, -117.0), doubleArrayOf(0.0, 11_000.0),
        emptyList(), DoubleArray(0), emptyList(), 11.0, 10.0, null, "", ""), null, NavApi.PROFILE_FASTEST, arrivalPct = 17.0, needsCharging = true)

    @Test fun theLineSaysWhy() {
        assertEquals("You would arrive close to your 15% reserve. Looking for charging stops…", NavEnergy.findingText(o, 15.0))
        assertEquals("You would arrive close to your 15% reserve. Looking for charging stops…", NavEnergy.findingText(o.copy(arrivalPct = 23.0), 15.0))
        assertEquals("You would arrive below your 15% reserve. Looking for charging stops…", NavEnergy.findingText(o.copy(arrivalPct = 4.0), 15.0))
    }

    private fun ends(limitMs: Long = 5_000, find: suspend () -> RouteOption) = runBlocking { NavEnergy.stopsOrWord(o, limitMs, find) }.also {
        assertFalse(it.needsCharging)
        for (w in listOf("Unable", "host", "Exception", "—")) assertFalse("${it.stopsNote}", w in it.stopsNote.orEmpty())
    }

    @Test fun itAlwaysEndsWithAWord() {
        val offline = ends { throw java.net.UnknownHostException("Unable to resolve host") }
        assertEquals("Couldn't plan charging stops: no connection to the map service.", offline.stopsNote); assertEquals(NavEnergy.CHARGING_NEEDED, offline.warning)
        assertEquals("Couldn't plan charging stops: No route found to there.", ends { throw NavApi.NavError("No route found to there.") }.stopsNote)
        assertEquals("Couldn't plan charging stops: something went wrong.", ends { error("x") }.stopsNote)
        assertEquals("nothing ever comes", NavEnergy.STOPS_TOO_SLOW, ends(50) { CompletableDeferred<RouteOption>().await() }.stopsNote)
        // a request inside that ran out of time comes as a cancellation: it isn't ours
        assertEquals(NavEnergy.STOPS_TOO_SLOW, ends { withTimeout(10) { delay(5_000) }; o }.stopsNote)
        assertEquals(NavEnergy.CHARGING_NEEDED, ends { o }.warning)
        val good = o.copy(needsCharging = false, stopsNote = NavEnergy.NO_STOP_NEEDED)
        assertEquals(good, ends { good })
    }

    @Test fun aNewTripStillStopsTheSearch() = runBlocking {
        var ended: RouteOption? = null
        val job = launch { ended = NavEnergy.stopsOrWord(o) { CompletableDeferred<RouteOption>().await() } }
        delay(50); job.cancel(); job.join()
        assertTrue(job.isCancelled && ended == null)
    }
}

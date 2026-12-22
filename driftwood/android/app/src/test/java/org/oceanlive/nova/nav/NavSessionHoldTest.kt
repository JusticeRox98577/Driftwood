package org.oceanlive.nova.nav

import android.content.Context
import android.content.ContextWrapper
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.nav.guide.Fix
import org.oceanlive.nova.nav.guide.NavRoute
import org.oceanlive.nova.nav.guide.TestRoutes
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * A trip holds the GPS once, however often it is started or ended, and changes hands cleanly. (Paparazzi: only for an
 * Android context on the PC.)
 */
class NavSessionHoldTest {
    @get:Rule val paparazzi = Paparazzi()

    /** No location service on the PC: the holds are counted, no GPS is started. */
    private val c: Context by lazy {
        object : ContextWrapper(paparazzi.context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = if (name == LOCATION_SERVICE) null else super.getSystemService(name)
        }
    }

    private fun holds(who: String): Int {
        val f = NavLocation::class.java.getDeclaredField("users").apply { isAccessible = true }
        return synchronized(NavLocation) { (f.get(NavLocation) as Map<*, *>)[who] as Int? ?: 0 }
    }

    /** (muted: no voice on the PC) */
    private fun preview(name: String = "Oak Avenue"): NavRoute {
        val r = TestRoutes.lShape()
        NavSession.setForPreview(NavUi(phase = NavPhase.PREVIEW, route = r, routeRev = 1, muted = true,
            destination = NavPlace(name, "", r.lat.last(), r.lon.last()),
            options = listOf(RouteOption(OptionKind.FASTEST, r, null, NavApi.PROFILE_FASTEST))))
        return r
    }

    private fun field(name: String) = NavSession::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** A private class of NavSession, made with [args]. */
    private fun make(name: String, vararg args: Any?): Any =
        Class.forName(NavSession::class.java.name + "$" + name).declaredConstructors.first { it.parameterCount == args.size }
            .apply { isAccessible = true }.newInstance(*args)

    /** The engine of the trip just started (it runs on its own thread: waits until that trip is installed there). */
    private fun engine(): Any {
        val until = System.nanoTime() + 10_000_000_000L
        while (field("engineTrip").getLong(NavSession) != field("clusterTrip").getLong(NavSession)) {
            assertTrue("the trip never reached the engine", System.nanoTime() < until); Thread.sleep(5)
        }
        return field("guidance").get(NavSession)!!
    }

    @After fun clean() { NavSession.end(c); NavSession.setForPreview(NavUi()) }

    @Test fun startedFromTwoSidesAtOnceHoldsOnce() {
        val errors = ConcurrentLinkedQueue<Throwable>()
        repeat(50) {
            preview()
            // the Start button and the end of the voice countdown at the same moment
            val go = CountDownLatch(1)
            val both = List(2) { thread { go.await(); try { NavSession.start(c) } catch (e: Throwable) { errors.add(e) } } }
            go.countDown(); both.forEach { t -> t.join() }
            assertEquals(emptyList<Throwable>(), errors.toList())
            assertEquals(NavPhase.GUIDING, NavSession.ui.value.phase)
            assertEquals(1, holds("trip"))
            NavSession.end(c)
            assertEquals(NavPhase.IDLE, NavSession.ui.value.phase)
            assertEquals(0, holds("trip"))
        }
    }

    @Test fun aTripStartedOverAnArrivedOneIsReleasedByOneEnd() {
        preview(); NavSession.start(c)
        preview(); NavSession.start(c)          // the new preview lands while the old trip still holds the GPS
        assertEquals(1, holds("trip"))
        NavSession.end(c); NavSession.end(c)
        assertEquals(0, holds("trip"))
    }

    @Test fun undoPutsTheOldTripBackAtOnceOnItsOwnRoute() {
        val old = preview("Work"); NavSession.start(c)
        val oldEngine = engine()
        val running = NavSession::class.java.getDeclaredMethod("runningTrip").apply { isAccessible = true }.invoke(NavSession)
        // a trip from the phone takes over
        NavSession.end(c, quiet = true, handOver = true)
        preview("Beach"); NavSession.start(c)
        assertNotSame(oldEngine, engine())
        val ref = make("PhoneRef", "trip1", "trip1.2")
        field("phoneRef").set(NavSession, ref)
        field("undo").set(NavSession, make("Undo", ref, running))

        NavSession.undoPhoneTrip(c)
        val u = NavSession.ui.value
        assertEquals(NavPhase.GUIDING, u.phase)              // at once: nothing is planned, so no connection is needed
        assertEquals("Work", u.destination?.name)
        assertSame(old, u.route)
        assertNull(u.phoneTripId); assertNull(NavSession.runningPhoneEtag())
        assertEquals(1, holds("trip"))
        assertSame(oldEngine, engine())
        NavSession.end(c)
        assertEquals(0, holds("trip"))
    }

    @Test fun aLateFixDoesNotRerouteOverTheNextPreview() {
        val first = preview("Work"); NavSession.start(c)
        engine()
        val trip = field("clusterTrip").getLong(NavSession)
        val next = preview("Beach")                          // the trip has made way; a fix of it is still being worked on
        assertNotSame(first, next)
        NavSession::class.java.getDeclaredMethod("reroute", Context::class.java, Fix::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(NavSession, c, Fix(47.0, 8.0, 5.0, null, 15.0, Long.MAX_VALUE / 4), trip)
        assertNull(field("rerouteJob").get(NavSession))
        val u = NavSession.ui.value
        assertFalse(u.rerouting); assertNull(u.notice)
        assertSame(next, u.route)
    }
}

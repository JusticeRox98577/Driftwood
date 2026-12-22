package org.oceanlive.nova.nav

import android.content.Context
import android.content.ContextWrapper
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.nav.guide.TestRoutes
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** A trip holds the GPS once, however often it is started or ended. (Paparazzi: only for an Android context on the PC.) */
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

    private fun preview() {
        val r = TestRoutes.lShape()
        NavSession.setForPreview(NavUi(phase = NavPhase.PREVIEW, route = r, routeRev = 1,
            destination = NavPlace("Oak Avenue", "", r.lat.last(), r.lon.last()),
            options = listOf(RouteOption(OptionKind.FASTEST, r, null, NavApi.PROFILE_FASTEST))))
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
}

package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Frame
import org.oceanlive.nova.link.FrameReader
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.nav.NavParse
import org.oceanlive.nova.nav.Turn

/** The driver display's heartbeat on the Nova link, choosing the display, and reading navigation notifications. */
class ClusterLinkTest {
    private class Wire {
        val frames = ArrayList<Frame.Decoded>()
        private val reader = FrameReader { frames += it }
        fun send(b: ByteArray) = reader.push(b, b.size)
        fun cluster() = frames.filter { it.type == Msg.CLUSTER_HEARTBEAT }
    }

    @Test fun noClusterHeartbeatUnlessWanted() {
        val w = Wire()
        val s = Session(w::send, "test")
        for (t in 0L..1000L step 10) s.tick(t)
        assertTrue(w.cluster().isEmpty())
        assertTrue(w.frames.any { it.type == Msg.HEARTBEAT })
    }

    @Test fun aliveWhileTheUiDraws() {
        val w = Wire()
        val s = Session(w::send, "test")
        s.clusterWanted = true
        for (t in 0L..1000L step 10) { s.clusterFrameAt = t - 16; s.tick(t) }
        val beats = w.cluster()
        assertTrue("about one every 100 ms", beats.size in 10..11)
        assertTrue(beats.all { it.payload.size == 5 && it.payload[4].toInt() == 1 })
    }

    @Test fun notAliveOnceTheUiStopsDrawing() {
        val w = Wire()
        val s = Session(w::send, "test")
        s.clusterWanted = true
        s.clusterFrameAt = 0
        for (t in 0L..2000L step 10) s.tick(t)   // the UI hung at t = 0
        val alive = w.cluster().map { it.payload[4].toInt() }
        assertEquals(1, alive.first())
        assertEquals(0, alive.last())
        assertTrue(s.clusterAlive(300))
        assertTrue(!s.clusterAlive(Session.CLUSTER_STALE_MS + 1))
    }

    @Test fun switchingOffSendsOneLastNotAlive() {
        val w = Wire()
        val s = Session(w::send, "test")
        s.clusterWanted = true
        for (t in 0L..500L step 10) { s.clusterFrameAt = t; s.tick(t) }
        s.clusterWanted = false
        for (t in 510L..2000L step 10) { s.clusterFrameAt = t; s.tick(t) }
        val after = w.cluster().map { it.payload[4].toInt() }
        assertEquals(0, after.last())
        assertEquals(1, after.count { it == 0 })   // and then silence
    }

    @Test fun picksThePhysicalSecondDisplay() {
        fun d(id: Int, name: String, w: Int, h: Int, default: Boolean = false, private: Boolean = false) =
            ClusterDisplay.Info(id, name, default, private, w, h)
        val main = d(0, "Built-in Screen", 1920, 1080, default = true)
        assertNull(ClusterDisplay.pick(listOf(main)))
        val dsi = d(2, "DSI-1", 1920, 720)
        assertEquals(dsi, ClusterDisplay.pick(listOf(main, dsi)))
        // never a casting target or another app's virtual display
        assertNull(ClusterDisplay.pick(listOf(main, d(3, "Wifi display", 1920, 1080), d(4, "Virtual display", 1280, 480),
            d(5, "Overlay #1", 1280, 480), d(6, "Private", 1280, 480, private = true))))
        assertEquals(dsi, ClusterDisplay.pick(listOf(main, d(3, "Wifi display", 1920, 1080), dsi)))
    }

    @Test fun readsGoogleMapsGuidance() {
        val m = NavParse.parse("com.google.android.apps.maps", "350 ft", "Turn right onto Main St", null)!!
        assertEquals(Turn.RIGHT, m.turn)
        assertEquals("350 ft", m.distance)
        assertEquals("Main St", m.street)
        assertEquals("Google Maps", m.app)
        val slight = NavParse.parse("com.google.android.apps.maps", "0.3 mi", "Slight left toward I-5 N", "12 min · 4.1 mi")!!
        assertEquals(Turn.SLIGHT_LEFT, slight.turn)
        assertEquals("I-5 N", slight.street)
    }

    @Test fun readsWazeGuidance() {
        val m = NavParse.parse("com.waze", "Exit right to Ocean Ave", "200 m", null)!!
        assertEquals(Turn.EXIT_RIGHT, m.turn)
        assertEquals("200 m", m.distance)
        assertEquals("Ocean Ave", m.street)
        assertEquals(Turn.ROUNDABOUT, NavParse.parse("com.waze", "At the roundabout, take the 2nd exit", "1.2 km", null)!!.turn)
        assertEquals(Turn.ARRIVE, NavParse.parse("com.waze", "You have arrived at your destination", null, null)!!.turn)
    }

    @Test fun ignoresOtherNotifications() {
        assertNull(NavParse.parse("com.whatsapp", "350 ft", "Turn right", null))
        assertNull(NavParse.parse("com.google.android.apps.maps", "Location sharing is on", "Tap to manage", null))
        assertNull(NavParse.parse("com.google.android.apps.maps", null, null, null))
    }
}

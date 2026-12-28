package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Frame
import org.oceanlive.nova.link.FrameReader
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.nav.NavParse
import org.oceanlive.nova.nav.Turn
import java.io.File

/** The driver display's heartbeat on the Nova link, choosing the display, and reading navigation notifications. */
class ClusterLinkTest {
    private class Wire {
        val frames = ArrayList<Frame.Decoded>()
        private val reader = FrameReader { frames += it }
        fun send(b: ByteArray) = reader.push(b, b.size)
        fun cluster() = frames.filter { it.type == Msg.CLUSTER_HEARTBEAT }
    }

    /** Its second screens are the climate bar (defrost) and an output nobody sees: Driftwood covered the bar in white. */
    @Test fun theOceansOwnComputerNeverGetsADriverDisplayOfOurs() {
        assertEquals(listOf(org.oceanlive.nova.Platform.NOVA_HW, org.oceanlive.nova.Platform.AI_BOX),
            org.oceanlive.nova.Platform.entries.filter(ClusterDisplay::possible))
        // every way in asks: the display watcher, the settings page and the activity itself
        fun src(p: String) = listOf("src/main/java/org/oceanlive/nova/$p", "app/src/main/java/org/oceanlive/nova/$p").map(::File).first { it.exists() }.readText()
        val display = src("cluster/ClusterDisplay.kt")
        assertEquals(2, Regex(Regex.escape("if (!possible(Platform.get(")).findAll(display).count())
        assertTrue(display.substringAfter("private fun match(context: Context) {").trimStart().startsWith("if (!possible(Platform.get(context))) return"))
        assertTrue("!ClusterDisplay.possible(" in src("cluster/ClusterActivity.kt").substringBefore("setContent {"))
        assertTrue("if (icc) IccDriverDisplaySettings(prefs, dev)" in src("ui/SettingsScreen.kt"))
        // its page still has the way to allow reading Maps' and Waze's directions
        val icc = src("ui/ClusterSettings.kt").substringAfter("fun IccDriverDisplaySettings(").substringBefore("\n}\n")
        assertTrue("NavAccessRow(" in icc)
    }

    @Test fun noClusterHeartbeatUnlessWanted() {
        val w = Wire()
        val s = Session(w::send, "test")
        for (t in 0L..1000L step 10) s.tick(t)
        assertTrue(w.cluster().isEmpty())
        assertTrue(w.frames.any { it.type == Msg.HEARTBEAT })
    }

    /** The road given back to the car's own display (cluster/RoadUse.kt): said at once, not after the usual wait for a frame. */
    @Test fun givenBackAtOnce() {
        val w = Wire()
        val s = Session(w::send, "test")
        s.clusterWanted = true
        org.oceanlive.nova.Hub.clusterFrame(1_000)
        for (t in 1_000L..1_050L step 10) { s.clusterFrameAt = org.oceanlive.nova.Hub.clusterFrameAt; s.tick(t) }
        assertTrue(s.clusterAlive(1_050))
        org.oceanlive.nova.Hub.clusterBack()
        s.clusterFrameAt = org.oceanlive.nova.Hub.clusterFrameAt
        assertFalse(s.clusterAlive(1_060))
        s.tick(1_110)
        assertEquals("the next beat says so", 0, w.cluster().last().payload[4].toInt())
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

    @Test fun theChosenDisplayIsFoundAgainUnderAnotherId() {
        fun d(id: Int, name: String, w: Int, h: Int, default: Boolean = false) = ClusterDisplay.Info(id, name, default, false, w, h)
        val main = d(0, "Built-in Screen", 1920, 1080, default = true)
        val cluster = d(2, "HDMI", 1920, 720); val climate = d(3, "HDMI", 1280, 400)
        assertEquals(climate, ClusterDisplay.choose(listOf(main, cluster, climate), 3, climate.identity))
        // numbered the other way round after a restart
        val now = listOf(main, climate.copy(id = 2), cluster.copy(id = 3))
        assertEquals(now[1], ClusterDisplay.choose(now, 3, climate.identity))
        assertNull(ClusterDisplay.choose(listOf(main, cluster), 3, climate.identity))       // never another screen instead
        assertEquals(cluster, ClusterDisplay.choose(listOf(main, cluster, climate), 2))     // picked in an older version
        assertEquals(cluster, ClusterDisplay.choose(listOf(main, cluster, climate), -1))
    }

    @Test fun aShortLinkLossKeepsTheTrip() {
        var t = 1_000_000_000L
        Trips.feed(t, false, null, null)
        repeat(121) { Trips.feed(t, true, 20.0, 100.0); t += 500 }
        val km = Trips.stats().tripKm
        assertTrue(km > 1.0)
        repeat(10) { Trips.feed(t, false, null, null, known = false); t += 500 }
        Trips.feed(t, true, 20.0, 100.0)
        assertTrue(Trips.stats().tripKm >= km)
        t += 3_600_000                                          // an hour without a word: another drive
        Trips.feed(t, true, 20.0, 100.0)
        assertEquals(0.0, Trips.stats().tripKm, 0.0)
        t += 500; Trips.feed(t, false, null, null)              // the car was off
        assertEquals(0.0, Trips.stats().tripKm, 0.0)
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

package org.oceanlive.nova.icc

import android.os.SystemClock
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.oceanlive.nova.ui.KeptSettings
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * What a turn of the volume roller costs: how many times the bridge is asked before the level goes out, that the press waits for
 * nobody else's requests, and that a bridge that is only busy isn't taken for gone (its presses were nobody's then).
 */
class VolumePressTest {
    @get:Rule val paparazzi = Paparazzi(theme = "android:Theme.Material.NoActionBar")
    /** One entry for each connection, its lines joined. */
    private val talks = java.util.Collections.synchronizedList(ArrayList<String>())
    private var level = 12
    private var phone = 5
    private val slept = java.util.Collections.synchronizedList(ArrayList<Long>())

    private fun reply(l: String): String = when {
        l == "GETI 557842821" -> "OK $phone"
        l.startsWith("SETI 557843782 ") -> { phone = l.substringAfterLast(' ').toInt(); "OK" }
        l == "GETI 557842824" -> "OK $level"
        l.startsWith("SETI 557843777 ") -> { level = l.substringAfterLast(' ').toInt(); "OK" }
        else -> "OK 0"
    }

    @Before fun setUp() {
        VhalBridge.resetForTest(); VhalBridge.ownerBuild = { true }; VhalBridge.sleep = { slept += it }
        VhalBridge.useCarFlashFlag()
        VhalBridge.transport = object : VhalBridge.Transport {
            override fun exchange(line: String): String { talks += line; return reply(line) }
            override fun exchangeAll(lines: List<String>): List<String?> { talks += lines.joinToString("; "); return lines.map(::reply) }
        }
        assertTrue(VhalBridge.available())
        CarButtonsRunner.startedForTest(KeptSettings(paparazzi.context))
        talks.clear(); slept.clear()
    }
    @After fun back() { CarButtonsRunner.startedForTest(null); VhalBridge.resetForTest() }

    private fun turn(dir: Int) {
        val done = CountDownLatch(1)
        assertTrue(CarButtonsRunner.volume(dir) { _, _ -> done.countDown() }); assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun aCallUsesItsOwnReadingAndTheNextPressIsMediaAgain() {
        val waits = org.oceanlive.nova.phone.Calls::class.java.getDeclaredField("waits").apply { isAccessible = true }
            .get(org.oceanlive.nova.phone.Calls) as org.oceanlive.nova.phone.AfterCall
        turn(+1)
        assertEquals(13, level)
        talks.clear()
        try {
            waits.set(true)
            turn(+1)
            assertEquals(6, phone)
            assertEquals(13, level)
            assertEquals(listOf("SETI 557843782 6"), talks.filter { it.startsWith("SETI") })
            // the next click goes on from it: the car tells the new level only half a second later
            val asked = talks.count { it == "GETI 557842821" }
            turn(+1)
            assertEquals(7, phone); assertEquals(asked, talks.count { it == "GETI 557842821" })
        } finally { waits.set(false) }
        turn(-1)
        assertEquals(12, level)
        assertEquals(7, phone)
    }

    /** Nobody read anything lately: one question with all it needs, then the level. It was four, each behind everybody else's. */
    @Test fun theFirstNotchInAWhile() {
        turn(+1)
        assertEquals(listOf("GETI 557842824; GETI 557842822; GETI ${VhalProps.byName.getValue(VhalBridge.FLASH_FLAG).id}", "SETI 557843777 13"), talks.toList())
        assertEquals("waited for its turn", emptyList<Long>(), slept.filter { it > 0 })
        talks.clear(); turn(+1); turn(+1)
        assertEquals("the next ones know it", listOf("SETI 557843777 14", "SETI 557843777 15"), talks.toList())
    }

    /** The strip has just read the car: the very first notch is the level itself. */
    @Test fun afterTheStripHasRead() {
        val c = KeptSettings(paparazzi.context)
        CarButtonsRunner.observeVolume(c, 12, SystemClock.elapsedRealtime())
        assertEquals("the mute, and with it what every write asks", 1, talks.size); assertTrue(talks[0].contains("; "))
        talks.clear(); turn(+1)
        assertEquals(listOf("SETI 557843777 13"), talks.toList())
    }

    /** The car takes a level, but its answer comes too late: from then on the level read before is an old one, wherever it was sent from. */
    @Test fun aLevelTakenWithoutAnAnswer() {
        val c = KeptSettings(paparazzi.context); val answers = VhalBridge.transport
        fun silently(send: () -> Unit) {
            VhalBridge.transport = object : VhalBridge.Transport {
                override fun exchange(line: String): String? { val r = answers.exchange(line); if (line.startsWith("SETI 557843777 ")) throw VhalBridge.NoReplyException(); return r }
                override fun exchangeAll(lines: List<String>): List<String?> = answers.exchangeAll(lines)
            }
            send(); VhalBridge.transport = answers
        }
        fun stripReads(l: Int) { CarButtonsRunner.startedForTest(c); level = l; CarButtonsRunner.observeVolume(c, l, SystemClock.elapsedRealtime()) }
        // the slider, or a level by voice
        stripReads(30); silently { assertFalse(CarButtonsRunner.slideTo(c, 10)) }
        assertEquals(10, level); turn(+1); assertEquals("not from the 30 of before", 11, level)
        // a notch
        stripReads(30); silently { turn(+1) }
        assertEquals(31, level); turn(+1); assertEquals("not the same level once more", 32, level)
        // the speakers off by the level 0, where the mute may not go out
        VhalBridge.ownerBuild = { false }
        stripReads(30); val done = CountDownLatch(1)
        silently { CarButtonsRunner.toggleMute(c) { _, _ -> done.countDown() }; assertTrue(done.await(5, TimeUnit.SECONDS)) }
        assertEquals(0, level); turn(+1); assertTrue("$level", level in 1..5)
    }

    @Test fun whatWasReadAheadCounts() {
        assertEquals(12, AmpVolume.ahead(12, askedAt = 1_000, sentAt = null, now = 1_000 + AmpVolume.AHEAD_MS))
        assertEquals(null, AmpVolume.ahead(12, askedAt = 1_000, sentAt = null, now = 1_001 + AmpVolume.AHEAD_MS))
        // read before a level went out, or so soon after that it may be the old one
        assertEquals(null, AmpVolume.ahead(12, 1_000, sentAt = 900, now = 2_000)); assertEquals(null, AmpVolume.ahead(12, 1_000, sentAt = 1_500, now = 2_000))
        assertEquals(12, AmpVolume.ahead(12, 1_000 + AmpVolume.SETTLED_MS, sentAt = 1_000, now = 4_000))
        assertEquals(null, AmpVolume.ahead(null, 1_000, null, 1_000))
    }

    /** The bridge lets only a few wait: ours stay out of its way, and a press goes past them. */
    @Test fun thereIsRoomForAPress() {
        val inside = AtomicInteger(0); val most = AtomicInteger(0); val hold = CountDownLatch(1); val full = CountDownLatch(VhalBridge.PLACES)
        VhalBridge.transport = VhalBridge.Transport { l ->
            if (l.startsWith("SETI 557843777")) return@Transport reply(l)
            most.accumulateAndGet(inside.incrementAndGet()) { a, b -> maxOf(a, b) }; full.countDown()
            hold.await(5, TimeUnit.SECONDS); inside.decrementAndGet(); reply(l)
        }
        VhalBridge.flashRead(VhalBridge.Result.Ok("0"))
        val others = List(8) { Thread { VhalBridge.read("FISKER_POWER_MODE") }.apply { start() } }
        assertTrue(full.await(5, TimeUnit.SECONDS))
        assertEquals(VhalBridge.Result.Ok(null), VhalBridge.writeVolume(20))
        assertEquals(20, level)
        hold.countDown(); others.forEach { it.join(5_000) }
        assertEquals(VhalBridge.PLACES, most.get())
    }

    /** A connection that takes too long: somebody listens, and has too much to do. Refused: nobody does. */
    @Test fun busyIsNotGone() {
        var t = 1_000_000L
        VhalBridge.now = { t }; VhalBridge.recheck(); assertTrue(VhalBridge.available())
        var how: () -> String = { throw SocketTimeoutException("connect timed out") }
        val was = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { how() }
        assertEquals(VhalBridge.Result.Err(VhalBridge.NO_REPLY), VhalBridge.read("FISKER_POWER_MODE"))
        assertEquals(true, VhalBridge.availableCached())
        VhalBridge.transport = was; assertTrue(VhalBridge.available()); VhalBridge.transport = VhalBridge.Transport { how() }
        how = { throw ConnectException("refused") }
        VhalBridge.read("FISKER_POWER_MODE")
        assertEquals(false, VhalBridge.availableCached())
        // it answered a moment ago: the volume keys stay Driftwood's, and the press itself asks again
        assertTrue(VhalBridge.lately()); t += VhalBridge.LATELY_MS + 1; assertFalse(VhalBridge.lately())
    }
}

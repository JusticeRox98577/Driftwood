package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class CameraBridgeTest {
    private fun header(len: Int, format: Int = 1, w: Int = 920, h: Int = 512, ts: Long = 1): ByteArray =
        ByteBuffer.allocate(CameraBridge.HEADER_LEN).putInt(len).put(format.toByte()).putShort(w.toShort()).putShort(h.toShort()).putLong(ts).array()

    @Test fun parsesAPictureHeader() {
        assertEquals(17, CameraBridge.HEADER_LEN)
        assertEquals(CameraBridge.Header(12345, 1, 920, 512, 1_700_000_000_000L),
            CameraBridge.parseHeader(header(12345, ts = 1_700_000_000_000L)))
    }

    @Test fun refusesWhatCantBeAPicture() {
        assertNull("too short", CameraBridge.parseHeader(ByteArray(5)))
        for ((why, b) in listOf("empty" to header(0), "negative" to header(-1), "too big" to header(CameraBridge.MAX_FRAME + 1),
            "not a JPEG" to header(100, format = 2), "no width" to header(100, w = 0), "too tall" to header(100, h = 5000)))
            assertNull(why, CameraBridge.parseHeader(b))
    }

    @Test fun theBridgesAnswersInWords() {
        assertNull(CameraBridge.startProblem("OK streaming surround"))
        assertEquals(LiveSession.BRIDGE_DOWN, CameraBridge.startProblem(null))
        assertTrue(CameraBridge.startProblem("ERR evs busy")!!.contains("evs busy"))
        assertEquals(2 to "2.0-cam-isa", CameraBridge.parseVersion("OK 2 2.0-cam-isa"))
        for (old in listOf(null, "", "ERR unknown sub VER", "OK listed 1928")) assertNull(old, CameraBridge.parseVersion(old))
    }

    // ---- the pictures, over a real connection ----

    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    private val clients = LinkedBlockingQueue<Socket>()
    private var stream: FrameStream? = null
    init { Thread { runCatching { while (true) clients.put(server.accept()) } }.apply { isDaemon = true; start() } }
    @After fun stop() { stream?.close(); server.close(); clients.forEach { it.close() } }

    private fun client(): Socket = clients.poll(5, TimeUnit.SECONDS)!!
    private fun Socket.picture(text: String) { getOutputStream().write(header(text.length) + text.toByteArray()); getOutputStream().flush() }
    private fun await(what: String, ok: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        while (!ok()) { assertTrue("never: $what", System.nanoTime() < until); Thread.sleep(5) }
    }

    @Test fun drawsWhatArrives() {
        val drawn = CopyOnWriteArrayList<String>()
        val s = FrameStream("127.0.0.1", server.localPort) { d, h -> drawn += String(d, 0, h.len); true }.start().also { stream = it }
        val c = client()
        for (t in listOf("one", "a longer second one", "3")) { c.picture(t); await(t) { t in drawn } }
        assertEquals(listOf("one", "a longer second one", "3"), drawn.toList())
        await("counted") { s.summary().startsWith("3 pictures") }
        assertEquals(920 to 512, s.width to s.height)
        assertTrue(s.connected); assertTrue(s.lastAt > 0)
    }

    /** A slow screen gets the newest picture next, not the ones that piled up. */
    @Test fun aSlowScreenSkipsToTheNewest() {
        val drawn = CopyOnWriteArrayList<String>(); val busy = CountDownLatch(1); val began = CountDownLatch(1)
        val s = FrameStream("127.0.0.1", server.localPort) { d, h ->
            drawn += String(d, 0, h.len); began.countDown(); if (drawn.size == 1) busy.await(5, TimeUnit.SECONDS); true
        }.start().also { stream = it }
        val c = client()
        c.picture("0"); assertTrue(began.await(5, TimeUnit.SECONDS))
        for (i in 1..30) c.picture("$i")
        await("29 skipped") { skipped(s) == 29L }
        busy.countDown()
        await("the newest") { "30" in drawn }
        assertEquals(listOf("0", "30"), drawn.toList())
    }
    private fun skipped(s: FrameStream): Long = FrameStream::class.java.getDeclaredField("skipped").apply { isAccessible = true }.getLong(s)

    /** Out of step (or cut off): it starts over on a new connection instead of showing garbage. */
    @Test fun startsOverWhenItsOutOfStep() {
        val drawn = CopyOnWriteArrayList<String>()
        stream = FrameStream("127.0.0.1", server.localPort) { d, h -> drawn += String(d, 0, h.len); true }.start()
        client().getOutputStream().write(ByteArray(64) { 0x7f })
        val second = client(); second.picture("good"); await("good") { "good" in drawn }
        second.getOutputStream().write(header(50) + ByteArray(10)); second.close()            // cut in the middle
        client().picture("again"); await("again") { "again" in drawn }
        assertEquals(listOf("good", "again"), drawn.toList())
    }

    /** Nothing is drawn once [FrameStream.close] has returned: the page's surface was just cleared. */
    @Test fun nothingIsDrawnAfterClose() {
        val drawn = CopyOnWriteArrayList<Long>()
        val s = FrameStream("127.0.0.1", server.localPort) { _, _ -> Thread.sleep(20); drawn += System.nanoTime(); true }.start()
        val c = client()
        val feeder = Thread { runCatching { while (true) { c.picture("x"); Thread.sleep(2) } } }.apply { isDaemon = true; start() }
        await("some pictures") { drawn.size > 3 }
        s.close(); val closedAt = System.nanoTime()
        Thread.sleep(100)
        assertTrue(drawn.all { it <= closedAt })
        feeder.interrupt()
    }

    @Test fun aPictureThatCantBeDrawnIsntAPicture() {
        val tries = java.util.concurrent.atomic.AtomicInteger()
        val s = FrameStream("127.0.0.1", server.localPort) { _, _ -> tries.incrementAndGet(); false }.start().also { stream = it }
        val c = client()
        c.picture("not really a JPEG"); await("the first") { tries.get() == 1 }
        c.picture("nor this"); await("the second: the first is done with") { tries.get() == 2 }
        assertEquals(0L, s.lastAt); assertTrue(s.summary(), s.summary().startsWith("no picture"))
    }

    // ---- the words, over a real connection ----

    /** A pretend bridge: [answer] gives the reply lines to a command (null: no answer at all, "": closed without one). */
    private fun <T> withBridge(answer: (String) -> String?, body: (MutableList<String>) -> T): T {
        val heard = CopyOnWriteArrayList<String>()
        val port = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        Thread { runCatching { while (true) { val c = port.accept(); Thread { runCatching {
            val line = c.getInputStream().bufferedReader().readLine(); heard += line
            answer(line)?.let { if (it.isEmpty()) c.close() else { c.getOutputStream().write((it + "\n").toByteArray()); c.getOutputStream().flush() } }
        } }.apply { isDaemon = true; start() } } } }.apply { isDaemon = true; start() }
        CameraBridge.port = port.localPort
        try { return body(heard) } finally { CameraBridge.port = VhalBridge.PORT; port.close() }
    }

    @Test fun speaksTheBridgesWords() = withBridge({ if (it == "CAM PROBE") "OK surround start=0\n920x512 fmt=1" else if (it == "VER") "OK 2 2.0" else "OK" }) { heard ->
        assertNull(CameraBridge.start(CameraBridge.Type.SURROUND).text); assertTrue(CameraBridge.start(CameraBridge.Type.REAR).heard)
        assertEquals(CameraHold.Stopped.YES, CameraBridge.stop()); assertEquals(2 to "2.0", CameraBridge.version())
        assertEquals("all its lines", "OK surround start=0\n920x512 fmt=1", CameraBridge.probe().text)
        assertEquals(listOf("CAM START 1", "CAM START 0", "CAM STOP", "VER", "CAM PROBE"), heard.toList())
    }

    @Test fun anOldBridgeIsToldApartFromABusyCamera() {
        withBridge({ "ERR unknown sub" }) { assertEquals(CameraBridge.NO_CAMERAS, CameraBridge.start(CameraBridge.Type.SURROUND).text) }
        withBridge({ if (it == "VER") "OK 2 2.0" else "ERR evs busy" }) { assertTrue(CameraBridge.start(CameraBridge.Type.SURROUND).text!!.contains("evs busy")) }
    }

    @Test fun aStopIsOnlyBelievedWhenTheBridgeSaysSo() {
        withBridge({ "" }) { repeat(5) { assertEquals("closed without an answer", CameraHold.Stopped.NO, CameraBridge.stop()) } }
        withBridge({ "ERR not streaming" }) { assertEquals("a refusal, a few times",
            listOf(CameraHold.Stopped.NO, CameraHold.Stopped.NO, CameraHold.Stopped.YES), List(3) { CameraBridge.stop() }) }
        CameraBridge.port = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { it.localPort }        // nobody there now
        try { assertEquals("it holds nothing", CameraHold.Stopped.NO_BRIDGE, CameraBridge.stop()) } finally { CameraBridge.port = VhalBridge.PORT }
    }

    @Test fun aStartThatWaitsCanBeEnded() = withBridge({ if (it.startsWith("CAM START")) null else "OK" }) { heard ->
        val got = LinkedBlockingQueue<CameraHold.Answer>()
        Thread { got.put(CameraBridge.start(CameraBridge.Type.REAR)) }.start()
        await("asked") { heard.isNotEmpty() }; Thread.sleep(50)
        val t0 = System.nanoTime(); CameraBridge.abort()
        val a = got.poll(3, TimeUnit.SECONDS)!!; assertEquals(LiveSession.BRIDGE_DOWN, a.text); assertFalse("the bridge may still be at it", a.heard); assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
    }
}

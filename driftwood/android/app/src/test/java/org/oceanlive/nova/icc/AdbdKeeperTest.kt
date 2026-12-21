package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The reverse bridge's kept adbd connection, against a fake adbd (no key; "shell:echo x" answers "x\n" and closes; it
 * records every CLSE it gets) and computers that are plain sockets speaking adb. Field 2026-12-15: the ICC's adbd
 * restarts a few seconds after any of its connections closes, so computers coming and going must never close it.
 */
class AdbdKeeperTest {
    private lateinit var adbd: ServerSocket
    private val adbdConnections = AtomicInteger()
    private val adbdSockets = Collections.synchronizedList(mutableListOf<Socket>())
    /** CLSE packets adbd got: (arg0 = the sender's id, arg1 = adbd's id). */
    private val closes = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
    /** The largest packet each hello adbd got allows it. */
    private val helloMax = Collections.synchronizedList(mutableListOf<Int>())
    private lateinit var keeper: AdbdKeeper
    private val loopback = InetAddress.getLoopbackAddress()

    @Before fun start() {
        adbd = ServerSocket(0, 8, loopback)
        thread(isDaemon = true) {
            while (!adbd.isClosed) {
                val s = runCatching { adbd.accept() }.getOrNull() ?: break
                adbdConnections.incrementAndGet(); adbdSockets.add(s)
                thread(isDaemon = true) { runCatching { serveAdbd(s) }; runCatching { s.close() } }
            }
        }
        keeper = AdbdKeeper { Socket(loopback, adbd.localPort) }
    }

    @After fun stop() { runCatching { adbd.close() }; adbdSockets.forEach { runCatching { it.close() } } }

    private fun serveAdbd(s: Socket) {
        val inp = DataInputStream(s.getInputStream()); val out = s.getOutputStream()
        var next = 500
        val shells = HashMap<Int, Int>()          // adbd's id -> the sender's
        while (true) {
            val (f, body) = AdbdKeeper.read(inp)
            when (f[0]) {
                AdbdKeeper.CNXN -> helloMax.add(f[2]).also { out.write(AdbdKeeper.packet(AdbdKeeper.CNXN, 0x01000000, 4096, "device::ro.product.name=titan_fisker_ed;\u0000".toByteArray())) }
                AdbdKeeper.OPEN -> {
                    val me = next++
                    val svc = String(body).trimEnd('\u0000')
                    out.write(AdbdKeeper.packet(AdbdKeeper.OKAY, me, f[1]))
                    if (svc.startsWith("shell:echo ")) {
                        out.write(AdbdKeeper.packet(AdbdKeeper.WRTE, me, f[1], (svc.removePrefix("shell:echo ") + "\n").toByteArray()))
                        shells[me] = f[1]
                    }                                       // anything else stays open until closed
                }
                AdbdKeeper.OKAY -> shells.remove(f[2])?.let { theirs -> out.write(AdbdKeeper.packet(AdbdKeeper.CLSE, f[2], theirs)) }
                AdbdKeeper.CLSE -> closes.add(f[1] to f[2])
            }
            out.flush()
        }
    }

    /** A computer: a socket pair, its far end served by the keeper on its own thread (as the bridge does). */
    private inner class Computer {
        val server = ServerSocket(0, 1, loopback)
        val sock = Socket(loopback, server.localPort)
        val far: Socket = server.accept().also { server.close() }
        val inp = DataInputStream(sock.getInputStream())
        var next = 1
        val served = thread(isDaemon = true) {
            val hello = keeper.readHello(far.getInputStream())!!
            keeper.serve(far, hello) { used.incrementAndGet() }
        }
        val used = AtomicInteger()

        init {
            sock.soTimeout = 5000
            sock.getOutputStream().write(AdbdKeeper.packet(AdbdKeeper.CNXN, 0x01000001, 1024 * 1024, "host::features=shell_v2\u0000".toByteArray()))
            val (f, body) = AdbdKeeper.read(inp)
            assertEquals(AdbdKeeper.CNXN, f[0])
            assertTrue(String(body).contains("titan_fisker_ed"))
        }

        fun shell(cmd: String): String {
            val me = next++
            val out = sock.getOutputStream()
            out.write(AdbdKeeper.packet(AdbdKeeper.OPEN, me, 0, "shell:$cmd\u0000".toByteArray()))
            val text = StringBuilder()
            while (true) {
                val (f, body) = AdbdKeeper.read(inp)
                assertEquals("a packet for another stream", me, f[2])
                when (f[0]) {
                    AdbdKeeper.WRTE -> { text.append(String(body)); out.write(AdbdKeeper.packet(AdbdKeeper.OKAY, me, f[1])) }
                    AdbdKeeper.CLSE -> { out.write(AdbdKeeper.packet(AdbdKeeper.CLSE, me, f[1])); return text.toString() }
                }
            }
        }

        /** Opens a stream that stays open (a running logcat), and returns adbd's id for it. */
        fun openAndKeep(): Int {
            sock.getOutputStream().write(AdbdKeeper.packet(AdbdKeeper.OPEN, next++, 0, "shell:logcat\u0000".toByteArray()))
            return AdbdKeeper.read(inp).first[1]
        }

        fun leave() { sock.close(); served.join(5000) }
    }

    private fun closedByPeer(s: Socket): Boolean = try {
        s.soTimeout = 100
        s.getInputStream().read() == -1
    } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5000
        while (!cond()) { if (System.currentTimeMillis() > until) throw AssertionError(what); Thread.sleep(20) }
    }

    @Test fun computersComeAndGoOnOneAdbdConnection() {
        val a = Computer()
        assertEquals("one\n", a.shell("echo one"))
        assertEquals("two\n", a.shell("echo two"))
        a.leave()
        repeat(3) { i ->
            val b = Computer()                            // its stream ids start at 1 again: no clash with a's
            assertEquals("n$i\n", b.shell("echo n$i"))
            assertEquals("m$i\n", b.shell("echo m$i"))
            b.leave()
        }
        assertEquals("adbd connections", 1, adbdConnections.get())
        assertTrue(keeper.kept)
    }

    @Test fun aComputerThatLeavesHasItsOpenStreamsClosedNotTheConnection() {
        val a = Computer()
        val adbdId = a.openAndKeep()
        a.leave()
        waitFor("CLSE for the open stream") { closes.any { it.second == adbdId } }
        val b = Computer()
        assertEquals("still\n", b.shell("echo still"))
        assertEquals(1, adbdConnections.get())
    }

    @Test fun aNewerComputerReplacesAnOlderOne() {
        val a = Computer()
        val b = Computer()
        waitFor("the older one closed") { closedByPeer(a.sock) }
        assertEquals("b\n", b.shell("echo b"))
        assertEquals(1, adbdConnections.get())
    }

    @Test fun whenAdbdEndsTheConnectionTheComputerIsClosedAndTheNextOneConnectsAgain() {
        val a = Computer()
        assertEquals("x\n", a.shell("echo x"))
        adbdSockets.toList().forEach { it.close() }        // adbd restarted
        waitFor("the computer closed") { closedByPeer(a.sock) }
        waitFor("no adbd connection kept") { !keeper.kept }
        val b = Computer()
        assertEquals("y\n", b.shell("echo y"))
        assertEquals(2, adbdConnections.get())
    }

    @Test fun aRefusedStreamAndTheHelloReachAdbdAsAnyComputerNeeds() {
        val a = Computer()
        assertEquals("no larger than an older adb takes", listOf(AdbdKeeper.MAX_DATA), helloMax.toList())
        // `adb reverse`: the computer refuses a stream adbd opened (its id 77): adbd only knows that by the 0
        a.sock.getOutputStream().write(AdbdKeeper.packet(AdbdKeeper.CLSE, 0, 77))
        waitFor("the refusal") { closes.any { it == 0 to 77 } }
    }

    @Test fun whatTheComputerSendsCountsAsUseNotBeingConnected() {
        val a = Computer()
        val before = a.used.get()
        Thread.sleep(200)
        assertEquals(before, a.used.get())
        a.shell("echo x")
        waitFor("used") { a.used.get() > before }
    }

    @Test fun aFirstPacketThatIsNotAHelloIsLeftToTheCaller() {
        val pc = Socket()
        assertFalse(keeper.serve(pc, AdbdKeeper.packet(AdbdKeeper.OPEN, 1, 0)))
        assertEquals(0, adbdConnections.get())
    }
}

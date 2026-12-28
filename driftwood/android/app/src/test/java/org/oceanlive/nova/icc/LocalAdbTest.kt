package org.oceanlive.nova.icc

import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * LocalAdb against a fake adbd on 127.0.0.1:9250 that, like the ICC's, accepts without a key, says it takes packets of
 * at most 4096 bytes, runs "shell:" commands and answers the file service ("sync:", what `adb push` uses).
 */
class LocalAdbTest {
    companion object {
        private const val MAX = 4096
        private var server: ServerSocket? = null
        val connections = AtomicInteger()
        /** What the fake received through "sync:": the SEND line ("path,mode"), the file's bytes, the largest WRTE. */
        @Volatile var sendLine: String? = null
        @Volatile var received: ByteArray? = null
        @Volatile var largestWrite = 0
        /** When set, the copy is refused with this text (a FAIL record). */
        @Volatile var failWith: String? = null
        /** How the fake answers a hello: as the ICC's adbd, by asking for a key, or by closing (adbd just restarting). */
        enum class Hello { NORMAL, KEY, CLOSE }
        @Volatile var helloMode = Hello.NORMAL
        /** The running "follow" command's stream (0: none), and how many the client closed. */
        @Volatile var followed = 0
        /** When set, the fake closes the connection the next "follow" comes in on (once): adbd restarted meanwhile. */
        @Volatile var dropFollow = false
        val followsClosed = AtomicInteger()

        @BeforeClass @JvmStatic fun start() {
            LocalAdb.resetForTest()
            val ss = ServerSocket(LocalAdb.PORT)
            server = ss
            thread(isDaemon = true) {
                while (!ss.isClosed) {
                    val s = runCatching { ss.accept() }.getOrNull() ?: break
                    connections.incrementAndGet()
                    thread(isDaemon = true) { runCatching { serve(s) }; runCatching { s.close() } }
                }
            }
        }

        @AfterClass @JvmStatic fun stop() {
            LocalAdb.resetForTest()
            runCatching { server?.close() }
        }

        private fun packet(cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)): ByteArray {
            val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(0).putInt(cmd xor -1).put(data)
            return b.array()
        }

        private fun le(b: ByteArray, at: Int) = ByteBuffer.wrap(b, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

        private fun serve(s: Socket) {
            val inp = DataInputStream(s.getInputStream()); val out = s.getOutputStream()
            fun read(): Pair<IntArray, ByteArray> {
                val h = ByteArray(24); inp.readFully(h)
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                val f = IntArray(6) { b.int }
                val d = ByteArray(f[3]); inp.readFully(d); return f to d
            }
            var remote = 100
            // the open sync stream: its ids and the bytes gathered from its WRTEs
            var syncLocal = 0; var syncRemote = 0
            val sync = ByteArrayOutputStream()
            var data = ByteArrayOutputStream()
            var answered = false
            while (true) {
                val (f, d) = runCatching { read() }.getOrNull() ?: return
                when (f[0]) {
                    0x4e584e43 -> when (helloMode) {
                        Hello.NORMAL -> out.write(packet(0x4e584e43, 0x01000000, MAX, "device::fake\u0000".toByteArray()))
                        Hello.KEY -> out.write(packet(AdbdKeeper.AUTH, 1, 0, ByteArray(20) { 7 }))
                        Hello.CLOSE -> return
                    }
                    // the key, answered on the connection that asked for it: allowed
                    AdbdKeeper.AUTH -> out.write(packet(0x4e584e43, 0x01000000, MAX, "device::fake\u0000".toByteArray()))
                    0x4e45504f -> {
                        val local = f[1]; val r = remote++
                        val service = String(d).trimEnd('\u0000')
                        if (service == "sync:") {
                            syncLocal = local; syncRemote = r; sync.reset(); data = ByteArrayOutputStream(); answered = false
                            out.write(packet(0x59414b4f, r, local))
                        } else {
                            val cmd = service.removePrefix("shell:")
                            if (cmd == "follow" && dropFollow) { dropFollow = false; return }
                            out.write(packet(0x59414b4f, r, local))
                            if (cmd == "hang") continue                         // a command that never answers
                            if (cmd == "follow") {                              // one that runs on until its stream is closed, and one that is over
                                out.write(packet(0x45545257, r, local, "one\ntw".toByteArray())); out.write(packet(0x45545257, r, local, "o\n".toByteArray()))
                                followed = local
                                continue
                            }
                            if (cmd == "endless") {                             // one that never stops printing (logcat, top)
                                runCatching { while (true) { out.write(packet(0x45545257, r, local, "line\n".toByteArray())); Thread.sleep(20) } }
                                return
                            }
                            out.write(packet(0x45545257, r, local, "ran: $cmd\n".toByteArray()))
                            out.write(packet(0x45534c43, r, local))
                        }
                    }
                    0x45534c43 -> if (f[1] == followed) { followed = 0; followsClosed.incrementAndGet(); out.write(packet(0x45534c43, 0, f[1])) }
                    0x45545257 -> if (f[2] == syncRemote) {
                        if (d.size > largestWrite) largestWrite = d.size
                        out.write(packet(0x59414b4f, syncRemote, syncLocal))       // ack each WRTE
                        sync.write(d)
                        // parse whole records: SEND path,mode / DATA n bytes / DONE time / QUIT
                        while (true) {
                            val all = sync.toByteArray()
                            if (all.size < 8) break
                            val id = String(all, 0, 4); val n = le(all, 4)
                            val body = if (id == "SEND" || id == "DATA") n else 0
                            if (all.size < 8 + body) break
                            when (id) {
                                "SEND" -> sendLine = String(all, 8, n)
                                "DATA" -> data.write(all, 8, n)
                                "DONE" -> if (!answered) {
                                    answered = true
                                    received = data.toByteArray()
                                    val why = failWith
                                    val reply = if (why == null) LocalAdb.syncHeader("OKAY", 0) else LocalAdb.syncHeader("FAIL", why.toByteArray())
                                    out.write(packet(0x45545257, syncRemote, syncLocal, reply))
                                }
                                "QUIT" -> out.write(packet(0x45534c43, syncRemote, syncLocal))
                            }
                            sync.reset(); sync.write(all, 8 + body, all.size - 8 - body)
                        }
                    }
                    // OKAY (an ack of ours) and CLSE: nothing to do
                }
            }
        }
    }

    @Test
    fun runsSeveralCommandsOverOneConnection() {
        LocalAdb.resetForTest()
        val before = connections.get()
        assertEquals("ran: echo ok\n", LocalAdb.exec("echo ok", 5000))
        assertEquals("ran: pm grant x y\n", LocalAdb.exec("pm grant x y", 5000))
        assertEquals("ran: id\n", LocalAdb.exec("id", 5000))
        assertEquals(1, connections.get() - before)                      // one connection for all of them
    }

    /** A command that times out drops only its own stream: the connection (and adbd's other links) stays. */
    @Test
    fun aTimedOutCommandKeepsTheConnection() {
        LocalAdb.resetForTest()
        val before = connections.get()
        assertEquals("ran: echo ok\n", LocalAdb.exec("echo ok", 5000))
        val e = runCatching { LocalAdb.exec("hang", 300) }.exceptionOrNull()
        assertTrue(e is LocalAdb.StreamTimeout)
        assertEquals("ran: id\n", LocalAdb.exec("id", 5000))
        assertEquals(1, connections.get() - before)                      // never reconnected (adbd not restarted)
    }

    /** A command that never stops printing ends after its total time, with what it printed, and doesn't block the others. */
    @Test
    fun aCommandThatNeverStopsPrintingEnds() {
        LocalAdb.resetForTest()
        val at = System.nanoTime()
        val e = runCatching { LocalAdb.exec("endless", 5000, retry = false, totalMs = 500) }.exceptionOrNull()
        assertTrue("$e", e is LocalAdb.StreamTimeout)
        assertTrue((e as LocalAdb.StreamTimeout).partial.startsWith("line\n"))
        assertEquals("not finished within 500 ms: endless", e.message)       // it did answer all along
        // what a remote command sends back then: everything it printed, and why it ended
        assertEquals(e.partial + "(failed: ${e.message})", LocalAdb.failedText(e))
        assertEquals("(failed: x)", LocalAdb.failedText(java.io.IOException("x")))
        assertEquals("half a line\n(failed: x)", LocalAdb.failedText(LocalAdb.StreamTimeout("x", "half a line")))
        assertTrue((System.nanoTime() - at) / 1_000_000 < 4000)
        LocalAdb.resetForTest()
        assertEquals("ran: id\n", LocalAdb.exec("id", 5000))
    }

    /** While [LocalAdb.locked] runs, no other caller's command goes out (InstallSessions' check and force-stop). */
    @Test
    fun lockedKeepsOtherCommandsOut() {
        LocalAdb.resetForTest()
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        var other: Thread? = null
        LocalAdb.locked {
            other = thread { LocalAdb.exec("id", 5000); order += "other" }
            Thread.sleep(300)
            assertEquals("ran: echo ok\n", LocalAdb.exec("echo ok", 5000))      // its own commands do
            order += "locked"
        }
        other!!.join()
        assertEquals(listOf("locked", "other"), order.toList())
    }

    /** The log reader has a connection of its own: a slow command on the shared one never holds it up. */
    @Test
    fun theLogReaderDoesntWaitForOtherCommands() {
        LocalAdb.resetForTest()
        val slow = thread { runCatching { LocalAdb.exec("hang", 3000, retry = false) } }
        Thread.sleep(200)
        val at = System.nanoTime()
        assertEquals("ran: echo ok\n", LocalAdb.logExec("echo ok", 2000))
        assertTrue((System.nanoTime() - at) / 1_000_000 < 2000)
        slow.join()
    }

    @Test
    fun copiesAFileWithTheSyncServiceInPacketsAdbdTakes() {
        failWith = null
        val f = File.createTempFile("nova", ".apk")
        try {
            val bytes = ByteArray(50_000) { (it * 31 + 7).toByte() }
            f.writeBytes(bytes)
            var last = 0L
            LocalAdb.push(f, "/data/local/tmp/x.apk") { last = it }
            assertEquals("/data/local/tmp/x.apk,33188", sendLine)       // 0100644
            assertArrayEquals(bytes, received)
            assertEquals(bytes.size.toLong(), last)
            assertTrue("largest WRTE $largestWrite", largestWrite <= MAX)
            // and the same connection still runs commands afterwards
            assertEquals("ran: id\n", LocalAdb.exec("id", 5000))
        } finally { f.delete() }
    }

    @Test
    fun aRefusedCopySaysWhyAndTheNextCommandStillWorks() {
        failWith = "Permission denied"
        val f = File.createTempFile("nova", ".apk")
        try {
            f.writeBytes(ByteArray(10_000) { it.toByte() })
            try {
                LocalAdb.push(f, "/data/local/tmp/x.apk")
                fail("the copy should have been refused")
            } catch (e: IllegalStateException) {
                assertEquals("Permission denied", e.message)
            }
            failWith = null
            assertEquals("ran: id\n", LocalAdb.exec("id", 5000))          // a new connection after the reset
        } finally { f.delete(); failWith = null }
    }

    @Test
    fun syncRecordsAndAnswers() {
        assertArrayEquals(byteArrayOf('D'.code.toByte(), 'O'.code.toByte(), 'N'.code.toByte(), 'E'.code.toByte(), 1, 0, 0, 0),
            LocalAdb.syncHeader("DONE", 1))
        assertArrayEquals("SEND".toByteArray() + byteArrayOf(3, 0, 0, 0) + "a,1".toByteArray(), LocalAdb.syncHeader("SEND", "a,1".toByteArray()))
        assertEquals(true, LocalAdb.syncStatus(LocalAdb.syncHeader("OKAY", 0)).first)
        assertNull(LocalAdb.syncStatus("OKA".toByteArray()).first)
        val failRec = LocalAdb.syncHeader("FAIL", "No space left on device".toByteArray())
        assertEquals(false to "No space left on device", LocalAdb.syncStatus(failRec))
        assertNull(LocalAdb.syncStatus(failRec.copyOf(12)).first)          // the reason isn't all there yet
        assertEquals(false, LocalAdb.syncStatus("WHAT\u0000\u0000\u0000\u0000".toByteArray()).first)
    }

    @Test
    fun garbageHeadersAreRefused() {
        val okay = 0x59414b4f
        assertTrue(LocalAdb.headerOk(okay, okay xor -1, 0, 4096))
        assertFalse(LocalAdb.headerOk(okay, 12345, 0, 4096))
        assertFalse(LocalAdb.headerOk(okay, okay xor -1, -5, 4096))
        assertFalse(LocalAdb.headerOk(okay, okay xor -1, 1 shl 30, 256 * 1024))
    }

    /** The computer's end of the reverse bridge: waits for Driftwood, says adb's hello, reads adbd's. */
    private fun joinReverse(computer: ServerSocket): Socket {
        computer.soTimeout = 10_000
        val pc = computer.accept().apply { soTimeout = 10_000 }
        pc.getOutputStream().write(AdbdKeeper.packet(AdbdKeeper.CNXN, 0x01000001, 1024 * 1024, "host::\u0000".toByteArray()))
        assertEquals(AdbdKeeper.CNXN, AdbdKeeper.read(DataInputStream(pc.getInputStream())).first[0])
        return pc
    }

    private fun closedByCar(s: Socket): Boolean = try { s.getInputStream().read() == -1 }
        catch (e: java.net.SocketTimeoutException) { false } catch (e: java.io.IOException) { true }

    /** One computer served as the bridges do: its end of the connection, and the thread serving the other end. */
    private fun computer(): Pair<Socket, Thread> {
        val (near, far) = ServerSocket(0).use { ss -> Socket("127.0.0.1", ss.localPort) to ss.accept() }
        near.soTimeout = 5000
        val hello = AdbdKeeper.packet(AdbdKeeper.CNXN, 0x01000001, 1024 * 1024, "host::\u0000".toByteArray())
        return near to thread(isDaemon = true) { LocalAdb.serveComputer(LocalAdb.newKeeper(), far, hello, LocalAdb.Sockets()) }
    }

    /**
     * An adbd that asks for a key asks the computer, on the one connection it was asked on: closing that one for a second
     * makes this car's adbd restart, before the key is answered or Allow is tapped.
     */
    @Test
    fun aKeyIsAnsweredOnTheConnectionThatAskedForIt() {
        val before = connections.get()
        helloMode = Hello.KEY
        try {
            val (pc, served) = computer()
            val inp = DataInputStream(pc.getInputStream())
            val (asked, token) = AdbdKeeper.read(inp)
            assertEquals(AdbdKeeper.AUTH, asked[0]); assertEquals(1, asked[1])
            assertArrayEquals(ByteArray(20) { 7 }, token)
            pc.getOutputStream().write(AdbdKeeper.packet(AdbdKeeper.AUTH, 2, 0, ByteArray(256)))      // the signed token
            assertEquals(AdbdKeeper.CNXN, AdbdKeeper.read(inp).first[0])
            assertEquals("adbd connections", before + 1, connections.get())
            pc.close()
            served.join(5000)
            assertFalse("ends with the computer", served.isAlive)
        } finally { helloMode = Hello.NORMAL }
    }

    /** adbd gone before its hello (restarting): the computer is closed, so adb connects again, never a second, unkept connection. */
    @Test
    fun anAdbdThatClosesBeforeItsHelloLeavesNoSecondConnection() {
        val before = connections.get()
        helloMode = Hello.CLOSE
        try {
            val (pc, served) = computer()
            assertTrue("the computer is closed", closedByCar(pc))
            served.join(5000)
            assertFalse(served.isAlive)
            assertEquals("adbd connections", before + 1, connections.get())
        } finally { helloMode = Hello.NORMAL }
        // the next try gets a kept connection
        val (pc, _) = computer()
        assertEquals(AdbdKeeper.CNXN, AdbdKeeper.read(DataInputStream(pc.getInputStream())).first[0])
        pc.close()
    }

    @Test
    fun stoppingTheReverseBridgeClosesTheComputersConnectionsButNotAdbds() {
        val before = connections.get()
        ServerSocket(0).use { computer ->
            LocalAdb.startReverse("127.0.0.1", computer.localPort)
            val pc = joinReverse(computer)
            val spare = computer.accept().apply { soTimeout = 10_000 }       // the next one, waiting
            LocalAdb.stopReverse()
            assertTrue("the joined one is closed", closedByCar(pc))
            assertTrue("the waiting one is closed", closedByCar(spare))
            assertFalse(LocalAdb.reverseRunning)
            LocalAdb.startReverse("127.0.0.1", computer.localPort)
            joinReverse(computer)
            LocalAdb.stopReverse()
        }
        assertEquals("one adbd connection for both", before + 1, connections.get())
    }

    /** The car's key lines (icc/CarKeyLogReader.kt): one command that runs on, and nobody waits for it. */
    @Test fun aCommandThatRunsOnHasAConnectionOfItsOwn() {
        LocalAdb.resetForTest()
        val before = connections.get(); val closed = followsClosed.get()
        val got = StringBuffer(); val started = AtomicInteger()
        val go = java.util.concurrent.atomic.AtomicBoolean(true)
        var began: Boolean? = null
        val t = thread { began = LocalAdb.follow("follow", { go.get() }, onStart = { started.incrementAndGet() }, lookMs = 50) { got.append(it) } }
        val until = System.currentTimeMillis() + 5_000
        while (got.length < 8 && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals("one\ntwo\n", got.toString())
        assertEquals(1, started.get())
        // it says nothing now, and everybody else's commands go on at once
        val from = System.currentTimeMillis()
        assertEquals("ran: id\n", LocalAdb.exec("id", 5_000)); assertEquals("ran: id\n", LocalAdb.logExec("id", 5_000))
        assertTrue(System.currentTimeMillis() - from < 3_000)
        assertTrue(t.isAlive)
        go.set(false)
        t.join(5_000)
        assertFalse(t.isAlive); assertEquals(true, began)
        // its stream was closed, not its connection (that would restart the car's adbd): the next one uses it again
        while (followsClosed.get() == closed && System.currentTimeMillis() < until) Thread.sleep(10)
        assertEquals(closed + 1, followsClosed.get())
        assertEquals(before + 3, connections.get())
        // a command that ends by itself ends it too
        assertEquals(true, LocalAdb.follow("echo hi", { true }, lookMs = 50) { got.append(it) })
        assertTrue(got.endsWith("ran: echo hi\n"))
        assertEquals(before + 3, connections.get())
    }

    /** Nobody read for a while and adbd restarted: the kept connection is dead, and the command starts on a new one at once. */
    @Test fun aCommandThatRunsOnOutlivesADeadConnection() {
        LocalAdb.resetForTest()
        assertTrue(LocalAdb.follow("echo hi", { true }, lookMs = 50) { })
        val before = connections.get(); val closed = followsClosed.get()
        dropFollow = true
        val got = StringBuffer(); val started = AtomicInteger()
        assertTrue(LocalAdb.follow("follow", { got.length < 8 }, onStart = { started.incrementAndGet() }, lookMs = 50) { got.append(it) })
        assertEquals("one\ntwo\n", got.toString()); assertEquals(1, started.get())
        assertEquals(before + 1, connections.get())
        // a new connection that breaks as well is a failure, not another try
        LocalAdb.resetForTest(); dropFollow = true
        val from = connections.get()
        assertFalse(LocalAdb.follow("follow", { true }, lookMs = 50) { })
        assertEquals(from + 1, connections.get())
        val until = System.currentTimeMillis() + 5_000
        while (followsClosed.get() == closed && System.currentTimeMillis() < until) Thread.sleep(10)
    }
}

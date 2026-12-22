package org.oceanlive.nova.icc

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * A minimal ADB client to the head unit's own adbd. On the Ocean's ICC adbd listens on 127.0.0.1:9250
 * and connects without a key (the network check showed "CNXN"), so Nova can run shell commands as the
 * shell user: grant developer permissions, read logs, dump services. Not root.
 *
 * Protocol (system/core/adb/protocol.txt): 24-byte little-endian headers (command, arg0, arg1, length,
 * checksum = byte sum, magic = command xor 0xffffffff), CNXN, then OPEN "shell:<cmd>" and WRTE/OKAY
 * until CLSE. One connection per command. Blocking: call off the UI thread.
 */
object LocalAdb {
    const val PORT = 9250
    private const val CNXN = 0x4e584e43
    private const val AUTH = 0x48545541
    private const val OPEN = 0x4e45504f
    private const val OKAY = 0x59414b4f
    private const val WRTE = 0x45545257
    private const val CLSE = 0x45534c43

    private class Packet(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(out: OutputStream, cmd: Int, a0: Int, a1: Int, data: ByteArray = ByteArray(0)) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xff }).putInt(cmd xor -1).put(data)
        out.write(b.array())
        out.flush()
    }

    /**
     * A command that didn't finish within its time-out, cut at a packet boundary: only that command's stream is
     * abandoned (CLSE), the shared connection stays. Closing the connection is what makes this car's adbd restart,
     * and every other adb link to it (CoastPlay's wheel keys) drops with it.
     */
    class StreamTimeout(message: String) : java.io.IOException(message)

    private fun read(inp: DataInputStream): Packet {
        val h = ByteArray(24)
        // the first byte alone: a time-out here is between packets (the connection is still in step); a time-out
        // later in the packet leaves it out of step, so that one is an ordinary failure that closes the connection
        val first = inp.read()
        if (first < 0) throw java.io.EOFException("adbd closed the connection")
        h[0] = first.toByte()
        try { inp.readFully(h, 1, 23) } catch (e: java.net.SocketTimeoutException) { throw java.io.IOException("cut in the middle of a packet", e) }
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        b.int                                                    // checksum: newer adbd leave it 0, so not checked
        val magic = b.int
        // a broken connection (a packet cut in the middle) reads garbage: stop there instead of allocating it
        if (!headerOk(cmd, magic, len, maxOf(maxData, 256 * 1024))) throw java.io.IOException("bad packet from adbd")
        val data = ByteArray(len)
        if (len > 0) try { inp.readFully(data) } catch (e: java.net.SocketTimeoutException) { throw java.io.IOException("cut in the middle of a packet", e) }
        return Packet(cmd, a0, a1, data)
    }

    /** Pure: whether a packet header is sane: the magic matches the command and the length fits. */
    fun headerOk(cmd: Int, magic: Int, len: Int, max: Int): Boolean = magic == (cmd xor -1) && len in 0..max

    // One connection for every command: this adbd appears to restart when a connection closes, so a new
    // connection per command finds the port closed ("connection refused") for a few seconds, and every other adb
    // link to it (CoastPlay's wheel keys) drops. So the connection is only closed when it is really broken: a command
    // that times out abandons just its own stream (StreamTimeout). Driftwood never restarts adbd or changes its port
    // (no tcpip, setprop or stop/start anywhere); when Driftwood's process ends, Android closes this connection.
    private var sock: Socket? = null
    private var inp: DataInputStream? = null
    private var out: OutputStream? = null
    private var nextId = 1
    /** The largest packet body adbd takes (it says so in its hello); every WRTE Nova sends fits in it. */
    private var maxData = 4096

    private fun close() {
        runCatching { sock?.close() }
        sock = null; inp = null; out = null
    }

    /** Connects (retrying while adbd restarts, up to [waitMs]) and says hello. */
    private fun connect(waitMs: Long) {
        if (sock?.isClosed == false) return
        val until = System.currentTimeMillis() + waitMs
        var last: Throwable? = null
        while (true) {
            try {
                val s = Socket()
                s.connect(InetSocketAddress("127.0.0.1", PORT), 2000)
                val o = s.getOutputStream()
                val i = DataInputStream(s.getInputStream().buffered())
                s.soTimeout = 5000
                send(o, CNXN, 0x01000000, 256 * 1024, "host::nova\u0000".toByteArray())
                val hello = read(i)
                if (hello.cmd == AUTH) { s.close(); throw IllegalStateException("adbd wants a key (the car would ask to Allow)") }
                if (hello.cmd != CNXN) { s.close(); throw IllegalStateException("unexpected reply 0x" + Integer.toHexString(hello.cmd)) }
                maxData = hello.arg1.coerceIn(4096, 256 * 1024)
                sock = s; inp = i; out = o
                absentUntil = 0L
                return
            } catch (e: java.io.IOException) {
                last = e
                if (System.currentTimeMillis() > until) throw last
                Thread.sleep(1000)
            }
        }
    }

    // A car with no local adbd at all refuses every connect. Once a long wait (more than adbd's own restart) has ended
    // refused, that is remembered for ABSENT_TTL_MS, so the checks below answer at once instead of each spending ~24 s
    // on refused connects while holding exec's lock (and every other ADB user waiting behind it).
    @Volatile private var absentUntil = 0L
    const val ABSENT_TTL_MS = 60_000L
    /** A refused connect only proves "no adbd" after retrying for at least this long (adbd restarts take a few s). */
    const val ABSENT_PROOF_MS = 10_000L

    private fun nowMs() = System.nanoTime() / 1_000_000

    /** Pure: whether a failed exec that waited [waitMs] for adbd shows there is no adbd (refused for the whole wait). */
    fun showsAbsent(e: Throwable, waitMs: Long): Boolean =
        waitMs >= ABSENT_PROOF_MS && generateSequence(e) { it.cause }.take(5).any { it is java.net.ConnectException }

    /** Whether adbd is known to be missing right now (a recent long wait was refused throughout). */
    fun knownAbsent(): Boolean = nowMs() < absentUntil

    /** Forgets a remembered "no adbd" (the ADB screen's check, asked by the owner). */
    fun forgetAbsent() { absentUntil = 0L }

    /** Whether adbd answers without a key (waits up to 12 s while it restarts). */
    fun available(): Boolean {
        if (knownAbsent()) return false
        return runCatching { exec("echo ok", 5000, waitMs = 12_000).trim() == "ok" }.getOrDefault(false)
    }

    /**
     * Whether adbd answers right now: one short try (about 1.5 s on a car with no local adbd, instead of
     * [available]'s 12 s twice), for a button the driver is waiting on.
     */
    fun answersNow(): Boolean {
        if (knownAbsent()) return false
        return runCatching { exec("echo ok", 3000, waitMs = 1500, retry = false).trim() == "ok" }.getOrDefault(false)
    }

    /**
     * Runs [command] with sh as the shell user and returns its output (stdout and stderr). A broken connection is
     * retried once on a new one, unless [retry] is false (a command that mustn't run twice).
     */
    @Synchronized
    fun exec(command: String, timeoutMs: Int = 60_000, limit: Int = 8 * 1024 * 1024, waitMs: Long = 15_000, retry: Boolean = true): String {
        for (attempt in 0..1) {
            try {
                connect(waitMs)
                return stream(command, timeoutMs, limit)
            } catch (e: StreamTimeout) {
                throw e                                          // the connection is fine: kept, and the command not run twice
            } catch (e: java.io.IOException) {
                close()
                if (showsAbsent(e, waitMs)) { absentUntil = nowMs() + ABSENT_TTL_MS; throw e }   // no point retrying
                if (attempt == 1 || !retry) throw e
            } catch (e: Throwable) {
                close()                                          // never keep a connection stopped mid-packet
                throw e
            }
        }
        error("unreachable")
    }

    private fun stream(command: String, timeoutMs: Int, limit: Int): String {
        val s = sock!!; val i = inp!!; val o = out!!
        s.soTimeout = timeoutMs
        val local = nextId++
        send(o, OPEN, local, 0, "shell:$command\u0000".toByteArray())
        val result = ByteArrayOutputStream()
        var remote = 0
        while (true) {
            val p = try { read(i) } catch (e: java.net.SocketTimeoutException) {
                // nothing more within the time-out, between packets: drop this stream only (its late packets are
                // skipped by the next command, as below) and keep the connection
                runCatching { send(o, CLSE, local, remote) }
                throw StreamTimeout("no answer within $timeoutMs ms: $command".take(200))
            }
            if (p.arg1 != local && p.cmd != CNXN) continue          // a late packet of an earlier stream
            when (p.cmd) {
                OKAY -> remote = p.arg0
                WRTE -> {
                    if (result.size() < limit) result.write(p.data)
                    send(o, OKAY, local, p.arg0)
                }
                CLSE -> { runCatching { send(o, CLSE, local, remote) }; break }
            }
        }
        return result.toString("UTF-8")
    }

    // ---------------------------------------------------------------- copying a file (the sync service)

    /**
     * Copies [file] to [remote] on the head unit with ADB's file service ("sync:", what `adb push` uses), as the shell
     * user, with [mode] (0100644: a plain file anyone may read). Never used to install apps (those go through Android's
     * install screen). [progress] gets the bytes sent so far. Throws with adbd's reason ("Permission
     * denied", "No space left on device") when it refuses. A connection that breaks is tried once more from the start
     * (adbd replaces the file).
     */
    @Synchronized
    fun push(file: java.io.File, remote: String, mode: Int = 0x81A4, timeoutMs: Int = 120_000, progress: (Long) -> Unit = {}) {
        for (attempt in 0..1) {
            try {
                connect(15_000)
                pushOn(file, remote, mode, timeoutMs, progress)
                return
            } catch (e: java.io.IOException) {
                close()
                if (attempt == 1) throw e
            } catch (e: Throwable) {
                close()                                          // the sync stream is in an unknown state: start over next time
                throw e
            }
        }
    }

    private fun pushOn(file: java.io.File, remote: String, mode: Int, timeoutMs: Int, progress: (Long) -> Unit) {
        val s = sock!!; val i = inp!!; val o = out!!
        s.soTimeout = timeoutMs
        val local = nextId++
        send(o, OPEN, local, 0, "sync:\u0000".toByteArray())
        var remoteId = 0
        while (remoteId == 0) {
            val p = read(i)
            if (p.arg1 != local) continue
            when (p.cmd) {
                OKAY -> remoteId = p.arg0
                CLSE -> throw java.io.IOException("closed: the car's ADB refused the file copy")
            }
        }
        val reply = ByteArrayOutputStream()
        /** One WRTE, then wait for its OKAY (one packet in flight, like adb itself); adbd's answers are kept in [reply]. */
        fun write(bytes: ByteArray) {
            send(o, WRTE, local, remoteId, bytes)
            while (true) {
                val p = read(i)
                if (p.arg1 != local) continue
                when (p.cmd) {
                    OKAY -> return
                    WRTE -> {
                        reply.write(p.data); send(o, OKAY, local, p.arg0)
                        val (ok, why) = syncStatus(reply.toByteArray())
                        if (ok == false) throw IllegalStateException(why)
                    }
                    CLSE -> throw java.io.IOException("closed" + syncStatus(reply.toByteArray()).second.let { if (it.isBlank()) "" else ": $it" })
                }
            }
        }
        write(syncHeader("SEND", "$remote,$mode".toByteArray()))
        val chunk = minOf(SYNC_DATA_MAX, maxData - 8)
        var total = 0L
        file.inputStream().use { fin ->
            val buf = ByteArray(chunk)
            while (true) {
                val n = fin.read(buf)
                if (n <= 0) break
                write(syncHeader("DATA", buf.copyOf(n)))              // each DATA record is exactly one WRTE
                total += n
                progress(total)
            }
        }
        // the copy's time is now, not the original file's
        write(syncHeader("DONE", (System.currentTimeMillis() / 1000).toInt()))
        // adbd's answer: "OKAY" + 0, or "FAIL" + length + why
        while (true) {
            val (ok, why) = syncStatus(reply.toByteArray())
            if (ok == true) break
            if (ok == false) throw IllegalStateException(why)
            val p = read(i)
            if (p.arg1 != local) continue
            when (p.cmd) {
                WRTE -> { reply.write(p.data); send(o, OKAY, local, p.arg0) }
                CLSE -> throw java.io.IOException("closed before the copy was confirmed")
            }
        }
        // done with the file service (late packets of this stream are skipped by the next command)
        runCatching { send(o, WRTE, local, remoteId, syncHeader("QUIT", 0)) }
        runCatching { send(o, CLSE, local, remoteId) }
    }

    /** The sync protocol's largest DATA record. */
    private const val SYNC_DATA_MAX = 64 * 1024

    /** Pure: a sync record: 4 ASCII letters, the little-endian length of [body], then [body]. */
    fun syncHeader(id: String, body: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray(Charsets.US_ASCII)).putInt(body.size).put(body).array()

    /** Pure: a sync record with a number instead of a body (DONE's file time, QUIT's 0). */
    fun syncHeader(id: String, n: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray(Charsets.US_ASCII)).putInt(n).array()

    /**
     * Pure: adbd's answer to a finished copy, from the bytes it sent: true ("OKAY"), false with the reason ("FAIL"),
     * or null while more bytes are needed.
     */
    fun syncStatus(reply: ByteArray): Pair<Boolean?, String> {
        if (reply.size < 8) return null to ""
        val id = String(reply, 0, 4, Charsets.US_ASCII)
        val n = ByteBuffer.wrap(reply, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return when (id) {
            "OKAY" -> true to ""
            "FAIL" -> if (n < 0 || reply.size >= 8 + n) false to String(reply, 8, maxOf(0, minOf(n, reply.size - 8)), Charsets.UTF_8) else null to ""
            else -> false to "unexpected answer from the car's ADB ($id)"
        }
    }

    /** For tests that share the one connection: drops it, so the next command connects again. */
    @Synchronized
    internal fun resetForTest() { close(); absentUntil = 0L }

    // ---------------------------------------------------------------- the reverse bridge

    @Volatile private var reverseOn = false
    @Volatile private var reverseGen = 0
    @Volatile var reverseStatus: String = ""
        private set
    /** Started by ReverseAuto (the car joined a Wi-Fi it has an address for), not by the owner's switch. */
    @Volatile var reverseAuto = false
        private set
    /** The address the running bridge connects to ("host:port"), or "". */
    @Volatile var reverseTarget = ""
        private set

    /**
     * For a computer the car can reach but that can't reach the car (the ICC's firewall refuses incoming
     * connections): Nova connects out to [host]:[port], where tools/icc-adb-relay.py waits, and joins that
     * connection to adbd. On the computer, `adb connect 127.0.0.1:5555`. One spare connection is kept
     * waiting so a new adb session finds one, and it keeps retrying while it runs. Stops after [minutes], open sessions
     * included. [onConnected] runs each time the computer answers.
     */
    fun startReverse(host: String, port: Int = 7001, minutes: Int = 30, auto: Boolean = false, onConnected: (() -> Unit)? = null) {
        val gen = ++reverseGen                      // a new start replaces a running one
        reverseOn = true; reverseAuto = auto; reverseTarget = "$host:$port"
        reverseStatus = "Connecting to $host:$port…"
        closeAll(reverseSockets)                    // the one it replaces, with its sessions
        val until = System.currentTimeMillis() + minutes * 60_000L
        fun live() = reverseOn && gen == reverseGen && System.currentTimeMillis() < until
        thread(name = "adb-reverse-limit", isDaemon = true) {
            while (live()) Thread.sleep(2000)
            if (gen == reverseGen) stopReverse()    // the time is over: the waiting connection and running sessions too
        }
        thread(name = "adb-reverse", isDaemon = true) {
            var wait = 3000L
            while (live()) {
                try {
                    val pc = Socket()
                    pc.connect(InetSocketAddress(host, port), 3000)
                    if (!track(reverseSockets, pc) { live() }) break
                    reverseStatus = "Connected to $host:$port: waiting for adb there"
                    wait = 3000L
                    runCatching { onConnected?.invoke() }
                    // Join to adbd only once the computer sends the first bytes (its adb's hello).
                    val first = ByteArray(4096)
                    pc.soTimeout = 0
                    val n = pc.getInputStream().read(first)
                    if (n <= 0 || !live()) { pc.close(); continue }
                    var up: Socket? = null
                    val deadline = System.currentTimeMillis() + 15_000
                    while (up == null) {
                        up = runCatching { Socket("127.0.0.1", PORT) }.getOrNull()
                        if (up == null) { if (System.currentTimeMillis() > deadline) break; Thread.sleep(1000) }
                    }
                    if (up == null) { pc.close(); reverseStatus = "adbd isn't answering on the car"; continue }
                    if (!track(reverseSockets, up) { live() }) { pc.close(); break }
                    up.getOutputStream().write(first, 0, n)
                    reverseStatus = "Connected: adb session running ($host:$port)"
                    pipe(pc, up); pipe(up, pc)
                } catch (e: Throwable) {
                    if (!live()) break
                    reverseStatus = "Retrying… can't reach $host:$port yet (is icc-adb-relay.py running?)"
                    Thread.sleep(wait); wait = (wait * 2).coerceAtMost(30_000L)
                }
            }
            if (gen == reverseGen) { reverseOn = false; reverseAuto = false; reverseTarget = ""; reverseStatus = "Reverse bridge off" }
        }
    }

    fun stopReverse() {
        reverseOn = false; reverseGen++; reverseAuto = false; reverseTarget = ""; reverseStatus = "Reverse bridge off"
        closeAll(reverseSockets)
    }

    // The connections each bridge has open, so switching it off ends them too (not only new ones).
    private val reverseSockets = HashSet<Socket>()
    private val bridgeSockets = HashSet<Socket>()

    /** Notes [s] as one of [set]'s; closed at once instead (false) when the bridge was stopped meanwhile. */
    private fun track(set: HashSet<Socket>, s: Socket, live: () -> Boolean): Boolean {
        synchronized(set) {
            set.removeAll { it.isClosed }
            if (live()) { set += s; return true }
        }
        runCatching { s.close() }
        return false
    }
    private fun closeAll(set: HashSet<Socket>) {
        val open = synchronized(set) { set.toList().also { set.clear() } }
        for (s in open) runCatching { s.close() }
    }
    val reverseRunning: Boolean get() = reverseOn

    // ---------------------------------------------------------------- the Wi-Fi bridge

    @Volatile private var server: ServerSocket? = null
    @Volatile var bridgeUntil: Long = 0L
        private set
    const val BRIDGE_PORT = 5556

    /** Opens [BRIDGE_PORT] on every address and passes each connection to 127.0.0.1:9250, so a computer
     *  on the same Wi-Fi can `adb connect <car>:5556`. Anyone on that network can then use it too, so it
     *  closes by itself after [minutes], with every connection made through it. */
    fun startBridge(minutes: Int = 30) {
        stopBridge()
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), BRIDGE_PORT))
        server = ss
        bridgeUntil = System.currentTimeMillis() + minutes * 60_000L
        thread(name = "adb-bridge", isDaemon = true) {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        if (!track(bridgeSockets, client) { server === ss }) return@runCatching
                        val up = Socket("127.0.0.1", PORT)
                        if (!track(bridgeSockets, up) { server === ss }) { client.close(); return@runCatching }
                        pipe(client, up); pipe(up, client)
                    }.onFailure { runCatching { client.close() } }
                }
            }
        }
        thread(isDaemon = true) {
            while (server === ss && System.currentTimeMillis() < bridgeUntil) Thread.sleep(5000)
            if (server === ss) stopBridge()
        }
    }

    fun stopBridge() {
        runCatching { server?.close() }
        server = null
        bridgeUntil = 0L
        closeAll(bridgeSockets)
    }

    val bridgeOn: Boolean get() = server?.isClosed == false

    private fun pipe(a: Socket, b: Socket) = thread(isDaemon = true) {
        runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
        runCatching { a.close() }; runCatching { b.close() }
    }
}

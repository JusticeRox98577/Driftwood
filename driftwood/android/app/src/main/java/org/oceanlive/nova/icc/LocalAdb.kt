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
    /** Early head unit software's adbd listens here instead (a unit built in March 2023). Tried only while [PORT] refuses. */
    const val EARLY_PORT = 5555
    /** The port adbd last answered on (the bridges use it). */
    @Volatile private var port = PORT
    /** Early head unit software: adbd answered on [EARLY_PORT]. */
    val early: Boolean get() = port == EARLY_PORT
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
    class StreamTimeout(message: String, /** What the command had printed until then. */ val partial: String = "") : java.io.IOException(message)

    /** Pure: a failed command as text: what it printed until then ([StreamTimeout]), and why it ended. */
    fun failedText(e: Throwable): String {
        val partial = (e as? StreamTimeout)?.partial.orEmpty()
        return partial + (if (partial.isEmpty() || partial.endsWith("\n")) "" else "\n") + "(failed: ${e.message})"
    }

    /** One packet. [rest] runs after its first byte (sets the time-out for the rest of the packet). */
    private fun read(l: Link, inp: DataInputStream, rest: () -> Unit = {}): Packet {
        val h = ByteArray(24)
        // the first byte alone: a time-out here is between packets (the connection is still in step); a time-out
        // later in the packet leaves it out of step, so that one is an ordinary failure that closes the connection
        val first = inp.read()
        if (first < 0) throw java.io.EOFException("adbd closed the connection")
        h[0] = first.toByte()
        rest()
        try { inp.readFully(h, 1, 23) } catch (e: java.net.SocketTimeoutException) { throw java.io.IOException("cut in the middle of a packet", e) }
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
        b.int                                                    // checksum: newer adbd leave it 0, so not checked
        val magic = b.int
        // a broken connection (a packet cut in the middle) reads garbage: stop there instead of allocating it
        if (!headerOk(cmd, magic, len, maxOf(l.maxData, 256 * 1024))) throw java.io.IOException("bad packet from adbd")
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
    // The exceptions are the log reader's own connection ([logExec], HeadUnit), also kept open for good: the gear it
    // reads goes stale after 30 s, and one long command on the shared connection (a file copy, a clean-up) holds
    // everybody else up for longer than that; and the one of [follow], whose one command runs on for hours.
    private class Link {
        var sock: Socket? = null
        var inp: DataInputStream? = null
        var out: OutputStream? = null
        var nextId = 1
        /** The largest packet body adbd takes (it says so in its hello); every WRTE Nova sends fits in it. */
        var maxData = 4096
        /** Whether adbd answered the last command's OPEN: until then the command can't have run. */
        var opened = false
        fun close() {
            runCatching { sock?.close() }
            sock = null; inp = null; out = null
        }
    }
    private val shared = Link()
    private val log = Link()
    private val live = Link()

    /** Connects (retrying while adbd restarts, up to [waitMs]) and says hello. */
    private fun connect(l: Link, waitMs: Long) {
        if (l.sock?.isClosed == false) return
        answering = false                                // until it has said hello again
        val until = nowMs() + waitMs                     // monotonic: a clock set at start neither ends nor stretches the wait
        while (true) {
            try {
                greet(l, PORT)
                return
            } catch (e: java.io.IOException) {
                if (e is java.net.ConnectException && runCatching { greet(l, EARLY_PORT) }.isSuccess) return
                if (nowMs() > until) throw e
                Thread.sleep(1000)
            }
        }
    }

    /** One try on port [p]: connects and says hello; [l] is only set once adbd has answered. */
    private fun greet(l: Link, p: Int) {
        val s = Socket()
        try {
            s.connect(InetSocketAddress("127.0.0.1", p), 2000)
            val o = s.getOutputStream()
            val i = DataInputStream(s.getInputStream().buffered())
            s.soTimeout = 5000
            send(o, CNXN, 0x01000000, 256 * 1024, "host::nova\u0000".toByteArray())
            val hello = read(l, i)
            if (hello.cmd == AUTH) throw IllegalStateException("adbd wants a key (the car would ask to Allow)")
            if (hello.cmd != CNXN) throw IllegalStateException("unexpected reply 0x" + Integer.toHexString(hello.cmd))
            l.maxData = hello.arg1.coerceIn(4096, 256 * 1024)
            l.sock = s; l.inp = i; l.out = o
            port = p
            absentUntil = 0L
            answering = true
        } finally {
            if (l.sock !== s) runCatching { s.close() }          // a failed hello never leaves its socket open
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

    /** Pure: whether a failed exec that really waited [waitMs] for adbd shows there is no adbd (refused for the whole wait). */
    fun showsAbsent(e: Throwable, waitMs: Long): Boolean =
        waitMs >= ABSENT_PROOF_MS && generateSequence(e) { it.cause }.take(5).any { it is java.net.ConnectException }

    /** Whether adbd is known to be missing right now (a recent long wait was refused throughout). */
    fun knownAbsent(): Boolean = nowMs() < absentUntil

    /** Whether adbd answered the last time anything connected to it. Never asks, never blocks: for what is only shown. */
    @Volatile var answering = false
        private set

    /** Forgets a remembered "no adbd" (the ADB screen's check, asked by the owner). */
    fun forgetAbsent() { absentUntil = 0L }

    /** Whether adbd answers without a key (waits up to 12 s while it restarts). */
    fun available(): Boolean {
        if (knownAbsent()) return false
        return runCatching { exec("echo ok", 5000, waitMs = 12_000).trim() == "ok" }.getOrDefault(false)
    }

    /** [available] for the log reader: over its own connection, so it never waits behind another command. */
    fun logAvailable(): Boolean {
        if (knownAbsent()) return false
        return runCatching { logExec("echo ok", 5000, waitMs = 12_000).trim() == "ok" }.getOrDefault(false)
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
     * retried once on a new one, unless [retry] is false (a command that mustn't run twice; it's still sent once more
     * when the kept connection turned out dead before adbd took the command: it can't have run then). [timeoutMs] is
     * how long the command may say nothing; [totalMs] how long it may take altogether, so one that never stops printing
     * ("logcat", "top") can't hold every other command up for good ([StreamTimeout], with what it printed). Output past
     * [limit] ends the command. A car known to have no adbd ([knownAbsent]) fails at once.
     */
    fun exec(command: String, timeoutMs: Int = 60_000, limit: Int = 8 * 1024 * 1024, waitMs: Long = 15_000, retry: Boolean = true,
             totalMs: Long = timeoutMs * 2L, before: () -> Unit = {}): String = execOn(shared, command, timeoutMs, limit, waitMs, retry, totalMs, before)

    /** Runs [block] while no other caller's [exec] or [push] can run (they wait); [exec] inside it is fine. */
    fun <T> locked(block: () -> T): T = synchronized(shared) { block() }

    /** [exec] over the log reader's own connection (HeadUnit). */
    fun logExec(command: String, timeoutMs: Int, waitMs: Long = 15_000): String =
        execOn(log, command, timeoutMs, 8 * 1024 * 1024, waitMs, true, timeoutMs * 2L)

    /**
     * One command that runs on (the car's key lines, icc/CarKeyLogReader.kt), over a connection of its own: nobody else
     * ever waits for it. [onStart] runs once adbd has started it, [onText] gets what it prints as it comes. After every
     * packet, and every [lookMs] without one, [keep] is asked whether to go on. Ends only its stream, never the connection
     * (closing that would restart adbd), so the command must end by itself when its input does. The connection kept from the
     * last one may have died since (adbd restarted while nobody read): then once more on a new one. Returns whether adbd had
     * started it. Blocking.
     */
    fun follow(command: String, keep: () -> Boolean, onStart: () -> Unit = {}, waitMs: Long = 12_000, lookMs: Int = 1_000, onText: (String) -> Unit): Boolean {
        var began = false
        synchronized(live) {
            for (attempt in 0..1) {
                if (knownAbsent()) return began
                val kept = live.sock?.isClosed == false
                val from = nowMs()
                try {
                    connect(live, waitMs)
                    followOn(live, command, keep, { began = true; onStart() }, lookMs, onText)
                    return began
                } catch (e: java.io.IOException) {
                    live.close()
                    if (showsAbsent(e, nowMs() - from)) absentUntil = nowMs() + ABSENT_TTL_MS
                    if (!kept || began || !keep()) return began
                } catch (e: Throwable) {
                    live.close()                                    // never keep a connection stopped mid-packet
                    throw e
                }
            }
        }
        return began
    }

    private fun followOn(l: Link, command: String, keep: () -> Boolean, onStart: () -> Unit, lookMs: Int, onText: (String) -> Unit) {
        val s = l.sock!!; val i = l.inp!!; val o = l.out!!
        val local = l.nextId++
        val startBy = nowMs() + FOLLOW_ANSWER_MS
        var remote = 0
        send(o, OPEN, local, 0, "shell:$command\u0000".toByteArray())
        // (not ended before adbd said which stream it is: it couldn't be told which one to close)
        while (remote == 0 || keep()) {
            s.soTimeout = lookMs
            val p = try { read(l, i) { s.soTimeout = FOLLOW_ANSWER_MS.toInt() } } catch (e: java.net.SocketTimeoutException) {
                if (remote == 0 && nowMs() > startBy) throw java.io.IOException("adbd didn't start it", e)
                continue
            }
            if (p.arg1 != local) continue                           // a late packet of an earlier stream
            when (p.cmd) {
                OKAY -> if (remote == 0) { remote = p.arg0; onStart() }
                WRTE -> { send(o, OKAY, local, p.arg0); onText(String(p.data, Charsets.UTF_8)) }
                CLSE -> { runCatching { send(o, CLSE, local, remote) }; return }
            }
        }
        send(o, CLSE, local, remote)
    }
    /** How long adbd may take to start [follow]'s command, and to finish a packet it began. */
    private const val FOLLOW_ANSWER_MS = 10_000L

    private fun execOn(l: Link, command: String, timeoutMs: Int, limit: Int, waitMs: Long, retry: Boolean, totalMs: Long,
                       before: () -> Unit = {}): String = synchronized(l) {
        before()                                                 // it may have waited its turn: throws where it isn't wanted any more
        for (attempt in 0..1) {
            if (knownAbsent()) throw java.net.ConnectException("this car's ADB isn't answering")
            val kept = l.sock?.isClosed == false
            l.opened = false
            val from = nowMs()
            try {
                connect(l, waitMs)
                return stream(l, command, timeoutMs, limit, totalMs)
            } catch (e: StreamTimeout) {
                throw e                                          // the connection is fine: kept, and the command not run twice
            } catch (e: java.io.IOException) {
                l.close()
                if (showsAbsent(e, nowMs() - from)) { absentUntil = nowMs() + ABSENT_TTL_MS; throw e }   // no point retrying
                if (attempt == 1 || !(retry || (kept && !l.opened))) throw e
            } catch (e: Throwable) {
                l.close()                                        // never keep a connection stopped mid-packet
                throw e
            }
        }
        error("unreachable")
    }

    private fun stream(l: Link, command: String, timeoutMs: Int, limit: Int, totalMs: Long): String {
        val s = l.sock!!; val i = l.inp!!; val o = l.out!!
        val end = nowMs() + totalMs
        val local = l.nextId++
        s.soTimeout = timeoutMs
        send(o, OPEN, local, 0, "shell:$command\u0000".toByteArray())
        val result = ByteArrayOutputStream()
        var remote = 0
        fun cut(why: String): Nothing {
            // between packets: drop this stream only (its late packets are skipped by the next command, as below) and
            // keep the connection
            runCatching { send(o, CLSE, local, remote) }
            throw StreamTimeout("$why: $command".take(200), result.toString("UTF-8"))
        }
        while (true) {
            val left = end - nowMs()
            if (left <= 0) cut("not finished within $totalMs ms")
            s.soTimeout = minOf(timeoutMs.toLong(), left).toInt().coerceAtLeast(1)
            val p = try { read(l, i) { s.soTimeout = timeoutMs } } catch (e: java.net.SocketTimeoutException) {
                cut(if (left <= timeoutMs) "not finished within $totalMs ms" else "no answer within $timeoutMs ms")
            }
            if (p.arg1 != local && p.cmd != CNXN) continue          // a late packet of an earlier stream
            when (p.cmd) {
                OKAY -> { remote = p.arg0; l.opened = true }
                WRTE -> {
                    result.write(p.data)
                    if (result.size() >= limit) { runCatching { send(o, CLSE, local, remote) }; break }   // enough: end the command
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
    fun push(file: java.io.File, remote: String, mode: Int = 0x81A4, timeoutMs: Int = 120_000, progress: (Long) -> Unit = {}): Unit = synchronized(shared) {
        for (attempt in 0..1) {
            try {
                connect(shared, 15_000)
                pushOn(file, remote, mode, timeoutMs, progress)
                return
            } catch (e: java.io.IOException) {
                shared.close()
                if (attempt == 1) throw e
            } catch (e: Throwable) {
                shared.close()                                   // the sync stream is in an unknown state: start over next time
                throw e
            }
        }
    }

    private fun pushOn(file: java.io.File, remote: String, mode: Int, timeoutMs: Int, progress: (Long) -> Unit) {
        val l = shared
        val s = l.sock!!; val i = l.inp!!; val o = l.out!!
        s.soTimeout = timeoutMs
        val local = l.nextId++
        send(o, OPEN, local, 0, "sync:\u0000".toByteArray())
        var remoteId = 0
        while (remoteId == 0) {
            val p = read(l, i)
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
                val p = read(l, i)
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
        val chunk = minOf(SYNC_DATA_MAX, l.maxData - 8)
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
            val p = read(l, i)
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
    internal fun resetForTest() {
        synchronized(shared) { shared.close() }
        synchronized(log) { log.close() }
        synchronized(live) { live.close() }
        absentUntil = 0L
    }

    // ---------------------------------------------------------------- the bridges' open sessions

    /**
     * The sockets one bridge run has open. Switching the bridge off, its time limit or a new run closes them all, so
     * no computer keeps its shell on the car after that; a socket that turns up later is closed at once.
     */
    internal class Sockets {
        private val open = HashSet<Socket>()
        private var closed = false
        /** Keeps [s] to be closed by [closeAll]; false (and [s] closed) when that already happened. */
        fun add(s: Socket): Boolean {
            val kept = synchronized(open) { if (closed) false else { open.add(s); true } }
            if (!kept) runCatching { s.close() }
            return kept
        }
        /** Closes [s] and forgets it. */
        fun drop(s: Socket) { synchronized(open) { open.remove(s) }; runCatching { s.close() } }
        fun closeAll() { synchronized(open) { closed = true }; dropAll() }
        /** Closes what is open now; later ones are still taken (the car left the network for a moment). */
        fun dropAll() { synchronized(open) { open.toList().also { open.clear() } }.forEach { runCatching { it.close() } } }
    }

    /** Time since boot for the bridges' limits: a clock set while a bridge is on must not move its end. */
    private fun sinceBoot(): Long = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(nowMs())

    // ---------------------------------------------------------------- the reverse bridge

    /** startReverse's minutes for a bridge without a time limit (a year). */
    const val NO_LIMIT = 365 * 24 * 60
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

    /** The one adbd connection the reverse bridge keeps across the computer's connections (see [AdbdKeeper]). */
    private val keeper = newKeeper()

    /**
     * A kept adbd connection of its own, for another bridge that joins computers to adbd (Developer options' "ADB to my
     * computer", [AdbBridge]). Each bridge has its own: a keeper serves one computer at a time, a newer one replaces it.
     */
    fun newKeeper() = AdbdKeeper { connectAdbd(15_000) }

    /**
     * Serves one computer connection [pc] whose adb hello is [hello] on [keeper]. An adbd that asks for a key: on that same
     * connection, joined as it is and kept in [sockets], so the computer answers the key and waits for Allow. Never on a
     * second adbd connection: each one that closes makes adbd restart. Any other failure (adbd away, or gone before its
     * hello) closes the computer's connection, and adb there connects again. Blocks until the computer's connection ends.
     */
    internal fun serveComputer(keeper: AdbdKeeper, pc: Socket, hello: ByteArray, sockets: Sockets) {
        keeper.serve(pc, hello, onKey = { k ->
            if (sockets.add(k.sock) && runCatching { pc.getOutputStream().write(k.auth) }.isSuccess) {
                val a = pipe(pc, k.sock, sockets); val b = pipe(k.sock, pc, sockets)
                a.join(); b.join()
            }
            sockets.drop(k.sock)
        })
        sockets.drop(pc)
    }

    /** A new connection to adbd, retried every second while it restarts, up to [waitMs]. */
    private fun connectAdbd(waitMs: Long): Socket {
        val until = sinceBoot() + waitMs
        while (true) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress("127.0.0.1", port), 2000)   // the port adbd last answered on
                return s
            } catch (e: java.io.IOException) {
                runCatching { s.close() }
                if (sinceBoot() > until) throw e
                Thread.sleep(1000)
            }
        }
    }

    /**
     * Keepalive on the connected [s]. Java's waits two hours, so the kernel's own timers are set (30 s idle, then every
     * 10 s, 6 tries: a computer or Wi-Fi that is gone is noticed in about 90 s instead of never). Best effort.
     */
    internal fun keepAlive(s: Socket) {
        runCatching { s.keepAlive = true }
        runCatching {
            // The socket's own descriptor, only borrowed. Not ParcelFileDescriptor.fromSocket: before Android 10 that
            // one isn't a duplicate, and closing it (or its finalizer) closes the socket.
            val fd = (s.getInputStream() as java.io.FileInputStream).fd
            // IPPROTO_TCP 6; TCP_KEEPIDLE 4, TCP_KEEPINTVL 5, TCP_KEEPCNT 6 (Linux)
            android.system.Os.setsockoptInt(fd, 6, 4, 30)
            android.system.Os.setsockoptInt(fd, 6, 5, 10)
            android.system.Os.setsockoptInt(fd, 6, 6, 6)
        }
    }

    /**
     * For a computer the car can reach but that can't reach the car (the ICC's firewall refuses incoming
     * connections): Nova connects out to [host]:[port], where tools/icc-adb-relay.py waits, and joins that
     * connection to adbd. On the computer, `adb connect 127.0.0.1:15555`. One spare connection is kept
     * waiting so a new adb session finds one, and it keeps retrying while it runs. Stops after [minutes],
     * and stopping ends the sessions too. [onConnected] runs each time the computer
     * sends its first bytes. While [here] says the car isn't on the network it was started for, it doesn't dial.
     *
     * Every computer connection rides on one kept adbd connection ([keeper]): the ICC's adbd restarts a few seconds
     * after any of its connections closes, taking every adb link with it, so the bridge never closes it for a computer
     * that leaves. A stop closes the computer's connections, so nobody can use the car's adbd through it any more, and
     * leaves only this local one open (closing it would restart adbd under CoastPlay); it goes with the process.
     */
    @Synchronized
    fun startReverse(host: String, port: Int = 7001, minutes: Int = 30, auto: Boolean = false, here: () -> Boolean = { true }, onConnected: (() -> Unit)? = null) {
        val gen = ++reverseGen                      // a new start replaces a running one
        reverseSockets.closeAll()
        val sockets = Sockets().also { reverseSockets = it }
        reverseOn = true; reverseAuto = auto; reverseTarget = "$host:$port"
        reverseStatus = "Connecting to $host:$port…"
        val until = sinceBoot() + minutes * 60_000L
        fun live() = reverseOn && gen == reverseGen && sinceBoot() < until
        thread(name = "adb-reverse", isDaemon = true) {
            var wait = 3000L
            while (live()) {
                if (!runCatching(here).getOrDefault(false)) {
                    reverseStatus = "Waiting for the network it was started on"
                    Thread.sleep(3000); continue
                }
                val pc = Socket()
                try {
                    if (!sockets.add(pc)) break
                    pc.keepAlive = true
                    pc.connect(InetSocketAddress(host, port), 3000)
                    reverseStatus = "Connected to $host:$port: waiting for adb there"
                    keepAlive(pc)
                    // Join to adbd only once the computer sends adb's hello. A stop, the limit or keepalive ends this wait.
                    val hello = keeper.readHello(pc.getInputStream())
                    // closed without a word (another program on that port, the relay stopping): the wait below grows
                    if (hello == null || !live()) throw java.io.IOException("closed before adb said anything")
                    wait = 3000L
                    runCatching { onConnected?.invoke() }
                    reverseStatus = "Connected: adb session running ($host:$port)"
                    thread(name = "adb-reverse-session", isDaemon = true) {
                        try { serveComputer(keeper, pc, hello, sockets) } catch (_: Throwable) { } finally { sockets.drop(pc) }
                    }
                } catch (e: Throwable) {
                    sockets.drop(pc)
                    if (!live()) break
                    reverseStatus = "Retrying… can't reach $host:$port yet (is icc-adb-relay.py running?)"
                    Thread.sleep(wait); wait = (wait * 2).coerceAtMost(30_000L)
                }
            }
            endReverse(gen)
        }
        // the time limit ends the sessions already joined as well, not just new ones
        thread(name = "adb-reverse-limit", isDaemon = true) {
            while (live()) Thread.sleep((until - sinceBoot()).coerceIn(1L, 5_000L))
            endReverse(gen)
        }
    }

    @Volatile private var reverseSockets = Sockets()

    /** Ends run [gen], unless a newer one took over (that one closed its sockets already). */
    @Synchronized private fun endReverse(gen: Int) { if (gen == reverseGen) stopReverse() }

    @Synchronized fun stopReverse() {
        reverseOn = false; reverseGen++; reverseAuto = false; reverseTarget = ""; reverseStatus = "Reverse bridge off"
        reverseSockets.closeAll()
    }
    val reverseRunning: Boolean get() = reverseOn

    // ---------------------------------------------------------------- the Wi-Fi bridge

    @Volatile private var server: ServerSocket? = null
    @Volatile private var bridgeSockets = Sockets()
    const val BRIDGE_PORT = 5556

    /** Opens [BRIDGE_PORT] on every address and passes each connection to 127.0.0.1:9250, so a computer
     *  on the same Wi-Fi can `adb connect <car>:5556`. Anyone on that network can then use it too, so it
     *  closes by itself after [minutes], with every session it carries. */
    @Synchronized
    fun startBridge(minutes: Int = 30) {
        stopBridge()
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), BRIDGE_PORT))
        val sockets = Sockets()
        server = ss; bridgeSockets = sockets
        val until = sinceBoot() + minutes * 60_000L
        thread(name = "adb-bridge", isDaemon = true) {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                if (!sockets.add(client)) break
                thread(isDaemon = true) {
                    runCatching {
                        val up = Socket("127.0.0.1", port)
                        if (sockets.add(up)) { pipe(client, up, sockets); pipe(up, client, sockets) }
                    }.onFailure { sockets.drop(client) }
                }
            }
        }
        thread(isDaemon = true) {
            while (server === ss && sinceBoot() < until) Thread.sleep((until - sinceBoot()).coerceIn(1L, 5_000L))
            synchronized(this) { if (server === ss) stopBridge() }
        }
    }

    /** Closes the listener and every session it accepted. */
    @Synchronized
    fun stopBridge() {
        runCatching { server?.close() }
        server = null
        bridgeSockets.closeAll()
    }

    val bridgeOn: Boolean get() = server?.isClosed == false

    private fun pipe(a: Socket, b: Socket, sockets: Sockets) = thread(isDaemon = true) {
        runCatching { a.getInputStream().copyTo(b.getOutputStream()) }
        sockets.drop(a); sockets.drop(b)
    }
}

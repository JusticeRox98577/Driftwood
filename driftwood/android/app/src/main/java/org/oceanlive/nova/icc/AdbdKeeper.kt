package org.oceanlive.nova.icc

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * The reverse bridge's side of adbd: ONE connection to the car's adbd, kept across the computer's connections.
 *
 * The ICC's adbd exits a few seconds after any of its TCP connections closes, and init then kills every adb link to it
 * (CoastPlay's, Driftwood's own LocalAdb, the bridge). A plain pipe per computer connection closes an adbd connection each
 * time adb on the computer drops its socket (`adb disconnect`, `adb connect` again, kill-server, an offline device being
 * retried, the Wi-Fi going), so adbd restarted under the next session: "device", the first command works, the next is
 * "offline" / "error: closed" (field 2026-12-15 21:00-21:15). So the bridge keeps the adbd connection and the computer's
 * connections come and go on top of it: a later computer gets adbd's own hello (kept from the first), every stream gets an
 * id of the keeper's own on the adbd side, and a computer that leaves has its streams closed with CLSE instead of the
 * connection. Only when adbd itself ends the connection is the computer's closed too, so adb there connects again.
 *
 * [connect] opens a new connection to adbd (retrying while it restarts). Blocking: [serve] runs on the caller's thread.
 */
class AdbdKeeper(private val connect: () -> Socket) {
    companion object {
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43
        const val MAX_BODY = 16 * 1024 * 1024
        /** The largest packet adbd may send: every adb since 2015 takes it, so a later computer with an older adb can too. */
        const val MAX_DATA = 256 * 1024

        /** Pure: a packet with its checksum (byte sum) and magic. */
        fun packet(cmd: Int, a0: Int, a1: Int, body: ByteArray = ByteArray(0)): ByteArray =
            ByteBuffer.allocate(24 + body.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(cmd).putInt(a0).putInt(a1).putInt(body.size).putInt(body.sumOf { it.toInt() and 0xff })
                .putInt(cmd xor -1).put(body).array()

        /** One packet: [cmd, arg0, arg1] and the body. Throws when the stream isn't adb packets (out of step). */
        fun read(inp: DataInputStream): Pair<IntArray, ByteArray> {
            val h = ByteArray(24)
            inp.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int
            b.int
            val magic = b.int
            if (!LocalAdb.headerOk(cmd, magic, len, MAX_BODY)) throw IOException("not an adb packet: out of step")
            val body = ByteArray(len)
            if (len > 0) inp.readFully(body)
            return intArrayOf(cmd, a0, a1) to body
        }
    }

    /** The kept adbd connection. */
    private inner class Link(val sock: Socket) {
        val inp = DataInputStream(sock.getInputStream().buffered(65536))
        val out: OutputStream = sock.getOutputStream()
        var hello: ByteArray = ByteArray(0)
        @Volatile var dead = false
        fun send(p: ByteArray) = synchronized(this) { out.write(p); out.flush() }
    }

    /** One computer connection: its stream ids and ours. */
    private class Client(val sock: Socket) {
        val out: OutputStream = sock.getOutputStream()
        val ids = HashMap<Int, Int>()          // theirs -> ours
        val theirs = HashMap<Int, Int>()       // ours -> theirs
        val remote = HashMap<Int, Int>()       // ours -> adbd's
        val ended = HashSet<Int>()             // ours, closed
        @Volatile var closed = false
        fun send(p: ByteArray) = synchronized(this) { out.write(p); out.flush() }
    }

    /**
     * adbd asked for a key on [sock], with the packet [auth]. The socket is still open: closing it would make adbd restart
     * before the key is answered or Allow is tapped.
     */
    class Keyed(val sock: Socket, val auth: ByteArray)

    private val lock = Any()
    private var link: Link? = null
    private var client: Client? = null
    private var nextId = 1
    /** adbd connections opened so far, for the status line and tests. */
    @Volatile var connections = 0
        private set
    /** Why the last adbd connection ended, or "". */
    @Volatile var lastEnd = ""
        private set

    private fun newId(): Int = synchronized(lock) { val i = nextId; nextId = if (nextId >= 0x7ffffff0) 1 else nextId + 1; i }

    private fun ours(c: Client, theirs: Int): Int = synchronized(lock) {
        c.ids.getOrPut(theirs) { newId().also { c.theirs[it] = theirs } }
    }

    /**
     * Serves one computer connection [pc] whose first packet, adb's hello, is [hello] (a CNXN). Returns when that
     * connection ends, with [pc] closed. False when this isn't for the keeper, and nothing was sent to the computer then:
     * a hello that isn't a CNXN, or an adbd that isn't there. An adbd that asks for a key has that connection handed to
     * [onKey] first, which owns it from then on (the caller pipes the computer to that one, never to a second). [used]
     * runs for every packet the computer sends.
     */
    fun serve(pc: Socket, hello: ByteArray, onKey: (Keyed) -> Unit = { runCatching { it.sock.close() } }, used: () -> Unit = {}): Boolean {
        val cmd = ByteBuffer.wrap(hello, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (hello.size < 24 || cmd != CNXN) return false
        val c = Client(pc)
        var keyed: Keyed? = null
        val l = synchronized(this) {                                   // one adbd connection made at a time
            (link?.takeIf { !it.dead } ?: open(hello) { keyed = it })?.also { got ->
                runCatching { c.send(got.hello) }.onFailure { return true }  // the computer left already; the link stays
                val old = synchronized(lock) { client.also { client = c } }
                if (old != null) detach(got, old)
            }
        }
        if (l == null) { keyed?.let(onKey); return false }              // not under the lock: it lasts as long as the session
        try {
            val inp = DataInputStream(pc.getInputStream().buffered(65536))
            while (!c.closed && !l.dead) {
                val (f, body) = read(inp)
                used()
                var a0 = f[1]
                when (f[0]) {
                    // 0: no stream of the computer's (it refuses one adbd opened, `adb reverse`): passed on as it is
                    OPEN, OKAY, WRTE, CLSE -> if (a0 != 0) {
                        a0 = ours(c, f[1])
                        synchronized(lock) {
                            if (f[0] == CLSE) c.ended.add(a0)
                            if (f[0] == OKAY) c.remote.getOrPut(a0) { f[2] }      // a stream adbd opened
                        }
                    }
                    CNXN -> { c.send(l.hello); continue }                // a second hello on the same socket
                }
                try { l.send(packet(f[0], a0, f[2], body)) } catch (e: IOException) { end(l, "write to adbd: ${e.message}"); break }
            }
        } catch (_: IOException) {
        }
        detach(l, c)                                                    // also when adbd ended while this one was joining
        return true
    }

    /** Connects to adbd and says [hello]; null when adbd isn't there, or wants a key: [onKey] gets that connection, open. */
    private fun open(hello: ByteArray, onKey: (Keyed) -> Unit): Link? {
        val s = runCatching { connect() }.getOrNull() ?: return null
        return try {
            runCatching { s.tcpNoDelay = true }
            val l = Link(s)
            s.soTimeout = 20_000
            val h = ByteBuffer.wrap(hello.copyOf()).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(8, h.getInt(8).coerceIn(0, MAX_DATA))
            l.send(h.array())
            while (true) {
                val (f, body) = read(l.inp)
                if (f[0] == CNXN) { l.hello = packet(f[0], f[1], f[2], body); break }
                if (f[0] == AUTH) {
                    s.soTimeout = 0                                     // Allow can take the owner longer than a hello may
                    onKey(Keyed(s, packet(f[0], f[1], f[2], body)))
                    return null
                }
            }
            s.soTimeout = 0
            connections++
            link = l
            thread(name = "adbd-keeper", isDaemon = true) { pump(l) }
            l
        } catch (e: Exception) {
            runCatching { s.close() }
            null
        }
    }

    /** adbd to the computer. Packets for streams no computer owns any more are closed (CLSE) and dropped. */
    private fun pump(l: Link) {
        var why = "adbd closed the connection"
        try {
            while (true) {
                val (f, body) = read(l.inp)
                val c = synchronized(lock) { client }
                when (f[0]) {
                    OKAY, WRTE, CLSE -> {
                        val theirs = c?.let { synchronized(lock) { it.theirs[f[2]] } }
                        if (c == null || theirs == null) {
                            if (f[0] != CLSE) l.send(packet(CLSE, f[2], f[1]))
                            continue
                        }
                        synchronized(lock) {
                            if (f[0] == OKAY) c.remote[f[2]] = f[1]
                            if (f[0] == CLSE) c.ended.add(f[2])
                        }
                        try { c.send(packet(f[0], f[1], theirs, body)) } catch (_: IOException) { detach(l, c) }
                    }
                    OPEN -> if (c == null) l.send(packet(CLSE, 0, f[1])) else runCatching { c.send(packet(f[0], f[1], f[2], body)) }
                    else -> if (c != null) runCatching { c.send(packet(f[0], f[1], f[2], body)) }
                }
            }
        } catch (e: EOFException) {
        } catch (e: IOException) {
            why = e.message ?: e.javaClass.simpleName
        }
        end(l, why)
    }

    /** The computer [c] left: its open streams are closed on adbd, the adbd connection stays. */
    private fun detach(l: Link, c: Client) {
        val open: List<Pair<Int, Int>>
        synchronized(lock) {
            if (client === c) client = null
            if (c.closed) return
            c.closed = true
            open = c.remote.filter { (ours, r) -> r != 0 && ours !in c.ended }.map { it.key to it.value }
        }
        runCatching { c.sock.close() }                  // first: a write to a computer that is gone may be blocked on it
        for ((ours, r) in open) runCatching { l.send(packet(CLSE, ours, r)) }
    }

    /** adbd's connection ended (it restarted, or a write failed): the computer's is closed too, so adb reconnects. */
    private fun end(l: Link, why: String) {
        if (l.dead) return
        l.dead = true
        lastEnd = why
        runCatching { l.sock.close() }
        val c = synchronized(lock) { client.also { client = null } }
        if (c != null) { c.closed = true; runCatching { c.sock.close() } }
    }

    /** Whether an adbd connection is kept now. */
    val kept: Boolean get() = link?.dead == false

    /** Reads adb's first packet (its hello) from [inp], or null when the computer closed first. Pure apart from reading. */
    fun readHello(inp: InputStream): ByteArray? = runCatching {
        val (f, body) = read(DataInputStream(inp))
        packet(f[0], f[1], f[2], body)
    }.getOrNull()
}

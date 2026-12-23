package org.oceanlive.nova.icc

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The camera part of the vehicle-data bridge (bridge version 2): a few fixed words on its command port
 * ([VhalBridge.PORT]), and the pictures themselves on [FRAME_PORT]. The bridge reads the picture the car's own camera
 * system makes; which view that is, Driftwood asks for separately (icc/LiveCamera.kt). Nothing here writes to the car.
 * Everything blocks: off the main thread.
 *
 * A picture on [FRAME_PORT] is big-endian `u32 length, u8 format (1 = JPEG), u16 width, u16 height, u64 time in ms`,
 * then the JPEG; one after another ([FrameStream]).
 */
object CameraBridge : CameraHold.Bridge {
    const val FRAME_PORT = 8900
    /** The first bridge version with cameras. */
    const val FIRST_VERSION = 2L
    private const val CONNECT_MS = 2_000
    private const val ANSWER_MS = 5_000
    /** The test tries both of the car's picture services and waits for a picture from each. */
    private const val PROBE_MS = 20_000
    /** More lines of an answer come right behind the first; the bridge keeps the connection open after them. */
    private const val MORE_MS = 300
    private const val MAX_LINES = 12

    /** A picture bigger than this is a broken header, not a picture (a JPEG of the car's 920 x 512 is some 100 KB). */
    const val MAX_FRAME = 4 * 1024 * 1024
    const val MAX_SIDE = 4096
    const val HEADER_LEN = 4 + 1 + 2 + 2 + 8

    /** Which of the car's two picture services the bridge reads (CAM START's number). */
    enum class Type(val code: Int) { SURROUND(1), REAR(0) }

    data class Header(val len: Int, val format: Int, val width: Int, val height: Int, val tsMillis: Long)

    /** Pure: the header in the first [HEADER_LEN] bytes of [b], or null when it can't be one (the stream is out of step). */
    fun parseHeader(b: ByteArray): Header? {
        if (b.size < HEADER_LEN) return null
        val i = java.nio.ByteBuffer.wrap(b)
        val len = i.int
        val format = i.get().toInt() and 0xff
        val w = i.short.toInt() and 0xffff
        val h = i.short.toInt() and 0xffff
        val ts = i.long
        if (len !in 1..MAX_FRAME || format != 1 || w !in 1..MAX_SIDE || h !in 1..MAX_SIDE) return null
        return Header(len, format, w, h, ts)
    }

    /** Pure: the bridge's answer to CAM START as null (started) or a line for the page. */
    fun startProblem(reply: String?): String? {
        val r = reply?.trim()
        return when {
            r == null -> LiveSession.BRIDGE_DOWN
            r.startsWith("OK") -> null
            else -> "The bridge couldn't open the camera: ${r.removePrefix("ERR").trim().take(120).ifEmpty { "no reason given" }}"
        }
    }

    /** Pure: "OK 2 2.0-cam" as (2, "2.0-cam"); null: no version in it (a bridge from before VER). */
    fun parseVersion(reply: String?): Pair<Int, String>? {
        val p = reply?.trim()?.split(Regex("\\s+")) ?: return null
        if (p[0] != "OK") return null
        return (p.getOrNull(1)?.toIntOrNull() ?: return null) to p.drop(2).joinToString(" ")
    }

    /** No text: started, and the bridge now serves [FRAME_PORT]. Only through [CameraHold], which sees to the [stop]. */
    override fun start(type: Type): CameraHold.Answer {
        val reply = ask("CAM START ${type.code}", ANSWER_MS, abortable = true)
        val problem = startProblem(reply)
        // an older bridge doesn't know the word at all (nor VER)
        return CameraHold.Answer(if (problem != null && reply != null && version() == null) NO_CAMERAS else problem, heard = reply != null)
    }
    const val NO_CAMERAS = "This car data bridge has no cameras yet. It needs version 2."

    /** One picture from each service, and what it was like (all the lines the bridge answers). */
    override fun probe(): CameraHold.Answer = ask("CAM PROBE", PROBE_MS, MAX_LINES, abortable = true)?.trim().let { CameraHold.Answer(it, it != null) }

    /**
     * Gives the camera back to the car. An "ERR" is tried again a few times and then believed: the bridge has nothing to
     * stop (an older one, or none started).
     */
    override fun stop(): CameraHold.Stopped {
        val reply = try { exchange("CAM STOP", ANSWER_MS, 1, false) } catch (e: java.net.ConnectException) { return CameraHold.Stopped.NO_BRIDGE }
            catch (e: java.io.IOException) { null }
        if (reply == null) return CameraHold.Stopped.NO
        if (reply.startsWith("OK") || ++refusals >= MAX_REFUSALS) { refusals = 0; return CameraHold.Stopped.YES }
        return CameraHold.Stopped.NO
    }
    private var refusals = 0
    private const val MAX_REFUSALS = 3

    override fun abort() { runCatching { waiting?.close() } }
    /** The connection of a [start] or [probe] that is waiting for its answer. */
    @Volatile private var waiting: Socket? = null

    fun status(): String? = ask("CAM STATUS", ANSWER_MS)?.trim()
    fun version(): Pair<Int, String>? = parseVersion(ask("VER", ANSWER_MS))

    /** One line to the bridge; its answer (up to [lines] lines), or null when there is none. */
    private fun ask(line: String, answerMs: Int, lines: Int = 1, abortable: Boolean = false): String? =
        runCatching { exchange(line, answerMs, lines, abortable) }.getOrNull()

    private fun exchange(line: String, answerMs: Int, lines: Int, abortable: Boolean): String? = Socket().use { s ->
        if (abortable) waiting = s
        try {
            s.connect(InetSocketAddress(VhalBridge.HOST, port), CONNECT_MS)
            s.soTimeout = answerMs
            s.getOutputStream().apply { write((line + "\n").toByteArray(Charsets.US_ASCII)); flush() }
            val r = s.getInputStream().bufferedReader()
            val out = ArrayList<String>()
            out += r.readLine() ?: return@use null
            s.soTimeout = MORE_MS
            while (out.size < lines) out += (try { r.readLine() } catch (e: java.net.SocketTimeoutException) { null }) ?: break
            out.joinToString("\n")
        } finally { if (abortable && waiting === s) waiting = null }
    }
    /** The bridge's command port (another one in tests). */
    @Volatile internal var port = VhalBridge.PORT
}

/**
 * The pictures from the bridge: one thread reads them, another hands the newest to [show] (it decodes and draws). A slow
 * screen skips pictures, it never falls behind: only the newest one waits. Connects again by itself until [close].
 * Three buffers go round, so nothing is allocated per picture.
 */
internal class FrameStream(
    private val host: String = VhalBridge.HOST,
    private val port: Int = CameraBridge.FRAME_PORT,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    /** Whether the picture could be drawn. The array holds [CameraBridge.Header.len] bytes of it, from 0. */
    private val show: (ByteArray, CameraBridge.Header) -> Boolean,
) : AutoCloseable {
    private class Buffer { var data = ByteArray(0); var header: CameraBridge.Header? = null }

    private val lock = Object()
    private val free = ArrayDeque(listOf(Buffer(), Buffer(), Buffer()))
    private var newest: Buffer? = null
    private val drawing = Any()
    @Volatile private var closed = false
    @Volatile private var socket: Socket? = null

    @Volatile var connected = false; private set
    /** When the last picture was drawn ([now]'s clock); 0: none. */
    @Volatile var lastAt = 0L; private set
    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    /** How old the last picture was when it was drawn; null when its time can't be right (another clock). */
    @Volatile var behindMs: Long? = null; private set
    @Volatile private var firstAt = 0L
    @Volatile private var shown = 0L
    @Volatile private var skipped = 0L

    fun start(): FrameStream {
        Thread({ while (!closed) { runCatching { readAll() }; connected = false; if (!closed) pause() } }, "camera-read").apply { isDaemon = true; start() }
        Thread({ while (!closed) { val b = take() ?: break; runCatching { draw(b) }; give(b) } }, "camera-draw").apply { isDaemon = true; start() }
        return this
    }

    /** Waits for a picture that is being drawn. */
    fun settle() = synchronized(drawing) { }

    override fun close() {
        synchronized(lock) { closed = true; lock.notifyAll() }
        runCatching { socket?.close() }                         // ends a read that is waiting
        settle()                                                // none is drawn after this
    }

    /** "312 pictures at 14 a second, 5 skipped, 920x512, 90 ms behind". */
    fun summary(): String {
        if (shown == 0L) return "no picture" + (if (connected) " (connected)" else " (not connected)")
        val secs = (lastAt - firstAt) / 1000.0
        val rate = if (secs > 0.5) "%.0f".format(java.util.Locale.US, (shown - 1) / secs) else "?"
        return "$shown pictures at $rate a second, $skipped skipped, ${width}x$height, ${behindMs ?: "?"} ms behind"
    }

    private fun pause() = synchronized(lock) { if (!closed) lock.wait(RECONNECT_MS) }

    private fun readAll() = Socket().use { s ->
        socket = s
        if (closed) return@use
        s.connect(InetSocketAddress(host, port), CONNECT_MS)
        s.tcpNoDelay = true
        s.soTimeout = QUIET_MS
        connected = true
        val inp = DataInputStream(s.getInputStream().buffered(64 * 1024))
        val head = ByteArray(CameraBridge.HEADER_LEN)
        while (!closed) {
            inp.readFully(head)
            val h = CameraBridge.parseHeader(head) ?: return@use      // out of step: start over on a new connection
            val b = synchronized(lock) { free.removeFirst() }
            var whole = false
            try {
                if (b.data.size < h.len) b.data = ByteArray(h.len + h.len / 4)
                inp.readFully(b.data, 0, h.len)
                whole = true
            } finally { if (!whole) give(b) }
            b.header = h
            synchronized(lock) {
                newest?.let { free.addLast(it); skipped++ }     // it was never drawn: this one is newer
                newest = b
                lock.notifyAll()
            }
        }
    }

    private fun take(): Buffer? = synchronized(lock) {
        while (newest == null && !closed) lock.wait()
        if (closed) null else newest.also { newest = null }
    }

    private fun give(b: Buffer) = synchronized(lock) { free.addLast(b) }

    private fun draw(b: Buffer): Unit = synchronized(drawing) {
        val h = b.header ?: return
        if (closed || !show(b.data, h)) return
        width = h.width; height = h.height
        behindMs = (wallClock() - h.tsMillis).takeIf { it in 0..60_000 }
        shown++
        lastAt = now()
        if (firstAt == 0L) firstAt = lastAt
    }

    companion object {
        private const val CONNECT_MS = 2_000
        private const val RECONNECT_MS = 500L
        /** Nothing at all on an open connection for this long: it is made anew. */
        private const val QUIET_MS = 5_000
    }
}

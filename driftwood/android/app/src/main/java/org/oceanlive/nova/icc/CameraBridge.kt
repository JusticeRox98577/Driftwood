package org.oceanlive.nova.icc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The surround-view camera over the vehicle-data bridge (bridge v2, "CAM"). The bridge, running in the OTA app's
 * system_app domain, captures the ADAS composited view from EVS and serves JPEG frames; Driftwood receives them here
 * and draws them (ui/SurroundCamera). The bridge is the owner's binary; this is only the receiver.
 *
 * - Control (a fixed set of verbs) goes to the bridge's command port, [VhalBridge.PORT] (8899), one line per
 *   connection, as everything else does: `CAM PROBE`, `CAM START <type>`, `CAM STOP`, `CAM STATUS`, and `VER`.
 * - Frames come on [FRAME_PORT] (8900): big-endian `u32 len, u8 format(1=JPEG), u16 w, u16 h, u64 tsMillis`, then
 *   the JPEG. Newest wins: a slow screen drops frames, it never queues them.
 *
 * Nothing here writes to the car. Which view the ADAS produces is picked elsewhere (icc/SideCamera.kt, ICC_VIEWREQ);
 * [Type] only tells the bridge which EVS camera to read.
 */
object CameraBridge {
    const val FRAME_PORT = 8900
    private const val CONNECT_MS = 2000
    private const val CONTROL_READ_MS = 8000
    private const val FRAME_READ_MS = 4000
    /** A frame bigger than this is refused (a bad header): 8 MB covers a JPEG of the 920x512 feed many times over. */
    const val MAX_FRAME = 8 * 1024 * 1024
    const val HEADER_LEN = 4 + 1 + 2 + 8 + 2   // len, format, w, h, ts — read as a block, parsed by [parseHeader]

    /** Which EVS camera the bridge reads (CAM START <type>). */
    enum class Type(val code: Int) { SURROUND(1), REAR(0) }

    /** Pure: a frame header. [len] is the JPEG that follows. */
    data class Header(val len: Int, val format: Int, val width: Int, val height: Int, val tsMillis: Long)

    /**
     * Pure: parses the fixed [HEADER_LEN]-byte big-endian header. Returns null when it isn't a frame we can use (a
     * length that is negative, zero or over [MAX_FRAME], or not JPEG), so a desynced stream is dropped, not trusted.
     */
    fun parseHeader(b: ByteArray): Header? {
        if (b.size < HEADER_LEN) return null
        fun u(i: Int) = b[i].toLong() and 0xff
        val len = ((u(0) shl 24) or (u(1) shl 16) or (u(2) shl 8) or u(3)).toInt()
        val format = u(4).toInt()
        val w = ((u(5) shl 8) or u(6)).toInt()
        val h = ((u(7) shl 8) or u(8)).toInt()
        val ts = (u(9) shl 56) or (u(10) shl 48) or (u(11) shl 40) or (u(12) shl 32) or
            (u(13) shl 24) or (u(14) shl 16) or (u(15) shl 8) or u(16)
        if (len <= 0 || len > MAX_FRAME || format != 1) return null
        return Header(len, format, w, h, ts)
    }

    // ---- control (fixed verbs, to 8899) ----

    /** One control line to the bridge; the first reply line, or null (no bridge / no answer). Off the main thread. */
    private fun control(line: String): String? = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(VhalBridge.HOST, VhalBridge.PORT), CONNECT_MS)
            s.soTimeout = CONTROL_READ_MS
            s.getOutputStream().apply { write((line + "\n").toByteArray()); flush() }
            s.getInputStream().bufferedReader().readLine()
        }
    }.getOrNull()

    /** Make-or-break check: does the bridge have EVS? The reply names the start code, dims and format (owner runs it in Park). */
    fun probe(): String? = control("CAM PROBE")

    fun status(): String? = control("CAM STATUS")

    /** The running bridge's version (`VER` -> "OK <code> <name>"): [first] the code, [second] the name; null if no bridge. */
    fun version(): Pair<Int, String>? {
        val r = control("VER")?.trim() ?: return null
        if (!r.startsWith("OK")) return null
        val parts = r.split(Regex("\\s+"))
        val code = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return code to parts.drop(2).joinToString(" ")
    }

    // ---- the frame stream ----

    private val latest = MutableStateFlow<Bitmap?>(null)
    /** The newest frame to draw, or null when nothing is streaming. */
    val frame: StateFlow<Bitmap?> get() = latest

    data class State(val on: Boolean, val type: Type?, val frames: Long, val message: String?)
    private val stateFlow = MutableStateFlow(State(false, null, 0, null))
    val state: StateFlow<State> get() = stateFlow

    @Volatile private var runner: Thread? = null
    @Volatile private var want: Type? = null

    /** Starts streaming [type] (CAM START, then read 8900). Idempotent; switching type restarts the stream. */
    @Synchronized fun start(type: Type) {
        if (want == type && runner?.isAlive == true) return
        stopInternal()
        want = type
        runner = thread(isDaemon = true, name = "camera-bridge") { loop(type) }
    }

    /** Stops the stream and tells the bridge to close EVS (CAM STOP). */
    @Synchronized fun stop() {
        want = null
        stopInternal()
        runCatching { control("CAM STOP") }
        latest.value = null
        stateFlow.value = State(false, null, 0, null)
    }

    private fun stopInternal() {
        val t = runner; runner = null
        t?.interrupt()
    }

    private fun loop(type: Type) {
        var frames = 0L
        try {
            if (control("CAM START ${type.code}")?.startsWith("OK") != true) {
                stateFlow.value = State(false, type, 0, "The bridge didn't start the camera."); return
            }
            stateFlow.value = State(true, type, 0, null)
            Socket().use { s ->
                s.connect(InetSocketAddress(VhalBridge.HOST, FRAME_PORT), CONNECT_MS)
                s.soTimeout = FRAME_READ_MS
                val inp = DataInputStream(s.getInputStream())
                val head = ByteArray(HEADER_LEN)
                while (want == type && !Thread.currentThread().isInterrupted) {
                    readFully(inp, head, HEADER_LEN)
                    val h = parseHeader(head) ?: break      // desynced: give up this connection, the caller may retry
                    val body = ByteArray(h.len)
                    readFully(inp, body, h.len)
                    val bmp = runCatching { BitmapFactory.decodeByteArray(body, 0, h.len) }.getOrNull() ?: continue
                    latest.value = bmp
                    frames++
                    if (frames % 15L == 0L) stateFlow.value = stateFlow.value.copy(frames = frames)
                }
            }
        } catch (e: InterruptedException) {
            // stopped
        } catch (e: Exception) {
            if (want == type) stateFlow.value = State(false, type, frames, "Camera stream ended: ${e.message}")
        } finally {
            if (want == type) { latest.value = null }
        }
    }

    /** Reads exactly [n] bytes into [b] or throws (the stream is framed, a short read means it's broken). */
    private fun readFully(inp: InputStream, b: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = inp.read(b, off, n - off)
            if (r < 0) throw java.io.EOFException("camera stream closed")
            off += r
        }
    }
}

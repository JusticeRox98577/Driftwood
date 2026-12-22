package org.oceanlive.nova.cast

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Which addresses may see and control the box, for one run of the service: each is asked about once, an allowed one may
 * connect again without a question, a blocked one gets none for the rest of the run. Only one is asked about at a
 * time, so a device that keeps connecting can't push the owner's own question away. Pure, unit-tested.
 */
class ShowQuestion {
    enum class Answer { YES, NO, ASK }

    private val allowed = HashSet<String>()
    private val blocked = HashSet<String>()
    private var asking: String? = null

    /**
     * [ip] has connected. The same address connecting again while it is asked about takes the question over. [free]: it
     * takes the screen from nobody; an allowed one that would is asked about again, by the same rule.
     */
    @Synchronized fun arrived(ip: String, free: Boolean = true): Answer {
        if (ip in allowed && free) return Answer.YES
        if (ip.isEmpty() || ip in blocked || (asking != null && asking != ip)) return Answer.NO
        asking = ip
        return Answer.ASK
    }

    /** The owner's answer about [ip]; null when none came (it may ask again). */
    @Synchronized fun answered(ip: String, ok: Boolean?) {
        if (ok == true) { allowed += ip; blocked -= ip } else if (ok == false) { blocked += ip; allowed -= ip }
        if (asking == ip) asking = null
    }
}

/**
 * Nova Link: an AI box shows its screen on the Ocean's ICC, Nova to Nova, over the local Wi-Fi.
 *
 * The box (CastService) listens on [PORT] and announces itself on the network as [SERVICE_TYPE]; the ICC
 * (BoxViewActivity) finds it, connects, and gets:
 *   "NVLK", width u16, height u16, then frames: length i32, flags i32 (1 = codec config), H.264 bytes.
 * The ICC sends touches back: kind u8 (1 down, 2 move, 3 up), x f32, y f32 (0..1 of the box's picture).
 * Plain TCP on the owner's own network (a phone hotspot or home Wi-Fi), like screen mirroring apps. Not encrypted: the
 * box asks its owner about every new address ([ShowQuestion]) before it sends or takes anything.
 */
object CastProtocol {
    const val PORT = 7300
    const val SERVICE_TYPE = "_novalink._tcp."
    const val MAGIC = "NVLK"
    const val FLAG_CONFIG = 1
    const val DOWN = 1; const val MOVE = 2; const val UP = 3

    data class Touch(val kind: Int, val x: Float, val y: Float)

    fun writeHeader(out: DataOutputStream, w: Int, h: Int) {
        out.write(MAGIC.toByteArray()); out.writeShort(w); out.writeShort(h); out.flush()
    }

    /** Reads the header; returns the picture size. */
    fun readHeader(inp: DataInputStream): Pair<Int, Int> {
        val m = ByteArray(4).also { inp.readFully(it) }
        require(String(m) == MAGIC) { "Not a Driftwood Link box" }
        return inp.readUnsignedShort() to inp.readUnsignedShort()
    }

    fun writeFrame(out: DataOutputStream, data: ByteArray, len: Int, config: Boolean) {
        out.writeInt(len); out.writeInt(if (config) FLAG_CONFIG else 0); out.write(data, 0, len)
    }

    fun writeTouch(out: DataOutputStream, t: Touch) {
        out.writeByte(t.kind); out.writeFloat(t.x); out.writeFloat(t.y); out.flush()
    }

    fun readTouch(inp: DataInputStream): Touch = Touch(inp.readUnsignedByte(), inp.readFloat(), inp.readFloat())

    /**
     * Pure: where the box's picture ([srcW] x [srcH]) sits when fitted into a view ([viewW] x [viewH]),
     * as left, top, width, height in view pixels (centred, keeping its shape).
     */
    fun fit(srcW: Int, srcH: Int, viewW: Int, viewH: Int): IntArray {
        if (srcW <= 0 || srcH <= 0 || viewW <= 0 || viewH <= 0) return intArrayOf(0, 0, viewW, viewH)
        val scale = minOf(viewW.toFloat() / srcW, viewH.toFloat() / srcH)
        val w = Math.round(srcW * scale); val h = Math.round(srcH * scale)
        return intArrayOf((viewW - w) / 2, (viewH - h) / 2, w, h)
    }

    /** Pure: a finger at ([vx], [vy]) in the view as 0..1 of the picture, or null outside it. */
    fun toPicture(vx: Float, vy: Float, box: IntArray): Pair<Float, Float>? {
        val x = (vx - box[0]) / box[2]; val y = (vy - box[1]) / box[3]
        return if (x in 0f..1f && y in 0f..1f) x to y else null
    }

    /**
     * Pure: a touch on the picture ([picW] x [picH]) as pixels of the box's screen ([screenW] x [screenH]). The picture
     * shows the whole screen fitted into it, with bars at the sides once the box has been turned: a touch that starts
     * on a bar is none (null); one that moves off the screen stays at its edge.
     */
    fun toScreen(t: Touch, picW: Int, picH: Int, screenW: Int, screenH: Int): Pair<Float, Float>? {
        if (picW <= 0 || picH <= 0 || screenW <= 0 || screenH <= 0) return null
        val b = fit(screenW, screenH, picW, picH)
        val x = (t.x * picW - b[0]) / b[2]; val y = (t.y * picH - b[1]) / b[3]
        if (t.kind == DOWN && (x < -EDGE || x > 1 + EDGE || y < -EDGE || y > 1 + EDGE)) return null
        return (x * screenW).coerceIn(0f, screenW - 1f) to (y * screenH).coerceIn(0f, screenH - 1f)
    }

    /** Rounding of the picture's size (even numbers) may leave a bar of a pixel or two: still the screen's edge. */
    private const val EDGE = .01f

    /** Pure: the size to encode at: the box's screen, scaled so the long side is at most [maxSide], even numbers. */
    fun encodeSize(w: Int, h: Int, maxSide: Int = 1280): Pair<Int, Int> {
        val s = minOf(1f, maxSide.toFloat() / maxOf(w, h))
        fun even(v: Float) = (Math.round(v) / 2) * 2
        return even(w * s) to even(h * s)
    }
}

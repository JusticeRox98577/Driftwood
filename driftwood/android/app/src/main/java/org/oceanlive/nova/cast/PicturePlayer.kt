package org.oceanlive.nova.cast

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Encoded frames on their way to the decoder: at most [maxFrames] and [maxBytes]. When it is full the reader waits, and
 * the sender slows down with it (TCP's and ADB's own flow control). Nothing is ever dropped: a lost config or key frame
 * would break the picture until the next one. Pure, unit-tested.
 */
internal class FrameQueue(private val maxFrames: Int = 20, private val maxBytes: Int = 4 * 1024 * 1024) {
    class Frame(val data: ByteArray, val config: Boolean)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val frames = ArrayDeque<Frame>()
    private var bytes = 0
    private var closed = false

    /** Adds [f], waiting while the queue is full; false once it is closed. */
    fun put(f: Frame): Boolean = lock.withLock {
        while (!closed && frames.isNotEmpty() && (frames.size >= maxFrames || bytes + f.data.size > maxBytes)) changed.await()
        if (closed) return false
        frames.addLast(f); bytes += f.data.size
        changed.signalAll()
        true
    }

    /** The next frame, or null when none comes within [ms] or the queue is closed. */
    fun poll(ms: Long): Frame? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(ms)
        while (!closed && frames.isEmpty()) { if (left <= 0) return null; left = changed.awaitNanos(left) }
        if (closed) return null
        frames.removeFirst().also { bytes -= it.data.size; changed.signalAll() }
    }

    fun close() = lock.withLock { closed = true; frames.clear(); bytes = 0; changed.signalAll() }
}

/**
 * Shows one H.264 stream (an AI box's screen) on [surface] with this unit's hardware decoder, for both box views.
 * [onSize] tells the picture's size when it changes (the box was turned); [onFail] that the decoder gave up. Both are
 * called on the decoder's thread. Throws when no decoder can be set up.
 */
internal class PicturePlayer(surface: Surface, w: Int, h: Int, private val onSize: (Int, Int) -> Unit, private val onFail: () -> Unit) {
    private val frames = FrameQueue()
    @Volatile private var alive = true
    private val codec: MediaCodec = MediaCodec.createDecoderByType("video/avc").also { c ->
        try {
            c.configure(MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_FRAME); setInteger(MediaFormat.KEY_PRIORITY, 0)
            }, surface, null, 0)
            c.start()
        } catch (e: Exception) { runCatching { c.release() }; throw e }
    }

    init { Thread({ decode() }, "box-decode").start() }

    /** Hands a frame over, waiting while the decoder is behind; false once the player has stopped. */
    fun put(data: ByteArray, config: Boolean): Boolean = frames.put(FrameQueue.Frame(data, config))

    /** Stops for good; the decoder is released on its own thread. */
    fun stop() { alive = false; frames.close() }

    private fun decode() {
        val info = MediaCodec.BufferInfo()
        var pts = 0L
        var next: FrameQueue.Frame? = null
        var lookUntil = 0L
        try {
            while (alive) {
                // Look often only while a picture may be on its way through the decoder; otherwise sleep until a frame comes.
                if (next == null) next = frames.poll(if (System.nanoTime() < lookUntil) 4 else 100)
                next?.let { f ->
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {                       // busy: the same frame is tried again
                        codec.getInputBuffer(i)!!.apply { clear(); put(f.data) }
                        codec.queueInputBuffer(i, 0, f.data.size, pts++, if (f.config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0)
                        next = null
                        lookUntil = System.nanoTime() + 200_000_000L
                    }
                }
                while (true) {
                    val o = codec.dequeueOutputBuffer(info, 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { size(codec.outputFormat)?.let { (w, h) -> onSize(w, h) }; continue }
                    if (o < 0) break
                    codec.releaseOutputBuffer(o, true)
                }
            }
        } catch (_: Exception) {
            if (alive) onFail()
        } finally {
            stop()
            runCatching { codec.stop() }; runCatching { codec.release() }
        }
    }

    private fun size(f: MediaFormat): Pair<Int, Int>? = runCatching {
        fun v(k: String) = if (f.containsKey(k)) f.getInteger(k) else null
        pictureSize(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), v("crop-left"), v("crop-top"), v("crop-right"), v("crop-bottom"))
    }.getOrNull()

    companion object {
        /** The biggest frame taken: the decoder's input buffers are asked for at this size. */
        const val MAX_FRAME = 2 * 1024 * 1024

        /** Pure: the size shown, from a decoder's output size and its crop (the last column and row shown), if it gave one. */
        fun pictureSize(w: Int, h: Int, left: Int?, top: Int?, right: Int?, bottom: Int?): Pair<Int, Int> =
            (if (left != null && right != null && right >= left) right - left + 1 else w) to
                (if (top != null && bottom != null && bottom >= top) bottom - top + 1 else h)

        /**
         * Pure: the picture's size now, from the size known ([now]) and the one the decoder reports. Some decoders report
         * the size rounded up to whole blocks of 16 or 32 (736 for 720): that is still the same picture, or the same one turned.
         */
        fun settle(now: Pair<Int, Int>, reported: Pair<Int, Int>): Pair<Int, Int> =
            listOf(now, now.second to now.first).firstOrNull { (w, h) -> reported.first - w in 0..31 && reported.second - h in 0..31 } ?: reported
    }
}

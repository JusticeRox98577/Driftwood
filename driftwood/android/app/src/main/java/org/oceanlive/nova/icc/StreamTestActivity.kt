package org.oceanlive.nova.icc

import android.app.Activity
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Nova Box stream test, car side: shows H.264 video from tools/stream-test/stream_server.py, decoded by
 * this head unit's own video decoder, and times every tap from the finger to the changed picture
 * (all on this unit's clock: the computer tags the frame that answers each tap).
 *
 * The numbers decide whether a box streaming its screen over USB can beat AutoKit's lag: here the video
 * comes over Wi-Fi, which is slower than USB, so a USB box should do as well or better.
 */
class StreamTestActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        org.oceanlive.nova.ui.Lang.load(newBase)
        super.attachBaseContext(org.oceanlive.nova.ui.Lang.wrap(newBase))
    }

    private val parkOnly by lazy { org.oceanlive.nova.ui.ParkOnly(this, "The stream test") }
    private data class Au(val frame: Int, val tag: Int, val data: ByteArray)

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayBlockingQueue<Au>(90)
    private val fedAt = ConcurrentHashMap<Int, Long>()
    private val tagOf = ConcurrentHashMap<Int, Int>()
    private val tapAt = ConcurrentHashMap<Int, Long>()
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var running = true
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var decoderName = "?"
    @Volatile private var streamInfo = ""
    @Volatile private var error = ""

    // stats (written by the decode thread, read on the main thread)
    @Volatile private var shown = 0
    @Volatile private var bytes = 0L
    private val decodeMs = ArrayList<Long>()
    private val tapMs = ArrayList<Long>()
    private var nextTap = 0
    private val started = SystemClock.uptimeMillis()

    private lateinit var stats: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = intent.getStringExtra("host") ?: "192.0.2.10"
        val port = intent.getIntExtra("port", 80)
        val surface = SurfaceView(this)
        stats = TextView(this).apply {
            setTextColor(Color.WHITE); setBackgroundColor(0xAA000000.toInt()); textSize = 15f; setPadding(16, 12, 16, 12)
            text = org.oceanlive.nova.ui.Lang.t("Connecting to $host:$port…")
        }
        val stop = Button(this).apply { text = org.oceanlive.nova.ui.Lang.t("Stop and upload"); setOnClickListener { finishAndUpload() } }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(stats, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
            addView(stop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        })
        surface.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val id = ++nextTap
                tapAt[id] = e.eventTime                     // when the finger touched (uptime clock)
                sender.execute { runCatching { out?.apply { writeByte(1); writeInt(id); flush() } } }
            }
            true
        }
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // the screen came back (the app was left for a moment): the test starts again, never with old frames
                val mine = ++turn
                queue.clear(); error = ""; running = true
                Thread({ run(host, port, holder, mine) }, "stream-test").start()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                running = false; turn++
                val s = socket; socket = null; out = null
                if (s != null) Thread({ runCatching { s.close() } }, "stream-close").start()   // ends the reader's wait at once
            }
        })
        tick()
    }

    /** Counts the runs (one per surface): an older one that ends late touches nothing of a newer one. */
    @Volatile private var turn = 0
    private fun on(mine: Int) = running && turn == mine

    private fun run(host: String, port: Int, holder: SurfaceHolder, mine: Int) {
        var codec: MediaCodec? = null
        var s: Socket? = null
        var decoder: Thread? = null
        try {
            s = Socket()
            s.tcpNoDelay = true; s.connect(InetSocketAddress(host, port), 8000)
            if (!on(mine)) return
            socket = s
            out = DataOutputStream(s.getOutputStream())
            val input = DataInputStream(s.getInputStream().buffered(256 * 1024))
            val magic = ByteArray(4).also { input.readFully(it) }
            if (String(magic) != "NVST") error("Not the stream test server")
            val w = input.readUnsignedShort(); val h = input.readUnsignedShort(); val fps = input.readUnsignedByte()
            streamInfo = "${w}x$h @ $fps fps"
            val c = MediaCodec.createDecoderByType("video/avc")
            codec = c
            decoderName = c.name
            val fmt = MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                setInteger(MediaFormat.KEY_PRIORITY, 0)       // realtime
            }
            c.configure(fmt, holder.surface, null, 0)
            c.start()
            decoder = Thread({ decode(c, mine) }, "stream-decode").apply { start() }
            while (on(mine)) {
                val len = input.readInt(); val frame = input.readInt(); val tag = input.readInt()
                if (len <= 0 || len > 4 * 1024 * 1024) error("Bad frame size $len")
                val data = ByteArray(len).also { input.readFully(it) }
                bytes += len
                if (!queue.offer(Au(frame, tag, data))) { queue.clear(); queue.offer(Au(frame, tag, data)) }
            }
        } catch (e: Exception) {
            if (on(mine)) error = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            if (turn == mine) running = false
            runCatching { s?.close() }
            runCatching { decoder?.join(500) }      // done with the decoder before it goes
            runCatching { codec?.stop() }; runCatching { codec?.release() }
        }
    }

    private fun decode(c: MediaCodec, mine: Int) {
        val info = MediaCodec.BufferInfo()
        try {
            while (on(mine)) {
                queue.poll(4, TimeUnit.MILLISECONDS)?.let { u ->
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) {
                        c.getInputBuffer(i)!!.apply { clear(); put(u.data) }
                        fedAt[u.frame] = SystemClock.uptimeMillis()
                        if (u.tag != 0) tagOf[u.frame] = u.tag
                        c.queueInputBuffer(i, 0, u.data.size, u.frame.toLong(), 0)
                    }
                }
                while (true) {
                    val o = c.dequeueOutputBuffer(info, 0)
                    if (o < 0) break
                    c.releaseOutputBuffer(o, true)
                    val now = SystemClock.uptimeMillis()
                    val f = info.presentationTimeUs.toInt()
                    fedAt.remove(f)?.let { synchronized(decodeMs) { decodeMs += now - it } }
                    tagOf.remove(f)?.let { t -> tapAt.remove(t)?.let { synchronized(tapMs) { tapMs += now - it } } }
                    shown++
                }
            }
        } catch (e: Exception) {
            if (on(mine)) { error = "Decoder: ${e.javaClass.simpleName}: ${e.message}"; running = false }
        }
    }

    private var lastShown = 0
    private var lastBytes = 0L
    private fun tick() {
        if (isFinishing) return
        val fps = (shown - lastShown) * 2; lastShown = shown
        val mbit = (bytes - lastBytes) * 8 * 2 / 1e6; lastBytes = bytes
        stats.text = summary(fps, mbit)
        main.postDelayed({ tick() }, 500)
    }

    private fun summary(fps: Int? = null, mbit: Double? = null): String {
        val d = synchronized(decodeMs) { decodeMs.takeLast(300) }
        val t = synchronized(tapMs) { tapMs.toList() }
        return buildString {
            append("Stream test  $streamInfo\nDecoder: $decoderName")
            if (decoderName.startsWith("OMX.google") || decoderName.startsWith("c2.android")) append(" (software!)")
            append('\n')
            if (fps != null) append("Shown: $fps fps · ${"%.1f".format(mbit)} Mbit/s\n")
            if (d.isNotEmpty()) append("Decode: avg ${d.average().toInt()} ms, max ${d.maxOrNull()} ms\n")
            if (t.isEmpty()) append("Tap the picture a few times (the white square answers)\n")
            else append("Tap → picture: last ${t.last()} ms, avg ${t.average().toInt()}, min ${t.minOrNull()}, max ${t.maxOrNull()} (${t.size} taps)\n")
            if (error.isNotEmpty()) append("Error: $error\n")
        }
    }

    private fun finishAndUpload() {
        running = false
        val report = "Nova Car Probe report (stream test)\n" + summary() +
            "Ran ${(SystemClock.uptimeMillis() - started) / 1000} s, $shown frames shown\n" +
            "Tap times (ms): " + synchronized(tapMs) { tapMs.joinToString(" ") } + "\n" +
            "Decode times, last 300 (ms): " + synchronized(decodeMs) { decodeMs.takeLast(300).joinToString(" ") } + "\n"
        stats.text = org.oceanlive.nova.ui.Lang.t("Uploading…")
        Thread {
            val r = CarProbe.upload(report)
            main.post { org.oceanlive.nova.message.Messages.show(this, r); finish() }
        }.start()
    }

    override fun onDestroy() {
        running = false
        runCatching { socket?.close() }
        sender.shutdownNow()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        parkOnly.start()
    }

    override fun onStop() {
        parkOnly.stop()
        super.onStop()
    }
}

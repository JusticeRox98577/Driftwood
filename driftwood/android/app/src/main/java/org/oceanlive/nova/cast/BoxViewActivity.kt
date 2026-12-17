package org.oceanlive.nova.cast

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * On the ICC: finds an AI box running Nova Link on the same Wi-Fi (or the address given as "host"), shows its
 * screen full size with this unit's hardware decoder, and sends taps and swipes back. The car's own driving
 * lock covers this screen while driving, as it does every app but Nova's home screen.
 */
class BoxViewActivity : Activity() {
    private val parkOnly by lazy { org.oceanlive.nova.ui.ParkOnly(this, "The box view") }
    private val main = Handler(Looper.getMainLooper())
    private val frames = ArrayBlockingQueue<Pair<ByteArray, Boolean>>(60)
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var running = true
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var picture = 0 to 0
    private var box = intArrayOf(0, 0, 0, 0)
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private lateinit var surface: SurfaceView
    private lateinit var label: TextView
    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surface = SurfaceView(this)
        label = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setPadding(40, 40, 40, 40)
            text = "Looking for your AI box on this Wi-Fi…\n\nOn the box: Driftwood → Settings → Show on the car's screen."
        }
        val close = Button(this).apply { text = "Close"; setOnClickListener { finish() } }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(1, 1))
            addView(label, FrameLayout.LayoutParams(-1, -1))
            addView(close, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }
        setContentView(root)
        surface.setOnTouchListener { _, e -> touch(e); true }
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { running = false }
        })
        val host = intent.getStringExtra("host")
        if (host != null) connect(host, CastProtocol.PORT) else discover()
    }

    private fun discover() {
        val nm = getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = nm
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { say("Couldn't search this Wi-Fi ($e).") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                if (!i.serviceType.startsWith("_novalink")) return
                @Suppress("DEPRECATION")
                nm.resolveService(i, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, e: Int) {}
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        stopDiscovery()
                        @Suppress("DEPRECATION") val addr = r.host?.hostAddress ?: return
                        say("Connecting to ${r.serviceName}…"); connect(addr, r.port)
                    }
                })
            }
        }
        discovery = l
        runCatching { nm.discoverServices(CastProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { say("Couldn't search this Wi-Fi: ${it.message}") }
    }

    private fun stopDiscovery() { discovery?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }; discovery = null }

    private fun connect(host: String, port: Int) = Thread({
        try {
            val s = Socket().apply { tcpNoDelay = true; connect(InetSocketAddress(host, port), 8000) }
            socket = s
            out = DataOutputStream(s.getOutputStream())
            val inp = DataInputStream(s.getInputStream().buffered(256 * 1024))
            val (w, h) = CastProtocol.readHeader(inp)
            picture = w to h
            main.post { layoutPicture(); label.visibility = View.GONE }
            waitForSurface()
            val c = MediaCodec.createDecoderByType("video/avc")
            c.configure(MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }, surface.holder.surface, null, 0)
            c.start()
            Thread({ decode(c) }, "link-decode").start()
            while (running) {
                val len = inp.readInt(); val flags = inp.readInt()
                require(len in 1..(8 * 1024 * 1024)) { "bad frame size $len" }
                val data = ByteArray(len).also { inp.readFully(it) }
                val cfg = flags and CastProtocol.FLAG_CONFIG != 0
                if (!frames.offer(data to cfg) && !cfg) { frames.clear(); frames.offer(data to cfg) }
            }
        } catch (e: Exception) {
            if (running) say("The box disconnected (${e.message}).\nCheck both are on the same Wi-Fi and it's still showing on the car's screen.")
        } finally { runCatching { socket?.close() } }
    }, "link-read").start()

    private fun waitForSurface() { while (running && !surface.holder.surface.isValid) Thread.sleep(20) }

    private fun decode(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var pts = 0L
        try {
            while (running) {
                frames.poll(4, TimeUnit.MILLISECONDS)?.let { (data, cfg) ->
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) {
                        c.getInputBuffer(i)!!.apply { clear(); put(data) }
                        c.queueInputBuffer(i, 0, data.size, pts++, if (cfg) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0)
                    }
                }
                while (true) { val o = c.dequeueOutputBuffer(info, 0); if (o < 0) break; c.releaseOutputBuffer(o, true) }
            }
        } catch (_: Exception) {
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
    }

    /** Sizes the video to the box's shape, centred (black bars where the shapes differ). */
    private fun layoutPicture() {
        val (w, h) = picture
        box = CastProtocol.fit(w, h, root.width, root.height)
        surface.layoutParams = FrameLayout.LayoutParams(box[2], box[3]).apply { leftMargin = box[0]; topMargin = box[1] }
    }

    private fun touch(e: MotionEvent) {
        val kind = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> CastProtocol.DOWN; MotionEvent.ACTION_MOVE -> CastProtocol.MOVE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> CastProtocol.UP; else -> return
        }
        // The surface is the picture itself, so 0..1 of the view is 0..1 of the box's screen.
        val x = (e.x / surface.width).coerceIn(0f, 1f); val y = (e.y / surface.height).coerceIn(0f, 1f)
        sender.execute { runCatching { out?.let { CastProtocol.writeTouch(it, CastProtocol.Touch(kind, x, y)) } } }
    }

    private fun say(text: String) = main.post { label.visibility = View.VISIBLE; label.text = text }

    override fun onDestroy() {
        running = false
        stopDiscovery()
        runCatching { socket?.close() }
        sender.shutdownNow()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        parkOnly.start()
    }

    override fun onPause() {
        parkOnly.stop()
        super.onPause()
    }
}

package org.oceanlive.nova.cast

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors

/**
 * On the ICC: finds the AI boxes running Nova Link on the same Wi-Fi (or takes the address given as "host"), lets the
 * owner pick one (the one picked is connected by itself next time, while it has the same name and address, until the
 * owner taps "Choose another box"), shows its
 * screen full size with this unit's hardware decoder, and sends taps and swipes back. The car's own driving
 * lock covers this screen while driving, as it does every app but Nova's home screen.
 */
class BoxViewActivity : Activity() {
    /** Back to Driftwood, not to what Android has under this page. */
    override fun finish() { org.oceanlive.nova.ui.BackToDriftwood.from(this); super.finish() }

    override fun attachBaseContext(newBase: Context) {
        org.oceanlive.nova.ui.Lang.load(newBase)
        super.attachBaseContext(org.oceanlive.nova.ui.Lang.wrap(newBase))
    }

    private val parkOnly by lazy { org.oceanlive.nova.ui.ParkOnly(this, "The box view") }
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null
    @Volatile private var picture = 0 to 0
    private var box = intArrayOf(0, 0, 0, 0)
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private lateinit var surface: SurfaceView
    private lateinit var label: TextView
    private lateinit var choices: LinearLayout
    private lateinit var root: FrameLayout

    /** A box found on this Wi-Fi. Its name is its own choice, so the address is shown and remembered with it. */
    private data class Found(val name: String, val host: String, val port: Int)
    private val found = LinkedHashMap<String, Found>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surface = SurfaceView(this)
        label = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setPadding(40, 40, 40, 40)
            text = org.oceanlive.nova.ui.Lang.t(LOOKING)
        }
        val top = LinearLayout(this).apply {
            addView(Button(context).apply { text = org.oceanlive.nova.ui.Lang.t("Choose another box"); setOnClickListener { chooseAgain() } })
            addView(Button(context).apply { text = org.oceanlive.nova.ui.Lang.t("Close"); setOnClickListener { finish() } })
        }
        choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 40, 40, 80) }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(1, 1))
            addView(label, FrameLayout.LayoutParams(-1, -1))
            addView(choices, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }
        setContentView(root)
        surface.setOnTouchListener { _, e -> touch(e); true }
        val host = intent.getStringExtra("host")
        if (host != null) connect(Found(host, host, CastProtocol.PORT)) else discover()
    }

    private fun discover() {
        val nm = getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = nm
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { say("Couldn't search this Wi-Fi ($e).") }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceLost(i: NsdServiceInfo) { main.post { if (found.remove(i.serviceName) != null) offer() } }
            override fun onServiceFound(i: NsdServiceInfo) { if (i.serviceType.startsWith("_novalink")) main.post { resolve(nm, i, 1) } }
        }
        discovery = l
        runCatching { nm.discoverServices(CastProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { say("Couldn't search this Wi-Fi: ${it.message}") }
    }

    /** Asks for a found box's address; Android answers one such question at a time and drops some, so it is asked again. */
    private fun resolve(nm: NsdManager, i: NsdServiceInfo, attempt: Int) {
        if (discovery == null || isFinishing) return
        val again = Runnable {
            if (attempt < RESOLVE_TRIES) main.postDelayed({ resolve(nm, i, attempt + 1) }, 700L * attempt)
            else if (found.isEmpty()) {
                say("Found a box but couldn't reach it. Still trying…")
                main.postDelayed({ resolve(nm, i, 1) }, 5_000L)
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            nm.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) { main.post(again) }
                override fun onServiceResolved(r: NsdServiceInfo) {
                    @Suppress("DEPRECATION") val addr = r.host?.hostAddress
                    if (addr == null) main.post(again) else main.post { onFound(Found(r.serviceName, addr, r.port)) }
                }
            })
        }.onFailure { main.post(again) }
    }

    private fun prefs() = getSharedPreferences("nova", Context.MODE_PRIVATE)

    private fun onFound(f: Found) {
        if (discovery == null || isFinishing) return
        found[f.name] = f
        // Only the box the owner picked before is connected without asking: anything on this Wi-Fi can call itself a box.
        if (f.name == prefs().getString("linkBoxName", null) && f.host == prefs().getString("linkBoxHost", null)) pick(f) else offer()
    }

    private fun offer() {
        choices.removeAllViews()
        if (discovery == null) return
        if (found.isEmpty()) { label.text = org.oceanlive.nova.ui.Lang.t(LOOKING); return }
        label.visibility = View.VISIBLE
        label.text = org.oceanlive.nova.ui.Lang.t("Tap your AI box. Pick only a box you know: it gets every tap you make on its picture.")
        for (f in found.values) choices.addView(Button(this).apply { text = "${f.name}  •  ${f.host}"; setOnClickListener { pick(f) } })
    }

    private fun pick(f: Found) {
        prefs().edit().putString("linkBoxName", f.name).putString("linkBoxHost", f.host).apply()
        stopDiscovery()
        choices.removeAllViews()
        connect(f)
    }

    /** The wrong box was tapped, or there are two: this one is let go and forgotten, and the list starts again. */
    private fun chooseAgain() {
        session?.end(); session = null
        prefs().edit().remove("linkBoxName").remove("linkBoxHost").apply()
        stopDiscovery()
        found.clear(); choices.removeAllViews()
        label.visibility = View.VISIBLE; label.text = org.oceanlive.nova.ui.Lang.t(LOOKING)
        discover()
    }

    private fun stopDiscovery() { discovery?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }; discovery = null }

    private fun connect(f: Found, attempt: Int = 0) {
        if (isFinishing || isDestroyed) return
        session?.end()
        say("Connecting to ${f.name}…\n\nIf the box asks whether this car may show it, tap Allow there.")
        session = Session(f, attempt).also { it.start() }
    }

    /** One connection to a box, with its own threads. It ends once: when it fails, or when this screen no longer wants it. */
    private inner class Session(private val to: Found, private val attempt: Int) {
        @Volatile private var alive = true
        private val socket = Socket()
        @Volatile private var player: PicturePlayer? = null
        @Volatile var out: DataOutputStream? = null; private set

        fun start() = Thread({ run() }, "link-read").start()

        @Synchronized fun end() {
            if (!alive) return
            alive = false
            player?.stop()
            runCatching { socket.close() }
        }

        private fun run() {
            var shown = false
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(to.host, to.port), 8000)
                val inp = DataInputStream(watched().buffered(256 * 1024))
                socket.soTimeout = CastService.ASK_MS.toInt() + 10_000          // the box may be asking its owner
                val (w, h) = CastProtocol.readHeader(inp)
                socket.soTimeout = QUIET_MS
                shown = true
                out = DataOutputStream(socket.getOutputStream())
                picture = w to h
                main.post { if (alive) { layoutPicture(); label.visibility = View.GONE } }
                while (alive && !surface.holder.surface.isValid) Thread.sleep(20)
                val p = PicturePlayer(surface.holder.surface, w, h, { _, _ -> }) { end(); say("This screen's video decoder stopped. Close this page and open it again.") }
                synchronized(this) { if (alive) player = p else p.stop() }
                while (alive) {
                    val len = inp.readInt(); val flags = inp.readInt()
                    require(len in 1..PicturePlayer.MAX_FRAME) { "bad frame size $len" }
                    if (!p.put(ByteArray(len).also { inp.readFully(it) }, flags and CastProtocol.FLAG_CONFIG != 0)) break
                }
            } catch (e: Throwable) {        // running out of memory too: nothing here may take Driftwood down
                if (!alive) return
                if (!shown && e is EOFException) say("The box didn't allow this car to show its screen.")
                else {
                    say("The box disconnected (${e.message}). Trying again…\nCheck both are on the same Wi-Fi and it's still showing on the car's screen.")
                    val next = if (shown) 0 else attempt + 1
                    main.postDelayed({ if (session === this) connect(to, next) }, retryMs(next))
                }
            } finally { end() }
        }

        /** The box's stream. A still picture sends nothing, so after a quiet while the box is asked whether it is still there. */
        private fun watched(): InputStream = object : FilterInputStream(socket.getInputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                while (true) try { return `in`.read(b, off, len) } catch (e: SocketTimeoutException) {
                    if (socket.soTimeout != QUIET_MS) throw e
                    if (!runCatching { socket.inetAddress.isReachable(REACH_MS) }.getOrDefault(false)) throw IOException("no answer")
                }
            }
        }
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
        sender.execute { runCatching { session?.out?.let { CastProtocol.writeTouch(it, CastProtocol.Touch(kind, x, y)) } } }
    }

    private fun say(text: String) = main.post { label.visibility = View.VISIBLE; label.text = org.oceanlive.nova.ui.Lang.t(text) }

    /** Gone from the screen (Home, screen off): closed, so it never comes back as a dead picture. */
    override fun onStop() {
        parkOnly.stop()
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        stopDiscovery()
        session?.end(); session = null
        main.removeCallbacksAndMessages(null)
        sender.shutdownNow()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        parkOnly.start()
    }

    companion object {
        private const val LOOKING = "Looking for your AI box on this Wi-Fi…\n\nOn the box: Driftwood → Settings → Show on the car's screen."
        private const val RESOLVE_TRIES = 5
        private const val QUIET_MS = 6_000
        private const val REACH_MS = 3_000

        /** Pure: how long to wait before connecting again after [attempt] failed tries in a row. */
        fun retryMs(attempt: Int): Long = (2_000L shl attempt.coerceIn(0, 3)).coerceAtMost(15_000L)
    }
}

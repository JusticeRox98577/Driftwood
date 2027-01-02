package org.oceanlive.nova.cast

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors

/**
 * Nova Link over USB: an AI box (or any Android device with USB debugging on) plugged into the ICC shows its
 * screen here, and taps go back. Nova speaks ADB to it like a computer would, copies scrcpy's small server
 * onto it (assets, unmodified, Apache 2.0), starts it, and decodes its H.264 with this unit's hardware.
 * Opens by itself when such a device is plugged in (USB_DEVICE_ATTACHED, res/xml/adb_device_filter.xml).
 * The car's driving lock covers it while driving, as it does every app but Nova's home screen.
 */
class BoxMirrorActivity : Activity() {
    /** Back to Driftwood, not to what Android has under this page. */
    override fun finish() { org.oceanlive.nova.ui.BackToDriftwood.from(this); super.finish() }

    override fun attachBaseContext(newBase: Context) {
        org.oceanlive.nova.ui.Lang.load(newBase)
        super.attachBaseContext(org.oceanlive.nova.ui.Lang.wrap(newBase))
    }

    private val parkOnly by lazy { org.oceanlive.nova.ui.ParkOnly(this, "Mirroring") }
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var session: Session? = null
    @Volatile private var size = 0 to 0
    /** Counts the devices asked for, so an answer about access to an earlier one is ignored. */
    private var turn = 0
    private var begun = false
    private lateinit var surface: SurfaceView
    private lateinit var label: TextView
    private lateinit var root: FrameLayout
    private var permissionReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surface = SurfaceView(this)
        label = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setPadding(40, 40, 40, 40); text = org.oceanlive.nova.ui.Lang.t("Connecting to the box…") }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(1, 1))
            addView(label, FrameLayout.LayoutParams(-1, -1))
            addView(Button(this@BoxMirrorActivity).apply { text = org.oceanlive.nova.ui.Lang.t("Close"); setOnClickListener { finish() } },
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }
        setContentView(root)
        surface.setOnTouchListener { _, e -> touch(e); true }
    }

    /** Plugged in (again) while this screen is open: the old connection is closed and the new device shown. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        begun = false
    }

    /** Connects to the device just plugged in, or to any with USB debugging. Any app can start this screen, so the device in the intent is only a hint: the system's own list decides. */
    private fun begin() {
        begun = true
        val mine = ++turn
        endSession()
        say("Connecting to the box…")
        val hint: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        val attached = getSystemService(UsbManager::class.java).deviceList.values
        val device = attached.firstOrNull { it.deviceName == hint?.deviceName && AdbClient.adbInterface(it) != null } ?: findDevice()
        if (device == null) say("Plug the AI box into the car's USB port, with USB debugging on\n(box: Settings → Developer options → USB debugging).")
        else withPermission(device) { if (mine == turn && !isFinishing && !isDestroyed) session = Session(device).also { it.start() } }
    }

    private fun endSession() { session?.end(); session = null }

    private fun findDevice(): UsbDevice? = getSystemService(UsbManager::class.java).deviceList.values.firstOrNull { AdbClient.adbInterface(it) != null }

    private fun withPermission(d: UsbDevice, then: () -> Unit) {
        val um = getSystemService(UsbManager::class.java)
        if (um.hasPermission(d)) { then(); return }
        // The ICC has no SystemUI, so Android's "Allow access?" never appears: grant it through the car's ADB first.
        say("Getting access to the box…")
        Thread({
            val ok = org.oceanlive.nova.icc.UsbGrant.grantToNova(this, d.deviceName) && um.hasPermission(d)
            main.post { if (isFinishing || isDestroyed) return@post; if (ok) then() else askAndroid(um, d, then) }
        }, "usb-grant").start()
    }

    private fun askAndroid(um: UsbManager, d: UsbDevice, then: () -> Unit) {
        if (um.hasPermission(d)) { then(); return }
        val action = "$packageName.USB_PERMISSION"
        forgetReceiver()
        permissionReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                // Any app can send this broadcast on older Androids: only what UsbManager itself says counts.
                if (um.hasPermission(d)) { forgetReceiver(); then() } else say("Driftwood needs permission to use the box.")
            }
        }.also { if (Build.VERSION.SDK_INT >= 33) registerReceiver(it, IntentFilter(action), RECEIVER_NOT_EXPORTED) else registerReceiver(it, IntentFilter(action)) }
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        um.requestPermission(d, PendingIntent.getBroadcast(this, 0, Intent(action).setPackage(packageName), flags))
    }

    private fun forgetReceiver() { permissionReceiver?.let { runCatching { unregisterReceiver(it) } }; permissionReceiver = null }

    private fun askOnBox() = say("On the box, tap “Allow” (tick “Always allow from this computer”).")

    /** One connection to the box, with its own threads. It ends once: when it fails, or when this screen no longer wants it. */
    private inner class Session(private val device: UsbDevice) {
        private var alive = true
        private var wire: Closeable? = null
        private var player: PicturePlayer? = null
        @Volatile var control: AdbClient.Stream? = null

        fun start() = Thread({ run() }, "mirror").start()

        @Synchronized private fun on() = alive

        /** Keeps [c] to close it at the end (at once when the session is over already). */
        private fun <T> keep(c: T, store: (T) -> Unit, close: (T) -> Unit): T {
            if (synchronized(this) { if (alive) store(c); alive }) return c
            close(c); error("closed")
        }

        fun end(message: String? = null) {
            synchronized(this) { if (!alive) return; alive = false }
            if (message != null) say(message)
            player?.stop()
            // Off the main thread, and without a goodbye to the box: a box that hangs must not freeze Driftwood.
            wire?.let { w -> Thread({ runCatching { w.close() } }, "mirror-close").start() }
        }

        private fun run() {
            try {
                val a = AdbClient.usb(this@BoxMirrorActivity, device, { askOnBox() }) { w -> keep(w, { wire = it }, { it.close() }) }
                say("Starting the picture…")
                // Copy scrcpy's server onto the box (from Nova's own files), then start it. A copy cut short is never used.
                val local = File(cacheDir, Scrcpy.ASSET); val tmp = File(cacheDir, Scrcpy.ASSET + ".tmp")
                assets.open(Scrcpy.ASSET).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                check(tmp.renameTo(local)) { "couldn't prepare the picture" }
                a.push(local, Scrcpy.REMOTE)
                val server = a.open("shell:" + Scrcpy.startCommand()) ?: error("the box wouldn't start the picture")
                // The server listens once it's up: video first, then control.
                var video: AdbClient.Stream? = null
                val end = System.currentTimeMillis() + 8000
                while (video == null && System.currentTimeMillis() < end && on()) {
                    video = a.open(Scrcpy.SOCKET, 1500); if (video == null) Thread.sleep(150)
                }
                video ?: error("the picture didn't start: " + server.readAll(500).take(300))
                control = a.open(Scrcpy.SOCKET, 3000)
                video.readFully(1)                         // the dummy byte
                video.readFully(64)                        // device name
                val meta = Scrcpy.meta(video.readFully(12))
                check(meta.codec == Scrcpy.H264) { "unexpected video format" }
                size = meta.width to meta.height
                main.post { if (on()) { layoutPicture(); label.visibility = View.GONE } }
                while (on() && !surface.holder.surface.isValid) Thread.sleep(20)
                val p = keep(PicturePlayer(surface.holder.surface, meta.width, meta.height, { w, h -> resized(w, h) }) {
                    end("This screen's video decoder stopped. Close this page and open it again.")
                }, { player = it }, { it.stop() })
                while (on()) {
                    val h = Scrcpy.packet(video.readFully(12))
                    require(h.size in 1..PicturePlayer.MAX_FRAME) { "bad frame" }
                    if (!p.put(video.readFully(h.size), h.config)) break
                }
            } catch (e: Throwable) {        // running out of memory too: nothing here may take Driftwood down
                end("The box disconnected: ${e.message}\n\nCheck the cable and that USB debugging is on.")
            } finally { end() }
        }

        /** The box was turned: its picture has a new size, which the touches have to name too. */
        private fun resized(w: Int, h: Int) {
            if (!on()) return
            val new = PicturePlayer.settle(size, w to h)
            if (new != size) { size = new; main.post { if (on()) layoutPicture() } }
        }
    }

    private fun layoutPicture() {
        val (w, h) = size
        val b = CastProtocol.fit(w, h, root.width, root.height)
        surface.layoutParams = FrameLayout.LayoutParams(b[2], b[3]).apply { leftMargin = b[0]; topMargin = b[1] }
    }

    /** Live touches: down, every move, up, in the box's own pixels. */
    private fun touch(e: MotionEvent) {
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> 0; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 1; MotionEvent.ACTION_MOVE -> 2; else -> return
        }
        val (w, h) = size
        if (w == 0 || surface.width == 0) return
        val x = (e.x / surface.width * w).toInt().coerceIn(0, w - 1); val y = (e.y / surface.height * h).toInt().coerceIn(0, h - 1)
        val msg = Scrcpy.touch(action, x, y, w, h)
        sender.execute { runCatching { session?.control?.write(msg) } }
    }

    private fun say(t: String) = main.post { label.visibility = View.VISIBLE; label.text = org.oceanlive.nova.ui.Lang.t(t) }

    /** Gone from the screen (Home, screen off): closed, so it never comes back as a dead picture or keeps streaming unseen. */
    override fun onStop() {
        parkOnly.stop()
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    override fun onDestroy() {
        turn++
        forgetReceiver()
        endSession()
        sender.shutdownNow()
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        parkOnly.start()
        if (!begun && !isFinishing) begin()
    }
}

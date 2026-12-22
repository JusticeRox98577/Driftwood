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
import android.media.MediaCodec
import android.media.MediaFormat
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
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Nova Link over USB: an AI box (or any Android device with USB debugging on) plugged into the ICC shows its
 * screen here, and taps go back. Nova speaks ADB to it like a computer would, copies scrcpy's small server
 * onto it (assets, unmodified, Apache 2.0), starts it, and decodes its H.264 with this unit's hardware.
 * Opens by itself when such a device is plugged in (USB_DEVICE_ATTACHED, res/xml/adb_device_filter.xml).
 * The car's driving lock covers it while driving, as it does every app but Nova's home screen.
 */
class BoxMirrorActivity : Activity() {
    private val parkOnly by lazy { org.oceanlive.nova.ui.ParkOnly(this, "Mirroring") }
    private val main = Handler(Looper.getMainLooper())
    private val frames = ArrayBlockingQueue<Pair<ByteArray, Boolean>>(60)
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var running = true
    @Volatile private var adb: AdbClient? = null
    @Volatile private var control: AdbClient.Stream? = null
    @Volatile private var size = 0 to 0
    private lateinit var surface: SurfaceView
    private lateinit var label: TextView
    private lateinit var root: FrameLayout
    private var permissionReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        surface = SurfaceView(this)
        label = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; setPadding(40, 40, 40, 40); text = "Connecting to the box…" }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(surface, FrameLayout.LayoutParams(1, 1))
            addView(label, FrameLayout.LayoutParams(-1, -1))
            addView(Button(this@BoxMirrorActivity).apply { text = "Close"; setOnClickListener { finish() } },
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }
        setContentView(root)
        surface.setOnTouchListener { _, e -> touch(e); true }

        val sent: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        // any app may open this screen (Android does when a box is plugged in): only a device that really is on the USB port
        // now is used, never an address or a made-up device from the intent
        val device = sent?.let { d -> getSystemService(UsbManager::class.java).deviceList[d.deviceName] }?.takeIf { AdbClient.adbInterface(it) != null }
        when {
            device != null -> withPermission(device) { start { AdbClient.usb(this, device, ::askOnBox) } }
            else -> findDevice()?.let { d -> withPermission(d) { start { AdbClient.usb(this, d, ::askOnBox) } } }
                ?: say("Plug the AI box into the car's USB port, with USB debugging on\n(box: Settings → Developer options → USB debugging).")
        }
    }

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
        permissionReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) then() else say("Driftwood needs permission to use the box.")
            }
        }.also { if (Build.VERSION.SDK_INT >= 33) registerReceiver(it, IntentFilter(action), RECEIVER_NOT_EXPORTED) else registerReceiver(it, IntentFilter(action)) }
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        um.requestPermission(d, PendingIntent.getBroadcast(this, 0, Intent(action).setPackage(packageName), flags))
    }

    private fun askOnBox() = say("On the box, tap “Allow” (tick “Always allow from this computer”).")

    private fun start(connect: () -> AdbClient) = Thread({
        try {
            val a = connect().also { adb = it }
            say("Starting the picture…")
            // Copy scrcpy's server onto the box (from Nova's own files), then start it.
            val local = File(cacheDir, Scrcpy.ASSET)
            if (!local.exists()) assets.open(Scrcpy.ASSET).use { i -> local.outputStream().use { i.copyTo(it) } }
            a.push(local, Scrcpy.REMOTE)
            val server = a.open("shell:" + Scrcpy.startCommand()) ?: error("the box wouldn't start the picture")
            // The server listens once it's up: video first, then control.
            var video: AdbClient.Stream? = null
            val end = System.currentTimeMillis() + 8000
            while (video == null && System.currentTimeMillis() < end && running) {
                video = a.open(Scrcpy.SOCKET, 1500); if (video == null) Thread.sleep(150)
            }
            video ?: error("the picture didn't start: " + server.readAll(500).take(300))
            control = a.open(Scrcpy.SOCKET, 3000)
            video.readFully(1)                         // the dummy byte
            video.readFully(64)                        // device name
            val meta = Scrcpy.meta(video.readFully(12))
            check(meta.codec == Scrcpy.H264) { "unexpected video format" }
            size = meta.width to meta.height
            main.post { layoutPicture(); label.visibility = View.GONE }
            while (running && !surface.holder.surface.isValid) Thread.sleep(20)
            val c = MediaCodec.createDecoderByType("video/avc")
            c.configure(MediaFormat.createVideoFormat("video/avc", meta.width, meta.height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024); setInteger(MediaFormat.KEY_PRIORITY, 0)
            }, surface.holder.surface, null, 0)
            c.start()
            Thread({ decode(c) }, "mirror-decode").start()
            while (running) {
                val p = Scrcpy.packet(video.readFully(12))
                require(p.size in 1..(8 * 1024 * 1024)) { "bad frame" }
                val data = video.readFully(p.size)
                if (!frames.offer(data to p.config) && !p.config) { frames.clear(); frames.offer(data to false) }
            }
        } catch (e: Exception) {
            if (running) say("The box disconnected: ${e.message}\n\nCheck the cable and that USB debugging is on.")
        }
    }, "mirror").start()

    private fun decode(c: MediaCodec) {
        val info = MediaCodec.BufferInfo(); var pts = 0L
        try {
            while (running) {
                frames.poll(4, TimeUnit.MILLISECONDS)?.let { (data, cfg) ->
                    val i = c.dequeueInputBuffer(20_000)
                    if (i >= 0) { c.getInputBuffer(i)!!.apply { clear(); put(data) }
                        c.queueInputBuffer(i, 0, data.size, pts++, if (cfg) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0) }
                }
                while (true) { val o = c.dequeueOutputBuffer(info, 0); if (o < 0) break; c.releaseOutputBuffer(o, true) }
            }
        } catch (_: Exception) {
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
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
        sender.execute { runCatching { control?.write(msg) } }
    }

    private fun say(t: String) = main.post { label.visibility = View.VISIBLE; label.text = t }

    override fun onDestroy() {
        running = false
        permissionReceiver?.let { runCatching { unregisterReceiver(it) } }
        runCatching { control?.close() }; runCatching { adb?.close() }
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

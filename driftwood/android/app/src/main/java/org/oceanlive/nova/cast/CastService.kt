package org.oceanlive.nova.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * On the AI box: captures the box's screen (Android's screen-capture permission, asked once each time it
 * starts), encodes it with the box's hardware H.264 encoder, and serves it to the ICC on [CastProtocol.PORT],
 * announced on the Wi-Fi so the ICC finds it by itself. Taps from the ICC go to [CastTouchService]. Every address that
 * connects is asked about here first (Allow or Block); until then it gets nothing and its taps are not read.
 */
class CastService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var server: ServerSocket? = null
    /** The car being shown. Closed only through its socket: closing the stream would wait for a write that hangs. */
    private class Client(val socket: Socket, val out: DataOutputStream) {
        /** Where it is connected from: another device takes its place only when the owner says so ([mayTakeOver]). */
        val from: String? = socket.inetAddress?.hostAddress
        fun close() { runCatching { socket.close() } }
    }
    private val lock = Any()
    private var client: Client? = null
    private var config: ByteArray? = null
    @Volatile private var running = false
    private var failed = false
    private var nsd: NsdManager.RegistrationListener? = null
    private val main = Handler(Looper.getMainLooper())

    private val mayShow = ShowQuestion()
    private var waiting: Socket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { stopSelf(); return START_NOT_STICKY }
            ALLOW, BLOCK -> { if (running) answer(intent.action == ALLOW) else stopSelf(); return START_NOT_STICKY }
        }
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = intent?.let { if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra("data", Intent::class.java) else @Suppress("DEPRECATION") it.getParcelableExtra("data") }
        if (code != Activity.RESULT_OK || data == null || running) return START_NOT_STICKY
        foreground()
        runCatching { start(code, data) }.onFailure { Log.w(TAG, "start", it); fail("Couldn't start: ${it.message}") }
        return START_NOT_STICKY
    }

    /** Ends with a reason the owner sees (it stays after the service has gone). */
    private fun fail(why: String) { main.post { if (!failed) { failed = true; status = why; stopSelf() } } }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("link", org.oceanlive.nova.ui.Lang.t("Driftwood Link"), NotificationManager.IMPORTANCE_LOW))
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "link") else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle(org.oceanlive.nova.ui.Lang.t("Showing on the car's screen")).setContentText(org.oceanlive.nova.ui.Lang.t("Driftwood Link")).setSmallIcon(android.R.drawable.ic_menu_upload).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(7, n)
    }

    private fun start(code: Int, data: Intent) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data) ?: error("no screen capture")
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, null)
        // The real screen, system bars included: that is what the captured picture shows.
        val m = realMetrics(this)
        val (w, h) = CastProtocol.encodeSize(m.widthPixels, m.heightPixels)
        size = w to h
        val fmt = MediaFormat.createVideoFormat("video/avc", w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)   // a still screen still sends frames
            if (Build.VERSION.SDK_INT >= 23) setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val c = MediaCodec.createEncoderByType("video/avc")
        try {
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = c.createInputSurface()
            c.start()
            display = p.createVirtualDisplay("nova-link", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        } catch (e: Exception) { runCatching { c.release() }; throw e }
        codec = c
        running = true
        on = true
        status = WAITING
        thread(name = "link-encode") { drain(c) }
        thread(name = "link-serve") { serve() }
        announce()
    }

    /** Sends the encoder's frames to the car. The encoder belongs to this thread, which also releases it at the end. */
    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var buf = ByteArray(512 * 1024)
        try {
            while (running) {
                val i = c.dequeueOutputBuffer(info, 50_000)
                if (i < 0) continue
                val b = c.getOutputBuffer(i)
                if (b != null && info.size > 0) {
                    if (buf.size < info.size) buf = ByteArray(info.size)
                    b.position(info.offset); b.get(buf, 0, info.size)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val to = synchronized(lock) { if (isConfig) config = buf.copyOf(info.size); client }
                    if (to != null) runCatching { CastProtocol.writeFrame(to.out, buf, info.size, isConfig); to.out.flush() }
                        .onFailure {
                            to.close()
                            // Only this client: the car may have connected again meanwhile.
                            synchronized(lock) { if (client === to) { client = null; if (running) status = WAITING } }
                        }
                }
                c.releaseOutputBuffer(i, false)
            }
        } catch (e: Exception) {            // the encoder is gone (taken by another app, an error): trying again would spin
            Log.w(TAG, "encoder", e)
            if (running) fail("The screen's video encoder stopped. Start again.")
        } finally { runCatching { c.stop() }; runCatching { c.release() } }
    }

    private fun serve() {
        val ss = try { ServerSocket(CastProtocol.PORT) } catch (e: Exception) {
            Log.w(TAG, "listen", e); fail("Couldn't start: port ${CastProtocol.PORT} is in use."); return
        }
        synchronized(lock) { server = ss }
        if (!running) runCatching { ss.close() }
        while (running) {
            val s = try { ss.accept() } catch (e: Exception) { break }
            // One that drops at once, or sends nothing useful, must not take the others (or Driftwood) down.
            runCatching {
                val from = s.inetAddress.hostAddress.orEmpty()
                // one allowed before, while another is shown: asked again, or the two would throw each other out
                when (mayShow.arrived(from, free = synchronized(lock) { mayTakeOver(client != null, client?.from, from) })) {
                    ShowQuestion.Answer.YES -> admit(s)
                    ShowQuestion.Answer.NO -> s.close()
                    ShowQuestion.Answer.ASK -> ask(s)
                }
            }.onFailure { runCatching { s.close() } }
        }
    }

    /** Shows the screen to [s] (in place of the car connected before) and takes its taps. */
    private fun admit(s: Socket) {
        s.tcpNoDelay = true
        val c = Client(s, DataOutputStream(s.getOutputStream().buffered(256 * 1024)))
        synchronized(lock) {
            check(running) { "stopped" }
            client?.close(); client = null
            CastProtocol.writeHeader(c.out, size.first, size.second)
            config?.let { CastProtocol.writeFrame(c.out, it, it.size, true); c.out.flush() }
            client = c
        }
        status = "Showing on the car's screen"
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        thread(name = "link-touch") { touches(s) }
    }

    // ---- who may see and control this box ----

    /** Nothing is sent to an unknown address until the owner allows it here (the notification, or Settings). */
    private fun ask(s: Socket) {
        synchronized(lock) { runCatching { waiting?.close() }; waiting = s }
        val ip = s.inetAddress.hostAddress.orEmpty()
        asking = ip
        main.post { askNotification(ip) }
        main.postDelayed({ if (synchronized(lock) { waiting === s }) answer(null) }, ASK_MS)
    }

    /** The owner's answer about the address asking ([ok] null: none came in time). */
    private fun answer(ok: Boolean?) {
        val s = synchronized(lock) { waiting.also { waiting = null } }
        asking = null
        getSystemService(NotificationManager::class.java).cancel(ASK_NOTE)
        if (s == null) return
        mayShow.answered(s.inetAddress.hostAddress.orEmpty(), ok)
        if (ok == true) thread(name = "link-admit") { runCatching { admit(s) }.onFailure { runCatching { s.close() } } }
        else runCatching { s.close() }
    }

    private fun askNotification(ip: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("link-ask", org.oceanlive.nova.ui.Lang.t("Driftwood Link: a car asks"), NotificationManager.IMPORTANCE_HIGH))
        fun action(what: String, label: String): Notification.Action = Notification.Action.Builder(null as android.graphics.drawable.Icon?, org.oceanlive.nova.ui.Lang.t(label),
            PendingIntent.getService(this, what.hashCode(), Intent(this, CastService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build()
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "link-ask")
            else @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH)
        runCatching {
            nm.notify(ASK_NOTE, b.setContentTitle(org.oceanlive.nova.ui.Lang.t("Show and control this box?")).setContentText(org.oceanlive.nova.ui.Lang.t("$ip on this Wi-Fi asks. Allow only your own car."))
                .setSmallIcon(android.R.drawable.ic_menu_upload).addAction(action(ALLOW, "Allow")).addAction(action(BLOCK, "Block")).build())
        }
    }

    private fun touches(s: Socket) {
        runCatching {
            val inp = DataInputStream(s.getInputStream())
            while (running) { val t = CastProtocol.readTouch(inp); CastTouchService.instance?.touch(t, size) }
        }
    }

    private fun announce() {
        val nm = getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply { serviceName = "Nova Link (${Build.MODEL})"; serviceType = CastProtocol.SERVICE_TYPE; port = CastProtocol.PORT }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w(TAG, "announce failed $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        runCatching { nm.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); nsd = l }
    }

    override fun onDestroy() {
        running = false
        nsd?.let { l -> runCatching { (getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) } }
        synchronized(lock) { runCatching { server?.close() }; client?.close(); client = null }     // ends a write that hangs too
        answer(null)
        main.removeCallbacksAndMessages(null)
        runCatching { display?.release() }
        runCatching { projection?.stop() }          // the encoder: its own thread stops and releases it (drain)
        on = false
        if (!failed) status = "Off"
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NovaLink"
        const val STOP = "org.oceanlive.nova.cast.STOP"
        private const val ALLOW = "org.oceanlive.nova.cast.ALLOW"
        private const val BLOCK = "org.oceanlive.nova.cast.BLOCK"
        private const val WAITING = "Waiting for the car"
        private const val ASK_NOTE = 8
        /** How long the box asks before a connection nobody answered is closed. */
        const val ASK_MS = 60_000L

        /** "Off", "Waiting for the car", what is going on, or why it ended. */
        @Volatile var status = "Off"
        /** Running now (the status may still say why the last run ended). */
        @Volatile var on = false; private set
        /** The address that asks to show this box now, or null (Settings shows it with Allow and Block). */
        @Volatile var asking: String? = null; private set

        /** The encoded picture's size (its shape is the screen's as it was when the capture started). */
        @Volatile private var size = 0 to 0

        /** Pure: a new connection from [from] is taken when nobody is being shown, or it is the same screen again. */
        fun mayTakeOver(showing: Boolean, now: String?, from: String?): Boolean = !showing || (from != null && from == now)
        fun stop(c: Context) = c.startService(Intent(c, CastService::class.java).setAction(STOP))
        fun answer(c: Context, ok: Boolean) = c.startService(Intent(c, CastService::class.java).setAction(if (ok) ALLOW else BLOCK))

        @Suppress("DEPRECATION")
        internal fun realMetrics(c: Context) = android.util.DisplayMetrics().also {
            c.getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
    }
}

/** Asks for Android's screen-capture permission, then starts [CastService]. */
class CastStartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CastService::class.java).putExtra("code", resultCode).putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        }
        finish()
    }
}

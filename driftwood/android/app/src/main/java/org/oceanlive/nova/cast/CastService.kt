package org.oceanlive.nova.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import android.os.IBinder
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * On the AI box: captures the box's screen (Android's screen-capture permission, asked once each time it
 * starts), encodes it with the box's hardware H.264 encoder, and serves it to the ICC on [CastProtocol.PORT],
 * announced on the Wi-Fi so the ICC finds it by itself. Taps from the ICC go to [CastTouchService].
 */
class CastService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var server: ServerSocket? = null
    @Volatile private var client: DataOutputStream? = null
    /** Where the one being shown is connected from: another device can't take its place ([mayTakeOver]). */
    private var clientFrom: String? = null
    @Volatile private var config: ByteArray? = null
    @Volatile private var running = false
    private var size = 0 to 0
    private var nsd: NsdManager.RegistrationListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = intent?.let { if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra("data", Intent::class.java) else @Suppress("DEPRECATION") it.getParcelableExtra("data") }
        if (code != Activity.RESULT_OK || data == null || running) return START_NOT_STICKY
        foreground()
        runCatching { start(code, data) }.onFailure { Log.w(TAG, "start", it); status = "Couldn't start: ${it.message}"; stopSelf() }
        return START_NOT_STICKY
    }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("link", "Driftwood Link", NotificationManager.IMPORTANCE_LOW))
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "link") else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("Showing on the car's screen").setContentText("Driftwood Link").setSmallIcon(android.R.drawable.ic_menu_upload).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(7, n)
    }

    private fun start(code: Int, data: Intent) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data) ?: error("no screen capture")
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, null)
        val m = resources.displayMetrics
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
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        c.start()
        codec = c
        display = p.createVirtualDisplay("nova-link", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        running = true
        status = "Waiting for the car"
        thread(name = "link-encode") { drain(c) }
        thread(name = "link-serve") { serve() }
        announce()
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var buf = ByteArray(512 * 1024)
        while (running) {
            val i = runCatching { c.dequeueOutputBuffer(info, 50_000) }.getOrDefault(-1)
            if (i < 0) continue
            val b = c.getOutputBuffer(i)
            if (b != null && info.size > 0) {
                if (buf.size < info.size) buf = ByteArray(info.size)
                b.position(info.offset); b.get(buf, 0, info.size)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (isConfig) config = buf.copyOf(info.size)
                client?.let { out ->
                    runCatching { synchronized(out) { CastProtocol.writeFrame(out, buf, info.size, isConfig); out.flush() } }
                        .onFailure { client = null; status = "Waiting for the car" }
                }
            }
            c.releaseOutputBuffer(i, false)
        }
    }

    private fun serve() {
        val ss = ServerSocket(CastProtocol.PORT).also { server = it }
        while (running) {
            val s = runCatching { ss.accept() }.getOrNull() ?: break
            val from = s.inetAddress?.hostAddress
            if (!mayTakeOver(client != null, clientFrom, from)) {
                runCatching { s.close() }
                status = "Showing on the car's screen (another device, $from, was refused)"
                continue
            }
            runCatching { client?.close() }
            clientFrom = from
            s.tcpNoDelay = true
            val out = DataOutputStream(s.getOutputStream().buffered(256 * 1024))
            CastProtocol.writeHeader(out, size.first, size.second)
            config?.let { CastProtocol.writeFrame(out, it, it.size, true); out.flush() }
            client = out
            status = "Showing on the car's screen"
            codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            thread(name = "link-touch") { touches(s) }
        }
    }

    private fun touches(s: Socket) {
        val inp = DataInputStream(s.getInputStream())
        runCatching { while (running) { val t = CastProtocol.readTouch(inp); CastTouchService.instance?.touch(t) } }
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
        runCatching { server?.close() }; runCatching { client?.close() }
        runCatching { display?.release() }
        runCatching { codec?.stop() }; runCatching { codec?.release() }
        runCatching { projection?.stop() }
        status = "Off"
        super.onDestroy()
    }

    companion object {
        private const val TAG = "NovaLink"
        const val STOP = "org.oceanlive.nova.cast.STOP"
        @Volatile var status = "Off"
        /** Pure: a new connection from [from] is taken when nobody is being shown, or it is the same screen again. */
        fun mayTakeOver(showing: Boolean, now: String?, from: String?): Boolean = !showing || (from != null && from == now)
        fun stop(c: Context) = c.startService(Intent(c, CastService::class.java).setAction(STOP))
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

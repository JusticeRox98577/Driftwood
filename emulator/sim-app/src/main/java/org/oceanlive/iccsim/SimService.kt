package org.oceanlive.iccsim

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder

/** Keeps the simulated car running: the bridge socket and the 200 ms simulation tick, as a foreground service. */
class SimService : Service() {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        val car = SimHub.get(this)
        val bridge = BridgeServer(BridgeServer.PORT, car.protocol::handle, car.log::add).also { it.start() }
        server = bridge
        showBridge(bridge)
        val t = HandlerThread("sim-tick").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        h.post(object : Runnable {
            override fun run() {
                car.sim.tick(TICK_MS)
                h.postDelayed(this, TICK_MS)
            }
        })
        // the port may be taken for a moment (an older copy still closing): keep trying, and say so meanwhile
        h.post(object : Runnable {
            override fun run() {
                if (!bridge.running && server === bridge) { bridge.start(); showBridge(bridge) }
                h.postDelayed(this, RETRY_MS)
            }
        })
    }

    /** The notification with the bridge's real state. */
    private fun showBridge(b: BridgeServer) {
        getSystemService(NotificationManager::class.java)
            .notify(1, notification(if (b.running) "Bridge on 127.0.0.1:${BridgeServer.PORT}" else "Bridge not running: ${b.error ?: "stopped"}"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        server?.stop()
        server = null
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        super.onDestroy()
    }

    private fun notification(text: String = "Bridge starting"): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Simulator", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, ControlActivity::class.java), 0)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("ICC simulator running")
            .setContentText(text)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "sim"
        const val TICK_MS = 200L
        private const val RETRY_MS = 3000L
        @Volatile var server: BridgeServer? = null; private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SimService::class.java))
        }
    }
}

/** Starts the simulator after the emulator boots. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) SimService.start(context)
    }
}

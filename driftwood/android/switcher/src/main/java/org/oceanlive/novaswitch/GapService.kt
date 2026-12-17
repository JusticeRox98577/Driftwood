package org.oceanlive.novaswitch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.oceanlive.novaswitch.logic.Flow
import org.oceanlive.novaswitch.logic.Step

/**
 * Runs from the moment test Nova's removal is asked for until public Nova is in ([Flow.watch]). In the gap (test Nova
 * gone, public Nova not in yet) nothing else on the ICC leads back to the switch: no SystemUI, no Nova floating
 * buttons, and Fisker's home comes up by itself. It brings the screen back when test Nova is seen removed, when the
 * screen comes on or the car is unlocked, and as soon as the install permission is turned on in Android Settings
 * (the gap's only detour). Never while the car is known to be moving ([CarSpeed]). Stops by itself once
 * the gap is over.
 */
class GapService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var couldInstall = true
    private val wake = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { main.postDelayed({ bringBack("screen ${i.action}") }, WAKE_DELAY_MS) }
    }
    private val tick = object : Runnable {
        override fun run() {
            val store = Store(this@GapService)
            val saved = store.step
            val step = Flow.reconcile(saved, Pm.facts(this@GapService))
            if (!Flow.watch(step)) { stopSelf(); return }
            // test Nova removed while the screen wasn't in front (e.g. on Settings' app page): come back and carry on
            if (saved == Step.REMOVING_TEST && step == Step.TEST_REMOVED) bringBack("test Driftwood removed")
            val can = Pm.canInstall(this@GapService)
            if (Flow.inGap(step) && can && !couldInstall) bringBack("install permission on")
            couldInstall = can
            main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        CarSpeed.connect(this)
        startForeground(1, notification())
        registerReceiver(wake, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        couldInstall = Pm.canInstall(this)
        main.post(tick)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int) = START_STICKY

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(wake) }
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    private fun bringBack(why: String) {
        val step = Flow.reconcile(Store(this).step, Pm.facts(this))
        if (!Flow.watch(step) || CarSpeed.moving(this)) return
        android.util.Log.i("NovaSwitch", "bringing the switch back: $why")
        SwitchActivity.show(this)
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Driftwood Switch", NotificationManager.IMPORTANCE_MIN))
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Driftwood Switch")
            .setContentText("Moving this car to the regular Driftwood").build()
    }

    companion object {
        private const val CHANNEL = "switch"
        private const val TICK_MS = 2_000L
        /** After the screen comes on, Fisker's home comes up too: come back after it, not under it. */
        private const val WAKE_DELAY_MS = 4_000L

        /** On while [Flow.watch], off otherwise. */
        fun sync(c: Context, on: Boolean) {
            val i = Intent(c, GapService::class.java)
            if (on) runCatching { if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i) }
            else runCatching { c.stopService(i) }
        }
    }
}

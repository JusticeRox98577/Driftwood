package org.oceanlive.nova.dashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.oceanlive.nova.R

/**
 * Keeps the dashcam recording while the head unit is on, as a foreground service (Android stops camera use in
 * the background otherwise). Started at boot and from Settings when the dashcam is on; stops itself when it's
 * turned off. Its notification has a "Save" action for the last minute.
 */
class DashcamService : Service() {
    private var recorder: DashcamRecorder? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private var gearWatch: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Android 14+ refuses a camera foreground service without the camera permission: stop instead of crashing.
        if (!runCatching { startInForeground() }.isSuccess) { failed = true; DashcamSettings.setStatus("Can't run in the background"); stopSelf() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!DashcamSettings.enabled(this) || intent?.action == ACTION_STOP) {
            recorder?.quit(); recorder = null
            DashcamSettings.setStatus("Off")
            stopSelf()
            return START_NOT_STICKY
        }
        val r = recorder ?: DashcamRecorder(this, DashcamStore(this)).also { recorder = it }
        when (intent?.action) {
            ACTION_SAVE -> r.saveRecent()
            ACTION_RESTART -> { runCatching { startInForeground() }; if (allowed) { r.stop(); r.start() } else r.stop("Waiting for Drive") }
            else -> if (allowed) r.start() else DashcamSettings.setStatus("Waiting for Drive")
        }
        watchGear()
        return START_STICKY
    }

    @Volatile private var allowed = false

    /** Records only in Drive, and releases the camera in any other gear (DashcamPlan.cameraAllowed). */
    private fun watchGear() {
        if (gearWatch != null) return
        gearWatch = scope.launch {
            var lastReverse: Long? = null
            while (true) {
                val now = android.os.SystemClock.elapsedRealtime()
                val gear = org.oceanlive.nova.Hub.state.value.vehicle?.gear
                if (gear == org.oceanlive.nova.link.Gear.R) lastReverse = now
                val ok = DashcamPlan.cameraAllowed(gear == org.oceanlive.nova.link.Gear.D, lastReverse, now)
                if (ok != allowed) {
                    allowed = ok
                    if (ok) { recorder?.start() } else recorder?.stop("Waiting for Drive")
                }
                kotlinx.coroutines.delay(250)
            }
        }
    }

    override fun onDestroy() {
        gearWatch?.cancel(); gearWatch = null; scope.cancel()
        recorder?.quit(); recorder = null
        if (!failed) DashcamSettings.setStatus("Off")
        super.onDestroy()
    }
    private var failed = false

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, org.oceanlive.nova.ui.Lang.t("Dashcam"), NotificationManager.IMPORTANCE_LOW))
        val save = PendingIntent.getService(this, 1, Intent(this, DashcamService::class.java).setAction(ACTION_SAVE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_nova)
            .setContentTitle(org.oceanlive.nova.ui.Lang.t("Driftwood dashcam"))
            .setContentText(org.oceanlive.nova.ui.Lang.t("Recording in Drive to ${DashcamStore(this).label} (no sound)"))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, org.oceanlive.nova.ui.Lang.t("Save last minute"), save).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        else startForeground(NOTIFICATION_ID, n)
    }

    companion object {
        private const val CHANNEL = "dashcam"
        private const val NOTIFICATION_ID = 41
        const val ACTION_SAVE = "org.oceanlive.nova.dashcam.SAVE"
        const val ACTION_STOP = "org.oceanlive.nova.dashcam.STOP"
        const val ACTION_RESTART = "org.oceanlive.nova.dashcam.RESTART"

        /** Starts recording if the dashcam is on (at boot, and after a setting changes). */
        fun startIfEnabled(context: Context) {
            runCatching {
                if (!DashcamSettings.enabled(context)) return
                if (Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(android.Manifest.permission.CAMERA) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) return
                org.oceanlive.nova.ServiceStart.start(context, Intent(context, DashcamService::class.java))
            }
        }

        fun send(context: Context, action: String) {
            runCatching {
                if (action == ACTION_STOP) context.stopService(Intent(context, DashcamService::class.java))
                else org.oceanlive.nova.ServiceStart.start(context, Intent(context, DashcamService::class.java).setAction(action))
            }
        }
    }
}

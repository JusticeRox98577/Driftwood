package org.oceanlive.nova

import android.app.Application
import android.content.Context

/**
 * Driftwood's process start: the crash handler and safe start (CrashGuard.kt) before anything else runs, and the
 * safety net for the activity launch race of the head unit's Android 8.1 (API 27). Each step is wrapped: none of it can stop Driftwood starting.
 */
class DriftwoodApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(runCatching { org.oceanlive.nova.ui.Lang.load(base); org.oceanlive.nova.ui.Lang.wrap(base) }.getOrDefault(base))
        // the earliest point of the process: before the Application's onCreate and long before the first activity
        // launch message reaches the main thread's handler
        LaunchRaceGuard.install()
    }

    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
        SafeStart.load(this)
        StockTrial.load(this)
        LaunchRaceGuard.ensure()
        readAhead()
        // this Driftwood's key for the car-data bridge, before anything asks the bridge
        try { org.oceanlive.nova.icc.BridgeAuthClient.init(this) } catch (_: Throwable) {}
        // what Driftwood was doing if its screen stops answering, for the Drive check's report
        FreezeWatch.start(this)
        // the car's screen started, or only Driftwood (an update, a crash)? Noted at every start, before anything asks
        try { org.oceanlive.nova.icc.CarStart.isStart(this) } catch (_: Throwable) {}
        // whoever sets the climate from now on: a driver's own stays away at this start, also if Driftwood starts again
        try { org.oceanlive.nova.icc.VhalBridge.onByHand = { org.oceanlive.nova.icc.CarProfiles.settle(this) } } catch (_: Throwable) {}
        // the installed apps' kinds for the driving rule (car/Driving.kt), read off the main thread
        try { org.oceanlive.nova.car.AppKindsLoader.start(this) } catch (_: Throwable) {}
        // spoken replies kept on the car: the ones not played for a month go
        try { Thread({ org.oceanlive.nova.voice.CloudVoice.trimOld(this) }, "tts-trim").apply { isDaemon = true }.start() } catch (_: Throwable) {}
    }

    /**
     * The small settings files the first screen and the service read, read ahead off the main thread: Android keeps each one
     * once it is read, so the main thread doesn't wait for the car's storage, which is busiest right after the start.
     */
    private fun readAhead() {
        try {
            Thread({
                for (f in FIRST_READ) try { getSharedPreferences(f, MODE_PRIVATE).contains("") } catch (_: Throwable) {}
                org.oceanlive.nova.icc.BootId.now
            }, "read-ahead").apply { isDaemon = true; start() }
        } catch (_: Throwable) {}
    }

    private companion object {
        /** In the order they are asked for. */
        val FIRST_READ = listOf("nova", "nova_switch_in", "grants", "bb_prefs", "car_paint", "voice", "back_button", "car_state", "secrets",
            "drive_log", "history_share", "open_parts", "car_health", "reverse_bridge")
    }
}

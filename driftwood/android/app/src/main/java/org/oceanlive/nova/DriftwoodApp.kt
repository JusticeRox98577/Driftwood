package org.oceanlive.nova

import android.app.Application
import android.content.Context

/**
 * Driftwood's process start: the crash handler and safe start (CrashGuard.kt) before anything else runs, and the
 * safety net for the activity launch race of the head unit's Android 8.1 (API 27). Each step is wrapped: none of it can stop Driftwood starting.
 */
class DriftwoodApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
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
        // the car's screen started, or only Driftwood (an update, a crash)? Noted at every start, before anything asks
        try { org.oceanlive.nova.icc.CarStart.isStart(this) } catch (_: Throwable) {}
        // whoever sets the climate from now on: a driver's own stays away at this start, also if Driftwood starts again
        try { org.oceanlive.nova.icc.VhalBridge.onByHand = { org.oceanlive.nova.icc.CarProfiles.settle(this) } } catch (_: Throwable) {}
        // the installed apps' kinds for the driving rule (car/Driving.kt), read off the main thread
        try { org.oceanlive.nova.car.AppKindsLoader.start(this) } catch (_: Throwable) {}
        // the owner's car only: whether its new car controls are switched on; off until this has read it
        if (OwnerPreview.untriedCommands) try { Thread({ OwnerPreview.load(this) }, "owner-preview").start() } catch (_: Throwable) {}
        // spoken replies kept on the car: the ones not played for a month go
        try { Thread({ org.oceanlive.nova.voice.CloudVoice.trimOld(this) }, "tts-trim").apply { isDaemon = true }.start() } catch (_: Throwable) {}
    }
}

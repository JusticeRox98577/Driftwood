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
        LaunchRaceGuard.ensure()
        // the installed apps' kinds for the driving rule (car/Driving.kt), read off the main thread
        try { org.oceanlive.nova.car.AppKindsLoader.start(this) } catch (_: Throwable) {}
        // spoken replies kept on the car: the ones not played for a month go
        try { Thread({ org.oceanlive.nova.voice.CloudVoice.trimOld(this) }, "tts-trim").apply { isDaemon = true }.start() } catch (_: Throwable) {}
    }
}

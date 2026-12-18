package org.oceanlive.nova

import android.app.Application

/**
 * Driftwood's process start: the crash handler and safe start (CrashGuard.kt) before anything else runs, and the
 * safety net for the activity launch race of the head unit's Android 8.1 (API 27). Each step is wrapped: none of it can stop Driftwood starting.
 */
class DriftwoodApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
        SafeStart.load(this)
        LaunchRaceGuard.install()
    }
}

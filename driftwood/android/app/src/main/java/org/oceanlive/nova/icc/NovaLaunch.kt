package org.oceanlive.nova.icc

/**
 * Pure: lets one launch through per [windowMs]; the others in that window are coalesced into it (the one already on
 * its way brings the same screen to the front).
 */
class LaunchDebounce(private val windowMs: Long) {
    private var last: Long? = null

    @Synchronized fun allow(now: Long): Boolean {
        val l = last
        if (l != null && now - l in 0 until windowMs) return false
        last = now
        return true
    }
}

/**
 * Every launch of Driftwood's own screen (MainActivity) from our code goes through here: the floating Home button and
 * the quick settings sheet's tabs (BackButtonService.openNova, showNovaAnywhere), HomeRecovery, voice ("open the
 * battery tab"), the climate strip's shortcuts (openDriftwoodAt), Start with the car, and the reopen after an update
 * (UpdatedReceiver). Several of those can fire within a moment of each other; launches within [WINDOW_MS] of the last
 * are coalesced into it (the one on its way brings the same screen, and the shared OpenTab request still applies).
 *
 * This is hygiene, not the proven cure for the Android 8.1 (API 27) "reportSizeConfigurations: ActivityRecord not found" crash:
 * which launch that crash came from is not known, and the system's own launches of the HOME activity (Home pressed in
 * another app, the task restored after a crash) never pass through our code. The protection for those, and for any
 * launch, is LaunchRaceGuard (CrashGuard.kt). (Grants.restart's relaunch is an alarm after the process ends: one launch.)
 */
object NovaLaunch {
    const val WINDOW_MS = 500L
    private val gate = LaunchDebounce(WINDOW_MS)

    fun allow(): Boolean = gate.allow(android.os.SystemClock.elapsedRealtime())

    /**
     * Runs [launch] unless another launch went less than [WINDOW_MS] ago. Returns true when it launched or a launch
     * is already on its way (so no caller falls back to a second one), false when [launch] failed.
     */
    fun start(launch: () -> Unit): Boolean {
        if (!allow()) { runCatching { DriveLog.add("   (Driftwood launch coalesced with the one just before)") }; return true }
        return runCatching(launch).isSuccess
    }

    /** [intent] (one of Driftwood's own activities) started from [context], as a new task, on the main display if [mainDisplay]. */
    fun start(context: android.content.Context, intent: android.content.Intent, mainDisplay: Boolean = false): Boolean = start {
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (mainDisplay) check(org.oceanlive.nova.ui.startOnMainDisplay(context, intent)) else context.startActivity(intent)
    }
}

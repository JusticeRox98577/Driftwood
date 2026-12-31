package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import org.oceanlive.nova.car.Driving

/**
 * "Allow Pulse Companion": steps Driftwood back so the Pulse companion app can run over Fisker's launcher for a while.
 * Fisker's launcher comes back and is the home screen, and the bridge stops and stays off. After [DEFAULT_RESTARTS] restarts
 * of the screen Driftwood puts back what it changed. The mode only ends once Android says that Driftwood is the home screen
 * again: until then it is tried on, also after another restart.
 */
object PulseCompanion {
    private const val PREFS = "pulse_companion"
    private const val K_RESTARTS = "restarts_left"
    private const val K_ACTIVE = "active"
    private const val K_BOOT = "last_boot"
    /** What was there before, to put back; on where an earlier version didn't keep it. */
    private const val K_WAS_HOME = "was_home"
    private const val K_BRIDGE_ON = "bridge_was_on"
    private const val K_CHOSE_FISKER = "chose_fisker"
    const val DEFAULT_RESTARTS = 3

    /** The car's ADB is often not ready yet when the screen starts. */
    private const val TRIES = 20
    private const val PAUSE_MS = 15_000L

    const val NO_FISKER_HOME = "Fisker's home screen wasn't found, so nothing was changed"
    const val HOME_KEPT = "Android kept the old home screen, so the mode isn't on. Use Pick it myself, choose Fisker's, then try again"

    fun active(c: Context): Boolean = prefs(c).getBoolean(K_ACTIVE, false)

    fun restartsLeft(c: Context): Int = prefs(c).getInt(K_RESTARTS, 0)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Pure: the restarts left at a start of Driftwood that found [left]; one restart of the screen counts once. */
    fun leftNow(left: Int, sameBoot: Boolean): Int = if (sameBoot) left else (left - 1).coerceAtLeast(0)

    /** Pure: tries [back] until it worked (it says null) or nobody [wants] it any more, [tries] times at most. Whether it worked. */
    internal fun until(tries: Int, wants: () -> Boolean, back: () -> String?, pause: () -> Unit): Boolean {
        repeat(tries) { i ->
            if (!wants()) return false
            if (back() == null) return true
            if (i < tries - 1) pause()
        }
        return false
    }

    private fun fiskerHomeActivity(c: Context): String? =
        c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo }.firstOrNull { it.packageName == BackButtonService.FISKER }?.let { "${it.packageName}/${it.name}" }

    private fun setBridge(c: Context, on: Boolean) {
        val config = StartWithCar.load(c)
        StartWithCar.save(c, config.copy(entries = config.entries.map { if (it.pkg == StartWithCar.BRIDGE) it.copy(on = on) else it }))
    }

    /** Switches the mode on; null, or why it isn't on. Off the main thread. */
    fun enable(context: Context, restarts: Int = DEFAULT_RESTARTS): String? {
        val app = context.applicationContext
        if (FiskerLauncher.state(app) == FiskerLauncher.State.REMOVED) {
            val o = FiskerLauncher.run(app, FiskerLauncher.Command.BRING_BACK)
            ClimateOverlay.refreshLauncher(app, keepBar = true)
            if (o !is FiskerLauncher.Outcome.Done) return "Couldn't bring back Fisker's launcher: ${FiskerLauncher.message(o)}"
        }
        val home = fiskerHomeActivity(app) ?: return NO_FISKER_HOME
        val wasHome = Setup.novaIsHome(app)
        val choseFisker = HomeRecovery.savedChoice(app)
        HomeRecovery.setOwnerChoseFisker(app, true)          // first: nothing may take the home screen back in between
        runCatching { LocalAdb.exec("cmd package set-home-activity $home 2>&1", 10_000) }
        if (HomeRecovery.currentHome(app) != BackButtonService.FISKER) {
            HomeRecovery.setOwnerChoseFisker(app, choseFisker)
            return HOME_KEPT
        }
        prefs(app).edit().putBoolean(K_ACTIVE, true).putInt(K_RESTARTS, restarts).putString(K_BOOT, BootId.now)
            .putBoolean(K_WAS_HOME, wasHome).putBoolean(K_CHOSE_FISKER, choseFisker)
            .putBoolean(K_BRIDGE_ON, StartWithCar.bridgeOn(StartWithCar.load(app))).apply()
        NovaLaunch.refreshHome(app)
        setBridge(app, false)
        // The bridge lives in Fisker's updater. Never stopped while the car is being updated: then it is gone after the next restart.
        if (!VhalBridge.flashing()) runCatching { LocalAdb.exec("am force-stop ${Driving.FISKER_UPDATER}", 10_000) }
        DriveLog.add("Pulse Companion: on, $restarts restarts before Driftwood comes back")
        return null
    }

    /** Driftwood started: counts a restart of the screen and, after the last one, brings Driftwood back on a thread of its own. */
    fun atServiceStart(context: Context, running: () -> Boolean) {
        val app = context.applicationContext
        if (!active(app)) return
        val p = prefs(app)
        val left = leftNow(p.getInt(K_RESTARTS, 0), sameBoot = p.getString(K_BOOT, null) == BootId.now)
        p.edit().putString(K_BOOT, BootId.now).putInt(K_RESTARTS, left).apply()
        if (left > 0) {
            DriveLog.add("Pulse Companion: $left restart(s) left before Driftwood comes back")
            return
        }
        kotlin.concurrent.thread(name = "pulse-companion", isDaemon = true) {
            runCatching {
                until(TRIES, wants = { running() && active(app) }, back = { runCatching { disable(app) }.getOrElse { it.toString() } }) { Thread.sleep(PAUSE_MS) }
            }
        }
    }

    /** Puts back what [enable] changed; null, or why Driftwood isn't the home screen yet (the mode then stays on). Off the main thread. */
    @Synchronized
    fun disable(context: Context): String? {
        val app = context.applicationContext
        val p = prefs(app)
        if (!active(app)) return null
        if (p.getBoolean(K_WAS_HOME, true) && !Setup.novaIsHome(app)) {
            Setup.makeNovaHome(app)?.let { DriveLog.add("Pulse Companion: Driftwood isn't back yet: $it"); return it }
        }
        HomeRecovery.setOwnerChoseFisker(app, p.getBoolean(K_CHOSE_FISKER, false))
        if (p.getBoolean(K_BRIDGE_ON, true)) setBridge(app, true)
        NovaLaunch.refreshHome(app)
        p.edit().clear().apply()
        DriveLog.add("Pulse Companion: off, Driftwood is back")
        return null
    }

    fun statusText(c: Context): String {
        if (!active(c)) return ""
        val left = restartsLeft(c)
        return "Pulse Companion mode is on. Driftwood comes back after $left more restart${if (left != 1) "s" else ""}."
    }
}

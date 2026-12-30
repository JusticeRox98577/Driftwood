package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * "Allow Pulse Companion": steps Driftwood back so the Pulse companion app can run as the launcher for a while.
 * Brings back Fisker's launcher, sets it as the home screen, turns off the bridge's auto-start, and marks that the
 * owner chose Fisker (so Driftwood doesn't fight to come back). After [DEFAULT_RESTARTS] car restarts Driftwood
 * re-enables itself automatically.
 */
object PulseCompanion {
    private const val PREFS = "pulse_companion"
    private const val K_RESTARTS = "restarts_left"
    private const val K_ACTIVE = "active"
    private const val K_BOOT = "last_boot"
    const val DEFAULT_RESTARTS = 3

    fun active(c: Context): Boolean = prefs(c).getBoolean(K_ACTIVE, false)

    fun restartsLeft(c: Context): Int = prefs(c).getInt(K_RESTARTS, 0)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun fiskerHomeActivity(c: Context): String? {
        val fisker = c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo }
            .firstOrNull { it.packageName == BackButtonService.FISKER }
        return fisker?.let { "${it.packageName}/${it.name}" }
    }

    fun enable(context: Context, restarts: Int = DEFAULT_RESTARTS): String? {
        val app = context.applicationContext

        val fiskerState = FiskerLauncher.state(app)
        if (fiskerState == FiskerLauncher.State.REMOVED) {
            val o = FiskerLauncher.run(app, FiskerLauncher.Command.BRING_BACK)
            if (o !is FiskerLauncher.Outcome.Done) {
                val msg = FiskerLauncher.message(o)
                if (o !is FiskerLauncher.Outcome.NoSh) return "Couldn't bring back Fisker's launcher: $msg"
            }
        }

        HomeRecovery.setOwnerChoseFisker(app, true)

        val config = StartWithCar.load(app)
        val bridgeEntry = config.entries.firstOrNull { it.pkg == StartWithCar.BRIDGE }
        if (bridgeEntry?.on == true) {
            val updated = config.copy(entries = config.entries.map {
                if (it.pkg == StartWithCar.BRIDGE) it.copy(on = false) else it
            })
            StartWithCar.save(app, updated)
        }

        val activity = fiskerHomeActivity(app)
        if (activity != null) {
            runCatching { LocalAdb.exec("cmd package set-home-activity $activity 2>&1", 10_000) }
        } else {
            Setup.homeSettings(app)
        }

        prefs(app).edit()
            .putBoolean(K_ACTIVE, true)
            .putInt(K_RESTARTS, restarts)
            .putString(K_BOOT, BootId.now)
            .apply()

        DriveLog.add("Pulse Companion: enabled, $restarts restarts before Driftwood comes back")
        return null
    }

    fun atServiceStart(context: Context) {
        val app = context.applicationContext
        if (!active(app)) return
        val p = prefs(app)
        val lastBoot = p.getString(K_BOOT, null)
        if (lastBoot == BootId.now) return
        p.edit().putString(K_BOOT, BootId.now).apply()

        val left = p.getInt(K_RESTARTS, 0) - 1
        if (left > 0) {
            p.edit().putInt(K_RESTARTS, left).apply()
            DriveLog.add("Pulse Companion: $left restart(s) left before Driftwood comes back")
            return
        }

        disable(app)
    }

    fun disable(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().putBoolean(K_ACTIVE, false).putInt(K_RESTARTS, 0).apply()

        HomeRecovery.setOwnerChoseFisker(app, false)

        val config = StartWithCar.load(app)
        val updated = config.copy(entries = config.entries.map {
            if (it.pkg == StartWithCar.BRIDGE) it.copy(on = true) else it
        })
        StartWithCar.save(app, updated)

        runCatching { Setup.makeNovaHome(app) }
        DriveLog.add("Pulse Companion: restarts used up, Driftwood re-enabled")
    }

    fun statusText(c: Context): String {
        if (!active(c)) return ""
        val left = restartsLeft(c)
        return "Pulse Companion mode is on. Driftwood comes back after $left more restart${if (left != 1) "s" else ""}."
    }
}

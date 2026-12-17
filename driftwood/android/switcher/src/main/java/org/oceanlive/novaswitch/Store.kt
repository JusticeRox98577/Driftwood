package org.oceanlive.novaswitch

import android.content.Context
import org.oceanlive.novaswitch.logic.Flow
import org.oceanlive.novaswitch.logic.SettingsFilter
import org.oceanlive.novaswitch.logic.Step
import java.io.File

/** The switch's saved state: the step (written with commit(), so a kill right after still finds it) and the kept files. */
class Store(c: Context) {
    private val ctx = c.applicationContext
    private val p = ctx.getSharedPreferences("switch", Context.MODE_PRIVATE)

    val apk: File get() = File(ctx.filesDir, "nova-public.apk")
    val settings: File get() = File(ctx.filesDir, "settings.json")

    var step: Step
        get() = Flow.parse(p.getString("step", null))
        set(v) { p.edit().putString("step", v.name).commit() }

    /** When the settings were handed over (ms since 1970); they are wiped after [SettingsFilter.MAX_AGE_MS]. */
    var settingsAt: Long
        get() = p.getLong("settingsAt", 0)
        set(v) { p.edit().putLong("settingsAt", v).commit() }

    /** The installer session left open on Android's install screen, or -1. */
    var session: Int
        get() = p.getInt("session", -1)
        set(v) { p.edit().putInt("session", v).commit() }

    /** What Nova said the public APK is: checked again right before installing it. */
    var expectedSha: String
        get() = p.getString("sha", "") ?: ""
        set(v) { p.edit().putString("sha", v).commit() }
    var expectedSize: Long
        get() = p.getLong("size", 0)
        set(v) { p.edit().putLong("size", v).commit() }

    /**
     * Install public Nova by itself as soon as test Nova is seen gone. Saved (not a field), so it survives the process
     * dying while Android's uninstall screen is up, and it is also set on the Settings app-page fallback.
     */
    var autoInstall: Boolean
        get() = p.getBoolean("autoInstall", false)
        set(v) { p.edit().putBoolean("autoInstall", v).commit() }

    /** Public Nova asked for the settings and got some (false: it got none, or never asked). For the last screen. */
    var settingsDelivered: Boolean
        get() = p.getBoolean("delivered", false)
        set(v) { p.edit().putBoolean("delivered", v).commit() }

    /** Shown on the screen: always one of the fixed, plain lines in this app; technical details only go to the log. */
    var lastError: String?
        get() = p.getString("error", null)
        set(v) { p.edit().putString("error", v).commit() }

    /** The settings for public Nova, or null (none, or too old: then wiped). */
    @Synchronized fun readSettings(now: Long = System.currentTimeMillis()): String? {
        val f = settings
        if (!f.exists()) return null
        if (SettingsFilter.expired(settingsAt, now)) { wipeSettings(); return null }
        return runCatching { f.readText() }.getOrNull()
    }

    /** Wipes the settings when they are older than [SettingsFilter.MAX_AGE_MS]: at every screen and at every car start. */
    @Synchronized fun expireSettings(now: Long = System.currentTimeMillis()) {
        if (settings.exists() && SettingsFilter.expired(settingsAt, now)) wipeSettings()
    }

    /** Replaces the staged settings with [json] (already filtered). */
    @Synchronized fun putSettings(json: String, now: Long = System.currentTimeMillis()) {
        val tmp = File(ctx.filesDir, "settings.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(settings)) { tmp.delete(); return }
        settingsAt = now
    }

    @Synchronized fun wipeSettings() { settings.delete(); p.edit().remove("settingsAt").commit() }

    /** Everything this app kept: used at Finish. */
    @Synchronized fun wipeAll() { wipeSettings(); apk.delete(); File(ctx.filesDir, "incoming.apk").delete() }
}

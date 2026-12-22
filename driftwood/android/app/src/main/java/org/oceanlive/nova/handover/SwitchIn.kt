package org.oceanlive.nova.handover

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.icc.LocalAdb
import kotlin.concurrent.thread

/**
 * Public Nova's side of the move (docs/nova-switch.md, "Contract for the Nova side", public Nova): on its first start
 * after the install, when Nova Switch is there and signed with Ocean Live's release certificate, takes the carried-over
 * settings from it (once), keeps only the allow-listed ones that pass their checks (SwitchSettings.forImport), makes
 * Nova the home screen again when "Nova as home" is on, and removes Nova Switch. Never in the owner's test build.
 */
object SwitchIn {
    private const val TAG = "SwitchIn"
    private const val PREFS = "nova_switch_in"
    private const val TAKEN = "taken"

    /** What happened, for the tests and the log. */
    enum class Outcome { NOT_HERE, WRONG_HELPER, ALREADY, NOTHING, APPLIED }

    /** How long after this Nova's install the settings are still taken (Nova Switch opens it right after the install). */
    const val FIRST_START_MS = 24L * 60 * 60 * 1000

    /** The longest Nova's start waits for Nova Switch's answer (Android starts Nova Switch for it): the screen is blank until then. */
    const val ANSWER_LIMIT_MS = 2_000L

    /**
     * Runs [ask] on its own thread and waits up to [limitMs] for its answer. An answer after that isn't lost (the settings
     * are served only once): [late] gets it, on that thread, and null comes back here.
     */
    internal fun <T : Any> within(limitMs: Long, late: (T) -> Unit, ask: () -> T?): T? {
        val lock = Object()
        var answer: T? = null
        var done = false
        var gaveUp = false
        thread(name = "nova-switch-ask", isDaemon = true) {
            val a = runCatching { ask() }.getOrNull()
            val tooLate = synchronized(lock) { answer = a; done = true; lock.notifyAll(); gaveUp }
            if (tooLate && a != null) runCatching { late(a) }
        }
        synchronized(lock) {
            val until = System.nanoTime() + limitMs * 1_000_000
            while (!done) {
                val left = (until - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                lock.wait(left)
            }
            if (!done) gaveUp = true
            return if (done) answer else null
        }
    }

    /**
     * Pure: whether to ask Nova Switch at all: not in the test build, only once, only with Nova Switch installed, and only
     * in the first day after this Nova was installed ([installedForMs]), so settings changed since are never overwritten.
     */
    fun shouldAsk(testBuild: Boolean, alreadyTaken: Boolean, helperInstalled: Boolean, installedForMs: Long): Boolean =
        !testBuild && !alreadyTaken && helperInstalled && installedForMs in 0..FIRST_START_MS

    /**
     * Pure: whether the settings provider is Nova Switch's: the authority is served by [providerPkg] = Nova Switch, and
     * that package is signed with exactly Ocean Live's release certificate ([certs]) and isn't a system app.
     */
    fun helperOk(providerPkg: String?, certs: List<String>?, systemApp: Boolean): Boolean =
        providerPkg == SwitchPins.HELPER && !systemApp && certs != null && certs.size == 1 && certs[0].lowercase() == SwitchPins.PUBLIC_CERT

    /**
     * Runs on Nova's start (MainActivity, before the driver profiles read the settings). Quick when Nova Switch isn't
     * installed (one package lookup). Waits for the provider call, a small answer from a local app, up to [ANSWER_LIMIT_MS].
     */
    fun onStart(context: Context): Outcome {
        val c = context.applicationContext
        val pm = c.packageManager
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        @Suppress("DEPRECATION")
        val helper = runCatching { pm.getPackageInfo(SwitchPins.HELPER, PackageManager.GET_SIGNATURES) }.getOrNull()
        val installedAt = runCatching { pm.getPackageInfo(c.packageName, 0).firstInstallTime }.getOrDefault(0L)
        if (!shouldAsk(BuildConfig.NOVA_ICC_TEST, p.getBoolean(TAKEN, false), helper != null, System.currentTimeMillis() - installedAt)) {
            if (helper != null) tidy(c)
            return if (helper == null) Outcome.NOT_HERE else Outcome.ALREADY
        }
        val provider = runCatching { pm.resolveContentProvider(SwitchPins.SETTINGS_AUTHORITY, 0) }.getOrNull()
        val certs = SwitchOut.certs(helper!!)
        if (!helperOk(provider?.packageName, certs, isSystemApp(helper.applicationInfo?.flags ?: 0))) {
            Log.w(TAG, "Nova Switch here isn't Ocean Live's: nothing taken")
            return Outcome.WRONG_HELPER
        }
        // served once: whatever came, it isn't asked for again (a null answer: nothing to take, or not yet allowed)
        val take = { json: String ->
            apply(c, json)
            p.edit().putBoolean(TAKEN, true).commit()
            Log.i(TAG, "settings from Nova Switch: taken")
            afterwards(c)
            Unit
        }
        val json = within(ANSWER_LIMIT_MS, late = take) {
            c.contentResolver.call(Uri.parse("content://${SwitchPins.SETTINGS_AUTHORITY}"), SwitchPins.SETTINGS_METHOD, null, null)
                ?.getString(SwitchPins.SETTINGS_KEY)
        }
        if (json == null) { Log.i(TAG, "settings from Nova Switch: none yet"); return Outcome.NOTHING }
        take(json)
        return Outcome.APPLIED
    }

    /** Stores the allow-listed, checked settings in [json] right away (they are served once). */
    fun apply(c: Context, json: String): Int {
        val changes = SwitchSettings.forImport(json) { org.oceanlive.nova.cluster.Telltales.sanitize(it) }
        for ((file, list) in changes.groupBy { it.first.file }) {
            val e = c.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for ((a, v) in list) when (a.kind) {
                SwitchKind.STRING, SwitchKind.JSON_LIST -> e.putString(a.key, v as String)
                SwitchKind.INT -> e.putInt(a.key, v as Int)
                SwitchKind.FLOAT -> e.putFloat(a.key, v as Float)
                SwitchKind.BOOL -> e.putBoolean(a.key, v as Boolean)
                SwitchKind.STRING_SET -> @Suppress("UNCHECKED_CAST") e.putStringSet(a.key, v as Set<String>)
            }
            e.commit()
        }
        return changes.size
    }

    /**
     * Off the main thread: Nova as the home screen again when "Nova as home" is on (Nova Switch's home entry is off by
     * now), then Nova Switch removed: through the car's ADB when it answers, else Android's uninstall dialog (one OK).
     * Grants and the first-start setup (AutoSetup) run by themselves on a fresh install.
     */
    private fun afterwards(c: Context) = thread(name = "nova-switch-in", isDaemon = true) {
        val adb = runCatching { LocalAdb.available() }.getOrDefault(false)
        if (adb && org.oceanlive.nova.icc.DriveOverlay.replacesHome(c)) runCatching { org.oceanlive.nova.icc.Setup.makeNovaHome(c) }
        removeHelper(c, adb)
    }

    /** Removes Nova Switch (only Ocean Live's: checked again right before). */
    fun removeHelper(c: Context, adb: Boolean) {
        @Suppress("DEPRECATION")
        val h = runCatching { c.packageManager.getPackageInfo(SwitchPins.HELPER, PackageManager.GET_SIGNATURES) }.getOrNull() ?: return
        if (!helperOk(SwitchPins.HELPER, SwitchOut.certs(h), isSystemApp(h.applicationInfo?.flags ?: 0))) return
        if (adb && runCatching { LocalAdb.exec("pm uninstall ${SwitchPins.HELPER}", 30_000) }.isSuccess) {
            if (runCatching { c.packageManager.getPackageInfo(SwitchPins.HELPER, 0) }.isFailure) return
        }
        if (org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)) return   // the next start asks
        @Suppress("DEPRECATION")
        runCatching {
            c.startActivity(Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:${SwitchPins.HELPER}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /**
     * A Nova Switch left over once its settings were taken or the first day is over (an uninstall that was cancelled):
     * asked again on a later start. Only Ocean Live's Nova Switch (removeHelper checks), never from the test build.
     */
    private fun tidy(c: Context) {
        if (BuildConfig.NOVA_ICC_TEST) return
        thread(name = "nova-switch-tidy", isDaemon = true) {
            removeHelper(c, runCatching { LocalAdb.available() }.getOrDefault(false))
        }
    }
}

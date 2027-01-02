package org.oceanlive.nova.icc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.ui.GalaxyTheme
import org.oceanlive.nova.ui.Themes

/**
 * "Theme Android Settings" at run time ([DarkSettings] decides): puts the add-ons in place through the car's own
 * ADB, quietly and not while driving, and switches them when the look turns dark or light. It never restarts the car's screen and
 * writes to no system partition. A car without one of the apps, or without ADB, goes on as before.
 */
object DarkSettingsRunner {
    private const val K_ON = "darkSettings"
    /** Nothing before this: Driftwood and the car have enough to do as they start. */
    private const val CALM_MS = 60_000L
    /** How often the look is compared with what was set last (nothing is asked of Android for it). */
    private const val LOOK_MS = 5_000L
    /** After no answer, or an answer that changed nothing; after [TRIES] of those it rests until the look changes. */
    private const val FAR_MS = 60_000L
    private const val TRIES = 3
    private const val REMOTE = "/data/local/tmp/driftwood-dark-settings.apk"

    /** What the page shows. [waits]: installed, but Android only starts it with the screen's next restart. */
    data class Shown(val on: Boolean = true, val waits: Boolean = false)
    private val state = MutableStateFlow(Shown())
    val shown: StateFlow<Shown> get() = state

    /** For the pictures of the pages. */
    internal fun setForPreview(s: Shown) { state.value = s }

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    private fun log(m: String) { runCatching { DriveLog.add("Dark Android Settings: $m"); android.util.Log.i("DarkSettings", m) } }

    private var thread: Thread? = null
    private val wake = Object()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** One attempt to install per start of Driftwood. */
    private var tried = false
    /** What the add-ons were last seen or set to; null: not known, Android is asked. */
    private var settled: Set<DarkSettings.Part>? = null
    /** Installed by this process, not switched since ([DarkSettings.changes]); a restart of the screen does the same. */
    private val renewed = HashSet<DarkSettings.Part>()
    private var failures = 0
    private var failedFor: Set<DarkSettings.Part>? = null
    private var sunAt = Long.MIN_VALUE / 2

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        state.value = state.value.copy(on = prefs(c).getBoolean(K_ON, true))
        thread = Thread({
            var wait = CALM_MS
            while (!Thread.currentThread().isInterrupted) {
                try { synchronized(wake) { wake.wait(wait) } } catch (_: InterruptedException) { return@Thread }
                wait = try { step(c) } catch (_: InterruptedException) { return@Thread } catch (e: Exception) { failed("${e.message}") }
            }
        }, "dark-settings").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    @Synchronized fun stop() { thread?.interrupt(); thread = null }

    /** The switch in Settings. Off: Android's own colours. */
    fun setOn(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(K_ON, on).apply()
        state.value = state.value.copy(on = on)
        synchronized(wake) { wake.notifyAll() }
    }

    /** One look (the runner's thread); how long until the next. */
    private fun step(c: Context): Long {
        val on = state.value.on
        if (on && !followLook(c)) return LOOK_MS
        // an unread gear doesn't hold it back: a car whose bridge doesn't run would keep Android's white pages for good
        val drives = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle)
        if (DarkSettings.mayInstall(on, tried, drives)) { tried = true; install(c) }
        val want = DarkSettings.wanted(on, Themes.current.palette.light)
        if (want == settled) return LOOK_MS
        if (failedFor != want) failures = 0
        failedFor = want
        if (failures >= TRIES) return LOOK_MS
        val there = DarkSettings.Part.entries.filter { version(c, it.pkg) != null }.toSet()
        if (there.isEmpty()) return done(want)
        val listed = DarkSettings.listed(LocalAdb.exec(DarkSettings.list(), 20_000))
        state.value = state.value.copy(waits = DarkSettings.waiting(there, listed))
        val changes = DarkSettings.changes(listed, want, renewed)
        val front = if (changes.isEmpty()) null else DarkSettings.settingsInFront(LocalAdb.exec("dumpsys activity activities | grep ResumedActivity", 20_000))
        when (DarkSettings.step(changes, front)) {
            DarkSettings.Step.DONE -> return done(want)
            DarkSettings.Step.WAIT -> return LOOK_MS
            DarkSettings.Step.SWITCH -> Unit
        }
        val said = changes.flatMap { DarkSettings.commands(it, listed[it.pkg] == true, it in want) }.map { LocalAdb.exec(it, 20_000).trim() }.filter { it.isNotEmpty() }
        if (DarkSettings.changes(DarkSettings.listed(LocalAdb.exec(DarkSettings.list(), 20_000)), want).isNotEmpty())
            return failed("not switched to ${want.names()}: ${said.joinToString("; ").ifEmpty { "Android didn't say why" }}")
        renewed.clear()
        log("on: ${want.names()}")
        return done(want)
    }

    private fun Set<DarkSettings.Part>.names() = if (isEmpty()) "none" else joinToString { it.name }

    private fun done(want: Set<DarkSettings.Part>): Long { settled = want; failures = 0; return LOOK_MS }

    private fun failed(why: String): Long { failures++; log(why.replace('\n', ' ').take(200)); return FAR_MS }

    /**
     * Keeps the look at the right time of day also while no page of Driftwood is open, whose own check is gone then
     * (ui/Theme.kt NovaTheme): the date, the hour and the sun, once a minute. False: the main thread was too busy to say.
     */
    private fun followLook(c: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - sunAt < 60_000) return true
        val galaxy = GalaxyTheme.activeNow(c)
        val night = Themes.nightNow(c)
        val set = java.util.concurrent.CountDownLatch(1)
        main.post {
            try { Themes.load(c); Themes.galaxyChanged(galaxy); Themes.tick(); if (night != null) Themes.nightChanged(night) } finally { set.countDown() }
        }
        if (!set.await(5, java.util.concurrent.TimeUnit.SECONDS)) return false
        sunAt = now
        return true
    }

    private fun version(c: Context, pkg: String): Long? = runCatching { @Suppress("DEPRECATION") c.packageManager.getPackageInfo(pkg, 0).versionCode.toLong() }.getOrNull()

    /** Installs what is missing or older than Driftwood's own. What goes wrong is only noted. */
    private fun install(c: Context) {
        for (p in DarkSettings.Part.entries) {
            val file = File(c.cacheDir, "dark-settings.apk")
            try {
                val target = version(c, p.target) != null
                if (!target) { log("${p.target} isn't on this car"); continue }
                val app = c.packageManager.getResourcesForApplication(p.target)
                if (!DarkSettings.fits(p) { app.getIdentifier(it, "style", p.target) }) { log("${p.target} is another one than ${p.pkg} is made for"); continue }
                c.assets.open(p.asset).use { i -> file.outputStream().use { i.copyTo(it) } }
                @Suppress("DEPRECATION") val carried = c.packageManager.getPackageArchiveInfo(file.path, 0)?.versionCode?.toLong()
                if (carried == null) { log("${p.asset} can't be read"); continue }
                if (!DarkSettings.needed(target, version(c, p.pkg), carried)) continue
                if (!LocalAdb.available()) { log("the car's ADB didn't answer"); return }
                LocalAdb.push(file, REMOTE)
                var said = LocalAdb.exec(DarkSettings.install(REMOTE), 120_000, retry = false)
                if (DarkSettings.otherKey(said)) {
                    LocalAdb.exec(DarkSettings.uninstall(p), 60_000, retry = false)
                    said = LocalAdb.exec(DarkSettings.install(REMOTE), 120_000, retry = false)
                }
                log(if (DarkSettings.installed(said)) "${p.pkg} $carried installed" else "${p.pkg} not installed: ${said.trim().replace('\n', ' ').take(200)}")
                renewed += p
                settled = null                                   // Android may know it already: it is asked again
                runCatching { LocalAdb.exec("rm -f $REMOTE", 20_000) }
            } catch (e: InterruptedException) { throw e } catch (e: Exception) { log("${p.pkg} not installed: ${e.message}") } finally { file.delete() }
        }
    }
}

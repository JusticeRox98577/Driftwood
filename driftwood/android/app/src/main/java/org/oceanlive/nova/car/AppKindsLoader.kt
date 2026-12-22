package org.oceanlive.nova.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Fills [AppKinds.cache] off the main thread: once at process start (DriftwoodApp) and again whenever an app is
 * installed, updated or removed (a receiver registered here, at runtime), a moment after the last of a run of such
 * changes. Not before the box is unlocked after a restart: until then Android answers with only the few apps that run
 * locked, and every other app would look uninstalled (and be covered). Reads only: PackageManager's list of
 * installed apps, each one's declared category (API 26+) and which apps answer a plain web link (browsers).
 * A read that fails is tried again a few times and leaves the cache as it was (null at first: the old Park-only rule).
 */
object AppKindsLoader {
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "app-kinds").apply { isDaemon = true } }
    @Volatile private var started = false
    private var waiting: ScheduledFuture<*>? = null

    /** An update sends removed, added and replaced within a second or so: one read after the last of them. */
    private const val SETTLE_MS = 1_500L
    private const val TRIES = 4

    /** Pure: how long after failed try [n] (1, 2, …) the next one comes, or null: given up until the next change. */
    internal fun retryAfterMs(n: Int): Long? = if (n >= TRIES) null else 5_000L shl (2 * (n - 1))   // 5, 20, 80 s

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                // an app turning one of its activities on or off (a browser activity, say) sends only this
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = later(app, SETTLE_MS, 1)
            }, filter)
            // its own filter: one with a data scheme never matches this
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) = refresh(app)
            }, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        } catch (_: Throwable) {}
        refresh(app)
    }

    /** Reads every installed app's kind again, on the loader's own thread. */
    fun refresh(context: Context) = later(context.applicationContext, 0, 1)

    /** One read in [delayMs], in place of one still waiting; [attempt] counts the failed ones before it. */
    @Synchronized private fun later(app: Context, delayMs: Long, attempt: Int) {
        try {
            waiting?.cancel(false)
            waiting = io.schedule({ load(app, attempt) }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {}
    }

    private fun load(app: Context, attempt: Int) {
        // still locked: ACTION_USER_UNLOCKED reads them
        if (app.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return
        try { AppKinds.cache = read(app.packageManager) } catch (e: Throwable) {
            Log.w("AppKinds", "couldn't read the installed apps (try $attempt)", e)
            retryAfterMs(attempt)?.let { later(app, it, attempt + 1) }
        }
    }

    private fun read(pm: PackageManager): Map<String, AppKinds.Kind> {
        val installed = pm.getInstalledApplications(0).map {
            AppKinds.Installed(it.packageName, if (Build.VERSION.SDK_INT >= 26) it.category else ApplicationInfo.CATEGORY_UNDEFINED)
        }
        val browsers = HashSet<String>()
        for (url in listOf("http://example.com", "https://example.com")) {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            // MATCH_ALL: every app that answers, not only the default browser
            pm.queryIntentActivities(view, PackageManager.MATCH_ALL).forEach { browsers += it.activityInfo.packageName }
        }
        return AppKinds.build(installed, browsers)
    }
}

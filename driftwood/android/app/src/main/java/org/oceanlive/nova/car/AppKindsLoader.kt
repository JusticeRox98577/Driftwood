package org.oceanlive.nova.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.util.concurrent.Executors

/**
 * Fills [AppKinds.cache] off the main thread: once at process start (DriftwoodApp) and again whenever an app is
 * installed, updated or removed (a receiver registered here, at runtime). Reads only: PackageManager's list of
 * installed apps, each one's declared category (API 26+) and which apps answer a plain web link (browsers).
 * Any failure leaves the cache as it was (null at first: the old Park-only rule).
 */
object AppKindsLoader {
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "app-kinds").apply { isDaemon = true } }
    @Volatile private var started = false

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
                override fun onReceive(c: Context, i: Intent) = refresh(app)
            }, filter)
        } catch (_: Throwable) {}
        refresh(app)
    }

    /** Reads every installed app's kind again, on the loader's own thread. */
    fun refresh(context: Context) {
        try { io.execute { try { AppKinds.cache = read(context.packageManager) } catch (_: Throwable) {} } } catch (_: Throwable) {}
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

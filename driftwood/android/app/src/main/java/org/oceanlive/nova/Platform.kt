package org.oceanlive.nova

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log

object BuildConfigInfo {
    /** Picture tests: the version and its code, which their stand-in for Android doesn't know. */
    @Volatile internal var preview: Pair<String, Long>? = null

    fun version(context: Context): String = preview?.first
        ?: runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    fun versionCode(context: Context): Long = preview?.second
        ?: runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        }.getOrNull() ?: 0L
}

/**
 * Setting the UART speed. Java can't do termios, so this runs stty; the Nova system image also sets it (init.rc), so
 * stty is only a fallback. When stty can't be run at all (no such binary: Android 8's toybox on the ICC), that is
 * remembered for the life of the process and logged once, instead of a fork and a stack trace on every try.
 */
object Uart {
    @Volatile private var sttyMissing = false
    @Volatile private var loggedFailure = false
    private const val STTY_LIMIT_S = 2L

    fun configure(path: String, baud: Int) {
        if (sttyMissing) return
        runCatching {
            val p = ProcessBuilder("stty", "-F", path, baud.toString(), "raw", "-echo", "-ixon", "-ixoff", "-crtscts")
                .redirectErrorStream(true).start()
            // a UART whose driver hangs would hold the link thread (and every port) for good
            if (!p.waitFor(STTY_LIMIT_S, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly()
                Log.w("Uart", "stty for $path took too long; going on without it")
            }
        }.onFailure {
            if (it is java.io.IOException) sttyMissing = true          // start() itself failed: no stty to run
            if (!loggedFailure) { loggedFailure = true; Log.w("Uart", "stty failed for $path (not logged again)", it) }
        }
    }
}

/** Shutting the module down when the supervisor asks (the car went to sleep). */
object Power {
    /**
     * Needs android.permission.SHUTDOWN, which only a privileged app in the Nova system image has
     * (docs/nova-app.md). Without it Android never shuts down, so no acknowledgement goes out (NovaService sends it on
     * ACTION_SHUTDOWN) and the supervisor cuts the power at its 30 s limit. [stillWanted] is asked once more just before.
     */
    fun shutdown(context: Context, stillWanted: () -> Boolean) {
        Handler(Looper.getMainLooper()).postDelayed({
            if (!stillWanted()) return@postDelayed
            try {
                val i = Intent("com.android.internal.intent.action.REQUEST_SHUTDOWN")
                    .putExtra("android.intent.extra.KEY_CONFIRM", false)
                    .putExtra("android.intent.extra.USER_REQUESTED_SHUTDOWN", false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
            } catch (e: Exception) {
                Log.w("Power", "shutdown not allowed; the supervisor will cut power", e)
            }
        }, 300L) // a moment for the driver who comes straight back
    }
}

package org.oceanlive.nova.icc

import android.content.Context

/**
 * The bottom of the Ocean's main screen sits behind the climate strip's housing. Nova keeps clear of it itself
 * (the dock position), and Fisker's screens are laid out for it, but other apps (maps, ABRP, Firefox) draw their
 * controls there. While such an app is in front, Android is told to keep every app clear of the bottom strip
 * (`wm overscan`, through the car's ADB); Nova and Fisker's own screens get the whole screen back.
 */
object AppMargin {
    @Volatile private var applied: Int? = null          // the bottom margin Android has now (null: not known, or the last change failed)
    @Volatile private var wanted = 0                     // the margin for the app in front now
    /** One worker, so two quick changes can't reach Android in the wrong order. */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "app-margin").apply { isDaemon = true } }
    @Volatile private var forcedOnce = false             // novaInFront has reset Android's margin once this process

    /**
     * The margin in pixels: the same as the gap under Nova's dock (Settings, Dock position), so other apps end exactly
     * where Nova's dock does.
     */
    fun px(c: Context): Int {
        val dp = c.getSharedPreferences("nova", Context.MODE_PRIVATE).getInt("dockLift", org.oceanlive.nova.ui.DockLift.DEFAULT)
        return marginPx(dp, c.resources.displayMetrics.density)
    }

    /** Pure: the dock's gap in dp as screen pixels. */
    fun marginPx(dockLiftDp: Int, density: Float): Int = Math.round(dockLiftDp * density)

    /**
     * Pure: whether an app keeps clear of the bottom strip by itself (Nova, Fisker's, the system's, CoastPlay). With a
     * margin for CoastPlay, Nova was laid out twice each time the driver came back from it: the page jumped.
     */
    fun ownLayout(pkg: String, nova: String): Boolean =
        pkg == nova || pkg.startsWith("com.tomtom.") || pkg.startsWith("com.harman.") || pkg.startsWith("com.fisker.") ||
            pkg == "android" || (pkg.startsWith("com.android.") && pkg != "com.android.chrome") || pkg == "cn.manstep.phonemirrorBox" ||
            pkg == "com.coastplay"

    /** Pure: the bottom margin for [pkg]: none for apps with their own layout, and none in landscape (the strip is only
     * in the way in portrait; in landscape the margin only left an empty bar). */
    fun marginFor(pkg: String, nova: String, landscape: Boolean, px: Int): Int =
        if (landscape || ownLayout(pkg, nova)) 0 else px

    /** Called when an app comes to the front, and again when the screen rotates. */
    fun onFront(c: Context, pkg: String, force: Boolean = false) {
        val landscape = c.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        wanted = marginFor(pkg, c.packageName, landscape, px(c))
        if (force) applied = null
        if (wanted == applied) return
        if (LocalAdb.knownAbsent()) return                   // no local adbd: nothing can be changed, don't queue on it
        worker.execute { runCatching { settle() } }
    }

    /** On the worker: gives Android the margin wanted now, again if that changed meanwhile. A failure is tried again at the next [onFront]. */
    private fun settle() {
        while (true) {
            val want = wanted
            if (want == applied) return
            // one short try, so a car without adbd doesn't hold the ADB lock for ~30 s per call
            val ok = runCatching { LocalAdb.exec(if (want == 0) "wm overscan reset" else "wm overscan 0,0,0,$want", 10_000, waitMs = 1_500, retry = false) }.isSuccess
            applied = if (ok) want else null
            if (!ok) return
        }
    }

    /**
     * Nova is on screen: give it the whole screen back, whatever Android was left with. Android keeps the margin
     * through restarts and updates, and the floating-button service that normally clears it can start late.
     */
    fun novaInFront(c: Context) {
        // forced once per process (Android keeps an old margin across restarts); after that a resume with the margin
        // already 0 changes nothing, so no `wm` run and no relayout of every window on each return to Home
        val force = !forcedOnce
        forcedOnce = true
        onFront(c, c.packageName, force = force)
    }
}

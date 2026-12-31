package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import kotlin.concurrent.thread

/**
 * Keeps a new owner from getting locked out of Driftwood before the setup tour has run.
 *
 * Right after installing, Android shows "Select a Home app" (Fisker / Driftwood / Settings) the first time Home is
 * pressed. An owner who picks Fisker + Always lands in Fisker's screen, which has no app list: no way back in, the
 * tour (which makes Driftwood the home screen) never runs, and the floating buttons are never switched on.
 *  1. [claimOnOpen]: every time Driftwood opens or comes to the front (MainActivity.onResume) while the tour isn't
 *     finished, it makes itself the home screen over the car's ADB (on the very first open, before Home is ever
 *     pressed, so the chooser never appears).
 *  2. [atServiceStart] / [onFiskerHome]: while the tour isn't finished and Driftwood isn't the home screen, Driftwood
 *     comes to the front once per car start, in Park only (gear P read; an unknown gear is not Park), and only over
 *     Fisker's home or Android's chooser, never over CoastPlay (CarPlay / Android Auto).
 * Neither acts once the tour is finished or skipped, nor after the owner chose Fisker's home on purpose
 * (Developer tools, "Back to Fisker's", or "Open Driftwood instead of Fisker's home" off).
 */
object HomeRecovery {
    /** What Android's own home chooser is (ResolverActivity), when no home app is set. */
    private const val ANDROID = "android"
    private const val PREFS = "nova"
    private const val OWNER_FISKER = "homeOwnerChoseFisker"
    private const val RAISED_BOOT = "homeRecoveryBootId"

    /**
     * Pure: whether Driftwood makes itself the home screen now. Only while the tour isn't finished, the car's ADB
     * answers, and the home screen is Fisker's or none yet (Android's chooser): another launcher the owner installed,
     * or Driftwood Switch during a move ([currentHome]), is left alone.
     */
    fun claim(tourDone: Boolean, isHome: Boolean, adb: Boolean, ownerChoseFisker: Boolean, currentHome: String?): Boolean =
        !tourDone && !isHome && adb && !ownerChoseFisker && homeIsOurs(currentHome)

    /**
     * Pure: whether Driftwood comes to the front now so a stuck owner gets back in. Only while the tour isn't finished
     * and Driftwood isn't the home screen, in Park (gear P read), at most once per car start, never after the owner
     * chose Fisker's home, and only over Fisker's home or Android's chooser ([homeIsOurs]): never over another launcher.
     * Never over CoastPlay: not while it is the app in front ([frontPkg], CoastPlaySwap.novaMayTakeFront), nor while
     * it is chosen or showing its drive window ([coastActive]); CarPlay or Android Auto would lose the screen.
     */
    fun decide(tourDone: Boolean, isHome: Boolean, parked: Boolean, alreadyThisStart: Boolean, ownerChoseFisker: Boolean,
               currentHome: String?, frontPkg: String? = null, coastActive: Boolean = false): Boolean =
        !tourDone && !isHome && parked && !alreadyThisStart && !ownerChoseFisker && homeIsOurs(currentHome) &&
            CoastPlaySwap.novaMayTakeFront(frontPkg) && !coastActive

    /**
     * Pure: the home screen is one Driftwood may take over or come up in front of: none yet (Android's chooser) or
     * Fisker's. Another launcher the owner installed, or Driftwood Switch during a move, is left alone.
     */
    fun homeIsOurs(currentHome: String?): Boolean =
        currentHome == null || currentHome == ANDROID || currentHome == BackButtonService.FISKER

    /** Pure: how long the service waits for the car's gear at start (it often comes a few seconds after boot). */
    const val GEAR_WAIT_MS = 90_000L

    private val claiming = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun tourDone(c: Context) = prefs(c).getBoolean("tourDone", false)

    /** The owner chose Fisker's home on purpose (Developer tools), or switched "Open Driftwood instead of Fisker's home" off. */
    fun ownerChoseFisker(c: Context) = prefs(c).getBoolean(OWNER_FISKER, false) || !DriveOverlay.replacesHome(c)

    /** Only the choice as it is saved, without the switch that [ownerChoseFisker] looks at too. */
    fun savedChoice(c: Context) = prefs(c).getBoolean(OWNER_FISKER, false)

    fun setOwnerChoseFisker(c: Context, chose: Boolean) = prefs(c).edit().putBoolean(OWNER_FISKER, chose).apply()

    /** The package of the car's home screen now: "android" while Android would ask (no default), null if none. */
    fun currentHome(c: Context): String? = runCatching {
        c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }.getOrNull()

    /** This start of Android: the kernel's boot id (wall-clock fallback), as BackButtonService keeps it. */
    private val bootIdCached: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000).toString()
    }

    private fun raisedThisStart(c: Context) = prefs(c).getString(RAISED_BOOT, null) == bootIdCached

    private fun parked() = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)

    /**
     * Driftwood opened or came to the front (MainActivity.onResume, ICC): while the tour isn't finished, make Driftwood the home screen at once, off the
     * main thread (the car's ADB). Records that the tour isn't finished yet, so an older install's missing value is clear.
     */
    fun claimOnOpen(context: Context) {
        val c = context.applicationContext
        val p = prefs(c)
        if (!p.contains("tourDone")) p.edit().putBoolean("tourDone", false).apply()
        if (tourDone(c) || Setup.novaIsHome(c) || ownerChoseFisker(c)) return
        if (!claiming.compareAndSet(false, true)) return      // one claim at a time (onResume can come quickly again)
        thread(name = "home-claim", isDaemon = true) {
            try {
                val adb = Setup.adbWorks()
                if (!claim(tourDone(c), Setup.novaIsHome(c), adb, ownerChoseFisker(c), currentHome(c))) return@thread
                val err = runCatching { Setup.makeNovaHome(c) }.getOrElse { it.message }
                DriveLog.add("setup not finished: Driftwood made the home screen" + (err?.let { " failed: $it" } ?: ""))
            } finally {
                claiming.set(false)
            }
        }
    }

    /**
     * Brings Driftwood to the front if [decide] says so, and records it for this car start. Android 8.1: a running
     * (foreground or accessibility) service may still start an activity. Returns whether it did.
     */
    fun raiseIfStuck(context: Context, why: String, front: String? = BackButtonService.lastFront(context)): Boolean {
        val c = context.applicationContext
        if (!decide(tourDone(c), Setup.novaIsHome(c), parked(), raisedThisStart(c), ownerChoseFisker(c), currentHome(c),
                front, BackButtonService.coastActive())) return false
        prefs(c).edit().putString(RAISED_BOOT, bootIdCached).apply()
        val i = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        // an automatic raise: through the one arbiter (NovaLaunch.auto, HomeArbiter.kt), which never raises Driftwood
        // over a default home that isn't Driftwood (Fisker's app sends the car "home" again at once: the screen strobed)
        val ok = NovaLaunch.auto(c, i, "setup not finished, $why")
        DriveLog.add("-> Driftwood to the front: setup not finished, $why" + if (ok) "" else " (didn't open)")
        return ok
    }

    /** Fisker's home came to the front by itself (BackButtonService). */
    fun onFiskerHome(context: Context) = raiseIfStuck(context, "Fisker's home came up", front = BackButtonService.FISKER)

    /**
     * NovaService started (boot, car start): waits for the gear (up to [GEAR_WAIT_MS]; an unknown gear never counts as
     * Park), then at most one [raiseIfStuck]. Nothing at all once the tour is finished.
     */
    fun atServiceStart(context: Context, running: () -> Boolean) {
        val c = context.applicationContext
        if (tourDone(c) || ownerChoseFisker(c) || raisedThisStart(c)) return
        thread(name = "home-recovery", isDaemon = true) {
            val until = SystemClock.elapsedRealtime() + GEAR_WAIT_MS
            while (running() && !parked() && SystemClock.elapsedRealtime() < until) {
                try { Thread.sleep(1_000) } catch (_: InterruptedException) { return@thread }
            }
            if (running()) raiseIfStuck(c, "car start in Park")
        }
    }
}

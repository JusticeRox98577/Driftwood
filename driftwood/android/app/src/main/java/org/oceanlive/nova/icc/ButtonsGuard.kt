package org.oceanlive.nova.icc

import android.content.Context
import android.provider.Settings
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Brings the floating-buttons service (BackButtonService) back when Android didn't. It alone sends CoastPlay's
 * SHOW/HIDE heartbeat and reacts to the driving lock, and only Android can start it: an accessibility service runs
 * when Android binds it. After a self-update Android 8.1 is meant to bind the new build again, but if it doesn't (or
 * only much later) nothing would ever send SHOW. Run after an update (UpdatedReceiver) and when NovaService starts:
 * if the service is switched on in Android's settings but still not running after a while, Driftwood switches it off
 * and on again through the car's own ADB (the same setting the setup tour writes), which makes Android bind it. Both
 * halves are one shell command, and a note is kept until it's on again ([KEY_REBINDING]): a restart in between can't
 * leave it switched off for good.
 * Never touches anything when the service runs, or when the owner switched it off. Blocking work on its own thread.
 */
object ButtonsGuard {
    /** How long Android gets to bind the service by itself first. */
    const val GRACE_MS = 30_000L
    private const val TRIES = 3
    /** How often, and how long apart, the car's ADB is asked again while it doesn't answer (it restarts around USB changes). */
    private const val ADB_TRIES = 6
    private const val ADB_WAIT_MS = 60_000L
    /** Set while Driftwood itself has the service switched off for a rebind. */
    private const val KEY_REBINDING = "buttonsRebinding"
    private val busy = AtomicBoolean(false)

    /** Pure: whether to rebind now. */
    fun shouldRebind(switchedOn: Boolean, running: Boolean, adbWorks: Boolean): Boolean = switchedOn && !running && adbWorks

    /** Pure: [enabledList] without Driftwood's floating buttons (the "off" half of off-and-on), keeping every other service. */
    fun withoutBackButton(enabledList: String?): String =
        enabledList.orEmpty().split(':').filter { it.isNotBlank() && !Setup.hasBackButton(it) }.joinToString(":")

    /**
     * Pure: off and on again in one shell command, from the services enabled now ([enabledList]). It ignores the hang-up
     * when Driftwood's side of the connection goes, so the "on" half runs even if this process ends in between.
     */
    fun rebindCommand(enabledList: String?): String {
        val off = withoutBackButton(enabledList)
        return "trap '' HUP; " + Setup.putServicesCommand(off) + "; sleep 1; " + Setup.putServicesCommand(Setup.withBackButton(off)) +
            "; settings put secure accessibility_enabled 1"
    }

    fun check(context: Context, reason: String, graceMs: Long = GRACE_MS) {
        val app = context.applicationContext
        if (org.oceanlive.nova.Demo.hardwarePresent(app)) return               // ICC only (Nova hardware has no lock to cover)
        if (!busy.compareAndSet(false, true)) return
        thread(name = "buttons-guard", isDaemon = true) {
            try {
                Thread.sleep(graceMs)
                val p = app.getSharedPreferences("nova", Context.MODE_PRIVATE)
                var attempt = 1
                var noAdb = 0
                while (attempt <= TRIES) {
                    if (BackButtonService.isRunning()) break
                    val list = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    // switched off: the owner's choice, unless a rebind of ours was cut off halfway
                    if (!Setup.hasBackButton(list) && !p.getBoolean(KEY_REBINDING, false)) return@thread
                    if (!shouldRebind(true, BackButtonService.isRunning(), Setup.adbWorks())) {
                        if (++noAdb >= ADB_TRIES) {
                            DriveLog.add("floating buttons not running after $reason, and the car's ADB doesn't answer: not switched on again")
                            return@thread
                        }
                        Thread.sleep(ADB_WAIT_MS); continue
                    }
                    DriveLog.add("floating buttons not running $graceMs ms after $reason: switching them on again (try $attempt)")
                    Log.w(TAG, "BackButtonService not bound after $reason: rebinding (try $attempt)")
                    p.edit().putBoolean(KEY_REBINDING, true).commit()
                    runCatching { LocalAdb.exec(rebindCommand(list), 15_000) }.onFailure { Log.w(TAG, "rebind failed", it) }
                    // never leave it switched off: the "on" half once more if it didn't take
                    if (!Setup.backButtonOn(app)) runCatching {
                        LocalAdb.exec(Setup.putServicesCommand(Setup.withBackButton(withoutBackButton(list))), 15_000)
                    }
                    if (Setup.backButtonOn(app)) p.edit().remove(KEY_REBINDING).apply()
                    Thread.sleep(10_000)
                    attempt++
                }
                if (Setup.backButtonOn(app)) p.edit().remove(KEY_REBINDING).apply()
                if (!BackButtonService.isRunning()) DriveLog.add("floating buttons still not running after $TRIES tries")
            } finally { busy.set(false) }
        }
    }

    private const val TAG = "ButtonsGuard"
}

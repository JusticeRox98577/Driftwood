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
 * and on again through the car's own ADB (the same setting the setup tour writes), which makes Android bind it.
 * Never touches anything when the service runs, or when the owner switched it off. Blocking work on its own thread.
 */
object ButtonsGuard {
    /** How long Android gets to bind the service by itself first. */
    const val GRACE_MS = 30_000L
    private const val TRIES = 3
    private val busy = AtomicBoolean(false)

    /** Pure: whether to rebind now. */
    fun shouldRebind(switchedOn: Boolean, running: Boolean, adbWorks: Boolean): Boolean = switchedOn && !running && adbWorks

    /** Pure: [enabledList] without Driftwood's floating buttons (the "off" half of off-and-on), keeping every other service. */
    fun withoutBackButton(enabledList: String?): String =
        enabledList.orEmpty().split(':').filter { it.isNotBlank() && !Setup.hasBackButton(it) }.joinToString(":")

    fun check(context: Context, reason: String, graceMs: Long = GRACE_MS) {
        val app = context.applicationContext
        if (org.oceanlive.nova.Demo.hardwarePresent(app)) return               // ICC only (Nova hardware has no lock to cover)
        if (!busy.compareAndSet(false, true)) return
        thread(name = "buttons-guard", isDaemon = true) {
            try {
                Thread.sleep(graceMs)
                for (attempt in 1..TRIES) {
                    if (BackButtonService.isRunning()) return@thread
                    val list = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    if (!Setup.hasBackButton(list)) return@thread                // switched off: the owner's choice
                    if (!shouldRebind(true, BackButtonService.isRunning(), Setup.adbWorks())) return@thread
                    DriveLog.add("floating buttons not running $graceMs ms after $reason: switching them on again (try $attempt)")
                    Log.w(TAG, "BackButtonService not bound after $reason: rebinding (try $attempt)")
                    val on = Setup.putServicesCommand(Setup.withBackButton(withoutBackButton(list)))
                    runCatching {
                        LocalAdb.exec(Setup.putServicesCommand(withoutBackButton(list)), 15_000)
                        Thread.sleep(1_000)
                        LocalAdb.exec(on, 15_000)
                        LocalAdb.exec("settings put secure accessibility_enabled 1", 15_000)
                    }.onFailure { Log.w(TAG, "rebind failed", it) }
                    // never leave it switched off: the "on" half once more if it didn't take
                    if (!Setup.backButtonOn(app)) runCatching { LocalAdb.exec(on, 15_000) }
                    Thread.sleep(10_000)
                }
                if (!BackButtonService.isRunning()) DriveLog.add("floating buttons still not running after $TRIES tries")
            } finally { busy.set(false) }
        }
    }

    private const val TAG = "ButtonsGuard"
}

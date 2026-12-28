package org.oceanlive.nova.icc

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.oceanlive.nova.Hub
import org.oceanlive.nova.update.Updater

/**
 * Updates of the Nova app on a box without Nova hardware (the Ocean's ICC, where NovaService has no
 * link to drive the usual updater): checks hardware.oceanlive.org every 6 hours for this build's own
 * release target (sooner again after a failed check), and at each check asks the installed CoastPlay to check for its
 * own update (CoastPlayUpdateAsk); a CoastPlay too old for that gets its update from here too. Each update shows
 * Android's install screen (Nova isn't a system app here; the owner taps Install) unless the car is known to be driving (a drive gear or a speed read); then it
 * waits for Park (Updater.appInstallWay). An unknown gear isn't waited on. Never
 * through the car's ADB.
 */
object AppUpdates {
    private var updater: Updater? = null
    private val main = Handler(Looper.getMainLooper())

    /** The car's gear (null: no car data yet). An unknown gear isn't waited on (Updater.appInstallWay). */
    private fun gear() = Hub.state.value.vehicle?.gear
    /** The car's speed, 0.01 km/h (null: no car data yet). */
    private fun speed() = Hub.state.value.vehicle?.speedCentiKmh

    fun start(context: Context) {
        if (updater != null) return
        val u = Updater(context.applicationContext, role = "app") { _, _ -> }
        updater = u
        // Retry on the progress card: check (and install) right away, not at the next minute's tick
        // (asked: whatever the gear reads, the owner's tap opens Android's Install screen instead of waiting)
        u.onRetry = { main.post { runCatching { u.tickApp(gear(), asked = true, speedCentiKmh = speed()) } } }
        // the CoastPlay asked for is there: install it now (in Park) rather than at the next minute's tick
        u.onTick = { main.post { runCatching { u.tickApp(gear(), speedCentiKmh = speed()) } } }
        val app = context.applicationContext
        val tick = object : Runnable {
            override fun run() {
                runCatching { u.tickApp(gear(), speedCentiKmh = speed()) }
                runCatching { bridgeTick(app) }
                main.postDelayed(this, 60_000)
            }
        }
        main.postDelayed(tick, 15_000)
    }

    /** The next look for a newer bridge, on the clock that starts with the screen; 0: at the first tick that may. */
    @Volatile private var nextBridgeCheck = 0L

    /**
     * The car-data bridge's own update: soon after Driftwood starts and then every six hours, in Park (an unknown gear
     * isn't waited on) and with Driftwood's own screen in front, if the public `app-bridge` channel offers a newer bridge
     * than the one installed, open Android's install screen for it, the same way the app updates itself. The owner
     * publishes bridge updates to that channel from Cloudflare. Nothing happens on a car without the bridge.
     */
    private fun bridgeTick(app: Context) {
        if (!BridgeSetup.checkDue(android.os.SystemClock.elapsedRealtime(), nextBridgeCheck, gear(), BridgeSetup.mayStartNow())) return
        nextBridgeCheck = Long.MAX_VALUE                             // one at a time (a download waits up to half an hour for Park)
        kotlin.concurrent.thread(isDaemon = true, name = "bridge-update") {
            val did = runCatching { BridgeSetup.updateIfNewer(app) { } }.getOrDefault(BridgeSetup.Checked.FAILED)
            nextBridgeCheck = android.os.SystemClock.elapsedRealtime() + BridgeSetup.checkAgainIn(did)
        }
    }

    /** Settings, "Install CoastPlay now" (none installed) / "Update CoastPlay now" (the installed CoastPlay updates itself:
     *  CoastPlayUpdateNow, or gets the stable build from here when it is too old for that). Both install in Park. */
    fun installCoastPlayNow(context: Context) {
        start(context)                                   // a tap in Nova's first 30 s used to do nothing
        val u = updater ?: return
        u.installCoastPlayNow()
        main.post { runCatching { u.tickApp(gear(), speedCentiKmh = speed()) } }
    }

    /** Settings, "Check now": like Retry, a downloaded update then installs (Android's Install screen) instead of waiting. */
    fun checkNow(context: Context) {
        start(context)
        val u = updater ?: return
        u.checkNow()
        main.post { runCatching { u.tickApp(gear(), asked = true, speedCentiKmh = speed()) } }
    }
}

package org.oceanlive.nova.icc

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.oceanlive.nova.Hub
import org.oceanlive.nova.update.Updater

/**
 * Updates of the Nova app on a box without Nova hardware (the Ocean's ICC, where NovaService has no
 * link to drive the usual updater): checks hardware.oceanlive.org every 6 hours for this build's own
 * release target (sooner again after a failed check). Each update shows Android's install screen (Nova isn't a system
 * app here; the owner taps Install) unless the car is known to be driving (a drive gear or a speed read); then it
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
        // CoastPlay's session look (its own thread) ended: carry on now rather than at the next minute's tick
        u.onTick = { main.post { runCatching { u.tickApp(gear(), speedCentiKmh = speed()) } } }
        val tick = object : Runnable {
            override fun run() {
                runCatching { u.tickApp(gear(), speedCentiKmh = speed()) }
                main.postDelayed(this, 60_000)
            }
        }
        main.postDelayed(tick, 15_000)
    }

    /** Settings, "Install CoastPlay now". */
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

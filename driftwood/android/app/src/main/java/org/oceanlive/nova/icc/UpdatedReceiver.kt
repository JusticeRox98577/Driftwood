package org.oceanlive.nova.icc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.oceanlive.nova.Demo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

/**
 * Nova was just updated (Android's MY_PACKAGE_REPLACED): open it again. Otherwise Android shows whatever was open
 * before the update (Organic Maps, say), since an update closes Nova to replace it. Not when CoastPlay was in front, and
 * in Reverse once out of it. Only on the ICC (no Nova hardware).
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching { UpdateBridge.afterUpdate(context) }   // an update CoastPlay carried: tell it "done"
        // Everything the update stopped comes back by itself, without the owner opening Driftwood: the car data
        // (drive_state for CoastPlay's provider reads) and the link service, as at boot; and the floating-buttons
        // service, which alone sends CoastPlay's SHOW/HIDE, if Android doesn't bind it again (ButtonsGuard).
        runCatching { org.oceanlive.nova.CarSource.init(context) }
        runCatching { org.oceanlive.nova.NovaService.start(context) }
        runCatching { ButtonsGuard.check(context, "the update") }
        if (Demo.hardwarePresent(context)) return
        reopen(context.applicationContext)
    }

    /**
     * This process has just started and has read no gear yet, while the install took long enough to shift into Reverse: so
     * not before the car answered ([mayReopen]). NovaService, started above, keeps the process.
     */
    private fun reopen(c: Context) {
        val main = Handler(Looper.getMainLooper())
        val started = SystemClock.elapsedRealtime()
        object : Runnable {
            override fun run() {
                // CoastPlay in front (Nova updated while it was open, or the owner opened it since): stay behind it, or Nova takes the input focus
                if (!CoastPlaySwap.novaMayTakeFront(BackButtonService.lastFront(c))) return
                // the Demo car's gear says nothing about the real one
                val v = Hub.state.value.vehicle?.takeIf { !Demo.gearIsSample }
                if (!mayReopen(HeadUnit.available(), v != null, Driving.gearRead(v), Driving.reversing(v), SystemClock.elapsedRealtime() - started)) {
                    main.postDelayed(this, LOOK_MS); return
                }
                c.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                    NovaLaunch.auto(c, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), "reopen after the update")
                }
            }
        }.run()
    }

    companion object {
        private const val LOOK_MS = 500L
        /** The longest wait for the car's first answer. */
        const val CAR_WAIT_MS = 10_000L
        /** ...and, once it answers, for a gear with it. */
        const val GEAR_WAIT_MS = 3_000L

        /**
         * Pure: whether Nova may open again [waitedMs] after the update. Never in Reverse, however long that takes. Before a
         * gear is read, only after a wait: short once the car [answered] without one (R comes with its first answer; it is P that
         * often never comes: HeadUnit.gearOf), and none on a screen that isn't the car's ([carHere]: no Car API).
         */
        fun mayReopen(carHere: Boolean, answered: Boolean, gearRead: Boolean, reversing: Boolean, waitedMs: Long): Boolean =
            !reversing && (!carHere || gearRead || waitedMs >= if (answered) GEAR_WAIT_MS else CAR_WAIT_MS)
    }
}

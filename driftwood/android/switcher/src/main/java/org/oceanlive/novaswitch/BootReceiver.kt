package org.oceanlive.novaswitch

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import org.oceanlive.novaswitch.logic.Flow
import org.oceanlive.novaswitch.logic.Step

/**
 * The car started. Old settings are wiped. Then:
 * - in the gap (no Nova at all): the HOME entry and [GapService] are on again, and the switch screen comes up now
 *   and again after [AGAIN_MS], so it ends up above Fisker's home, which comes up by itself at every start;
 * - public Nova installed but never opened: public Nova is opened directly (it is still in Android's stopped state,
 *   so its own start-up never runs by itself); the switch screen only if that fails.
 * Nothing while the car is known to be moving. Does nothing in any other step.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = Store(c)
        store.expireSettings()
        val facts = Pm.facts(c)
        val s = Flow.reconcile(store.step, facts)
        Pm.setHome(c, Flow.homeOn(s, facts))
        GapService.sync(c, Flow.watch(s))
        if (!Flow.reopenAtBoot(s)) return
        CarSpeed.connect(c)
        reopen(c, s)
        val am = c.getSystemService(AlarmManager::class.java)
        for ((n, ms) in AGAIN_MS.withIndex()) {
            val pi = PendingIntent.getBroadcast(c, n, Intent(c, Again::class.java), PendingIntent.FLAG_UPDATE_CURRENT)
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ms, pi)
        }
    }

    /** The delayed reopen after a start (not exported: only this app's alarms reach it). */
    class Again : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val s = Flow.reconcile(Store(c).step, Pm.facts(c))
            if (Flow.reopenAtBoot(s)) reopen(c, s)
        }
    }

    companion object {
        val AGAIN_MS = longArrayOf(15_000, 45_000)

        fun reopen(c: Context, s: Step) {
            if (CarSpeed.moving(c)) { Log.i("NovaSwitch", "car moving: not reopening"); return }
            if (s == Step.INSTALLED && Pm.openNova(c)) return
            SwitchActivity.show(c)
        }
    }
}

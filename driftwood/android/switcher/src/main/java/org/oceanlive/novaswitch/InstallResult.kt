package org.oceanlive.novaswitch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import org.oceanlive.novaswitch.logic.Flow
import org.oceanlive.novaswitch.logic.Step

/**
 * Android's answer to the public Nova install: shows its confirm screen when asked. On success, once the installed
 * Nova is seen signed by Ocean Live, opens public Nova straight away (that takes it out of Android's stopped state,
 * so it takes its settings and sets itself up now, not at some later start); the switch screen only if that fails.
 * Otherwise brings the switch screen back.
 */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val id = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val store = Store(c)
        if (id != store.session) return   // an earlier attempt's session, abandoned
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            SwitchActivity.confirm = confirm
            if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        SwitchActivity.confirm = null
        store.session = -1
        Log.i("NovaSwitch", "install result $code: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        store.lastError = when (code) {
            PackageInstaller.STATUS_SUCCESS -> null
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Driftwood wasn't installed (cancelled). Tap Install Driftwood to try again."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space on the car's screen system. Driftwood couldn't be installed."
            else -> "Driftwood couldn't be installed. Tap Install Driftwood to try again."
        }
        val facts = Pm.facts(c)
        val step = Flow.reconcile(store.step, facts)   // checks the installed Nova's signer
        if (step != store.step) store.step = step
        Pm.setHome(c, Flow.homeOn(step, facts))
        GapService.sync(c, Flow.watch(step))
        if (code == PackageInstaller.STATUS_SUCCESS && step == Step.INSTALLED && Pm.openNova(c)) return
        SwitchActivity.show(c)
    }
}

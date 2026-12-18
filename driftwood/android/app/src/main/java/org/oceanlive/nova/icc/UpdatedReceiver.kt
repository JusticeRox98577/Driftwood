package org.oceanlive.nova.icc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Nova was just updated (Android's MY_PACKAGE_REPLACED): open it again. Otherwise Android shows whatever was open
 * before the update (Organic Maps, say), since an update closes Nova to replace it. Not when CoastPlay was in front. Only on the ICC (no Nova hardware).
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
        if (org.oceanlive.nova.Demo.hardwarePresent(context)) return
        // CoastPlay in front (Nova updated while it was open): stay behind it, or Nova takes the input focus
        if (!CoastPlaySwap.novaMayTakeFront(BackButtonService.lastFront(context))) return
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            NovaLaunch.auto(context, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), "reopen after the update")
        }
    }
}

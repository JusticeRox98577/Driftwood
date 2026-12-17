package org.oceanlive.nova

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            NovaService.start(context)
            if (intent.action == Intent.ACTION_BOOT_COMPLETED && android.os.Build.VERSION.SDK_INT < 35)
                org.oceanlive.nova.dashcam.DashcamService.startIfEnabled(context)
        }
    }
}

package org.oceanlive.nova.icc

import android.content.Context

/**
 * Every way a computer or Ocean Live can reach this car's ADB through Driftwood, all behind Developer options: remote
 * diagnostics (RemoteDiag), "ADB to my computer" (AdbBridge), the reverse bridge (LocalAdb, ReverseAuto) and the Wi-Fi
 * bridge (LocalAdb). Switching Developer options off ends them all; the ones that start by themselves check it too.
 */
object RemoteAccess {
    /** The names of those that are on now, for Settings. */
    fun on(c: Context): List<String> = listOfNotNull(
        "Remote diagnostics".takeIf { RemoteDiag.enabled(c) },
        "ADB to my computer".takeIf { AdbBridge.enabled(c) },
        "Reverse bridge".takeIf { LocalAdb.reverseRunning },
        "Wi-Fi bridge".takeIf { LocalAdb.bridgeOn },
    )

    /** Developer options just went on: what is switched on (saved so by an older version) starts now, not at the next start. */
    fun resume(c: Context) {
        val app = c.applicationContext
        RemoteDiag.start(app)
        AdbBridge.start(app)
        ReverseAuto.tryStart(app)
    }

    fun stopAll(c: Context) {
        RemoteDiag.setEnabled(c, false)
        AdbBridge.setEnabled(c, false)
        ReverseAuto.setEnabled(c, false)
        LocalAdb.stopReverse()
        LocalAdb.stopBridge()
    }
}

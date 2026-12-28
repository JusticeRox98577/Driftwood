package org.oceanlive.nova.ui

import android.app.Activity
import android.content.pm.LauncherApps
import android.os.Bundle
import org.oceanlive.nova.media.PrimeVideo
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages

/**
 * Android asks the home screen (Driftwood) to confirm "Add to Home screen" requests. Driftwood has no home-screen
 * shortcuts of its own, so it takes exactly one kind: Firefox's Prime Video web app, which the Prime Video tile then
 * opens (PrimeLaunch.openFirefox), standalone, without Firefox's toolbar. Every other request is declined.
 */
class PrimePinActivity : Activity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        Lang.load(newBase)
        super.attachBaseContext(Lang.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val req = runCatching { getSystemService(LauncherApps::class.java)?.getPinItemRequest(intent) }.getOrNull()
        val info = req?.takeIf { it.isValid && it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT }?.shortcutInfo
        if (info != null && PrimeVideo.isPrimeWebApp(info.`package`, info.id) && runCatching { req.accept() }.getOrDefault(false)) {
            PrimeLaunch.keepWebApp(this, info.`package`, info.id)
            PrimeLaunch.setEngine(this, PrimeVideo.Engine.FIREFOX)
            Messages.show(this, "Prime Video's Firefox app added: the Prime Video tile opens it", MessageIcon.DONE)
        } else {
            Messages.show(this, "Driftwood only adds Firefox's Prime Video app")
        }
        // after the launch completes, not inside onCreate (the Android 8.1 launch race: DogModeActivity.finishAfterLaunch)
        window.decorView.post { if (!isFinishing && !isDestroyed) finish() }
    }
}

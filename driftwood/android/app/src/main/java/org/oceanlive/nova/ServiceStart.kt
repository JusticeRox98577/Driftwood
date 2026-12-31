package org.oceanlive.nova

import android.content.Context
import android.content.Intent

/**
 * Starts one of Driftwood's own lasting services.
 *
 * startForegroundService() is a promise: the service has to show its notification within 5 seconds, or Android reports
 * that the app doesn't answer and then ends it ("Context.startForegroundService() did not then call
 * Service.startForeground()"). The service is created on the main thread, behind the home screen's first frame, and right
 * after the car's screen started, with everything else starting on the same small processor, that takes longer now and
 * then. A plain startService() has no such limit, and Android allows it while Driftwood is on screen or one of its bound
 * services runs. So that comes first, and the promise only where Android refuses it (in the background). The service shows
 * its notification either way.
 */
internal object ServiceStart {
    /** From Android 12 on, a service started the plain way may no longer show its notification once the app left the screen. */
    private const val PLAIN_UNTIL_SDK = 30

    fun start(c: Context, i: Intent) =
        start(android.os.Build.VERSION.SDK_INT, plain = { c.startService(i) != null }, promised = { c.startForegroundService(i) })

    /** Pure: [plain] says whether it started; it throws where Android doesn't allow it. */
    fun start(sdk: Int, plain: () -> Boolean, promised: () -> Unit) {
        if (sdk > PLAIN_UNTIL_SDK || !runCatching(plain).getOrDefault(false)) promised()
    }
}

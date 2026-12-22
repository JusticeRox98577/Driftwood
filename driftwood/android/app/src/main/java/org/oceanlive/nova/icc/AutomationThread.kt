package org.oceanlive.nova.icc

import android.os.Handler
import android.os.HandlerThread

/**
 * Where the runs through Fisker's app (climate AUTO, the FiPilot page, its Climate and camera buttons) look at the
 * screen. Each search asks Fisker's app and waits for its answer, up to 5 s when it is busy: on the main thread that
 * froze Driftwood's buttons and windows. One thread, so the looks of a run stay in order.
 */
internal object AutomationThread {
    val handler: Handler by lazy { Handler(HandlerThread("NovaAutomation").apply { start() }.looper) }
}

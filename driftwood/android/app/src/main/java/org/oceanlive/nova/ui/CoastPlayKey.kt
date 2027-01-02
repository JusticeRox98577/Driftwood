package org.oceanlive.nova.ui

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.CoastPlaySwap

/**
 * The CoastPlay key of the Stock menu (and "Open" beside CoastPlay in its Settings): a tap opens CoastPlay the swap
 * button's way, and is never without an answer. If CoastPlay doesn't come, one line says why and what to do once that is
 * known ([CoastPlaySwap.keySays]); it goes when CoastPlay has come, also if the driver is back on Driftwood by then.
 */
internal object CoastPlayKey {
    private const val LOOK_MS = 250L
    private val words = MutableStateFlow<String?>(null)
    /** What the key has to say now, for the frame (ui/StockFrame.kt); null: nothing. */
    val line: StateFlow<String?> get() = words
    private val scope by lazy { MainScope() }
    private var job: Job? = null

    /** Main thread. [here]: whether Driftwood is on screen, asked again and again. */
    fun tap(context: Context, pkg: String, here: () -> Boolean) {
        if (OreoPanel.carShowsCamera()) return      // nothing of Driftwood's brings it up over that
        job?.cancel()
        words.value = CoastPlaySwap.KEY_OPENING
        val at = SystemClock.elapsedRealtime()
        val opened = runCatching { CoastPlaySwap.openFromNova(context, pkg, unreadAsPark = true) }.getOrDefault(false)
        job = scope.launch {
            if (!opened) { words.value = GONE; delay(CoastPlaySwap.KEY_DONE_MS) }
            else while (words.value != null) {
                delay(LOOK_MS)
                val here = here()
                // without its service Driftwood doesn't see what comes to the front: gone from here means that CoastPlay is there
                words.value = CoastPlaySwap.keySays(BackButtonService.coastState(), here, BackButtonService.coastCame(at) ?: !here, SystemClock.elapsedRealtime() - at)
            }
            words.value = null
        }
    }

    private const val GONE = "CoastPlay didn't open. Install it again in Settings, Connectivity"

    /** The picture tests set it. */
    internal fun sayForPreview(text: String?) { words.value = text }
}

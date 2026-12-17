package org.oceanlive.nova.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.ui.Tab

/**
 * A small Nova-wide navigation bus: lets code outside the Compose tree (the voice actions, the accessibility service)
 * ask Nova's main screen to open a tab, the way LocalOpenTab does inside it.
 *
 * Nova's screen is composed twice on the ICC (MainActivity, and DriveOverlay's window while driving), so a request is
 * not cleared by whoever sees it first: each host remembers the last id it handled ([take]) and acts only on a request
 * that is still [fresh] (a host composed later never replays an old one). ui/MainActivity.kt NovaApp switches tabs;
 * the Battery screen reads [Request.page] ("trips" = History), the Charge screen [Request.dcFast] for its
 * "DC fast" switch (null = leave it as it is).
 */
object VoiceNav {
    data class Request(val tab: Tab, val page: String? = null, val dcFast: Boolean? = null, val id: Long,
                       val at: Long = System.currentTimeMillis())

    /** How long a request may still be acted on (the main screen is brought to the front meanwhile). */
    const val FRESH_MS = 8_000L

    /** Pure: [r] is recent enough to act on at [now]. */
    fun fresh(r: Request, now: Long = System.currentTimeMillis()): Boolean = now - r.at in 0..FRESH_MS

    /** Pure: the request a host that last handled [handled] should act on now, or null. */
    fun take(r: Request?, handled: Long, now: Long = System.currentTimeMillis()): Request? =
        r?.takeIf { it.id > handled && fresh(it, now) }

    private val _requests = MutableStateFlow<Request?>(null)
    val requests: StateFlow<Request?> = _requests.asStateFlow()

    /** Charge screen's DC filter / Battery screen's page, kept until that screen takes it (it may not be composed yet). */
    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    private var nextId = 1L

    @Synchronized
    fun open(tab: Tab, page: String? = null, dcFast: Boolean? = null): Request {
        val r = Request(tab, page, dcFast, nextId++)
        _requests.value = r
        if (page != null || dcFast != null) _pending.value = r
        return r
    }

    /** The main screen switched tabs for request [id]. */
    fun consumed(id: Long) { if (_requests.value?.id == id) _requests.value = null }

    /** A screen used the page / filter of request [id]. */
    fun pendingTaken(id: Long) { if (_pending.value?.id == id) _pending.value = null }
}

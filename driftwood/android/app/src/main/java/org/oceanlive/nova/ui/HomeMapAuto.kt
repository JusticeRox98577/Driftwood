package org.oceanlive.nova.ui

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.oceanlive.nova.Hub
import org.oceanlive.nova.SafeStart
import org.oceanlive.nova.icc.BridgeInject
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.CoastPlayUpdateAsk
import org.oceanlive.nova.icc.LiveCamera
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Whether a phone runs CarPlay or Android Auto in CoastPlay, for Home map "Automatic" and "Hey Nova" (voice/WakeListener.kt).
 *
 *   content://com.coastplay.nova/session -> one row, one column: live (0 or 1)
 *
 * Any build of Driftwood may read it, whoever signed it. CoastPlay tells the uri's observers when it changes; a phone that
 * connects again within seconds is no change.
 */
internal object CoastPlaySession {
    private const val PATH = "session"
    private const val COLUMN = "live"

    /** [old]: a CoastPlay that doesn't say it. [session]: the number of the one running, a new one each time; null: none. */
    data class Said(val old: Boolean, val session: Int?)

    private val saidFlow = MutableStateFlow<Said?>(null)
    /** Null: not answered yet. */
    val said: StateFlow<Said?> get() = saidFlow
    /** When CoastPlay last answered (elapsed ms). */
    @Volatile var answeredAt = 0L; private set
    private var count = 0
    private var observed: String? = null
    private val waiting = AtomicBoolean()

    /** Asks CoastPlay in the background. No answer at all (it is being replaced, say): what it said last stays. */
    fun refresh(c: Context) {
        // one that still waits for its turn will read later than now
        if (!waiting.compareAndSet(false, true)) return
        val app = c.applicationContext
        thread(name = "coastplay-session", isDaemon = true) {
            synchronized(this) {
                waiting.set(false)
                val got = runCatching { read(app) }.getOrElse { return@thread }
                answeredAt = SystemClock.elapsedRealtime()          // before the answer: who hears of it looks at both
                saidFlow.value = Said(old = got == null, session = if (got != true) null else saidFlow.value?.session ?: ++count)
            }
        }
    }

    /** Whether a session runs; null: a CoastPlay without the row. Throws when it can't be asked now. */
    private fun read(c: Context): Boolean? {
        val pkg = CoastPlaySwap.installed(c.packageManager) ?: return false
        if (!CoastPlayUpdateAsk.hasProvider(c.packageManager, pkg)) return null
        val uri = Uri.parse("content://${CoastPlayUpdateAsk.authority(pkg)}/$PATH")
        // before it is read, so that no change is missed
        if (observed != pkg) {
            c.contentResolver.registerContentObserver(uri, false, object : ContentObserver(null) { override fun onChange(selfChange: Boolean) = refresh(c) })
            observed = pkg
        }
        val client = c.contentResolver.acquireUnstableContentProviderClient(uri) ?: error("CoastPlay didn't start")
        return try {
            client.use { it.query(uri, null, null, null, null)?.use { r -> r.moveToFirst() && r.getInt(r.getColumnIndexOrThrow(COLUMN)) == 1 } }
        } catch (_: SecurityException) { null }                      // (one from before the row refuses a build it doesn't know)
    }
}

/** Asks CoastPlay now, when this screen comes back and when an app is installed; CoastPlay itself says every change between. */
@Composable
internal fun FollowCoastPlaySession() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { CoastPlaySession.refresh(context) }
    OnAppsChanged { CoastPlaySession.refresh(context) }
}

/**
 * Pure: when Home map "Automatic" opens CoastPlay's window and gives the map back, in Park only.
 * One closed there stays closed until the next session; one that didn't open isn't tried again either.
 */
internal class HomeMapAuto {
    enum class Step { OPEN, CLOSE, NOTHING }
    private var closedIn: Int? = null
    /** The map is owed back: a session had the window, or whatever stood there when this began. */
    private var owed = true
    private var lost = false

    /** The window goes because CoastPlay's player didn't run any more: not the driver's doing, so the session still opens it. */
    fun lost() { lost = true }

    /**
     * [session]: the one running, or null. [had], [window]: whether CoastPlay's window had the map's place at the last
     * look and has it now. [ready]: Home is there to open it on. [hidden]: the driver hid it, which counts in any gear.
     */
    fun step(session: Int?, had: Boolean, window: Boolean, parked: Boolean, ready: Boolean, hidden: Boolean = false): Step {
        if (session != null) {
            if (window) { owed = true; lost = false }
            // out of Park it goes by itself, and comes back
            else if (had && (parked || hidden)) { if (lost) lost = false else closedIn = session }
        } else lost = false
        return when {
            !parked -> Step.NOTHING
            session != null -> if (!window && ready && closedIn != session) Step.OPEN else Step.NOTHING
            else -> if (owed && window) { owed = false; Step.CLOSE } else { owed = false; Step.NOTHING }
        }
    }
}

/**
 * Home map "Automatic" on Driftwood's own screen: [window] is what stands at the map's place, [set] changes it as the buttons there do.
 * [host] null: the floating Driftwood (always on top), which can't hold the window. It hands over to the screen under it, as
 * "Open CoastPlay here" does there, and that one opens it.
 */
@Composable
internal fun HomeMapFollowsSession(host: PanelWindow?, window: Boolean, home: Boolean, set: (Boolean) -> Unit) {
    val context = LocalContext.current
    if (CoastPlayWindowSetting.saved(context) != HomeMap.AUTOMATIC) return
    FollowCoastPlaySession()
    val said = CoastPlaySession.said.collectAsState().value ?: return
    val parked by remember { Hub.state.map { OreoPanel.parked() }.distinctUntilChanged() }.collectAsState(OreoPanel.parked())
    val camera by LiveCamera.open.collectAsState()
    // the car data bridge starts at about the same time as the phone: its step first
    val bridge by BridgeInject.busy.collectAsState()
    val ready = home && !bridge && LocalWindowInfo.current.isWindowFocused && host?.sheetVisible != true
    val had = remember { booleanArrayOf(window) }
    LaunchedEffect(said, window, parked, camera, ready) {
        val step = CoastPlayWindowSetting.auto.step(said.session, had[0], window, OreoPanel.parked(), ready && !SafeStart.paused, hidden = host?.dismissed == true)
        had[0] = window
        when (step) {
            HomeMapAuto.Step.OPEN -> if (host == null) HomeProjection.requestHost({}) else { host.dismissed = false; set(true) }
            HomeMapAuto.Step.CLOSE -> host?.dismiss(set)
            HomeMapAuto.Step.NOTHING -> Unit
        }
    }
}

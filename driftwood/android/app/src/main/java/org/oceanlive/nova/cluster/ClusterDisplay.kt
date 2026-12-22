package org.oceanlive.nova.cluster

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Platform
import org.oceanlive.nova.Prefs

/**
 * Finds the driver display (SuperNova's DSI1 output, through the second video card into the cluster) and
 * puts [ClusterActivity] on it. Android sees it as a secondary display; its size isn't known yet, so the
 * screen scales to whatever it is (ui/ClusterScreen.kt).
 *
 * Never on the Ocean's own screen computer ([possible]): what Android calls its second screens are the climate bar and
 * an output that shows nowhere, and the car draws the driver display itself (docs/icc-nova.md).
 *
 * Only a physical, public, non-default display counts. Wi-Fi displays, casting targets and other apps'
 * virtual displays are never used: the driver display shows only Nova's own UI (the no-video rule).
 */
object ClusterDisplay {
    /** What [pick] needs to know about a display (so it is testable without Android). */
    data class Info(val id: Int, val name: String, val isDefault: Boolean, val isPrivate: Boolean, val width: Int, val height: Int) {
        /** What stays the same when Android numbers the displays anew. */
        val identity: String get() = "$name|${width}x$height"
    }

    private val NOT_A_CLUSTER = Regex("wifi|wi-fi|virtual|overlay|cast|mirror|miracast|screenrecord|projection", RegexOption.IGNORE_CASE)

    /** The display to use as the driver display, or null. Landscape only; the widest one wins. */
    fun pick(displays: List<Info>): Info? = displays
        .filter { !it.isDefault && !it.isPrivate && it.width > it.height && !NOT_A_CLUSTER.containsMatchIn(it.name) }
        .maxByOrNull { it.width.toLong() * it.height }

    /**
     * Pure: whether [platform] can have a driver display of Driftwood's. The Ocean's own computer (ICC) can't: Driftwood
     * there covered the climate bar with a white screen, defrost included (seen on a customer's car, 2026-12-22).
     */
    fun possible(platform: Platform): Boolean = platform != Platform.ICC

    private val _all = MutableStateFlow<List<Info>>(emptyList())
    /** Every secondary display, for the picker in Settings. */
    val all: StateFlow<List<Info>> = _all.asStateFlow()

    /**
     * Pure: the display to use. Automatic ([chosen] < 0): [pick]. Else the one picked in Settings: its id with the
     * [identity][Info.identity] it had, else that identity under another id; null while it isn't there (another screen
     * is something else). [identity] empty (picked in an older version): the id alone.
     */
    fun choose(displays: List<Info>, chosen: Int, identity: String = ""): Info? {
        if (chosen < 0) return pick(displays)
        val there = displays.filter { !it.isDefault }
        if (identity.isEmpty()) return there.firstOrNull { it.id == chosen }
        return there.firstOrNull { it.id == chosen && it.identity == identity } ?: there.firstOrNull { it.identity == identity }
    }

    /** The owner's pick in Settings; null = automatic. */
    fun use(context: Context, display: Info?) {
        Prefs(context).apply { clusterDisplay = display?.id ?: -1; clusterDisplayIs = display?.identity.orEmpty() }
        refresh(context)
    }

    private val _present = MutableStateFlow<Info?>(null)
    /** The driver display, while one is connected. */
    val present: StateFlow<Info?> = _present.asStateFlow()

    private var listening = false

    private fun info(d: Display): Info {
        @Suppress("DEPRECATION") val size = android.graphics.Point().also { d.getRealSize(it) }
        return Info(d.displayId, d.name.orEmpty(), d.displayId == Display.DEFAULT_DISPLAY, d.flags and Display.FLAG_PRIVATE != 0, size.x, size.y)
    }

    /** Call from the launcher (MainActivity.onCreate): watches displays and shows the cluster when one appears. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (!possible(Platform.get(app))) return
        val dm = app.getSystemService(DisplayManager::class.java) ?: return
        if (!listening) {
            listening = true
            dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                // the application context: the listener lives for the process, and must not keep the first
                // MainActivity (and its whole view tree) alive or start the cluster through a destroyed activity
                override fun onDisplayAdded(id: Int) = refresh(app)
                override fun onDisplayRemoved(id: Int) = refresh(app)
                override fun onDisplayChanged(id: Int) = Unit
            }, Handler(Looper.getMainLooper()))
        }
        refresh(app)
    }

    /** Re-reads the displays and the setting, and shows or closes the cluster to match (with a fresh set of tries). */
    fun refresh(context: Context) { launching.fresh(); match(context) }

    private fun match(context: Context) {
        if (!possible(Platform.get(context))) return      // whatever an older version saved: nothing is ever shown there
        val dm = context.getSystemService(DisplayManager::class.java) ?: return
        val infos = dm.displays.map(::info)
        _all.value = infos.filter { !it.isDefault && !it.isPrivate }
        val prefs = Prefs(context)
        val found = choose(infos, prefs.clusterDisplay, prefs.clusterDisplayIs)
        if (found != null && prefs.clusterDisplay >= 0) {       // its number now, for Settings and the next start
            if (prefs.clusterDisplay != found.id) prefs.clusterDisplay = found.id
            if (prefs.clusterDisplayIs != found.identity) prefs.clusterDisplayIs = found.identity
        }
        if (found?.id != _present.value?.id) ClusterActivity.closeOnCluster()   // moved to another display
        _present.value = found
        val on = found != null && Prefs(context).clusterOn
        Hub.setClusterWanted(on)
        if (on) show(context, found!!.id) else ClusterActivity.closeOnCluster()
    }

    /**
     * Pure: the one launch on its way. [ClusterActivity.showing] only turns true in its onCreate, so a second refresh
     * (the display listener, Driftwood's start) moments later would start another one, whose onCreate then finishes the
     * first. Only a launch still pending (to the same display, started less than [windowMs] ago, its onCreate not yet
     * run, the cluster not closed since) holds another back; nothing else is ever refused.
     */
    class PendingLaunch(private val windowMs: Long) {
        private var at: Long? = null
        private var display: Int = -1
        private var launches = 0

        @Synchronized fun pending(displayId: Int, now: Long): Boolean {
            val t = at ?: return false
            return displayId == display && now - t in 0 until windowMs
        }

        @Synchronized fun begin(displayId: Int, now: Long) { at = now; display = displayId; launches++ }

        /** The activity's onCreate ran, or the cluster was closed: nothing pending any more. */
        @Synchronized fun clear() { at = null; display = -1 }

        /** Something changed (a display, the setting, Driftwood's start): the tries are counted anew. */
        @Synchronized fun fresh() { launches = 0 }

        /** How long after this launch to look whether it arrived and try again: later each time, null after [MAX_LAUNCHES]. */
        @Synchronized fun lookAfterMs(): Long? = if (launches in 1 until MAX_LAUNCHES) (windowMs + 100) * launches else null
    }
    /** A display that never takes the cluster is left alone after this many launches in a row. */
    internal const val MAX_LAUNCHES = 3

    internal const val PENDING_MS = 3_000L
    internal val launching = PendingLaunch(PENDING_MS)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private fun show(context: Context, displayId: Int) {
        if (ClusterActivity.showing) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (launching.pending(displayId, now)) return   // the one on its way shows it
        launching.begin(displayId, now)
        val i = Intent(context, ClusterActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        if (runCatching { context.startActivity(i, options.toBundle()) }.isFailure) { launching.clear(); return }
        // a launch that never arrived (the display went and came back while it was on its way): one more look after
        val app = context.applicationContext ?: context
        launching.lookAfterMs()?.let { main.postDelayed({ if (!ClusterActivity.showing) runCatching { match(app) } }, it) }
    }

    /** Development: the cluster on the main screen (Settings, "Preview driver display"). */
    fun preview(context: Context) {
        context.startActivity(
            Intent(context, ClusterActivity::class.java).putExtra(ClusterActivity.EXTRA_PREVIEW, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

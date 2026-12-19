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
import org.oceanlive.nova.Prefs

/**
 * Finds the driver display (SuperNova's DSI1 output, through the second video card into the cluster) and
 * puts [ClusterActivity] on it. Android sees it as a secondary display; its size isn't known yet, so the
 * screen scales to whatever it is (ui/ClusterScreen.kt).
 *
 * Only a physical, public, non-default display counts. Wi-Fi displays, casting targets and other apps'
 * virtual displays are never used: the driver display shows only Nova's own UI (the no-video rule).
 */
object ClusterDisplay {
    /** What [pick] needs to know about a display (so it is testable without Android). */
    data class Info(val id: Int, val name: String, val isDefault: Boolean, val isPrivate: Boolean, val width: Int, val height: Int)

    private val NOT_A_CLUSTER = Regex("wifi|wi-fi|virtual|overlay|cast|mirror|miracast|screenrecord|projection", RegexOption.IGNORE_CASE)

    /** The display to use as the driver display, or null. Landscape only; the widest one wins. */
    fun pick(displays: List<Info>): Info? = displays
        .filter { !it.isDefault && !it.isPrivate && it.width > it.height && !NOT_A_CLUSTER.containsMatchIn(it.name) }
        .maxByOrNull { it.width.toLong() * it.height }

    private val _all = MutableStateFlow<List<Info>>(emptyList())
    /** Every secondary display, for the picker in Settings (a head unit can have several, like the Ocean's ICC). */
    val all: StateFlow<List<Info>> = _all.asStateFlow()

    /** Pure: the display to use: the one picked in Settings ([chosen] = its id) if it is there, else [pick]. */
    fun choose(displays: List<Info>, chosen: Int): Info? =
        if (chosen >= 0) displays.firstOrNull { it.id == chosen && !it.isDefault } else pick(displays)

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

    /** Re-reads the displays and the setting, and shows or closes the cluster to match. */
    fun refresh(context: Context) {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return
        val infos = dm.displays.map(::info)
        _all.value = infos.filter { !it.isDefault && !it.isPrivate }
        val found = choose(infos, Prefs(context).clusterDisplay)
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

        @Synchronized fun pending(displayId: Int, now: Long): Boolean {
            val t = at ?: return false
            return displayId == display && now - t in 0 until windowMs
        }

        @Synchronized fun begin(displayId: Int, now: Long) { at = now; display = displayId }

        /** The activity's onCreate ran, or the cluster was closed: nothing pending any more. */
        @Synchronized fun clear() { at = null; display = -1 }
    }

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
        main.postDelayed({ if (!ClusterActivity.showing) runCatching { refresh(app) } }, PENDING_MS + 100)
    }

    /** Development: the cluster on the main screen (Settings, "Preview driver display"). */
    fun preview(context: Context) {
        context.startActivity(
            Intent(context, ClusterActivity::class.java).putExtra(ClusterActivity.EXTRA_PREVIEW, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

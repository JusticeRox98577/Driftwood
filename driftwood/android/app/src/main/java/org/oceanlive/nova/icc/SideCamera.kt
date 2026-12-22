package org.oceanlive.nova.icc

import android.os.Handler
import android.os.Looper

/**
 * The Left camera and Right camera shortcuts (ui/DockStrip.kt, icc/ClimateOverlay.kt): ask the car for its own side
 * camera view through the VHAL bridge, the owner-approved camera view request.
 * Open: ICC_VIEWREQ 2 (left) or 3 (right), nothing else. A second tap on the side that's showing closes it the stock
 * way: the cancel pulse 1, 300 ms, 0, then ICC_VIEWREQ 0. The picture shows in Fisker's camera screen (the video
 * never reaches apps). Park only: every write also goes through [VhalBridge.write], which refuses outside P.
 */
object SideCamera {
    enum class Side(val value: Int, val what: String) { LEFT(2, "Left camera"), RIGHT(3, "Right camera") }

    /** One step: a write, or a pause (name null) of [value] ms. */
    data class Step(val name: String?, val value: Int)

    const val CANCEL_GAP_MS = 300

    /** After this long a side Driftwood opened no longer counts as showing: the owner has likely left it some other way. */
    const val SHOWING_MS = 2 * 60_000L

    @Volatile private var opened: Pair<Side, Long>? = null       // the side, and when (since boot, sleep included)
    private fun now() = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)

    /** The side Driftwood last opened and hasn't closed, while it may still be on the screen (null: none). */
    var showing: Side?
        get() = opened?.let { (side, at) -> stillShowing(side, at, now()) }
        private set(side) { opened = side?.let { it to now() } }

    /** Pure: [side], opened at [atMs], while it may still be on the screen at [nowMs], else null: the next tap then opens it again. */
    fun stillShowing(side: Side, atMs: Long, nowMs: Long): Side? = side.takeIf { nowMs - atMs in 0..SHOWING_MS }

    /** The car's gear changed: outside Park (known) the car shows its own screens, so nothing of ours is open any more. */
    fun gearChanged(gear: org.oceanlive.nova.link.Gear?) {
        if (gear != null && gear != org.oceanlive.nova.link.Gear.P && gear != org.oceanlive.nova.link.Gear.UNKNOWN) opened = null
    }

    /** Taps one after the other, in order: two at once could mix up their steps. */
    private val taps = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "SideCamera").apply { isDaemon = true } }

    /** Pure: the steps for a tap on [side] while [showing] is open. */
    fun plan(side: Side, showing: Side?): List<Step> =
        if (showing == side) listOf(Step("ICC_SVS_CAMVWCNCLREQ", 1), Step(null, CANCEL_GAP_MS),
            Step("ICC_SVS_CAMVWCNCLREQ", 0), Step("ICC_VIEWREQ", 0))
        else listOf(Step("ICC_VIEWREQ", side.value))

    /**
     * Pure: runs [steps] with [write] and [sleep]; stops at the first refused or failed write. Returns null when all
     * went through, otherwise the failed write's answer.
     */
    fun runSteps(steps: List<Step>, write: (String, Int) -> VhalBridge.Result, sleep: (Long) -> Unit): String? {
        for (s in steps) {
            if (s.name == null) { sleep(s.value.toLong()); continue }
            val r = write(s.name, s.value)
            if (r is VhalBridge.Result.Err) return r.message
        }
        return null
    }

    /** Pure: what the owner sees after a tap. */
    fun message(side: Side, closing: Boolean, error: String?): String = when {
        error == VhalBridge.NOT_AVAILABLE -> "${side.what} needs the VHAL bridge"
        error != null && error.startsWith("refused: only in Park") -> "${side.what}: Park only"
        error != null -> "${side.what} didn't ${if (closing) "close" else "open"} ($error)"
        closing -> "${side.what} closed"
        else -> "${side.what}: it shows on Fisker's camera screen. Tap again to close"
    }

    /** A tap on [side]: the writes run off the main thread; [toast] is called on the main thread with the outcome. */
    fun tap(side: Side, toast: (String) -> Unit) {
        Thread({
            val closing = showing == side
            val err = runSteps(plan(side, showing), VhalBridge::write) { Thread.sleep(it) }
            if (err == null) showing = if (closing) null else side
            val msg = message(side, closing, err)
            Handler(Looper.getMainLooper()).post { toast(msg) }
        }, "SideCamera").let(taps::execute)
    }

    internal fun resetForTest() { showing = null }
    internal fun setShowingForTest(s: Side?) { showing = s }
}

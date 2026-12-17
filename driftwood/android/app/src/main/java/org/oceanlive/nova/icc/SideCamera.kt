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

    /** The side Driftwood last opened and hasn't closed (null: none). */
    @Volatile var showing: Side? = null
        private set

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
        }, "SideCamera").start()
    }

    internal fun resetForTest() { showing = null }
    internal fun setShowingForTest(s: Side?) { showing = s }
}

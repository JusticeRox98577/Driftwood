package org.oceanlive.nova.icc

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * The Left camera and Right camera shortcuts (ui/DockStrip.kt, icc/ClimateOverlay.kt): ask the car for its own side
 * camera view through the VHAL bridge, the owner-approved camera view request.
 * Open: ICC_VIEWREQ 2 (left) or 3 (right), nothing else. A second tap on the side that's showing closes it the stock
 * way: the cancel pulse 1, 300 ms, 0, then ICC_VIEWREQ 0, which always goes out, also when the pulse is refused (out of
 * Park). The picture shows in Fisker's camera screen (the video never reaches apps). Park only: every write goes through
 * [GatedWrites.camera] (the gated writer), with the tap's token; it refuses opening outside P, while moving or while the
 * car installs an update.
 *
 * No picture while driving: while a view Driftwood opened may be showing, [look] checks the gear and the speed every
 * [WATCH_MS] and sends ICC_VIEWREQ 0 (Fisker's own reset above 16 km/h) as soon as the car isn't known to be in Park.
 * What still has to be closed is saved on the car before it goes out ([save]), so a restart of Driftwood closes it, in
 * any gear ([atServiceStart]). It stays until the car has taken every release that is owed: the view request 0, and the
 * cancel's 0 after a 1.
 *
 * Driftwood's own Cameras page (icc/LiveCamera.kt) asks for its views here too ([openLive], [closeLive]), so they are
 * watched, saved and closed the same way. Its rule is [GatedWrites.liveReason] instead of Park: any gear but reverse,
 * at parking speed ([live]).
 */
object SideCamera {
    enum class Side(val value: Int, val what: String) { LEFT(2, "Left camera"), RIGHT(3, "Right camera") }

    /** One step: a write, or a pause (name null) of [value] ms. */
    data class Step(val name: String?, val value: Int)

    const val CANCEL_GAP_MS = 300
    /** Above this Fisker closes its camera view. */
    const val CLOSE_KMH = 16.0
    const val WATCH_MS = 500L
    /** Looks in a row that must want it closed: one missed reading in Park doesn't close it. */
    const val CLOSE_LOOKS = 2
    /** Closing didn't work (an update being flashed, no answer): tried again this often, after [SLOW_AFTER] tries every [SLOW_MS]. */
    const val RETRY_MS = 2_000L
    const val SLOW_AFTER = 60
    const val SLOW_MS = 30_000L
    private const val NOT_SAVED = "Driftwood couldn't save that it has to be closed again"
    private const val KEY_OPEN = "side_camera"

    private val lock = Any()
    private var closeLooks = 0
    private var watcher: Thread? = null
    /** The side Driftwood last opened and hasn't closed (null: none). */
    @Volatile var showing: Side? = null
        private set
    /** [showing] was opened by the Cameras page: closed by [GatedWrites.liveReason], not by leaving Park. */
    @Volatile var live = false
        private set
    /** Why the view has to be closed whatever the gear: a restart, or a close that didn't go through (null: it may stay in Park). */
    @Volatile private var mustClose: String? = null

    /** Keeps the record of an open view on the car ([encode]; null: nothing open); false: it couldn't be saved. */
    @Volatile internal var save: ((String?) -> Boolean)? = null
    private var saved: String? = null

    /** A view may be open, or the cancel's 0 is still owed. */
    internal val open: Boolean get() = showing != null || GatedWrites.cameraCancelPending

    /** Pure: the record of [side] being open and of a cancel that may stand at 1 ("2", "3c", "0c"); null: nothing to close. */
    fun encode(side: Side?, cancel: Boolean): String? =
        if (side == null && !cancel) null else "${side?.value ?: 0}${if (cancel) "c" else ""}"

    /** Pure: [encode]'s way back: the side (null: only the cancel), and whether the cancel's 0 is owed. */
    fun decode(s: String?): Pair<Side?, Boolean> =
        Side.entries.firstOrNull { it.value.toString() == s?.removeSuffix("c") } to (s?.endsWith("c") == true)

    private fun keep(record: String?): Boolean {
        if (record == saved) return true
        val ok = save?.invoke(record) ?: true
        if (ok) saved = record
        return ok
    }

    /** NovaService started (ICC): closes, in any gear, what Driftwood had open when it was last stopped. */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext ?: context
        Thread({ runCatching { load(c); watch() } }, "SideCameraStart").apply { isDaemon = true; start() }
    }

    /** Off the main thread; once per process. */
    private fun load(c: Context): Unit = synchronized(lock) {
        if (save != null) return
        val p = c.getSharedPreferences(VhalBridge.CAR_STATE_PREFS, Context.MODE_PRIVATE)
        save = { r -> p.edit().apply { if (r == null) remove(KEY_OPEN) else putString(KEY_OPEN, r) }.commit() }
        restore(p.getString(KEY_OPEN, null))
    }

    /** What the last run of Driftwood left open: closed at the next [look]. */
    internal fun restore(record: String?): Unit = synchronized(lock) {
        val (side, cancel) = decode(record)
        saved = record
        if (cancel) GatedWrites.cameraCancelOwed()
        if (side == null) return
        showing = side; live = false
        mustClose = "open since before Driftwood restarted"
    }

    /** Pure: the steps for a tap on [side] while [showing] is open. */
    fun plan(side: Side, showing: Side?): List<Step> =
        if (showing == side) listOf(Step("ICC_SVS_CAMVWCNCLREQ", 1), Step(null, CANCEL_GAP_MS),
            Step("ICC_SVS_CAMVWCNCLREQ", 0), Step("ICC_VIEWREQ", 0))
        else listOf(Step("ICC_VIEWREQ", side.value))

    /**
     * Pure: runs [steps] with [write] and [sleep]. After a refused or failed write only the releases (0) still go out.
     * Returns null when the last write (the view request itself) went through, otherwise its answer.
     */
    fun runSteps(steps: List<Step>, write: (String, Int) -> VhalBridge.Result, sleep: (Long) -> Unit): String? {
        var failed = false
        var last: String? = null
        for (s in steps) {
            if (failed && (s.name == null || s.value != 0)) continue
            if (s.name == null) { sleep(s.value.toLong()); continue }
            last = (write(s.name, s.value) as? VhalBridge.Result.Err)?.message
            if (last != null) failed = true
        }
        return last
    }

    /** Pure: why an open view has to be closed now; null while the car is known to be in Park. */
    fun closeReason(r: GatedWrites.Readings): String? =
        if (r.speedValid == GatedWrites.VALID && r.speedKmh != null && kotlin.math.abs(r.speedKmh) > CLOSE_KMH) "above 16 km/h"
        else GatedWrites.parkReason(r)

    /** Pure: what the owner sees after a tap. */
    fun message(side: Side, closing: Boolean, error: String?): String = when {
        error == VhalBridge.NOT_AVAILABLE -> "${side.what} needs the VHAL bridge"
        error != null && error.startsWith("refused: only in Park") -> "${side.what}: Park only"
        error != null -> "${side.what} didn't ${if (closing) "close" else "open"} ($error)"
        closing -> "${side.what} closed"
        else -> "${side.what}: it shows on Fisker's camera screen. Tap again to close"
    }

    /** A tap on [side]: the writes run off the main thread; [toast] is called on the main thread with the outcome. */
    fun tap(context: Context, side: Side, toast: (String) -> Unit) {
        val token = GatedWrites.tap("${side.what} button")      // the tap itself, before the background thread
        val c = context.applicationContext ?: context
        Thread({
            load(c)
            val msg = press(side, token) { Thread.sleep(it) }
            watch()
            Handler(Looper.getMainLooper()).post { toast(msg) }
        }, "SideCamera").start()
    }

    /** One tap's writes (one tap at a time, off the main thread); what the owner is told. */
    internal fun press(side: Side, token: GatedWrites.Token, sleep: (Long) -> Unit): String = synchronized(lock) {
        val closing = showing == side
        if (!closing && !VhalBridge.available()) return message(side, false, VhalBridge.NOT_AVAILABLE)
        // on the car first: whatever happens to Driftwood from here, the view (or the cancel's 1) isn't left behind
        if (!keep(encode(side, closing || GatedWrites.cameraCancelPending)) && !closing) return message(side, false, NOT_SAVED)
        val err = runSteps(plan(side, showing), { n, v -> GatedWrites.camera(n, v, token, "${side.what} tap") }, sleep)
        if (closing) {
            if (err == null) { showing = null; live = false }
            mustClose = err?.let { "the last close didn't go through" }
        } else if (err == null || VhalBridge.unanswered(err)) {     // sent, but no answer came: the view may have opened
            showing = side; mustClose = null; live = false
        }
        closeLooks = 0
        keep(encode(showing, GatedWrites.cameraCancelPending))
        message(side, closing, err)
    }

    /** The Cameras page asks for [side] (off the main thread); null when it was asked for, otherwise why not. */
    fun openLive(context: Context, side: Side, token: GatedWrites.Token): String? {
        load(context.applicationContext ?: context)
        return pressLive(side, token).also { watch() }
    }

    /** [openLive]'s one write. */
    internal fun pressLive(side: Side, token: GatedWrites.Token): String? = synchronized(lock) {
        if (!VhalBridge.available()) return VhalBridge.NOT_AVAILABLE
        if (!keep(encode(side, GatedWrites.cameraCancelPending))) return NOT_SAVED
        val err = (GatedWrites.cameraLive(side.value, token, "Cameras page: ${side.what}") as? VhalBridge.Result.Err)?.message
        if (err == null || VhalBridge.unanswered(err)) {           // sent, but no answer came: the view may have opened
            showing = side; live = true; mustClose = null
        }
        closeLooks = 0
        keep(encode(showing, GatedWrites.cameraCancelPending))
        err
    }

    /** The Cameras page is done with its view: closed now, or by the watch until the car takes it. Off the main thread. */
    fun closeLive(why: String) {
        synchronized(lock) {
            if (!live || showing == null) return
            mustClose = why
            closeOrWait()
        }
        watch()
    }

    /** One look while something is [open]: closes the view once the car isn't known to be in Park (at once when [mustClose]). */
    internal fun look() {
        synchronized(lock) { if (open) closeOrWait() }
    }

    private fun closeOrWait() {
        val must = showing == null || mustClose != null
        val why = if (showing == null) "the cancel's 0 is still owed" else mustClose ?: GatedWrites.read().let { r ->
            if (live) GatedWrites.liveReason(r, opening = false) else closeReason(r)
        }
        closeLooks = if (why == null) 0 else closeLooks + 1
        if (why == null || (!must && closeLooks < CLOSE_LOOKS) || !VhalBridge.available()) return
        if (showing == null) GatedWrites.cameraCancelOff("side camera: $why")
        else if (GatedWrites.cameraAutoClose("side camera: $why").isOk) { showing = null; mustClose = null; live = false }
        if (!open) closeLooks = 0
        keep(encode(showing, GatedWrites.cameraCancelPending))
    }

    /** Looks until nothing is open any more (one thread at a time). */
    private fun watch(): Unit = synchronized(lock) {
        if (!open || watcher != null) return
        watcher = Thread({
            while (synchronized(lock) { open.also { if (!it) watcher = null } }) {
                Thread.sleep(if (closeLooks > SLOW_AFTER) SLOW_MS else if (closeLooks > CLOSE_LOOKS) RETRY_MS else WATCH_MS)
                runCatching { look() }
            }
        }, "SideCameraWatch").apply { isDaemon = true; start() }
    }

    internal fun resetForTest() { showing = null; live = false; mustClose = null; closeLooks = 0; save = null; saved = null }
}

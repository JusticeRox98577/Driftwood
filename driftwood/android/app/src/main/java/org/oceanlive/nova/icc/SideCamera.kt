package org.oceanlive.nova.icc

import android.content.Context
import org.oceanlive.nova.link.Gear

/**
 * The car's own side camera view, asked for through the VHAL bridge: ICC_VIEWREQ 2 (left) or 3 (right) opens it, 0
 * closes it; a picture that stays, or that the car opened by itself, is ended by a tap with the car's cancel ([GatedWrites.cameraDismiss]).
 * Nothing else is sent. The car draws the picture itself (icc/CameraPlace.kt). Two ask for it: the Cameras
 * page with a tap (icc/LiveCamera.kt, [openLive]) and the turn signal (icc/TurnCamera.kt, [openTurn]). Every write goes
 * through the gated writer, which has the rule of each: any gear but reverse, at parking speed, and for the turn signal
 * only a forward gear. On the owner's car also at speed, with "Side cameras while driving" (icc/DrivingCameras.kt): it is asked
 * before every request, and its readings are looked at with every [look].
 *
 * Whoever opened it: while a view may be open, [look] checks the gear and the speed every [WATCH_MS] and closes it when its
 * rule no longer holds. What still has to be closed is saved on the car before it goes out ([save]), so a restart of
 * Driftwood closes it ([atServiceStart]). It stays until the car has taken the 0; then the car is asked whether its picture
 * went away too ([Gone]), and a tap sends one more 0 as long as it didn't ([again]).
 *
 * In reverse the car's own rear camera is up. The page's view is closed then, as Fisker's own launcher does. For the turn
 * signal's view nothing is sent in reverse, nor while the car shows a view of its own: its 0 follows once that is over
 * ([held]). One exception: a request that went out just as reverse was selected is taken back at once ([unseen]).
 */
object SideCamera {
    enum class Side(val value: Int, val what: String) { LEFT(2, "Left camera"), RIGHT(3, "Right camera") }

    /** Who asked for the open view. */
    enum class By { PAGE, SIGNAL }

    /** What the car may still show of a view that is over. [words] for the page, [line] for Settings; null: it is only a moment. */
    enum class Left(val words: String?, val line: String?) {
        /** The 0 hasn't been taken yet. */
        OWED("Driftwood can't reach the car, so its picture is still up. It closes as soon as the car data bridge answers. Tap Left or Right to start the bridge.",
            "not closed yet, Driftwood can't reach the car"),
        /** The 0 was taken; the car hasn't said yet that its picture is gone. */
        GOING(null, null),
        /** The 0 was taken, and the car sends the view all the same. */
        STILL("The car still shows its camera. Tap Close to try once more.", "closed, but the car still shows it"),
    }

    /** Above this Fisker closes its camera view. */
    const val CLOSE_KMH = 16.0
    const val WATCH_MS = 500L
    /** Looks in a row that must want it closed: one missed reading doesn't close it. */
    const val CLOSE_LOOKS = 2
    /** Closing didn't work (an update being flashed, no answer): tried again this often, after [SLOW_AFTER] tries every [SLOW_MS]. */
    const val RETRY_MS = 2_000L
    const val SLOW_AFTER = 60
    const val SLOW_MS = 30_000L
    /** After a close: when the 0 is sent once more if the car still sends the view, and when [Left.STILL] is said. */
    const val AGAIN_MS = 1_000L
    const val STILL_MS = 2_500L
    /**
     * The driver closed it by hand: a picture that is still up after [AGAIN_MS] is ended as its X ends it ([GatedWrites.cameraDismiss]),
     * so often and this far apart, and only then [Left.STILL] is said.
     */
    const val HAND_TRIES = 3
    const val HAND_MS = 2_000L
    /** Said by then also if it could not be ended that way (no gear is read). */
    const val HAND_STILL_MS = 12_000L
    /** The same for a view that was open with "Side cameras while driving": it may cover the screen on the road, so its 0 goes out this often, after a minute every [SLOW_MS]. */
    const val OFTEN_MS = 4_000L
    /** Between the last 0 and the turn signal's next request: the car needs to see the change. */
    const val PAUSE_MS = 2_000L
    /** So long a close of the turn signal's view waits for a gear that can't be read: it might be reverse. */
    const val BLIND_MS = 2_000L
    const val NOT_SAVED = "Driftwood couldn't save that it has to be closed again"
    /** Another view is open, or the last one isn't closed yet. */
    const val BUSY = "a camera is open already"
    private const val KEY_OPEN = "side_camera"

    private val lock = Any()
    private var closeLooks = 0
    private var watcher: Thread? = null
    /** false in tests: they do the looking. */
    private var watches = true
    /** The side Driftwood last opened and hasn't closed (null: none). */
    @Volatile var showing: Side? = null
        private set
    /** Who opened [showing]. */
    @Volatile var by: By? = null
        private set
    /** Why the view has to be closed whatever its rule says: it is no longer wanted, a restart, or a close that didn't go through. */
    @Volatile private var mustClose: String? = null

    /** The view that was closed last, until the car no longer sends it. [often]: its 0 goes out until then, not only once more; [lastAt]: the last of those. */
    private class Gone(val side: Side, val by: By?, val at: Long, val often: Boolean, val hand: Boolean = false) { var lastAt: Long? = null; var still = false; var tries = 0 }
    @Volatile private var gone: Gone? = null
    /** When the car took the last 0, and when the last view was asked for. */
    private var closedAt: Long? = null
    private var askedAt: Long? = null
    /** The driver's own tap closes the view that is open now ([byHand]). */
    @Volatile private var hand = false

    /** The car was in reverse when it last said its gear ([backward]), and since when there has been no gear at all. */
    private var reverse = false
    private var blindAt: Long? = null
    /** No look since the turn signal's request has seen another gear than reverse: it may have crossed with it. */
    private var unseen = false
    /** Looks in a row that did nothing because the car showed a camera of its own, and which one it last was (-1: none yet). */
    private var holds = 0
    private var heldView: Int? = -1
    /** From before a restart: whether anything is on the screen isn't known, so nothing is said about it. */
    private var restored = false

    /** Told whenever what is left of a view that is over changes ([OWED], [STILL]; null: nothing). */
    @Volatile internal var onLeft: ((Left?) -> Unit)? = null
    /** Told when the car no longer sends a view that was closed, however quickly that went. */
    @Volatile internal var onGone: (() -> Unit)? = null
    @Volatile private var toldLeft: Left? = null
    /** Starts the bridge, for a view that waits to be closed; false: not now. Once for each view. */
    @Volatile internal var startBridge: (() -> Boolean)? = null
    @Volatile private var asked = false

    /** Keeps the record of an open view on the car ([encode]; null: nothing open); false: it couldn't be saved. */
    @Volatile internal var save: ((String?) -> Boolean)? = null
    private var saved: String? = null

    /** A view may be open, or an older Driftwood's cancel still owes its 0. */
    internal val open: Boolean get() = showing != null || GatedWrites.cameraCancelPending

    /** What the car may still show of [who]'s view, once that is over ([Left.OWED] as long as Driftwood has it open); null: nothing. */
    internal fun left(who: By): Left? = if (by == who && showing != null) Left.OWED else gone?.takeIf { it.by == who }?.let { if (it.still) Left.STILL else Left.GOING }

    /** Why [who]'s view is still up although it is over ([Left.OWED], [Left.STILL]), or null. */
    internal fun stuck(who: By): Left? = toldLeft?.takeIf { (by ?: gone?.by) == who }

    /** Whether the car may still be sending a view that was closed. */
    internal val going: Boolean get() = gone != null

    /** Pure: the record of [side] being open, by the turn [signal], at speed ([fast]), and of a cancel that may stand at 1 ("2", "3s", "3sf", "3c", "0c"); null: nothing to close. */
    fun encode(side: Side?, cancel: Boolean, signal: Boolean = false, fast: Boolean = false): String? =
        if (side == null && !cancel) null else "${side?.value ?: 0}${if (signal && side != null) "s" else ""}${if (fast && side != null) "f" else ""}${if (cancel) "c" else ""}"

    /** Pure: [encode]'s way back: the side (null: only the cancel), whether the cancel's 0 is owed, and whether the signal opened it. */
    fun decode(s: String?): Triple<Side?, Boolean, Boolean> = s.orEmpty().let { r ->
        Triple(Side.entries.firstOrNull { it.value.toString() == r.trimEnd('s', 'f', 'c') }, r.endsWith("c"), "s" in r)
    }
    /** Pure: the view of this record was open at speed. */
    fun atSpeed(s: String?): Boolean = "f" in s.orEmpty()

    private fun keep(record: String?): Boolean {
        if (record == saved) return true
        val ok = save?.invoke(record) ?: true
        if (ok) saved = record
        return ok
    }
    private fun keepNow() = keep(encode(showing, GatedWrites.cameraCancelPending, by == By.SIGNAL, DrivingCameras.fast || (restored && atSpeed(saved))))

    /** NovaService started (ICC): closes what Driftwood had open when it was last stopped. */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext ?: context
        Thread({ runCatching { load(c); watch() } }, "SideCameraStart").apply { isDaemon = true; start() }
    }

    /** Off the main thread; once per process. */
    private fun load(c: Context): Unit = synchronized(lock) {
        if (save != null) return
        val p = c.getSharedPreferences(VhalBridge.CAR_STATE_PREFS, Context.MODE_PRIVATE)
        DrivingCameras.load(c)
        save = { r -> p.edit().apply { if (r == null) remove(KEY_OPEN) else putString(KEY_OPEN, r) }.commit() }
        startBridge = { BridgeSetup.mayStartNow().also { if (it) BridgeSetup.ensureStarted(c) } }
        onLeft = LiveCamera::left; onGone = LiveCamera::gone
        restore(p.getString(KEY_OPEN, null))
    }

    /** What the last run of Driftwood left open: closed at the next [look]. */
    internal fun restore(record: String?): Unit = synchronized(lock) {
        val (side, cancel, signal) = decode(record)
        saved = record
        if (atSpeed(record)) DrivingCameras.stopped()
        if (cancel) GatedWrites.cameraCancelOwed()
        if (side == null) return
        showing = side; by = if (signal) By.SIGNAL else By.PAGE
        mustClose = "open since before Driftwood restarted"
        restored = true; reverse = signal                          // the gear isn't known yet
    }

    /** The Cameras page asks for [side] (off the main thread); null when it was asked for, otherwise why not. */
    fun openLive(context: Context, side: Side, token: GatedWrites.Token): String? {
        load(context.applicationContext ?: context)
        return pressLive(side, token).also { watch() }
    }

    /** [openLive]'s one write. */
    internal fun pressLive(side: Side, token: GatedWrites.Token): String? {
        DrivingCameras.prepare()
        return ask(side, By.PAGE) { GatedWrites.cameraLive(side.value, token, "Cameras page: ${side.what}") }
    }

    /** The turn signal [s] asks for its side (off the main thread); null when it was asked for, otherwise why not. */
    fun openTurn(context: Context, s: GatedWrites.Signal): String? {
        load(context.applicationContext ?: context)
        return pressTurn(s).also { watch() }
    }

    /** [openTurn]'s one write. Never over a view that is open, or still to be closed, nor right after one ([PAUSE_MS]; at speed [DrivingCameras.unsettled] too). */
    internal fun pressTurn(s: GatedWrites.Signal): String? {
        DrivingCameras.prepare()
        return synchronized(lock) {
            if (open || lately(closedAt) || DrivingCameras.unsettled) BUSY else ask(s.side, By.SIGNAL) { GatedWrites.cameraTurn(s, "turn signal: ${s.side.what}") }
        }
    }
    private fun lately(t: Long?): Boolean = t != null && GatedWrites.now() - t < PAUSE_MS

    private fun ask(side: Side, who: By, write: () -> VhalBridge.Result): String? = synchronized(lock) {
        if (!VhalBridge.available()) return VhalBridge.NOT_AVAILABLE
        DrivingCameras.ready(side, who, soon = lately(closedAt) || lately(askedAt))?.let { return "refused: $it" }
        // on the car first: whatever happens to Driftwood from here, the view isn't left behind
        if (!keep(encode(side, GatedWrites.cameraCancelPending, who == By.SIGNAL, DrivingCameras.fast))) return NOT_SAVED
        val err = (write() as? VhalBridge.Result.Err)?.message
        if (err == null || VhalBridge.unanswered(err)) {           // sent, but no answer came: the view may have opened
            hand = false
            showing = side; by = who; mustClose = null; gone = null; restored = false; asked = false
            reverse = false; blindAt = null; unseen = who == By.SIGNAL; holds = 0; heldView = -1; askedAt = GatedWrites.now()
            DrivingCameras.opened(side, who)
        }
        closeLooks = 0
        keepNow(); tell()
        if (by != By.SIGNAL || showing == null) return err
        closeOrWait()
        if (showing == null) "refused: ${GatedWrites.LIVE_REVERSE}" else err
    }

    /** The driver tapped a camera while the turn signal's view was open: the page has it from now on. Off the main thread. */
    fun takeOver(): Unit = synchronized(lock) {
        if (by == By.SIGNAL && mustClose == null) { by = By.PAGE; closeLooks = 0; keepNow(); DrivingCameras.takenOver() }
    }

    /** Close or Back was tapped for the page's view: what is done to end it may go further than without a tap. Before [close].
     * From the tap itself, so it never waits for the car (the lock is held while the car answers). */
    fun byHand() { if (showing != null && by == By.PAGE) hand = true }

    /** [who] is done with its view: closed now, or by the watch until the car takes it. Off the main thread. */
    fun close(who: By, why: String) {
        synchronized(lock) {
            if (by != who || showing == null) return
            mustClose = mustClose ?: why
            closeOrWait()
        }
        watch()
    }

    /** One look while something is [open]: closes the view once its rule no longer holds (at once when [mustClose]). Then whether the picture went. */
    internal fun look() {
        // for the guard the gear is read first: in reverse nothing more is. And in nobody's way: not in the lock
        val (view, back) = synchronized(lock) { askedAt to reverse }
        val car = if (DrivingCameras.guards && mustClose == null) GatedWrites.readCamera() else null
        val seen = if (car == null || back || GatedWrites.inReverse(car.first)) null else DrivingCameras.sample()
        // (another view was asked for meanwhile: this was read before it)
        synchronized(lock) { if (open) { if (askedAt == view) closeOrWait(seen, car) else closeOrWait() } else gone?.let { lookAfter(it) } }
        DrivingCameras.after()
    }

    /** A tap while the car still sends a view that is over: one more 0, at any speed, but not in reverse. Off the main thread. */
    fun again(): Unit = synchronized(lock) {
        val g = gone ?: return
        val (r, sent) = GatedWrites.readCamera()
        if (sent != g.side.value || GatedWrites.inReverse(r) || GatedWrites.knownGear(r) == null) return
        g.tries = 0; g.lastAt = GatedWrites.now()
        dismiss("side camera: tapped, the car still sends view $sent", only = sent)
    }

    /**
     * The X in the car's own picture was tapped (icc/CameraCross.kt), whoever opened that view: closed for good
     * ([GatedWrites.cameraDismiss]), at any speed, but not in reverse and only with a known gear. Null: it went out; else why not.
     * Off the main thread. [tapped]: the view its X stood in; another one that came up since stays.
     */
    fun cross(tapped: Int? = null): String? {
        crosses++
        val why = synchronized(lock) {
            val (r, sent) = GatedWrites.readCamera()
            when {
                sent == null -> "Driftwood can't read the camera"
                sent == 0 || tapped != null && sent != tapped -> null                                  // it went by itself, or with the page
                GatedWrites.inReverse(r) -> GatedWrites.LIVE_REVERSE
                GatedWrites.knownGear(r) == null -> "Driftwood can't read the gear"
                else -> {
                    // Driftwood's own view first gets its 0, and what is remembered of it
                    if (showing != null && (tapped == null || showing?.value == sent)) { mustClose = mustClose ?: CROSS; if (showing?.value == sent) closeOrWait() }
                    (dismiss("side camera: $CROSS, the car sends view $sent", only = sent) as? VhalBridge.Result.Err)?.message
                }
            }
        }
        watch()
        return why
    }
    private const val CROSS = "its X was tapped"
    /** Counts those taps: the signal that is on then opens no camera any more (icc/TurnCamera.kt). */
    @Volatile internal var crosses = 0
        private set

    /** [GatedWrites.cameraDismiss], with the pulse on the car's record first: ended in the middle of it, the next start sends its 0. The lock is held. */
    private fun dismiss(why: String, only: Int? = null): VhalBridge.Result {
        keep(encode(showing, true, by == By.SIGNAL, DrivingCameras.fast))
        val res = GatedWrites.cameraDismiss(why, only)
        if (res.isOk) closedAt = GatedWrites.now()
        keepNow()
        return res
    }

    /** Pure: the car shows another view ([sent]) than [side], the one the turn signal opened: nothing of Driftwood's is written then. */
    internal fun held(sent: Int?, side: Side): Boolean = sent != null && sent != 0 && sent != side.value

    /** Whether the car goes backwards: once it said so, until its own valid signal says another gear. No answer isn't one. */
    private fun backward(r: GatedWrites.Readings): Boolean {
        val another = r.gearSigValid == GatedWrites.VALID && HeadUnit.gearSigGear(r.gearSig) != Gear.UNKNOWN
        if (GatedWrites.inReverse(r)) reverse = true else if (another) { reverse = false; unseen = false }
        blindAt = if (r.gearSig != null || GatedWrites.knownGear(r) != null) null else blindAt ?: GatedWrites.now()
        return reverse
    }

    /** [seen]: what the car says about its driver assistance, [car]: the gear, the speed and the view, read for this look; null: read here. */
    private fun closeOrWait(seen: Map<Watched, Int>? = null, car: Pair<GatedWrites.Readings, Int?>? = null) {
        val side = showing
        val signal = by == By.SIGNAL
        // a cancel that may still stand at 1 comes first, in any gear, and whatever keeps the view open or waiting
        if (side != null && GatedWrites.cameraCancelPending && VhalBridge.available()) { GatedWrites.cameraCancelOff("side camera: the cancel's 0 is still owed"); keepNow() }
        val (r, sent) = if (side != null && (signal || mustClose == null)) car ?: GatedWrites.readCamera() else null to null
        if (signal && side != null && r != null) {
            val back = backward(r)
            if (back && unseen) mustClose = mustClose ?: "asked for as reverse was selected"
            else if (back || held(sent, side)) {
                // for the test in the car: what it shows while the request stands
                if (sent != heldView) { heldView = sent; GatedWrites.sink("side camera: ${if (back) "in reverse " else ""}the car sends view ${sent ?: "?"}, the request ${side.value} stands") }
                return hold("the car showed its own camera")
            }
        }
        if (side != null && r != null && mustClose == null && !GatedWrites.inReverse(r)) {
            DrivingCameras.look(r, sent, seen)?.let { mustClose = it }
            keepNow()                                                  // whether it is up at speed by now
        }
        val must = side == null || mustClose != null
        val why = if (side == null) "the cancel's 0 is still owed"
            else mustClose ?: if (signal) GatedWrites.turnReason(r!!, opening = false) else GatedWrites.liveReason(r!!, opening = false)
        if (signal && why != null && !reverse && blindAt.let { it != null && GatedWrites.now() - it < BLIND_MS }) return
        holds = 0
        closeLooks = if (why == null) 0 else closeLooks + 1
        if (why == null || (!must && closeLooks < CLOSE_LOOKS)) return
        if (VhalBridge.available()) {
            if (side == null) GatedWrites.cameraCancelOff("side camera: $why")
            else {
                val res = GatedWrites.cameraAutoClose("side camera: $why", keepsOffReverse = signal && !(reverse && unseen))
                if (res.isOk) {
                    gone = Gone(side, by, GatedWrites.now(), often = DrivingCameras.closed(why) || atSpeed(saved), hand = hand); closedAt = GatedWrites.now(); hand = false
                    showing = null; by = null; mustClose = null; unseen = false
                } else if (res.text().endsWith(GatedWrites.LIVE_REVERSE)) { reverse = true; return hold(why) }        // selected in between
            }
        }
        if (!open) closeLooks = 0
        keepNow(); tell()
    }

    private fun hold(why: String) { mustClose = mustClose ?: why; closeLooks = 0; holds++; tell() }

    /**
     * The 0 was taken: whether the car stops sending the view. If it doesn't, the 0 goes out once more and that is all
     * ([Gone.often]: until it does): not in reverse, and only with a gear that says so.
     */
    private fun lookAfter(g: Gone) {
        val (r, sent) = GatedWrites.readCamera()
        val t = GatedWrites.now() - g.at
        val gear = GatedWrites.knownGear(r)
        if (GatedWrites.inReverse(r) || (sent != null && sent != g.side.value) || (sent == null && t >= if (g.hand) HAND_STILL_MS else STILL_MS)) {
            if (g.still) GatedWrites.sink("side camera: the picture is gone (view ${sent ?: "?"})")
            gone = null; runCatching { onGone?.invoke() }
        } else if (g.hand && g.tries < HAND_TRIES && sent != null && t >= AGAIN_MS && gear != null && g.lastAt.let { it == null || GatedWrites.now() - it >= HAND_MS }) {
            g.lastAt = GatedWrites.now(); g.tries++
            dismiss("side camera: closed by hand, and the car still sends view $sent", only = sent)
        } else if (sent != null && t >= AGAIN_MS && gear != null && g.lastAt.let { it == null || (g.often && GatedWrites.now() - it >= if (t < 60_000) OFTEN_MS else SLOW_MS) }) {
            // (the 0 alone: the car may want this view itself by now. Only a tap ends that)
            g.lastAt = GatedWrites.now()
            if (GatedWrites.cameraAutoClose("side camera: the car still sends view $sent", keepsOffReverse = true).isOk) closedAt = GatedWrites.now()
        } else if (sent != null && !g.still && (if (!g.hand) t >= STILL_MS else t >= HAND_STILL_MS || g.tries >= HAND_TRIES && g.lastAt.let { it == null || GatedWrites.now() - it >= HAND_MS })) {
            g.still = true
            GatedWrites.sink("side camera: closed ${t / 1000} s ago, and the car still sends view $sent")
        }
        tell()
    }

    private fun tell() {
        val now = when {
            showing != null -> if (mustClose != null && closeLooks >= CLOSE_LOOKS && !restored) Left.OWED else null
            gone?.still == true -> Left.STILL
            else -> null
        }
        if (now != toldLeft) { toldLeft = now; runCatching { onLeft?.invoke(now) } }
    }

    /** Looks until nothing is open any more (one thread at a time). */
    private fun watch(): Unit = synchronized(lock) {
        if (!busy || watcher != null || !watches) return
        watcher = Thread({
            while (synchronized(lock) { busy.also { if (!it) watcher = null } }) {
                nap(pause())
                runCatching { wakeBridge(); look() }
            }
        }, "SideCameraWatch").apply { isDaemon = true; start() }
    }
    private val busy: Boolean get() = open || gone != null || DrivingCameras.pending

    /** A view waits to be closed and the bridge is gone: started, where that may be done without a tap (not on the road). */
    internal fun wakeBridge() {
        if (synchronized(lock) { toldLeft != Left.OWED || asked } || VhalBridge.availableCached() != false) return
        asked = startBridge?.invoke() == true
    }

    /** How long until the next look. */
    internal fun pause(): Long = when {
        closeLooks > SLOW_AFTER -> SLOW_MS
        closeLooks > CLOSE_LOOKS || holds > SLOW_AFTER || gone?.still == true -> RETRY_MS
        else -> if (DrivingCameras.guards) DrivingCameras.LOOK_MS else WATCH_MS
    }

    /** Sleeps [ms], but no longer than until the bridge is back ([up]: whether it answered last, as far as known). */
    internal fun nap(ms: Long, up: () -> Boolean? = VhalBridge::availableCached, sleep: (Long) -> Unit = Thread::sleep) {
        val wasUp = up() == true
        var rest = ms
        while (rest > 0) {
            sleep(minOf(rest, WATCH_MS)); rest -= WATCH_MS
            if (CarButtons.backoffEndsEarly(wasUp, up())) return
        }
    }

    internal fun resetForTest() {
        showing = null; by = null; mustClose = null; closeLooks = 0; save = null; saved = null; gone = null; closedAt = null; reverse = false; blindAt = null
        askedAt = null; hand = false; DrivingCameras.resetForTest()
        watches = false; unseen = false; holds = 0; heldView = -1; restored = false; onLeft = null; onGone = null; toldLeft = null; startBridge = null; asked = false
    }
}

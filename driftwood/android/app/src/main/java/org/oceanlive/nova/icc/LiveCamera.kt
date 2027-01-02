package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Driftwood's own Cameras page (ui/LiveCameraPage.kt), round the car's own camera picture: the car draws that itself,
 * above every app, at a fixed place (icc/CameraPlace.kt). Driftwood asks for a side ([SideCamera.openLive]), reads whether
 * the car sends it, and closes it again; any bridge that answers can do that.
 *
 * The page is part of Driftwood's own screen, not a screen of its own: out of Park the car covers every app's screens, and
 * Driftwood carries on in its floating window (icc/DriveOverlay.kt). So the page is there in both, and stays up from one
 * to the other.
 *
 * The rule is [GatedWrites.liveReason]: any gear but reverse, at parking speed; on the owner's car while driving too, for a
 * while at a time (icc/DrivingCameras.kt). The work is in [LiveLoop] and
 * [LiveSession]; what has to be closed is remembered by [SideCamera]. The turn signal shows the page too
 * ([openBySignal], icc/TurnCamera.kt); a tap on a camera makes it the driver's own. And it comes back by itself as long as
 * the car still shows a view that is over ([left]).
 */
object LiveCamera {
    /** Whether the page was tried in a car, the rear camera after it above all (docs/vhal-confirmed.md, "Side cameras"); until then it says so. */
    const val CONFIRMED = false

    enum class View(val label: String, val side: SideCamera.Side) {
        LEFT("Left", SideCamera.Side.LEFT),
        RIGHT("Right", SideCamera.Side.RIGHT);
        companion object { fun of(side: SideCamera.Side): View = entries.first { it.side == side } }
    }

    enum class Phase {
        /** Nothing is asked for; the note says why, if there is something to say. */
        OFF,
        /** On its way to asking the car. */
        OPENING,
        /** Asked for; the car doesn't say yet that it sends it. */
        ASKED,
        /** The car sends a view: its picture is up. */
        SHOWN,
        /** Asked for, and the car doesn't send it. */
        MISSING,
        /** It is over, but the car's picture may still be up: nothing stands in its place, the note says why. */
        CLOSING,
    }

    /**
     * What the page shows. [doubt]: the picture is of another side than the button that is lit. [signal]: opened by the
     * turn signal. [reverse]: it ended because the car went into reverse, [warned]: because the car warns the driver (the page
     * closes itself at once, [goes]). [passing]: its rule ended it while the page was open (too fast), so the page goes by itself
     * too, once the note could be read. [leftOver]: nobody has it open any more: it is only there because the car's picture is, or
     * to say how the turn signal's view ended. [after]: what it says once the picture is gone.
     */
    data class State(val view: View? = null, val phase: Phase = Phase.OFF, val note: String? = null, val doubt: Boolean = false,
                     val signal: Boolean = false, val reverse: Boolean = false, val passing: Boolean = false, val leftOver: Boolean = false,
                     val warned: Boolean = false, val after: String? = null) {
        val goes: Boolean get() = reverse || warned
    }

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> get() = stateFlow

    /** The page is open; Driftwood draws it wherever it is on the screen. */
    private val openFlow = MutableStateFlow(false)
    val open: StateFlow<Boolean> get() = openFlow
    var page = LivePage(later = { ms, then -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(then, ms) }) { leave() }
        internal set

    private const val PREFS = "nova"
    private const val KEY_LAST = "liveCameraView"

    /** For [stateFlow] and [openFlow] together: a tap and the turn signal come from different threads. */
    private val shown = Any()
    @Volatile private var loop: LiveLoop? = null
    private fun loop(app: Context): LiveLoop = loop ?: synchronized(this) {
        loop ?: LiveLoop(CarIo(app)) { say(it) }.also { loop = it }
    }
    private fun say(s: State) {
        synchronized(shown) { stateFlow.value = s; if (s.goes) openFlow.value = false }
        if (s.passing) page.unless(LivePage.READ_MS) { stateFlow.value != s }
    }

    /**
     * A tap on "Cameras", with Driftwood on the screen or on its way: opens the page on the view used last (the first time:
     * left). A tap on a camera's own key gives its [view]: that one is the only one asked for.
     */
    fun open(context: Context, view: View? = null) {
        val app = context.applicationContext ?: context
        show(app, firstView(view, app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)))
    }

    /** Pure: the view the page opens on: the [asked] one, else the [last] one used, else left. */
    internal fun firstView(asked: View?, last: String?): View = asked ?: View.entries.firstOrNull { it.name == last } ?: View.LEFT

    /** A tap on a view: only ever called from the tap itself (it is what allows the view request). */
    fun show(context: Context, view: View) {
        val app = context.applicationContext ?: context
        DrivingCameras.load(app)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, view.name).apply()
        opens(view)
        loop(app).show(view, GatedWrites.tap("Cameras page: ${view.label}"))
    }

    /** The page is the driver's and open, before the view is asked for: the turn signal's end may be taking it away just now. */
    internal fun opens(view: View) {
        synchronized(shown) { stateFlow.value = State(view, Phase.OPENING); openFlow.value = true }
        page.opened()
    }

    /** The page is left (Close, Back, Home, reverse): the view is closed. Safe on the main thread. */
    fun leave() {
        synchronized(shown) { openFlow.value = false; stateFlow.value = State() }
        loop?.close()
        TurnCamera.wake()
    }

    /** The driver's tap on Close. A picture that is still up although its view is over gets one more 0, at any speed. */
    fun close() {
        end()
        if (SideCamera.going) Thread({ runCatching { SideCamera.again() } }, "camera-again").apply { isDaemon = true; start() }
    }

    /**
     * Close or Back: the page stays round the car's picture and says that it closes, until that is gone ([gone]); it takes the car
     * a second or two. At once when the car shows nothing of it, and after [CLOSING_MS] whatever it says.
     */
    fun end() {
        SideCamera.byHand()
        val was = state.value
        if (!openFlow.value || SideCamera.left(if (was.signal) SideCamera.By.SIGNAL else SideCamera.By.PAGE) == null) { leave(); return }
        loop?.close()
        val s = State(was.view, Phase.CLOSING, leftOver = true)
        synchronized(shown) { stateFlow.value = s; openFlow.value = true }
        page.unless(CLOSING_MS) { stateFlow.value !== s }
        TurnCamera.wake()
    }
    /** Longer than all the tries to end a picture that stays ([SideCamera.HAND_TRIES]): by then that is what the page says. */
    internal const val CLOSING_MS = SideCamera.HAND_STILL_MS + 2_000L

    /** Driftwood's own Back: closes the page if it is on the screen; false: Back is for something else. */
    fun back(): Boolean = (openFlow.value && page.shown).also { if (it) end() }

    /** Whether the page is open on [view]: a second tap on its shortcut closes it. */
    fun shows(view: View): Boolean = synchronized(shown) { openFlow.value && stateFlow.value.let { it.view == view && it.phase != Phase.OFF && it.phase != Phase.CLOSING } }
    /** Whether the driver opened the page. */
    val byHand: Boolean get() = synchronized(shown) { openFlow.value && stateFlow.value.let { !it.signal && !it.leftOver } }
    /** Whether the page is open as the turn signal opened it. */
    val bySignal: Boolean get() = synchronized(shown) { openFlow.value && stateFlow.value.signal }

    /** The turn signal's view is up: the page round it, over whatever Driftwood shows, also over what is left of the last one. Nothing when the driver has the page open. */
    internal fun openBySignal(view: View) {
        synchronized(shown) {
            if (openFlow.value && !stateFlow.value.leftOver) return
            stateFlow.value = State(view, Phase.SHOWN, signal = true)
            openFlow.value = true
        }
        page.opened()
    }

    /** The turn signal's view is over; a page the driver has taken over stays. */
    internal fun leaveSignal(): Unit = synchronized(shown) {
        if (stateFlow.value.signal) { stateFlow.value = State(); openFlow.value = false }
    }

    /**
     * The same, but the page says [words] first and goes by itself. Not before the car's picture is gone ([gone]): until then
     * they would stand under it. It is nobody's page any more, so the next signal may open its own.
     */
    internal fun leaveSignal(words: String) {
        val s = State(phase = Phase.CLOSING, leftOver = true, after = words)
        synchronized(shown) { if (!openFlow.value || !stateFlow.value.signal) return; stateFlow.value = s }
        // (asked only now: a picture that went before the page waited for it tells nobody any more)
        if (SideCamera.left(SideCamera.By.SIGNAL) == null) gone() else page.unless(LivePage.READ_MS) { stateFlow.value != s }
    }

    /** The car no longer sends the view ([SideCamera.onGone]): the page says what it waited to say. */
    internal fun gone(): Unit = synchronized(shown) {
        val s = stateFlow.value.takeIf { openFlow.value } ?: return@synchronized
        if (s.after != null) say(State(note = s.after, passing = true, leftOver = true))
        // closed by hand: the page has waited for just that
        else if (s.leftOver && s.phase == Phase.CLOSING && s.view != null) { stateFlow.value = State(); openFlow.value = false }
    }

    /**
     * What the car may still show of a view whose page is gone ([SideCamera.onLeft]; null: nothing any more). The page comes
     * back for it, says why, and goes with it; closed by hand it stays away. A page that is open says it itself ([LiveLoop]),
     * but one that is only passing makes room: its words come back once the picture is gone. Never over the car's rear camera.
     */
    internal fun left(l: SideCamera.Left?) {
        synchronized(shown) {
            val s = stateFlow.value
            if (l == null) {
                if (!s.leftOver || s.phase != Phase.CLOSING) return
                if (s.after != null) gone()
                // the car took the 0 at last, but its picture is up for a moment still: [gone] ends it
                else if (s.view != null && SideCamera.going) {
                    val on = State(s.view, Phase.CLOSING, leftOver = true)
                    stateFlow.value = on; page.unless(CLOSING_MS) { stateFlow.value !== on }
                } else { stateFlow.value = State(); openFlow.value = false }
                return
            }
            // A late close reminder must not put the frame back over a warning or the rear camera.
            if (s.goes || (openFlow.value && !s.leftOver && !s.passing) || org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)) return
            stateFlow.value = State(s.view.takeIf { s.leftOver }, Phase.CLOSING, note = l.words, leftOver = true, after = (s.after ?: s.note.takeIf { s.passing }).takeIf { openFlow.value })
            openFlow.value = true
        }
        page.opened()
    }

    /** Whether to offer the cameras at all: this car has a bridge. Blocking. */
    fun offered(context: Context): Boolean = offered(BridgeSetup.installed(context), BridgeSetup::bridgeUp)

    /** Pure: any bridge will do, installed or answering, whatever its version. */
    internal fun offered(installed: Boolean, answers: () -> Boolean): Boolean = installed || answers()

    /** Whether the car's screen stands upright now. */
    @Suppress("DEPRECATION")
    internal fun upright(context: Context): Boolean = runCatching {
        val p = android.graphics.Point()
        context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(p)
        CameraPlace.upright(p.x, p.y)
    }.getOrDefault(true)

    /** The real car. */
    private class CarIo(private val app: Context) : LiveSession.Io {
        override fun now() = SystemClock.elapsedRealtime()
        override fun bridgeUp() = BridgeSetup.bridgeUp()
        override fun bridgeInstalled() = BridgeSetup.installed(app)
        override fun startBridge() = BridgeSetup.ensureStarted(app)
        override fun tapReason(token: GatedWrites.Token) = GatedWrites.tokenReason(token, GatedWrites.now())
        override fun look() = GatedWrites.readCamera()
        override fun upright() = upright(app)
        override fun inCall() = runCatching { org.oceanlive.nova.voice.MicMute.inCallNow(app) }.getOrDefault(false)
        override fun showing(): SideCamera.Side? { SideCamera.takeOver(); return SideCamera.showing.takeIf { SideCamera.by == SideCamera.By.PAGE } }
        override fun openSide(side: SideCamera.Side, token: GatedWrites.Token) = SideCamera.openLive(app, side, token)
        override fun closeSide(why: String) = SideCamera.close(SideCamera.By.PAGE, why)
        // (the turn signal's too, once it stays: the driver tapped a camera over it)
        override fun left() = SideCamera.left(SideCamera.By.PAGE) ?: SideCamera.stuck(SideCamera.By.SIGNAL)
        override fun again() = SideCamera.again()
        override fun ended() = DrivingCameras.ended
        override fun shut() = DrivingCameras.shut.value
        override fun log(line: String) { runCatching { DriveLog.add(line) } }
    }
}

/**
 * Whether the page is on a screen. It can move between Driftwood and its floating window (Park to Drive), and for a
 * moment be on neither; longer than that and it was left without a word (another app, the screen off): [gone].
 */
class LivePage(private val later: (Long, () -> Unit) -> Unit, private val gone: () -> Unit) {
    private val lock = Any()
    private var on: Any? = null
    private var turn = 0

    /** Driftwood shows it now. */
    val shown: Boolean get() = synchronized(lock) { on != null }

    fun opened() { synchronized(lock) { turn++ }; check(OPEN_MS) }      // (an earlier leaving no longer counts)
    /** The page goes in [ms], [unless] something else is on it then. */
    fun unless(ms: Long, unless: () -> Boolean) = later(ms) { if (!unless()) gone() }
    fun on(p: Any) = synchronized(lock) { on = p; turn++; Unit }
    fun off(p: Any) { if (synchronized(lock) { (on === p).also { if (it) { on = null; turn++ } } }) check(MOVE_MS) }

    private fun check(ms: Long) {
        val mine = synchronized(lock) { turn }
        later(ms) { if (synchronized(lock) { on == null && turn == mine }) gone() }
    }

    companion object {
        /** From one of Driftwood's windows to the other. */
        const val MOVE_MS = 3_000L
        /** From the tap until Driftwood is on the screen. */
        const val OPEN_MS = 8_000L
        /** To read why the view closed, before the page goes by itself. */
        const val READ_MS = 5_000L
    }
}

/**
 * Runs the page: what is wanted ([show], [close]; both return at once) and one worker thread that does it, looks at the car
 * every [LiveSession.LOOK_MS] and closes the view when it is over. [SideCamera] watches the gear and the speed on a thread
 * of its own as well, so a view is closed also while this one waits for an answer.
 */
internal class LiveLoop(private val io: LiveSession.Io, private val say: (LiveCamera.State) -> Unit) {
    private class Want(val view: LiveCamera.View, val token: GatedWrites.Token)
    private val lock = Object()
    private var want: Want? = null
    private var worker: Thread? = null

    val idle: Boolean get() = synchronized(lock) { worker == null }

    fun show(view: LiveCamera.View, token: GatedWrites.Token) = synchronized(lock) {
        want = Want(view, token)
        say(LiveCamera.State(view, LiveCamera.Phase.OPENING))
        if (worker == null) worker = Thread(::work, "live-camera").apply { isDaemon = true; start() }
        lock.notifyAll()
    }

    /** (says nothing when nothing was wanted: the turn signal may have the page) */
    fun close() = synchronized(lock) { if (want != null) { want = null; say(LiveCamera.State()) }; lock.notifyAll() }

    private fun work() {
        val session = LiveSession(io)
        var at: Want? = null
        while (true) {
            val w = synchronized(lock) { want }
            if (w == null) {
                runCatching { io.closeSide("the page was left") }
                if (synchronized(lock) { (want == null).also { if (it) worker = null } }) return
                continue
            }
            val tell = { s: LiveCamera.State -> synchronized(lock) { if (want === w) say(s) } }
            val end = try {
                if (w === at) session.look(tell) else { at = w; session.begin(w.view, w.token, tell) { synchronized(lock) { want === w } } }
            } catch (e: Throwable) {
                runCatching { io.log("camera: ${e.javaClass.simpleName}: ${e.message}") }
                LiveCamera.State(w.view, note = "The camera stopped (${e.javaClass.simpleName}).")
            }
            if (end != null && !end.goes) over(w, end)
            // reverse, or a warning: the page hears of it first; the view is closed right behind it (above)
            else synchronized(lock) { if (want === w) { if (end != null) { want = null; say(end) } else lock.wait(LiveSession.LOOK_MS) } }
        }
    }

    /** It ended. How is said only once the car's picture is gone: until then the words would stand under it, and not be true. */
    private fun over(w: Want, end: LiveCamera.State) {
        if (io.left() != null) {
            synchronized(lock) { if (want === w) say(LiveCamera.State(phase = LiveCamera.Phase.CLOSING)) }
            runCatching { io.closeSide(end.note ?: "it ended") }
        }
        var looks = 0
        synchronized(lock) {
            while (want === w) {
                val left = io.left()
                if (left == null) { want = null; say(end); return }
                if (++looks > LiveSession.QUIET_LOOKS && left.words != null) say(LiveCamera.State(phase = LiveCamera.Phase.CLOSING, note = left.words))
                lock.wait(LiveSession.LOOK_MS)
            }
        }
    }
}

/**
 * One view on the Cameras page, with the car behind [Io] so its order and its rules are testable: [begin] once, then
 * [look] every [LOOK_MS]. Each returns null while it goes on, or the state it ended in.
 */
internal class LiveSession(private val io: Io) {
    interface Io {
        fun now(): Long
        fun bridgeUp(): Boolean
        fun bridgeInstalled(): Boolean
        /** Starts the bridge and waits for it (up to 25 s). */
        fun startBridge(): Boolean
        /** Why this tap doesn't count (any more), or null. */
        fun tapReason(token: GatedWrites.Token): String?
        /** The gear, the speed, and which view the car sends ([GatedWrites.readCamera]). */
        fun look(): Pair<GatedWrites.Readings, Int?>
        fun upright(): Boolean
        fun inCall(): Boolean
        /** The side Driftwood has open, the page's from now on. */
        fun showing(): SideCamera.Side?
        /** Null: asked for. */
        fun openSide(side: SideCamera.Side, token: GatedWrites.Token): String?
        fun closeSide(why: String)
        /** What the car may still show of the page's view; [SideCamera.Left.OWED] as long as it is open. */
        fun left(): SideCamera.Left?
        /** The car may still be sending a view that is over: one more 0 for it. */
        fun again() {}
        /** Why the view that was asked for had to end at speed, or null; and why "Side cameras while driving" went off by itself. */
        fun ended(): DriveGuard.End? = null
        fun shut(): String? = null
        fun log(line: String)
        fun sleep(ms: Long) = Thread.sleep(ms)
    }

    private var view = LiveCamera.View.LEFT
    private var askedAt = 0L
    /** When the car last said that it sends the side asked for (0: not yet). */
    private var sentAt = 0L
    private var badLooks = 0
    private var looks = 0
    private var call = false
    private var said: String? = null

    fun begin(view: LiveCamera.View, token: GatedWrites.Token, say: (LiveCamera.State) -> Unit, wanted: () -> Boolean): LiveCamera.State? {
        this.view = view; sentAt = 0; badLooks = 0; looks = 0; said = null
        val had = io.showing()
        if (!io.upright()) return ended(TURNED)
        if (!io.bridgeUp()) {
            if (!io.bridgeInstalled()) return ended(NO_BRIDGE)
            say(LiveCamera.State(view, LiveCamera.Phase.OPENING, "Starting the car data bridge…"))
            if (!io.startBridge()) return ended(BRIDGE_DOWN)
            // that can take longer than a tap counts
            if (io.tapReason(token) != null) return ended("The bridge is ready now. Tap a camera.")
            if (!wanted()) return null
        }
        val (r, sent) = io.look()
        GatedWrites.liveReason(r, opening = true)?.let { if (!GatedWrites.inReverse(r)) io.again(); return refused(it, OPENING, r.fast) }
        // up already: the turn signal opened it, or the same camera was tapped again. While driving also on its way: no second request
        if (had == view.side && (sent == view.side.value || GatedWrites.atSpeed(r))) { askedAt = io.now(); return look(say, r to sent) }
        if (!wanted()) return null
        // the same view again: the car would see no change in what is asked for without a 0 in between
        if (had == view.side) { io.closeSide("asked for again"); io.sleep(AGAIN_MS); if (!wanted()) return null }
        io.openSide(view.side, token)?.let { if (!it.endsWith(GatedWrites.LIVE_REVERSE)) io.again(); return refused(it, OPENING, r.fast) }
        askedAt = io.now()
        say(LiveCamera.State(view, LiveCamera.Phase.ASKED))
        return null
    }

    /** One look. Reverse ends it at once; anything else only when it is still so at the next look. */
    fun look(say: (LiveCamera.State) -> Unit, seen: Pair<GatedWrites.Readings, Int?> = io.look()): LiveCamera.State? {
        val (r, sent) = seen
        if (GatedWrites.inReverse(r)) return refused(GatedWrites.LIVE_REVERSE, CLOSING, r.fast)
        if (!io.upright()) return ended(TURNED)
        io.ended()?.let { e -> return if (e.page == null) LiveCamera.State(view, warned = true) else ended(e.page).copy(passing = true) }
        val why = GatedWrites.liveReason(r, opening = false)
        badLooks = if (why == null) 0 else badLooks + 1
        if (why != null && badLooks >= SideCamera.CLOSE_LOOKS) return refused(why, CLOSING, r.fast).copy(passing = true)
        // closed by its own watch, which reads the speed at other moments: say so when a tap wouldn't open it now either
        if (io.showing() != view.side) return GatedWrites.liveReason(r, opening = true)?.let { refused(it, CLOSING, r.fast).copy(passing = true) } ?: ended(VIEW_CLOSED)
        val now = io.now()
        if (sent == view.side.value) sentAt = now
        if (looks++ % CALL_LOOKS == 0) call = io.inCall()
        val other = SideCamera.Side.entries.firstOrNull { it != view.side && it.value == sent }
        val s = when {
            sent == view.side.value -> LiveCamera.State(view, LiveCamera.Phase.SHOWN, if (call) IN_CALL else null)
            other != null && now - askedAt > SWITCH_MS -> LiveCamera.State(view, LiveCamera.Phase.SHOWN, "Careful: the car says this is the ${LiveCamera.View.of(other).label.lowercase()} side", doubt = true)
            now - maxOf(askedAt, sentAt) < PATIENCE_MS -> LiveCamera.State(view, LiveCamera.Phase.ASKED)
            else -> LiveCamera.State(view, LiveCamera.Phase.MISSING)
        }
        if (s.phase != LiveCamera.Phase.ASKED) once("camera: ${view.label.lowercase()}: ${if (s.phase == LiveCamera.Phase.MISSING) "not sent" else "sent"}, the car reports view ${sent ?: "?"}, ${now - askedAt} ms after asking", s)
        say(s)
        return null
    }

    /** One line in the Drive log for each thing the car did with a request. */
    private fun once(line: String, s: LiveCamera.State) { val key = "${s.phase} ${s.doubt}"; if (key != said) { said = key; io.log(line) } }

    private fun ended(note: String) = LiveCamera.State(view, note = note)

    /** A refusal in words ("refused: only …" from the gated writer, or a rule's own reason). [fast]: "Side cameras while driving" counts now. */
    private fun refused(why: String, doing: String, fast: Boolean): LiveCamera.State {
        val w = why.removePrefix("refused: ")
        return when {
            w == GatedWrites.LIVE_REVERSE -> LiveCamera.State(view, note = IN_REVERSE, reverse = true)
            w == GatedWrites.LIVE_TOO_FAST -> ended(if (fast) NOT_FORWARD else io.shut() ?: TOO_FAST)
            w == VhalBridge.NOT_AVAILABLE -> ended(BRIDGE_DOWN)
            else -> ended("$doing: $w.")
        }
    }

    companion object {
        const val LOOK_MS = 300L
        /** The view isn't reported for this long: the page says so. */
        const val PATIENCE_MS = 4_000L
        /** How long the car gets to change from one side to the other before the page warns. */
        const val SWITCH_MS = 2_000L
        /** Between closing a view and asking for the same one again. */
        const val AGAIN_MS = 700L
        /** So many looks after the end nothing is said yet about a picture that is still up: closing takes a moment. */
        const val QUIET_LOOKS = 4
        /** A call is looked for at every so many looks. */
        private const val CALL_LOOKS = 4
        private const val OPENING = "The camera didn't open"
        private const val CLOSING = "The camera closed"
        const val NO_BRIDGE = "The cameras need the car data bridge.\nInstall it in Settings first."
        const val BRIDGE_DOWN = "The car data bridge didn't answer. Try again in a moment."
        const val TOO_FAST = "The cameras are for parking speed.\nThey open below 14 km/h (9 mph)."
        /** With "Side cameras while driving" the speed is no reason, so it can only be the gear. */
        const val NOT_FORWARD = "While you drive, the cameras need a forward gear."
        const val IN_REVERSE = "In reverse the car shows its own rear camera."
        const val TURNED = "The cameras need the upright screen. Turn it upright, then tap a camera."
        const val VIEW_CLOSED = "The car's view was closed. Tap a camera to open it again."
        const val IN_CALL = "You can't hear the call while a camera is open"
    }
}

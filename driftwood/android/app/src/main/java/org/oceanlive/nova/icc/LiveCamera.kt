package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Driftwood's own Cameras page (ui/LiveCameraPage.kt): the car's camera picture, drawn by Driftwood. It is part of
 * Driftwood's own screen, not a screen of its own: out of Park the car covers every app's screens, and Driftwood carries
 * on in its floating window (icc/DriveOverlay.kt). So the page is there in both, and stays up from one to the other.
 *
 * Two things pick the picture. The view request ([SideCamera.openLive]) asks the car's camera system for its left or
 * right view; the bridge's CAM START ([CameraBridge.Type]) picks which of the car's two picture services it reads. The
 * request always goes first: the camera system may make no picture at all until a view is asked for.
 *
 * The rule is [GatedWrites.liveReason]: any gear but reverse, at parking speed. The work is in [LiveLoop] and
 * [LiveSession]; what has to be given back is remembered by [SideCamera] (the view) and [CameraHold] (the camera).
 */
object LiveCamera {
    enum class View(val label: String, val type: CameraBridge.Type, val side: SideCamera.Side?) {
        LEFT("Left", CameraBridge.Type.SURROUND, SideCamera.Side.LEFT),
        /** Whatever the surround system is showing: nothing is asked for. */
        SURROUND("Surround", CameraBridge.Type.SURROUND, null),
        RIGHT("Right", CameraBridge.Type.SURROUND, SideCamera.Side.RIGHT),
        REAR("Rear", CameraBridge.Type.REAR, null),
    }

    enum class Phase { OFF, STARTING, WAITING, LIVE, TESTING }

    /**
     * What the page shows. [doubt]: the picture may be of another side than the button that is lit. [reverse]: it ended
     * because the car went into reverse (the page closes itself). [report]: what the camera test found.
     */
    data class State(val view: View? = null, val phase: Phase = Phase.OFF, val note: String? = null,
                     val width: Int = 0, val height: Int = 0, val doubt: Boolean = false,
                     val reverse: Boolean = false, val report: String? = null)

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> get() = stateFlow

    /** The page's picture area. Both are called off the main thread. */
    interface Screen { fun draw(picture: Bitmap); fun clear() }
    @Volatile var screen: Screen? = null

    /** The page is open; Driftwood draws it wherever it is on the screen. */
    private val openFlow = MutableStateFlow(false)
    val open: StateFlow<Boolean> get() = openFlow
    val page = LivePage(later = { ms, then -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(then, ms) }) { leave() }

    private const val PREFS = "nova"
    private const val KEY_LAST = "liveCameraView"
    private const val KEY_SEEN = "liveCameraBridge"

    @Volatile private var loop: LiveLoop? = null
    private fun loop(app: Context): LiveLoop = loop ?: synchronized(this) {
        loop ?: LiveLoop(CarIo(app)) { stateFlow.value = it; if (it.reverse) openFlow.value = false }.also { loop = it }
    }

    /** A tap on "Cameras", with Driftwood on the screen or on its way: opens the page on the view used last (the first time: left). */
    fun open(context: Context) {
        val app = context.applicationContext ?: context
        val last = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null)
        show(app, View.entries.firstOrNull { it.name == last } ?: View.LEFT)
        openFlow.value = true
        page.opened()
    }

    /** A tap on a view: only ever called from the tap itself (it is what allows the view request). */
    fun show(context: Context, view: View) {
        val app = context.applicationContext ?: context
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST, view.name).apply()
        loop(app).show(view, GatedWrites.tap("Cameras page: ${view.label}"))
    }

    /** A tap on "Camera test" ([LiveSession.test]); its answer is [State.report]. */
    fun test(context: Context) = loop(context.applicationContext ?: context).show(null, GatedWrites.tap("Cameras page: camera test"))

    /** The page is left (Close, Back, Home, reverse): the view is closed and the camera given back. Safe on the main thread. */
    fun leave() { openFlow.value = false; loop?.close() }

    /**
     * Whether to offer the cameras at all: the bridge on this car has them (its app is version 2 or newer, or it once
     * said so). Blocking, and only asks the bridge until it has said yes.
     */
    fun offered(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(KEY_SEEN, false)) return BridgeSetup.installed(context) || BridgeSetup.bridgeUp()
        if (BridgeSetup.installedVersion(context) >= CameraBridge.FIRST_VERSION) return true
        if (!BridgeSetup.bridgeUp() || CameraBridge.status()?.startsWith("OK") != true) return false
        p.edit().putBoolean(KEY_SEEN, true).apply()
        return true
    }

    /** The real car. */
    private class CarIo(private val app: Context) : LiveSession.Io {
        override fun now() = SystemClock.elapsedRealtime()
        override fun bridgeUp() = BridgeSetup.bridgeUp()
        override fun bridgeInstalled() = BridgeSetup.installed(app)
        override fun startBridge() = BridgeSetup.ensureStarted(app)
        override fun bridgeVersion() = CameraBridge.version()?.let { "${it.first} ${it.second}" }
        @Volatile private var hasCameras = false
        override fun cameraProblem(): String? {
            if (hasCameras) return null
            val s = CameraBridge.status() ?: return LiveSession.BRIDGE_DOWN
            hasCameras = s.startsWith("OK") || CameraBridge.version() != null
            return when {
                hasCameras -> null
                // the new bridge app is there, but the old one is still the one running
                BridgeSetup.installedVersion(app) >= CameraBridge.FIRST_VERSION -> LiveSession.BRIDGE_OLD
                else -> CameraBridge.NO_CAMERAS
            }
        }
        override fun tapReason(token: GatedWrites.Token) = GatedWrites.tokenReason(token, GatedWrites.now())
        override fun readings() = GatedWrites.read()
        override fun viewStatus() = GatedWrites.cameraViewStatus()
        override fun openSide(side: SideCamera.Side, token: GatedWrites.Token) = SideCamera.openLive(app, side, token)
        override fun sideShowing() = SideCamera.showing
        override fun closeSide(why: String) = SideCamera.closeLive(why)
        override fun startCamera(type: CameraBridge.Type, still: () -> Boolean): String? {
            CameraHold.load(app)
            return CameraHold.start(type, still)
        }
        override fun probe(still: () -> Boolean): String? { CameraHold.load(app); return CameraHold.probe(still) }
        override fun releaseCamera() = CameraHold.release()
        override fun abortWait() = CameraBridge.abort()
        override fun clear() { screen?.clear() }
        override fun log(line: String) { runCatching { DriveLog.add(line) } }
        override fun frames(mayDraw: () -> Boolean): LiveSession.Frames = object : LiveSession.Frames {
            private val pictures = Pictures()
            private val stream = FrameStream(now = ::now) { data, h -> mayDraw() && pictures.show(data, h) }.also { it.start() }
            override val lastAt get() = stream.lastAt
            override val connected get() = stream.connected
            override val width get() = stream.width
            override val height get() = stream.height
            override val behindMs get() = stream.behindMs
            override fun summary() = stream.summary()
            override fun settle() = stream.settle()
            override fun close() = stream.close()
        }
    }

    /** Decodes into the same bitmap over and over (a new one per picture would keep the head unit collecting garbage). */
    private class Pictures {
        private var reuse: Bitmap? = null
        fun show(data: ByteArray, h: CameraBridge.Header): Boolean {
            val o = BitmapFactory.Options().apply {
                inMutable = true; inSampleSize = 1; inPreferredConfig = Bitmap.Config.RGB_565; inBitmap = reuse
            }
            val b = try { BitmapFactory.decodeByteArray(data, 0, h.len, o) } catch (e: IllegalArgumentException) {
                o.inBitmap = null                               // another size than the last one: a bitmap of its own
                BitmapFactory.decodeByteArray(data, 0, h.len, o)
            } ?: return false
            reuse = b
            screen?.draw(b)
            return true
        }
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

    fun opened() { synchronized(lock) { turn++ }; check(OPEN_MS) }      // (an earlier leaving no longer counts)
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
    }
}

/**
 * Runs the page: what is wanted ([show], [close]; both return at once), one worker thread that does it, and one guard
 * thread that watches the gear and the speed and gives everything back. The guard never waits for the camera, so going
 * into reverse, or closing the page, ends a showing whatever the worker is waiting for: the page hears it first.
 */
internal class LiveLoop(private val io: LiveSession.Io, private val say: (LiveCamera.State) -> Unit) {
    /** [view] null: the camera test. */
    private class Want(val view: LiveCamera.View?, val token: GatedWrites.Token)
    private val lock = Object()
    private var want: Want? = null
    /** What the worker is at. */
    private var current: Want? = null
    private var worker: Thread? = null
    private var guard: Thread? = null
    private val session = LiveSession(io) { s -> synchronized(lock) { if (want != null && want === current) say(s) } }

    val idle: Boolean get() = synchronized(lock) { worker == null }

    fun show(view: LiveCamera.View?, token: GatedWrites.Token) = synchronized(lock) {
        want = Want(view, token)
        say(LiveCamera.State(view, if (view == null) LiveCamera.Phase.TESTING else LiveCamera.Phase.STARTING))
        if (worker == null) worker = Thread(::work, "live-camera").apply { isDaemon = true; start() }
        if (guard == null) guard = Thread(::watch, "live-camera-guard").apply { isDaemon = true; start() }
        lock.notifyAll()
    }

    fun close() = synchronized(lock) { want = null; say(LiveCamera.State()); lock.notifyAll() }

    private fun wanted(w: Want) = synchronized(lock) { want === w }

    /** [w] is over: said first, then showing [n] is given back. */
    private fun finish(w: Want, n: Int, end: LiveCamera.State) {
        synchronized(lock) { if (want !== w) return; want = null; say(end); lock.notifyAll() }
        session.giveBack(n, end.note ?: "done")
    }

    private fun watch() {
        while (true) {
            runCatching {
                val n = session.showing
                val (w, at) = synchronized(lock) {
                    // a view was tapped during the camera test: its wait for the bridge ends (the worker is still at the test)
                    if (want != null && want !== current && current != null && current?.view == null) io.abortWait()
                    want to current
                }
                if (w == null) { if (!session.isOver) session.giveBack(n, "the page was left") }
                // the worker isn't at what is wanted yet: what it is at only ends for reverse
                else session.look()?.let { end -> if (w === at || end.reverse) finish(w, n, end) }
            }
            synchronized(lock) {
                if (worker == null) { guard = null; return }
                if (want != null || session.isOver) runCatching { lock.wait(LiveSession.LOOK_MS) }
            }
        }
    }

    private fun work() {
        while (true) {
            val w = synchronized(lock) { want }
            if (w == null) {
                session.giveBack(session.showing, "the page was left")
                if (synchronized(lock) { current = null; (want == null).also { if (it) { worker = null; lock.notifyAll() } } }) return
                continue
            }
            val end = try {
                if (w === current) session.tick { wanted(w) }
                else {
                    synchronized(lock) { current = w }
                    if (w.view == null) session.test(w.token) { wanted(w) } else session.begin(w.view, w.token) { wanted(w) }
                }
            } catch (e: Throwable) {
                runCatching { io.log("camera: ${e.javaClass.simpleName}: ${e.message}") }
                LiveCamera.State(w.view, note = "The camera stopped (${e.javaClass.simpleName}).")
            }
            if (end != null) finish(w, session.showing, end)
            else synchronized(lock) { if (want === w) lock.wait(LiveSession.TICK_MS) }
        }
    }
}

/**
 * One showing of the Cameras page, with the car behind [Io] so its order and its rules are testable. The worker calls
 * [begin], then [tick] every [TICK_MS] (or [test]); the guard calls [look] every [LOOK_MS]. Each returns null while it
 * goes on, or the state it ended in; whoever gets one calls [giveBack] with the number of the [showing] it was about.
 */
internal class LiveSession(private val io: Io, private val say: (LiveCamera.State) -> Unit) {
    interface Io {
        fun now(): Long
        fun bridgeUp(): Boolean
        fun bridgeInstalled(): Boolean
        /** Starts the bridge and waits for it (up to 25 s). */
        fun startBridge(): Boolean
        fun bridgeVersion(): String?
        /** Why this bridge can't show the cameras, or null. Nothing is asked of the car before this is clear. */
        fun cameraProblem(): String?
        /** Why this tap doesn't count (any more), or null. */
        fun tapReason(token: GatedWrites.Token): String?
        fun readings(): GatedWrites.Readings
        /** What the car's camera system says it shows, or null. */
        fun viewStatus(): Int?
        /** Null: asked for. */
        fun openSide(side: SideCamera.Side, token: GatedWrites.Token): String?
        fun sideShowing(): SideCamera.Side?
        fun closeSide(why: String)
        /** Null: started. May wait for seconds; [releaseCamera] from the other thread ends the wait. Not sent once [still] is false. */
        fun startCamera(type: CameraBridge.Type, still: () -> Boolean): String?
        fun probe(still: () -> Boolean): String?
        /** Gives the camera back, also when no start was ever answered; nothing when none was asked. */
        fun releaseCamera()
        /** Ends a wait of [startCamera] or [probe] for its answer. */
        fun abortWait()
        /** The bridge's pictures, drawn while [mayDraw] says so. */
        fun frames(mayDraw: () -> Boolean): Frames
        fun clear()
        fun log(line: String)
        fun sleep(ms: Long) = Thread.sleep(ms)
    }

    interface Frames : AutoCloseable {
        /** When the newest picture was drawn ([Io.now]'s clock; 0: none yet). */
        val lastAt: Long
        val connected: Boolean
        val width: Int
        val height: Int
        /** How old the newest picture was when it was drawn, or null when its time can't be right. */
        val behindMs: Long?
        fun summary(): String
        /** Waits for a picture that is being drawn. */
        fun settle()
        /** Nothing is drawn after this has returned. */
        override fun close()
    }

    private enum class Guard { NOTHING, LIVE, TEST }

    /** Held while everything is given back: a new [begin] waits for it, so an old giving-back never hits a new view. */
    private val giving = Any()
    private val lock = Any()
    @Volatile private var over = true
    val isOver: Boolean get() = over
    /** Counts the showings: an end that was found for an earlier one never touches a later one. */
    @Volatile var showing = 0
        private set
    @Volatile private var guard = Guard.NOTHING
    @Volatile private var view: LiveCamera.View? = null
    /** The side the car was asked for and is expected to keep. */
    @Volatile private var side: SideCamera.Side? = null
    @Volatile private var carView: Int? = null
    @Volatile private var beganAt = 0L
    /** No picture is drawn while the view is being changed. */
    @Volatile private var hidden = true
    /** The pictures went on through a change of view: they may still be the old side's until the car has said otherwise once. */
    @Volatile private var unsure = false
    private var badLooks = 0
    @Volatile private var type: CameraBridge.Type? = null
    /** The running picture service was started after a view was asked for. */
    private var startedWithView = false
    private var frames: Frames? = null
    @Volatile private var cleared = true
    private var goneSince = 0L
    private var restarts = 0

    // ---- the worker ----

    fun begin(view: LiveCamera.View, token: GatedWrites.Token, wanted: () -> Boolean): LiveCamera.State? {
        ready(view)
        show(LiveCamera.Phase.STARTING, null)
        openable(token)?.let { return it }
        GatedWrites.liveReason(io.readings(), opening = true)?.let { return refused(it, OPENING) }
        guard = Guard.LIVE
        // the view first: the camera system may make no picture until one is asked for
        if (stop(wanted)) return null
        if (view.side != null) {
            io.openSide(view.side, token)?.let { return refused(it, OPENING) }
            side = view.side
        } else io.closeSide("the ${view.label.lowercase()} view was chosen")
        // another picture service, or one that was started before any view was asked for and never made a picture
        val f = synchronized(lock) { frames }
        val again = f == null || (view.side != null && !startedWithView && f.lastAt == 0L)
        if (type != view.type || again) {
            dropFrames()
            type = null; io.releaseCamera()                     // nothing when nothing is held
            if (stop(wanted)) return null
            type = view.type; startedWithView = view.side != null
            io.startCamera(view.type) { !stop(wanted) }?.let { return if (stop(wanted)) null else ended(it) }
            synchronized(lock) { if (over) return null; frames = io.frames(::mayDraw) }
            unsure = false
        } else unsure = view.side != null
        beganAt = io.now(); goneSince = 0; restarts = 0
        hidden = false
        show(LiveCamera.Phase.WAITING, null)
        return null
    }

    /**
     * The check to run in the car, in Park: asks for the left view first (without a view the camera system may make no
     * picture, which would look like a camera that is taken), then has the bridge take one picture of each kind.
     */
    fun test(token: GatedWrites.Token, wanted: () -> Boolean): LiveCamera.State? {
        ready(null)
        dropFrames(); type = null; io.releaseCamera(); io.closeSide("the camera test")
        openable(token)?.let { return it }
        GatedWrites.parkReason(io.readings())?.let { return refused(it, TESTING) }
        guard = Guard.TEST
        val lines = ArrayList<String>()
        lines += "Bridge: ${io.bridgeVersion() ?: "no version"}"
        lines += "Before: the car shows view ${io.viewStatus() ?: "?"}"
        if (stop(wanted)) return null
        val asked = io.openSide(SideCamera.Side.LEFT, token)
        lines += "Left view: ${asked ?: "asked for"}"
        if (asked == null) side = SideCamera.Side.LEFT
        for (i in 0 until 8) { if (stop(wanted)) return null; io.sleep(200) }
        lines += "After: the car shows view ${io.viewStatus() ?: "?"}"
        if (stop(wanted)) return null
        lines += "Picture: ${io.probe { !stop(wanted) } ?: "the bridge didn't answer"}"
        if (stop(wanted)) return null
        io.log("camera test: " + lines.joinToString("; ").replace('\n', ' '))
        return LiveCamera.State(report = lines.joinToString("\n"))
    }

    /** Never asks the bridge anything but, now and then, to start again; so a picture that stops is seen at once. */
    fun tick(wanted: () -> Boolean): LiveCamera.State? {
        val f = synchronized(lock) { frames } ?: return null
        val now = io.now()
        if (f.lastAt > beganAt && now - f.lastAt <= STALE_MS) {
            goneSince = 0; cleared = false
            val doubt = if (otherSide()) otherSideNote() else if (unsure) UNSURE else null
            show(LiveCamera.Phase.LIVE, doubt ?: slowNote(f), f, doubt != null)
            return null
        }
        if (!cleared) { io.clear(); cleared = true }            // it stopped moving: off the screen, not left standing
        show(LiveCamera.Phase.WAITING, if (now - maxOf(beganAt, f.lastAt) > PATIENCE_MS) NO_PICTURE else null, f)
        // the bridge's picture connection went away: ask it to start again, a few times
        if (f.connected) goneSince = 0
        else if (goneSince == 0L) goneSince = now
        else if (now - goneSince > GONE_MS && restarts < MAX_RESTARTS && !stop(wanted)) {
            restarts++; goneSince = 0
            type?.let { t -> io.startCamera(t) { !stop(wanted) } }?.let { return if (stop(wanted)) null else ended(it) }
        }
        return null
    }

    // ---- the guard ----

    /** One look at the gear and the speed. Reverse ends it at once; anything else only when it is still so at the next look. */
    fun look(): LiveCamera.State? {
        val g = guard
        if (g == Guard.NOTHING || over) { badLooks = 0; return null }
        val r = io.readings()
        val reverse = GatedWrites.knownGear(r) == org.oceanlive.nova.link.Gear.R
        val why = if (reverse) GatedWrites.LIVE_REVERSE else if (g == Guard.TEST) GatedWrites.parkReason(r) else GatedWrites.liveReason(r, opening = false)
        badLooks = if (why == null) 0 else badLooks + 1
        if (over || guard != g) return null                     // it ended, or became something else, while the car was read
        if (why != null && (reverse || badLooks >= SideCamera.CLOSE_LOOKS)) { badLooks = 0; return refused(why, if (g == Guard.TEST) TESTING else CLOSING) }
        val s = side ?: return null
        // closed by its own watch, which reads the speed at other moments: say so when a tap wouldn't open it now either
        if (io.sideShowing() != s && side == s) return GatedWrites.liveReason(r, opening = true)?.let { refused(it, CLOSING) } ?: ended(VIEW_CLOSED)
        // (one that can't be read says nothing new)
        io.viewStatus()?.let { v -> if (side == s) { carView = v; if (v == s.value) unsure = false } }
        return null
    }

    // ---- both ----

    /** Gives everything back: the page's picture first, then the camera, then the view. */
    fun giveBack(n: Int, why: String): Unit = synchronized(giving) {
        if (n != showing) return
        val f = synchronized(lock) {
            over = true; guard = Guard.NOTHING; hidden = true; side = null
            frames.also { frames = null }
        }
        f?.let { runCatching { it.close() } }
        runCatching { io.clear() }; cleared = true
        type = null
        runCatching { io.releaseCamera() }                      // always: a start may have gone out and never been answered
        runCatching { io.closeSide(why) }
        f?.let { runCatching { io.log("camera: ${view?.label?.lowercase()}: ${it.summary()}; $why") } }
    }

    private fun ready(v: LiveCamera.View?) = synchronized(giving) {
        val f = synchronized(lock) {
            showing++; over = false; hidden = true; side = null; carView = null; unsure = false; view = v
            if (guard == Guard.TEST) guard = Guard.NOTHING
            frames
        }
        // the last view's picture never stands under this one's name, not even one that is just being drawn
        f?.settle()
        io.clear(); cleared = true
    }

    private fun stop(wanted: () -> Boolean) = over || !wanted()

    private fun dropFrames() { synchronized(lock) { frames.also { frames = null } }?.let { runCatching { it.close() } } }

    private fun openable(token: GatedWrites.Token): LiveCamera.State? {
        val started = !io.bridgeUp()
        if (started) {
            if (!io.bridgeInstalled()) return ended(NO_BRIDGE)
            show(if (view == null) LiveCamera.Phase.TESTING else LiveCamera.Phase.STARTING, "Starting the car data bridge…")
            if (!io.startBridge()) return ended(BRIDGE_DOWN)
        }
        io.cameraProblem()?.let { return ended(it) }
        // starting the bridge can take longer than a tap counts
        return io.tapReason(token)?.let { ended(if (started) "The bridge is ready now. Tap a camera." else "Tap a camera") }
    }

    /** Whether a picture that arrives now may be drawn: never the old side's under the new side's name while the car changes over. */
    private fun mayDraw(): Boolean = !over && !hidden &&
        (io.now() - beganAt > SWITCH_MS || !(otherSide() || unsure))

    /** The car says it is showing the opposite side of the one asked for. */
    private fun otherSide(): Boolean = side.let { s -> s != null && SideCamera.Side.entries.any { it != s && it.value == carView } }
    private fun otherSideNote() = "Careful: the car says this is the ${if (side == SideCamera.Side.LEFT) "right" else "left"} side"
    private fun slowNote(f: Frames): String? = (f.behindMs ?: 0).takeIf { it > SLOW_MS }?.let { "The picture is ${it / 1000}.${it % 1000 / 100} seconds behind" }

    private fun show(p: LiveCamera.Phase, note: String?, f: Frames? = null, doubt: Boolean = false) {
        if (!over) say(LiveCamera.State(view, p, note, f?.width ?: 0, f?.height ?: 0, doubt))
    }

    private fun ended(note: String) = LiveCamera.State(view, note = note)

    /** A refusal in words ("refused: only …" from the gated writer, or a rule's own reason). */
    private fun refused(why: String, doing: String): LiveCamera.State {
        val w = why.removePrefix("refused: ")
        return when {
            w == GatedWrites.LIVE_REVERSE -> LiveCamera.State(view, note = IN_REVERSE, reverse = true)
            w == GatedWrites.LIVE_TOO_FAST -> ended(TOO_FAST)
            w == VhalBridge.NOT_AVAILABLE -> ended(BRIDGE_DOWN)
            else -> ended("$doing: $w.")
        }
    }

    companion object {
        const val TICK_MS = 200L
        const val LOOK_MS = 300L
        /** No new picture for this long: it is taken off the screen. */
        const val STALE_MS = 1_000L
        /** No picture for this long: the page says what may be wrong. */
        const val PATIENCE_MS = 6_000L
        /** How long the car gets to change views before its pictures are shown anyway, with a warning. */
        const val SWITCH_MS = 2_000L
        const val SLOW_MS = 500L
        const val GONE_MS = 3_000L
        const val MAX_RESTARTS = 3
        private const val OPENING = "The camera didn't open"
        private const val CLOSING = "The camera closed"
        private const val TESTING = "The camera test is for Park"
        const val NO_BRIDGE = "The cameras need the car data bridge. Install it in Settings first."
        const val BRIDGE_DOWN = "The car data bridge didn't answer. Try again in a moment."
        const val BRIDGE_OLD = "The new car data bridge is installed, but the old one is still running. It changes over when the car's screen restarts."
        const val TOO_FAST = "The cameras work at parking speed: they open below 14 km/h (9 mph) and close above 16 km/h (10 mph)."
        const val IN_REVERSE = "In reverse the car shows its own rear camera."
        const val NO_PICTURE = "No picture from the car yet. Try another view."
        const val UNSURE = "Careful: the car hasn't said which side this is"
        const val VIEW_CLOSED = "The car's view was closed. Tap a camera to open it again."
    }
}

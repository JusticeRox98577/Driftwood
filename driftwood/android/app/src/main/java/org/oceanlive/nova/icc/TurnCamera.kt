package org.oceanlive.nova.icc

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.SideCamera.Side

/**
 * Settings, "Side camera with the turn signal": signalling to one side at parking speed opens that side's camera view on
 * the Cameras page (icc/LiveCamera.kt), over whatever Driftwood shows. Off until the owner switches it on. A parking aid,
 * not a blind-spot camera. When it opens and closes is [TurnRule]; every request goes through [GatedWrites.cameraTurn],
 * which asks the car again, and [SideCamera] remembers what is open. Everything is read from the car, nothing but the
 * view request is sent. While driving too only with "Side cameras while driving" (icc/DrivingCameras.kt).
 */
object TurnCamera {
    /**
     * Whether it was seen to work in a car, the reverse checks included, with Fisker's launcher as that car has it
     * (docs/vhal-confirmed.md, "Side camera with the turn signal"). false: only in the owner's build.
     */
    const val CONFIRMED = false
    val offeredHere: Boolean get() = CONFIRMED || OwnerPreview.untriedCommands
    const val TITLE = "Side camera with the turn signal"

    private const val PREFS = "nova"
    private const val KEY = "turnCamera"

    private val lock = Object()
    private var flow: MutableStateFlow<Boolean>? = null
    private var thread: Thread? = null
    private var poked = false
    private var again = false

    private fun saved(c: Context): MutableStateFlow<Boolean> = synchronized(lock) {
        flow ?: MutableStateFlow(offeredHere && runCatching { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false) }.getOrDefault(false)).also { flow = it }
    }
    /** The switch. */
    fun on(c: Context): StateFlow<Boolean> = saved(c)

    private val lastFlow = MutableStateFlow<String?>(null)
    /** What the last signal did, for Settings; null: none since Driftwood started. */
    val last: StateFlow<String?> get() = lastFlow

    fun set(c: Context, on: Boolean) {
        val app = c.applicationContext ?: c
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        saved(app).value = on && offeredHere
        if (on) { synchronized(lock) { again = true }; start(app) }
        wake()
    }

    /** NovaService (ICC), and the switch. Nothing is read while it is off. */
    fun start(c: Context) {
        val app = c.applicationContext ?: c
        DrivingCameras.load(app)
        synchronized(lock) {
            if (!saved(app).value || thread != null) return
            thread = Thread({ run(app) }, "turn-camera").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }
        }
    }

    /** Looks again now: the page was left, or the switch turned off. */
    internal fun wake() = synchronized(lock) { poked = true; lock.notifyAll() }

    private fun run(app: Context) {
        val turns = Turns(CarIo(app))
        while (true) {
            if (synchronized(lock) { (!saved(app).value).also { if (it) thread = null } }) { turns.stop("switched off"); return }
            if (synchronized(lock) { again.also { again = false } }) turns.again()
            val wait = runCatching { turns.tick() }.getOrElse { runCatching { turns.stop("${it.javaClass.simpleName}: ${it.message}") }; TurnRule.IDLE_MS }
            synchronized(lock) { if (!poked) lock.wait(wait); poked = false }
        }
    }

    /** One tick at a time: reads, asks the rule, does what it says. The car is behind [Io]. */
    internal class Turns(private val io: Io) {
        interface Io {
            fun now(): Long
            /** As [now], but it goes on while the head unit sleeps. */
            fun clock(): Long
            /** The car is in use: its screens are on. */
            fun carOn(): Boolean
            fun bridgeUp(): Boolean
            fun read(): Pair<GatedWrites.Readings, List<Int?>>
            /** Driftwood is what the driver sees, on the upright screen. */
            fun onScreen(): Boolean
            fun inCall(): Boolean
            fun byHand(): Boolean
            fun pageUp(): Boolean
            fun ask(s: GatedWrites.Signal): String?
            /** Whether the open view is the turn signal's. */
            fun mine(): Boolean
            /** Why the turn signal's last view is still up although it is over, or null. */
            fun stuck(): SideCamera.Left?
            fun show(side: Side)
            fun hide()
            /** The view is over, and the page says [words] for a moment before it goes, as soon as the car's picture is gone. */
            fun says(words: String) = hide()
            fun close(why: String)
            /** Why the view that was asked for had to end at speed, or null. */
            fun ended(): DriveGuard.End? = null
            /** No view is up: what "Side cameras while driving" wants to know then. [signals]: a signal is on. */
            fun quiet(r: GatedWrites.Readings, signals: Boolean) {}
            /** [line] for Settings, [log] for the Drive log. */
            fun say(line: String, log: String)
        }

        private val rule = TurnRule()
        private var lastClock: Long? = null

        /** Returns how long until the next one. */
        fun tick(): Long {
            val clock = io.clock()
            if (lastClock.let { it != null && clock - it >= TurnRule.PARKED_MS }) rule.again()
            lastClock = clock
            rule.stuck(io.stuck()); tell()
            if (!io.carOn()) { stop("the screen is off"); rule.again(); return TurnRule.IDLE_MS }
            if (!io.bridgeUp()) { stop("the car data bridge doesn't answer"); return TurnRule.NO_BRIDGE_MS }
            val began = io.now()
            val (r, v) = io.read()
            val at = io.now()
            val look = TurnRule.Look(at, at - began, r, left = v[0], right = v[1], hazard = v[2], view = GatedWrites.viewSent(v[3], v[4]),
                offersLeft = v[5], offersRight = v[6], screen = io.onScreen(), mine = io.mine(), byHand = io.byHand(), page = io.pageUp(),
                call = io::inCall, ended = io.ended())
            when (val a = rule.step(look)) {
                null -> {}
                is TurnRule.Act.Open -> {
                    val err = io.ask(GatedWrites.signal(a.side, a.lampAt))
                    rule.asked(a.side, io.now(), err, io.mine())
                }
                is TurnRule.Act.Show -> io.show(a.side)
                is TurnRule.Act.Close -> { if (a.page != null) io.says(a.page) else io.hide(); io.close(a.why) }
            }
            if (!rule.busy) io.quiet(r, rule.signals)
            tell()
            return if (rule.near(look)) TurnRule.LOOK_MS else TurnRule.IDLE_MS
        }
        private fun tell() { rule.news()?.let { io.say(it.line, it.log) } }

        /** Switched on: views the car didn't send before don't count any more. */
        fun again() = rule.again()

        /** Lets go of everything; [SideCamera] closes the view as soon as it can. */
        fun stop(why: String) { rule.lost(why, io.pageUp() || io.byHand()); io.hide(); io.close(why); tell() }
    }

    /** What is read with every look, in the order [Turns.tick] takes it. */
    internal val PROPS = listOf("FISKER_BUS1_BCM_LETRUNLAMPOUTPCMD", "FISKER_BUS1_BCM_RITRUNLAMPOUTPCMD", "FISKER_BUS1_BCM_DANGERALRMLAMPSWTSTS",
        GatedWrites.VIEW_SHOWN, GatedWrites.VIEW_STATUS, "FISKER_BUS2_ADASDC_SVS_LEFTFLNK3DBTTNSHW", "FISKER_BUS2_ADASDC_SVS_RIGHTFLNK3DBTTNSHW")

    private class CarIo(private val app: Context) : Turns.Io {
        override fun now() = GatedWrites.now()
        override fun clock() = android.os.SystemClock.elapsedRealtime()
        override fun carOn() = CarButtonsRunner.carOn(app)
        override fun bridgeUp() = BridgeSetup.bridgeUp()
        override fun read() = GatedWrites.readWith(PROPS)
        override fun onScreen() = (DriveOverlay.showing || org.oceanlive.nova.update.NovaFront.activityResumed) &&
            !BackButtonService.coastUp.value && LiveCamera.upright(app)
        override fun inCall() = runCatching { org.oceanlive.nova.voice.MicMute.inCallNow(app) }.getOrDefault(true)
        override fun byHand() = LiveCamera.byHand
        override fun pageUp() = LiveCamera.bySignal
        override fun ask(s: GatedWrites.Signal) = SideCamera.openTurn(app, s)
        override fun mine() = SideCamera.by == SideCamera.By.SIGNAL
        override fun stuck() = SideCamera.stuck(SideCamera.By.SIGNAL)
        override fun show(side: Side) = LiveCamera.openBySignal(LiveCamera.View.of(side))
        override fun hide() = LiveCamera.leaveSignal()
        override fun says(words: String) = LiveCamera.leaveSignal(words)
        override fun close(why: String) = SideCamera.close(SideCamera.By.SIGNAL, why)
        override fun ended() = DrivingCameras.ended
        override fun quiet(r: GatedWrites.Readings, signals: Boolean) = DrivingCameras.quiet(r, signals)
        override fun say(line: String, log: String) { lastFlow.value = line; runCatching { DriveLog.add("turn signal: $log") } }
    }
}

/**
 * When the turn signal opens and closes a side camera; without Android and without the car, so each of its gates is tested
 * (TurnCameraTest). [step] gets one look at the car and says what to do, null: nothing.
 *
 * It opens only when all of this is known and so: one side's lamp flashes and the other stays dark, no hazard lights, a
 * forward gear, below 14 km/h for [SLOW_FOR_MS], the car sends no view and offers this one, Driftwood is on the screen and
 * the driver hasn't opened the cameras, no phone call, and every reading has been there for [GOOD_FOR_MS]. It closes above
 * 16 km/h, [HOLD_MS] after the lamp was last lit, and as soon as anything else of this no longer holds. A view the driver
 * closed stays closed until the next signal, and so does one the car doesn't send ([done]). After [MAX_FAILS] of those nothing is
 * asked for until the car was parked and its screens went off, or the switch was turned off and on ([again]).
 *
 * With "Side cameras while driving" ([GatedWrites.Readings.fast]) the speed is no reason any more, in either direction; what
 * ends a view at speed then is [DriveGuard]'s, and comes in as [Look.ended].
 */
internal class TurnRule {
    /** One look at the car; null: not read. [took]: how long reading took. [mine]: the open view is the turn signal's; [page]: so is the page. */
    class Look(val at: Long, val took: Long, val r: GatedWrites.Readings, val left: Int?, val right: Int?, val hazard: Int?, val view: Int?,
               val offersLeft: Int?, val offersRight: Int?, val screen: Boolean, val mine: Boolean, val byHand: Boolean, val page: Boolean,
               val call: () -> Boolean, val ended: DriveGuard.End? = null)

    sealed interface Act {
        data class Open(val side: Side, val lampAt: Long) : Act
        /** The car sends the view: the page round it. */
        data class Show(val side: Side) : Act
        /** [page]: what the page says about it before it goes; null: it goes at once. */
        data class Close(val why: String, val page: String? = null) : Act
    }

    /** The view that was asked for, until it is closed. */
    private class Own(val side: Side, val askedAt: Long, var lampAt: Long) { var shown = false; var handAt: Long? = null }
    private var own: Own? = null

    // ---- the signal now ----
    private var side: Side? = null
    /** Its lamp was seen lit first, and last. */
    private var since = 0L
    private var lampAt = 0L
    /**
     * Nothing opens for this side (any more), until its signal is really over: looks close together that all saw its lamp dark for
     * [ENDED_MS] ([darkAt]: since when), or a signal to the other side. A look that is missing ends no signal.
     */
    private var done: Side? = null
    private var darkAt: Long? = null
    private var hazardAt: Long? = null

    // ---- the car ----
    private var lastAt: Long? = null
    private var goodSince: Long? = null
    private var slowSince: Long? = null
    private var closedAt: Long? = null
    private val opened = ArrayDeque<Long>()
    private var fails = 0

    data class Said(val line: String, val log: String)
    private var said: Said? = null
    private var told: Said? = null
    /** The side it was about. */
    private var about: Side? = null
    /** What there is to say since the last call: what a signal did, or why it did nothing. */
    fun news(): Said? = said?.takeIf { it != told }?.also { told = it }

    /** Views the car didn't send so far no longer count. */
    fun again() { fails = 0 }

    private var stuck: SideCamera.Left? = null
    /** The last view is still up ([l]), or at last it isn't. */
    fun stuck(l: SideCamera.Left?) {
        if (l == stuck) return
        stuck = l
        if (own == null) about?.let { say(it, l?.line ?: "closed") }
    }

    /** The bridge is gone, the screen is off or it was switched off: nothing is known any more. [page]: the page is still open. */
    fun lost(why: String, page: Boolean) {
        own?.let { o -> if (o.shown && !page) done = o.side; closedAt = lastAt; say(o.side, "ended, $why") }
        own = null; forget()
    }
    private fun forget() { side = null; goodSince = null; slowSince = null; hazardAt = null; lastAt = null }

    fun step(l: Look): Act? {
        val at = l.at
        val gap = lastAt?.let { at - it }
        if (gap != null && gap > GAP_MS) forget()                          // it slept, or was held up
        lastAt = at
        val good = l.took <= STALE_MS && !l.r.demo && l.left != null && l.right != null && l.hazard != null && l.view != null &&
            l.r.gearSig != null && l.r.gearSigValid == GatedWrites.VALID && l.r.speedValid == GatedWrites.VALID && l.r.speedKmh?.isFinite() == true
        if (!good) goodSince = null else if (goodSince == null) goodSince = at
        if (!good || GatedWrites.tooFast(l.r, opening = true)) slowSince = null else if (slowSince == null) slowSince = at
        ended(l, gap); lamps(l)
        if (l.byHand && side != null) done = side
        return own?.let { keep(it, l, good) } ?: if (own == null) open(l, good) else null
    }

    /** Whether the signal that nothing opens for is over. [gap]: since the look before; between two far apart the lamp may have flashed. */
    private fun ended(l: Look, gap: Long?) {
        val lamp = if ((done ?: return) == Side.LEFT) l.left else l.right
        if (lamp != 0 || l.took > STALE_MS) { darkAt = null; return }
        val from = darkAt?.takeIf { gap != null && gap <= NEAR_LOOKS_MS } ?: l.at
        darkAt = from
        if (l.at - from >= ENDED_MS) { done = null; darkAt = null }
    }

    /** Which side is signalled to. The lamps flash, so one dark look ends nothing; both of them, or the switch, are the hazard lights. */
    private fun lamps(l: Look) {
        val left = l.left != null && l.left != 0; val right = l.right != null && l.right != 0
        if (side != null && l.at - lampAt > ENDED_MS) side = null
        if (left && right || (l.hazard ?: 0) != 0) { hazardAt = l.at; side = null; return }
        val lit = if (left) Side.LEFT else if (right) Side.RIGHT else return
        if (lit != side) { side = lit; since = l.at }
        if (lit != done && l.at - since >= CONFIRM_MS) done = null         // the other side
        lampAt = l.at
        own?.let { if (it.side == lit) it.lampAt = l.at }
    }

    /** The view is open: null keeps it. */
    private fun keep(o: Own, l: Look, good: Boolean): Act? {
        val at = l.at
        val rule = GatedWrites.turnReason(l.r, opening = false)
        // whatever else ends it in the same look, the driver closed it (reverse takes the page away too)
        if (o.shown && !l.page && !l.byHand && rule != GatedWrites.LIVE_REVERSE) done = o.side
        l.ended?.takeIf { rule != GatedWrites.LIVE_REVERSE }?.let { e -> done = o.side; return over(o, e.line, e.log, e.page) }
        // a tap made it the driver's own, or its other watch closed it
        if (!l.mine) return over(o, if (l.byHand) DRIVERS else "too fast, or not in a forward gear")
        var log: String? = null
        val why = when {
            rule == GatedWrites.LIVE_REVERSE -> "the car is in reverse"
            !good -> "the car didn't say everything Driftwood needs".also { log = "a reading is missing (${missing(l)})" }
            rule == GatedWrites.LIVE_TOO_FAST -> "faster than 16 km/h (10 mph)"
            rule != null -> "the car isn't in a forward gear".also { log = rule }
            // (the page's own thread takes the view over in a moment)
            l.byHand -> { if (at - (o.handAt ?: at.also { o.handAt = it }) < HOLD_MS) return null; DRIVERS }
            o.shown && !l.page -> "you closed it"
            !l.screen -> "Driftwood isn't on the screen"
            side != null && side != o.side -> "the other side"
            at - o.lampAt >= HOLD_MS -> "the signal ended"
            l.call() -> CALL
            l.view == o.side.value -> { if (o.shown) return null; o.shown = true; fails = 0; say(o.side, "opened"); return Act.Show(o.side) }
            // the car has a view of its own up, or closed this one
            o.shown && l.view == 0 && GatedWrites.atSpeed(l.r) -> { done = o.side; return DriveGuard.byTheCar(l.r.speedKmh).let { over(o, it.line, it.log, it.page) } }
            o.shown || l.view != 0 -> { done = o.side; log = "the car shows view ${l.view}"; if (l.view == 0) "the car closed it" else "the car shows another camera" }
            at - o.askedAt < ACCEPT_MS -> return null
            else -> { done = o.side; fails++; if (GatedWrites.atSpeed(l.r)) DriveGuard.notSent(l.r.speedKmh).line else "the car didn't send it" }
        }
        return over(o, why, log ?: why)
    }

    private fun over(o: Own, why: String, log: String = why, page: String? = null): Act {
        own = null; closedAt = lastAt
        if (why == DRIVERS) say(o.side, why) else say(o.side, "closed, $why", "closed, $log")
        return Act.Close(log, page)
    }

    private fun open(l: Look, good: Boolean): Act? {
        val s = side ?: return null
        val at = l.at
        // one more look at the same lamp: a reading in the middle of a flash of both isn't a signal
        if (s == done || at - since < CONFIRM_MS || at - lampAt > GatedWrites.SIGNAL_TTL_MS || hazardAt.let { it != null && at - it <= HAZARD_MS }) return null
        fun lasts(t: Long?, ms: Long) = t != null && at - t >= ms
        var log: String? = null
        val why = when {
            !good -> "the car didn't say everything Driftwood needs".also { log = "a reading is missing (${missing(l)})" }
            // the usual ones, on every drive: nothing to say about them
            !l.screen || GatedWrites.turnReason(l.r, opening = true) != null -> return null
            !lasts(goodSince, GOOD_FOR_MS) || !lasts(slowSince, SLOW_FOR_MS) || closedAt.let { it != null && at - it < PAUSE_MS } -> return null
            l.view != 0 -> "the car shows another camera".also { log = "the car shows view ${l.view} already" }
            l.mine -> "the last one isn't closed yet"
            (if (s == Side.LEFT) l.offersLeft else l.offersRight).let { it == null || it == 0 } -> "the car doesn't offer this view now"
            fails >= MAX_FAILS -> "the car didn't send it $MAX_FAILS times. Turn this off and on to try again, or wait until the car's screens were off"
            opened.count { at - it < 60_000 } >= PER_MINUTE -> "it opened $PER_MINUTE times in a minute"
            l.call() -> CALL
            else -> null
        }
        if (why != null) { say(s, "not opened, $why", "not opened, ${log ?: why}"); return null }
        return Act.Open(s, lampAt)
    }

    /** How asking went: [err] null, asked for; [mine]: the view may be open. */
    fun asked(side: Side, at: Long, err: String?, mine: Boolean) {
        if (mine) {
            own = Own(side, at, lampAt)
            opened.addLast(at); while (opened.size > PER_MINUTE) opened.removeFirst()
            say(side, "asked for")
        } else if (err != SideCamera.BUSY) {                               // (busy: asked again at the next look)
            val why = err.orEmpty().removePrefix("refused: ")
            if (why != GatedWrites.LIVE_REVERSE) done = side               // it can still signal once it is out of reverse
            say(side, "not opened, ${if (why == VhalBridge.NOT_AVAILABLE) "the car data bridge doesn't answer" else why}", "not opened, $why")
        }
    }

    private fun missing(l: Look): String = when {
        l.r.demo -> "Demo is on"
        l.took > STALE_MS -> "late"
        l.left == null || l.right == null || l.hazard == null -> "turn signal"
        l.view == null -> "camera"
        l.r.gearSig == null || l.r.gearSigValid != GatedWrites.VALID -> "gear"
        else -> "speed"
    }

    private fun say(s: Side, what: String, log: String = what) { val n = s.name.lowercase(); about = s; said = Said("$n: $what", "$n: $log") }

    /** Whether to look often: a view is open, or could be soon, or a signal's end mustn't be missed. */
    fun near(l: Look): Boolean = own != null || done != null || (l.screen && GatedWrites.VALID == l.r.gearSigValid && l.r.gearSig in GatedWrites.FORWARD &&
        (l.r.fast || (l.r.speedKmh ?: 0.0) < NEAR_KMH))

    /** A view was asked for and isn't over; and: a signal is on. */
    val busy: Boolean get() = own != null
    val signals: Boolean get() = side != null

    companion object {
        /** Between two looks while a signal could open something: a lamp is lit for about 350 ms. */
        const val LOOK_MS = 200L
        const val IDLE_MS = 1_000L
        const val NO_BRIDGE_MS = 3_000L
        const val NEAR_KMH = 25.0
        /** A look that took longer is too old. */
        const val STALE_MS = 500L
        /** No look for this long: everything starts over. */
        const val GAP_MS = 4_000L
        const val GOOD_FOR_MS = 5_000L
        const val SLOW_FOR_MS = 2_000L
        const val CONFIRM_MS = 150L
        const val HAZARD_MS = 700L
        /** The lamp stayed dark for this long: that signal is over, the next one is a new one. */
        const val ENDED_MS = 1_500L
        /** Looks no further apart than this can't all miss a lamp that flashes, for [ENDED_MS]. */
        const val NEAR_LOOKS_MS = 550L
        /** No look for this long on the clock that counts sleep: the car was parked meanwhile. */
        const val PARKED_MS = 60_000L
        /** From the last time the lamp was lit until the view closes. */
        const val HOLD_MS = 2_000L
        /** How long the car gets to send the view. */
        const val ACCEPT_MS = 1_500L
        /** Between closing a view and asking for the next one. */
        const val PAUSE_MS = 2_000L
        const val PER_MINUTE = 6
        const val MAX_FAILS = 3
        const val CALL = "a phone call"
        private const val DRIVERS = "yours now, the signal no longer closes it"
    }
}

package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import org.oceanlive.nova.icc.ScreenRotation.Orientation
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Settings, Car buttons, "Screen orientation" (ICC only): the centre screen turned to the owner's orientation after every
 * car start or wake. The pure part (ScreenAtStartTest); the runner is [ScreenAtStartRunner].
 *
 * Seen in the owner's car (2026-12-19): 2 min after a start POS_ROTATOR read 7 (moving) with Android at user_rotation
 * 1; the car turns the screen back toward portrait by itself at start-up (Fisker's launcher used to restore the
 * owner's orientation afterwards). A turn to 90.0 then read 7, 1, 7, 2 and stayed 2 (landscape).
 *
 * Per start: wait until the bridge answers, the gear is known Park (unknown: wait, [GIVE_UP_MS] at most) and
 * POS_ROTATOR is settled (the same non-moving reading for [SETTLE_MS], or moving for more than [STUCK_MOVING_MS]);
 * then, unless it already reads the target, exactly ScreenRotation's turn (target 0.0 / 90.0, command valid 1, through
 * ScreenRotator.send), wait [TURN_TIMEOUT_MS] for the reading, and set Android to match. When the car moves the
 * screen away again within [WATCH_MS] (its own start-up move finishing late) the same again, never more than
 * [MAX_ATTEMPTS] turns per start. A known gear other than P (or speed) means no more turns: never a turn outside Park.
 * The owner turning the screen with Home held ends it too.
 *
 * Android is never left out of step with the screen: when no more turns are allowed (the turn limit, the 3-min give-up
 * after a turn, driven away after a turn) it goes to SYNCING, which sends nothing, waits for the reading to settle
 * ([SYNC_TIMEOUT_MS] at most) and sets Android to it. Driven away while a turn runs: the car finishes that turn, so
 * the reading is still waited for and Android set to it, with nothing more sent.
 */
object ScreenAtStart {
    /** How often the runner looks while a start is being handled. */
    const val POLL_MS = 500L
    /** How often it looks the rest of the time (only for a wake: well below AmbientLight.WAKE_GAP_MS). */
    const val IDLE_MS = 10_000L

    /** Pure: when to look next: [POLL_MS] while a start is being handled ([busy]), otherwise [IDLE_MS]. */
    fun nextLookMs(busy: Boolean): Long = if (busy) POLL_MS else IDLE_MS

    /** POS_ROTATOR reading the same (not moving) this long: settled. */
    const val SETTLE_MS = 2_000L
    /** POS_ROTATOR reading moving for longer than this: taken as settled (stuck) all the same. */
    const val STUCK_MOVING_MS = 20_000L
    /** Waiting for the bridge, Park or a settled screen: given up after this long (logged). */
    const val GIVE_UP_MS = 3 * 60_000L
    /** After a turn: how long the target reading is waited for. */
    const val TURN_TIMEOUT_MS = 12_000L
    /** After the screen got there: how long Driftwood watches for the car moving it away again. */
    const val WATCH_MS = 30_000L
    /** Turns per start, at most. */
    const val MAX_ATTEMPTS = 2
    /** SYNCING (no more turns): how long the settled reading is waited for to set Android to it. */
    const val SYNC_TIMEOUT_MS = 30_000L

    enum class Mode(val key: String, val label: String) {
        LEAVE("leave", "Leave as is"),
        LANDSCAPE("landscape", "Landscape"),
        PORTRAIT("portrait", "Portrait"),
        LAST("last", "Same as last time");

        companion object {
            val DEFAULT = LEAVE
            fun of(key: String?): Mode = entries.firstOrNull { it.key == key } ?: DEFAULT
        }
    }

    /** Pure: the orientation wanted at start for [mode], [last] the one the owner last chose with Home held. */
    fun target(mode: Mode, last: Orientation?): Orientation? = when (mode) {
        Mode.LEAVE -> null
        Mode.LANDSCAPE -> Orientation.LANDSCAPE
        Mode.PORTRAIT -> Orientation.PORTRAIT
        Mode.LAST -> last
    }

    /** Pure: an orientation saved as its label (null: none, or unknown). */
    fun orientationOf(label: String?): Orientation? = Orientation.entries.firstOrNull { it.label == label }

    enum class Gear { PARK, UNKNOWN, DRIVING }

    /** One look: the clock, whether the bridge answers, the gear, POS_ROTATOR (null: not read), whether the owner turned it. */
    data class Obs(val now: Long, val bridge: Boolean, val gear: Gear, val pos: Int?, val ownerTurned: Boolean = false)

    enum class Phase { WAITING, TURNING, WATCHING, SYNCING, FINISHED }

    /**
     * What a start remembers. [waitSince]: when this wait began; [lastPos]/[posSince]: POS_ROTATOR's last reading and
     * since when it reads that (a failed read changes neither); [attempts]: turns sent; [phaseAt]: when the turn was
     * sent (TURNING), the screen got there (WATCHING) or syncing began (SYNCING); [noSends]: driven away during the
     * turn, so nothing more is sent (the turn's reading still sets Android).
     */
    data class State(
        val target: Orientation,
        val phase: Phase = Phase.WAITING,
        val waitSince: Long,
        val lastPos: Int? = null,
        val posSince: Long = 0,
        val attempts: Int = 0,
        val phaseAt: Long = 0,
        val noSends: Boolean = false,
    )

    /** One look's outcome: the new state, a turn to send, Android to set, a line for DriveLog. */
    data class Step(val state: State, val send: Orientation? = null, val android: Orientation? = null, val log: String? = null)

    /** Pure: a start begins at [now] (null: nothing to do for [mode] and [last]). */
    fun begin(mode: Mode, last: Orientation?, now: Long): State? =
        target(mode, last)?.let { State(target = it, waitSince = now) }

    /** Pure: whether POS_ROTATOR counts as settled in [s] at [now] for the reading [pos]. */
    fun settled(s: State, pos: Int?, now: Long): Boolean {
        if (pos == null || pos != s.lastPos) return false
        val held = now - s.posSince
        return if (pos == ScreenRotation.MOVING_POS) held > STUCK_MOVING_MS else held >= SETTLE_MS
    }

    /** Pure: [s] with POS_ROTATOR's reading [pos] at [now] tracked. */
    fun track(s: State, pos: Int?, now: Long): State =
        if (pos == null || pos == s.lastPos) s else s.copy(lastPos = pos, posSince = now)

    private fun finish(s: State, why: String, android: Orientation? = null) =
        Step(s.copy(phase = Phase.FINISHED), android = android, log = why)

    /** No more turns: wait (sending nothing) for the screen to settle, then set Android to it. */
    private fun syncing(s: State, now: Long, why: String) =
        Step(s.copy(phase = Phase.SYNCING, phaseAt = now), log = "$why; no more turns, Android follows the screen once it settles")

    /** Pure: one look. */
    fun step(s0: State, o: Obs): Step {
        if (s0.phase == Phase.FINISHED) return Step(s0)
        var s = track(s0, o.pos, o.now)
        val t = s.target
        if (o.ownerTurned) return finish(s, "the owner turned the screen: stopped")
        if (o.gear == Gear.DRIVING) when (s.phase) {
            // the car already has the turn: nothing more is sent, its reading still sets Android (below)
            Phase.TURNING -> if (!s.noSends) s = s.copy(noSends = true)
            Phase.SYNCING -> Unit
            Phase.WAITING -> return if (s.attempts == 0) finish(s, "the car is being driven: stopped (screen turns in Park only)")
                else syncing(s, o.now, "the car is being driven (screen turns in Park only)")
            else -> return finish(s, "the car is being driven: stopped (screen turns in Park only)")
        }
        return when (s.phase) {
            Phase.WAITING -> {
                if (o.now - s.waitSince > GIVE_UP_MS) {
                    val why = "given up after 3 min: " + when {
                        !o.bridge -> "the bridge didn't answer"
                        o.gear != Gear.PARK -> "the gear wasn't known to be Park"
                        o.pos == null -> "the screen position wasn't read"
                        else -> "the screen didn't settle (position ${o.pos})"
                    }
                    return if (s.attempts == 0) finish(s, why) else syncing(s, o.now, why)
                }
                if (!o.bridge || o.gear != Gear.PARK || !settled(s, o.pos, o.now)) return Step(s)
                if (ScreenRotation.fromPosition(o.pos) == t) {
                    if (s.attempts == 0) Step(s.copy(phase = Phase.WATCHING, phaseAt = o.now), android = t,
                        log = "already ${t.label} (position ${o.pos}): Android set to match, watching ${WATCH_MS / 1000} s")
                    else Step(s.copy(phase = Phase.WATCHING, phaseAt = o.now), android = t,
                        log = "back at ${t.label} (position ${o.pos})")
                } else if (s.attempts >= MAX_ATTEMPTS) {
                    finish(s, "still not ${t.label} (position ${o.pos}) after $MAX_ATTEMPTS turns: stopped, Android set to match",
                        android = ScreenRotation.fromPosition(o.pos))
                } else {
                    val n = s.attempts + 1
                    Step(s.copy(phase = Phase.TURNING, attempts = n, phaseAt = o.now), send = t,
                        log = "turning to ${t.label} (position ${o.pos}, turn $n of $MAX_ATTEMPTS)")
                }
            }
            Phase.TURNING -> {
                val elapsed = o.now - s.phaseAt
                when {
                    ScreenRotation.fromPosition(o.pos) == t ->
                        if (s.noSends) finish(s, "${t.label} after ${elapsed / 100 / 10.0} s while driven away: Android set, stopped", android = t)
                        else Step(s.copy(phase = Phase.WATCHING, phaseAt = o.now), android = t,
                            log = "${t.label} after ${elapsed / 100 / 10.0} s: Android set, watching ${WATCH_MS / 1000} s")
                    elapsed < TURN_TIMEOUT_MS -> Step(s)
                    else -> {
                        val reads = ScreenRotation.fromPosition(o.pos)
                        val head = "no ${t.label} reading after ${TURN_TIMEOUT_MS / 1000} s (position ${o.pos})"
                        when {
                            s.attempts < MAX_ATTEMPTS && !s.noSends ->
                                Step(s.copy(phase = Phase.WAITING, waitSince = o.now), android = reads, log = "$head: trying again once settled")
                            reads != null -> finish(s, "$head: stopped, Android set to match", android = reads)
                            else -> syncing(s, o.now, head)
                        }
                    }
                }
            }
            Phase.WATCHING -> {
                val now = ScreenRotation.fromPosition(o.pos)
                when {
                    o.pos != null && now != t ->
                        if (s.attempts < MAX_ATTEMPTS) Step(s.copy(phase = Phase.WAITING, waitSince = o.now),
                            log = "the car moved the screen again (position ${o.pos}): turning back once it settles")
                        else syncing(s, o.now, "the car moved the screen again (position ${o.pos}) after $MAX_ATTEMPTS turns")
                    o.now - s.phaseAt >= WATCH_MS -> finish(s, "done: ${t.label}")
                    else -> Step(s)
                }
            }
            Phase.SYNCING -> {
                val reads = ScreenRotation.fromPosition(o.pos)
                when {
                    settled(s, o.pos, o.now) ->
                        if (reads != null) finish(s, "the screen settled at ${reads.label} (position ${o.pos}): Android set to match, stopped", android = reads)
                        else finish(s, "the screen kept reading moving (position ${o.pos}): Android left as is, stopped")
                    o.now - s.phaseAt >= SYNC_TIMEOUT_MS -> {
                        val last = ScreenRotation.fromPosition(s.lastPos)
                        if (last != null) finish(s, "the screen didn't settle in ${SYNC_TIMEOUT_MS / 1000} s: Android set to its last reading ${last.label}, stopped", android = last)
                        else finish(s, "the screen didn't settle in ${SYNC_TIMEOUT_MS / 1000} s (position ${s.lastPos}): Android left as is, stopped")
                    }
                    else -> Step(s)
                }
            }
            Phase.FINISHED -> Step(s)
        }
    }

    /** Pure: the gear as the runner sees it: driving when known not P (or moving), Park when known P, else unknown. */
    fun gearOf(gear: org.oceanlive.nova.link.Gear?, speedCentiKmh: Int?): Gear = when {
        org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh) -> Gear.DRIVING
        gear == org.oceanlive.nova.link.Gear.P -> Gear.PARK
        else -> Gear.UNKNOWN
    }
}

/**
 * Runs [ScreenAtStart] (started from NovaService, ICC only): a start is the car's (CarStart.kt), or a wake (a gap of
 * AmbientLight.WAKE_GAP_MS on the clock that counts sleep between two looks, as the ambient and button lights detect
 * it). Off the main thread; nothing in Demo or with "Leave as is"; every step to DriveLog.
 */
object ScreenAtStartRunner {
    private const val TAG = "ScreenAtStart"
    private const val PREFS = "nova"
    private const val K_MODE = "screenAtStartMode"
    private const val K_LAST = "screenLastOrientation"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(c: Context): ScreenAtStart.Mode = ScreenAtStart.Mode.of(runCatching { prefs(c).getString(K_MODE, null) }.getOrNull())
    fun setMode(c: Context, m: ScreenAtStart.Mode) { prefs(c).edit().putString(K_MODE, m.key).apply() }
    fun last(c: Context): Orientation? = ScreenAtStart.orientationOf(runCatching { prefs(c).getString(K_LAST, null) }.getOrNull())
    /** The owner chose [o] with Home held (icc/ScreenRotation.kt): remembered for "Same as last time". */
    fun remember(c: Context, o: Orientation) { runCatching { prefs(c).edit().putString(K_LAST, o.label).apply() } }

    private val lock = Any()
    private var exec: ScheduledExecutorService? = null
    private var app: Context? = null
    private var lastTick: Long? = null
    private var session: ScreenAtStart.State? = null
    private var manualAtBegin = 0
    private var holding = false

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Screen at start: $m") }
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    /** NovaService started (ICC): handles this start, and every wake after it (once per process). */
    fun start(context: Context) {
        val c = context.applicationContext
        synchronized(lock) {
            if (exec != null) return
            app = c
            lastTick = null
            exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "screen-at-start").apply { isDaemon = true } }
                .also { look(it, 1_000) }
        }
        // an update or a restart of Driftwood isn't a start (CarStart.kt): the owner may have turned the screen since
        if (CarStart.isStart(c)) begin(c, "Driftwood started")
    }

    /** Looks in [delayMs], then again and again: often while a start is being handled, seldom otherwise. */
    private fun look(e: ScheduledExecutorService, delayMs: Long) {
        runCatching {                                     // refused once stopped
            e.schedule({
                runCatching { tick() }
                look(e, ScreenAtStart.nextLookMs(synchronized(lock) { session } != null))
            }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    fun stop() {
        synchronized(lock) { exec?.shutdownNow(); exec = null; session = null }
        release()
    }

    private fun begin(c: Context, why: String) {
        if (demo()) return
        val m = mode(c)
        if (m == ScreenAtStart.Mode.LEAVE) return
        val s = ScreenAtStart.begin(m, last(c), SystemClock.elapsedRealtime())
        if (s == null) { log("$why: no orientation chosen with Home held yet, nothing to do"); return }
        synchronized(lock) { session = s; manualAtBegin = ScreenRotator.manualTurns }
        log("$why: wanting ${s.target.label}; waiting for the bridge, Park and a settled screen")
    }

    private fun release() { synchronized(lock) { if (holding) { holding = false; ScreenRotator.release() } } }

    /** One look (the runner's thread only). */
    private fun tick() {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        val prev = synchronized(lock) { lastTick.also { lastTick = now } }
        if (prev != null && now - prev >= AmbientLight.WAKE_GAP_MS) begin(c, "car woke")
        val s = synchronized(lock) { session } ?: return
        val v = runCatching { org.oceanlive.nova.Hub.state.value.vehicle }.getOrNull()
        val gear = ScreenAtStart.gearOf(v?.gear, v?.speedCentiKmh)
        val bridge = runCatching { VhalBridge.available() }.getOrDefault(false)
        val pos = if (bridge) ScreenRotator.position() else null
        val owner = ScreenRotator.manualTurns != manualAtBegin
        val step = ScreenAtStart.step(s, ScreenAtStart.Obs(now, bridge, gear, pos, owner))
        var next = step.state
        val held = step.send == null || synchronized(lock) { holding || ScreenRotator.hold().also { holding = it } }
        if (held) step.log?.let { log(it) }
        step.send?.let { to ->
            // the same turn as Home held, one at a time with it; while the owner's turn runs, look again next time
            if (!held) next = s
            else {
                val why = ScreenRotator.send(to)
                if (why != null) {
                    log("turn not sent: $why; stopped")
                    next = next.copy(phase = ScreenAtStart.Phase.FINISHED)
                }
            }
        }
        step.android?.let { o ->
            val ok = ScreenRotator.setAndroid(c, o)
            if (!ok) log("Android's rotation couldn't be set to ${o.label}")
        }
        if (next.phase != ScreenAtStart.Phase.TURNING) release()
        synchronized(lock) {
            if (session === s) session = if (next.phase == ScreenAtStart.Phase.FINISHED) null else next
        }
    }
}

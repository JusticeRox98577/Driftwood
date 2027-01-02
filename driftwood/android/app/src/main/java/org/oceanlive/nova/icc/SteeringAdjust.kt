package org.oceanlive.nova.icc

import android.content.Context
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Car, Controls, "Steering wheel" (ICC only): moves the electric steering column while a button is held, the way
 * Fisker's own screen does it.
 *
 * - [SWITCH] (ICC_STEERWHLELECADJSWTSTS, 557843749, INT) is a direction, not an on/off switch: [Move]'s codes. The car
 *   keeps moving the column in that direction until it gets the 0. (Up to 2.1.1 Driftwood sent 1 as "adjust on" and
 *   held it, so the column ran all the way up: seen on a customer's car, 2026-12-22.) 1 to 4 only in Park, never in
 *   Demo; 0 in any gear (WriteRules.PULSE_RELEASE, like the charging buttons' release).
 * - Adjust opens a session and moves nothing. In it the column moves only while a button on the screen or the left pad
 *   (in, out) is held ([HOLD_MAX_MS] at most: then let go and hold again), or for [NOTCH_MS] per notch of the left
 *   scroll wheel (up, down): Fisker's own timing. Pressing the scroll wheel stops it.
 * - Every move ends with the 0: let go, the other direction pressed, the time over, Done, [TIMEOUT_MS] without use, the
 *   gear leaving Park or not read, the screen left, an error. The 0 is tried up to [OFF_TRIES] times; when none got
 *   through, or Driftwood was stopped during a move, only the 0 is tried again until the car took it (also after a
 *   restart: [OwedStop]).
 * - Read only, to log: the column's tilt (Y, up/down) and reach (Z, in/out) statuses ([Y_STS], [Z_STS]) and positions
 *   ([Y_POS], [Z_POS]). During recall a separate reader checks progress without delaying the 0.
 * - The memory-sync commands ICC_STEERWHLYDIRDATASYNCNCMD / ZDIR (557843747 / 557843748) move the column to stored
 *   positions: never used here.
 *
 * Everything in this object is pure (SteeringAdjustTest); the sequence is [SteeringAdjustEngine].
 */
object SteeringAdjust {
    const val SWITCH = VhalBridge.WriteRules.STEER_ADJUST
    const val Y_STS = "FISKER_BUS1_DSMC_STEERWHLYSTS"
    const val Z_STS = "FISKER_BUS1_DSMC_STEERWHLZSTS"
    const val Y_POS = "FISKER_BUS1_DSMC_STEERWHLYDIRPOSN"
    const val Z_POS = "FISKER_BUS1_DSMC_STEERWHLZDIRPOSN"
    /** Read together, in this order ([Column]). */
    val READS = listOf(Y_POS, Z_POS, Y_STS, Z_STS)

    /** Which way the column moves, and what [SWITCH] takes for it (out is 3 and in is 4, as in Fisker's own app). */
    enum class Move(val code: Int, val label: String) { UP(1, "Up"), DOWN(2, "Down"), OUT(3, "Out"), IN(4, "In") }
    const val OFF = 0

    /** A session ends by itself this long after the last use. */
    const val TIMEOUT_MS = 60_000L
    /** One notch of the scroll wheel moves the column this long; notches seen together add up, to [NOTCH_MAX_MS]. */
    const val NOTCH_MS = 1_000L
    const val NOTCH_MAX_MS = 3_000L
    /** A held button moves the column this long at most (a release that never arrived must not run it to its end). */
    const val HOLD_MAX_MS = 8_000L
    /** How often a session looks at the gear, the time and what is held; a press or a release wakes it at once. */
    const val TICK_MS = 100L
    /** How often the column is read while nothing moves. */
    const val POLL_MS = 1_000L
    /** How long between tries of the 0. */
    const val OFF_RETRY_MS = 200L
    /** How many times the 0 is tried in a row before giving up (and logging it). */
    const val OFF_TRIES = 6
    /** A direction without an answer may reach the car after its 0: the 0 goes out once more this much later. */
    const val LATE_MS = 2_000L

    /**
     * Pure: how long to wait before the owed 0 is tried again after [tries] tries: every second for the first minute
     * (the column may be moving; without a bridge a try costs nothing), every 5 s for ten more, then once a minute.
     */
    fun owedRetryMs(tries: Int): Long = if (tries < 60) 1_000L else if (tries < 180) 5_000L else 60_000L

    /** What a key of the wheel's left side does in a session, the same as in Fisker's own app. */
    sealed interface KeyUse {
        data class Notch(val move: Move) : KeyUse
        data class Hold(val move: Move) : KeyUse
        data object Stop : KeyUse
        /** Nothing, but taken: a press beside the others must not skip a track. */
        data object Nothing : KeyUse
    }
    val KEYS: Map<Int, KeyUse> = mapOf(
        CarKeys.LEFT_WHEEL_UP to KeyUse.Notch(Move.UP),
        CarKeys.LEFT_WHEEL_DOWN to KeyUse.Notch(Move.DOWN),
        CarKeys.LEFT_WHEEL_PRESS to KeyUse.Stop,
        CarKeys.LEFT_PAD_OTHER to KeyUse.Hold(Move.IN),
        CarKeys.LEFT_PAD_INNER to KeyUse.Hold(Move.OUT),
        CarKeys.LEFT_PAD_OUTER to KeyUse.Nothing,
    )

    /** The same left pad when its buttons come through the bridge poll (CarButtonsRunner): no action during a session. */
    val PAD_BUTTONS: Set<CarButtons.Button> = setOf(
        CarButtons.Button.LEFT_UP, CarButtons.Button.LEFT_DOWN, CarButtons.Button.LEFT_LEFT, CarButtons.Button.LEFT_RIGHT,
    )

    /** Pure: whether polled button [b] does nothing now (a session runs, and it is one of [PAD_BUTTONS]). */
    fun holdsButton(b: CarButtons.Button, adjusting: Boolean): Boolean = adjusting && b in PAD_BUTTONS

    /**
     * What should move now: a held button or notches, each with an end of its own, so a lost release never leaves the
     * column moving. The newest one wins. Thread-safe; the time comes in, so it is testable.
     */
    class Wish {
        private var move: Move? = null
        private var until = 0L
        private var held = false
        private var used: Long? = null

        /** A button went down. */
        @Synchronized fun hold(m: Move, now: Long) { move = m; held = true; until = now + HOLD_MAX_MS; used = now }
        /** That button was let go; another one pressed since keeps moving. */
        @Synchronized fun release(m: Move, now: Long) { used = now; if (held && move == m) clear() }
        /** One event of the scroll wheel: [notches] at once (1 at least). */
        @Synchronized fun notch(m: Move, notches: Int, now: Long) {
            move = m; held = false; used = now
            until = now + (NOTCH_MS * notches.coerceAtLeast(1)).coerceAtMost(NOTCH_MAX_MS)
        }
        @Synchronized internal fun pulse(m: Move, ms: Long, now: Long) {
            require(ms in WheelSeek.LEAST_MS..WheelSeek.MOST_MS)
            move = m
            held = false
            used = now
            until = now + ms
        }
        @Synchronized internal fun ticksLeft(now: Long) = (until - now).coerceIn(0L, TICK_MS)
        @Synchronized fun stop(now: Long) { used = now; clear() }
        /** Forgets everything (a session's start and end). */
        @Synchronized fun reset() { clear(); used = null }
        /** The direction wanted at [now], or null: nothing (more). */
        @Synchronized fun at(now: Long): Move? { if (move != null && now >= until) clear(); return move }
        /** When it was last used, or null: not since [reset]. */
        @Synchronized fun lastUse(): Long? = used
        private fun clear() { move = null; held = false; until = 0L }
    }

    /**
     * The wheel's left-side keys during a session (CarKeys.Path asks it first). A key taken on its way down is also
     * taken on its way up, even when the session ended in between, and a key that went down before the session is
     * never taken half way. Only the scroll wheel's repeats count by themselves: the car may send further notches as
     * repeats of one from before the session.
     */
    class Keys(private val adjusting: () -> Boolean, private val now: () -> Long,
               private val act: (KeyUse, down: Boolean, repeatCount: Int) -> Unit) {
        private val held = HashSet<Int>()
        private val runStart = HashMap<Int, Long>()      // when each held key's current down-run began
        @Synchronized fun on(code: Int, down: Boolean, repeatCount: Int): Boolean {
            val use = KEYS[code] ?: return false
            if (down) {
                if (!adjusting()) {
                    if (repeatCount == 0) { held -= code; runStart -= code }   // a new press: the up of the one before never came
                    return code in held                                        // the repeats of a key still held since the session
                }
                val fresh = code !in held
                if (fresh && repeatCount > 0 && use !is KeyUse.Notch) return false   // missed a hold's down: not ours half way
                if (fresh || repeatCount == 0) { held += code; runStart[code] = now(); act(use, true, repeatCount); return true }
                // a key still down: its repeats keep it moving, but a lost up can't run it past HOLD_MAX_MS
                if (now() - (runStart[code] ?: now()) >= HOLD_MAX_MS) return true     // taken, so it doesn't leak, but no more movement
                act(use, true, repeatCount); return true
            }
            runStart -= code
            if (!held.remove(code)) return false
            act(use, false, repeatCount)
            return true
        }
    }

    /** What the column reports; null: not read. */
    data class Column(val yPos: Int?, val zPos: Int?, val ySts: Int?, val zSts: Int?) {
        companion object { val UNREAD = Column(null, null, null, null) }
    }

    enum class End(val log: String) {
        DONE("Done pressed"),
        CANCELLED("wheel recall cancelled"),
        TIMEOUT("60 s without use"),
        LEFT_PARK("the gear left Park"),
        GEAR_UNKNOWN("the gear can't be read"),
        DEMO("Demo is on"),
        LEFT("the screen was left"),
        REFUSED("the car didn't take the command"),
        ERROR("an error"),
    }

    /** Pure: the row shows only when the vehicle-data bridge answers (never asked or not answering: hidden). */
    fun showRow(bridgeUp: Boolean?): Boolean = bridgeUp == true

    /** Pure: why Adjust can't be tapped now (null: it can). Unknown gear is not Park. */
    fun disabledWhy(gear: Gear?, demo: Boolean): String? = when {
        demo -> "Not in Demo"
        gear != Gear.P -> "Park to adjust"
        else -> null
    }

    /**
     * Pure: why the session must end now ([lastUseMs]: its start, or the last press), or null to keep it on. Checked
     * every [TICK_MS]. A [stop] asked for (Done, the screen left) comes first.
     */
    fun endReason(nowMs: Long, lastUseMs: Long, gear: Gear?, demo: Boolean, stop: End?): End? = when {
        stop != null -> stop
        demo -> End.DEMO
        gear == null || gear == Gear.UNKNOWN -> End.GEAR_UNKNOWN
        gear != Gear.P -> End.LEFT_PARK
        nowMs - lastUseMs >= TIMEOUT_MS -> End.TIMEOUT
        else -> null
    }

    /** Pure: a reply as a whole number ("OK 12" -> 12); an error, a bare OK or a non-number: null. */
    fun parseInt(r: VhalBridge.Result?): Int? {
        val v = (r as? VhalBridge.Result.Ok)?.value?.trim() ?: return null
        return v.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1_000_000 }?.let { Math.round(it).toInt() }
    }

    /** Pure: the four replies (in [READS] order) as a [Column]. */
    fun column(replies: List<VhalBridge.Result?>): Column =
        Column(parseInt(replies.getOrNull(0)), parseInt(replies.getOrNull(1)), parseInt(replies.getOrNull(2)), parseInt(replies.getOrNull(3)))

    /** Pure: one line for the log. */
    fun describe(c: Column): String =
        "reach ${c.zPos ?: "not read"} (status ${c.zSts ?: "not read"}), tilt ${c.yPos ?: "not read"} (status ${c.ySts ?: "not read"})"

    sealed class Outcome {
        data class Refused(val why: String) : Outcome()
        /** The session ended for [end]; [moves]: how many moves went out; [offSent]: the last one's 0 went out. */
        data class Ended(val end: End, val moves: Int, val offSent: Boolean) : Outcome()
    }

    const val ADJUSTING = "Hold a button to move the wheel. It stops when you let go."
    const val WHEEL_HINT = "The left scroll wheel moves it up and down. The left pad moves it in and out."
    const val WHEEL_TAKEN = "The buttons on the steering wheel belong to Fisker's launcher: use the ones here."
    /**
     * Pure: the line about the wheel's own buttons. While Fisker's launcher is there, the car gives those keys to it
     * and Driftwood never sees them. Not known: nothing is promised.
     */
    fun wheelHint(launcher: FiskerLauncher.State?): String? = when (launcher) {
        FiskerLauncher.State.INSTALLED -> WHEEL_TAKEN
        FiskerLauncher.State.REMOVED, FiskerLauncher.State.UNINSTALLED, FiskerLauncher.State.DISABLED -> WHEEL_HINT
        FiskerLauncher.State.UNKNOWN, null -> null
    }
    const val OFF_FAILED = ". The car didn't take the stop: check that the wheel isn't moving"
    /** In place of a line that ends in [OFF_FAILED], once the car did take the 0. */
    const val STOPPED = "The car took the stop"
    const val INFO = "Moves the steering wheel up, down, in and out. Park only. New: so far only Up has been seen working in a car."

    /** Pure: the line shown after a session ends. */
    fun outcomeText(o: Outcome): String = when (o) {
        is Outcome.Refused -> o.why
        is Outcome.Ended -> when (o.end) {
            End.DONE -> "Done"
            End.CANCELLED -> "Wheel adjustment cancelled."
            End.TIMEOUT -> "Adjust ended: not used for a minute"
            End.LEFT_PARK, End.GEAR_UNKNOWN -> "Adjust ended: the car isn't in Park"
            End.DEMO -> "Adjust ended: Demo is on"
            End.LEFT -> "Adjust ended"
            End.REFUSED -> "The car didn't take the command"
            End.ERROR -> "Adjust ended after an error"
        } + (if (o.offSent) "" else OFF_FAILED)
    }
}

/**
 * One adjust session (icc/SteeringAdjust.kt), with the car behind plain functions so the whole sequence is unit-tested
 * (SteeringAdjustTest). [run] blocks (off the main thread) until the session ends; what moves is [wish]. One session at
 * a time. Once a move was tried the 0 always goes out after it, even after an error; a 0 still owed from before goes
 * out first. Every write is logged.
 */
class SteeringAdjustEngine(
    val wish: SteeringAdjust.Wish,
    private val read: () -> SteeringAdjust.Column,
    /** VhalBridge.steer: one code; a direction only while the second one says it is still wanted. */
    private val write: (Int, () -> Boolean) -> VhalBridge.Steer,
    private val gear: () -> Gear?,
    private val demo: () -> Boolean,
    private val mainThread: () -> Boolean,
    private val now: () -> Long,
    /** Waits this long, or less when [wish] or the stop signal changed. */
    private val pause: (Long) -> Unit,
    private val log: (String) -> Unit,
    /** Told true right before a move goes out and false once a 0 got through: whether the car is still owed a 0. */
    private val owed: (Boolean) -> Unit = {},
    /** Whether the car is still owed the 0 of an earlier move. */
    private val isOwed: () -> Boolean = { false },
    /** A move got no clear answer, so its 0 may have to go out twice: told so the owed-0 retry sends a late one. */
    private val markLate: () -> Unit = {},
) {
    private val busy = AtomicBoolean(false)

    /** [stopSignal]: the session's end asked for from outside (Done, the screen left). [onMove]: what moves now. */
    fun run(stopSignal: () -> SteeringAdjust.End? = { null }, onMove: (SteeringAdjust.Move?) -> Unit = {}, ready: () -> Unit = {}): SteeringAdjust.Outcome =
        execute(stopSignal, onMove, null, ready = ready)

    internal fun recall(seek: WheelSeek, stopSignal: () -> SteeringAdjust.End?,
                        onMove: (SteeringAdjust.Move?) -> Unit = {},
                        onRead: (SteeringAdjust.Column) -> Unit = {}): SteeringAdjust.Outcome =
        execute(stopSignal, onMove, seek, onRead)

    private fun execute(stopSignal: () -> SteeringAdjust.End?, onMove: (SteeringAdjust.Move?) -> Unit,
                        seek: WheelSeek?, onRead: (SteeringAdjust.Column) -> Unit = {}, ready: () -> Unit = {}): SteeringAdjust.Outcome {
        val gate = when {
            mainThread() -> "Not on the main thread"
            else -> SteeringAdjust.disabledWhy(runCatching(gear).getOrNull(), runCatching(demo).getOrDefault(true))
        }
        if (gate != null) { log("Adjust refused: $gate"); return SteeringAdjust.Outcome.Refused(gate) }
        if (!busy.compareAndSet(false, true)) return SteeringAdjust.Outcome.Refused("Already adjusting")
        wish.reset()
        ready()
        var sent: SteeringAdjust.Move? = null       // the direction the car has now (or may have)
        var late = false                            // that direction got no clear answer: it may still reach the car
        var moves = 0
        var offSent = true
        var end = SteeringAdjust.End.ERROR
        var guard: PulseGuard? = null
        var plannedUntil = 0L
        // One bounded reader, never awaited by the motor thread. Discard its future at every OFF.
        var feedback: java.util.concurrent.Future<Pair<Long, SteeringAdjust.Column>>? = null
        try {
            if (isOwed()) {
                log("the last move's 0 is still owed: sent first")
                offSent = off(settles = false)
                if (!offSent) { end = SteeringAdjust.End.REFUSED; return SteeringAdjust.Outcome.Ended(end, 0, false) }
                waitUntil(now() + SteeringAdjust.LATE_MS)       // it may have arrived late: the 0 once more
                offSent = off()
                if (!offSent) { end = SteeringAdjust.End.REFUSED; return SteeringAdjust.Outcome.Ended(end, 0, false) }
            }
            val started = now()
            var readAt = started - SteeringAdjust.POLL_MS
            var column: SteeringAdjust.Column? = null
            while (true) {
                val t = now()
                val e = SteeringAdjust.endReason(t, wish.lastUse() ?: started, runCatching(gear).getOrNull(),
                    runCatching(demo).getOrDefault(true), runCatching(stopSignal).getOrDefault(SteeringAdjust.End.ERROR))
                if (e != null) { end = e; break }
                if (guard?.expired == true) { end = SteeringAdjust.End.ERROR; break }
                if (seek != null && t >= seek.deadline) {
                    end = SteeringAdjust.End.DONE
                    seek.expire()
                    break
                }
                if (seek != null && sent != null) {
                    if (t < plannedUntil && feedback?.isDone == true) {
                        val (at, sample) = feedback.get()
                        feedback = null
                        seek.observe(sample, at)
                        onRead(sample)
                    }
                    if (seek.mustStop(t)) wish.stop(t)
                }
                val want = wish.at(t)
                if (sent != null && want != sent) {
                    // let go, or the other way: always the 0 first, so nothing a new direction waits for holds it back
                    val stoppedAt = now()
                    offSent = off()
                    sent = null
                    feedback?.cancel(false)
                    feedback = null
                    val expired = guard?.disarm() == true
                    guard = null
                    onMove(null)
                    if (expired) { end = SteeringAdjust.End.ERROR; break }
                    seek?.stopped(stoppedAt, now())
                    if (!offSent) { end = SteeringAdjust.End.REFUSED; break }       // the owed 0 is tried on outside
                    if (seek?.result != null) { end = SteeringAdjust.End.DONE; break }
                    readAt = now()
                    continue                                                        // what is wanted by now, from rest
                }
                if (want != null && sent == null) {
                    log("write ${SteeringAdjust.SWITCH}=${want.code} (${want.label.lowercase()})")
                    owed(true)
                    // from here on the car may be moving, whatever the answer
                    sent = want; offSent = false; late = true
                    if (seek != null) {
                        guard = PulseGuard((plannedUntil + 300 - now()).coerceAtLeast(0)) {
                            write(SteeringAdjust.OFF) { true }
                        }
                    }
                    val how = write(want.code) {
                        seek?.started(now())
                        wish.at(now()) == want && stopSignal() == null &&
                            (seek == null || (guard?.expired == false && gear() == Gear.P && !demo()))
                    }
                    late = how == VhalBridge.Steer.UNANSWERED
                    if (late) markLate()
                    when (how) {
                        VhalBridge.Steer.SENT -> { moves++; onMove(want) }
                        VhalBridge.Steer.CANCELLED -> {
                            log("${want.label.lowercase()} not sent: let go meanwhile")
                            sent = null; offSent = true; owed(false)
                            if (seek != null) { end = stopSignal() ?: SteeringAdjust.End.CANCELLED; break }
                        }
                        VhalBridge.Steer.FAILED, VhalBridge.Steer.UNANSWERED -> {
                            log("write ${want.code} ${if (late) "got no answer" else "failed"}"); end = SteeringAdjust.End.REFUSED; break
                        }
                    }
                    readAt = now()
                    continue
                }
                if (seek != null) {
                    if (sent != null) {
                        if (feedback == null && plannedUntil - now() > 100) {
                            feedback = sensor.submit(java.util.concurrent.Callable {
                                val at = now()
                                at to runCatching(read).getOrDefault(SteeringAdjust.Column.UNREAD)
                            })
                        }
                        val sleep = wish.ticksLeft(now())
                        if (sleep > 0) pause(sleep)
                        continue
                    }
                    if (seek.ready(t)) {
                        // (the second axis goes by what was read at rest: a slow reading would only hold it up)
                        val sample = if (seek.looks) runCatching(read).getOrDefault(SteeringAdjust.Column.UNREAD).also(onRead) else SteeringAdjust.Column.UNREAD
                        // Recheck after the potentially slow read, then again before the actual write.
                        val after = now()
                        val stop = SteeringAdjust.endReason(after, started, gear(), demo(), stopSignal())
                        if (stop != null) { end = stop; break }
                        when (val step = seek.step(sample, after)) {
                            is WheelSeek.Finished -> { end = SteeringAdjust.End.DONE; break }
                            is WheelSeek.Pulse -> {
                                wish.pulse(step.move, step.ms, after)
                                plannedUntil = after + step.ms
                                continue
                            }
                            WheelSeek.Wait -> Unit
                        }
                    }
                } else if (sent == null && t - readAt >= SteeringAdjust.POLL_MS) {
                    // only while nothing moves: a slow read must not hold back the 0
                    readAt = t
                    val c = runCatching(read).getOrDefault(SteeringAdjust.Column.UNREAD)
                    if (c != column) { log(SteeringAdjust.describe(c)); column = c }
                }
                pause(SteeringAdjust.TICK_MS)
            }
        } catch (t: Throwable) {
            end = SteeringAdjust.End.ERROR
            log("error while adjusting: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            if (sent != null) offSent = off(settles = !late)
            guard?.disarm()
            feedback?.cancel(false)
            wish.reset()
            runCatching { onMove(null) }
            if (late && offSent) {
                log("the move got no answer: the 0 once more, in case it came late")
                waitUntil(now() + SteeringAdjust.LATE_MS)
                offSent = off()
            }
            log("ended (${end.log}), $moves moves" + (if (offSent) "" else "; the 0 couldn't be sent"))
            busy.set(false)
        }
        return SteeringAdjust.Outcome.Ended(end, moves, offSent)
    }

    companion object {
        private val sensor by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "wheel-feedback").apply { isDaemon = true }
            }
        }
    }

    /** The whole wait, although a press or a release may end one pause early; interrupted: on without waiting. */
    private fun waitUntil(time: Long) {
        while (now() < time) if (runCatching { pause(time - now()) }.isFailure) { Thread.currentThread().interrupt(); return }
    }

    /** Stops the column: the 0, tried again a few times if the bridge refused it. [settles]: then nothing is owed. */
    private fun off(settles: Boolean = true): Boolean {
        val again = now()
        repeat(SteeringAdjust.OFF_TRIES) { i ->
            log("write ${SteeringAdjust.SWITCH}=${SteeringAdjust.OFF} (stop)" + if (i > 0) " (try ${i + 1})" else "")
            if (runCatching { write(SteeringAdjust.OFF) { true } }.getOrNull() == VhalBridge.Steer.SENT) {
                if (settles) runCatching { owed(false) }
                return true
            }
            if (i < SteeringAdjust.OFF_TRIES - 1) waitUntil(again + SteeringAdjust.OFF_RETRY_MS * (i + 1))
        }
        log("couldn't send the 0 after ${SteeringAdjust.OFF_TRIES} tries: the column may still move, check the car; trying on")
        return false
    }
}

/**
 * The 0 the car is still owed after a move ([SteeringAdjustEngine]): noted before the move goes out, gone once the car
 * took a 0. [sendNow] tries it (only the 0) on a thread of its own until then, [retryMs] apart. Nothing Android in it,
 * so it is tested with real threads (SteeringAdjustTest).
 */
class OwedStop(
    /** The 0; true: the car took it. */
    private val send: () -> Boolean,
    /** Whether an adjust session runs: it sends the owed 0 itself, first thing. */
    private val inSession: () -> Boolean,
    /** Keeps the note over a restart; back only once it is kept. */
    private val save: (Boolean) -> Unit,
    /** A 0 sent from here got through. */
    private val stopped: () -> Unit,
    private val retryMs: (Int) -> Long = SteeringAdjust::owedRetryMs,
    private val spawn: (Runnable) -> Unit = { Thread(it, "steering-adjust-off").apply { isDaemon = true; start() } },
    /** The gap before the second 0 of a late move. */
    private val lateMs: Long = SteeringAdjust.LATE_MS,
) {
    /** Guards everything below; its wait is the pause between two tries. */
    private val lock = Object()
    /** A move went out (or may have) and no 0 got through since. */
    @Volatile var owed = false
        private set
    private var move = 0          // counts the moves: a 0 sent before the newest one doesn't settle it
    private var tries = 0
    private var retrying = false
    private var lateFlag = false  // the owed move got no answer: send the 0 again after lateMs before settling

    fun note(owed: Boolean): Unit = synchronized(lock) {
        if (owed) move++ else lateFlag = false
        if (this.owed == owed) return
        this.owed = owed
        save(owed)
    }

    /** The owed move got no clear answer, so it may reach the car out of order: its 0 goes out twice. */
    fun markLate(): Unit = synchronized(lock) { if (owed) lateFlag = true }

    /** The kept note, after a restart. */
    fun restore(): Unit = synchronized(lock) { owed = true }

    fun sendNow(): Unit = synchronized(lock) {
        tries = 0
        if (retrying) { lock.notifyAll(); return }       // waiting between two tries: now, and often again
        spawn(Runnable(::retry))                         // (its first look waits for this lock)
        retrying = true                                  // only now: a thread that couldn't start must not count as one
    }

    private fun retry() {
        while (true) {
            val m = synchronized(lock) { if (!owed) { retrying = false; return }; move }
            val busy = inSession()
            if (!busy && runCatching(send).getOrDefault(false)) {
                if (synchronized(lock) { lateFlag && move == m }) {   // the move may arrive out of order: one more 0 after lateMs
                    // A wake-up must not shorten the window for a delayed direction command.
                    val until = System.nanoTime() + lateMs * 1_000_000
                    synchronized(lock) {
                        while (move == m && owed) {
                            val left = until - System.nanoTime()
                            if (left <= 0) break
                            try { lock.wait((left / 1_000_000).coerceAtLeast(1)) }
                            catch (_: InterruptedException) { break }
                        }
                    }
                    if (inSession() || !runCatching(send).getOrDefault(false)) continue
                }
                synchronized(lock) { if (move == m) note(false) }
                runCatching(stopped)
                continue
            }
            synchronized(lock) { if (owed) runCatching { lock.wait(retryMs(if (busy) tries else tries++)) } }
        }
    }
}

/**
 * A move got no answer: its 0 went out on a connection of its own and may have passed it. Should the bridge come to the move only much
 * later, more 0s end it, at [AT_MS] after it. Each is tried until the car took it, no new session starts before the last one has
 * gone ([pending]), and what is left to do is kept over a restart ([save]).
 */
class LateStops(
    private val send: () -> Boolean,
    private val save: (Boolean) -> Unit,
    private val now: () -> Long,
    private val pause: (Long) -> Unit = Thread::sleep,
    private val spawn: (Runnable) -> Unit = { Thread(it, "wheel-stop-later").apply { isDaemon = true; start() } },
) {
    @Volatile var pending = false
        private set
    private var since = 0L
    private var round = 0
    private var running = false

    /** A move just went without an answer (or that is all that is known after a restart). */
    fun begin() {
        synchronized(this) {
            // (kept by its own thread: the move's immediate 0 waits for no disk. Until then the owed 0's own note stands, see atServiceStart)
            pending = true; since = now(); round++
            if (running) return
            running = true
        }
        try { spawn(Runnable(::work)) } catch (t: Throwable) { synchronized(this) { running = false }; throw t }
    }

    private fun work() {
        while (true) {
            runCatching { save(true) }
            val (mine, from) = synchronized(this) { round to since }
            for (at in AT_MS) {
                // by the clock: a slow answer to one moves none of the others
                while (now() < from + at && synchronized(this) { round == mine }) pause((from + at - now()).coerceIn(1, 1_000))
                while (synchronized(this) { round == mine } && !runCatching(send).getOrDefault(false)) pause(AGAIN_MS)
            }
            synchronized(this) { if (round == mine) { pending = false; running = false; runCatching { save(false) }; return } }
        }
    }

    companion object { val AT_MS = listOf(5_000L, 10_000L, 20_000L); const val AGAIN_MS = 500L }
}

/** The real car for [SteeringAdjustEngine]: VhalBridge (VhalProps entries only), the head unit's gear, DriveLog. */
object SteeringAdjustRunner {
    private const val TAG = "SteeringAdjust"

    /** Whether a session runs now (read by the car keys on every key: a plain field, no bridge call). */
    @Volatile var adjusting: Boolean = false
        private set

    /** What the card shows: whether a session runs, which way the column moves now, the line after it ended. */
    data class Session(val active: Boolean, val moving: SteeringAdjust.Move?, val message: String?)
    private val sessionState = MutableStateFlow(Session(false, null, null))
    val session: StateFlow<Session> get() = sessionState

    private val props: List<VhalProps.Prop> by lazy { SteeringAdjust.READS.mapNotNull { VhalProps.byName[it] } }

    fun readColumn(): SteeringAdjust.Column =
        if (props.size != SteeringAdjust.READS.size) SteeringAdjust.Column.UNREAD
        else SteeringAdjust.column(VhalBridge.readBatch(props))

    private fun log(m: String) { runCatching { Log.i(TAG, m) }; runCatching { DriveLog.add("Steering: $m") } }

    fun gear(): Gear? = runCatching { VhalBridge.gear() }.getOrNull()
    fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    private val wish = SteeringAdjust.Wish()
    internal data class Progress(val target: WheelTarget, val column: SteeringAdjust.Column = SteeringAdjust.Column.UNREAD)
    private val currentRecall = MutableStateFlow<Progress?>(null)
    internal val recallProgress: StateFlow<Progress?> get() = currentRecall
    internal fun cancelRecall(): Boolean {
        if (currentRecall.value == null) return false
        stop(SteeringAdjust.End.CANCELLED)
        return true
    }
    /** Wakes the session's thread: a press, a release or Done acts at once, not at the next look. */
    private val bell = Object()
    private var rung = false
    private fun ring() { synchronized(bell) { rung = true; bell.notifyAll() } }
    private fun pause(ms: Long) { synchronized(bell) { if (!rung && ms > 0) bell.wait(ms); rung = false } }
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** A button on the card went down / was let go, or was tapped by an accessibility service (one notch). */
    fun hold(m: SteeringAdjust.Move) { if (adjusting && currentRecall.value == null) { wish.hold(m, clock()); ring() } }
    fun release(m: SteeringAdjust.Move) { synchronized(early) { if (heldEarly == m) heldEarly = null; wish.release(m, clock()) }; ring() }

    /** A button held before its session runs: the press starts it, and moves as soon as it does, unless it was let go meanwhile. */
    private val early = Any()
    private var heldEarly: SteeringAdjust.Move? = null
    private var takes = false
    /** A button that is there without "Adjust" (Settings): it starts a session where none runs. */
    fun press(m: SteeringAdjust.Move) {
        if (currentRecall.value != null) return
        if (synchronized(early) { if (takes && adjusting) { wish.hold(m, clock()); true } else { heldEarly = m; false } }) ring() else start()
    }
    private fun takesPresses() = synchronized(early) { takes = true; heldEarly?.let { wish.hold(it, clock()) }; heldEarly = null }
    fun notch(m: SteeringAdjust.Move, notches: Int = 1) { if (adjusting && currentRecall.value == null) { wish.notch(m, notches, clock()); ring() } }

    /** The wheel's left-side keys while a session runs (CarKeys.Path); true: taken. */
    val keys = SteeringAdjust.Keys({ adjusting }, ::clock) { use, down, repeatCount ->
        // the wheel's own key says Stop too; the others do nothing meanwhile
        if (currentRecall.value != null) { if (down && use == SteeringAdjust.KeyUse.Stop) cancelRecall(); return@Keys }
        when (use) {
            is SteeringAdjust.KeyUse.Notch -> if (down) notch(use.move, repeatCount + 1)
            is SteeringAdjust.KeyUse.Hold -> if (!down) release(use.move) else if (repeatCount == 0) hold(use.move)
            SteeringAdjust.KeyUse.Stop -> if (down) { wish.stop(clock()); ring() }
            SteeringAdjust.KeyUse.Nothing -> {}
        }
    }

    private val engine: SteeringAdjustEngine by lazy {
        SteeringAdjustEngine(
            wish = wish,
            read = ::readColumn,
            write = VhalBridge::steer,
            gear = ::gear,
            demo = ::demo,
            mainThread = { runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false) },
            now = ::clock,
            pause = ::pause,
            log = ::log,
            owed = owedStop::note,
            isOwed = { owedStop.owed },
            markLate = { owedStop.markLate(); lateStops.begin() },
        )
    }

    private const val K_OWED = "steerAdjustOffOwed"
    @Volatile private var app: Context? = null
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    private const val K_LATE = "steerAdjustLateStops"
    private val lateStops = LateStops(
        send = { VhalBridge.steer(SteeringAdjust.OFF) == VhalBridge.Steer.SENT },
        save = { on -> app?.let { c -> prefs(c).edit().apply { if (on) putBoolean(K_LATE, true) else remove(K_LATE) }.commit() } },
        now = ::clock,
    )

    private val owedStop = OwedStop(
        send = { VhalBridge.steer(SteeringAdjust.OFF) == VhalBridge.Steer.SENT },
        inSession = { sessionState.value.active },
        // on disk before a move goes out, so Driftwood ending in between still knows ([atServiceStart])
        save = { owed ->
            // (the later 0s' note goes in with the same write that takes this one out: at no moment is there neither)
            val saved = app?.let { c -> prefs(c).edit().apply { if (owed) putBoolean(K_OWED, true) else { if (lateStops.pending) putBoolean(K_LATE, true); remove(K_OWED) } }.commit() }
            if (owed) check(saved == true) { "Unable to remember steering stop" }
        },
        stopped = {
            log("the column was stopped")
            sessionState.update { if (!it.active && it.message?.endsWith(SteeringAdjust.OFF_FAILED) == true) it.copy(message = SteeringAdjust.STOPPED) else it }
        },
    )

    /** NovaService started (ICC): Driftwood was stopped during a move and the car never got its 0: sent now (only the 0). */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext
        app = c
        if (!lateStops.pending && prefs(c).getBoolean(K_LATE, false)) lateStops.begin()
        if (!owedStop.owed && !prefs(c).getBoolean(K_OWED, false)) return
        owedStop.restore()
        owedStop.markLate()        // lateness from before the restart is unknown: play safe and send the 0 twice
        log("a move was left on (Driftwood stopped before the 0 went out): stopping it")
        lateStops.begin()          // ... and it may come later than both
        owedStop.sendNow()
    }

    /** Done / the screen left, asked for this session (read by the engine at each check). */
    @Volatile private var pendingStop: SteeringAdjust.End? = null

    /** Starts one session on its own thread (nothing when one runs). Nothing moves yet. The card follows [session]. */
    @Synchronized fun start() { begin(null) }

    internal val previewAllowed: Boolean get() = org.oceanlive.nova.BuildConfig.WHEEL_RECALL && WheelValidation.complete

    /** [still]: asked all the while; false (another driver, another screen): it stops. */
    @Synchronized internal fun recall(target: WheelTarget, still: () -> Boolean = { true }): Boolean {
        if (LiveCamera.open.value || !previewAllowed || !still() || app?.let { org.oceanlive.nova.Platform.isIcc(it) } != true ||
            !DriverPositions.parked() || demo() || owedStop.owed) return false
        return begin(target, still)
    }

    private fun begin(target: WheelTarget?, still: () -> Boolean = { true }): Boolean {
        if (sessionState.value.active) return false
        // a move that was never answered may still come: nothing new before its last 0
        if (lateStops.pending) { sessionState.value = Session(false, null, SteeringAdjust.outcomeText(SteeringAdjust.Outcome.Refused("Couldn't adjust"))); return false }
        pendingStop = null
        synchronized(early) { takes = false }
        sessionState.value = Session(true, null, null)
        currentRecall.value = target?.let { Progress(it) }
        adjusting = true
        Thread({
            val seek = target?.let {
                val local = runCatching { app?.getSharedPreferences("wheelRates", Context.MODE_PRIVATE) }.getOrNull()
                WheelSeek(it, clock(), WheelRates(local), ::log)
            }
            val status: (SteeringAdjust.Move?) -> Unit = { m -> sessionState.value = Session(true, m, null) }
            val o = try {
                if (seek == null) engine.run({ pendingStop }, status, ::takesPresses)
                else if (!VhalBridge.available()) SteeringAdjust.Outcome.Refused("Vehicle data unavailable.")
                else engine.recall(seek, { pendingStop ?: if (still() && !LiveCamera.open.value) null else SteeringAdjust.End.CANCELLED }, status) { c -> currentRecall.value = Progress(seek.target, c) }
            } catch (t: Throwable) {
                log("couldn't run: $t"); SteeringAdjust.Outcome.Refused("Couldn't adjust")
            } finally {
                adjusting = false
                synchronized(early) { takes = false }
            }
            val result = if (o is SteeringAdjust.Outcome.Ended && o.offSent && o.end == SteeringAdjust.End.DONE)
                seek?.result?.result?.line else null
            currentRecall.value = null
            sessionState.value = Session(false, null, result ?: SteeringAdjust.outcomeText(o))
            if (owedStop.owed) owedStop.sendNow()
        }, "steering-adjust").apply { isDaemon = true; start() }
        return true
    }

    /** Ends the running session (Done, the screen left); nothing when none runs. */
    fun stop(why: SteeringAdjust.End) {
        if (sessionState.value.active && pendingStop == null) {
            pendingStop = why; ring()
            // the session's own thread may be waiting for the car's answer to the move: the 0 doesn't wait with it (it sends its own too)
            if (currentRecall.value != null) Thread({ VhalBridge.steer(SteeringAdjust.OFF) }, "wheel-stop-now").apply { isDaemon = true; start() }
        }
    }

    /** What the row needs when idle, read once (off the main thread). No bridge read beyond the cached availability. */
    data class Snapshot(val bridgeUp: Boolean, val gear: Gear?, val demo: Boolean) {
        val why: String? get() = SteeringAdjust.disabledWhy(gear, demo)
    }

    fun snapshot(): Snapshot = Snapshot(runCatching { VhalBridge.available() }.getOrDefault(false), gear(), demo())
}

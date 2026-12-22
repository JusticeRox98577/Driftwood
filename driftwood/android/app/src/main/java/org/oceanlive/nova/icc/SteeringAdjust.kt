package org.oceanlive.nova.icc

import android.content.Context
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Car, Controls, "Steering wheel" (ICC only): turns on the head unit's "electric steering column adjust" switch so the
 * car lets the left steering-wheel scroll wheel / pad move the column, the way Fisker's own screen does it. NOT yet
 * tested in the car (docs/vhal-confirmed.md, "Candidates, untested"):
 *
 * - [SWITCH] (ICC_STEERWHLELECADJSWTSTS, 557843749, INT): assumed 1 = adjust mode on, 0 = off. Exact values 0 and 1
 *   only (WriteRules.EXACT); 1 only in Park, never in Demo; 0 in any gear (WriteRules.PULSE_RELEASE, like the charging
 *   buttons' release). The 1 is sent once per tap of Adjust, never repeated by itself.
 * - Read only, to show and log: the column's reach (Y, in/out) and tilt (Z, up/down) statuses ([Y_STS], [Z_STS]) and
 *   positions ([Y_POS], [Z_POS]), every [POLL_MS] while adjust mode is on.
 * - The memory-sync commands ICC_STEERWHLYDIRDATASYNCNCMD / ZDIR (557843747 / 557843748) move the column to stored
 *   positions: never used here.
 * - Adjust mode always ends with a 0 ([End]): Done, after [TIMEOUT_MS], the gear leaving Park or not read, the screen
 *   left, an error. The 0 is tried up to [OFF_TRIES] times; when none got through, or Driftwood was stopped while
 *   adjusting, only the 0 is tried again until the car took it (also after a restart: SteeringAdjustRunner's note).
 * - While it is on, the left scroll wheel and pad keys ([PASS_KEYS]) are not taken by Driftwood (CarKeys.Path), so the
 *   car gets them.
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

    const val ON = 1
    const val OFF = 0
    /** Adjust mode ends by itself after this long. */
    const val TIMEOUT_MS = 60_000L
    /** How often the column is read while adjust mode is on. */
    const val POLL_MS = 500L
    /** How many times the 0 is tried before giving up (and logging it). */
    const val OFF_TRIES = 6

    /** Pure: how long to wait before the owed 0 is tried again after [tries] tries: 5 s, then longer, 1 min at most. */
    fun owedRetryMs(tries: Int): Long = (5_000L shl tries.coerceIn(0, 4)).coerceAtMost(60_000L)

    /** The left scroll wheel (up, down, press) and the left pad's buttons: the car's while adjust mode is on. */
    val PASS_KEYS: Set<Int> = setOf(
        CarKeys.LEFT_WHEEL_UP, CarKeys.LEFT_WHEEL_DOWN, CarKeys.LEFT_WHEEL_PRESS,
        CarKeys.LEFT_PAD_OUTER, CarKeys.LEFT_PAD_OTHER, CarKeys.LEFT_PAD_INNER,
    )

    /** The same left pad when its buttons come through the bridge poll (CarButtonsRunner): the car's while adjust mode is on. */
    val PASS_BUTTONS: Set<CarButtons.Button> = setOf(
        CarButtons.Button.LEFT_UP, CarButtons.Button.LEFT_DOWN, CarButtons.Button.LEFT_LEFT, CarButtons.Button.LEFT_RIGHT,
    )

    /** Pure: whether polled button [b] is left to the car (adjust mode on, and one of [PASS_BUTTONS]). */
    fun passesButton(b: CarButtons.Button, adjusting: Boolean): Boolean = adjusting && b in PASS_BUTTONS

    /** What the column reports; null: not read. */
    data class Column(val yPos: Int?, val zPos: Int?, val ySts: Int?, val zSts: Int?) {
        companion object { val UNREAD = Column(null, null, null, null) }
    }

    enum class End(val log: String) {
        DONE("Done pressed"),
        TIMEOUT("60 s passed"),
        LEFT_PARK("the gear left Park"),
        GEAR_UNKNOWN("the gear can't be read"),
        DEMO("Demo is on"),
        LEFT("the screen was left"),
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
     * Pure: why adjust mode must end now ([startedMs]: when the 1 went out), or null to keep it on. Checked every
     * [POLL_MS]. A [stop] asked for (Done, the screen left) comes first.
     */
    fun endReason(nowMs: Long, startedMs: Long, gear: Gear?, demo: Boolean, stop: End?): End? = when {
        stop != null -> stop
        demo -> End.DEMO
        gear == null || gear == Gear.UNKNOWN -> End.GEAR_UNKNOWN
        gear != Gear.P -> End.LEFT_PARK
        nowMs - startedMs >= TIMEOUT_MS -> End.TIMEOUT
        else -> null
    }

    /** Pure: whether key [code] goes to the car untouched (adjust mode on, and one of [PASS_KEYS]). */
    fun passesKey(code: Int, adjusting: Boolean): Boolean = adjusting && code in PASS_KEYS

    /** Pure: a reply as a whole number ("OK 12" -> 12); an error, a bare OK or a non-number: null. */
    fun parseInt(r: VhalBridge.Result?): Int? {
        val v = (r as? VhalBridge.Result.Ok)?.value?.trim() ?: return null
        return v.toDoubleOrNull()?.takeIf { it.isFinite() && kotlin.math.abs(it) < 1_000_000 }?.let { Math.round(it).toInt() }
    }

    /** Pure: the four replies (in [READS] order) as a [Column]. */
    fun column(replies: List<VhalBridge.Result?>): Column =
        Column(parseInt(replies.getOrNull(0)), parseInt(replies.getOrNull(1)), parseInt(replies.getOrNull(2)), parseInt(replies.getOrNull(3)))

    /** Pure: a position changed from [before] (both read). */
    fun moved(before: Column, now: Column): Boolean =
        (before.yPos != null && now.yPos != null && before.yPos != now.yPos) ||
            (before.zPos != null && now.zPos != null && before.zPos != now.zPos)

    /** Pure: one line for the log and the screen. */
    fun describe(c: Column): String =
        "reach ${c.yPos ?: "not read"} (status ${c.ySts ?: "not read"}), tilt ${c.zPos ?: "not read"} (status ${c.zSts ?: "not read"})"

    sealed class Outcome {
        data class Refused(val why: String) : Outcome()
        /** The 1 couldn't be sent; [offSent]: the 0 went out afterwards all the same. */
        data class WriteFailed(val offSent: Boolean) : Outcome()
        /** Adjust mode ran and ended for [end]; [moved]: a position changed; [offSent]: the 0 went out. */
        data class Ended(val end: End, val moved: Boolean, val offSent: Boolean, val before: Column, val after: Column) : Outcome()
    }

    const val ADJUSTING = "Adjusting: use the left scroll wheel to move the wheel"
    const val STARTING = "Turning on adjust…"
    const val NOT_CONFIRMED = "(not confirmed on this car yet)"
    const val OFF_FAILED = ". Adjust mode couldn't be turned off: check the car"
    const val INFO = "Not yet tested in the car. Park only; ends by itself after 60 s."

    /** Pure: the line shown after adjust mode ends. */
    fun outcomeText(o: Outcome): String = when (o) {
        is Outcome.Refused -> o.why
        is Outcome.WriteFailed -> "Couldn't turn on adjust" + (if (o.offSent) "" else OFF_FAILED)
        is Outcome.Ended -> {
            val head = when (o.end) {
                End.DONE -> "Done"
                End.TIMEOUT -> "Adjust ended after 60 s"
                End.LEFT_PARK, End.GEAR_UNKNOWN -> "Adjust ended: the car isn't in Park"
                End.DEMO -> "Adjust ended: Demo is on"
                End.LEFT -> "Adjust ended"
                End.ERROR -> "Adjust ended after an error"
            }
            head + (if (o.moved) "" else " $NOT_CONFIRMED") + (if (o.offSent) "" else OFF_FAILED)
        }
    }
}

/**
 * One adjust session (icc/SteeringAdjust.kt), with the car behind plain functions so the whole sequence is unit-tested
 * (SteeringAdjustTest). [run] blocks (off the main thread) until adjust mode ends; [requestStop] ends it from any
 * thread. One session at a time. The 0 always goes out once a 1 was tried, even after an error. Every step is logged.
 */
class SteeringAdjustEngine(
    private val read: () -> SteeringAdjust.Column,
    private val write: (Int) -> Boolean,
    private val gear: () -> Gear?,
    private val demo: () -> Boolean,
    private val mainThread: () -> Boolean,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val log: (String) -> Unit,
    /** Told true right before the 1 goes out and false once a 0 got through: whether the car is still owed a 0. */
    private val owed: (Boolean) -> Unit = {},
) {
    private val busy = AtomicBoolean(false)
    @Volatile private var stop: SteeringAdjust.End? = null
    /** Adjust mode is on (or being turned on/off): the left scroll wheel and pad go to the car. */
    @Volatile var adjusting = false
        private set

    /** Ends a running session at its next check (within [SteeringAdjust.POLL_MS]); nothing when none runs. */
    fun requestStop(why: SteeringAdjust.End) {
        if (busy.get() && stop == null) stop = why
    }

    /** [stopSignal]: an end asked for from outside (the runner's Done / screen left), checked with [requestStop]'s. */
    fun run(stopSignal: () -> SteeringAdjust.End? = { null }, onSample: (SteeringAdjust.Column) -> Unit = {}): SteeringAdjust.Outcome {
        val gate = when {
            mainThread() -> "Not on the main thread"
            else -> SteeringAdjust.disabledWhy(runCatching(gear).getOrNull(), runCatching(demo).getOrDefault(true))
        }
        if (gate != null) { log("Adjust refused: $gate"); return SteeringAdjust.Outcome.Refused(gate) }
        if (!busy.compareAndSet(false, true)) return SteeringAdjust.Outcome.Refused("Already adjusting")
        stop = null
        try {
            val before = runCatching(read).getOrDefault(SteeringAdjust.Column.UNREAD)
            log("before: ${SteeringAdjust.describe(before)}")
            onSample(before)
            var last = before
            var moved = false
            var end: SteeringAdjust.End = SteeringAdjust.End.ERROR
            var offSent = false
            adjusting = true
            try {
                log("write ${SteeringAdjust.SWITCH}=${SteeringAdjust.ON} (adjust on)")
                owed(true)
                if (!write(SteeringAdjust.ON)) {
                    // the 1 may have reached the car anyway (a reply timeout reads as a failure): turn it off
                    log("write ${SteeringAdjust.ON} failed, sending the 0 anyway")
                    offSent = off()
                    return SteeringAdjust.Outcome.WriteFailed(offSent)
                }
                val started = now()
                while (true) {
                    val e = SteeringAdjust.endReason(now(), started, runCatching(gear).getOrNull(),
                        runCatching(demo).getOrDefault(true), stop ?: runCatching(stopSignal).getOrNull())
                    if (e != null) { end = e; break }
                    sleep(SteeringAdjust.POLL_MS)
                    val c = read()
                    last = c
                    onSample(c)
                    if (!moved && SteeringAdjust.moved(before, c)) {
                        moved = true
                        log("the column moved: ${SteeringAdjust.describe(c)}")
                    }
                }
            } catch (t: Throwable) {
                end = SteeringAdjust.End.ERROR
                log("error while adjusting: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                // whatever happened after the 1 was tried: adjust mode goes back off (the WriteFailed path did already)
                if (!offSent) offSent = off()
                adjusting = false
            }
            val after = runCatching(read).getOrDefault(last)
            if (!moved && SteeringAdjust.moved(before, after)) moved = true
            log("ended (${end.log}); before: ${SteeringAdjust.describe(before)}; after: ${SteeringAdjust.describe(after)}; " +
                (if (moved) "the column moved" else "no position change ${SteeringAdjust.NOT_CONFIRMED}") +
                (if (offSent) "" else "; the 0 couldn't be sent"))
            return SteeringAdjust.Outcome.Ended(end, moved, offSent, before, after)
        } finally {
            adjusting = false
            stop = null
            busy.set(false)
        }
    }

    /** Turns adjust mode off: the 0, tried again a few times if the bridge refused it (never the 1). */
    private fun off(): Boolean {
        repeat(SteeringAdjust.OFF_TRIES) { i ->
            log("write ${SteeringAdjust.SWITCH}=${SteeringAdjust.OFF} (adjust off)" + if (i > 0) " (try ${i + 1})" else "")
            if (runCatching { write(SteeringAdjust.OFF) }.getOrDefault(false)) { runCatching { owed(false) }; return true }
            log("write ${SteeringAdjust.OFF} failed (try ${i + 1})")
            if (i < SteeringAdjust.OFF_TRIES - 1 && runCatching { sleep(SteeringAdjust.POLL_MS) }.isFailure) {
                Thread.currentThread().interrupt()   // keep trying without waiting; the interrupt is kept for the caller
            }
        }
        log("couldn't send the 0 after ${SteeringAdjust.OFF_TRIES} tries: adjust mode may still be on, check the car; trying on")
        return false
    }
}

/** The real car for [SteeringAdjustEngine]: VhalBridge (VhalProps entries only), the head unit's gear, DriveLog. */
object SteeringAdjustRunner {
    private const val TAG = "SteeringAdjust"

    /** Whether adjust mode is on now (read by the car keys on every key: a plain field, no bridge call). */
    @Volatile var adjusting: Boolean = false
        private set

    /** What the row shows while a session runs: the live column, the line under it. */
    data class Session(val active: Boolean, val column: SteeringAdjust.Column?, val message: String?)
    private val sessionState = MutableStateFlow(Session(false, null, null))
    val session: StateFlow<Session> get() = sessionState

    private val props: List<VhalProps.Prop> by lazy { SteeringAdjust.READS.mapNotNull { VhalProps.byName[it] } }

    fun readColumn(): SteeringAdjust.Column =
        if (props.size != SteeringAdjust.READS.size) SteeringAdjust.Column.UNREAD
        else SteeringAdjust.column(VhalBridge.readBatch(props))

    private fun log(m: String) { runCatching { Log.i(TAG, m) }; runCatching { DriveLog.add("Steering: $m") } }

    fun gear(): Gear? = runCatching { VhalBridge.gear() }.getOrNull()
    fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    private val engine: SteeringAdjustEngine by lazy {
        SteeringAdjustEngine(
            read = ::readColumn,
            write = { v -> VhalProps.byName[SteeringAdjust.SWITCH]?.let { VhalBridge.writeProp(it, v.toString()).isOk } ?: false },
            gear = ::gear,
            demo = ::demo,
            mainThread = { runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false) },
            now = { android.os.SystemClock.elapsedRealtime() },
            sleep = { Thread.sleep(it) },
            log = ::log,
            owed = ::note,
        )
    }

    private const val K_OWED = "steerAdjustOffOwed"
    @Volatile private var app: Context? = null
    /** A 1 went out (or may have) and no 0 got through since; kept over a restart ([atServiceStart]). */
    @Volatile private var offOwed = false
    private var offThread: Thread? = null

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** On disk before the 1 goes out, so Driftwood ending in between still knows. */
    private fun note(owed: Boolean) {
        offOwed = owed
        app?.let { c -> runCatching { prefs(c).edit().apply { if (owed) putBoolean(K_OWED, true) else remove(K_OWED) }.commit() } }
    }

    /** NovaService started (ICC): Driftwood was stopped while adjusting and the car never got its 0: sent now (never a 1). */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext
        app = c
        if (!offOwed && !prefs(c).getBoolean(K_OWED, false)) return
        offOwed = true
        log("adjust mode was left on (Driftwood stopped before the 0 went out): turning it off")
        sendOwedOff()
    }

    /** Tries the 0 (only the 0) until the car took it; a session that runs sends its own. */
    @Synchronized private fun sendOwedOff() {
        if (offThread?.isAlive == true) return
        offThread = Thread({
            var tries = 0
            while (offOwed) {
                if (!sessionState.value.active && runCatching { VhalBridge.available() }.getOrDefault(false)) {
                    val p = VhalProps.byName[SteeringAdjust.SWITCH] ?: break
                    if (!sessionState.value.active && runCatching { VhalBridge.writeProp(p, SteeringAdjust.OFF.toString()).isOk }.getOrDefault(false)) {
                        note(false)
                        log("adjust mode turned off")
                        break
                    }
                }
                if (runCatching { Thread.sleep(SteeringAdjust.owedRetryMs(tries++)) }.isFailure) break
            }
        }, "steering-adjust-off").apply { isDaemon = true; start() }
    }

    /** Done / the screen left, asked for this session (read by the engine at each check). */
    @Volatile private var pendingStop: SteeringAdjust.End? = null

    /** Starts one session on its own thread (nothing when one runs). The row follows it through [session]. */
    @Synchronized fun start() {
        if (sessionState.value.active) return
        pendingStop = null
        sessionState.value = Session(true, null, SteeringAdjust.STARTING)
        adjusting = true   // from before the 1: a scroll the car acts on at once is never taken
        Thread({
            val o = try {
                engine.run({ pendingStop }) { c -> sessionState.value = Session(true, c, SteeringAdjust.ADJUSTING) }
            } catch (t: Throwable) {
                log("couldn't run: $t"); SteeringAdjust.Outcome.Refused("Couldn't adjust")
            } finally {
                adjusting = false
            }
            sessionState.value = Session(false, sessionState.value.column, SteeringAdjust.outcomeText(o))
            if (offOwed) sendOwedOff()
        }, "steering-adjust").apply { isDaemon = true; start() }
    }

    /** Ends the running session (Done, the screen left); nothing when none runs. */
    fun stop(why: SteeringAdjust.End) {
        if (sessionState.value.active && pendingStop == null) pendingStop = why
    }

    /** What the row needs when idle, read once (off the main thread). No bridge read beyond the cached availability. */
    data class Snapshot(val bridgeUp: Boolean, val gear: Gear?, val demo: Boolean) {
        val why: String? get() = SteeringAdjust.disabledWhy(gear, demo)
    }

    fun snapshot(): Snapshot = Snapshot(runCatching { VhalBridge.available() }.getOrDefault(false), gear(), demo())
}

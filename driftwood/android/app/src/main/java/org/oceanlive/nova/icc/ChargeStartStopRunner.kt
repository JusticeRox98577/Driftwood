package org.oceanlive.nova.icc

import android.os.Looper
import android.util.Log
import org.oceanlive.nova.icc.ChargeStartStop.Action
import org.oceanlive.nova.icc.ChargeStartStop.Outcome
import org.oceanlive.nova.icc.ChargeStartStop.State
import org.oceanlive.nova.link.Gear
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One press of Stop or Start charging (icc/ChargeStartStop.kt), with the car behind plain functions so the whole
 * sequence is unit-tested (ChargeStartStopEngineTest). [read]: the car's charging state; [write]: one head-unit command
 * through VhalBridge.writeProp (true: the bridge said OK). One press at a time; refused on the main thread, outside
 * Park, in Demo, and when the car's state doesn't fit the press. The button always goes back to 0 once a 1 was tried,
 * even after an error. Nothing is ever repeated by itself. Every step is logged.
 */
class ChargeStartStopEngine(
    private val read: () -> State,
    private val write: (String, Int) -> Boolean,
    private val parked: () -> Boolean,
    private val demo: () -> Boolean,
    private val mainThread: () -> Boolean,
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
    private val log: (String) -> Unit,
) {
    private val busy = AtomicBoolean(false)

    private fun gate(): String? = when {
        mainThread() -> "Not on the main thread"
        demo() -> "Not in Demo"
        !parked() -> "Only in Park"
        else -> null
    }

    fun press(a: Action): Outcome {
        gate()?.let { log("${a.label} refused: $it"); return Outcome.Refused(it) }
        if (!busy.compareAndSet(false, true)) return Outcome.Refused("Busy, try again")
        try {
            val before = read()
            ChargeStartStop.notApplicable(a, before)?.let {
                log("${a.label} refused: $it (${ChargeStartStop.describe(before)})")
                return Outcome.Refused(it)
            }
            log("${a.label}: before: ${ChargeStartStop.describe(before)}")
            var released = false
            var attempted = false
            var releaseTried = false
            try {
                for (p in ChargeStartStop.pulsePlan()) {
                    log("${a.label}: write ${a.setProp}=${p.value}")
                    if (p.value != ChargeStartStop.RELEASE) {
                        attempted = true
                        if (!write(a.setProp, p.value)) {
                            // the 1 may have reached the car anyway (a reply timeout reads as a failure): end the press
                            log("${a.label}: write ${p.value} failed, sending the release anyway")
                            releaseTried = true
                            released = release(a)
                            return Outcome.WriteFailed("the car's bridge refused the press", released)
                        }
                    } else {
                        releaseTried = true
                        released = release(a)
                    }
                    if (p.holdMs > 0) sleep(p.holdMs)
                }
            } finally {
                // an exception between the 1 and the 0 (the hold, a write): the button still goes back to 0
                if (attempted && !releaseTried) released = release(a)
            }
            val samples = ArrayList<State>()
            val until = now() + ChargeStartStop.WATCH_MS
            while (now() < until) {
                sleep(ChargeStartStop.POLL_MS)
                val s = read()
                samples += s
                if (ChargeStartStop.followed(a, before, s)) break
            }
            val ok = ChargeStartStop.confirmed(a, before, samples)
            val codes = ChargeStartStop.codesSeen(samples)
            log("${a.label}: ${if (ok) "confirmed" else "not confirmed"} after ${samples.size} reads; " +
                "state code before ${before.status ?: "not read"}, seen after $codes; " +
                "last: ${samples.lastOrNull()?.let(ChargeStartStop::describe) ?: "nothing read"}")
            return Outcome.Sent(ok, released, before.status, codes)
        } finally {
            busy.set(false)
        }
    }

    /** Ends the press: the 0, tried again a few times if the bridge refused it (never the 1). */
    private fun release(a: Action): Boolean {
        repeat(RELEASE_TRIES) { i ->
            if (runCatching { write(a.setProp, ChargeStartStop.RELEASE) }.getOrDefault(false)) return true
            log("${a.label}: write 0 failed (try ${i + 1})")
            if (i < RELEASE_TRIES - 1 && runCatching { sleep(ChargeStartStop.POLL_MS) }.isFailure) {
                Thread.currentThread().interrupt()   // keep trying without waiting; the interrupt is kept for the caller
            }
        }
        return false
    }

    companion object {
        const val RELEASE_TRIES = 6
    }
}

/** The real car for [ChargeStartStopEngine]: VhalBridge (VhalProps entries only), the head unit's gear, DriveLog. */
object ChargeStartStopRunner {
    private const val TAG = "ChargeStartStop"

    private fun number(name: String): Double? {
        val p = VhalProps.byName[name] ?: return null
        return ChargeStartStop.parseNumber(VhalBridge.read(p))
    }

    private fun int(name: String): Int? = number(name)?.let { Math.round(it).toInt() }

    /** The car's charging state, read now (off the main thread: VhalBridge refuses it there). */
    fun readState(): State = State(
        powerKw = number(ChargeStartStop.POWER),
        cable = int(ChargeStartStop.CABLE),
        status = int(ChargeStartStop.STATUS),
        lamp = int(ChargeStartStop.LAMP),
        connectLamp = int(ChargeStartStop.CONNECT_LAMP),
    )

    /** Whether the head unit reads Park now (its own gear, speed 0, never Demo; unknown is not Park). */
    fun parked(): Boolean = runCatching { VhalBridge.gear() == Gear.P }.getOrDefault(false)

    fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    val engine: ChargeStartStopEngine by lazy {
        ChargeStartStopEngine(
            read = ::readState,
            write = { name, v -> VhalProps.byName[name]?.let { VhalBridge.writeProp(it, v.toString()).isOk } ?: false },
            parked = ::parked,
            demo = ::demo,
            mainThread = { runCatching { Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false) },
            now = { android.os.SystemClock.elapsedRealtime() },
            sleep = { Thread.sleep(it) },
            log = { m -> runCatching { Log.i(TAG, m) }; runCatching { DriveLog.add("Charging: $m") } },
        )
    }

    /** What the Charging section and the quick settings tile show, read once (off the main thread). */
    data class Snapshot(val state: State, val parked: Boolean, val demo: Boolean) {
        val button: Action? get() = ChargeStartStop.button(state)
        val why: String? get() = ChargeStartStop.disabledWhy(parked, demo)
        val stopTile: Boolean get() = ChargeStartStop.showStopTile(state, parked, demo)
    }

    fun snapshot(): Snapshot = Snapshot(readState(), parked(), demo())
}

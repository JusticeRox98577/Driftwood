package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.Move
import kotlin.math.abs
import kotlin.math.sign

/** Both axes must come from a saved profile. Never fill an absent value with zero. */
internal class WheelTarget private constructor(val tilt: Int, val reach: Int) {
    companion object {
        fun from(profile: CarProfileModel.Profile): WheelTarget? {
            val p = DriverPositions.saved(profile)
            return WheelTarget(p[PositionAxis.TILT] ?: return null, p[PositionAxis.REACH] ?: return null)
        }
    }
}

internal enum class RecallResult(val line: String) {
    ARRIVED("The wheel is at the saved position."),
    CLOSE("The wheel is close. Finish adjusting by hand."),
    STALLED("The position didn’t change. Check the wheel."),
    WRONG_WAY("The wheel moved unexpectedly. Check its position."),
    LIMIT("Adjustment limit reached. Finish by hand."),
    UNREAD("Couldn’t verify the steering wheel position.")
}

/** One session. The engine supplies monotonic time and only samples between moves. */
internal class WheelSeek(val target: WheelTarget, started: Long) {
    sealed interface Step
    data class Pulse(val move: Move, val ms: Long) : Step
    data object Wait : Step
    data class Finished(val result: RecallResult) : Step

    val deadline = started + 45_000
    private var sampleAfter = started
    private var first: Column? = null
    private var previous: Column? = null
    private var tilt = true
    private var count = 0
    private var stalls = 0
    private var direction = 0
    private var reversed = false
    private var moving = false
    var result: Finished? = null
        private set
    fun expire() = finish(RecallResult.LIMIT)

    fun ready(now: Long) = !moving && now >= sampleAfter

    fun stopped(now: Long) {
        moving = false
        first = null
        sampleAfter = now + 700
    }

    private fun finish(outcome: RecallResult) = Finished(outcome).also { result = it }

    fun step(c: Column, now: Long): Step {
        result?.let { return it }
        if (now >= deadline) return finish(RecallResult.LIMIT)
        if (!ready(now)) return Wait
        val y = c.yPos ?: return finish(RecallResult.UNREAD)
        val z = c.zPos ?: return finish(RecallResult.UNREAD)
        if (y !in 0..100 || z !in 0..100 || c.ySts == null || c.zSts == null) return finish(RecallResult.UNREAD)
        sampleAfter = now + 100
        if (c.ySts != 0 || c.zSts != 0) {
            first = null
            return Wait
        }
        if (first != c) {
            first = c
            return Wait
        }

        previous?.let { p ->
            val dy = y - requireNotNull(p.yPos)
            val dz = z - requireNotNull(p.zPos)
            val delta = if (tilt) dy else dz
            if (delta * direction <= -3 || abs(if (tilt) dz else dy) >= 3) return finish(RecallResult.WRONG_WAY)
            stalls = if (delta == 0) stalls + 1 else 0
            if (stalls >= 3) return finish(RecallResult.STALLED)
        }
        val dy = target.tilt - y
        val dz = target.reach - z
        if (tilt && abs(dy) <= 2) {
            tilt = false
            count = 0
            stalls = 0
            direction = 0
            reversed = false
        }
        if (!tilt && abs(dy) > 2) return finish(RecallResult.WRONG_WAY)
        val diff = if (tilt) dy else dz
        if (abs(diff) <= 2) return finish(RecallResult.ARRIVED)
        if (direction != 0 && direction != diff.sign) {
            if (reversed) return finish(if (abs(diff) <= 4) RecallResult.CLOSE else RecallResult.LIMIT)
            reversed = true
        }
        val ms = ((abs(diff) - 1) * 100L).coerceAtLeast(250L).plus(stalls * 100L).coerceAtMost(1000L)
        if (count >= 12 || now + ms > deadline) return finish(RecallResult.LIMIT)
        direction = diff.sign
        count++
        previous = c
        moving = true
        // Tilt decreases upward. Reach direction remains a simulator assumption pending hardware validation.
        val move = if (tilt) (if (diff < 0) Move.UP else Move.DOWN) else (if (diff > 0) Move.OUT else Move.IN)
        return Pulse(move, ms)
    }
}

/** Reach direction, stop timing and controller behaviour on process loss are still unverified.
 * Keep the powered action unavailable even to owner builds until those checks are reviewed. */
internal object WheelValidation {
    const val complete = false
}

/** Backstop for a stalled loop, not an independent hardware cutoff. The regular
 * OFF still runs and is the only one allowed to clear a persisted stop. */
internal class PulseGuard(delayMs: Long, stop: () -> Unit) {
    @Volatile var expired = false
        private set
    private var armed = true
    private val job = timer.schedule({
        synchronized(this) {
            if (armed) {
                expired = true
                runCatching(stop)
            }
        }
    }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Synchronized fun disarm(): Boolean {
        armed = false
        job.cancel(false)
        return expired
    }

    companion object {
        private val timer by lazy {
            java.util.concurrent.ScheduledThreadPoolExecutor(1) { r ->
                Thread(r, "wheel-stop").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
        }
    }
}

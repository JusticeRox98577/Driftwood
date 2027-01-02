package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.SteeringAdjust.Column
import org.oceanlive.nova.icc.SteeringAdjust.Move
import kotlin.math.abs
import kotlin.math.sign

/** Both axes must come from a saved profile. Never fill an absent value with zero. */
internal class WheelTarget private constructor(val tilt: Int, val reach: Int) {
    companion object {
        fun from(profile: CarProfileModel.Profile): WheelTarget? = of(DriverPositions.saved(profile))
        fun of(p: PositionValues): WheelTarget? {
            val tilt = p[PositionAxis.TILT]?.takeIf { it in 0..100 } ?: return null
            val reach = p[PositionAxis.REACH]?.takeIf { it in 0..100 } ?: return null
            return WheelTarget(tilt, reach)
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

/**
 * Local column characteristics: [Rate.speed] in counts a second, and [Rate.extra], what a move goes beyond speed x time. That is less than
 * nothing: it takes longer to start than it runs on. Measured in a car on 2027-01-01 (position read 13 times a second): tilt 17.4, reach
 * 14.4 a second, the same both ways; 0.25 s does nothing, 0.35 s one count, 3.19 s 42. Each move with enough feedback trains its direction.
 */
internal class WheelRates(private val prefs: android.content.SharedPreferences? = null) {
    data class Rate(val speed: Float, val extra: Float, val seen: Int = 0)
    private val rates = mutableMapOf<Move, Rate>()
    private fun start(m: Move) = if (m == Move.UP || m == Move.DOWN) Rate(17.4f, -4.9f) else Rate(14.4f, -3.9f)
    fun rate(m: Move) = rates.getOrPut(m) {
        val p = prefs ?: return@getOrPut start(m)
        val r = Rate(p.getFloat("2.speed.$m", 0f), p.getFloat("2.extra.$m", 0f), p.getInt("2.seen.$m", 0))
        if (r.seen > 0 && r.speed in SPEED && r.extra in EXTRA) r else start(m)
    }

    /** A move of [ms] that went [went] counts; [speed]: as it was seen on the way, null: too short to tell. */
    fun learn(m: Move, ms: Long, went: Int, speed: Float?) {
        val old = rate(m)
        if (speed != null && speed !in SPEED) return
        val part = 1f / (old.seen + 1).coerceAtMost(3)
        val v = if (speed == null) old.speed else old.speed + (speed - old.speed) * part
        val extra = went - v * ms / 1000f
        if (extra !in EXTRA) return
        val r = Rate(v, old.extra + (extra - old.extra) * part, if (speed == null) old.seen else old.seen + 1)
        rates[m] = r
        if (r.seen > 0) prefs?.edit()?.putFloat("2.speed.$m", r.speed)?.putFloat("2.extra.$m", r.extra)?.putInt("2.seen.$m", r.seen)?.apply()
    }

    private companion object { val SPEED = 7f..26f; val EXTRA = -10f..5f }
}

/**
 * One session. Tilt goes first and reach right after it, each in one move; then, at rest, both are looked at together, and what is still
 * off is put right. Only two equal readings at rest start such a round.
 */
internal class WheelSeek(val target: WheelTarget, started: Long, private val rates: WheelRates = WheelRates(), private val log: (String) -> Unit = {}) {
    sealed interface Step
    data class Pulse(val move: Move, val ms: Long) : Step
    data object Wait : Step
    data class Finished(val result: RecallResult) : Step

    companion object {
        /** The car tells a new position every 0.2 to 0.5 s while the column moves (0.76 s in an older recording): twice that is no wheel that moves. */
        const val STALL_MS = 1_500L
        /** Without any answer for so long the move ends. */
        const val UNREAD_MS = 1_000L
        /** From the stop to the first look: the place it came to is told within 0.51 s. */
        const val SETTLE_MS = 700L
        /** From one axis' stop to the other's start. */
        const val NEXT_MS = 200L
        /** A short move may not get the column going at all, so so many in a row may change nothing. */
        const val STALLS = 3
        /** The shortest move that does something, and the longest: the whole way takes 7 s. */
        const val LEAST_MS = 300L
        const val MOST_MS = 8_500L
        private const val MOST_AGAIN_MS = 1_500L
        /** One move and so many corrections on an axis. */
        private const val CORRECTIONS = 3
    }

    private inner class Axis(val tilt: Boolean) {
        val goal = if (tilt) target.tilt else target.reach
        fun of(c: Column) = if (tilt) c.yPos!! else c.zPos!!
        fun move(diff: Int) = if (tilt) (if (diff < 0) Move.UP else Move.DOWN) else (if (diff > 0) Move.OUT else Move.IN)
        /** Moves so far, and those of them in a row that changed nothing. */
        var count = 0
        var stalls = 0
        var direction = 0
        var reversed = false
    }

    /** One move of this round. */
    private class Leg(val axis: Axis, val move: Move, val from: Int, val direction: Int, val ms: Long) {
        var began = 0L
        var ended = 0L
        var lastRead = 0L
        var lastChange = 0L
        /** When the first change was seen, and how far it was by then: the speed is taken from there to the last one. */
        var firstChange = 0L
        var firstDistance = 0
        var distance = 0
        /** Where the other axis stands. One that has just been moved is still told late: it counts from [otherFrom] on. */
        var other: Int? = null
        var otherFrom = 0L
        fun started(now: Long) { began = now; lastRead = now; lastChange = now; firstChange = 0L; firstDistance = 0; distance = 0 }
    }

    val deadline = started + 45_000
    private val tilt = Axis(true)
    private val reach = Axis(false)
    private var sampleAfter = started
    private var first: Column? = null
    /** The reading this round was planned from. */
    private var base: Column? = null
    private val legs = mutableListOf<Leg>()
    private var next: Axis? = null
    private var leg: Leg? = null
    private var stopEarly = false
    var result: Finished? = null
        private set
    fun expire() = finish(RecallResult.LIMIT)
    private fun finish(outcome: RecallResult) = Finished(outcome).also { result = it }

    fun started(now: Long) { leg?.started(now); stopEarly = false }

    private fun Column.whole() = yPos != null && zPos != null && yPos in 0..100 && zPos in 0..100 && ySts != null && zSts != null

    /** Only the engine consumes samples. A slow or stale reader can never extend a move. */
    fun observe(c: Column, at: Long) {
        val l = leg ?: return
        if (!c.whole()) { finish(RecallResult.UNREAD); return }
        val here = l.axis.of(c)
        val progress = l.direction * (here - l.from)
        val other = (if (l.axis.tilt) reach else tilt).of(c)
        if (at >= l.otherFrom && l.other == null) l.other = other
        if (progress < l.distance || at >= l.otherFrom && l.other?.let { abs(other - it) >= 2 } == true) { finish(RecallResult.WRONG_WAY); return }
        if (progress > l.distance) {
            l.lastChange = at
            if (l.distance == 0) { l.firstChange = at; l.firstDistance = progress }
        }
        l.distance = progress
        l.lastRead = at
        // it is further by now than it says
        if (l.direction * (l.axis.goal - here) <= 0) stopEarly = true
    }

    fun mustStop(now: Long): Boolean {
        val l = leg
        if (l != null && result == null) {
            if (now - l.lastRead >= UNREAD_MS) finish(RecallResult.UNREAD)
            else if (now - l.lastChange >= STALL_MS) finish(RecallResult.STALLED)
        }
        return stopEarly || result != null
    }

    /** Whether the next [step] goes by a new reading; the second axis of a round doesn't. */
    val looks: Boolean get() = next == null

    fun ready(now: Long) = leg == null && now >= sampleAfter

    fun stopped(now: Long, confirmed: Long = now) {
        leg?.ended = now
        leg = null
        first = null
        sampleAfter = confirmed + if (next != null) NEXT_MS else SETTLE_MS
    }

    private fun go(a: Axis, from: Int, now: Long): Step {
        val diff = a.goal - from
        val way = diff.sign
        if (a.direction != 0 && a.direction != way) {
            if (a.reversed) return finish(if (abs(diff) <= 4) RecallResult.CLOSE else RecallResult.LIMIT)
            a.reversed = true
        }
        val move = a.move(diff)
        val rate = rates.rate(move)
        val ms = ((abs(diff) - rate.extra) * 1000 / rate.speed).toLong()
            .coerceIn(LEAST_MS, if (a.count == 0) MOST_MS - STALLS * 100L else MOST_AGAIN_MS) + a.stalls * 100L
        // one that changed nothing doesn't count as a correction
        if (a.count - a.stalls > CORRECTIONS || now + ms + 300 > deadline) return finish(RecallResult.LIMIT)
        a.direction = way
        a.count++
        val l = Leg(a, move, from, way, ms).apply { started(now) }
        if (legs.isEmpty()) l.other = (if (a.tilt) reach else tilt).of(base!!) else l.otherFrom = now + SETTLE_MS
        legs += l
        leg = l
        stopEarly = false
        return Pulse(move, ms)
    }

    /** What the moves of the round did, at rest. Null: nothing is wrong. */
    private fun judge(c: Column): Step? {
        val b = base ?: return null
        for (a in listOf(tilt, reach)) {
            val l = legs.firstOrNull { it.axis === a }
            if (l == null) { if (abs(a.of(c) - a.of(b)) >= 2) return finish(RecallResult.WRONG_WAY); continue }
            val went = l.direction * (a.of(c) - l.from)
            val ms = l.ended - l.began
            val speed = if (l.firstChange > 0 && l.lastChange - l.firstChange >= 1_200) 1000f * (l.distance - l.firstDistance) / (l.lastChange - l.firstChange) else null
            log("${l.move.label.lowercase()} $ms ms: $went of ${abs(a.goal - l.from)}" + (speed?.let { ", %.1f a second".format(java.util.Locale.US, it) } ?: ""))
            if (went < l.distance - 1 || went < 0) return finish(RecallResult.WRONG_WAY)
            a.stalls = if (went == 0) a.stalls + 1 else 0
            if (went == 0 && (ms > MOST_AGAIN_MS + STALLS * 100L || a.stalls >= STALLS)) return finish(RecallResult.STALLED)
            if (went > 0 && ms >= 600) rates.learn(l.move, ms, went, speed)
        }
        legs.clear()
        return null
    }

    fun step(c: Column, now: Long): Step {
        result?.let { return it }
        if (now >= deadline) return finish(RecallResult.LIMIT)
        if (!ready(now)) return Wait
        // the other axis, right away: where it stands was read at rest, and nothing has moved it since
        next?.let { a -> next = null; return go(a, a.of(base!!), now) }
        if (!c.whole()) return finish(RecallResult.UNREAD)
        sampleAfter = now + 100
        if (c.ySts != 0 || c.zSts != 0) { first = null; return Wait }
        if (first != c) { first = c; return Wait }
        judge(c)?.let { return it }
        base = c
        val off = listOf(tilt, reach).filter { abs(it.goal - it.of(c)) > 2 }
        if (off.isEmpty()) return finish(RecallResult.ARRIVED)
        // (one on its way back by a little: both get what they need, one after the other)
        next = off.getOrNull(1)
        return go(off[0], off[0].of(c), now)
    }
}

/** A process death also kills both timers. Keep recall private and repay the persisted OFF at startup. */
internal object WheelValidation {
    const val complete = true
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

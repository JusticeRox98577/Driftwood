package org.oceanlive.nova.cluster

import kotlin.math.abs

/**
 * How the map on the driver display moves: it turns slowly and only for real turns, and it draws less often when the
 * processor is busy, so that speed and lights always come first. Pure: give it the bearing and how late the screen's own
 * frames come.
 */
class MapPace {
    /** How often the map draws, frames a second. */
    enum class Level(val fps: Int) { FULL(30), EASY(15), SLOW(6), REST(2) }

    var level: Level = Level.FULL
        private set
    private var calmSince: Long? = null
    private val late = ArrayDeque<Double>()

    /**
     * One look at the screen: a frame asked for came [lateMs] later. The middle one of the last few counts, so a single late
     * frame changes nothing. Slower at once, quicker again only after [CALM_MS] without a late one, one step at a time.
     */
    fun frame(lateMs: Double, nowMs: Long): Level {
        late.addLast(lateMs)
        while (late.size > LOOKS) late.removeFirst()
        if (late.size < LOOKS) return level
        val want = levelFor(late.sorted()[late.size / 2])
        when {
            want.ordinal > level.ordinal -> { level = want; calmSince = null }
            want.ordinal < level.ordinal -> {
                val s = calmSince ?: nowMs.also { calmSince = it }
                if (nowMs - s >= CALM_MS) { level = Level.entries[level.ordinal - 1]; calmSince = nowMs }
            }
            else -> calmSince = null
        }
        return level
    }

    private var bearing: Double? = null
    private var bearingAt = 0L

    /**
     * The map's bearing for a position whose road goes [to] (null: not known): the last one while the car stands or the
     * difference is small, else on its way there by at most [DEG_PER_S], the short way round.
     */
    fun turn(to: Double?, speedMps: Double, nowMs: Long): Double? {
        val from = bearing
        val dt = (nowMs - bearingAt).coerceIn(0, 2_000) / 1000.0
        bearingAt = nowMs
        if (to == null) return from
        if (from == null) { bearing = norm(to); return bearing }
        if (speedMps < STANDING_MPS) return from
        val d = ((to - from) % 360 + 540) % 360 - 180
        if (abs(d) < IGNORED_DEG) return from
        val step = DEG_PER_S * dt
        bearing = norm(if (abs(d) <= step) to else from + (if (d > 0) step else -step))
        return bearing
    }

    private fun norm(b: Double) = (b % 360 + 360) % 360

    companion object {
        const val LOOKS = 5
        const val CALM_MS = 10_000L
        /** A quarter turn takes three seconds. */
        const val DEG_PER_S = 30.0
        /** The road's little bends don't move the map. */
        const val IGNORED_DEG = 3.0
        const val STANDING_MPS = 1.5

        /** Two frames of 60 a second are nothing; a third of a second is a screen that hangs. */
        fun levelFor(lateMs: Double): Level = when {
            lateMs < 40 -> Level.FULL
            lateMs < 90 -> Level.EASY
            lateMs < 250 -> Level.SLOW
            else -> Level.REST
        }
    }
}

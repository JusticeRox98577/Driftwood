package org.oceanlive.nova.road

import kotlin.math.abs

/**
 * Whether the picture has left and right the right way round, asked of the car itself (pure, unit-tested:
 * RoadSideCheckTest). Its blind spot warning comes by name, for the left or for the right; an object's side is a sign.
 * So while the car warns on one side and the only object near us is drawn on the other, the two don't fit. One such
 * moment says little (a car that just left, another that comes); after [ENOUGH] warnings that nearly all say the same,
 * [saw] gives one line for the Drive log, either way. It changes nothing by itself: the switch is the driver's.
 */
class RoadSideCheck {
    private var same = 0
    private var other = 0
    /** The side of the warning that is on (+1 left, -1 right, 0 none), counted once however long it stays. */
    private var warning = 0
    private var warnedAt = Long.MIN_VALUE / 2
    private var askedAt = Long.MIN_VALUE / 2
    private var said = false

    /** Whether the warnings are worth a read now: something is near us, on one side only, and the last look is a while ago. */
    fun due(objects: List<RoadObject>, nowMs: Long): Boolean =
        !said && nowMs - askedAt >= ASK_MS && nearSide(objects) != 0

    /** The warnings read at [nowMs], [left] and [right] (null: not read), with the [objects] drawn then. A line for the Drive log, or null. */
    fun saw(left: Int?, right: Int?, objects: List<RoadObject>, nowMs: Long): String? {
        askedAt = nowMs
        val near = nearSide(objects)
        if (said || near == 0 || left == null || right == null) return null
        val on = when { left in WARNS && right !in WARNS -> 1; right in WARNS && left !in WARNS -> -1; else -> 0 }
        val known = on == warning && nowMs - warnedAt < NEW_AFTER_MS
        warning = on
        if (on == 0) return null
        warnedAt = nowMs
        if (known) return null
        if (on == near) same++ else other++
        return when {
            other >= ENOUGH && other >= ENOUGH * same -> { said = true; swappedLine(other, same) }
            same >= ENOUGH && same >= ENOUGH * other -> { said = true; rightLine(same) }
            else -> null
        }
    }

    /** From the beginning again (the switch was moved: what was counted before says nothing about the picture now). */
    fun reset() { same = 0; other = 0; warning = 0; warnedAt = Long.MIN_VALUE / 2; askedAt = Long.MIN_VALUE / 2; said = false }

    companion object {
        /** The codes of a warning (0: none). */
        val WARNS = 1..3
        /** This many warnings, and at least this many times as many as say the opposite. */
        const val ENOUGH = 3
        /** The warnings are looked at this often at most (one short read), and only while something is near on one side. */
        const val ASK_MS = 1_000L
        /** The same side warned again after this long without: another warning. */
        const val NEW_AFTER_MS = 5_000L
        /** Near us: in the next lanes, beside us or a little behind (m; + ahead). */
        val NEAR_LONG_M = -20f..5f
        val NEAR_LAT_M = 1.2f..5.5f

        /** The one side with something near us (+1 left, -1 right); 0 when there is nothing, or something on both. */
        fun nearSide(objects: List<RoadObject>): Int {
            var side = 0
            for (o in objects) {
                if (o.longM !in NEAR_LONG_M || abs(o.latM) !in NEAR_LAT_M) continue
                val s = if (o.latM > 0f) 1 else -1
                if (side != 0 && side != s) return 0
                side = s
            }
            return side
        }

        fun swappedLine(other: Int, same: Int) = "Road view: left and right look swapped. $other blind spot warnings came on the side where it showed no car, " +
            "$same on the side of the car. The switch is in Settings, Road view"
        fun rightLine(same: Int) = "Road view: left and right are as they should be, by $same blind spot warnings"
    }
}

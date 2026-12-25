package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.ClimateProgram.Part

/**
 * Whether a driver's saved climate may go out by itself as they get in: known by their phone (profile/Profiles.kt) or by a key
 * (icc/CarProfiles.kt). Pure but for its own memory (OwnClimateTest).
 *
 * What somebody in the car wanted always comes first. Nothing goes out while the windshield defrost is on or isn't read, while MAX
 * A/C or one of the two programs runs, or once anybody changed the climate since the start, here or on the car's own keys.
 * After a dark screen it goes out only when the car had really been left. While the climate is off it waits, as each press
 * would switch it on.
 *
 * [byHand]: how often somebody had set the climate when this began (VhalBridge.byHand). [woke]: the screen came on again,
 * the car didn't start. [done]: at this start one went out already, or somebody set the climate, before Driftwood ended and
 * started again.
 */
class OwnClimate(private val byHand: Int, private val woke: Boolean = false, private val done: Boolean = false) {
    enum class Next { SEND, WAIT, LEAVE }

    /**
     * One look at the car: the climate as it reads ([now]; empty: no answer) at [at] (ms), what runs, how often it was set by
     * hand and by itself so far, whether a run in Fisker's app for a start is to come or goes on ([starts]), and whether the driver's door is open or was
     * since the screen went dark ([door]).
     */
    data class Look(val at: Long, val now: Map<Part, Double>, val runs: Boolean = false, val byHand: Int = 0, val alone: Int = 0, val starts: Boolean = false, val door: Boolean = false)

    /** The climate it started from, once it had settled. */
    private var first: Map<Part, Double>? = null
    /** Until then the readings are still the car's own: it starts, or follows what went out by itself. */
    private var settlesAt = Long.MIN_VALUE / 2
    private var alone: Int? = null
    private var left: Boolean = !woke
    private var seen = false

    /** What the last look said, and why it is left alone. */
    var next = Next.WAIT
        private set
    var why = ""
        private set

    fun look(l: Look): Next { next = decide(l); return next }

    private fun decide(l: Look): Next {
        why = ""
        if (done) return leave("settled at this start already")
        if (l.byHand != byHand) return leave("somebody set the climate")
        if (l.door) left = true
        if (Part.FAN !in l.now) return Next.WAIT
        val off = ClimateProgram.off(l.now)
        if (!seen) { seen = true; if (off) left = true }
        if (!left) return leave("nobody had left the car")
        val moves = l.starts || off || alone?.let { it != l.alone } == true
        alone = l.alone
        if (moves) { first = null; settlesAt = l.at + SETTLE_MS }
        if (l.at < settlesAt) { if (off) why = "the climate is off"; return Next.WAIT }
        val was = first ?: l.now.also { first = it }
        return when {
            l.runs -> leave("MAX A/C or a program runs")
            l.now[Part.FRONT] == 1.0 -> leave("the windshield defrost is on")
            changed(was, l.now) -> leave("somebody set the climate")
            Part.FRONT !in l.now -> { why = "the windshield defrost isn't read"; Next.WAIT }
            else -> Next.SEND
        }
    }

    private fun leave(words: String): Next { why = words; return Next.LEAVE }

    companion object {
        /** So long the car's readings may lag behind a command, or still change as the climate comes on. */
        const val SETTLE_MS = 5_000L

        /**
         * Pure: whether somebody changed the climate between [was] and [now]. A reading that is missing says nothing; what AUTO or the
         * windshield defrost move by themselves counts only without them, and a fan that stood may just be starting.
         */
        fun changed(was: Map<Part, Double>, now: Map<Part, Double>): Boolean {
            fun differs(p: Part) = was[p] != null && now[p] != null && !ClimateProgram.same(p, was[p], now[p])
            if (listOf(Part.FRONT, Part.REAR, Part.AUTO, Part.DRIVER, Part.PASSENGER).any(::differs)) return true
            val manual = listOf(was, now).all { it[Part.AUTO] == 0.0 && it[Part.FRONT] == 0.0 }
            return manual && (listOf(Part.AC, Part.RECIRC, Part.AIR).any(::differs) || was[Part.FAN] != 0.0 && differs(Part.FAN))
        }
    }
}

package org.oceanlive.nova.nav.guide

/**
 * When to say what: Valhalla's own sentences (verbal_alert / verbal_pre / verbal_post, already in the driver's language
 * and units), timed by distance and speed. Each prompt is spoken at most once per maneuver.
 *  - alert: about 2 km ahead above 90 km/h, 1 km at 50-90 km/h, 300 m in town; skipped when the pre prompt is near anyway.
 *    Valhalla's alert has no distance in it, so (in English) it starts with one: "In 300 meters, turn right onto …",
 *    or a driver could take an earlier side street or exit
 *  - pre: about 10 s before the maneuver, never closer than 40 m (300 m for motorway exits and merges, in case the
 *    speed is unknown); when the maneuver after it follows within ~10 s and 150 m, "Then …" is added (the second one
 *    is then not announced again)
 *  - post ("Continue for 12 kilometers"): just after a maneuver, only when the next one is more than 2 km away
 *  - arrival: the destination's pre sentence once the engine says arrived; a charging stop on the way only gets an alert
 *    ("In 300 meters, you will arrive at your charging stop"): NavSession says what to do once the car is there
 * Pure; [next] returns at most one sentence per fix.
 */
class PromptScheduler(
    private val route: NavRoute,
    announceStart: Boolean = true,
    private val imperial: Boolean = false,
    /** Valhalla speaks the device's language; the distance prefix is English only. */
    private val english: Boolean = true,
) {
    private val spoken = HashSet<Int>()
    private var startPending = announceStart
    /** The last pre prompt [next] returned: its maneuver and sentence (NavSession says it again if it was cut off). */
    var lastPre: Pair<Int, String>? = null
        private set

    private fun key(idx: Int, kind: Int) = idx * 4 + kind
    private fun done(idx: Int, kind: Int) = key(idx, kind) in spoken
    private fun mark(idx: Int, kind: Int) { spoken.add(key(idx, kind)) }

    fun next(s: GuidanceState): String? {
        val steps = route.steps
        if (steps.isEmpty()) return null
        val v = s.speedMps
        if (s.arrived) {
            val last = steps.size - 1
            if (done(last, ARRIVED)) return null
            mark(last, ARRIVED)
            return steps.lastOrNull { ManeuverMap.isDestination(it.type) }?.verbalPre ?: "You have arrived."
        }
        if (s.offRoute) return null   // never read out a maneuver of a route the car has left
        if (startPending) {
            startPending = false
            mark(0, PRE)
            val first = steps[0].verbalPre ?: steps[0].instruction.ifBlank { null }
            // a maneuver right away: say that instead of "drive north"
            val nt = if (s.nextIdx >= 0) steps[s.nextIdx].type else ""
            if (s.nextIdx < 0 || s.distToNextM > preDistance(v, nt) + 50) return first
        }
        val n = s.nextIdx
        val d = s.distToNextM
        if (n >= 0) {
            val step = steps[n]
            val pre = preDistance(v, step.type)
            val arrival = ManeuverMap.isArrival(step.type)
            if (!done(n, PRE) && d <= pre) {
                mark(n, PRE)
                val alertDone = done(n, ALERT)
                mark(n, ALERT)
                // an arrival's pre sentence is "You have arrived": keep it for the arrival; say the alert now
                // (no alert sentence: say nothing now rather than "You have arrived" early), and never the next leg's start
                if (arrival) return if (alertDone) null else alertOf(step)?.let { withDistance(d, it) }
                val text = step.verbalPre ?: step.instruction.ifBlank { null } ?: return null
                return (text + thenCue(n, v)).also { lastPre = n to it }
            }
            if (!done(n, ALERT) && d <= alertDistance(v, step.type)) {
                mark(n, ALERT)
                if (d > pre + 50) alertOf(step)?.let { return withDistance(d, it) }
            }
        }
        // just past a maneuver: the post sentence when the road ahead is long
        val cur = if (n >= 0) n - 1 else steps.size - 1
        if (cur >= 0 && !done(cur, POST) && s.alongM - route.stepM[cur] >= POST_AFTER_M) {
            mark(cur, POST)
            val p = steps[cur].verbalPost
            if (p != null && (n < 0 || d > POST_MIN_NEXT_M)) return p
        }
        return null
    }

    /** " Then turn right onto Main Street." when maneuver [n]+1 follows within ~10 s; marks it as announced. */
    private fun thenCue(n: Int, v: Double): String {
        val steps = route.steps
        if (n + 1 >= steps.size) return ""
        val gap = route.stepM[n + 1] - route.stepM[n]
        if (gap > mergeWindow(v)) return ""
        val nx = steps[n + 1]
        val t = (alertOf(nx) ?: nx.verbalPre ?: nx.instruction).trim().ifBlank { return "" }
        // the second maneuver has been announced: no separate alert or pre for it
        mark(n + 1, ALERT); mark(n + 1, PRE)
        val sep = if (thenNeedsStop(steps[n].verbalPre ?: steps[n].instruction)) ". " else " "
        return sep + "Then " + t.replaceFirstChar { it.lowercaseChar() }
    }

    /** The alert sentence; for a stop on the way (always a charging stop) not Valhalla's "your destination" (English only). */
    private fun alertOf(s: NavStep): String? = if (english && isStop(s)) STOP_ALERT else s.verbalAlert

    /** "In 300 meters, turn right onto Oak Avenue." (English only; other languages keep Valhalla's sentence). */
    private fun withDistance(d: Double, alert: String): String {
        if (!english) return alert
        return "In ${NavFormat.spokenDistance(d, imperial)}, " + alert.trim().replaceFirstChar { it.lowercaseChar() }
    }

    private fun thenNeedsStop(s: String) = !s.trimEnd().let { it.endsWith(".") || it.endsWith("!") || it.endsWith("?") }

    companion object {
        const val PRE = 0
        const val ALERT = 1
        const val POST = 2
        const val ARRIVED = 3
        const val PRE_SECONDS = 10.0
        const val PRE_MIN_M = 40.0
        const val POST_AFTER_M = 20.0
        const val POST_MIN_NEXT_M = 2000.0
        const val MERGE_S = 10.0
        const val MERGE_MIN_M = 60.0
        const val STOP_ALERT = "You will arrive at your charging stop."
        /** Never merge maneuvers further apart than this: after a motorway exit the car slows and needs its own prompt. */
        const val MERGE_MAX_M = 150.0
        /** Motorway maneuvers get the pre prompt at least this far ahead, even when the speed is unknown. */
        const val PRE_MIN_HIGHWAY_M = 300.0

        /**
         * A pre prompt for maneuver [idx] that was cut off (the mic opened, Cancel) is worth saying again only while
         * that maneuver is still the next one and more than [PRE_MIN_M] away.
         */
        fun worthRepeating(idx: Int, s: GuidanceState): Boolean =
            !s.arrived && !s.offRoute && s.nextIdx == idx && s.distToNextM > PRE_MIN_M

        /** Pre prompt distance: ~10 s at the current speed, at least 40 m (300 m for motorway exits and merges). */
        fun preDistance(speedMps: Double, type: String = ""): Double =
            maxOf(if (ManeuverMap.isHighway(type)) PRE_MIN_HIGHWAY_M else PRE_MIN_M, speedMps * PRE_SECONDS)

        private fun isStop(s: NavStep) = ManeuverMap.isArrival(s.type) && !ManeuverMap.isDestination(s.type)

        /**
         * The maneuver said with [n] as "Then …" (it follows within [mergeWindow]), for the banner's "Then" chip; null
         * when there is none (nor at a charging stop, where the next leg's start is no turn to get ready for).
         */
        fun thenIndex(route: NavRoute, n: Int, speedMps: Double): Int? {
            if (n < 0 || n + 1 >= route.steps.size || isStop(route.steps[n])) return null
            return if (route.stepM[n + 1] - route.stepM[n] <= mergeWindow(speedMps)) n + 1 else null
        }

        /** Maneuvers this close together are said as one sentence ("… Then turn left"). */
        fun mergeWindow(speedMps: Double): Double = minOf(MERGE_MAX_M, maxOf(speedMps * MERGE_S, MERGE_MIN_M))

        /** Alert distance by road speed; motorway exits and merges get at least 1 km. */
        fun alertDistance(speedMps: Double, type: String): Double {
            val base = when {
                speedMps > 90 / 3.6 -> 2000.0
                speedMps > 50 / 3.6 -> 1000.0
                else -> 300.0
            }
            return if (ManeuverMap.isHighway(type)) maxOf(base, 1000.0) else base
        }
    }
}

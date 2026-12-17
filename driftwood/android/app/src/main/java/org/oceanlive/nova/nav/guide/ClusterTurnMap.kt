package org.oceanlive.nova.nav.guide

import kotlin.math.abs

/**
 * One snapshot of the next turn for the car's own driver display (the ICC's cluster proxy, docs/icc-cluster-nav.md):
 * the maneuver icon [code], the distance as the cluster shows it ([distance] number, [unit] code), the next road and
 * the exit number when the step has one. Equal snapshots are not sent again (except the slow refresh).
 */
data class ClusterTurn(val code: Byte, val distance: String, val unit: Byte, val road: String, val exit: String?)

/**
 * Nova's route to the cluster's maneuver codes (docs/icc-cluster-nav.md §4). Pure, no Android. Every choice the car
 * test may overturn (which U-turn code is which side, the roundabout direction, the motorway exit codes) is here and
 * only here, behind [Options].
 */
object ClusterTurnMap {
    /** The car test switches (docs §10). Defaults follow the stock firmware's reading. */
    data class Options(
        /** Swap the two U-turn codes (CoastPlay's reading instead of the stock firmware's). */
        val swapUTurn: Boolean = false,
        /** Use the other rotation's roundabout codes (even for right-hand traffic, odd for left-hand). */
        val swapRoundabout: Boolean = false,
        /** Motorway exits as the off-ramp codes 28 / 27 instead of bear right 18 / bear left 22. */
        val offRampCodes: Boolean = false,
    )

    // Maneuver codes (navTrunEvent), docs §1.3.
    const val STRAIGHT: Byte = 0
    const val KEEP_RIGHT: Byte = 17
    const val BEAR_RIGHT: Byte = 18
    const val TURN_RIGHT: Byte = 19
    const val SHARP_RIGHT: Byte = 20
    const val KEEP_LEFT: Byte = 21
    const val BEAR_LEFT: Byte = 22
    const val TURN_LEFT: Byte = 23
    const val SHARP_LEFT: Byte = 24
    /** Stock firmware reading (right-hand traffic sends 26): 26 is the U-turn to the left, 25 to the right. Car test. */
    const val UTURN_LEFT: Byte = 26
    const val UTURN_RIGHT: Byte = 25
    const val OFF_RAMP_LEFT: Byte = 27
    const val OFF_RAMP_RIGHT: Byte = 28
    const val DEST_LEFT: Byte = 30
    const val DEST_RIGHT: Byte = 31
    const val DEST_AHEAD: Byte = 32
    const val WAYPOINT_LEFT: Byte = 33
    const val WAYPOINT_RIGHT: Byte = 34
    const val WAYPOINT_AHEAD: Byte = 35
    const val FERRY: Byte = 36

    /** Roundabout exits, counter-clockwise codes (right-hand traffic); clockwise is the same plus 1. */
    enum class RoundaboutExit(val ccw: Int) {
        SHARP_RIGHT(1), RIGHT(3), BEAR_RIGHT(5), STRAIGHT(7), BEAR_LEFT(9), LEFT(11), SHARP_LEFT(13), BACK(15);

        /** The same exit seen from the other side of the road (left and right swap). */
        fun mirrored(): RoundaboutExit = when (this) {
            SHARP_RIGHT -> SHARP_LEFT; RIGHT -> LEFT; BEAR_RIGHT -> BEAR_LEFT
            SHARP_LEFT -> SHARP_RIGHT; LEFT -> RIGHT; BEAR_LEFT -> BEAR_RIGHT
            STRAIGHT -> STRAIGHT; BACK -> BACK
        }
    }

    /** Longest road name and exit text sent (the cluster's field widths are unknown: docs §10.5). */
    const val ROAD_MAX = 48
    const val EXIT_MAX = 8
    /** Shape segments shorter than this give no usable bearing. */
    const val MIN_SEGMENT_M = 3.0
    /** How many shape points to walk over looking for a segment of [MIN_SEGMENT_M]. */
    private const val WALK_POINTS = 5

    /**
     * The snapshot for guidance state [s] on [route], or null when nothing should be shown (arrived, no steps).
     * [rightHandTraffic]: the side of the road the car drives on (roundabout direction).
     */
    fun of(route: NavRoute, s: GuidanceState, imperial: Boolean, rightHandTraffic: Boolean, o: Options = Options()): ClusterTurn? {
        if (s.arrived || route.steps.isEmpty()) return null
        val idx = if (s.nextIdx >= 0) s.nextIdx.coerceAtMost(route.steps.size - 1) else route.steps.size - 1
        val step = route.steps[idx]
        val code = codeAt(route, idx, rightHandTraffic, o)
        val (number, unit) = NavFormat.distanceParts(s.distToNextM, imperial)
        return ClusterTurn(code, number, unit, road(step), exit(step))
    }

    /** The code for step [idx] of [route] (roundabouts from the route's geometry). */
    fun codeAt(route: NavRoute, idx: Int, rightHandTraffic: Boolean, o: Options = Options()): Byte {
        val type = route.steps[idx].type
        return if (type == "roundabout_enter" || type == "roundabout_exit") roundabout(route, idx, rightHandTraffic, o)
        else code(type, o)
    }

    /** The code for a maneuver word that is not a roundabout (docs §4.2). Anything unknown is straight (0). */
    fun code(type: String, o: Options = Options()): Byte = when (type) {
        "stay_right" -> KEEP_RIGHT
        "stay_left" -> KEEP_LEFT
        "slight_right" -> BEAR_RIGHT
        "slight_left" -> BEAR_LEFT
        "right" -> TURN_RIGHT
        "left" -> TURN_LEFT
        "sharp_right" -> SHARP_RIGHT
        "sharp_left" -> SHARP_LEFT
        "exit_right", "ramp_right" -> if (o.offRampCodes) OFF_RAMP_RIGHT else BEAR_RIGHT
        "exit_left", "ramp_left" -> if (o.offRampCodes) OFF_RAMP_LEFT else BEAR_LEFT
        "uturn_left" -> if (o.swapUTurn) UTURN_RIGHT else UTURN_LEFT
        "uturn_right" -> if (o.swapUTurn) UTURN_LEFT else UTURN_RIGHT
        "destination" -> DEST_AHEAD
        "destination_left" -> DEST_LEFT
        "destination_right" -> DEST_RIGHT
        "waypoint" -> WAYPOINT_AHEAD
        "waypoint_left" -> WAYPOINT_LEFT
        "waypoint_right" -> WAYPOINT_RIGHT
        else -> if (type.startsWith("ferry") && !type.endsWith("exit")) FERRY else STRAIGHT
    }

    /** The cluster code for a roundabout exit in the given traffic ([Options.swapRoundabout] flips the rotation). */
    fun roundaboutCode(exit: RoundaboutExit, rightHandTraffic: Boolean, o: Options = Options()): Byte {
        val counterClockwise = rightHandTraffic != o.swapRoundabout
        return (exit.ccw + if (counterClockwise) 0 else 1).toByte()
    }

    /** The exit for an angle [a] in degrees (−180..180, positive = to the right), by our own thresholds (docs §4.3). */
    fun exitForAngle(a: Double): RoundaboutExit {
        val m = abs(a)
        val right = a > 0
        return when {
            m < 25 -> RoundaboutExit.STRAIGHT
            m < 65 -> if (right) RoundaboutExit.BEAR_RIGHT else RoundaboutExit.BEAR_LEFT
            m < 120 -> if (right) RoundaboutExit.RIGHT else RoundaboutExit.LEFT
            m < 165 -> if (right) RoundaboutExit.SHARP_RIGHT else RoundaboutExit.SHARP_LEFT
            else -> RoundaboutExit.BACK
        }
    }

    /** The exit from the exit count alone (right-hand traffic; mirrored for left-hand), or straight across without one. */
    fun exitForCount(count: Int?, rightHandTraffic: Boolean): RoundaboutExit {
        val rht = when {
            count == null || count < 1 -> return RoundaboutExit.STRAIGHT
            count == 1 -> RoundaboutExit.RIGHT
            count == 2 -> RoundaboutExit.STRAIGHT
            count == 3 -> RoundaboutExit.LEFT
            else -> RoundaboutExit.SHARP_LEFT
        }
        return if (rightHandTraffic) rht else rht.mirrored()
    }

    /**
     * The roundabout code for step [idx] (a roundabout_enter, or a roundabout_exit while inside: then its enter's).
     * From the angle between the way in and the way out on Nova's own shape, else the exit count, else straight across.
     */
    fun roundabout(route: NavRoute, idx: Int, rightHandTraffic: Boolean, o: Options = Options()): Byte {
        val steps = route.steps
        val enter = if (steps[idx].type == "roundabout_enter") idx
            else (idx - 1 downTo 0).firstOrNull { steps[it].type == "roundabout_enter" }
                ?.takeIf { e -> (e + 1 until idx).none { steps[it].type == "roundabout_exit" } }
        val exit = if (steps[idx].type == "roundabout_exit") idx
            else enter?.let { e -> (e + 1 until steps.size).firstOrNull { steps[it].type == "roundabout_exit" || steps[it].type == "roundabout_enter" } }
                ?.takeIf { steps[it].type == "roundabout_exit" }
        val angle = if (enter != null && exit != null) exitAngle(route, steps[enter].shapeIndex, steps[exit].shapeIndex) else null
        val r = if (angle != null) exitForAngle(angle)
            else exitForCount(enter?.let { steps[it].roundaboutExit } ?: steps[idx].roundaboutExit, rightHandTraffic)
        return roundaboutCode(r, rightHandTraffic, o)
    }

    /**
     * The turn from the way into the roundabout (the segment ending at shape point [inAt]) to the way out (the segment
     * starting at [outAt]), −180..180 with positive to the right; null when either segment is shorter than
     * [MIN_SEGMENT_M] (a few points further are tried first) or off the shape.
     */
    fun exitAngle(route: NavRoute, inAt: Int, outAt: Int): Double? {
        val n = route.size
        if (inAt !in 1 until n || outAt !in 0 until n - 1) return null
        val from = (inAt - 1 downTo maxOf(0, inAt - WALK_POINTS)).firstOrNull {
            NavGeo.distanceM(route.lat[it], route.lon[it], route.lat[inAt], route.lon[inAt]) >= MIN_SEGMENT_M
        } ?: return null
        val to = (outAt + 1..minOf(n - 1, outAt + WALK_POINTS)).firstOrNull {
            NavGeo.distanceM(route.lat[outAt], route.lon[outAt], route.lat[it], route.lon[it]) >= MIN_SEGMENT_M
        } ?: return null
        val bIn = NavGeo.bearing(route.lat[from], route.lon[from], route.lat[inAt], route.lon[inAt])
        val bOut = NavGeo.bearing(route.lat[outAt], route.lon[outAt], route.lat[to], route.lon[to])
        return normalise(bOut - bIn)
    }

    /** Degrees to −180..180 (exactly 180 stays 180). */
    fun normalise(d: Double): Double {
        val x = ((d % 360.0) + 360.0) % 360.0
        return if (x > 180.0) x - 360.0 else x
    }

    /** The next road: the street, else the sign's "toward" text, else empty; never the instruction sentence. */
    fun road(step: NavStep): String {
        val s = step.street.trim().ifEmpty { step.exitToward?.trim().orEmpty() }
        return s.take(ROAD_MAX)
    }

    /** The exit number, only for exit, ramp and roundabout steps that have one. */
    fun exit(step: NavStep): String? {
        val t = step.type
        if (!(t.startsWith("exit") || t.startsWith("ramp") || t.startsWith("roundabout"))) return null
        return step.exitNumber?.trim()?.takeIf { it.isNotEmpty() }?.take(EXIT_MAX)
    }
}

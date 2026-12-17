package org.oceanlive.nova.nav.guide

import org.oceanlive.nova.nav.Turn

/**
 * The gateway's maneuver words (Valhalla's types, maps.ts MANEUVER_TYPES) to Nova's [Turn] arrows, and the lane
 * words to a [Turn] for the lane strip. Pure; anything unknown is "straight".
 */
object ManeuverMap {
    fun turn(type: String): Turn = when (type) {
        "destination", "destination_right", "destination_left",
        "waypoint", "waypoint_right", "waypoint_left" -> Turn.ARRIVE
        "slight_right", "stay_right" -> Turn.SLIGHT_RIGHT
        "slight_left", "stay_left" -> Turn.SLIGHT_LEFT
        "right", "start_right" -> Turn.RIGHT
        "left", "start_left" -> Turn.LEFT
        "sharp_right" -> Turn.SHARP_RIGHT
        "sharp_left" -> Turn.SHARP_LEFT
        "uturn_right", "uturn_left" -> Turn.U_TURN
        "ramp_right", "exit_right" -> Turn.EXIT_RIGHT
        "ramp_left", "exit_left" -> Turn.EXIT_LEFT
        "merge", "merge_right", "merge_left" -> Turn.MERGE
        "roundabout_enter", "roundabout_exit" -> Turn.ROUNDABOUT
        else -> Turn.STRAIGHT   // start, continue, becomes, ramp_straight, stay_straight, ferry…
    }

    fun isArrival(type: String): Boolean = type.startsWith("destination") || type.startsWith("waypoint")

    /** True only for the final destination (not a stop on the way). */
    fun isDestination(type: String): Boolean = type.startsWith("destination")

    /** Motorway-style maneuvers: their alert prompt comes earlier. */
    fun isHighway(type: String): Boolean = type.startsWith("ramp") || type.startsWith("exit") || type.startsWith("merge")

    /** A lane indication word to an arrow. */
    fun laneTurn(indication: String?): Turn = when (indication?.trim()?.lowercase()) {
        "left" -> Turn.LEFT
        "right" -> Turn.RIGHT
        "slight left" -> Turn.SLIGHT_LEFT
        "slight right" -> Turn.SLIGHT_RIGHT
        "sharp left" -> Turn.SHARP_LEFT
        "sharp right" -> Turn.SHARP_RIGHT
        "uturn" -> Turn.U_TURN
        "merge to left", "merge to right" -> Turn.MERGE
        else -> Turn.STRAIGHT
    }

    /** The arrow drawn in a lane: the highlighted one when the lane is valid, else its first. */
    fun laneArrow(l: NavLane): Turn = laneTurn(if (l.valid && l.validIndication != null) l.validIndication else l.indications.firstOrNull())

    /** Show the lane strip only when it helps: at least two lanes and at least one of them not for this route. */
    fun lanesWorthShowing(lanes: List<NavLane>): Boolean = lanes.size >= 2 && lanes.any { !it.valid } && lanes.any { it.valid }
}

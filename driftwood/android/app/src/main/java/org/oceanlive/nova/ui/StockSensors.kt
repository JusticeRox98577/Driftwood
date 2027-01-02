package org.oceanlive.nova.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import org.oceanlive.nova.icc.ParkSensors
import org.oceanlive.nova.icc.ParkSensors.Sensor
import org.oceanlive.nova.icc.ParkSensors.Side

/**
 * The arcs round the car at the top of the Stock look: what the car's 16 parking sensors see (icc/ParkSensors.kt reads
 * them and says which zone and ring). A picture, never a warning: the car's own chimes
 * are that.
 *
 * All in the Ocean's own pixels (1 is 1.25 dp), from the middle of the car's front edge:
 * the car is [CAR_W] wide and [CAR_H] long. Pure but for the drawing.
 */
internal object StockSensors {
    const val CAR_W = 110f
    const val CAR_H = 246f
    const val STROKE = 4.8f
    /** The rings: the farthest one's radius, how far each next one is nearer, and the least one: it stays clear of our car's sides. */
    private const val FAR = 76.7f
    private const val STEP = 11f
    private const val LEAST = 44.3f
    /** The corners' arcs turn about a point this far off the car's axis, and this far behind its front (and ahead of its back). */
    private const val OFF_AXIS = 7.3f
    private const val IN = 43f

    /** Leave room for the full camera target above the separate status row. */
    fun cameraCenterY(height: Float, scale: Float, y: Float) =
        minOf((height - CAR_H * scale) / 2 + y * scale, height - 38f)
    /** A corner zone's arc goes from straight beside the car up to this angle, the middle zone's from there over the nose. */
    private const val CORNER = 62f
    /** Between two of a side's four zones. */
    private const val SIDE_GAP = 4f

    val AMBER = Color(0xFFFFB800)
    /** The ring right at the car. */
    val NEAR = Color(0xFFF16456)

    /** A piece of a ring about ([x], [y]), in degrees clockwise from the right as Canvas counts them. */
    data class Arc(val x: Float, val y: Float, val r: Float, val start: Float, val sweep: Float, val near: Boolean)
    data class Line(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val near: Boolean)
    data class Lit(val arcs: List<Arc>, val lines: List<Line>)

    /** Ring 1 is the nearest, [ParkSensors.RINGS] the farthest. */
    fun radius(ring: Int): Float = maxOf(LEAST, FAR - STEP * (ParkSensors.RINGS - ring))

    /** The rings lit for a zone: from the farthest one in to the zone's own. */
    fun rings(s: Sensor, zone: Int): IntRange = ParkSensors.ring(s, zone)..ParkSensors.RINGS

    /** Everything to draw for what the sensors see ([zones]: 1 the nearest; a sensor that sees nothing isn't in it). */
    fun lit(zones: Map<Sensor, Int>): Lit {
        val arcs = ArrayList<Arc>()
        val lines = ArrayList<Line>()
        for ((s, zone) in zones) for (ring in rings(s, zone)) {
            val r = radius(ring)
            val near = ring == 1
            when (s.side) {
                Side.FRONT, Side.BACK -> {
                    val left = s.index < 2
                    val x = if (left) -OFF_AXIS else OFF_AXIS
                    val front = s.side == Side.FRONT
                    val y = if (front) IN else CAR_H - IN
                    val corner = s.index == 0 || s.index == 3
                    // on the right of the front; the other three quarters are its mirror images
                    val from = if (corner) -CORNER else -90f
                    val sweep = if (corner) CORNER else 90f - CORNER
                    val start = when {
                        front && !left -> from
                        front -> 180f - from - sweep
                        !left -> -from - sweep
                        else -> 180f + from
                    }
                    arcs += Arc(x, y, r, start, sweep, near)
                    // the middle zones run on to the car's axis, so that both together close over the nose
                    if (!corner) { val top = if (front) y - r else y + r; lines += Line(x, top, 0f, top, near) }
                }
                Side.LEFT, Side.RIGHT -> {
                    val x = (OFF_AXIS + r) * if (s.side == Side.LEFT) -1 else 1
                    val part = (CAR_H - 2 * IN) / 4
                    val y = IN + part * s.index
                    lines += Line(x, y + SIDE_GAP / 2, x, y + part - SIDE_GAP / 2, near)
                }
            }
        }
        return Lit(arcs, lines)
    }

    /** Draws [lit] round a car whose front edge has its middle at [front]; [px]: one stock pixel, in pixels here. */
    fun DrawScope.drawSensors(lit: Lit, front: Offset, px: Float) {
        val stroke = Stroke(STROKE * px, cap = StrokeCap.Butt)
        for (a in lit.arcs) {
            val r = a.r * px
            drawArc(if (a.near) NEAR else AMBER, a.start, a.sweep, false, Offset(front.x + a.x * px - r, front.y + a.y * px - r), Size(2 * r, 2 * r), style = stroke)
        }
        for (l in lit.lines) drawLine(if (l.near) NEAR else AMBER, Offset(front.x + l.x0 * px, front.y + l.y0 * px),
            Offset(front.x + l.x1 * px, front.y + l.y1 * px), stroke.width, StrokeCap.Butt)
    }
}

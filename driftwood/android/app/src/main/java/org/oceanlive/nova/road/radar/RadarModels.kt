package org.oceanlive.nova.road.radar

import kotlin.math.cos
import kotlin.math.sin

/**
 * The road users' shapes (pure, unit-tested: RadarModelsTest): smooth bodies "lofted" through a few rounded
 * horizontal outlines (rings) at rising heights, the way a car body narrows from its sills to its beltline and roof.
 * Seen from above and behind, each section between two rings is convex, so its outline on screen is the convex hull of
 * the two projected rings ([Hull]); drawn bottom to top, the upper sections cover the lower ones correctly. No boxes.
 *
 * A ring is 5 numbers, all shares of the vehicle's own size: height (of its height), half width (of half its width),
 * rear and front (of half its length: -1 the rear bumper, +1 the front), corner radius (of the half width).
 */
object RadarModels {
    /** What a part of a body is painted as. */
    enum class Role { BODY_LOW, BODY_UP, DECK, GLASS, ROOF, SHINE, RIDER, BOX, BOX_TOP, TRIM }

    /** One part: the section between rings [a] and [b] (b = -1: ring [a]'s own surface, a cap), painted as [role]. */
    class Part(val a: Int, val b: Int, val role: Role)

    /** A shape: its rings, its parts in drawing order, its wheels and a head (riders, pedestrians). */
    class Model(
        val rings: Array<FloatArray>,
        val parts: Array<Part>,
        /** Wheels: radius (m) and centres along (share of half length); 4 for cars, 2 inline for two-wheelers, 0. */
        val wheelRadiusM: Float,
        val wheelAt: FloatArray,
        val inlineWheels: Boolean,
        /** A head (helmet): along (share of half length), height (share of height), radius (m); radius 0: none. */
        val headAt: Float = 0f, val headUp: Float = 0f, val headRadiusM: Float = 0f,
        /** The ring whose rear end the rear lights sit on, and their height (share of height; < 0: the beltline's). */
        val rearRing: Int = 1, val lampUp: Float = -1f,
        /** Inline wheels' tyre width (m). */
        val tyreM: Float = .12f,
    )

    private fun r(z: Float, hw: Float, rear: Float, front: Float, corner: Float) = floatArrayOf(z, hw, rear, front, corner)

    /** A crossover / SUV, proportioned like the Fisker Ocean: high beltline, short overhangs, a long, flat roof. */
    val SUV = Model(
        rings = arrayOf(
            r(.15f, .86f, -.95f, .95f, .50f),
            r(.36f, 1.0f, -1.0f, 1.0f, .50f),
            r(.55f, .96f, -.97f, .93f, .60f),
            r(.57f, .88f, -.86f, .30f, .45f),
            r(.97f, .72f, -.70f, -.08f, .42f),   // the roof's rear well inside the glass base: a sloped rear window
            r(.975f, .44f, -.56f, -.24f, .60f),
        ),
        parts = arrayOf(Part(0, 1, Role.BODY_LOW), Part(1, 2, Role.BODY_UP), Part(2, -1, Role.DECK), Part(3, 4, Role.GLASS),
            Part(4, -1, Role.ROOF), Part(5, -1, Role.SHINE)),
        wheelRadiusM = .38f, wheelAt = floatArrayOf(-.66f, .68f), inlineWheels = false,
    )

    /** A saloon: lower, with a separate boot. */
    val SEDAN = Model(
        rings = arrayOf(
            r(.12f, .90f, -.95f, .96f, .50f),
            r(.38f, 1.0f, -1.0f, 1.0f, .50f),
            r(.55f, .95f, -.98f, .95f, .60f),
            r(.57f, .86f, -.56f, .26f, .45f),
            r(.98f, .70f, -.32f, -.02f, .40f),
            r(.985f, .44f, -.26f, -.10f, .60f),
        ),
        parts = arrayOf(Part(0, 1, Role.BODY_LOW), Part(1, 2, Role.BODY_UP), Part(2, -1, Role.DECK), Part(3, 4, Role.GLASS),
            Part(4, -1, Role.ROOF), Part(5, -1, Role.SHINE)),
        wheelRadiusM = .34f, wheelAt = floatArrayOf(-.64f, .66f), inlineWheels = false,
    )

    /**
     * A lorry or van: a cab in front of a tall, well-rounded box on a dark chassis. The box is a little narrower than
     * the cab, so from behind the cab's shoulders show beside it; it sits above the wheels (they show under it), with
     * a dark bumper across the back and a lighter rim around a narrower, darker roof.
     */
    val TRUCK = Model(
        rings = arrayOf(
            r(.10f, .96f, .50f, 1.0f, .35f),   // 0 cab sill
            r(.50f, 1.0f, .48f, 1.0f, .35f),   // 1 cab belt
            r(.52f, .90f, .52f, .88f, .30f),   // 2 cab glass base
            r(.80f, .84f, .54f, .76f, .28f),   // 3 cab roof
            r(.06f, .78f, -.97f, .50f, .25f),  // 4 chassis bottom
            r(.25f, .82f, -.97f, .50f, .25f),  // 5 chassis top
            r(.25f, .92f, -1.0f, .46f, .22f),  // 6 box bottom
            r(1.0f, .92f, -1.0f, .46f, .22f),  // 7 box top
            r(1.0f, .76f, -.93f, .38f, .35f),  // 8 box roof (inset)
            r(1.0f, .44f, -.78f, .05f, .60f),  // 9 box roof sheen
            r(.08f, .95f, -1.035f, -.95f, .30f),  // 10 bumper bottom
            r(.17f, .95f, -1.035f, -.95f, .30f),  // 11 bumper top
        ),
        parts = arrayOf(Part(4, 5, Role.TRIM), Part(0, 1, Role.BODY_LOW), Part(1, -1, Role.DECK), Part(2, 3, Role.GLASS),
            Part(3, -1, Role.ROOF), Part(6, 7, Role.BOX), Part(7, -1, Role.ROOF), Part(8, -1, Role.BOX_TOP),
            Part(9, -1, Role.SHINE), Part(10, 11, Role.TRIM)),
        wheelRadiusM = .50f, wheelAt = floatArrayOf(-.70f, .74f), inlineWheels = false,
        rearRing = 6, lampUp = .21f,
    )

    /** A motorcycle and its rider (helmet). */
    val MOTO = Model(
        rings = arrayOf(
            r(.28f, .32f, -.58f, .62f, 1f),
            r(.52f, .42f, -.52f, .56f, 1f),
            r(.52f, .52f, -.28f, .14f, 1f),
            r(.86f, .46f, -.22f, .10f, 1f),
        ),
        parts = arrayOf(Part(0, 1, Role.BODY_UP), Part(1, -1, Role.DECK), Part(2, 3, Role.RIDER)),
        wheelRadiusM = .31f, wheelAt = floatArrayOf(-.66f, .68f), inlineWheels = true,
        headAt = -.04f, headUp = .93f, headRadiusM = .14f,
    )

    /** A bicycle (a frame wedge between big wheels, a handlebar across the front) and its rider, leaning forward. */
    val BIKE = Model(
        rings = arrayOf(
            r(.24f, .16f, -.56f, .56f, 1f),    // 0 frame, low
            r(.46f, .12f, -.34f, .52f, 1f),    // 1 frame, top tube and stem
            r(.60f, 1.0f, .40f, .54f, .40f),   // 2 handlebar
            r(.65f, 1.0f, .40f, .54f, .40f),   // 3
            r(.48f, .46f, -.24f, .18f, 1f),    // 4 rider
            r(.84f, .40f, -.08f, .30f, 1f),    // 5
        ),
        parts = arrayOf(Part(0, 1, Role.TRIM), Part(2, 3, Role.TRIM), Part(4, 5, Role.RIDER)),
        wheelRadiusM = .36f, wheelAt = floatArrayOf(-.60f, .60f), inlineWheels = true,
        headAt = .30f, headUp = .93f, headRadiusM = .12f, tyreM = .16f,
    )

    /** A pedestrian: legs, body, head. */
    val PED = Model(
        rings = arrayOf(
            r(.00f, .45f, -.45f, .45f, 1f),
            r(.48f, .60f, -.60f, .60f, 1f),
            r(.48f, .90f, -.75f, .75f, 1f),
            r(.82f, .82f, -.62f, .62f, 1f),
        ),
        parts = arrayOf(Part(0, 1, Role.BODY_LOW), Part(2, 3, Role.RIDER), Part(3, -1, Role.DECK)),
        wheelRadiusM = 0f, wheelAt = FloatArray(0), inlineWheels = false,
        headAt = 0f, headUp = .91f, headRadiusM = .11f,
    )

    fun of(shape: RadarShape): Model = when (shape) {
        RadarShape.SEDAN -> SEDAN
        RadarShape.SUV -> SUV
        RadarShape.TRUCK -> TRUCK
        RadarShape.MOTO -> MOTO
        RadarShape.BIKE -> BIKE
        RadarShape.PED -> PED
    }

    /** Points per corner of a ring's outline (4 corners: [RING_POINTS] points). */
    const val CORNER_POINTS = 6
    const val RING_POINTS = 4 * CORNER_POINTS
    /** The most points a ring, a section (two rings) or a wheel (two rims) can have. */
    const val MAX_POINTS = 2 * RING_POINTS

    private val cornerCos = FloatArray(CORNER_POINTS) { cos(Math.PI / 2 * it / (CORNER_POINTS - 1)).toFloat() }
    private val cornerSin = FloatArray(CORNER_POINTS) { sin(Math.PI / 2 * it / (CORNER_POINTS - 1)).toFloat() }

    /**
     * Ring [ring] of a vehicle [lengthM] x [widthM] x [heightM] standing at [atLat], [atLong] turned by [yaw] (radians,
     * + = nose to the left), as world points written into [lat], [long] and [up] from [from]. Returns the count
     * ([RING_POINTS]), in order around the outline. No allocation.
     */
    fun ring(ring: FloatArray, lengthM: Float, widthM: Float, heightM: Float, atLat: Float, atLong: Float, yaw: Float,
             lat: FloatArray, long: FloatArray, up: FloatArray, from: Int = 0): Int {
        val z = ring[0] * heightM
        val hw = ring[1] * widthM / 2f
        val rear = ring[2] * lengthM / 2f
        val front = ring[3] * lengthM / 2f
        val cx = (rear + front) / 2f
        val hl = (front - rear) / 2f
        val rad = (ring[4] * hw).coerceAtMost(minOf(hw, hl))
        val c = cos(yaw); val s = sin(yaw)
        var n = from
        // corners: front-left, rear-left, rear-right, front-right (counter-clockwise seen from above, lat to the left)
        for (corner in 0 until 4) {
            val sx = if (corner == 0 || corner == 1) 1f else -1f   // + left
            val sy = if (corner == 0 || corner == 3) 1f else -1f   // + front
            val ox = sx * (hw - rad)
            val oy = cx + sy * (hl - rad)
            for (k in 0 until CORNER_POINTS) {
                // sweep each corner's quarter circle in outline order
                val kk = if (corner == 0 || corner == 2) k else CORNER_POINTS - 1 - k
                val px = ox + sx * rad * cornerSin[kk]
                val py = oy + sy * rad * cornerCos[kk]
                // turn by yaw: + yaw turns the nose (+long) toward + lat
                lat[n] = atLat + px * c + py * s
                long[n] = atLong - px * s + py * c
                up[n] = z
                n++
            }
        }
        return n - from
    }

    /**
     * A wheel at [alongM] (from the vehicle's centre) on side [side] (+1 left, -1 right, 0 centre: a two-wheeler) as
     * two rims of 8 points (outer and inner face) into [lat], [long], [up]. Returns the count (16).
     */
    fun wheel(radiusM: Float, alongM: Float, sideLatM: Float, tyreWidthM: Float, atLat: Float, atLong: Float, yaw: Float,
              lat: FloatArray, long: FloatArray, up: FloatArray, from: Int = 0): Int {
        val c = cos(yaw); val s = sin(yaw)
        var n = from
        for (face in 0..1) {
            val px = sideLatM + (if (face == 0) -tyreWidthM / 2f else tyreWidthM / 2f)
            for (k in 0 until 8) {
                val py = alongM + radiusM * rimCos[k]
                lat[n] = atLat + px * c + py * s
                long[n] = atLong - px * s + py * c
                up[n] = radiusM + radiusM * rimSin[k]
                n++
            }
        }
        return n - from
    }

    private val rimCos = FloatArray(8) { cos(2 * Math.PI * it / 8).toFloat() }
    private val rimSin = FloatArray(8) { sin(2 * Math.PI * it / 8).toFloat() }
}

/**
 * The convex hull of a few screen points (Andrew's monotone chain; pure, unit-tested; no allocation: the caller's
 * buffers). [xy] holds x, y pairs; [n] points. The hull's point indices go into [out] in order; returns their count.
 * [order] is scratch space of at least [n].
 */
object Hull {
    fun compute(xy: FloatArray, n: Int, order: IntArray, out: IntArray): Int {
        if (n <= 0) return 0
        for (i in 0 until n) order[i] = i
        // insertion sort by x, then y (n is at most a few dozen)
        for (i in 1 until n) {
            val v = order[i]
            var j = i - 1
            while (j >= 0 && less(xy, v, order[j])) { order[j + 1] = order[j]; j-- }
            order[j + 1] = v
        }
        if (n < 3) { for (i in 0 until n) out[i] = order[i]; return n }
        var k = 0
        for (i in 0 until n) {
            val p = order[i]
            while (k >= 2 && cross(xy, out[k - 2], out[k - 1], p) <= 0f) k--
            out[k++] = p
        }
        val lower = k + 1
        for (i in n - 2 downTo 0) {
            val p = order[i]
            while (k >= lower && cross(xy, out[k - 2], out[k - 1], p) <= 0f) k--
            out[k++] = p
        }
        return k - 1
    }

    private fun less(xy: FloatArray, a: Int, b: Int): Boolean {
        val ax = xy[2 * a]; val bx = xy[2 * b]
        return ax < bx || (ax == bx && xy[2 * a + 1] < xy[2 * b + 1])
    }

    private fun cross(xy: FloatArray, o: Int, a: Int, b: Int): Float =
        (xy[2 * a] - xy[2 * o]) * (xy[2 * b + 1] - xy[2 * o + 1]) - (xy[2 * a + 1] - xy[2 * o + 1]) * (xy[2 * b] - xy[2 * o])
}

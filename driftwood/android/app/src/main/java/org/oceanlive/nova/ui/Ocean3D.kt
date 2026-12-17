package org.oceanlive.nova.ui

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import org.oceanlive.nova.R

/**
 * The Ocean's 3D edges: the same lines the website draws (models/ocean.glb through site/public/js/scene,
 * the same LagzDesign CC BY 4.0 model as the flat drawing). res/raw/ocean_3d.bin: four little-endian
 * int32 segment counts (ink, glass, bar, wheel), then each segment as six int16 (x y z x y z) in
 * 1/4000 m. Model space: metres, Y up, nose toward +X, the driver's side toward +Z (the viewer), wheels on
 * y = 0.
 *
 * The flat drawing is this model seen from the side at 250 px per metre with the rear axle at (345.9, 395),
 * so a projection with no turn lands exactly on it, and the screen can cross-fade between the two.
 */
object Ocean3D {
    enum class Kind { INK, GLASS, BAR, WHEEL }

    @Volatile private var cache: Map<Kind, FloatArray>? = null

    fun segments(context: Context): Map<Kind, FloatArray> = cache ?: synchronized(this) {
        cache ?: parse(context.resources.openRawResource(R.raw.ocean_3d).use { it.readBytes() }).also { cache = it }
    }

    fun parse(bytes: ByteArray): Map<Kind, FloatArray> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val counts = IntArray(4) { b.int }
        return Kind.entries.associateWith { k -> FloatArray(counts[k.ordinal] * 6) { b.short / 4000f } }
    }

    const val PX = 250f            // drawing px per metre
    const val REAR_X = 345.9f      // rear axle in the drawing
    const val AXLE_Y = 395f
    const val MODEL_REAR_X = -1.549f
    const val AXLE_H = .432f       // axle height, metres
    private const val CY = .9f     // turn around the middle of the car's height
    private const val D = 8f       // camera distance for perspective, metres

    /**
     * Projects a model point into the drawing frame, turned by [yaw] (around the vertical) and [pitch]
     * (radians). Perspective grows in over the first ~11° of turn so no turn is exactly the flat side view.
     * Writes x, y and the depth toward the viewer (metres) into [out].
     */
    class Projector(yaw: Float, pitch: Float) {
        private val cy = cos(yaw); private val sy = sin(yaw); private val cp = cos(pitch); private val sp = sin(pitch)
        private val persp = min(1f, kotlin.math.hypot(yaw, pitch) / .2f)

        fun project(x: Float, y0: Float, z: Float, out: FloatArray, at: Int) {
            val y = y0 - CY
            val x1 = x * cy + z * sy
            val z1 = -x * sy + z * cy
            val y2 = y * cp - z1 * sp
            val z2 = y * sp + z1 * cp
            val f = 1f / (1f - persp * z2 / D)
            out[at] = REAR_X + (x1 * f - MODEL_REAR_X) * PX
            out[at + 1] = AXLE_Y - (y2 * f + CY - AXLE_H) * PX
            out[at + 2] = z2
        }
    }
}

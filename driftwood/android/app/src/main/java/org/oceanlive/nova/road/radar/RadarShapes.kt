package org.oceanlive.nova.road.radar

import org.oceanlive.nova.road.ObjClass

/** The shape drawn for a road user in the owner's Road view. */
enum class RadarShape { SEDAN, SUV, TRUCK, MOTO, BIKE, PED }

/**
 * Which shape to draw (pure, unit-tested: RadarShapesTest), from the class driver assist reports ([ObjClass]) and the
 * size it sends. Driver assist has no cyclist class of its own here (road/RoadDecode.CLASS_MAP): a small two-wheeler
 * is drawn as a bicycle when it is bicycle-sized and, with our speed known, moving at bicycle speeds. Anything not
 * known is drawn as a car (the commonest road user), never as a box.
 */
object RadarShapes {
    /** Taller than this (m): an SUV / crossover rather than a saloon. */
    const val SUV_MIN_HEIGHT_M = 1.58f
    /** A two-wheeler at most this long and narrow (m) may be a bicycle ... */
    const val BIKE_MAX_LENGTH_M = 1.95f
    const val BIKE_MAX_WIDTH_M = 0.75f
    /** ... and is not, when it moves faster than this over the ground (m/s, about 40 km/h). */
    const val BIKE_MAX_GROUND_MPS = 11f
    /** A car-class object at least this long (m) is drawn as a truck. */
    const val TRUCK_MIN_LENGTH_M = 7.5f

    /**
     * The shape for class [cls] and size [lengthM] x [widthM] x [heightM] (m), moving at [groundMps] over the ground
     * (null: not known: our speed or its relative speed missing).
     */
    fun pick(cls: ObjClass, lengthM: Float, widthM: Float, heightM: Float, groundMps: Float?): RadarShape = when (cls) {
        ObjClass.TRUCK -> RadarShape.TRUCK
        ObjClass.PED -> RadarShape.PED
        ObjClass.MOTO -> {
            val small = lengthM <= BIKE_MAX_LENGTH_M && widthM <= BIKE_MAX_WIDTH_M
            val fast = groundMps != null && groundMps.isFinite() && kotlin.math.abs(groundMps) > BIKE_MAX_GROUND_MPS
            if (small && !fast) RadarShape.BIKE else RadarShape.MOTO
        }
        ObjClass.CAR, ObjClass.UNKNOWN -> when {
            lengthM >= TRUCK_MIN_LENGTH_M -> RadarShape.TRUCK
            heightM >= SUV_MIN_HEIGHT_M -> RadarShape.SUV
            else -> RadarShape.SEDAN
        }
    }

    /** The size a shape is drawn at when the car's numbers are implausible for it (m: length, width, height). */
    fun drawnSize(shape: RadarShape, lengthM: Float, widthM: Float, heightM: Float, out: FloatArray) {
        fun fit(v: Float, lo: Float, hi: Float, dflt: Float) = if (!v.isFinite() || v <= 0f) dflt else v.coerceIn(lo, hi)
        when (shape) {
            RadarShape.SEDAN -> { out[0] = fit(lengthM, 3.8f, 5.4f, 4.6f); out[1] = fit(widthM, 1.65f, 2.0f, 1.82f); out[2] = fit(heightM, 1.3f, 1.55f, 1.44f) }
            RadarShape.SUV -> { out[0] = fit(lengthM, 4.0f, 5.6f, 4.75f); out[1] = fit(widthM, 1.75f, 2.1f, 1.95f); out[2] = fit(heightM, 1.55f, 1.95f, 1.66f) }
            RadarShape.TRUCK -> { out[0] = fit(lengthM, 6.5f, 18f, 10f); out[1] = fit(widthM, 2.2f, 2.6f, 2.5f); out[2] = fit(heightM, 2.6f, 4.0f, 3.4f) }
            RadarShape.MOTO -> { out[0] = fit(lengthM, 1.8f, 2.5f, 2.1f); out[1] = 0.8f; out[2] = 1.45f }
            RadarShape.BIKE -> { out[0] = fit(lengthM, 1.6f, 1.95f, 1.75f); out[1] = 0.6f; out[2] = 1.75f }
            RadarShape.PED -> { out[0] = 0.5f; out[1] = 0.55f; out[2] = fit(heightM, 1.5f, 1.95f, 1.75f) }
        }
    }
}

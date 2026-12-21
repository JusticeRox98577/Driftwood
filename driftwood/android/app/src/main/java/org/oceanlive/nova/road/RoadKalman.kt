package org.oceanlive.nova.road

import kotlin.math.sqrt

/**
 * A constant-velocity Kalman filter for one tracked object (pure, unit-tested: RoadKalmanTest), used by [RoadSmoother].
 *
 * State: long, lat, vLong, vLat (metres and m/s, relative to our car; lat in the road's frame, [RoadTrack.RoadFrame]).
 * Measurements: long and lat, each with its own read time (normally one snapshot's; an axis reading 0 between
 * updates keeps its older one): each axis is
 * updated when its own sample arrives. With a white-noise-acceleration process model and independent measurement
 * noise per axis, the 4-state filter's covariance stays block-diagonal, so it is run exactly as two 2-state filters
 * ([Axis]): a few multiply-adds per update, no matrices allocated, nothing allocated at all after construction (the
 * head unit is CPU-starved and draws at up to 30 fps).
 *
 * Tuned for cars: relative acceleration up to a few m/s^2 along the road, little sideways; the lateral readings
 * scatter far more than the distances (seen on the car 2026-12-18), so the lateral measurement noise is larger.
 * [Axis.d2] is the squared Mahalanobis distance of a new sample from the prediction: the innovation gate.
 */
object RoadKalman {
    /** Measurement noise (1 sigma, metres). */
    const val R_LONG_M = 0.5f
    const val R_LAT_M = 1.0f
    /** Process noise: the relative acceleration's 1 sigma (m/s^2). */
    const val ACC_LONG_MPS2 = 2.5f
    const val ACC_LAT_MPS2 = 0.7f
    /** The speed's 1 sigma when a track starts (nothing known yet: standing relative to us, give or take this). */
    const val V0_LONG_MPS = 10f
    const val V0_LAT_MPS = 1.0f
    /** A sample further than this (squared Mahalanobis distance, ~5 sigma) from the prediction is an outlier. */
    const val GATE_D2 = 25f
    /** Predictions over a longer gap than this are bounded (the uncertainty is huge by then anyway). */
    const val MAX_DT_S = 10f

    /**
     * One axis: position [x], speed [v] and their covariance ([p00] var x, [p01] cov, [p11] var v), as of [atMs].
     * [rM]: measurement noise (1 sigma); [accMps2]: process noise; [v0Mps]: the starting speed's sigma; [vMax]: the
     * speed is never believed beyond this.
     */
    class Axis(val rM: Float, val accMps2: Float, val v0Mps: Float, val vMax: Float) {
        var x = 0f; private set
        var v = 0f; private set
        var p00 = 0f; private set
        var p01 = 0f; private set
        var p11 = 0f; private set
        /** The time of the last measurement (Long.MIN_VALUE: none yet). */
        var atMs = Long.MIN_VALUE; private set
        /** Measurements taken (the first one included). */
        var updates = 0; private set

        val ready: Boolean get() = updates > 0
        val xStd: Float get() = sqrt(p00.coerceAtLeast(0f))
        val vStd: Float get() = sqrt(p11.coerceAtLeast(0f))

        /** Starts over at [z] (speed 0, its sigma [v0Mps]), measured at [atMs]. */
        fun reset(z: Float, atMs: Long) {
            x = z; v = 0f
            p00 = rM * rM; p01 = 0f; p11 = v0Mps * v0Mps
            this.atMs = atMs
            updates = 1
        }

        private fun dtTo(tMs: Long): Float =
            if (atMs == Long.MIN_VALUE) 0f else ((tMs - atMs) / 1000f).coerceIn(0f, MAX_DT_S)

        /** The predicted variance of x at [tMs] (no state change). */
        fun predictedVar(tMs: Long): Float {
            val dt = dtTo(tMs)
            val q = accMps2 * accMps2
            return p00 + 2f * dt * p01 + dt * dt * p11 + q * dt * dt * dt * dt / 4f
        }

        /** The predicted x at [tMs] (no state change). */
        fun predicted(tMs: Long): Float = x + v * dtTo(tMs)

        /** Squared Mahalanobis distance of a measurement [z] at [tMs] from the prediction (0 before any measurement). */
        fun d2(z: Float, tMs: Long): Float {
            if (!ready) return 0f
            val y = z - predicted(tMs)
            val s = predictedVar(tMs) + rM * rM
            return y * y / s
        }

        /** Whether [z] at [tMs] passes the innovation gate ([GATE_D2]). */
        fun accepts(z: Float, tMs: Long): Boolean = d2(z, tMs) <= GATE_D2

        /** Predicts to [tMs] and takes the measurement [z] (the first one starts the axis). */
        fun update(z: Float, tMs: Long) {
            if (!ready) { reset(z, tMs); return }
            val dt = dtTo(tMs)
            val q = accMps2 * accMps2
            // predict: F = [1 dt; 0 1], Q = q [dt^4/4 dt^3/2; dt^3/2 dt^2]
            val px = x + v * dt
            val a00 = p00 + 2f * dt * p01 + dt * dt * p11 + q * dt * dt * dt * dt / 4f
            val a01 = p01 + dt * p11 + q * dt * dt * dt / 2f
            val a11 = p11 + q * dt * dt
            // update: H = [1 0]
            val s = a00 + rM * rM
            val k0 = a00 / s
            val k1 = a01 / s
            val y = z - px
            x = px + k0 * y
            v = (v + k1 * y).coerceIn(-vMax, vMax)
            p00 = (1f - k0) * a00
            p01 = (1f - k0) * a01
            p11 = a11 - k1 * a01
            if (tMs > atMs) atMs = tMs
            updates++
        }

        /** The estimate at [nowMs], extrapolated at most [maxAheadMs] past the last measurement. */
        fun at(nowMs: Long, maxAheadMs: Long): Float {
            if (!ready) return x
            val ahead = (nowMs - atMs).coerceIn(0L, maxAheadMs)
            return x + v * ahead / 1000f
        }
    }

    /** One object's filter: [long] and [lat] (road frame), each updated by its own samples. */
    class Filter {
        val long = Axis(R_LONG_M, ACC_LONG_MPS2, V0_LONG_MPS, RoadTrack.MAX_LONG_SPEED_MPS)
        val lat = Axis(R_LAT_M, ACC_LAT_MPS2, V0_LAT_MPS, RoadTrack.MAX_LAT_SPEED_MPS)
    }
}

package org.oceanlive.nova.road.radar

import org.oceanlive.nova.road.RawSample
import org.oceanlive.nova.road.RoadProps
import org.oceanlive.nova.road.Status

/**
 * The sensor health strip (pure, unit-tested: SensorHealthTest): how fresh the camera's and the radar's data are, from
 * the reads the Road view already makes (RoadData.raw: the latest sample per signal, with its time; no extra reads).
 * The owner's car has had sensor faults: a camera that stops reporting shows here as "Camera not reporting" rather than
 * as an empty road.
 *
 * - Camera: the lane signals (line types, widths, curvature, lane markings). Radar: the object positions and count.
 * - [State.OK] a good read within the fresh limit; [State.LATE] within the stale one; [State.STALE] none for longer
 *   (or only errors since the view started). The limits are fixed minimums, longer when the poller's current plan
 *   reads the group more slowly ([limits]: 3 and 6 of its shortest period); [State.OFF] nothing to say (the bridge missing, the car off, or still starting).
 * - [State.NO_LANES]: the camera's reads come but it reports no lane lines while we drive at speed, for [NO_LANES_MS].
 */
object SensorHealth {
    enum class State { OK, LATE, STALE, NO_LANES, OFF }

    data class Health(val camera: State, val radar: State) {
        /** The one line the strip shows (null: all well, nothing to say). */
        val note: String? get() = note(camera, radar)

        companion object {
            val OFF = Health(State.OFF, State.OFF)
            val OK = Health(State.OK, State.OK)
        }
    }

    const val CAMERA_FRESH_MS = 3_000L
    const val CAMERA_STALE_MS = 9_000L
    const val RADAR_FRESH_MS = 2_500L
    const val RADAR_STALE_MS = 6_000L
    /** Reported no lanes at speed this long: "no lane lines" (a dirty or faulted camera, or really no lines). */
    const val NO_LANES_MS = 15_000L
    /** "At speed" for [State.NO_LANES] (m/s, about 30 km/h). */
    const val NO_LANES_MIN_MPS = 8.3f
    /** Right after the view starts, give the reads this long before calling anything stale. */
    const val START_GRACE_MS = 4_000L
    /** Fresh within this many of the group's shortest planned read period, late up to [STALE_PERIODS]. */
    const val FRESH_PERIODS = 3L
    const val STALE_PERIODS = 6L

    /** The camera's signals: the lanes. */
    val CAMERA: Set<String> by lazy {
        with(RoadProps.Scene) {
            setOf(LEFT_LANE_TYPE, RIGHT_LANE_TYPE, LEFT_LANE_WIDTH, RIGHT_LANE_WIDTH, REAL_LANE_WIDTH, LANE_CURVATURE,
                LANE_MARKING_DISTANCE, LANE_MARKING_TYPE).map { it.name }.toSet()
        }
    }

    /** The radar's (fused objects') signals: the object positions and the object count. */
    val RADAR: Set<String> by lazy {
        (RoadProps.SLOTS.flatMap { listOf(it.longDist.name, it.latDist.name) } + RoadProps.Scene.OBJNR.name).toSet()
    }

    /**
     * Age (ms) of the newest good read among [names] in [raw] at [nowMs]; null when none of them read well. A read
     * that failed counts from the good one before it ([RawSample.okAtMs]): one failed read isn't a silent camera.
     */
    fun newestAgeMs(raw: Map<String, RawSample>, names: Set<String>, nowMs: Long): Long? {
        var best: Long? = null
        for (n in names) {
            val s = raw[n] ?: continue
            val okAt = if (s.raw != null) s.atMs else s.okAtMs ?: continue
            val age = (nowMs - okAt).coerceAtLeast(0L)
            if (best == null || age < best) best = age
        }
        return best
    }

    /**
     * The fresh / stale limits for a group of signals whose shortest current read period is [shortestMs] (null: not
     * known): at least [freshMs] / [staleMs], and [FRESH_PERIODS] / [STALE_PERIODS] of that period when longer (the
     * poller slows the camera's reads on a busy road; a late read then is the plan, not a fault). Into [out] (2).
     */
    fun limits(shortestMs: Long?, freshMs: Long, staleMs: Long, out: LongArray) {
        val p = shortestMs?.takeIf { it > 0 } ?: 0L
        out[0] = maxOf(freshMs, FRESH_PERIODS * p)
        out[1] = maxOf(staleMs, STALE_PERIODS * p, out[0] + 1)
    }

    /** The shortest period in [periods] among [names] (null: none planned). */
    fun shortestPeriodMs(periods: Map<String, Long>, names: Set<String>): Long? {
        var best: Long? = null
        for (n in names) { val p = periods[n] ?: continue; if (p > 0 && (best == null || p < best)) best = p }
        return best
    }

    /** The state for a newest-good-read age [ageMs] (null: none) with these thresholds, [runningMs] after the start. */
    fun freshness(ageMs: Long?, freshMs: Long, staleMs: Long, runningMs: Long): State = when {
        ageMs != null && ageMs <= freshMs -> State.OK
        ageMs != null && ageMs <= staleMs -> State.LATE
        // none, or only one from before the view started
        else -> if (runningMs < START_GRACE_MS) State.OFF else State.STALE
    }

    /**
     * Keeps the "no lanes at speed" timer; [assess] once a second or so. Not thread-safe (the screen's own loop).
     */
    class Tracker {
        private var noLanesSince: Long? = null
        private var startedAt: Long? = null
        private val camLimits = LongArray(2)
        private val radarLimits = LongArray(2)

        fun reset() { noLanesSince = null; startedAt = null }

        /**
         * The health at [nowMs] from the latest reads [raw], the scene's [status], whether lanes are seen
         * ([lanesValid]) and our speed [egoMps] (null: unknown); the limits follow the poller's current [periods]
         * (RoadData.periods: the camera's signals are read slowly, slower still on a busy road).
         */
        fun assess(raw: Map<String, RawSample>, status: Status, lanesValid: Boolean, egoMps: Float?, nowMs: Long,
                   periods: Map<String, Long> = emptyMap()): Health {
            if (status == Status.NO_BRIDGE || status == Status.PAUSED) { reset(); return Health.OFF }
            val start = startedAt ?: nowMs.also { startedAt = it }
            val running = nowMs - start
            limits(shortestPeriodMs(periods, CAMERA), CAMERA_FRESH_MS, CAMERA_STALE_MS, camLimits)
            limits(shortestPeriodMs(periods, RADAR), RADAR_FRESH_MS, RADAR_STALE_MS, radarLimits)
            var cam = freshness(newestAgeMs(raw, CAMERA, nowMs), camLimits[0], camLimits[1], running)
            val radar = freshness(newestAgeMs(raw, RADAR, nowMs), radarLimits[0], radarLimits[1], running)
            val atSpeed = egoMps != null && egoMps.isFinite() && egoMps >= NO_LANES_MIN_MPS
            if (cam == State.OK && !lanesValid && atSpeed) {
                val since = noLanesSince ?: nowMs.also { noLanesSince = it }
                if (nowMs - since >= NO_LANES_MS) cam = State.NO_LANES
            } else if (lanesValid || !atSpeed) noLanesSince = null
            return Health(cam, radar)
        }
    }

    /** The strip's words for a state ("" when nothing needs saying). */
    fun label(what: String, s: State): String = when (s) {
        State.OK -> what
        State.LATE -> "$what late"
        State.STALE -> "$what not reporting"
        State.NO_LANES -> "$what sees no lane lines"
        State.OFF -> what
    }

    /** One calm line for the two states, the worse first (null: nothing to say). */
    fun note(camera: State, radar: State): String? {
        val parts = ArrayList<String>(2)
        if (camera == State.STALE || camera == State.NO_LANES) parts += label("Camera", camera)
        if (radar == State.STALE) parts += label("Radar", radar)
        if (parts.isEmpty()) {
            if (camera == State.LATE) parts += label("Camera", camera)
            if (radar == State.LATE) parts += label("Radar", radar)
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" \u00b7 ")
    }
}

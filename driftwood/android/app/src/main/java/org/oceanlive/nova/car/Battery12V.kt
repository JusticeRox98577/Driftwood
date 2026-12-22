package org.oceanlive.nova.car

import org.json.JSONArray
import kotlin.math.roundToInt

/*
 * 12 V battery guard: the pure model (no Android, unit tested in Battery12VTest).
 *
 * A failing 12 V battery strands Oceans. While the car is awake the DC-DC converter holds the 12 V at
 * ~13.5-14.8 V, which says nothing about the battery. The useful readings are:
 *  - resting voltage: DC-DC off, i.e. right at wake before the converter starts, or while asleep (Nova hardware);
 *  - the dip at wake, when the modules power up on the battery alone.
 * [V12Tracker] labels each reading and boils every wake down to one [V12Point]; [V12Grade] grades the history.
 */

/** What a single 12 V reading means. */
enum class V12Kind {
    /** 13 V or more: the DC-DC converter (or a charger) is feeding the 12 V. Says nothing about health. */
    Charging,
    /** DC-DC off and no load to speak of: right at wake, or asleep. The useful reading. */
    Resting,
    /** A drop at wake below the resting voltage, while modules power up on the battery alone. */
    Dip,
    /** Awake, under 13 V, outside the wake window: the converter is off but the car draws current. Not graded. */
    Loaded,
}

enum class V12Health { Unknown, Ok, Watch, Weak, Critical }

object V12Rules {
    /** At or above this the converter is running. */
    const val DCDC_ON_V = 13.0
    const val OK_V = 12.4
    const val WEAK_V = 12.2
    const val CRITICAL_V = 11.8
    /**
     * Limits for a "loaded" resting point: the converter off but the car awake (ICC, screens, modules, blower drawing
     * 20-40 A), which is what Nova sees at a wake it didn't watch start (the ICC's or OBD's first reading comes after
     * Android has booted, Nova restarted, or a gap). A healthy battery reads ~12.0-12.3 V under that load.
     */
    const val LOADED_OK_V = 12.2
    const val LOADED_WEAK_V = 11.9
    const val LOADED_CRITICAL_V = 11.5
    /** The grade goes on the median of this many latest resting points (one odd reading doesn't alert). */
    const val GRADE_POINTS = 3
    /**
     * The converter's soft-start ramp: readings in the last [RAMP_MS] before its first >= 13 V reading that are rising
     * and at or above [RAMP_MIN_V] (no battery rests that high) are dropped, so they don't inflate the resting voltage.
     */
    const val RAMP_MS = 3_000L
    const val RAMP_MIN_V = 12.7
    /** A wake dip below this means the battery sags badly under load. */
    const val DIP_WEAK_V = 10.5
    /** How far under the wake's resting voltage a reading must fall to count as a dip. */
    const val DIP_DROP_V = 0.3

    /** No readings for this long: the car (or the ICC) slept, so the next reading starts a new wake. */
    const val WAKE_GAP_MS = 10 * 60_000L
    /** After a wake, readings under 13 V this long count as resting / dip (until the converter starts). */
    const val WAKE_WINDOW_MS = 90_000L
    /** Rest needed after the converter (or a charger) stopped before the voltage is a true resting voltage. */
    const val SURFACE_CHARGE_MS = 2 * 3_600_000L
    /** A point this far ahead of the clock was taken while the clock was wrong. */
    const val CLOCK_SLACK_MS = 24 * 3_600_000L
    /** While asleep (Nova hardware reads then), keep one resting point this often. */
    const val SLEEP_POINT_EVERY_MS = 6 * 3_600_000L
    /** Faster than walking pace counts as moving: never a resting reading. */
    const val MOVING_KMH = 2.0

    const val DAY_MS = 86_400_000L
    const val KEEP_MS = 60 * DAY_MS
    const val MAX_POINTS = 300
    /** Dips this recent count for the grade. */
    const val DIP_RECENT_MS = 14 * DAY_MS
    /** Trend: resting points over this window, at least [TREND_MIN_POINTS] spanning [TREND_MIN_SPAN_MS]. */
    const val TREND_WINDOW_MS = 30 * DAY_MS
    const val TREND_MIN_POINTS = 5
    const val TREND_MIN_SPAN_MS = 5 * DAY_MS
    /** A fall of at least this many volts per day, and [TREND_MIN_DROP_V] in all, is a slow downward trend. */
    const val TREND_SLOPE_V_PER_DAY = -0.015
    const val TREND_MIN_DROP_V = 0.15
    /** The sparkline shows this much history. */
    const val SPARK_MS = 30 * DAY_MS
}

/** One 12 V reading. [asleep]: the source knows the car is asleep (Nova hardware's power state), so the converter is off. */
data class V12Input(
    val time: Long,
    val volts: Double,
    val speedKmh: Double = 0.0,
    val asleep: Boolean = false,
    val source: String = "",
)

/**
 * One wake (or a stretch of sleep) boiled down. [rest]: resting voltage, null when it couldn't be trusted
 * (surface charge after a recent drive or charge). [dip]: the lowest reading at wake, only when it dropped
 * [V12Rules.DIP_DROP_V] or more below [rest]. [loaded]: the wake wasn't seen to start from sleep (only Nova hardware
 * sees that), so the car was already drawing current: graded with the lower [V12Rules.LOADED_OK_V] limits.
 */
data class V12Point(val time: Long, val rest: Double?, val dip: Double?, val loaded: Boolean = false)

/** What [V12Tracker.feed] made of a reading: its kind, and any finished points to keep. */
data class V12Step(val kind: V12Kind, val points: List<V12Point> = emptyList())

/**
 * Labels readings and keeps one point per wake. Pure; feed it readings in time order.
 * [lastChargingAt] (persisted by the caller) is when the converter was last seen running.
 */
class V12Tracker(var lastChargingAt: Long? = null) {
    private var lastReadingAt: Long? = null
    private var lastAsleep = false
    private var wakeStart: Long? = null
    private var wakeLoaded = false
    private var restMax: Double? = null
    /** The window's readings (time, volts), at most a reading a second for 90 s. */
    private val readings = ArrayList<Pair<Long, Double>>()
    private var lastSleepPointAt: Long? = null

    /** True while readings count as resting / dip (the start of a wake, before the converter runs). */
    val windowOpen: Boolean get() = wakeStart != null

    fun feed(r: V12Input): V12Step {
        val out = mutableListOf<V12Point>()
        val last = lastReadingAt
        val fromSleep = lastAsleep && !r.asleep
        val newWake = last == null || r.time - last > V12Rules.WAKE_GAP_MS || fromSleep
        lastReadingAt = r.time
        lastAsleep = r.asleep
        if (newWake) {
            closeWindow()?.let(out::add)
            // only a wake seen to start from sleep is unloaded; a first reading after a gap or app start is mid-wake
            if (!r.asleep) { wakeStart = r.time; wakeLoaded = !fromSleep }
        }
        val ws = wakeStart
        if (ws != null && r.time - ws > V12Rules.WAKE_WINDOW_MS) closeWindow()?.let(out::add)

        if (r.volts >= V12Rules.DCDC_ON_V) {
            closeWindow(dcdcAt = r.time)?.let(out::add)   // before noting the converter: the wake's rest predates it
            lastChargingAt = r.time
            return V12Step(V12Kind.Charging, out)
        }
        if (r.asleep) {
            val trusted = trusted(r.time)
            val due = lastSleepPointAt.let { it == null || r.time - it >= V12Rules.SLEEP_POINT_EVERY_MS }
            if (trusted && due) { lastSleepPointAt = r.time; out += V12Point(r.time, r.volts.round2(), null) }
            return V12Step(V12Kind.Resting, out)
        }
        if (windowOpen) {
            if (r.speedKmh > V12Rules.MOVING_KMH) {
                closeWindow()?.let(out::add)
                return V12Step(V12Kind.Loaded, out)
            }
            val top = restMax
            val kind = if (top != null && r.volts <= top - V12Rules.DIP_DROP_V) V12Kind.Dip else V12Kind.Resting
            restMax = maxOf(top ?: r.volts, r.volts)
            if (readings.size < 200) readings += r.time to r.volts
            return V12Step(kind, out)
        }
        return V12Step(V12Kind.Loaded, out)
    }

    /** Ends a wake window still open (Nova going away), keeping its point. */
    fun flush(): V12Point? = closeWindow()

    private fun trusted(time: Long): Boolean = lastChargingAt.let { it == null || it > time || time - it >= V12Rules.SURFACE_CHARGE_MS }   // "in the future": the clock was wrong then, so unknown

    /**
     * Ends the wake window. When the converter started ([dcdcAt]), the readings of its soft-start ramp just before are
     * dropped ([V12Rules.RAMP_MS]). Rest: the highest remaining reading (the level once a wake dip has recovered). Dip: the lowest, when it is
     * [V12Rules.DIP_DROP_V] under the rest and comes after the highest reading, or (caught in the very first readings)
     * is a real sag below [V12Rules.DIP_WEAK_V]; a low that only rises into the converter starting is not a dip.
     */
    private fun closeWindow(dcdcAt: Long? = null): V12Point? {
        val ws = wakeStart ?: return null
        val loaded = wakeLoaded
        val rs = readings.toMutableList()
        if (dcdcAt != null) while (rs.size >= 2 && rs.last().second >= V12Rules.RAMP_MIN_V && rs.last().second > rs[rs.size - 2].second &&
            dcdcAt - rs.last().first <= V12Rules.RAMP_MS) rs.removeAt(rs.size - 1)
        wakeStart = null; restMax = null; readings.clear()
        if (rs.isEmpty()) return null
        val topI = rs.indices.maxByOrNull { rs[it].second }!!
        val loI = rs.indices.minByOrNull { rs[it].second }!!
        val top = rs[topI].second; val lo = rs[loI].second
        val dip = lo.takeIf { it <= top - V12Rules.DIP_DROP_V && (loI > topI || it < V12Rules.DIP_WEAK_V) }?.round2()
        val rest = top.takeIf { trusted(ws) }?.round2()
        return if (rest == null && dip == null) null else V12Point(ws, rest, dip, loaded && rest != null)
    }
}

/** The grade and the numbers behind it, for the card. */
data class V12Verdict(
    val health: V12Health,
    /** Latest trusted resting voltage and when. */
    val restingV: Double? = null,
    val restingAt: Long? = null,
    /** Lowest wake dip in the last 14 days. */
    val worstDip: Double? = null,
    /** Resting-voltage trend over 30 days, V/day (null when there aren't enough points). */
    val slopePerDay: Double? = null,
    val fallingTrend: Boolean = false,
)

object V12Grade {
    /** One resting point's own grade, by the limits for how it was taken (open circuit or loaded). */
    fun pointHealth(p: V12Point): V12Health {
        val v = p.rest ?: return V12Health.Unknown
        val (ok, weak, crit) = if (p.loaded) Triple(V12Rules.LOADED_OK_V, V12Rules.LOADED_WEAK_V, V12Rules.LOADED_CRITICAL_V)
            else Triple(V12Rules.OK_V, V12Rules.WEAK_V, V12Rules.CRITICAL_V)
        return when { v < crit -> V12Health.Critical; v < weak -> V12Health.Weak; v < ok -> V12Health.Watch; else -> V12Health.Ok }
    }

    /**
     * The grade: the median of the latest [V12Rules.GRADE_POINTS] resting points' own grades (with two, the milder),
     * so one odd reading doesn't alert; a deep wake dip makes it Weak; a slow fall over 30 days makes OK "a bit low".
     */
    fun grade(points: List<V12Point>, now: Long): V12Verdict {
        val recent = points.filter { now - it.time in -V12Rules.CLOCK_SLACK_MS..V12Rules.KEEP_MS }.sortedBy { it.time }
        val rests = recent.filter { it.rest != null }
        val latest = rests.lastOrNull()
        val level = latest?.rest
        val worstDip = recent.filter { now - it.time <= V12Rules.DIP_RECENT_MS }.mapNotNull { it.dip }.minOrNull()
        // the trend on points of one kind (open-circuit and loaded voltages differ by a few tenths)
        val window = rests.filter { now - it.time <= V12Rules.TREND_WINDOW_MS }
        val open = window.filter { !it.loaded }
        val slope = slope(if (open.size >= V12Rules.TREND_MIN_POINTS) open else window.filter { it.loaded })
        val falling = slope != null && slope.first <= V12Rules.TREND_SLOPE_V_PER_DAY && slope.first * slope.second <= -V12Rules.TREND_MIN_DROP_V
        val weakDip = worstDip != null && worstDip < V12Rules.DIP_WEAK_V
        val last = rests.takeLast(V12Rules.GRADE_POINTS).map { pointHealth(it) }.sortedBy { it.ordinal }
        val byLevel = if (last.isEmpty()) null else last[(last.size - 1) / 2]
        val health = when {
            byLevel == V12Health.Critical -> V12Health.Critical
            byLevel == V12Health.Weak || weakDip -> V12Health.Weak
            byLevel == null -> V12Health.Unknown
            byLevel == V12Health.Watch || falling -> V12Health.Watch
            else -> V12Health.Ok
        }
        return V12Verdict(health, level, latest?.time, worstDip, slope?.first, falling)
    }

    /** Least-squares slope (V/day) and span (days) of resting points, or null when too few or too close together. */
    fun slope(rests: List<V12Point>): Pair<Double, Double>? {
        if (rests.size < V12Rules.TREND_MIN_POINTS) return null
        val t0 = rests.first().time
        val span = rests.last().time - t0
        if (span < V12Rules.TREND_MIN_SPAN_MS) return null
        val xs = rests.map { (it.time - t0).toDouble() / V12Rules.DAY_MS }
        val ys = rests.map { it.rest!! }
        val mx = xs.average(); val my = ys.average()
        var num = 0.0; var den = 0.0
        for (i in xs.indices) { num += (xs[i] - mx) * (ys[i] - my); den += (xs[i] - mx) * (xs[i] - mx) }
        if (den == 0.0) return null
        return num / den to span.toDouble() / V12Rules.DAY_MS
    }

    /** Plain words for the card. Null when all is well (no scare text). */
    fun advice(v: V12Verdict): String? = when (v.health) {
        V12Health.Ok -> null
        V12Health.Unknown ->
            "No resting reading yet. Driftwood reads it right as the car wakes, before the 12 V charger starts."
        V12Health.Watch ->
            if (v.fallingTrend && (v.restingV ?: 0.0) >= V12Rules.OK_V) "The resting voltage is slowly falling. Check it again soon; drive or charge the car regularly."
            else "A little low. Check it again soon; drive or charge the car regularly."
        V12Health.Weak -> "Charge or replace the 12 V soon."
        V12Health.Critical -> "Charge or replace the 12 V now: the car may not wake next time."
    }

    fun label(h: V12Health): String = when (h) {
        V12Health.Unknown -> "No data"
        V12Health.Ok -> "OK"
        V12Health.Watch -> "a bit low"
        V12Health.Weak -> "weak"
        V12Health.Critical -> "critical"
    }
}

/** A heads-up for the integrator to show as a toast or card. */
data class V12Alert(val health: V12Health, val title: String, val text: String, val time: Long)

object V12Alerts {
    /** Weak or Critical alerts come back after this long if not better. */
    const val REPEAT_MS = 3 * V12Rules.DAY_MS

    /**
     * Whether to alert (toast) now. Only Weak and Critical: when it gets worse than the last alert (or there was
     * none), and again every 3 days while Weak or Critical. "A bit low" (Watch) only shows on Home, never a toast.
     */
    fun shouldAlert(health: V12Health, lastAlerted: V12Health?, lastAt: Long?, now: Long): Boolean {
        if (health.ordinal < V12Health.Weak.ordinal) return false
        if (lastAlerted == null || health.ordinal > lastAlerted.ordinal) return true
        return health.ordinal >= V12Health.Weak.ordinal && lastAt != null && now - lastAt >= REPEAT_MS
    }

    fun alertFor(v: V12Verdict, now: Long): V12Alert {
        val volts = v.restingV?.let { " (%.1f V resting)".format(it) } ?: ""
        val title = when (v.health) {
            V12Health.Critical -> "12 V battery critical"
            V12Health.Weak -> "12 V battery weak"
            else -> "12 V battery a bit low"
        }
        return V12Alert(v.health, title + volts, V12Grade.advice(v) ?: "", now)
    }
}

/** Keeping and saving the history: at most [V12Rules.MAX_POINTS] points over [V12Rules.KEEP_MS]. */
object V12Store {
    fun add(points: List<V12Point>, p: V12Point, now: Long): List<V12Point> =
        prune(points + p, now)

    /**
     * Drops what is too old, and points from the future (taken while the clock ran ahead), which would stay the newest for
     * good. Unless most points are from the future: then the clock is behind now (just booted), not the points wrong.
     */
    fun prune(points: List<V12Point>, now: Long): List<V12Point> {
        val future = points.count { it.time > now + V12Rules.CLOCK_SLACK_MS }
        val clockRight = future * 2 < points.size
        return points.filter { now - it.time <= V12Rules.KEEP_MS && (!clockRight || it.time <= now + V12Rules.CLOCK_SLACK_MS) }
            .sortedBy { it.time }.takeLast(V12Rules.MAX_POINTS)
    }

    /** Compact JSON: [[epochSeconds, restCentivolts or 0, dipCentivolts or 0(, 1 if loaded)], ...] (~20 bytes a point). */
    fun encode(points: List<V12Point>): String {
        val a = JSONArray()
        for (p in points) a.put(JSONArray().put(p.time / 1000).put(p.rest.cv()).put(p.dip.cv()).also { if (p.loaded) it.put(1) })
        return a.toString()
    }

    /** Whether the grade may clear the last alert: OK again with margin (resting well above the limit), or for days. */
    fun recovered(v: V12Verdict, lastAt: Long?, now: Long): Boolean =
        v.health == V12Health.Ok && ((v.restingV ?: 0.0) >= 12.5 || lastAt == null || now - lastAt >= V12Alerts.REPEAT_MS)

    fun decode(s: String?): List<V12Point> = if (s.isNullOrBlank()) emptyList() else runCatching {
        val a = JSONArray(s)
        (0 until a.length()).mapNotNull { i ->
            val e = a.optJSONArray(i) ?: return@mapNotNull null
            V12Point(e.optLong(0) * 1000, e.optInt(1).fromCv(), e.optInt(2).fromCv(), e.optInt(3, 0) == 1)
                .takeIf { it.time > 0 && (it.rest != null || it.dip != null) }
        }
    }.getOrDefault(emptyList())

    /** Resting points for the sparkline (oldest first). */
    fun spark(points: List<V12Point>, now: Long): List<V12Point> =
        points.filter { it.rest != null && now - it.time in -V12Rules.CLOCK_SLACK_MS..V12Rules.SPARK_MS }.sortedBy { it.time }

    private fun Double?.cv(): Int = this?.let { (it * 100).roundToInt() } ?: 0
    private fun Int.fromCv(): Double? = if (this <= 0) null else this / 100.0
}

internal fun Double.round2(): Double = (this * 100).roundToInt() / 100.0

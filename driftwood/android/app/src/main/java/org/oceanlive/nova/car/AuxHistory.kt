package org.oceanlive.nova.car

import org.oceanlive.nova.link.Gear
import kotlin.math.roundToInt

internal data class AuxPoint(val at: Long, val volts: Double, val kind: V12Kind?)
internal data class AuxPark(val start: Long, val end: Long, val from: Double, val to: Double)
internal data class AuxSnapshot(val points: List<AuxPoint>, val park: AuxPark?)

/**
 * Display-only history of the guard's published measurements. Never feeds the grade or alerts.
 * [cleared]: the time of the reading the guard had when the history was cleared, which it still shows: that one doesn't count.
 * Told by which reading it is, not by how late: the car's clock may be set back right after.
 */
internal class AuxHistory(private val cleared: Long? = null) {
    private val lows = ArrayDeque<AuxPoint>()
    private var latest: AuxPoint? = null
    private var clock = HistoryClock()
    private var savedAt = 0L
    private var lastPark: AuxPark? = null
    private var active: AuxPark? = null
    private var source: String? = null

    @Synchronized fun observe(now: Long, gear: Gear?, state: V12UiState) {
        val at = state.lastAt
        val v = state.lastVolts
        if (at == null || v == null || at == cleared || now - at !in 0..45_000 || v !in 1.0..20.0) {
            active = null
            return
        }
        if (gear != Gear.P || source != state.lastSource) active = null
        source = state.lastSource
        if (at == latest?.at) return
        if (!clock.accept(at)) {
            active = null
            return
        }
        val point = AuxPoint(at, v, state.lastKind)
        latest = point
        // Retain the lowest sample in each five-minute interval, plus the latest reading.
        // Bounded by count, not age: a clock that runs ahead for a moment must not empty it. [snapshot] picks by age.
        val previous = lows.lastOrNull()
        if (previous == null || at / BUCKET != previous.at / BUCKET) lows.addLast(point)
        else if (v < previous.volts) lows[lows.lastIndex] = point
        while (lows.size > MAX_POINTS) lows.removeFirst()
        if (gear == Gear.P) {
            val p = active
            val interval = if (p != null && at - p.end in 1..45_000)
                p.copy(end = at, to = v) else AuxPark(at, at, v, v)
            active = interval
            if (interval.end - interval.start >= 60_000) lastPark = interval
        }
    }

    @Synchronized fun snapshot(now: Long): AuxSnapshot {
        val points = lows.filterTo(mutableListOf()) { now - it.at in 0..V12Rules.SPARK_MS }
        latest?.takeIf { now - it.at in 0..V12Rules.SPARK_MS && it.at != points.lastOrNull()?.at }?.let(points::add)
        return AuxSnapshot(points, lastPark?.takeIf { now - it.end in 0..V12Rules.SPARK_MS })
    }

    @Synchronized fun checkpoint(): String? {
        val last = latest ?: return null
        if (savedAt != 0L && last.at - savedAt in 0 until SAVE_MS) return null
        savedAt = last.at
        fun AuxPoint.encode() = "$at,${(volts * 100).roundToInt()},${kind?.name.orEmpty()}"
        val park = lastPark?.let { "${it.start},${it.end},${it.from},${it.to}" }.orEmpty()
        return park + "|" + last.encode() + "|" + lows.joinToString(";") { it.encode() }
    }

    @Synchronized fun restore(data: String?) {
        val parts = data?.split('|') ?: return
        if (parts.size != 3) return
        fun decode(text: String) = runCatching {
            val (at, cv, kind) = text.split(',')
            AuxPoint(at.toLong(), cv.toInt() / 100.0, V12Kind.entries.find { it.name == kind })
        }.getOrNull()?.takeIf { it.at >= HistoryClock.EARLIEST && it.volts in 1.0..20.0 }
        lastPark = runCatching {
            val (a,b,c,d) = parts[0].split(',')
            AuxPark(a.toLong(), b.toLong(), c.toDouble(), d.toDouble())
        }.getOrNull()?.takeIf { it.start > 0 && it.end > it.start &&
            it.from in 1.0..20.0 && it.to in 1.0..20.0 }
        lows.clear()
        lows.addAll(parts[2].split(';').takeLast(MAX_POINTS).mapNotNull(::decode).sortedBy { it.at })
        latest = decode(parts[1]) ?: lows.lastOrNull()
        savedAt = latest?.at ?: 0L
        clock = HistoryClock(savedAt)
        active = null
    }

    companion object {
        const val BUCKET = 300_000L
        /** The whole history is rewritten each time (up to about 170 KB), so not often. */
        const val SAVE_MS = 6 * BUCKET
        const val MAX_POINTS = (V12Rules.SPARK_MS / BUCKET).toInt() + 1
    }
}

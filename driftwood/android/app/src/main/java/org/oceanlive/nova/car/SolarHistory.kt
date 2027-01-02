package org.oceanlive.nova.car

import android.content.Context
import android.os.SystemClock
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.oceanlive.nova.icc.BackgroundCar

/** The energy counter measures Wh, while instantaneous W describes the shape of each hour.
 * Never spread energy over an unobserved midnight or manufacture hourly samples from a delta. */
internal class SolarLedger {
    private val totals = sortedMapOf<LocalDate, Double>()
    private val hourly = sortedMapOf<LocalDate, MutableMap<Int, Pair<Long, Int>>>()
    private var lastDay: LocalDate? = null
    private var lastWh: Int? = null
    private var lastAt = 0L
    private var peak: Pair<Int,Double>? = null
    private var record: Double? = null
    private var lastPowerAt: Long? = null
    private var clock = HistoryClock()
    private var changed = false
    private var sunny = false
    private var savedAt: Long? = null

    fun add(at: LocalDateTime, wall: Long, report: SolarReport) {
        if (!clock.accept(wall)) return
        changed = true
        if ((report.watts ?: 0.0) > 0) sunny = true
        val day = at.toLocalDate()
        if (day != lastDay) {
            lastWh = null
            peak = null
            lastPowerAt = null
            lastDay = day
        }
        val wh = report.lifetimeKwh?.let { Math.round(it * 1000).toInt() }
        if (wh != null) {
            val delta = lastWh?.let { wh - it }
            // Allow counter quantization and delayed publication, reject implausible jumps.
            if (delta != null && wall > lastAt && delta >= 0 && delta <= (wall-lastAt)/3600000.0*1023+5)
                totals[day] = (totals[day] ?: 0.0) + delta/1000.0
            lastWh = wh
            lastAt = wall
        }
        report.watts?.let { watts ->
            if (watts > (peak?.second ?: 0.0)) peak = at.hour*60+at.minute to watts
            if (watts > (record ?: 0.0)) record = watts
            // Keep the foreground's faster refresh from overweighting periods spent on this page.
            val prior = lastPowerAt
            if (prior == null || wall-prior >= 29500 || wall < prior) {
                val hours = hourly.getOrPut(day) { mutableMapOf() }
                val old = hours[at.hour] ?: (0L to 0)
                hours[at.hour] = old.first + watts.toLong() to old.second + 1
                lastPowerAt = wall
            }
        }
        // Bounded by count, not age: a clock that runs ahead for a moment must not empty it. [snapshot] picks by date.
        while (hourly.size > 31) hourly.remove(hourly.firstKey())
    }

    fun snapshot(day: LocalDate, live: SolarReport): SolarReport {
        val past = hourly.filterKeys { it < day && it >= day.minusDays(30) }
        fun average(v: Pair<Long,Int>) = v.first.toDouble()/v.second
        val typical = (0..23).mapNotNull { h ->
            val samples = past.values.mapNotNull { it[h]?.let(::average) }
            if (samples.size >= 3) h to samples.average() else null
        }.toMap()
        val days = totals.filterKeys { it <= day }
        return live.copy(lifetimeKwh = live.lifetimeKwh ?: lastWh?.div(1000.0),
            hours = hourly[day].orEmpty().mapValues { average(it.value) }, typical = typical,
            peak = peak.takeIf { day == lastDay }, recordW = record, days = days,
            through = days.keys.lastOrNull(),
            yearKwh = days.filterKeys { it.year == day.year }.values.takeIf { it.isNotEmpty() }?.sum())
    }

    /** What to save at [now] (never-jumping clock, ms), or null. It is rewritten whole, so seldom, and less in the dark. */
    fun checkpoint(now: Long): String? {
        val wait = if (sunny) SAVE_MS else DARK_SAVE_MS
        if (!changed || savedAt?.let { now - it in 0 until wait } == true) return null
        savedAt = now
        changed = false
        sunny = false
        return encode()
    }

    // Compact daily totals and at most 31 x 24 hourly accumulators. No raw sample log.
    fun encode() = JSONObject().apply {
        putOpt("date",lastDay?.toString())
        putOpt("wh",lastWh)
        put("at",lastAt)
        putOpt("record",record)
        putOpt("peak",peak?.second)
        putOpt("minute",peak?.first)
        put("days",JSONObject(totals.mapKeys { it.key.toString() }))
        put("hours",JSONObject().apply {
            for ((day,values) in hourly) put(day.toString(),JSONObject().apply {
                for ((h,v) in values) put(h.toString(),org.json.JSONArray().put(v.first).put(v.second))
            })
        })
    }.toString()

    /** Keep the current counter baseline. Importing another baseline could turn the time
     * between installations into a fictitious hourly reading. */
    fun mergeMissing(other: SolarLedger) {
        for ((day,total) in other.totals) if (day !in totals && total.isFinite() && total >= 0) totals[day] = total
        for ((day,values) in other.hourly) {
            val hours = hourly.getOrPut(day) { mutableMapOf() }
            for ((h,v) in values) if (h in 0..23 && h !in hours) hours[h] = v
        }
        while (hourly.size > 31) hourly.remove(hourly.firstKey())
        record = listOfNotNull(record,other.record).filter { it in 0.0..1022.0 }.maxOrNull()
    }

    companion object {
        const val SAVE_MS = 600_000L
        const val DARK_SAVE_MS = 3_600_000L
        fun load(text: String?) = runCatching {
            val o = JSONObject(requireNotNull(text))
            SolarLedger().apply {
                if (o.has("date")) lastDay = LocalDate.parse(o.getString("date"))
                if (o.has("wh")) lastWh = o.getInt("wh")
                lastAt = o.getLong("at")
                clock = HistoryClock(lastAt)
                if (o.has("record")) record = o.getDouble("record")
                if (o.has("peak")) peak = o.getInt("minute") to o.getDouble("peak")
                val days = o.getJSONObject("days")
                for (k in days.keys()) totals[LocalDate.parse(k)] = days.getDouble(k)
                val hours = o.getJSONObject("hours")
                for (k in hours.keys()) {
                    val row = hours.getJSONObject(k)
                    hourly[LocalDate.parse(k)] = row.keys().asSequence().associateTo(mutableMapOf()) {
                        val n = row.getJSONArray(it)
                        it.toInt() to (n.getLong(0) to n.getInt(1).also { count -> require(count > 0) })
                    }
                }
            }
        }.getOrElse { SolarLedger() }
    }
}

internal object SolarHistory {
    val latest = MutableStateFlow(SolarReport())
    @Volatile var visible = false
    private val lock = Any()
    private var ledger = SolarLedger()

    private fun store(context: Context) = context.getSharedPreferences("solar-history",Context.MODE_PRIVATE)

    fun merge(context: Context, saved: String) = synchronized(lock) {
        ledger.mergeMissing(SolarLedger.load(saved))
        store(context).edit().putString("v1",ledger.encode()).apply()
        latest.value = ledger.snapshot(LocalDate.now(), SolarReport())
    }

    private var ready = false
    fun snapshotForBackup(context: Context) = synchronized(lock) {
        if (ready) ledger.encode() else store(context).getString("v1",null) ?: ledger.encode()
    }

    /** Forgets the recorded days. The car's own lifetime counter isn't ours to clear and shows again with the next reading. */
    fun clear(context: Context) = synchronized(lock) {
        ledger = SolarLedger()
        store(context).edit().remove("v1").apply()
        latest.value = SolarReport()
    }

    fun start(context: Context, scope: CoroutineScope) {
        val samples = Channel<SolarReport>(Channel.CONFLATED)
        BackgroundCar.also(SolarBridge.names, { _, _ -> if (visible) 5000L else 30000L }) { raw ->
            fun value(i: Int) = raw[SolarBridge.names[i]]?.trim()?.toIntOrNull()
            samples.trySend(SolarBridge.parse(SystemClock.elapsedRealtime(),value(0),value(1)))
        }
        scope.launch(Dispatchers.IO) {
            val store = store(context)
            synchronized(lock) {
                ledger = SolarLedger.load(store.getString("v1",null))
                ready = true
                latest.value = ledger.snapshot(LocalDate.now(),SolarReport())
            }
            for (live in samples) synchronized(lock) {
                val at = LocalDateTime.now()
                val received = live.sampledAtElapsedMs
                if (received != null) ledger.add(at,System.currentTimeMillis(),live)
                latest.value = ledger.snapshot(at.toLocalDate(),live)
                if (received != null) ledger.checkpoint(received)?.let { store.edit().putString("v1",it).apply() }
            }
        }
    }
}

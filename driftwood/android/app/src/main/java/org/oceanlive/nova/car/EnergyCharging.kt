package org.oceanlive.nova.car

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.icc.ChargeCodes
import org.oceanlive.nova.icc.LiveCatalog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

// Native counter deltas, provisionally kWh. The last two are diagnostic ONLY:
// their relationship to pack and charger totals has not yet been verified.
internal enum class ChargeUse(val label: String, suffix: String) {
    Climate("Cabin climate", "ECCCNSEEGY"),
    Conditioning("Battery conditioning", "BATTHEATGMNGCNSEEGY"),
    Accessories("Accessories", "ACSYCNSEEGY"),
    Vehicle("Vehicle charge counter", "VEHCHRGEGY"),
    Conversion("Charging efficiency counter", "CHRGEFFCNSEEGY");
    val property = "FISKER_BUS1_VCU_CHRGMOD" + suffix
}

/** Only identifies the electrical connection. AC does not identify home versus public charging. */
enum class ChargeInput {
    AC, DC;

    companion object {
        fun reported(status: Int?, mode: Int?): ChargeInput? {
            val byState = when (status) {
                ChargeCodes.AC -> AC
                ChargeCodes.DC -> DC
                ChargeCodes.FINISHED, ChargeCodes.ERROR -> return null
                else -> null
            }
            val byMode = when (mode) {
                4 -> AC
                1 -> DC
                ChargeCodes.OUT, ChargeCodes.OTHER_CAR, ChargeCodes.TRUNK -> return null
                else -> null
            }
            return if (byState != null && byMode != null && byState != byMode) null else byState ?: byMode
        }
    }
}

internal object ChargeFeed {
    private val latest = AtomicReference<Pair<Long,Map<String,Double>>?>()
    fun start() {
        BackgroundCar.also(ChargeUse.entries.map { it.property } + LiveCatalog.PACK_TEMP + LiveCatalog.CHARGE_MODE,
            { state, _ -> if (state == BackgroundCar.Doing.CHARGING) BackgroundCar.BUSY_MS else null }) {
            latest.set(SystemClock.elapsedRealtime() to parse(it))
        }
    }
    fun parse(raw: Map<String,String>) = buildMap {
        for (use in ChargeUse.entries) raw[use.property]?.trim()?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0 }?.let { put(use.name, it) }
        raw[LiveCatalog.PACK_TEMP]?.trim()?.toDoubleOrNull()?.takeIf { it in -80.0..120.0 }?.let { put("temp", it) }
        raw[LiveCatalog.CHARGE_MODE]?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..6.0 && it % 1 == 0.0 }?.let { put("mode", it) }
    }
    fun take(now: Long): Map<String,Double> {
        val (at, data) = latest.getAndSet(null) ?: return emptyMap()
        return if (now-at in 0..BackgroundCar.BUSY_MS) data else emptyMap()
    }
}

private fun JSONObject.num(key: String) = optDouble(key).takeIf { it.isFinite() }
private fun JSONObject?.numbers(): Map<String,Double> = buildMap {
    val o = this@numbers ?: return@buildMap
    for (key in o.keys()) o.num(key)?.takeIf { it >= 0 }?.let { put(key, it) }
}

data class ChargeDetail(
    val deltas: Map<String,Double> = emptyMap(),
    val firstC: Double? = null, val lastC: Double? = null,
    val powerBySoc: Map<String,Double> = emptyMap(),
    val source: String? = null, val saving: Double? = null,
    val location: String? = null, val paid: Boolean = false,
    /** The driver chose the rate or the charger type for this session: never repriced automatically. */
    val manual: Boolean = false,
    val input: ChargeInput? = null
) {
    internal fun json() = JSONObject().put("use",JSONObject(deltas)).putOpt("from",firstC).putOpt("to",lastC)
        .put("power",JSONObject(powerBySoc)).putOpt("source",source).putOpt("saving",saving)
        .putOpt("location",location).put("paid",paid).put("manual",manual).putOpt("input",input?.name)
    /** The price was set by the driver, not by the saved rates. */
    internal val ownPrice get() = paid || manual
    /** This session, then [other]: what the driver entered for the first part stays. */
    internal fun merge(other: ChargeDetail) = ChargeDetail(
        (deltas.keys + other.deltas.keys).associateWith { (deltas[it] ?: 0.0) + (other.deltas[it] ?: 0.0) },
        firstC ?: other.firstC, other.lastC ?: lastC, powerBySoc + other.powerBySoc,
        if (ownPrice) source else other.source ?: source, saving, location ?: other.location, paid, manual,
        input ?: other.input)
    companion object {
        internal fun read(o: JSONObject?) = if (o == null) ChargeDetail() else ChargeDetail(
            o.optJSONObject("use").numbers(),o.num("from"),o.num("to"),o.optJSONObject("power").numbers(),
            o.optString("source").takeIf { it.isNotBlank() },o.num("saving"),
            o.optString("location").takeIf { it.isNotBlank() },o.optBoolean("paid"),o.optBoolean("manual"),
            ChargeInput.entries.find { it.name == o.optString("input") })
    }
}

internal class ChargeRecorder {
    private val counters = EnergyCounters()
    private var detail = ChargeDetail()
    /** The last mode read: it comes with some samples only, while the status is there with each and may be older. */
    private var mode: Int? = null
    fun add(sample: TripSample) {
        val data = sample.chargeReadings
        data["mode"]?.let { mode = it.toInt() }
        val input = ChargeInput.reported(sample.chargeStatus, mode)
        if (input != null && input != detail.input) detail = detail.copy(input = input)
        if (data.isNotEmpty()) {
            counters.sample(data - "temp" - "mode", sample.mono)
            data["temp"]?.let { detail = detail.copy(firstC = detail.firstC ?: it, lastC = it) }
        }
        val soc = sample.soc?.takeIf { it in 0.0..100.0 }?.toInt()?.toString() ?: return
        val kw = sample.powerKw?.takeIf { it in .01..500.0 } ?: return
        // At most one observed point per whole SOC percent. Never infer SOC from elapsed time.
        if (soc !in detail.powerBySoc) detail = detail.copy(powerBySoc = detail.powerBySoc + (soc to kw))
    }
    fun snapshot() = detail.copy(deltas = counters.snapshot())
    fun checkpoint() = detail.json().put("counts",counters.checkpoint())
    fun restore(o: JSONObject?) {
        detail = ChargeDetail.read(o)
        counters.restore(o?.optJSONObject("counts"))
    }
}

internal enum class ChargeSource(val label: String) { Home("Home AC"), Public("Public AC"), Fast("DC fast") }
internal data class ChargeRates(val peak: Double? = null, val off: Double? = null, val publicAc: Double? = null,
    val fast: Double? = null, val start: Int = 1380, val end: Int = 360, val ac: ChargeSource? = null) {
    fun json() = JSONObject().putOpt("peak",peak).putOpt("off",off).putOpt("public",publicAc)
        .putOpt("fast",fast).put("start",start).put("end",end).putOpt("ac",ac?.name).toString()
    fun source(peakKw: Double, input: ChargeInput? = null) = when {
        input == ChargeInput.DC -> ChargeSource.Fast
        input == ChargeInput.AC -> ac
        peakKw > TripDetector.DC_KW -> ChargeSource.Fast
        peakKw > 0 -> ac
        else -> null
    }
    // Split by local clock time, including overnight windows and daylight saving changes.
    // Approximate energy as uniform over the interval when the tariff changes mid-charge.
    fun rate(source: ChargeSource?, from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): Double? {
        when (source) {
            ChargeSource.Fast -> return fast
            ChargeSource.Public -> return publicAc
            null -> return null
            else -> Unit
        }
        if (off == null || start == end) return peak
        if (to - from > 7 * 86400000L) return null
        var at = from
        val stop = maxOf(to, from + 1)
        var cheap = 0L
        while (at < stop) {
            val d = Instant.ofEpochMilli(at).atZone(zone)
            val minute = d.hour * 60 + d.minute
            val next = minOf(stop, at + 60000L - Math.floorMod(at,60000L))
            if (if (start < end) minute in start until end else minute >= start || minute < end) cheap += next-at
            at = next
        }
        if (cheap == stop-from) return off
        return peak?.let { it + (off-it) * cheap / (stop-from) }
    }
    fun priced(c: ChargeSession, source: ChargeSource? = source(c.peakKw, c.detail.input)): ChargeSession {
        val rate = rate(source,c.start,c.end)
        val amount = c.takenKwh ?: c.addedKwh
        val saving = if (source == ChargeSource.Home && rate != null && peak != null)
            (peak-rate).coerceAtLeast(0.0)*amount else null
        return c.copy(cost = rate?.times(amount) ?: c.cost, detail = c.detail.copy(source=source?.name,saving=saving))
    }
    /** Prices a session that was just recorded or grew, unless the driver set its price. */
    fun recorded(c: ChargeSession) = if (c.detail.ownPrice) c else priced(c)
    companion object {
        fun prefs(context: Context) = context.getSharedPreferences("chargePricing",Context.MODE_PRIVATE)
        fun read(context: Context) = decode(prefs(context).getString("rates",null))
        fun decode(raw: String?) = runCatching {
            val j = JSONObject(requireNotNull(raw))
            ChargeRates(j.num("peak"),j.num("off"),j.num("public"),j.num("fast"),j.getInt("start"),j.getInt("end"),
                ChargeSource.entries.find { it.name == j.optString("ac") })
        }.getOrDefault(ChargeRates())
    }
}

/** The energy a price applies to: what the charger gave when known, else what reached the battery. */
internal val ChargeSession.billedKwh get() = takenKwh ?: addedKwh
/** Pack energy was read for all but a sliver of the session, so it can be compared with the battery % or the charger. */
internal val ChargeSession.complete get() = !estimated && !unseen && gapMs * 100 <= durationMs
internal val ChargeSession.supplied get() = takenKwh?.takeIf { complete && it >= addedKwh && it > 0 }

/** [this] with what the driver changed in [edit], which may have been made before the session grew. */
internal fun ChargeSession.withEdit(edit: ChargeSession): ChargeSession {
    val placed = copy(detail = detail.copy(location = edit.detail.location))
    if (!edit.detail.ownPrice) return placed
    val cost = if (edit.detail.paid || edit.billedKwh <= 0) edit.cost else edit.cost?.times(billedKwh / edit.billedKwh)
    return placed.copy(cost = cost, detail = placed.detail.copy(source = edit.detail.source, saving = edit.detail.saving,
        paid = edit.detail.paid, manual = edit.detail.manual))
}

internal class ChargingStats(val sessions: List<ChargeSession>) {
    val matched = sessions.filter { it.supplied != null }
    val supplied = matched.sumOf { it.supplied!! }
    val stored = matched.sumOf { it.addedKwh }
    val efficiency = if (supplied > 0) 100 * stored / supplied else null
    val added = sessions.sumOf { it.addedKwh }
    val priced = sessions.filter { it.cost != null }
    /** Of the [priced] sessions only: say so when there are others. */
    val cost = if (priced.isNotEmpty()) priced.sumOf { it.cost!! } else null
    val allPriced = priced.size == sessions.size
    val estimated = sessions.count { it.estimated }
    val billed = priced.sumOf { it.billedKwh }
    val meanRate = if (billed > 0) cost?.div(billed) else null
}

internal fun chargeDays(history: List<ChargeSession>, period: String, today: LocalDate, zone: ZoneId,
    keptSince: LocalDate? = null): Pair<LocalDate,List<ChargeSession>> {
    val days = period.substringBefore(' ').toLongOrNull()
    val wanted = days?.let { today.minusDays(it-1) } ?: history.minOfOrNull { it.start.tripDay(zone) } ?: today
    val first = if (keptSince != null && keptSince in wanted..today) keptSince else wanted
    return first to history.filter { it.start.tripDay(zone) in first..today }.sortedByDescending { it.start }
}

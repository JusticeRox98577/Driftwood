package org.oceanlive.nova.car

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.icc.ChargeCodes
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.icc.OffPeak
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
    val input: ChargeInput? = null,
    /** Nobody saw when it ran: priced in the hours the car was set to. */
    val likely: Boolean = false,
    /** At the map's Home, or away from it (car/ChargePlace.kt, or as the driver said); null: not known. */
    val home: Boolean? = null,
    /** ... the driver said so. */
    val homeSaid: Boolean = false,
    /** The price of a kWh the driver gave for this charge. */
    val rate: Double? = null
) {
    internal fun json() = JSONObject().put("use",JSONObject(deltas)).putOpt("from",firstC).putOpt("to",lastC)
        .put("power",JSONObject(powerBySoc)).putOpt("source",source).putOpt("saving",saving)
        .putOpt("location",location).put("paid",paid).put("manual",manual).putOpt("input",input?.name)
        .putOpt("likely",true.takeIf { likely }).putOpt("home",home).putOpt("homeSaid",true.takeIf { homeSaid }).putOpt("rate",rate)
    /** The price was set by the driver, not by the saved rates. */
    internal val ownPrice get() = paid || manual
    /** This session, then [other]: what the driver entered for the first part stays. */
    internal fun merge(other: ChargeDetail) = ChargeDetail(
        (deltas.keys + other.deltas.keys).associateWith { (deltas[it] ?: 0.0) + (other.deltas[it] ?: 0.0) },
        firstC ?: other.firstC, other.lastC ?: lastC, powerBySoc + other.powerBySoc,
        if (ownPrice) source else other.source ?: source, saving, location ?: other.location, paid, manual || !ownPrice && other.rate != null,
        input ?: other.input, home = if (other.homeSaid || home == null) other.home else home, homeSaid = homeSaid || other.homeSaid, rate = rate ?: other.rate.takeUnless { ownPrice })
    companion object {
        internal fun read(o: JSONObject?) = if (o == null) ChargeDetail() else ChargeDetail(
            o.optJSONObject("use").numbers(),o.num("from"),o.num("to"),o.optJSONObject("power").numbers(),
            o.optString("source").takeIf { it.isNotBlank() },o.num("saving"),
            o.optString("location").takeIf { it.isNotBlank() },o.optBoolean("paid"),o.optBoolean("manual"),
            ChargeInput.entries.find { it.name == o.optString("input") },o.optBoolean("likely"),
            if (o.has("home")) o.optBoolean("home") else null,o.optBoolean("homeSaid"),o.num("rate"))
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
    /** At home or not, as it was found; what the driver said stays. */
    fun found(home: Boolean) { if (detail.home == null) detail = detail.copy(home = home) }
    val home get() = detail.home
    /** The driver says where this charge is ([home]), or what its kWh costs ([rate]). */
    fun say(home: Boolean?, rate: Double?) {
        if (home != null) detail = detail.copy(home = home, homeSaid = true)
        if (rate != null) detail = detail.copy(rate = rate, manual = true)
    }
    fun snapshot() = detail.copy(deltas = counters.snapshot())
    fun checkpoint() = detail.json().put("counts",counters.checkpoint())
    fun restore(o: JSONObject?) {
        detail = ChargeDetail.read(o)
        counters.restore(o?.optJSONObject("counts"))
    }
}

internal enum class ChargeSource(val label: String) { Home("Home AC"), Public("Public AC"), Fast("DC fast") }
/**
 * What a charge costs: at home by the plan's hours ([home], Tariff.kt), on public AC and on a fast charger one price each. An AC charge is at
 * home or public by where the car stands (ChargePlace.kt). [ac]: which of them it is where that isn't known; null: the home plan's usual price (TripLog.pricePerKwh), as for anything without a price of its own here.
 */
internal data class ChargeRates(val home: Tariff = Tariff.simple(), val publicAc: Double? = null,
    val fast: Double? = null, val ac: ChargeSource? = null) {
    /** One window a day, the same every day. */
    constructor(peak: Double?, off: Double?, publicAc: Double? = null, fast: Double? = null, start: Int = 1380, end: Int = 360, ac: ChargeSource? = null) :
        this(Tariff.simple(peak, off, start, end), publicAc, fast, ac)

    /** Any amount was filled in, also only a plan's cheap hours: all of them are in the currency here. */
    val anyPrice: Boolean get() = (home.prices + publicAc + fast).any(::isPrice)

    fun json() = JSONObject().put("home",home.json()).putOpt("public",publicAc)
        .putOpt("fast",fast).putOpt("ac",ac?.name).toString()
    fun source(peakKw: Double, input: ChargeInput? = null, atHome: Boolean? = null) = when {
        input == ChargeInput.DC -> ChargeSource.Fast
        input == ChargeInput.AC -> ac(atHome)
        peakKw > TripDetector.DC_KW -> ChargeSource.Fast
        peakKw > 0 -> ac(atHome)
        else -> null
    }
    private fun ac(atHome: Boolean?) = when (atHome) { true -> ChargeSource.Home; false -> ChargeSource.Public; null -> ac ?: ChargeSource.Home.takeIf { home.priced } }
    /** The same for a whole session. One that nobody saw (the screen slept) was AC when it took no longer than AC would have. */
    fun source(c: ChargeSession): ChargeSource? = source(c.peakKw,c.detail.input,c.detail.home)
        ?: ac(c.detail.home).takeIf { c.unseen && c.detail.input==null && c.peakKw<=0 && c.billedKwh*3600000<=AC_KW*c.durationMs }
    // Split by local clock time, including overnight windows and daylight saving changes.
    // Approximate energy as uniform over the interval when the tariff changes mid-charge.
    fun rate(source: ChargeSource?, from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): Double? = when (source) {
        ChargeSource.Fast -> fast
        ChargeSource.Public -> publicAc
        ChargeSource.Home -> home.mean(from,to,zone)
        null -> null
    }
    /**
     * When a charge that nobody saw ran, as far as it can be told: in the hours the car had been [set] to, when its energy fits
     * there and nothing seen of it says otherwise. Null: not known, so any time from its start to its end.
     */
    internal fun likely(c: ChargeSession, set: OffPeak.Settings?, zone: ZoneId): List<LongRange>? {
        if (!c.unseen || set == null || !set.on || c.durationMs > 7*86400000L) return null
        val begin = Instant.ofEpochMilli(c.start).atZone(zone)
        if (c.peakKw > 0 && !OffPeak.inside(set, begin.hour*60+begin.minute)) return null
        val last = Instant.ofEpochMilli(c.end).atZone(zone).toLocalDate()
        val spans = generateSequence(begin.toLocalDate().minusDays(1)) { it.plusDays(1) }.takeWhile { it <= last }.mapNotNull { day ->
            fun at(d: LocalDate, minute: Int) = d.atTime(minute/60,minute%60).atZone(zone).toInstant().toEpochMilli()
            val from = maxOf(c.start,at(day,set.start))
            val to = minOf(c.end,at(if (set.end > set.start) day else day.plusDays(1),set.end))
            (from..to).takeIf { to > from }
        }.toList()
        return spans.takeIf { s -> s.sumOf { it.last-it.first }*AC_KW >= c.billedKwh*3600000 }
    }
    fun priced(c: ChargeSession, source: ChargeSource? = source(c), set: OffPeak.Settings? = null, zone: ZoneId = ZoneId.systemDefault()): ChargeSession {
        val hours = if (source == ChargeSource.Home) likely(c,set,zone) else null
        val rate = if (hours == null) rate(source,c.start,c.end,zone) else {
            val parts = hours.map { rate(source,it.first,it.last,zone) to it.last-it.first }
            if (parts.any { it.first == null }) null else if (parts.size == 1) parts[0].first
            else parts.sumOf { it.first!!*it.second }/parts.sumOf { it.second }
        }
        val amount = c.takenKwh ?: c.addedKwh
        val top = if (source == ChargeSource.Home) home.top(Instant.ofEpochMilli(c.start).atZone(zone).toLocalDate()) else null
        val saving = if (rate != null && top != null) (top-rate).coerceAtLeast(0.0)*amount else null
        return c.copy(cost = rate?.times(amount) ?: c.cost, detail = c.detail.copy(source=source?.name,saving=saving,likely=hours!=null && rate!=null))
    }
    /** Prices a session that was just recorded or grew, unless the driver set its price. [set]: the hours the car was set to. */
    fun recorded(c: ChargeSession, set: OffPeak.Settings? = null, zone: ZoneId = ZoneId.systemDefault()) = if (c.detail.ownPrice) c else priced(c,set=set,zone=zone)
    /** What the driver says of a finished charge: where it was ([home]), or what its kWh cost ([rate]). [standard]: for a place without a price. */
    fun said(c: ChargeSession, home: Boolean?, rate: Double?, standard: Double? = null, set: OffPeak.Settings? = null, zone: ZoneId = ZoneId.systemDefault()): ChargeSession {
        val at = if (home == null) c else c.copy(detail = c.detail.copy(home = home, homeSaid = true))
        // (what it cost by the other place's price says nothing here)
        return if (rate == null) recorded(if (home == null || c.detail.ownPrice) at else at.copy(cost = standard?.times(c.billedKwh)),set,zone)
            else at.copy(cost = rate*c.billedKwh, detail = at.detail.copy(rate = rate, manual = true, paid = false, saving = null))
    }
    companion object {
        /** The most an Ocean takes on AC, with what is lost on the way. */
        private const val AC_KW = 12.0
        private var kept: ChargeRates? = null
        private fun prefs(context: Context) = context.getSharedPreferences("chargePricing",Context.MODE_PRIVATE)
        /** Kept once read: the schedule asks every few seconds. */
        @Synchronized fun read(context: Context): ChargeRates = kept ?: decode(prefs(context).getString("rates",null)).also { kept = it }
        @Synchronized fun save(context: Context, r: ChargeRates) {
            kept = r
            prefs(context).edit().putString("rates",r.json()).apply()
            TripLog.follow(r.home)
        }
        /** They were written by somebody else (a backup restored): read anew. */
        @Synchronized internal fun reread() { kept = null }
        @Synchronized internal fun forgetForTest() { kept = null }
        fun decode(raw: String?) = runCatching {
            val j = JSONObject(requireNotNull(raw))
            val ac = ChargeSource.entries.find { it.name == j.optString("ac") }
            // before the plans: two prices and one window
            // (what is no price, from a damaged backup, is none)
            fun price(name: String) = j.num(name).takeIf(::isPrice)
            if (j.has("home")) ChargeRates((Tariff.read(j.getJSONObject("home")) ?: Tariff.simple()).let { h -> h.copy(prices = h.prices.map { it.takeIf(::isPrice) }) },price("public"),price("fast"),ac)
            else ChargeRates(price("peak"),price("off"),price("public"),price("fast"),j.getInt("start"),j.getInt("end"),ac)
        }.getOrDefault(ChargeRates())
        private fun isPrice(v: Double?) = v != null && v.isFinite() && v >= 0
    }
}

/** The energy a price applies to: what the charger gave when known, else what reached the battery. */
internal val ChargeSession.billedKwh get() = takenKwh ?: addedKwh
/** Pack energy was read for all but a sliver of the session, so it can be compared with the battery % or the charger. */
internal val ChargeSession.complete get() = !estimated && !unseen && gapMs * 100 <= durationMs
internal val ChargeSession.supplied get() = takenKwh?.takeIf { complete && it >= addedKwh && it > 0 }

/** [this] with what the driver changed in [edit], which may have been made before the session grew. */
internal fun ChargeSession.withEdit(edit: ChargeSession): ChargeSession {
    val placed = copy(detail = detail.copy(location = edit.detail.location, home = edit.detail.home ?: detail.home, homeSaid = edit.detail.homeSaid || detail.homeSaid))
    if (!edit.detail.ownPrice) return placed
    val cost = if (edit.detail.paid || edit.billedKwh <= 0) edit.cost else edit.cost?.times(billedKwh / edit.billedKwh)
    return placed.copy(cost = cost, detail = placed.detail.copy(source = edit.detail.source, saving = edit.detail.saving,
        paid = edit.detail.paid, manual = edit.detail.manual, rate = edit.detail.rate))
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

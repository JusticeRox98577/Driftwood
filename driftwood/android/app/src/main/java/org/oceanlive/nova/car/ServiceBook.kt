package org.oceanlive.nova.car

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.oceanlive.nova.cluster.Units
import java.io.File
import kotlin.math.roundToInt

/**
 * The service jobs the driver wants to be reminded of: every so many miles, months or both, counted from the day it was done
 * last. Driftwood knows no intervals of its own: a job counts only once the driver has chosen how often. Kept in a small file
 * on the car. The counting is pure (ServiceBookTest).
 */
object ServiceBook {
    enum class Job(val title: String) {
        TIRES("Rotate the tires"), CABIN_FILTER("Cabin air filter"), BRAKE_FLUID("Brake fluid"), COOLANT("Coolant change"), WIPERS("Wiper blades"), CHECK_UP("Check-up at a workshop"),
    }

    /**
     * How often ([everyKm], [everyMonths]; null: not by that), and since when: the odometer and the day of the last time, or of
     * the day it was set up ([done] false).
     */
    data class Plan(val everyKm: Double? = null, val everyMonths: Int? = null, val fromKm: Double? = null, val fromAt: Long? = null, val done: Boolean = false) {
        val set: Boolean get() = everyKm != null || everyMonths != null
    }

    /** What is left: [km] and [days], below 0 when it is over; null: not counted, or it can't be. */
    data class Left(val km: Double?, val days: Int?) {
        val due: Boolean get() = km != null && km <= 0 || days != null && days <= 0
    }

    private const val DAY_MS = 86_400_000L

    /** Pure: what is left of [p] now. An odometer lower than it was, or a clock set back, counts for nothing. */
    fun left(p: Plan, km: Double?, now: Long): Left {
        val byKm = if (p.everyKm == null || p.fromKm == null || km == null || km < p.fromKm - 1) null else p.fromKm + p.everyKm - km
        val days = if (p.everyMonths == null || p.fromAt == null || now < p.fromAt - DAY_MS) null else {
            val then = java.util.Calendar.getInstance().apply { timeInMillis = p.fromAt; add(java.util.Calendar.MONTH, p.everyMonths) }.timeInMillis
            Math.floorDiv(then - now + DAY_MS / 2, DAY_MS).toInt()
        }
        return Left(byKm, days)
    }

    /** Pure: "In 1,200 mi or 3 months", "Due now", "Every 5,000 mi, once the odometer is read"; null: not set up. */
    fun words(p: Plan, km: Double?, now: Long, units: Units): String? {
        if (!p.set) return null
        val l = left(p, km, now)
        if (l.due) return "Due now"
        val parts = listOfNotNull(l.km?.let { distance(it, units) }, l.days?.let { time(it) })
        return if (parts.isNotEmpty()) "In " + parts.joinToString(" or ") else "Every " + listOfNotNull(p.everyKm?.let { every(it, units) }, p.everyMonths?.let { months(it) }).joinToString(" or ") +
            if (p.everyKm != null) ", once the odometer is read" else ""
    }

    /** In round numbers: to the ten below a thousand, above it to the hundred. */
    private fun distance(km: Double, units: Units): String {
        val d = units.distance(km)
        val step = if (d < 1000) 10 else 100
        return thousands(maxOf(step, (d / step).roundToInt() * step)) + " " + units.distance
    }

    private fun time(days: Int): String = when {
        days == 1 -> "1 day"
        days < 14 -> "$days days"
        days < 60 -> "${(days / 7.0).roundToInt()} weeks"
        else -> months((days / 30.44).roundToInt())
    }

    private fun thousands(n: Int): String = String.format(java.util.Locale.US, "%,d", n)
    fun months(n: Int): String = if (n == 1) "1 month" else "$n months"
    /** How often, as it was chosen: to the five hundred, so that it stays round in the other unit too. */
    fun every(km: Double, units: Units): String = thousands((units.distance(km) / 500).roundToInt() * 500) + " " + units.distance

    val MONTHS = listOf(3, 6, 12, 18, 24, 36, 48, 60)
    private const val STEP = 1_000
    private const val MOST = 100_000

    /** Pure: one step more or less, in the driver's own unit; below the least it isn't counted by distance. */
    fun stepKm(now: Double?, up: Boolean, units: Units): Double? {
        val d = now?.let { (units.distance(it) / 500).roundToInt() * 500 } ?: 0
        val next = if (up) (d / STEP + 1) * STEP else (d + STEP - 1) / STEP * STEP - STEP
        return if (next <= 0) null else minOf(next, MOST) * (if (units == Units.MI) Units.KM_PER_MI else 1.0)
    }

    fun stepMonths(now: Int?, up: Boolean): Int? =
        if (up) (if (now == null) MONTHS.first() else MONTHS.firstOrNull { it > now } ?: MONTHS.last()) else now?.let { n -> MONTHS.lastOrNull { it < n } }

    /** Pure: [p] with another interval. The first one counts from today on, also after it was switched off for a while; once it was done, that day stays. */
    fun change(p: Plan, everyKm: Double?, everyMonths: Int?, km: Double?, now: Long): Plan =
        (if (p.set || p.done) p else Plan()).let { it.copy(everyKm = everyKm, everyMonths = everyMonths, fromKm = it.fromKm ?: km, fromAt = it.fromAt ?: now) }

    /** Pure: done today. */
    fun done(p: Plan, km: Double?, now: Long): Plan = p.copy(fromKm = km, fromAt = now, done = true)

    /** Pure: counts by distance from [km] on where the odometer couldn't be read before; the same object when there is nothing to fill in. */
    fun filled(p: Plan, km: Double?): Plan = if (p.everyKm != null && p.fromKm == null && km != null) p.copy(fromKm = km) else p

    /** Pure: the first job that is due, in the order they stand on the page. */
    fun due(all: Map<Job, Plan>, km: Double?, now: Long): Job? = Job.entries.firstOrNull { j -> all[j]?.let { left(it, km, now).due } == true }

    fun encode(all: Map<Job, Plan>): String = JSONObject().apply {
        for ((j, p) in all) put(j.name, JSONObject().apply {
            p.everyKm?.let { put("everyKm", it) }; p.everyMonths?.let { put("everyMonths", it) }; p.fromKm?.let { put("fromKm", it) }; p.fromAt?.let { put("fromAt", it) }
            if (p.done) put("done", true)
        })
    }.toString()

    /** What can't be read is left out; a broken file is an empty book. */
    fun decode(text: String?): Map<Job, Plan> {
        val o = runCatching { JSONObject(text ?: "") }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<Job, Plan>()
        for (j in Job.entries) o.optJSONObject(j.name)?.let { p ->
            fun num(k: String) = p.optDouble(k).takeIf { it.isFinite() && it >= 0 }
            out[j] = Plan(num("everyKm")?.takeIf { it > 0 }, num("everyMonths")?.toInt()?.takeIf { it in 1..120 }, num("fromKm"), num("fromAt")?.toLong(), p.optBoolean("done"))
        }
        return out
    }

    // ---- the book on this car ----

    private val _plans = MutableStateFlow<Map<Job, Plan>>(emptyMap())
    val plans: StateFlow<Map<Job, Plan>> = _plans.asStateFlow()
    private const val FILE = "service.json"
    private var loaded = false
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "service-book").apply { isDaemon = true } }

    /** Reads the book, once. Off the main thread. */
    @Synchronized fun load(dir: File) {
        if (loaded) return
        loaded = true
        _plans.value = decode(runCatching { File(dir, FILE).readText() }.getOrNull()) + _plans.value
    }

    /** [p] for [j]; written at once, whole or not at all. */
    @Synchronized fun set(dir: File, j: Job, p: Plan) {
        val all = _plans.value + (j to p)
        _plans.value = all
        writer.execute { runCatching { val t = File(dir, "$FILE.new"); t.writeText(encode(all)); t.renameTo(File(dir, FILE)) } }
    }

    /** [filled] for the whole book. */
    fun fill(dir: File, km: Double?) { for ((j, p) in _plans.value) filled(p, km).let { if (it !== p) set(dir, j, it) } }

    internal fun setForPreview(all: Map<Job, Plan>) { _plans.value = all }
}

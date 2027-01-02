package org.oceanlive.nova.car

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * Pure: what a kWh costs at home, by the hour, for weekdays and weekends, by month (TariffTest). The costs of a charge
 * (EnergyCharging.kt) and the cheapest hours (icc/OffPeak.kt) both go by it. The driver's own, or a utility's plan (RateBook.kt), and
 * then still the driver's to change. What a plan costs by the day isn't in it.
 */
data class Tariff(
    /** By number; the first is the dearest, and stands for one that has no price yet. */
    val prices: List<Double?>,
    val seasons: List<Season>,
    /** January to December: each one's place in [seasons]. */
    val months: List<Int> = List(12) { 0 },
    /** What counts as weekend, whatever day it is; [onMonday]: one that falls on a Sunday is kept on the Monday. */
    val holidays: Set<Holiday> = emptySet(), val onMonday: Boolean = false,
    val utility: String? = null, val plan: String? = null,
    /** Day of the month unknown in neither: in force since, and last checked by the source. Null: not known. */
    val since: LocalDate? = null, val updated: LocalDate? = null,
    /** The plan costs more after so many kWh; only its first step is here. */
    val tiered: Boolean = false,
    /** The plan also charges for the highest power, which is not in here. */
    val demand: Boolean = false,
    /** Its prices are for the delivery only: the supply is bought separately, and comes on top. */
    val part: Boolean = false,
    /** [updated] is the day it was read in the utility's own tariff, not one of a source that passes it on. */
    val checked: Boolean = false,
    /** Its [terms] as the utility's plan has them, kept to know what the driver changed. Null: the driver's own, or saved before this was kept. */
    val listed: String? = null,
    /** A Saturday has the weekday's hours, and [Season.weekend] is for Sundays and the holidays. */
    val workSaturday: Boolean = false,
    /** From this day on the utility has other prices: some set a part of them anew each month. Null: not known. */
    val changes: LocalDate? = null,
) {
    /** A day's hours: each price's number from a minute on, the first from 0. */
    data class Day(val parts: List<Part>) {
        data class Part(val from: Int, val price: Int)
        fun price(minute: Int): Int = parts.last { it.from <= minute }.price
        fun end(i: Int): Int = parts.getOrNull(i + 1)?.from ?: DAY

        // ---- what the driver changes by hand; the same price twice in a row is one part
        private fun of(p: List<Part>) = Day(p.filterIndexed { i, x -> i == 0 || p[i - 1].price != x.price })
        fun priced(i: Int, price: Int): Day = of(parts.mapIndexed { k, p -> if (k == i) p.copy(price = price) else p })
        fun mayMove(i: Int, up: Boolean): Boolean = i > 0 && if (up) parts[i].from + STEP < end(i) else parts[i].from - STEP > parts[i - 1].from
        fun move(i: Int, up: Boolean): Day = if (!mayMove(i, up)) this else Day(parts.mapIndexed { k, p -> if (k == i) p.copy(from = p.from + if (up) STEP else -STEP) else p })
        fun without(i: Int): Day = if (parts.size < 2) this else of(parts.filterIndexed { k, _ -> k != i }.mapIndexed { k, p -> if (k == 0) p.copy(from = 0) else p })
        /** A new part in the second half of the longest one, at another of [count] prices. */
        fun split(count: Int): Day {
            val i = parts.indices.maxByOrNull { end(it) - parts[it].from }!!
            val half = (parts[i].from + end(i)) / 2 / STEP * STEP
            if (count < 2 || half <= parts[i].from) return this
            return of(parts.take(i + 1) + Part(half, (parts[i].price + 1) % count) + parts.drop(i + 1))
        }
    }
    data class Season(val week: Day, val weekend: Day = week)

    fun price(number: Int): Double? = prices[number] ?: prices[0]
    fun season(date: LocalDate): Season = seasons[months[date.monthValue - 1]]
    fun countsAsWeekend(date: LocalDate): Boolean = date.dayOfWeek >= (if (workSaturday) DayOfWeek.SUNDAY else DayOfWeek.SATURDAY) || holidays.any { it.on(date, onMonday) }
    fun day(date: LocalDate): Day = season(date).let { if (countsAsWeekend(date)) it.weekend else it.week }
    fun at(t: LocalDateTime): Double? = price(day(t.toLocalDate()).price(t.hour * 60 + t.minute))

    /** The prices a season has, dearest first. */
    fun numbers(s: Season): List<Int> = (s.week.parts + s.weekend.parts).map { it.price }.distinct().sortedWith(compareByDescending<Int> { price(it) ?: 0.0 }.thenBy { it })
    /** The dearest price of [date]'s season: what charging at the wrong time would cost. */
    fun top(date: LocalDate): Double? = numbers(season(date)).mapNotNull { price(it) }.maxOrNull()
    val priced: Boolean get() = prices[0] != null
    /** It has hours that cost less than others. */
    fun hasCheap(s: Season): Boolean = s.week.let(::cheapest) != null || s.weekend.let(::cheapest) != null

    /** The hours of [day] that cost least; the whole of it where all cost the same. */
    fun cheap(date: LocalDate): List<IntRange> = day(date).let { d -> (cheapest(d) ?: listOf(0 until DAY)) }
    private fun cheapest(d: Day): List<IntRange>? {
        val least = d.parts.mapNotNull { price(it.price) }.minOrNull() ?: return null
        val out = d.parts.indices.filter { price(d.parts[it].price) == least }.map { d.parts[it].from until d.end(it) }
        return out.takeIf { o -> o.sumOf { it.last - it.first + 1 } < DAY }
    }

    /**
     * What a kWh cost on average from [from] to [to], taken in evenly all the time; null where a price is missing. By the local clock:
     * the hour that is there twice when summer time ends counts twice.
     */
    fun mean(from: Long, to: Long, zone: ZoneId): Double? = mean(from, to, zone, ::at)
    internal fun mean(from: Long, to: Long, zone: ZoneId, of: (LocalDateTime) -> Double?): Double? {
        if (to - from > LONGEST) return null
        val stop = maxOf(to, from + 1)
        var at = from; var sum = 0.0
        // one price all along is that price, not what is left of it after the sums
        var first: Double? = null; var same = true
        while (at < stop) {
            val p = of(LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone)) ?: return null
            if (first == null) first = p else if (p != first) same = false
            val next = minOf(stop, at + MINUTE - Math.floorMod(at, MINUTE))
            sum += p * (next - at); at = next
        }
        return if (same) first else sum / (stop - from)
    }

    // ---- what the driver changes by hand
    /** What a kWh costs on [day] as a whole, for what has no hours of its own; of a plan that isn't filled in yet, what there is. */
    fun usual(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Double? =
        mean(day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), zone) ?: prices.filterNotNull().takeIf { it.isNotEmpty() }?.average()
    /** The price that stands for the others; where nothing was filled in or changed yet it is the only one. */
    fun withBase(v: Double): Tariff = if (this == simple()) one(v) else withPrice(0, v)
    fun withPrice(number: Int, v: Double?): Tariff = copy(prices = prices.mapIndexed { i, p -> if (i == number) v else p })
    fun withSeason(i: Int, s: Season): Tariff = copy(seasons = seasons.mapIndexed { k, x -> if (k == i) s else x })
    fun morePrices(): Tariff = if (prices.size < MOST_PRICES) copy(prices = prices + null) else this
    fun used(number: Int): Boolean = seasons.any { s -> number in numbers(s) }
    /** Without a price no hour has; the first stays, as it stands for the others. */
    fun withoutPrice(number: Int): Tariff {
        if (number == 0 || number !in prices.indices || used(number)) return this
        fun d(x: Day) = Day(x.parts.map { if (it.price > number) it.copy(price = it.price - 1) else it })
        return copy(prices = prices.filterIndexed { i, _ -> i != number }, seasons = seasons.map { Season(d(it.week), d(it.weekend)) })
    }
    /** [month] (0: January) goes to season [to]; a season without a month goes. */
    fun withMonth(month: Int, to: Int): Tariff = pruned(copy(months = months.mapIndexed { i, s -> if (i == month) to else s }))
    /** One more, like season [like], with half of its months. */
    fun moreSeasons(like: Int): Tariff {
        val own = inOrder(like)
        if (own.size < 2 || seasons.size >= MOST_SEASONS) return this
        val move = own.drop((own.size + 1) / 2).toSet()
        return copy(seasons = seasons + seasons[like], months = months.mapIndexed { i, s -> if (i in move) seasons.size else s })
    }
    fun withoutSeason(i: Int): Tariff = if (seasons.size < 2) this else pruned(copy(months = months.map { if (it == i) (if (i == 0) 1 else 0) else it }))
    private fun pruned(t: Tariff): Tariff {
        val kept = t.seasons.indices.filter { it in t.months }
        return t.copy(seasons = kept.map { t.seasons[it] }, months = t.months.map { kept.indexOf(it) })
    }
    /** The months of a season (0: January) in the order they come, from the first after another one's. */
    fun inOrder(season: Int): List<Int> {
        val first = (0..11).firstOrNull { months[it] == season && months[(it + 11) % 12] != season } ?: 0
        return (0..11).map { (first + it) % 12 }.filter { months[it] == season }
    }

    /** What a kWh costs, and when. */
    val terms: String get() = prices.joinToString(",") + " " + hours() + " " + days(holidays, onMonday, workSaturday)
    /** As it was picked: the driver changed nothing since. */
    val untouched: Boolean get() = listed != null && listed == terms
    /** Read in the utility's own tariff, and nothing there says that the prices have changed by [today]. */
    fun surelyNow(today: LocalDate): Boolean = checked && !over(today) && !oldPlan(updated, today)
    fun over(today: LocalDate): Boolean = changes != null && today >= changes
    /** Whether [now], the same plan as the list has it today, costs something else, or at other hours; less than a hundredth of a cent is no difference. */
    fun changedIn(now: Tariff): Boolean = hours() != now.hours() || seasons.any { it.week != it.weekend } && (holidays != now.holidays || onMonday != now.onMonday || workSaturday != now.workSaturday) ||
        prices.size != now.prices.size || prices.zip(now.prices).any { (a, b) -> if (a == null || b == null) a != b else Math.abs(a - b) >= .0001 }

    // ---- as text
    /** The hours as one text, also what the utilities' plans have: twelve letters for the months' seasons, then each season's weekday / weekend, as price letter and minute. */
    fun hours(): String {
        fun d(x: Day) = x.parts.joinToString("") { "${'a' + it.price}${it.from}" }
        return months.joinToString("") { ('a' + it).toString() } + "|" + seasons.joinToString(";") { if (it.week == it.weekend) d(it.week) else d(it.week) + "/" + d(it.weekend) }
    }
    fun json(): JSONObject = JSONObject().put("prices", JSONArray(prices.map { it ?: JSONObject.NULL })).put("hours", hours())
        .put("days", days(holidays, onMonday, workSaturday)).putOpt("utility", utility).putOpt("plan", plan)
        .putOpt("since", since?.toString()).putOpt("updated", updated?.toString()).put("tiered", tiered).put("demand", demand).put("part", part)
        .put("checked", checked).putOpt("listed", listed).putOpt("changes", changes?.toString())

    companion object {
        const val DAY = 24 * 60
        const val STEP = 15
        const val MOST_PRICES = 8
        const val MOST_SEASONS = 4
        private const val MINUTE = 60_000L
        private const val LONGEST = 7 * 86_400_000L

        /** A plan is old once nobody has looked at it for so long: prices change at least once a year nearly everywhere. */
        const val OLD_MONTHS = 18L

        /** One price, all the time. */
        fun one(price: Double?) = Tariff(listOf(price), listOf(Season(Day(listOf(Day.Part(0, 0))))))

        /** One window a day that costs [off], the other hours [peak]: what Driftwood had before, and how a plan by hand begins. */
        fun simple(peak: Double? = null, off: Double? = null, start: Int = 23 * 60, end: Int = 6 * 60): Tariff {
            val day = when {
                start == end -> listOf(Day.Part(0, 0))
                start < end -> listOfNotNull(Day.Part(0, 0).takeIf { start > 0 }, Day.Part(start, 1), Day.Part(end, 0))
                else -> listOfNotNull(Day.Part(0, 1).takeIf { end > 0 }, Day.Part(end, 0), Day.Part(start, 1))
            }
            return Tariff(listOf(peak, off), listOf(Season(Day(day))))
        }

        /** [hours] for so many [prices]; null: no such thing. Empty: one price, all the time. */
        internal fun hoursOf(hours: String, prices: Int): Pair<List<Season>, List<Int>>? = runCatching {
            if (hours.isEmpty()) return listOf(Season(Day(listOf(Day.Part(0, 0))))) to List(12) { 0 }
            val (months, rest) = hours.split('|').also { require(it.size == 2) }
            fun day(t: String): Day {
                val parts = PART.findAll(t).map { Day.Part(it.groupValues[2].toInt(), it.groupValues[1][0] - 'a') }.toList()
                require(parts.sumOf { 1 + it.from.toString().length } == t.length && parts.first().from == 0 && parts.zipWithNext().all { (a, b) -> a.from < b.from })
                require(parts.last().from < DAY && parts.all { it.price < prices })
                return Day(parts)
            }
            val seasons = rest.split(';').map { s -> s.split('/').let { require(it.size <= 2); Season(day(it[0]), day(it.last())) } }
            val of = months.map { it - 'a' }
            require(of.size == 12 && of.toSet() == seasons.indices.toSet())
            seasons to of
        }.getOrNull()
        private val PART = Regex("([a-z])(\\d+)")

        fun days(holidays: Set<Holiday>, onMonday: Boolean, workSaturday: Boolean = false): String =
            (holidays.sortedBy { it.ordinal }.map { it.code } + listOfNotNull("+".takeIf { onMonday }, WORK_SATURDAY.takeIf { workSaturday })).joinToString(" ")
        fun daysOf(text: String): Pair<Set<Holiday>, Boolean> = text.split(' ').let { t -> Holiday.entries.filter { it.code in t }.toSet() to ("+" in t) }

        fun workSaturday(text: String): Boolean = WORK_SATURDAY in text.split(' ')
        private const val WORK_SATURDAY = "S"

        fun read(j: JSONObject?): Tariff? = runCatching {
            val a = j!!.getJSONArray("prices")
            val prices = (0 until a.length()).map { i -> if (a.isNull(i)) null else a.getDouble(i).also { require(it.isFinite() && it >= 0) } }
            require(prices.isNotEmpty())
            val (seasons, months) = hoursOf(j.getString("hours"), prices.size)!!
            val (holidays, monday) = daysOf(j.optString("days"))
            fun text(k: String) = j.optString(k).takeIf { it.isNotBlank() }
            fun date(k: String) = text(k)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            Tariff(prices, seasons, months, holidays, monday, text("utility"), text("plan"), date("since"), date("updated"), j.optBoolean("tiered"), j.optBoolean("demand"), j.optBoolean("part"), j.optBoolean("checked"), text("listed"), workSaturday(j.optString("days")), date("changes"))
        }.getOrNull()
    }
}

/** Pure: nobody has looked at this plan for a while: its prices may have changed. False for the driver's own. */
internal fun Tariff.old(today: LocalDate): Boolean = utility != null && oldPlan(updated, today)
internal fun oldPlan(updated: LocalDate?, today: LocalDate): Boolean = updated == null || updated < today.minusMonths(Tariff.OLD_MONTHS)

/** Days on which some utilities charge as on a weekend. */
enum class Holiday(val code: String, val label: String) {
    NEW_YEAR("NY", "New Year's Day"), KING("MK", "Martin Luther King Jr. Day"), PRESIDENTS("PR", "Presidents' Day"), MEMORIAL("ME", "Memorial Day"),
    JUNETEENTH("JU", "Juneteenth"), INDEPENDENCE("IN", "Independence Day"), LABOR("LA", "Labor Day"), COLUMBUS("CO", "Columbus Day"),
    VETERANS("VE", "Veterans Day"), THANKSGIVING("TH", "Thanksgiving"), AFTER_THANKSGIVING("AT", "Day after Thanksgiving"), CHRISTMAS("CH", "Christmas Day");

    fun of(year: Int): LocalDate {
        fun day(m: Month, d: Int) = LocalDate.of(year, m, d)
        fun nth(m: Month, n: Int, d: DayOfWeek) = day(m, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, d))
        return when (this) {
            NEW_YEAR -> day(Month.JANUARY, 1)
            KING -> nth(Month.JANUARY, 3, DayOfWeek.MONDAY)
            PRESIDENTS -> nth(Month.FEBRUARY, 3, DayOfWeek.MONDAY)
            MEMORIAL -> day(Month.MAY, 1).with(TemporalAdjusters.lastInMonth(DayOfWeek.MONDAY))
            JUNETEENTH -> day(Month.JUNE, 19)
            INDEPENDENCE -> day(Month.JULY, 4)
            LABOR -> nth(Month.SEPTEMBER, 1, DayOfWeek.MONDAY)
            COLUMBUS -> nth(Month.OCTOBER, 2, DayOfWeek.MONDAY)
            VETERANS -> day(Month.NOVEMBER, 11)
            THANKSGIVING -> nth(Month.NOVEMBER, 4, DayOfWeek.THURSDAY)
            AFTER_THANKSGIVING -> THANKSGIVING.of(year).plusDays(1)
            CHRISTMAS -> day(Month.DECEMBER, 25)
        }
    }
    /** Whether [date] is it; [onMonday]: or the Monday after one that fell on a Sunday. */
    fun on(date: LocalDate, onMonday: Boolean): Boolean = of(date.year).let { it == date || onMonday && it.dayOfWeek == DayOfWeek.SUNDAY && it.plusDays(1) == date }
}

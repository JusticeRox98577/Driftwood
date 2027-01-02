package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import org.oceanlive.nova.car.ChargeRates
import org.oceanlive.nova.car.Tariff
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Pure: charging in the cheap hours (OffPeakTest). The car waits by itself: it gets the start and the end of the hours, and
 * whether to keep to them ([VhalBridge.writeOffPeak]). No reading says what it keeps, so the
 * page says what was sent, and goes by the charging power.
 *
 * The car takes one start and one end, which it keeps every day. What the driver wants ([Want]) may be more: several windows a day, other
 * ones at the weekend, or the cheapest hours of the plan (car/Tariff.kt). So it always has the one that applies next ([next],
 * [toCar]), and gets another when that changes ([OffPeakRunner.look]).
 */
object OffPeak {
    /** Whether it was seen to work in a car (docs/vhal-confirmed.md); until then its page says that it is new. */
    const val CONFIRMED = false
    private const val DAY = 24 * 60
    const val STEP = 15
    /** So many windows a day by hand. */
    const val MOST = 4

    /** What the car has. [start] and [end]: minutes after midnight. */
    data class Settings(val on: Boolean = false, val start: Int = 23 * 60, val end: Int = 6 * 60)

    /** Hours by hand: those of weekdays and of the weekend (with the plan's holidays), each by the day it starts; or the plan's [cheapest]. */
    data class Want(val on: Boolean = false, val cheapest: Boolean = false, val week: List<Settings> = listOf(Settings(true)), val weekend: List<Settings> = week)

    /** A window with its days: from [start] to [end], by the car's clock. */
    data class Span(val start: LocalDateTime, val end: LocalDateTime)

    /** So many days ahead a window is looked for; cheap hours without an end before that are no hours to wait for. */
    private const val AHEAD = 9L

    /**
     * The window [now] is in, else the next one; those that touch, over midnight too, are one. Null: nothing to wait for: every
     * hour costs the same, or there is no price.
     */
    fun next(w: Want, home: Tariff, now: LocalDateTime): Span? {
        if (w.cheapest && !home.priced) return null
        val today = now.toLocalDate()
        val all = (-1L..AHEAD).flatMap { n ->
            val d = today.plusDays(n); val zero = d.atStartOfDay()
            if (w.cheapest) home.cheap(d).map { Span(zero.plusMinutes(it.first.toLong()), zero.plusMinutes(it.last + 1L)) }
            else (if (home.copy(workSaturday = false).countsAsWeekend(d)) w.weekend else w.week).map { Span(zero.plusMinutes(it.start.toLong()), zero.plusMinutes((if (it.end > it.start) it.end else it.end + DAY).toLong())) }
        }.sortedBy { it.start }
        val one = ArrayList<Span>()
        for (s in all) {
            val last = one.lastOrNull()
            if (last != null && s.start <= last.end) one[one.size - 1] = last.copy(end = maxOf(last.end, s.end)) else one += s
        }
        return one.firstOrNull { it.end > now }?.takeIf { it.end < today.plusDays(AHEAD + 1).atStartOfDay() }
    }

    /** Whether the windows of the days to come aren't all at the same time, so that later ones have to be sent. */
    fun several(w: Want, home: Tariff, now: LocalDateTime): Boolean {
        var t = now; val seen = HashSet<Any>()
        repeat(4 * MOST) { val s = next(w, home, t) ?: return false; seen += s.start.toLocalTime() to s.end.toLocalTime(); t = s.end }
        return seen.size > 1
    }

    /**
     * [s] as the car takes it, a start and an end within a day. A longer one (a whole weekend) leaves out a quarter of an hour
     * a day: before it begins it goes by its start, from then on by its end, so that [now] is inside both times.
     */
    fun toCar(s: Span?, now: LocalDateTime): Settings {
        if (s == null) return Settings(false)
        fun minute(t: LocalDateTime) = t.hour * 60 + t.minute
        val long = ChronoUnit.MINUTES.between(s.start, s.end) > DAY - STEP
        return when {
            !long -> Settings(true, minute(s.start), minute(s.end))
            now < s.start -> Settings(true, minute(s.start), Math.floorMod(minute(s.start) - STEP, DAY))
            else -> Settings(true, Math.floorMod(minute(s.end) + STEP, DAY), minute(s.end))
        }
    }

    /** One step of [STEP] minutes; the start and the end never meet. */
    fun start(s: Settings, up: Boolean): Settings = s.copy(start = next(s.start, up, s.end))
    fun end(s: Settings, up: Boolean): Settings = s.copy(end = next(s.end, up, s.start))
    private fun next(at: Int, up: Boolean, not: Int): Int {
        val step = if (up) STEP else -STEP
        val n = Math.floorMod(at + step, DAY)
        return if (n == not) Math.floorMod(n + step, DAY) else n
    }

    /** One more window by hand: four hours in the middle of the longest time without one. */
    fun another(all: List<Settings>): Settings {
        val free = (0 until DAY / STEP).map { it * STEP }.filter { m -> all.none { inside(it, m) } }
        val at = free.maxByOrNull { m -> (1..DAY / STEP / 2).takeWhile { k -> listOf(-k, k).all { all.none { w -> inside(w, Math.floorMod(m + it * STEP, DAY)) } } }.size } ?: 12 * 60
        val room = (1..8).takeWhile { k -> listOf(-k, k - 1).all { all.none { w -> inside(w, Math.floorMod(at + it * STEP, DAY)) } } }.size.coerceAtLeast(1)
        return Settings(true, Math.floorMod(at - room * STEP, DAY), Math.floorMod(at + room * STEP, DAY))
    }

    /** What goes out for [s], in this order: the hours first, then "keep to them"; switched off, only that. */
    fun commands(s: Settings): List<Pair<String, Int>> = if (!s.on) listOf(VhalBridge.WriteRules.OFFPEAK_SET to VhalBridge.WriteRules.OFFPEAK_OFF) else listOf(
        VhalBridge.WriteRules.OFFPEAK_START_HR to s.start / 60, VhalBridge.WriteRules.OFFPEAK_START_MIN to s.start % 60,
        VhalBridge.WriteRules.OFFPEAK_END_HR to s.end / 60, VhalBridge.WriteRules.OFFPEAK_END_MIN to s.end % 60,
        VhalBridge.WriteRules.OFFPEAK_SET to VhalBridge.WriteRules.OFFPEAK_ON)

    /** Whether [minute] of the day is in the cheap hours; they may go over midnight. */
    fun inside(s: Settings, minute: Int): Boolean = if (s.start < s.end) minute in s.start until s.end else minute >= s.start || minute < s.end

    /** How long the hours last, in minutes. */
    fun lasts(s: Settings): Int = Math.floorMod(s.end - s.start, DAY)

    /** "23:00", or "11:00 PM". */
    fun clock(minute: Int, h24: Boolean): String {
        val h = minute / 60; val m = minute % 60
        return if (h24) String.format(Locale.US, "%02d:%02d", h, m) else String.format(Locale.US, "%d:%02d %s", if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")
    }

    /**
     * What the driver wants ([want]), the window that applies next ([next]) and as the car takes it ([due]), and what the car has ([sent]; null: nothing
     * yet). [open]: the last one hasn't reached the car, or nobody knows whether it did; [busy]: it is on its way.
     * [byHand]: Start charging was tapped since.
     */
    data class State(val want: Want = Want(), val sent: Settings? = null, val open: Boolean = false, val busy: Boolean = false, val byHand: Boolean = false,
        val next: Span? = null, val due: Settings? = sent) {
        /** The same hours every day, in the car. */
        constructor(s: Settings, open: Boolean = false) : this(Want(s.on, week = listOf(s.copy(on = true))), s, open)
        /** The hours the car keeps to, as far as anybody knows. */
        val kept: Settings? get() = sent?.takeIf { want.on && it.on && !open }
        /** Another window is to go out, and waits for its moment ([OffPeakRunner.look]). */
        val later: Boolean get() = want.on && !open && !busy && due != null && due != (sent ?: Settings(false))
    }

    /** What the car does about it: it waits for the hours, charges outside them though nobody asked it to, or doesn't charge in them; null: none of it. */
    enum class Does { WAITS, STARTED_ANYWAY, NOT_CHARGING }
    /** So many minutes into the hours the car has to have begun. */
    const val BEGINS_IN = 10

    /** From the charging state [c] at [minute] of the day. Only a charger at home counts (AC): a fast charger starts at once. */
    fun does(s: State, c: ChargeStartStop.State?, minute: Int): Does? {
        val k = s.kept ?: return null
        if (c == null || c.cable != ChargeStartStop.PLUGGED_IN || c.powerKw == null) return null
        if (inside(k, minute)) return Does.NOT_CHARGING.takeIf { Math.floorMod(minute - k.start, DAY) >= BEGINS_IN && !ChargeStartStop.charging(c) && c.status != ChargeCodes.FINISHED && c.status != ChargeCodes.ERROR }
        // full, or gone wrong: the car says so, and waits for nothing
        return if (!ChargeStartStop.charging(c)) Does.WAITS.takeIf { c.status != ChargeCodes.FINISHED && c.status != ChargeCodes.ERROR } else if (s.byHand) null else Does.STARTED_ANYWAY
    }

    /** The line under its name. [today]: a window that starts on another day says which. */
    fun line(s: State, d: Does?, h24: Boolean, today: LocalDate? = null): String {
        val k = s.kept
        return when {
            s.busy -> "Sending it to the car…"
            s.open -> "Not sent to the car yet"
            !s.want.on -> "Lets the car wait for your night rate"
            d == Does.WAITS && k != null -> "Plugged in. Starts at ${clock(k.start, h24)}"
            d == Does.STARTED_ANYWAY -> "The car started anyway"
            s.later -> if (s.due?.on == true) "Next hours: ${hours(s.due, s.next, h24, today)}, not sent yet" else "Every hour costs the same now"
            d == Does.NOT_CHARGING -> "Plugged in, but not charging in these hours"
            k == null -> "Every hour costs the same now"
            else -> "${hours(k, s.next, h24, today)}, sent to the car"
        }
    }
    private fun hours(s: Settings, n: Span?, h24: Boolean, today: LocalDate?): String {
        val day = n?.start?.toLocalDate()?.takeIf { today != null && it > today }?.dayOfWeek?.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault())
        return listOfNotNull(day, "${clock(s.start, h24)} to ${clock(s.end, h24)}").joinToString(" ")
    }

    private fun write(w: List<Settings>) = w.joinToString(",") { "${it.start}-${it.end}" }
    fun encode(w: Want): String = listOf("2", w.on, w.cheapest, write(w.week), write(w.weekend)).joinToString(";")
    fun encode(s: Settings): String = "${s.on},${s.start},${s.end}"
    private fun window(on: Boolean, start: Int, end: Int) = Settings(on, start, end).also { require(start in 0 until DAY && end in 0 until DAY && start != end) }
    fun decode(text: String?): Settings? = runCatching {
        val p = text!!.split(',')
        window(p[0].toBooleanStrict(), p[1].toInt(), p[2].toInt())
    }.getOrNull()
    /** Also what was saved while there was one window a day. */
    fun decodeWant(text: String?): Want? = decode(text)?.let { Want(it.on, week = listOf(it.copy(on = true))) } ?: runCatching {
        val p = text!!.split(';')
        require(p[0] == "2")
        fun read(t: String) = t.split(',').map { w -> w.split('-').let { window(true, it[0].toInt(), it[1].toInt()) } }.also { require(it.size <= MOST) }
        Want(p[1].toBooleanStrict(), p[2].toBooleanStrict(), read(p[3]), read(p[4]))
    }.getOrNull()
}

/**
 * The cheap hours on the car, in Park only. Sent once for each change; a few taps on the hours go out as one, a moment after
 * the last. By itself only the window that applies next, once, when that is another one than the car has ([look]).
 */
object OffPeakRunner {
    private const val PREFS = "nova"
    private const val WANT = "offPeak"
    private const val OPEN = "offPeakOpen"
    /** What the car has and since when, what it had before, and what was sent last, whether it got there or not. */
    private const val SENT = "offPeakSent"
    private const val SINCE = "offPeakSince"
    private const val BEFORE = "offPeakBefore"
    private const val TRIED = "offPeakTried"
    private const val SETTLE_MS = 1_500L

    private val state = MutableStateFlow(OffPeak.State())
    val flow: StateFlow<OffPeak.State> get() = state
    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "off-peak").apply { isDaemon = true } } }
    private var waiting: ScheduledFuture<*>? = null
    @Volatile private var loaded = false
    @Volatile private var tried: OffPeak.Settings? = null
    @Volatile private var before: OffPeak.Settings? = null
    @Volatile private var since = 0L
    /** Tests. */
    internal var clock: () -> LocalDateTime = LocalDateTime::now
    internal var home: (Context) -> Tariff = { ChargeRates.read(it).home }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    @Synchronized fun load(c: Context) {
        if (loaded) return
        runCatching {
            val p = prefs(c)
            val old = OffPeak.decode(p.getString(WANT, null))      // saved while there was one window a day: the car has it, unless it is open
            val want = OffPeak.decodeWant(p.getString(WANT, null)) ?: OffPeak.Want(); val open = p.getBoolean(OPEN, false)
            val sent = OffPeak.decode(p.getString(SENT, null)) ?: old?.takeIf { !open }
            tried = OffPeak.decode(p.getString(TRIED, null)) ?: old; before = OffPeak.decode(p.getString(BEFORE, null)); since = p.getLong(SINCE, 0)
            state.value = timed(c, OffPeak.State(want, sent, open))
        }
        loaded = true
    }

    /** Which window applies now. */
    private fun timed(c: Context, s: OffPeak.State): OffPeak.State {
        val now = clock()
        val next = if (s.want.on) OffPeak.next(s.want, home(c), now) else null
        return s.copy(next = next, due = OffPeak.toCar(next, now))
    }

    /** Why nothing can be changed now, or null. */
    fun why(): String? = when {
        VhalBridge.demo() -> "Not in Demo: there is no real car"
        VhalBridge.gear() != org.oceanlive.nova.link.Gear.P -> "In Park only"
        else -> null
    }

    /** The driver set [w]; [done]: null, or why the car hasn't got it (any thread). What changes nothing for the car now, as the hours of a schedule that is off, stays here. */
    fun set(context: Context, w: OffPeak.Want, done: (String?) -> Unit = {}) {
        val c = context.applicationContext
        val was = state.value
        val now = timed(c, was.copy(want = w))
        val goes = (w.on || was.want.on) && (was.open || waits() || now.due != (was.sent ?: OffPeak.Settings(false)))
        state.value = now.copy(open = was.open || goes)
        runCatching { prefs(c).edit().putString(WANT, OffPeak.encode(w)).putBoolean(OPEN, state.value.open).apply() }
        if (!goes) return
        send(c, if (w.on == was.want.on) SETTLE_MS else 0L, done)
    }
    private fun waits(): Boolean = waiting?.isDone == false

    /** "Send again", after the car couldn't be asked. */
    fun again(context: Context, done: (String?) -> Unit = {}) = send(context.applicationContext, 0L, done)

    /**
     * Called every few seconds by the recorder, which runs anyway, with what the car does ([car]): sends the window that applies next when
     * the car has another one. In Park, never in Demo, each window once: one that didn't arrive waits for the driver's "Send again". Never while the
     * car charges, nor when that isn't known, so that it ends no charge that runs (docs/vhal-confirmed.md says why). Reads nothing, wakes nothing and
     * keeps nothing awake.
     */
    fun look(context: Context, car: ChargeStartStop.State) {
        val c = context.applicationContext
        load(c)
        if (!state.value.want.on || state.value.busy || waits()) return
        val s = state.updateAndGet { timed(c, it) }
        val due = s.due ?: return
        if (if (s.open) due == tried else !s.later) return
        if (why() != null || car.powerKw == null || ChargeStartStop.charging(car)) return
        send(c, 0L) {}
    }

    @Synchronized private fun send(c: Context, after: Long, done: (String?) -> Unit) {
        waiting?.cancel(false)
        waiting = worker.schedule({
            val asked = state.updateAndGet { timed(c, it).copy(busy = true) }
            val s = asked.due ?: OffPeak.Settings(false)
            val r = runCatching { why()?.let { VhalBridge.Result.Err(it) } ?: VhalBridge.writeOffPeak(OffPeak.commands(s)) }.getOrElse { VhalBridge.Result.Err("failed") }
            runCatching { Log.i("OffPeak", "${OffPeak.encode(s)} -> ${r.text()}") }
            runCatching { DriveLog.add("Cheap hours: ${OffPeak.encode(s)} -> ${r.text()}") }
            tried = s
            if (r.isOk && s != state.value.sent) { before = state.value.sent; since = System.currentTimeMillis() }
            // changed again meanwhile: the next send is on its way
            val open = state.updateAndGet { it.copy(busy = false, open = !r.isOk || it.want != asked.want, sent = if (r.isOk) s else it.sent) }.open
            runCatching { prefs(c).edit().putBoolean(OPEN, open).putString(TRIED, OffPeak.encode(s)).putString(SENT, state.value.sent?.let(OffPeak::encode))
                .putString(BEFORE, before?.let(OffPeak::encode)).putLong(SINCE, since).apply() }
            done((r as? VhalBridge.Result.Err)?.message)
        }, after, TimeUnit.MILLISECONDS)
    }

    /** The hours the car had been set to at [at] (wall clock), or null: what a charge that nobody saw is priced by. */
    fun kept(context: Context, at: Long): OffPeak.Settings? {
        load(context)
        return if (at < since) before?.takeIf { it.on } else state.value.kept
    }

    /** What the charging pages read anyway: Start charging tapped on purpose counts until the cable is out or the charge is over. */
    fun started() = state.update { it.copy(byHand = true) }
    fun observe(s: ChargeStartStop.State?) { if (state.value.byHand && s != null && ChargeStartStop.unplugged(s)) state.update { it.copy(byHand = false) } }

    /** Pictures and tests. */
    internal fun setForPreview(s: OffPeak.State) { state.value = s; loaded = true }
    internal fun forgetForTest() {
        state.value = OffPeak.State(); loaded = false; tried = null; before = null; since = 0
        clock = LocalDateTime::now; home = { ChargeRates.read(it).home }
    }
    /** Waits until what was asked for so far has been done. */
    internal fun settleForTest() { waiting?.let { runCatching { it.get(5, TimeUnit.SECONDS) } } }
}

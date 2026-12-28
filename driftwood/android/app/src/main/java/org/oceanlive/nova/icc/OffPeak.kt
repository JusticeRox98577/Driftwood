package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Pure: charging in the cheap hours (OffPeakTest). The car waits by itself: it gets the start and the end of the hours, and
 * whether to keep to them ([VhalBridge.writeOffPeak]). No reading says what it keeps, so the
 * page says what was sent, and goes by the charging power.
 */
object OffPeak {
    /** Whether it was seen to work in a car (docs/vhal-confirmed.md); until then its page says that it is new. */
    const val CONFIRMED = false
    private const val DAY = 24 * 60
    const val STEP = 15

    /** [start] and [end]: minutes after midnight. */
    data class Settings(val on: Boolean = false, val start: Int = 23 * 60, val end: Int = 6 * 60)

    /** One step of [STEP] minutes; the start and the end never meet. */
    fun start(s: Settings, up: Boolean): Settings = s.copy(start = next(s.start, up, s.end))
    fun end(s: Settings, up: Boolean): Settings = s.copy(end = next(s.end, up, s.start))
    private fun next(at: Int, up: Boolean, not: Int): Int {
        val step = if (up) STEP else -STEP
        val n = Math.floorMod(at + step, DAY)
        return if (n == not) Math.floorMod(n + step, DAY) else n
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
     * What the driver wants ([want]). [open]: it hasn't reached the car, or nobody knows whether it did; [busy]: it is on its way.
     * [byHand]: Start charging was tapped since.
     */
    data class State(val want: Settings = Settings(), val open: Boolean = false, val busy: Boolean = false, val byHand: Boolean = false) {
        /** The hours the car keeps to, as far as anybody knows. */
        val kept: Settings? get() = want.takeIf { it.on && !open }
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

    /** The line under its name. */
    fun line(s: State, d: Does?, h24: Boolean): String {
        val hours = "${clock(s.want.start, h24)} to ${clock(s.want.end, h24)}"
        return when {
            s.busy -> "Sending it to the car…"
            s.open -> "Not sent to the car yet"
            !s.want.on -> "Lets the car wait for your night rate"
            d == Does.WAITS -> "Plugged in. Starts at ${clock(s.want.start, h24)}"
            d == Does.STARTED_ANYWAY -> "The car started anyway"
            d == Does.NOT_CHARGING -> "Plugged in, but not charging in these hours"
            else -> "$hours, sent to the car"
        }
    }

    fun encode(s: Settings): String = "${s.on},${s.start},${s.end}"
    fun decode(text: String?): Settings? = runCatching {
        val p = text!!.split(',')
        Settings(p[0].toBooleanStrict(), p[1].toInt(), p[2].toInt()).also { require(it.start in 0 until DAY && it.end in 0 until DAY && it.start != it.end) }
    }.getOrNull()
}

/**
 * The cheap hours on the car, in Park only. Sent once for each change; a few taps on the hours go out as one, a moment after
 * the last. Never sent again by itself.
 */
object OffPeakRunner {
    private const val PREFS = "nova"
    private const val WANT = "offPeak"
    private const val OPEN = "offPeakOpen"
    private const val SETTLE_MS = 1_500L

    private val state = MutableStateFlow(OffPeak.State())
    val flow: StateFlow<OffPeak.State> get() = state
    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "off-peak").apply { isDaemon = true } } }
    private var waiting: ScheduledFuture<*>? = null
    @Volatile private var loaded = false

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        runCatching { state.value = OffPeak.State(OffPeak.decode(prefs(c).getString(WANT, null)) ?: OffPeak.Settings(), prefs(c).getBoolean(OPEN, false)) }
    }

    /** Why nothing can be changed now, or null. */
    fun why(): String? = when {
        VhalBridge.demo() -> "Not in Demo: there is no real car"
        VhalBridge.gear() != org.oceanlive.nova.link.Gear.P -> "In Park only"
        else -> null
    }

    /** The driver set [s]; [done]: null, or why the car hasn't got it (any thread). The hours alone, while it is off, stay here. */
    fun set(context: Context, s: OffPeak.Settings, done: (String?) -> Unit = {}) {
        val c = context.applicationContext
        val was = state.value.want
        // the hours of a schedule that is off are nothing for the car
        val goes = s.on || was.on
        state.value = state.value.copy(want = s, open = state.value.open || goes)
        runCatching { prefs(c).edit().putString(WANT, OffPeak.encode(s)).putBoolean(OPEN, state.value.open).apply() }
        if (!goes) return
        send(c, if (s.on == was.on) SETTLE_MS else 0L, done)
    }

    /** "Send again", after the car couldn't be asked. */
    fun again(context: Context, done: (String?) -> Unit = {}) = send(context.applicationContext, 0L, done)

    @Synchronized private fun send(c: Context, after: Long, done: (String?) -> Unit) {
        waiting?.cancel(false)
        waiting = worker.schedule({
            val s = state.value.want
            state.value = state.value.copy(busy = true)
            val r = runCatching { why()?.let { VhalBridge.Result.Err(it) } ?: VhalBridge.writeOffPeak(OffPeak.commands(s)) }.getOrElse { VhalBridge.Result.Err("failed") }
            runCatching { Log.i("OffPeak", "${OffPeak.encode(s)} -> ${r.text()}") }
            runCatching { DriveLog.add("Cheap hours: ${OffPeak.encode(s)} -> ${r.text()}") }
            // changed again meanwhile: the next send is on its way
            val open = !r.isOk || state.value.want != s
            state.value = state.value.copy(busy = false, open = open)
            runCatching { prefs(c).edit().putBoolean(OPEN, open).apply() }
            done((r as? VhalBridge.Result.Err)?.message)
        }, after, TimeUnit.MILLISECONDS)
    }

    /** What the charging pages read anyway: Start charging tapped on purpose counts until the cable is out or the charge is over. */
    fun started() { state.value = state.value.copy(byHand = true) }
    fun observe(s: ChargeStartStop.State?) { if (state.value.byHand && s != null && ChargeStartStop.unplugged(s)) state.value = state.value.copy(byHand = false) }

    /** Pictures and tests. */
    internal fun setForPreview(s: OffPeak.State) { state.value = s; loaded = true }
    internal fun forgetForTest() { state.value = OffPeak.State(); loaded = false }
    /** Waits until what was asked for so far has been done. */
    internal fun settleForTest() { waiting?.let { runCatching { it.get(5, TimeUnit.SECONDS) } } }
}

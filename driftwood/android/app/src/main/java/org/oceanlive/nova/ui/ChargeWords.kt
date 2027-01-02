package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import org.oceanlive.nova.car.ChargeRates
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.ChargeInput
import org.oceanlive.nova.car.LiveRecording
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.icc.ChargeCodes
import org.oceanlive.nova.icc.ChargeStartStop
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.LiveCatalog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Charging in plain words: what happens at the cable, when it is done, what it took so far and what that costs. Pure
 * (ChargeWordsTest); [rememberChargeNow] feeds it for Battery and Home.
 */
object ChargeWords {
    enum class Doing(val words: String, val help: String? = null) {
        CHARGING("Charging"),
        FINISHED("Charging is finished"),
        ERROR("Charging error", "Connect the cable again or try another charger"),
        PLUGGED_IN("Plugged in, not charging"),
        /** Plugged in, and nothing says whether it charges. */
        CABLE_ONLY("Plugged in"),
        UNPLUGGED("Not plugged in"),
        NOT_CHARGING("Not charging"),
        POWER_OUT("Giving power out of the charge port"),
        OTHER_CAR("Charging another car"),
        TRUNK_OUTLET("The trunk outlet is in use"),
    }

    /**
     * What happens, from the measured power and the cable ([kind], [powerKw]), the car's own [code] and [mode] ([ChargeCodes])
     * and, where the bridge says nothing, the car's plain [signal] (1 charging, 0 not). What is measured goes before what the
     * code says. Null: not known, so nothing is said.
     */
    fun doing(kind: BatteryCharging.Kind, powerKw: Double?, code: Int?, mode: Int?, signal: Double? = null): Doing? = when (kind) {
        BatteryCharging.Kind.CHARGING -> Doing.CHARGING
        BatteryCharging.Kind.PLUGGED_IN -> when {
            powerKw == null && (code == ChargeCodes.AC || code == ChargeCodes.DC) -> Doing.CHARGING
            code == ChargeCodes.FINISHED -> Doing.FINISHED
            code == ChargeCodes.ERROR -> Doing.ERROR
            else -> out(powerKw, mode) ?: if (powerKw == null) Doing.CABLE_ONLY else Doing.PLUGGED_IN
        }
        BatteryCharging.Kind.NOT_PLUGGED_IN -> out(powerKw, mode) ?: Doing.UNPLUGGED
        else -> when (signal) { 1.0 -> Doing.CHARGING; 0.0 -> Doing.NOT_CHARGING; else -> null }
    }

    /** Power that goes out, by the car's [mode]; not while the battery reads that none leaves it. */
    private fun out(powerKw: Double?, mode: Int?): Doing? = if (powerKw != null && powerKw >= 0) null else when (mode) {
        ChargeCodes.OUT -> Doing.POWER_OUT
        ChargeCodes.OTHER_CAR -> Doing.OTHER_CAR
        ChargeCodes.TRUNK -> Doing.TRUNK_OUTLET
        else -> null
    }

    private const val MINUTE = 60_000L
    private const val STEP = 5 * MINUTE

    /**
     * When it is done: [minutes] from [now] (both ms), to the nearest five minutes and never in the past. Null when the
     * car says less than a minute or more than a day. [shown]: the time that stands there already; it stays while it is
     * hardly off, so that it doesn't jump to and fro.
     */
    fun doneAt(now: Long, minutes: Double?, shown: Long? = null): Long? {
        val m = minutes?.takeIf { it in 1.0..1440.0 } ?: return null
        val at = now + (m * MINUTE).toLong()
        if (shown != null && shown > now && kotlin.math.abs(shown - at) < STEP - MINUTE) return shown
        val near = (at + STEP / 2) / STEP * STEP
        return if (near > now) near else near + STEP
    }

    /** "18:40", or "6:40 PM" on a 12 hour clock; [short]: "6:40", as the clock over the page has it. */
    fun clock(at: Long, hours24: Boolean, short: Boolean = false): String =
        SimpleDateFormat(if (hours24) "HH:mm" else if (short) "h:mm" else "h:mm a", Locale.getDefault()).format(Date(at))

    /** "80 % at 18:40"; without the limit "done at 18:40". */
    private fun goal(limit: Int?, time: String): String = if (limit != null) "$limit % at $time" else "done at $time"

    /** "Charging, 80 % at 18:40", or what else happens. [time]: null when not known. */
    fun headline(d: Doing, limit: Int?, time: String?): String =
        if (d == Doing.CHARGING && time != null) "${d.words}, ${goal(limit, time)}" else d.words

    /** Home's few words in place of the range: "80 % at 18:40", or that the charge went wrong; null: the range stays. */
    fun home(d: Doing?, limit: Int?, time: String?): String? = when {
        d == Doing.ERROR -> d.words
        d == Doing.CHARGING && time != null -> goal(limit, time).replaceFirstChar { it.uppercase() }
        else -> null
    }

    /** The same where hardly any room is: "Till 18:40", "Error". */
    fun brief(d: Doing?, time: String?): String? = when {
        d == Doing.ERROR -> "Error"
        d == Doing.CHARGING && time != null -> "Till $time"
        else -> null
    }

    /** "6.2 kWh so far, cost 0.93"; without a price the energy alone; null while there is next to nothing. */
    fun soFar(kwh: Double?, price: Double?): String? {
        if (kwh == null || !kwh.isFinite() || kwh < .1) return null
        return String.format(Locale.US, "%.1f kWh so far", kwh) + if (price != null) String.format(Locale.US, ", cost %.2f", kwh * price) else ""
    }

    /** The charge being recorded: what the charger gave by the car's own count, else what reached the battery. */
    fun energy(l: LiveRecording?): Double? = l?.takeIf { !it.trip }?.let { it.takenKwh ?: it.kwh }

    /**
     * "Charged 412 times slow, 87 times fast", from the car's two counters; null unless both make sense (the biggest number
     * a counter can hold is no count, and a car without a single charge doesn't exist).
     */
    fun counts(slow: Int?, fast: Int?): String? {
        fun ok(n: Int?) = n != null && n in 0..COUNT_MOST
        if (!ok(slow) || !ok(fast) || slow!! + fast!! == 0) return null
        fun times(n: Int) = if (n == 1) "once" else "$n times"
        return "Charged ${times(slow)} slow, ${times(fast)} fast"
    }
    private const val COUNT_MOST = 20_000

    /** The charging readings a page has from LiveCarData, as ChargeStartStop has them; null while there is none. */
    fun stateOf(live: Map<String, LiveCarData.Value>): ChargeStartStop.State? {
        fun code(name: String) = live[name]?.raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()
        val kw = live[LiveCatalog.CHARGE_KW]?.number
        val cable = code(LiveCatalog.CABLE)
        if (kw == null && cable == null) return null
        return ChargeStartStop.State(kw, cable, code(LiveCatalog.CHARGE_STATE), lamp = null, connectLamp = code(ChargeStartStop.CONNECT_LAMP))
    }
}

/** What Battery and Home say about charging now ([ChargeWords]). [headline] is null when nothing is known. */
internal class ChargeNow(val doing: ChargeWords.Doing?, val headline: String?, val home: String?, val brief: String? = null, /** "7:40", when it is done. */ val time: String? = null, /** The same as a time in ms. */ val doneAt: Long? = null, val input: ChargeInput? = null) {
    val charging: Boolean get() = doing == ChargeWords.Doing.CHARGING
    /** Said large, in a place of its own: a charge that runs, or one that went wrong. */
    val matters: Boolean get() = charging || doing == ChargeWords.Doing.ERROR
}

/** The time that stands on the screens, so that Home and Battery say the same one. */
@Volatile private var shownDone: Long? = null

/**
 * The words for now, from the readings a page has anyway: [live] and [signals], and on Battery its own quicker [reads].
 */
@Composable
internal fun rememberChargeNow(signals: Map<String, Double>, live: Map<String, LiveCarData.Value>, reads: ChargingReads? = null): ChargeNow {
    val fixed = LocalNow.current?.time
    val context = LocalContext.current
    val hours24 = remember { fixed != null || runCatching { android.text.format.DateFormat.is24HourFormat(context) }.getOrDefault(true) }
    val state = reads?.startStop?.state ?: ChargeWords.stateOf(live)
    val bridge = if (reads != null) reads.bridge else if (live.isEmpty()) false else true
    fun code(key: String) = live[key]?.raw?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..6.0 && it % 1 == 0.0 }?.toInt()
    val mode = code(LiveCatalog.CHARGE_MODE)
    val doing = ChargeWords.doing(BatteryCharging.kind(bridge, state), state?.powerKw, state?.status, mode, signals[CarKeys.CHARGING])
    val input = ChargeInput.reported(state?.status ?: code(LiveCatalog.CHARGE_STATE), mode)
    val limit = reads?.tire?.limit ?: live[LiveCatalog.CHARGE_LIMIT]?.number?.roundToInt()
    val left = live[LiveCatalog.TIME_TO_LIMIT]
    val done = if (doing != ChargeWords.Doing.CHARGING) null else remember(left?.number, left?.at) {
        if (fixed != null) ChargeWords.doneAt(fixed, left?.number)
        else ChargeWords.doneAt(System.currentTimeMillis(), left?.number, shownDone).also { shownDone = it }
    }
    val time = done?.let { ChargeWords.clock(it, hours24) }
    val short = done?.let { ChargeWords.clock(it, hours24, short = true) }
    return ChargeNow(doing, doing?.let { ChargeWords.headline(it, limit, time) }, ChargeWords.home(doing, limit, short), ChargeWords.brief(doing, short), short, done, input)
}

/** "6.2 kWh so far, cost 0.93" of the charge that runs, or how to help one that went wrong; null: nothing to add. */
@Composable
internal fun chargeSoFar(now: ChargeNow): String? {
    if (!now.charging) return now.doing?.help
    val l by TripLog.live.collectAsState()
    val price by TripLog.pricePerKwh.collectAsState()
    val context = LocalContext.current
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    // the plan's price of the hours it has run in so far, as the session will have it
    val own = l?.session?.takeUnless { preview }?.let { c ->
        remember(c.start, c.end / 60_000, now.input, c.detail.home, c.detail.rate) { ChargeRates.read(context).let { r -> c.detail.rate ?: r.rate(r.source(c.peakKw, now.input ?: c.detail.input, c.detail.home), c.start, c.end) } }
    }
    return ChargeWords.soFar(ChargeWords.energy(l), own ?: price)
}

/** Under it, while the time or the word is the car's own and nobody has compared that with a car yet; null: nothing to say. */
internal fun chargeGuess(now: ChargeNow): String? = CHARGE_GUESS.takeIf {
    org.oceanlive.nova.OwnerPreview.tellsGuess(ChargeCodes.CONFIRMED) && (now.time != null || now.doing in listOf(ChargeWords.Doing.FINISHED, ChargeWords.Doing.ERROR, ChargeWords.Doing.POWER_OUT, ChargeWords.Doing.OTHER_CAR, ChargeWords.Doing.TRUNK_OUTLET))
}
private const val CHARGE_GUESS = "By the car's own word, unconfirmed"

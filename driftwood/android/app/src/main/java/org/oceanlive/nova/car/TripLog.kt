package org.oceanlive.nova.car

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.icc.LiveCatalog
import org.oceanlive.nova.obd.ObdStatus
import java.io.File
import kotlin.math.roundToInt

// Trips and charging history: recorded in the background from what the car reports (Hub: the supervisor, the ICC's
// own car data or the OBD adapter; the OBD snapshot directly as a fallback), kept in private SQLite storage. Read-only: it
// only looks at values other parts of Nova already read, and never talks to the car itself.

/** A finished drive. Times are wall clock (ms). Energy is at the battery: [usedKwh] out of the pack, [regenKwh] back in. */
data class Trip(
    val start: Long,
    val end: Long,
    val distanceKm: Double,
    /** The distance came from the odometer (else from the speed over time). */
    val fromOdometer: Boolean,
    val usedKwh: Double,
    val regenKwh: Double,
    val socStart: Double? = null,
    val socEnd: Double? = null,
    val outsideC: Double? = null,
    val counterDeltas: Map<String, Double> = emptyMap(),
) {
    val netKwh: Double get() = usedKwh - regenKwh
    /** Whether any power was read on the way: without it both energies are only 0 because nobody measured them. */
    val hasPower: Boolean get() = usedKwh > 0 || regenKwh > 0
    val durationMs: Long get() = (end - start).coerceAtLeast(0)
    /** Wh per km over the trip; null when too short to mean anything, or when no power reading came in. */
    val whPerKm: Double? get() = if (distanceKm >= TripDetector.MIN_EFF_KM && usedKwh > 0) netKwh * 1000 / distanceKm else null
    val avgKmh: Double? get() = if (durationMs >= 60_000) distanceKm / (durationMs / 3_600_000.0) else null
}

/** A finished charging session. [curveKw] is the power over the session, evenly spaced from start to end (<= 120 points). */
data class ChargeSession(
    val start: Long,
    val end: Long,
    val addedKwh: Double,
    /** [addedKwh] is worked out from the battery % (no power reading), so only roughly right. */
    val estimated: Boolean = false,
    val socStart: Double? = null,
    val socEnd: Double? = null,
    val peakKw: Double = 0.0,
    val curveKw: List<Float> = emptyList(),
    /** Cost at the price set when the session ended; null when no price was set. */
    val cost: Double? = null,
    /** What the charger gave by the car's own count, with what is lost and used on the way ([addedKwh] is what reached the battery); null: not read. */
    val takenKwh: Double? = null,
    /** Some or all of it went on while nothing was read (the screen asleep): [end] is only when the car was seen again. */
    val unseen: Boolean = false,
    val detail: ChargeDetail = ChargeDetail(),
    /** How long of it no pack power was read, so that [addedKwh] misses what went in then. */
    val gapMs: Long = 0,
) {
    /** Peak power is only a fallback for sessions without a vehicle reading. */
    val dc: Boolean get() = detail.input?.let { it == ChargeInput.DC } ?: (peakKw > TripDetector.DC_KW)
    val hasInput: Boolean get() = detail.input != null || peakKw > 0
    val durationMs: Long get() = (end - start).coerceAtLeast(0)
}

/** Whether a part of it began at [at]. */
internal fun ChargeSession.holds(at: Long) = at in start - TripDetector.CLOCK_SLACK_MS..end + TripDetector.CLOCK_SLACK_MS

/** The charge that began at [at], before one that only has that moment in it. */
internal fun List<ChargeSession>.saidOf(at: Long): ChargeSession? =
    filter { kotlin.math.abs(it.start - at) <= TripDetector.CLOCK_SLACK_MS }.minByOrNull { kotlin.math.abs(it.start - at) } ?: firstOrNull { it.holds(at) }

/**
 * One look at the car. [at] is the wall clock (for the records), [mono] a clock that never jumps (for the
 * integration; SystemClock.elapsedRealtime on the car). [powerKw] is positive INTO the pack, as CarKeys.POWER_KW.
 */
data class TripSample(
    val at: Long,
    val mono: Long = at,
    val gear: Gear? = null,
    val speedKmh: Double? = null,
    val powerKw: Double? = null,
    val odometerKm: Double? = null,
    val soc: Double? = null,
    val charging: Boolean? = null,
    val driveState: Int? = null,
    val outsideC: Double? = null,
    /**
     * The charge rate the head unit logs while plugged in (the ICC without OBD), NOT the pack's power: it is latched
     * until the next log line, so it never counts as energy or regen, only as a sign of charging while parked.
     */
    val chargeRateKw: Double? = null,
    /** The car's count of what chargers gave it (kWh): only its growth during a session means something. */
    val chargerKwh: Double? = null,
    val counters: Map<String, Double> = emptyMap(),
    val chargeReadings: Map<String,Double> = emptyMap(),
    val chargeStatus: Int? = null,
) {
    /** Nothing at all known: the car is asleep or no source is live; treated as no reading. */
    val empty: Boolean get() = gear == null && speedKmh == null && powerKw == null && odometerKm == null && soc == null &&
        charging == null && driveState == null && chargeRateKw == null

    /** The adapter's "driving" (driveState 1) lags minutes behind the car, so it only counts when there's no speed. */
    val moving: Boolean get() = driven || (speedKmh == null && driveState == 1)

    /** The speed or the gear itself says the car is being driven. */
    private val driven: Boolean get() = (speedKmh ?: 0.0) > TripDetector.MOVING_KMH || gear == Gear.D || gear == Gear.R

    /** The car says it's charging (long regen can look like it to the adapter: never while driven). */
    val reportsCharging: Boolean get() = !driven && (charging == true || driveState == 2)

    /** The cable is known to be out: what the adapter still says of charging is from before. */
    fun cableOut(): TripSample = copy(charging = false, driveState = driveState?.takeIf { it != 2 })

    /** Power is flowing into the pack while parked (and the car doesn't say it isn't charging). */
    val powerIn: Boolean get() = charging != false && !moving && (powerKw ?: chargeRateKw ?: 0.0) > TripDetector.CHARGE_KW &&
        (gear == null || gear == Gear.P || gear == Gear.UNKNOWN)
}

/**
 * What is being recorded right now, for the screens. [sinceMono]: a trip's [since] on the never-jumping clock (null after a
 * restart). [takenKwh]: a charge's [ChargeSession.takenKwh] so far.
 */
data class LiveRecording(val trip: Boolean, val since: Long, val km: Double, val kwh: Double, val kw: Double?, val soc: Double?,
    val sinceMono: Long? = null, val takenKwh: Double? = null, val drawn: Double? = null, val recovered: Double? = null,
    val counterDeltas: Map<String, Double> = emptyMap(), val session: ChargeSession? = null,
    /** The times the plug went in for this charge, as its card knows them (ui/ChargeAsk.kt). */
    val plugs: List<Long> = emptyList())

/** How much a count grew since a session began. One that starts again from nothing on the way goes on from there. */
class GrowingCount(var first: Double? = null, var last: Double? = null, var before: Double = 0.0) {
    fun add(v: Double?) {
        if (v == null || !v.isFinite() || v < 0) return
        val l = last
        if (first == null) first = v
        else if (l != null && v < l) { before += l - first!!; first = v }
        last = v
    }
    val grown: Double? get() { val f = first ?: return null; return before + (last ?: f) - f }
}

/** Energy over time from samples of power, with gaps (link down, app stopped) skipped rather than guessed across. */
class EnergyIntegrator(private val maxGapMs: Long = TripDetector.MAX_GAP_MS) {
    var outKwh = 0.0; private set
    var inKwh = 0.0; private set
    private var lastMono: Long? = null
    private var lastKw: Double? = null

    /**
     * A reading of [kw] at [mono]. The time since the last reading is counted at the last reading's power. Returns how
     * much of that time could not be counted (ms).
     */
    fun add(mono: Long, kw: Double?): Long {
        val pm = lastMono; val pk = lastKw
        var missed = 0L
        if (pm != null) {
            val dt = mono - pm
            if (pk != null && dt in 1..maxGapMs) {
                val kwh = pk * dt / 3_600_000.0
                if (kwh >= 0) inKwh += kwh else outKwh -= kwh
            } else missed = dt.coerceAtLeast(0)
        }
        if (pm == null || mono >= pm) { lastMono = mono; lastKw = kw?.takeIf { it.isFinite() } }
        return missed
    }

    /** Forgets the last reading (after a restart), keeping the totals. */
    fun breakChain() { lastMono = null; lastKw = null }

    fun restore(outKwh: Double, inKwh: Double) { this.outKwh = outKwh; this.inKwh = inKwh }
}

/** Keeps a power curve at <= [max] points: fixed-width buckets that double in width (merging pairs) when full. */
class CurveBuilder(private val max: Int = TripDetector.CURVE_POINTS, private var bucketMs: Long = 15_000) {
    private val points = ArrayList<Float>()
    private var bucketStart: Long? = null
    private var sum = 0.0
    private var n = 0

    fun add(mono: Long, kw: Double) {
        val bs = bucketStart ?: mono.also { bucketStart = it }
        if (mono - bs >= bucketMs) {
            flush()
            bucketStart = mono
        }
        sum += kw; n++
    }

    private fun flush() {
        if (n > 0) points.add((sum / n).toFloat())
        sum = 0.0; n = 0
        if (points.size >= max) {
            val merged = ArrayList<Float>(points.size / 2 + 1)
            var i = 0
            while (i < points.size) {
                merged.add(if (i + 1 < points.size) (points[i] + points[i + 1]) / 2 else points[i])
                i += 2
            }
            points.clear(); points.addAll(merged)
            bucketMs *= 2
        }
    }

    fun result(): List<Float> {
        val out = ArrayList(points)
        if (n > 0) out.add((sum / n).toFloat())
        return if (out.size > max) out.takeLast(max) else out
    }

    fun restore(curve: List<Float>, bucket: Long) { points.clear(); points.addAll(curve.takeLast(max - 1)); bucketMs = bucket; bucketStart = null }
    val bucket: Long get() = bucketMs
}

/**
 * Finds trips and charging sessions in a stream of [TripSample]s. Pure (no Android, no clock of its own), so tested.
 *
 * A trip starts when the car moves (out of Park, speed above walking pace, or the readings say driving) and ends once it
 * has been parked for [PARK_END_MS]; its end is when it was parked. A charging session starts when the car reports
 * charging, or power flows into the pack while parked, and ends [CHARGE_END_MS] after the last charging reading. No
 * readings for [STALE_MS] (the car asleep, the app stopped) closes whatever is open at the last reading.
 */
class TripDetector(
    /** The pack's usable energy, for sessions worked out from the battery %; follows the size chosen in Settings. */
    var capacityKwh: Double = Battery.BIG.usableKwh,
) {
    /** Finished records come out here. */
    var onTrip: (Trip) -> Unit = {}
    var onCharge: (ChargeSession) -> Unit = {}
    /** Nothing was charged after that plug went in, or too little to keep: there is nothing to say of it. */
    var onPlugGone: (Long) -> Unit = {}
    /** A finished charge went on where nothing was read: the first is the one handed out before, the second takes its place. */
    var onChargeGrown: (ChargeSession, ChargeSession) -> Unit = { _, c -> onCharge(c) }
    /** The price per kWh to cost a session with when it ends; null = no cost. */
    var pricePerKwh: Double? = null
    /** The newest charge handed out ([TripLog] sets the one from the file at the start). */
    var lastCharge: ChargeSession? = null

    internal class OpenTrip(
        val start: Long, var odoStart: Double?, val socStart: Double?,
        var km: Double = 0.0, var odoEnd: Double? = null, var socEnd: Double? = null,
        var tempSum: Double = 0.0, var tempN: Int = 0, var parkedSince: Long? = null, var lastMoving: Long = start,
        /** When it parked on the never-jumping clock (the wall clock is set from GPS shortly after boot). */
        var parkedMono: Long? = null,
        val energy: EnergyIntegrator = EnergyIntegrator(),
        var lastSpeedMono: Long? = null, var lastSpeed: Double? = null,
        /** Energy when it parked: what's used while standing after the drive (climate) isn't the trip's. */
        var parkedOut: Double = 0.0, var parkedIn: Double = 0.0,
        /** When [odoEnd] was read (mono), to tell a real distance from a jump in the reading. */
        var odoMono: Long? = null,
        /** [start] and [lastMoving] on the never-jumping clock (null after a restart: the wall clock is all there is). */
        val startMono: Long? = null, var lastMovingMono: Long? = startMono,
        /** [start] by the clock as it is now ([startOf]): moves only when the clock is set, never with the two clocks' jitter. */
        var wallStart: Long = start,
        val counters: EnergyCounters = EnergyCounters(),
    )

    internal class OpenCharge(
        val start: Long, val socStart: Double?, var socEnd: Double? = null,
        var peak: Double = 0.0, var lastCharging: Long = start,
        val energy: EnergyIntegrator = EnergyIntegrator(),
        val curve: CurveBuilder = CurveBuilder(),
        var lastChargingMono: Long? = null,
        /** For a session seen only through the head unit's latched charge rate: the highest SOC and when it last rose. */
        var socTop: Double? = socStart, var socRoseAt: Long = start, var socRoseMono: Long? = null,
        /** [start] on the never-jumping clock (null after a restart). */
        val startMono: Long? = null,
        val count: GrowingCount = GrowingCount(),
        /** It goes on with the charge handed out last, which was only seen as a jump of the battery %. */
        val goesOn: Boolean = false,
        val recorder: ChargeRecorder = ChargeRecorder(),
        /** See [ChargeSession.gapMs]. */
        var gapMs: Long = 0,
        /** See [LiveRecording.plugs]. */
        val plugs: MutableList<Long> = mutableListOf(),
    )

    /** The car standing still, as the bridge last read it (icc/BackgroundCar.kt). */
    internal class Rest(val at: Long, val soc: Double, val odo: Double)
    internal var rest: Rest? = null; private set

    internal var trip: OpenTrip? = null; private set
    internal var charge: OpenCharge? = null; private set
    private var lastAt: Long? = null
    private var lastMono: Long? = null
    private var lastKw: Double? = null
    private var powerInSince: Long? = null
    private var powerInMono: Long? = null
    /** A latched head-unit charge rate judged stale (SOC stopped rising): ignored until it changes. */
    private var staleRate: Double? = null

    /** The charge just handed out was only seen as a fuller battery, and the car still stands where that happened. */
    var stayed = false; private set

    /** Where the open charge is: null while nobody knows, or none is open. */
    val chargeHome: Boolean? get() = charge?.recorder?.home
    /** The open charge is at home, or not, as it was found. */
    fun chargeFound(home: Boolean) { charge?.recorder?.found(home) }
    /** The driver says so of the charge that began at [start] (null: the one that runs), if it is still open. */
    fun chargeSaid(start: Long?, home: Boolean?, rate: Double?): Boolean {
        val c = charge?.takeIf { start == null || kotlin.math.abs(wallAt(it.startMono, it.start) - start) <= CLOCK_SLACK_MS } ?: return false
        c.recorder.say(home, rate)
        return true
    }

    /** The plug that went in and has no charge here yet. */
    var pendingPlug: Long? = null; private set
    /** When the finished charges of the plugs began. */
    private val plugStarts = LinkedHashMap<Long, Long>()

    /** The plug went in at [now] (the never-jumping clock), seen after this look's [feed]: what its charge is known by. A charger that only paused, or a charge that goes on, keeps the one it has. */
    fun plugged(now: Long): Long {
        charge?.takeIf { c -> c.lastChargingMono?.let { now - it <= PLUG_NEAR_MS } == true }?.let { c -> return c.plugs.lastOrNull() ?: now.also { c.plugs += it } }
        pendingPlug?.let { if (now - it <= PLUG_WAIT_MS) return it }
        pendingPlug = now
        return now
    }
    /** After each [feed]: the charge that came of the plug. One that never comes is given up. */
    fun matchPlug(now: Long) {
        val p = pendingPlug ?: return
        val c = charge?.takeIf { c -> c.lastChargingMono?.let { it >= p - PLUG_NEAR_MS } == true }
        if (c != null) { c.plugs += p; pendingPlug = null } else if (now - p > PLUG_WAIT_MS) { pendingPlug = null; onPlugGone(p) }
    }
    /** As [chargeSaid], of the charge that came of [plug]. */
    fun plugSaid(plug: Long, home: Boolean?, rate: Double?): Boolean {
        val c = charge?.takeIf { plug in it.plugs } ?: return false
        c.recorder.say(home, rate)
        return true
    }
    /** The cable is known to be out, and nothing charges: the charge is over at once, and the next plug begins another. */
    fun unplugged() {
        charge?.takeIf { !charging }?.let { finishCharge(it, it.lastCharging) }
        // pulled before it had a charge here: what was said for it isn't for the next
        pendingPlug?.let { pendingPlug = null; onPlugGone(it) }
    }
    /** Whether the last look had it charging. */
    private var charging = false

    /** When the finished charge that came of [plug] began. */
    fun plugStart(plug: Long): Long? = plugStarts[plug]
    fun plugStarts(): Map<Long, Long> = plugStarts.toMap()

    /** What's open now, for the screens. */
    fun live(): LiveRecording? {
        trip?.let { t -> return LiveRecording(true, startOf(t), distance(t).first, t.energy.outKwh - t.energy.inKwh, lastKw, t.socEnd, t.startMono, drawn = t.energy.outKwh, recovered = t.energy.inKwh, counterDeltas = t.counters.snapshot()) }
        charge?.let { c -> return LiveRecording(false, wallAt(c.startMono, c.start), 0.0, c.energy.inKwh, lastKw, c.socEnd, takenKwh = taken(c),
            session = ChargeSession(wallAt(c.startMono,c.start), c.lastCharging, c.energy.inKwh, socStart=c.socStart,
                socEnd=c.socEnd, peakKw=c.peak, curveKw=c.curve.result(), takenKwh=taken(c), detail=c.recorder.snapshot(), gapMs=c.gapMs), plugs = c.plugs.toList()) }
        return null
    }

    /**
     * The wall clock at [mono], going by the newest reading: once the clock was set right (from GPS or the network,
     * shortly after boot), it corrects what was timed before that. [noted] when no jump happened, or nothing better is known.
     */
    private fun wallAt(mono: Long?, noted: Long): Long {
        val a = lastAt; val m = lastMono
        if (mono == null || a == null || m == null) return noted
        val w = a - (m - mono)
        return if (kotlin.math.abs(w - noted) < CLOCK_SLACK_MS) noted else w
    }
    /** A trip's start by the clock as it is now: the same at every reading until the clock is set again (TripRoutes keeps the route under it). */
    private fun startOf(t: OpenTrip): Long = wallAt(t.startMono, t.wallStart).also { t.wallStart = it }

    fun feed(raw: TripSample) {
        val prevAt = lastAt; val prevMono = lastMono
        if (raw.empty) {
            // no reading: only time passing matters, handled when readings return (or by [tick])
            tick(raw.at, raw.mono)
            return
        }
        if (prevAt != null && prevMono != null && raw.mono - prevMono > STALE_MS) closeAll(prevAt)
        // restored after a restart (no mono reference yet): the wall clock is all there is for the gap
        else if (prevAt != null && prevMono == null && raw.at - prevAt > STALE_MS) closeAll(prevAt)
        if (staleRate != null && raw.chargeRateKw != staleRate) staleRate = null
        // nobody charges while driving: a rate still latched then is old, and stays ignored until the log changes it
        if (raw.moving && raw.chargeRateKw != null) staleRate = raw.chargeRateKw
        // a latched head-unit rate counts only while it isn't known to be stale, and never while moving
        val s = if (raw.chargeRateKw != null && (raw.chargeRateKw == staleRate || raw.moving)) raw.copy(chargeRateKw = null) else raw
        lastAt = s.at; lastMono = s.mono; lastKw = s.powerKw ?: s.chargeRateKw
        val asleep = missed(s)

        // power flowing in counts once it has lasted a while (not a moment of regen while stopping); timed on mono
        if (s.powerIn) { if (powerInSince == null) { powerInSince = s.at; powerInMono = s.mono } } else { powerInSince = null; powerInMono = null }
        var chargingNow = s.reportsCharging || powerInMono?.let { s.mono - it >= POWER_IN_MS || charge != null } == true

        // only the latched rate says it's charging: once the SOC has stopped rising for a long while, it was unplugged
        // without a "0" line; the session ends where the SOC last rose
        val rateOnly = chargingNow && !s.reportsCharging && s.powerKw == null && s.chargeRateKw != null
        charge?.let { c ->
            s.soc?.let { soc -> if (c.socTop == null || soc > c.socTop!! + 0.05) { c.socTop = soc; c.socRoseAt = s.at; c.socRoseMono = s.mono } }
            if (c.socRoseMono == null) c.socRoseMono = s.mono
            if (rateOnly && c.socTop != null && s.mono - c.socRoseMono!! >= RATE_STALL_MS) {
                staleRate = s.chargeRateKw
                powerInSince = null; powerInMono = null
                chargingNow = false
                c.lastCharging = maxOf(c.start, c.socRoseAt); c.lastChargingMono = c.socRoseMono
                finishCharge(c, c.lastCharging)
            }
        }

        // ---- charging
        charging = chargingNow
        if (chargingNow) {
            // plugging in ends a drive at once
            trip?.let { t -> if (t.parkedSince != null) finishTrip(t, t.parkedSince!!, t.parkedMono) else finishTrip(t, s.at, s.mono) }
            val fromPower = !s.reportsCharging && powerInSince != null
            val c = charge ?: OpenCharge(if (fromPower) powerInSince!! else s.at, s.soc, startMono = if (fromPower) powerInMono else s.mono, goesOn = asleep)
                .also { charge = it; it.socRoseMono = s.mono }
            c.lastCharging = s.at; c.lastChargingMono = s.mono
        }
        charge?.let { c ->
            val missed = c.energy.add(s.mono, s.powerKw)   // pack power only: a latched charge rate is not energy
            if (chargingNow || missed > MAX_GAP_MS) c.gapMs += missed   // not a source that goes quiet once it's unplugged
            c.count.add(s.chargerKwh)
            if (chargingNow) c.recorder.add(s)
            s.soc?.let { c.socEnd = it }
            if (chargingNow) (s.powerKw ?: s.chargeRateKw)?.let { kw -> if (kw > c.peak) c.peak = kw; c.curve.add(s.mono, kw.coerceAtLeast(0.0)) }
            val lcm = c.lastChargingMono ?: s.mono.also { c.lastChargingMono = it }   // restored: count from now
            if (!chargingNow && (s.moving || s.mono - lcm >= CHARGE_END_MS)) finishCharge(c, c.lastCharging)
        }

        // ---- driving
        if (!chargingNow) {
            if (trip == null && s.moving && charge == null) trip = OpenTrip(s.at, null, s.soc, startMono = s.mono)
            trip?.let { t ->
                t.energy.add(s.mono, s.powerKw)
                // distance from speed, held from the last reading, gaps skipped
                val lm = t.lastSpeedMono; val ls = t.lastSpeed
                if (lm != null && ls != null) {
                    val dt = s.mono - lm
                    if (dt in 1..MAX_GAP_MS) t.km += ls.coerceAtLeast(0.0) * dt / 3_600_000.0
                }
                if (s.speedKmh != null) { t.lastSpeedMono = s.mono; t.lastSpeed = s.speedKmh } else { t.lastSpeedMono = null; t.lastSpeed = null }
                s.odometerKm?.takeIf { it > 0.0 }?.let { odo ->   // a source's 0 at startup isn't a reading
                    val prev = t.odoEnd; val pm = t.odoMono
                    // a jump no car can drive since the last reading (a source switching in, a bad frame): keep the
                    // odometer distance so far and carry on from the new value
                    if (prev != null && pm != null) {
                        // The bridge can repeat an old reading at shift-in. On the first change only,
                        // allow a whole mile of rounding plus 100 m of sampling slack. A larger
                        // correction in the first 10 s is not travel. Keep the speed integral so far.
                        val age = t.startMono?.let { s.mono - it }
                        if (age != null && age in 0L..10_000L && prev == t.odoStart &&
                            kotlin.math.abs(odo - prev) > t.km + 1.609344 + 0.1) {
                            t.odoStart = odo - t.km
                        } else if (odoJumped(prev, odo, s.mono - pm)) {
                            t.odoStart = t.odoStart?.plus(odo - prev)
                        }
                    }
                    if (t.odoStart == null) t.odoStart = odo
                    t.odoEnd = odo; t.odoMono = s.mono
                }
                s.soc?.let { t.socEnd = it }
                s.outsideC?.let { t.tempSum += it; t.tempN++ }
                if (s.moving) t.counters.sample(s.counters, s.mono) else t.counters.pause()
                if (s.moving) { t.parkedSince = null; t.parkedMono = null; t.lastMoving = s.at; t.lastMovingMono = s.mono }
                else {
                    val since = t.parkedSince ?: s.at.also { t.parkedSince = it; t.parkedOut = t.energy.outKwh; t.parkedIn = t.energy.inKwh }
                    val sinceMono = t.parkedMono ?: s.mono.also { t.parkedMono = it }   // restored: count from now
                    if (s.mono - sinceMono >= PARK_END_MS) finishTrip(t, since, sinceMono)
                }
            }
        }
    }

    /** Time passing without a reading. Closes what's open once nothing has come for [STALE_MS]. */
    fun tick(at: Long, mono: Long) {
        val pa = lastAt; val pm = lastMono
        if (pa != null && pm != null && mono - pm > STALE_MS) { closeAll(pa); lastAt = null; lastMono = null }
        else if (pa != null && pm == null && at - pa > STALE_MS) { closeAll(pa); lastAt = null }   // restored, then nothing
    }

    /**
     * Keeps [rest], and writes down a charge that went on while nothing was read (the head unit sleeps in a locked car): the
     * battery is clearly fuller than when the car was last read, and the car has hardly moved. Roughly, from its battery %, and
     * up to now, or to when the driver drove off before the bridge was up; true when there was one, so that a charge still
     * running goes on with it. Only from the bridge's readings: two sources may be a few percent apart, which isn't a charge.
     */
    private fun missed(s: TripSample): Boolean {
        stayed = false
        if (s.chargerKwh == null) return false
        val soc = s.soc ?: return false
        val odo = s.odometerKm?.takeIf { it > 0.0 } ?: return false
        val b = rest
        if (b != null && s.at < b.at) return false                       // a clock not set yet after a start: later
        rest = if (s.moving) null else Rest(s.at, soc, odo)
        if (b == null || charge != null || soc - b.soc < MISSED_SOC || kotlin.math.abs(odo - b.odo) > NEAR_KM) return false
        val kwh = (soc - b.soc) / 100 * capacityKwh
        stayed = kotlin.math.abs(odo - b.odo) <= STAYED_KM && !s.moving && trip == null
        handOut(ChargeSession(b.at, trip?.let { startOf(it).coerceIn(b.at, s.at) } ?: s.at, kwh, estimated = true, socStart = b.soc, socEnd = soc, cost = pricePerKwh?.let { it * kwh }, unseen = true),
            goesOn = lastCharge?.let { b.at - it.end in 0..CHARGE_END_MS + CLOCK_SLACK_MS } == true)
        return true
    }

    /** Hands out a finished charge; [goesOn]: as one with the last. */
    private fun handOut(c: ChargeSession, goesOn: Boolean) {
        val old = lastCharge?.takeIf { goesOn }
        val all = if (old == null) c else joined(old, c, pricePerKwh)
        lastCharge = all
        if (old == null) onCharge(all) else onChargeGrown(old, all)
    }

    /** What [c]'s charger gave so far, by the car's count; null when that makes no sense beside what reached the battery. */
    private fun taken(c: OpenCharge): Double? {
        val into = c.energy.inKwh
        return c.count.grown?.takeIf { it >= MIN_CHARGE_KWH && it in into * .9 - .2..into * 2 + 1 }
    }

    /** Ends whatever is open, at [at] (e.g. the app stopping for good). */
    fun closeAll(at: Long) {
        trip?.let { t ->
            if (t.parkedSince != null) finishTrip(t, t.parkedSince!!, t.parkedMono)
            else finishTrip(t, minOf(at, maxOf(t.lastMoving, t.start)), t.lastMovingMono)
        }
        charge?.let { finishCharge(it, minOf(at, maxOf(it.lastCharging, it.start))) }
        // power that flowed in before the gap doesn't start the next session (it would overlap the one just closed)
        powerInSince = null; powerInMono = null
    }

    /** Distance of [t] so far and whether it's from the odometer. */
    private fun distance(t: OpenTrip): Pair<Double, Boolean> {
        val os = t.odoStart; val oe = t.odoEnd
        val odo = if (os != null && oe != null && oe >= os && oe - os < 3000) oe - os else null
        return pickDistance(odo, t.km)
    }

    /** [endMono]: [end] on the never-jumping clock, so a clock set right during the trip changes neither its length nor its place. */
    private fun finishTrip(t: OpenTrip, end: Long, endMono: Long?) {
        trip = null
        val start = startOf(t)
        val stop = if (t.startMono != null) wallAt(endMono, end) else end
        val (km, fromOdo) = distance(t)
        if (km < MIN_TRIP_KM) return
        onTrip(Trip(
            start = start, end = maxOf(stop, start), distanceKm = km, fromOdometer = fromOdo,
            usedKwh = if (t.parkedSince != null) t.parkedOut else t.energy.outKwh,
            regenKwh = if (t.parkedSince != null) t.parkedIn else t.energy.inKwh, socStart = t.socStart, socEnd = t.socEnd,
            counterDeltas = t.counters.snapshot(),
            outsideC = if (t.tempN > 0) t.tempSum / t.tempN else null,
        ))
    }

    private fun finishCharge(c: OpenCharge, end: Long) {
        charge = null
        val start = wallAt(c.startMono, c.start)
        val stop = if (c.startMono != null) wallAt(c.lastChargingMono, end) else end
        var kwh = c.energy.inKwh
        var est = false
        val s0 = c.socStart; val s1 = c.socEnd
        if (kwh < MIN_CHARGE_KWH && s0 != null && s1 != null && s1 > s0) { kwh = (s1 - s0) / 100 * capacityKwh; est = true }
        if (kwh < MIN_CHARGE_KWH) { c.plugs.forEach(onPlugGone); return }
        for (p in c.plugs) plugStarts[p] = start
        while (plugStarts.size > 20) plugStarts.remove(plugStarts.keys.first())
        val taken = if (est) null else taken(c)
        val detail = c.recorder.snapshot()
        handOut(ChargeSession(
            start = start, end = maxOf(stop, start), addedKwh = kwh, estimated = est, socStart = s0, socEnd = s1,
            peakKw = c.peak, curveKw = c.curve.result(), cost = (detail.rate ?: pricePerKwh)?.let { it * (taken ?: kwh) }, takenKwh = taken, detail = detail, gapMs = c.gapMs,
        ), goesOn = c.goesOn)
    }

    // ---- saving what's open across an app restart
    fun openToJson(): JSONObject? {
        val o = JSONObject()
        trip?.let { t ->
            o.put("trip", JSONObject().put("s", startOf(t)).putOpt("o0", t.odoStart).putOpt("s0", t.socStart).put("km", t.km)
                .putOpt("o1", t.odoEnd).putOpt("s1", t.socEnd).put("ts", t.tempSum).put("tn", t.tempN)
                .put("counters", t.counters.checkpoint())
                .putOpt("ps", t.parkedSince).put("po", t.parkedOut).put("pi", t.parkedIn).put("lm", t.lastMoving).put("out", t.energy.outKwh).put("in", t.energy.inKwh))
        }
        charge?.let { c ->
            o.put("charge", JSONObject().put("s", wallAt(c.startMono, c.start)).putOpt("s0", c.socStart).putOpt("s1", c.socEnd).put("pk", c.peak)
                .put("record", c.recorder.checkpoint()).put("lc", c.lastCharging).put("in", c.energy.inKwh).put("out", c.energy.outKwh)
                .putOpt("n0", c.count.first).putOpt("n1", c.count.last).put("nb", c.count.before).put("go", c.goesOn).put("gap", c.gapMs)
                .put("c", TripStore.curveJson(c.curve.result())).put("b", c.curve.bucket))
        }
        lastAt?.let { o.put("at", it) }
        rest?.let { o.put("rest", JSONObject().put("at", it.at).put("soc", it.soc).put("odo", it.odo)) }
        return if (o.has("trip") || o.has("charge") || o.has("rest")) o else null
    }

    /** Takes back what [openToJson] saved. If it's older than [STALE_MS] by [now], it is closed at its last reading. */
    fun restoreOpen(o: JSONObject?, now: Long) {
        if (o == null) return
        o.optJSONObject("trip")?.let { j ->
            trip = OpenTrip(j.getLong("s"), j.optD("o0"), j.optD("s0"), j.optDouble("km", 0.0), j.optD("o1"), j.optD("s1"),
                j.optDouble("ts", 0.0), j.optInt("tn", 0), if (j.has("ps")) j.getLong("ps") else null, j.optLong("lm", j.getLong("s")))
                .also { it.counters.restore(j.optJSONObject("counters")) }
                .also { it.energy.restore(j.optDouble("out", 0.0), j.optDouble("in", 0.0)); it.parkedOut = j.optDouble("po", 0.0); it.parkedIn = j.optDouble("pi", 0.0) }
        }
        o.optJSONObject("charge")?.let { j ->
            charge = OpenCharge(j.getLong("s"), j.optD("s0"), j.optD("s1"), j.optDouble("pk", 0.0), j.optLong("lc", j.getLong("s")),
                count = GrowingCount(j.optD("n0"), j.optD("n1"), j.optDouble("nb", 0.0)), goesOn = j.optBoolean("go"), gapMs = j.optLong("gap", 0))
                .also { c ->
                    c.energy.restore(j.optDouble("out", 0.0), j.optDouble("in", 0.0))
                    c.recorder.restore(j.optJSONObject("record"))
                    c.curve.restore(TripStore.curveFrom(j.optJSONArray("c")), j.optLong("b", 15_000))
                }
        }
        val at = o.optLong("at", now)
        rest = o.optJSONObject("rest")?.let { j -> Rest(j.getLong("at"), j.optD("soc") ?: return@let null, j.optD("odo") ?: return@let null) }
            // cut off before it was seen parked: where the drive had got to
            ?: trip?.let { t -> Rest(at, t.socEnd ?: return@let null, t.odoEnd ?: return@let null) }
        // too old, or "in the future" (the clock was set back after a boot): close it at its last reading
        if (now - at > STALE_MS || now < at) closeAll(at)
        else { lastAt = at; charge?.let { it.gapMs += now - at } }   // what went in since the last save wasn't kept
    }

    companion object {
        const val MOVING_KMH = 2.0
        /** Power into the pack above this while parked means charging. */
        const val CHARGE_KW = 1.0
        const val DC_KW = 12.0
        /** How long power must flow in while parked before it counts as charging (without the car saying so). */
        const val POWER_IN_MS = 30_000L
        const val PARK_END_MS = 3 * 60_000L
        const val CHARGE_END_MS = 2 * 60_000L
        const val STALE_MS = 10 * 60_000L
        /** Longest gap between readings that is integrated across. */
        const val MAX_GAP_MS = 30_000L
        const val MIN_TRIP_KM = 0.1
        const val MIN_EFF_KM = 0.5
        const val MIN_CHARGE_KWH = 0.1
        const val CURVE_POINTS = 120
        /** A session seen only through the head unit's latched charge rate ends after the SOC stays flat this long. */
        const val RATE_STALL_MS = 45 * 60_000L
        /** The two clocks further apart than this since a moment was noted: the wall clock was set in between. */
        const val CLOCK_SLACK_MS = 5_000L
        private const val PLUG_NEAR_MS = 10_000L
        private const val PLUG_WAIT_MS = 3 * 60_000L
        /** The battery this much fuller than when it was last read: it charged (a point or two may be the battery settling). */
        const val MISSED_SOC = 3.0
        /** So little driven since it was last read that the battery % still tells what the charge gave. */
        const val NEAR_KM = 5.0
        /** ... and so little that it stands where it did. */
        const val STAYED_KM = .15

        /**
         * Two parts of one charge as one: [a], then [b]. Without a power curve: it would have a hole. A price the driver
         * entered for [a] stays: an amount paid is for the whole charge, a rate goes on for what [b] added.
         */
        fun joined(a: ChargeSession, b: ChargeSession, pricePerKwh: Double?): ChargeSession {
            val kwh = a.addedKwh + b.addedKwh
            val taken = if (a.takenKwh != null && b.takenKwh != null) a.takenKwh + b.takenKwh else null
            val cost = when {
                a.detail.paid -> a.cost
                a.detail.manual && a.cost != null && a.billedKwh > 0 -> a.cost * (1 + b.billedKwh / a.billedKwh)
                // the driver gave the price once the charge was seen again: it is the whole charge's
                b.detail.rate != null -> b.detail.rate * (taken ?: kwh)
                a.cost != null && b.cost != null -> a.cost + b.cost
                else -> pricePerKwh?.let { it * (taken ?: kwh) }
            }
            return ChargeSession(a.start, b.end, kwh, a.estimated || b.estimated, a.socStart ?: b.socStart, b.socEnd ?: a.socEnd, maxOf(a.peakKw, b.peakKw),
                emptyList(), cost, taken, unseen = true, detail = a.detail.merge(b.detail), gapMs = a.gapMs + b.gapMs)
        }

        /** An odometer change from [prevKm] to [nowKm] (either way) over [dtMs] that no car drives: over 5 km plus 250 km/h. */
        fun odoJumped(prevKm: Double, nowKm: Double, dtMs: Long): Boolean =
            kotlin.math.abs(nowKm - prevKm) > 5.0 + 250.0 * dtMs.coerceAtLeast(0L) / 3_600_000.0

        /**
         * The trip's distance: the odometer's when it has moved a fair way (it may count whole km only), else the speed
         * over time; the odometer when there's no speed at all.
         */
        fun pickDistance(odoKm: Double?, integratedKm: Double): Pair<Double, Boolean> = when {
            odoKm != null && (odoKm >= 2.0 || integratedKm <= 0.0) -> odoKm to true
            else -> integratedKm to false
        }
    }
}

private fun JSONObject.optD(k: String): Double? = if (has(k) && !isNull(k)) optDouble(k).takeIf { it.isFinite() } else null

/** Legacy file codec. Only used for individual archive rows and old-format transfers. */
object TripStore {
    const val MAX_TRIPS = 500
    const val MAX_CHARGES = 200

    data class Data(val trips: List<Trip> = emptyList(), val charges: List<ChargeSession> = emptyList(), val open: JSONObject? = null)

    private fun r(v: Double, places: Int): Double { val f = Math.pow(10.0, places.toDouble()); return (v * f).roundToInt() / f }
    private fun r(v: Double?, places: Int): Double? = v?.let { r(it, places) }

    fun curveJson(c: List<Float>) = JSONArray().also { a -> c.forEach { a.put(r(it.toDouble(), 1)) } }
    fun curveFrom(a: JSONArray?): List<Float> = if (a == null) emptyList() else List(a.length()) { a.optDouble(it, 0.0).toFloat() }

    fun encode(d: Data): String {
        val o = JSONObject().put("v", 1)
        o.put("trips", JSONArray().also { a ->
            d.trips.take(MAX_TRIPS).forEach { t ->
                a.put(JSONObject().put("s", t.start).put("e", t.end).put("km", r(t.distanceKm, 3)).put("odo", t.fromOdometer)
                    .put("use", r(t.usedKwh, 4)).put("reg", r(t.regenKwh, 4)).putOpt("s0", r(t.socStart, 1)).putOpt("s1", r(t.socEnd, 1))
                    .putOpt("t", r(t.outsideC, 1))
                    .putOpt("energyUse", t.counterDeltas.takeIf { it.isNotEmpty() }?.let { JSONObject(it) }))
            }
        })
        o.put("charges", JSONArray().also { a ->
            d.charges.take(MAX_CHARGES).forEach { c ->
                a.put(JSONObject().put("s", c.start).put("e", c.end).put("kwh", r(c.addedKwh, 3)).put("est", c.estimated)
                    .putOpt("s0", r(c.socStart, 1)).putOpt("s1", r(c.socEnd, 1)).put("pk", r(c.peakKw, 2))
                    .put("detail",c.detail.json()).put("c", curveJson(c.curveKw)).putOpt("cost", r(c.cost, 2)).putOpt("ch", r(c.takenKwh, 3)).apply { if (c.unseen) put("un", true); if (c.gapMs > 0) put("gap", c.gapMs) })
            }
        })
        d.open?.let { o.put("open", it) }
        return o.toString()
    }

    /** Reads [text]; anything broken is skipped (a damaged file gives what can still be read, never a crash). */
    fun decode(text: String?): Data {
        if (text.isNullOrBlank()) return Data()
        val o = try { JSONObject(text) } catch (e: Exception) { return Data() }
        val trips = ArrayList<Trip>()
        o.optJSONArray("trips")?.let { a ->
            for (i in 0 until a.length()) try {
                val j = a.getJSONObject(i)
                trips.add(Trip(j.getLong("s"), j.getLong("e"), j.getDouble("km"), j.optBoolean("odo"), j.optDouble("use", 0.0),
                    j.optDouble("reg", 0.0), j.optD("s0"), j.optD("s1"), j.optD("t"), EnergyCounters.read(j.optJSONObject("energyUse"))))
            } catch (e: Exception) { }
        }
        val charges = ArrayList<ChargeSession>()
        o.optJSONArray("charges")?.let { a ->
            for (i in 0 until a.length()) try {
                val j = a.getJSONObject(i)
                charges.add(ChargeSession(j.getLong("s"), j.getLong("e"), j.getDouble("kwh"), j.optBoolean("est"), j.optD("s0"),
                    j.optD("s1"), j.optDouble("pk", 0.0), curveFrom(j.optJSONArray("c")), j.optD("cost"), j.optD("ch"), j.optBoolean("un"), ChargeDetail.read(j.optJSONObject("detail")), j.optLong("gap", 0)))
            } catch (e: Exception) { }
        }
        // A repeated record should not inflate every period. Clock changes can
        // put real drives at the same wall time, so compare the entire record.
        return Data(trips.distinct(), charges, o.optJSONObject("open"))
    }

    /** An incomplete checkpoint must not throw from restoreOpen and stop recording on every boot. */
    internal fun readableOpen(open: JSONObject): Boolean = try {
        if (open.has("trip")) {
            val trip = open.getJSONObject("trip")
            trip.getLong("s")
            if (trip.has("ps")) trip.getLong("ps")
        }
        if (open.has("charge")) open.getJSONObject("charge").getLong("s")
        if (open.has("rest")) open.getJSONObject("rest").getLong("at")
        true
    } catch (_: org.json.JSONException) { false }

    /** The open trip / session checkpoint (its own small file), or null. */
    fun loadOpen(f: File): JSONObject? = try { if (f.exists()) JSONObject(f.readText()) else null } catch (e: Exception) { null }

    /** Writes [open], or removes the file when nothing is open. Through a temporary file, like [save]. False if it couldn't. */
    fun saveOpen(f: File, open: JSONObject?): Boolean {
        if (open == null) { f.delete(); return !f.exists() }
        return write(f, open.toString())
    }

    private fun write(f: File, text: String): Boolean {
        val tmp = File(f.parentFile, f.name + ".tmp")
        return try {
            tmp.writeText(text)
            tmp.renameTo(f) || run { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) { runCatching { tmp.delete() }; false }
    }

    /** [open] less a trip or session that [d] already holds (same start), so it isn't recorded twice. */
    fun withoutFinished(open: JSONObject?, d: Data): JSONObject? {
        if (open == null) return null
        val o = JSONObject(open.toString())
        fun same(a: Long, b: Long) = kotlin.math.abs(a - b) < TripDetector.CLOCK_SLACK_MS
        o.optJSONObject("trip")?.optLong("s", -1)?.let { s -> if (d.trips.any { same(it.start, s) }) o.remove("trip") }
        o.optJSONObject("charge")?.optLong("s", -1)?.let { s -> if (d.charges.any { same(it.start, s) }) o.remove("charge") }
        return if (o.has("trip") || o.has("charge") || o.has("rest")) o else null
    }

    fun load(f: File): Data = try { if (f.exists()) decode(f.readText()) else Data() } catch (e: Exception) { Data() }

    /** Writes through a temporary file, so a power cut mid-write leaves the old file whole. False if it couldn't (storage full). */
    fun save(f: File, d: Data): Boolean = write(f, encode(d))
}

/**
 * The recorder. [start] once (NovaService or app start); the screens collect [trips], [charges] and [live].
 * It looks at the car every [POLL_MS] on a background thread. Finished records are written only when a trip or session
 * finishes (or is cleared); what's open is checkpointed every minute to its own small file, so a restart picks it up
 * without rewriting the whole history on the ICC's eMMC.
 */
object TripLog {
    @Volatile internal var auxHistory = AuxHistory()
    @Volatile internal var energyHistory = EnergyHistory()
        private set
    private const val POLL_MS = 2_000L
    private const val CHECKPOINT_MS = 60_000L
    private const val FILE = "trips.json"
    private const val OPEN_FILE = "trips_open.json"
    private const val PREFS = "nova_trips"

    private val _trips = MutableStateFlow<List<Trip>>(emptyList())
    val trips: StateFlow<List<Trip>> = _trips.asStateFlow()
    private val _charges = MutableStateFlow<List<ChargeSession>>(emptyList())
    val charges: StateFlow<List<ChargeSession>> = _charges.asStateFlow()
    private val _live = MutableStateFlow<LiveRecording?>(null)
    val live: StateFlow<LiveRecording?> = _live.asStateFlow()
    private val _currencyCode = MutableStateFlow<String?>(null)
    val currencyCode = _currencyCode.asStateFlow()
    private val _price = MutableStateFlow<Double?>(null)
    /** Price per kWh for the cost of charging sessions (in the driver's own currency); null = not set. */
    val pricePerKwh: StateFlow<Double?> = _price.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var started = false
    /** Recent records have been loaded. */
    @Volatile var loaded = false
        private set
    /** The history was really read: until then a trip that isn't in [trips] may still be in the archive (TripRoutes deletes nothing before). */
    @Volatile internal var complete = false
        private set
    /** The start of the drive that goes on after a restart, known before [complete]: its route stays, also while nothing records it yet. Null once it has ended. */
    @Volatile internal var resumed: Long? = null
        private set
    /** The charge that ended last while this runs (or grew), as it was kept: never one that a restore brought in. */
    @Volatile internal var finished: ChargeSession? = null
        private set
    private lateinit var app: Context
    internal val archiveRevision = MutableStateFlow(0L)
    internal lateinit var archive: EnergyArchive
        private set
    internal val restored = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The finished trips and sessions, newest first, for a reader outside the screens (icc/HistoryProvider.kt); not on
     * the main thread. From memory once the recorder has them, else from the file (which is only ever replaced whole).
     */
    fun history(context: Context): TripStore.Data =
        if (loaded) TripStore.Data(_trips.value, _charges.value) else runCatching {
            EnergyArchive(context.applicationContext).closing { db ->
                if (File(context.filesDir, FILE).exists()) TripStore.load(File(context.filesDir, FILE)) else db.history()
            }
        }.getOrDefault(TripStore.Data())

    fun start(context: Context) {
        if (started) return
        started = true
        EnergyCounterFeed.start()
        ChargeFeed.start()
        SolarHistory.start(context.applicationContext, scope)
        app = context.applicationContext
        _currencyCode.value = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("energyCurrency", null)
        scope.launch { EnergyOutlook(app).run() }
        scope.launch {
            val file = File(app.filesDir, FILE)
            val openFile = File(app.filesDir, OPEN_FILE)
            archive = EnergyArchive(app)
            var wasRead = false
            val data = withContext(Dispatchers.IO) {
                try {
                    if (archive.migrate(file, openFile)) {
                        EnergyBackup.status.value = "Some older records could not be imported. The original file was kept."
                    }
                    archive.history().also { wasRead = true }
                } catch (failure: Exception) {
                    EnergyBackup.status.value = "Could not load energy history. Recording continues in memory."
                    TripStore.load(file)
                }
            }
            val savedOpen = (withContext(Dispatchers.IO) { TripStore.loadOpen(openFile) } ?: data.open)
                ?.takeIf(TripStore::readableOpen)
            val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            fun restoreEnergy(history: EnergyHistory) {
                history.restore(sp.getString("cruise", null))
                history.restoreParking(sp.getString("energyParking", null))
                history.restoreRecent(sp.getString("recentEnergy", null))
            }
            fun saveRecent(now: Long, force: Boolean = false) {
                energyHistory.checkpointRecent(now, force)?.let { sp.edit().putString("recentEnergy", it).apply() }
            }
            val auxPrefs = app.getSharedPreferences("energyAux", Context.MODE_PRIVATE)
            auxHistory.restore(auxPrefs.getString("history", null))
            restoreEnergy(energyHistory)
            var demo = false
            // the one rate from before the home plan becomes the home plan, if that has no price (also one from an older backup)
            fun adoptRate() {
                sp.getFloat("price", -1f).takeIf { it.isFinite() && it >= 0f }?.let { old ->
                    val r = ChargeRates.read(app)
                    if (!r.home.priced) ChargeRates.save(app, r.copy(home = r.home.withBase(old.toString().toDouble())))
                    sp.edit().remove("price").apply()
                }
                follow(ChargeRates.read(app).home)
            }
            adoptRate()
            val prefs = Prefs(app)
            fun capacity() = try { Battery.of(prefs.obdBattery).usableKwh } catch (e: Exception) { Battery.BIG.usableKwh }
            _trips.value = data.trips; _charges.value = data.charges
            val drives = linkedSetOf<Trip>()
            val sessions = linkedMapOf<Long, ChargeSession>()
            var clearing = false
            var dirty = false
            fun charge(c: ChargeSession, previous: ChargeSession? = null) {
                sessions[c.start] = c
                finished = c
                _charges.value = (listOf(c) + _charges.value.filter { it.start != previous?.start && it.start != c.start }).take(TripStore.MAX_CHARGES)
                dirty = true
            }
            val det = TripDetector(capacity()).apply {
                pricePerKwh = _price.value
                onPlugGone = { org.oceanlive.nova.ui.ChargeAsk.gone(it) }
                onTrip = { t ->
                    drives.add(t)
                    _trips.value = (listOf(t) + _trips.value.filterNot { it == t }).take(TripStore.MAX_TRIPS)
                    dirty = true
                }
                // (what goes on later goes on from the record as it is kept, with its place and price)
                fun keep(seen: ChargeSession, old: ChargeSession? = null) = charge(placed(seen, stayed).let { ChargeRates.read(app).recorded(it, org.oceanlive.nova.icc.OffPeakRunner.kept(app, it.start)) }.also { lastCharge = it }, old)
                onCharge = { keep(it) }
                onChargeGrown = { old, seen -> keep(seen, old) }
                lastCharge = data.charges.firstOrNull()
                // a record already in the history (written just before a crash) isn't reopened
                restoreOpen(TripStore.withoutFinished(savedOpen, data), System.currentTimeMillis())
            }
            resumed = det.live()?.takeIf { it.trip }?.since
            complete = wasRead
            loaded = true      // only now: the last drive, cut off when the car went to sleep, is back too (TripRoutes deletes routes without a trip)
            archiveRevision.value++
            var lastCheckpoint = SystemClock.elapsedRealtime()
            var hadOpen = det.live() != null
            var legacyOpen = data.open != null   // an older history file kept the open state inside: rewrite it once
            var placeAt = 0L                     // when to look again where the open charge is
            var readAt = SystemClock.elapsedRealtime() + CHECKPOINT_MS      // a history that couldn't be read: when to try again
            var retryAt = 0L                     // after a failed write (storage full): not before this
            while (true) {
                val fromBackup = restored.getAndSet(false)
                // the archive couldn't be read at the start: once more every minute, while the recording goes on
                val again = !complete && SystemClock.elapsedRealtime() >= readAt
                val merged = if (!fromBackup && !again || clearAsked || clearing) null else {
                    readAt = SystemClock.elapsedRealtime() + CHECKPOINT_MS
                    withContext(Dispatchers.IO) { runCatching { archive.migrate(file, openFile); archive.history() }.getOrNull() }.also {
                        if (it == null && fromBackup) EnergyBackup.status.value = "Could not reload the restored records. Restart Driftwood."
                    }
                }
                if (merged != null) {
                    _trips.value = (drives.toList() + merged.trips).distinct().sortedByDescending { it.start }
                    _charges.value = (sessions.values + merged.charges).distinctBy { it.start }.sortedByDescending { it.start }
                    det.lastCharge = _charges.value.firstOrNull()
                    // (after the trips are out: what TripRoutes sees then is all there is)
                    if (!complete) { complete = true; EnergyBackup.status.value = "" }
                    adoptRate()
                    _currencyCode.value = sp.getString("energyCurrency", null)
                    if (fromBackup && !demo) energyHistory = EnergyHistory().also(::restoreEnergy)
                    if (fromBackup) auxHistory.restore(auxPrefs.getString("history", null))
                    archiveRevision.value++
                }
                if (clearAsked) {
                    clearing = true
                    drives.clear()
                    sessions.clear()
                    edits.clear()
                    energyHistory = EnergyHistory()
                    sp.edit().remove("cruise").remove("recentEnergy").remove("energyParking").apply()
                    auxHistory = AuxHistory(Battery12VGuard.state.value.lastAt)
                    auxPrefs.edit().remove("history").apply()
                    EnergyBackup.clearing(app)
                    clearAsked = false; _trips.value = emptyList(); _charges.value = emptyList(); det.lastCharge = null; dirty = true }
                while (true) {
                    val update = edits.poll() ?: break
                    val old = sessions[update.start] ?: _charges.value.firstOrNull { it.start == update.start }
                        ?: runCatching { archive.charge(update.start) }.getOrNull() ?: continue
                    val edited = old.withEdit(update)     // it may have grown since the driver opened it
                    sessions[edited.start] = edited
                    _charges.value = _charges.value.map { if (it == old) edited else it }
                    if (det.lastCharge?.start == old.start) det.lastCharge = edited
                    dirty = true
                }
                // the cheap hours that apply next, if they changed (icc/OffPeak.kt); what the car does comes from the reading there is anyway
                runCatching { org.oceanlive.nova.icc.OffPeakRunner.look(app, BackgroundCar.chargeState(BackgroundCar::raw)) }
                follow(ChargeRates.read(app).home)      // another day, another month's price
                det.pricePerKwh = _price.value
                det.capacityKwh = capacity()     // the battery size may be chosen (or corrected) while this runs
                // what the driver said of the charge that runs, before the reading that may end it; of one that ended meanwhile, in the history
                var told = false
                val later = mutableListOf<Said>()
                while (true) {
                    val s = said.poll() ?: break
                    told = true
                    if (if (s.plug != null) det.plugSaid(s.plug, s.home, s.rate) else det.chargeSaid(s.start, s.home, s.rate)) continue
                    // (the part the driver saw may have become one with an earlier one, whose start it has now)
                    val old = (s.start ?: s.plug?.let(det::plugStart))?.let { _charges.value.saidOf(it) }
                    if (old == null) {
                        // said as the plug went in: the charge itself is only seen a moment later
                        if (s.plug != null && s.plug == det.pendingPlug) later += s
                        continue
                    }
                    val c = ChargeRates.read(app).said(old, s.home, s.rate, _price.value, org.oceanlive.nova.icc.OffPeakRunner.kept(app, old.start))
                    sessions[c.start] = c
                    _charges.value = _charges.value.map { if (it == old) c else it }
                    if (det.lastCharge?.start == old.start) det.lastCharge = c
                    dirty = true
                }
                said.addAll(later)
                val began = plug.see(BackgroundCar.signals()[CarKeys.CHARGING]?.let { it >= .5 }, SystemClock.elapsedRealtime()) && !org.oceanlive.nova.Demo.on.value
                val out = !org.oceanlive.nova.Demo.on.value && org.oceanlive.nova.icc.ChargeStartStop.unplugged(BackgroundCar.chargeState { BackgroundCar.raw(it, BackgroundCar.CABLE_MS) }) && (BackgroundCar.signals()[CarKeys.CHARGING] ?: 0.0) < .5
                val reading = runCatching { sample() }.getOrNull()?.let { if (out) it.cableOut() else it }
                if (reading != null) try { det.feed(reading) } catch (e: Exception) { }
                val now = SystemClock.elapsedRealtime()
                if (out) plug.out(now)
                if (out && reading != null) det.unplugged()
                det.matchPlug(now)
                val plugged = if (began) det.plugged(now) else null
                var live = det.live()
                // where it charges, until that is known: the map's Home may only be saved while it does
                if (live?.trip == false && det.chargeHome == null && now >= placeAt && !org.oceanlive.nova.Demo.on.value) {
                    placeAt = now + PLACE_MS
                    withContext(Dispatchers.IO) { ChargePlace.look(app, _trips.value.firstOrNull()?.end) }?.let { det.chargeFound(it); live = det.live() }
                }
                if (det.plugStarts() != starts) starts = det.plugStarts()
                _live.value = live
                if (live?.trip != true) resumed = null
                // the plug went in: the card comes up (ui/ChargeAsk.kt)
                plugged?.let { org.oceanlive.nova.ui.ChargeAsk.began(app, it) }
                val simulated = org.oceanlive.nova.Demo.on.value
                if (simulated != demo) {
                    if (!demo) saveRecent(now, force = true)
                    demo = simulated
                    energyHistory = EnergyHistory().also { if (!demo) restoreEnergy(it) }
                }
                if (reading != null) {
                    val adapter = Obd.state.value
                    val stale = adapter.status == ObdStatus.Live && reading.at - adapter.lastUpdate !in 0L..15000L
                    val sample = if (stale || demo) TripSample(reading.at, reading.mono) else reading
                    // Only consult the in-memory live feed if the trip source lacks pack power.
                    val fallback = if (!demo && sample.powerKw?.takeIf { it in -500.0..500.0 } == null)
                        runCatching { cachedPackKw() }.getOrNull() else null
                    // BackgroundCar.raw reads its age-checked cache without polling the bridge.
                    val rawSoc = if (live?.trip == true && sample.soc != null) BackgroundCar.raw(LiveCatalog.SOC_SHOWN) else null
                    energyHistory.record(sample, live, fallback, rawSoc)
                    if (!demo && org.oceanlive.nova.CarSource.current.value != org.oceanlive.nova.Source.DEMO) {
                        auxHistory.observe(sample.at, sample.gear, Battery12VGuard.state.value)
                        auxHistory.checkpoint()?.let { auxPrefs.edit().putString("history", it).apply() }
                    }
                    if (!demo) energyHistory.saveParking()?.let { sp.edit().putString("energyParking", it).apply() }
                    if (!demo) saveRecent(now)
                    if (!demo) energyHistory.checkpoint(now)?.let { sp.edit().putString("cruise", it).apply() }
                }
                val history = dirty || legacyOpen
                if (now >= retryAt && (history || told || (live != null && now - lastCheckpoint >= CHECKPOINT_MS) || (hadOpen && live == null))) {
                    val open = det.openToJson()
                    if (!demo && history) saveRecent(now, force = true)
                    val saved = withContext(Dispatchers.IO) {
                        // the finished record first, then the open state without it (a crash between, or a history that
                        // couldn't be written: no record lost)
                        runCatching {
                            if (history) archive.save(drives, sessions.values, clearing)
                            if (clearing) {
                                // Include any original kept aside after a partial migration.
                                for (old in listOf(file, EnergyArchive.recoveryFile(file))) {
                                    if (old.exists() && !old.delete()) return@runCatching false
                                }
                            }
                            TripStore.saveOpen(openFile, open)
                        }.getOrDefault(false)
                    }
                    if (saved) {
                        if (history) archiveRevision.value++
                        if (clearing) { complete = true; EnergyBackup.cleared(app) }
                        else if (history) EnergyBackup.changed()
                        drives.clear()
                        sessions.clear()
                        clearing = false
                        lastCheckpoint = now
                        hadOpen = live != null
                        dirty = false
                        legacyOpen = false
                    } else {
                        EnergyBackup.status.value = "History write failed. Retrying in one minute."
                        retryAt = now + CHECKPOINT_MS
                    }
                }
                if (!clearing && !demo) EnergyBackup.tick(app, now)
                if (live != null) hadOpen = true
                delay(POLL_MS)
            }
        }
    }

    // Updated only on the recorder thread alongside checkpoint writes.
    private val edits = java.util.concurrent.ConcurrentLinkedQueue<ChargeSession>()
    internal fun editCharge(session: ChargeSession) { edits.add(session) }

    private class Said(val start: Long?, val plug: Long?, val home: Boolean?, val rate: Double?)
    private val plug = PlugWatch()
    @Volatile private var starts: Map<Long, Long> = emptyMap()
    /** The finished charge that came of [plug], as it is in the history now. */
    internal fun finishedOf(plug: Long, charges: List<ChargeSession>): ChargeSession? = starts[plug]?.let { charges.saidOf(it) }
    private val said = java.util.concurrent.ConcurrentLinkedQueue<Said>()
    private const val PLACE_MS = 20_000L
    /** The driver says of the charge begun at [start] that it is at [home] or not, or what its kWh costs. */
    internal fun sayOfCharge(start: Long, home: Boolean? = null, rate: Double? = null) { said.add(Said(start, null, home, rate)) }
    /** The same of the charge that came, or comes, of [plug] (ui/ChargeAsk.kt). */
    internal fun sayOfPlug(plug: Long, home: Boolean? = null, rate: Double? = null) { said.add(Said(null, plug, home, rate)) }

    /** A charge that only shows as a fuller battery was where the car stands now, if it hasn't moved since ([stayed]). */
    private fun placed(c: ChargeSession, stayed: Boolean): ChargeSession =
        if (c.detail.home != null || !stayed) c else c.copy(detail = c.detail.copy(home = ChargePlace.look(app, _trips.value.firstOrNull()?.end)))
    @Volatile private var clearAsked = false

    /** Forgets every finished trip, charging session and recorded solar day (Settings, Trips); the one being recorded now carries on. */
    fun clearHistory(context: Context) {
        _trips.value = emptyList(); _charges.value = emptyList()
        TripRoutes.clearFinished(context)
        SolarHistory.clear(context)
        if (started) { clearAsked = true; return }   // the recorder's own loop writes the file (no race with a new trip)
        context.getSharedPreferences("energyAux", Context.MODE_PRIVATE).edit().remove("history").apply()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("cruise").remove("recentEnergy").remove("energyParking").apply()
        EnergyBackup.clearing(context)
        val f = File(context.applicationContext.filesDir, FILE)
        scope.launch(Dispatchers.IO) {
            EnergyArchive(context.applicationContext).closing { it.save(emptyList(), emptyList(), true) }
            f.delete()
            EnergyBackup.cleared(context)
        }
    }

    fun setCurrencyCode(code: String) {
        if (!::app.isInitialized || runCatching { java.util.Currency.getInstance(code).defaultFractionDigits }.getOrDefault(-1) < 0) return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("energyCurrency", code).apply()
        _currencyCode.value = code
    }

    /** What a kWh costs where nothing else says so: as the home plan has it today. */
    internal fun follow(home: Tariff) {
        val of = home to java.time.LocalDate.now()
        if (of != followed) { followed = of; _price.value = home.usual(of.second) }
    }
    @Volatile private var followed: Pair<Tariff, java.time.LocalDate>? = null
    /** One price for the home plan, where it has no hours; null: none. */
    fun setPricePerKwh(price: Double?) {
        val p = price?.takeIf { it.isFinite() && it >= 0 }
        if (!::app.isInitialized) { _price.value = p; return }
        val r = ChargeRates.read(app)
        if (r.home.prices.size > 1 && r.home.priced) return follow(r.home)      // (its prices are changed with its hours)
        ChargeRates.save(app, r.copy(home = when { p != null -> r.home.withBase(p); r.home.prices.size == 1 -> Tariff.simple(); else -> r.home }))
    }

    /** Reads the car from Hub (whichever source feeds it), filling gaps from the OBD adapter when it's live. */
    private fun sample(): TripSample {
        val obd = Obd.state.value
        return sampleOf(
            sig = Hub.signals.value,
            vehicle = Hub.state.value.vehicle,
            snap = if (obd.status == ObdStatus.Live) obd.snapshot else null,
            chargeRate = powerIsChargeRate(org.oceanlive.nova.CarSource.current.value, org.oceanlive.nova.CarFeed.from.value, Hub.signals.value),
            at = System.currentTimeMillis(),
            mono = SystemClock.elapsedRealtime(),
        ).let { sample ->
            val counters = EnergyCounterFeed.take(sample.mono)
            val charge = ChargeFeed.take(sample.mono)
            if (org.oceanlive.nova.Demo.on.value) sample
            else sample.copy(counters = counters, chargeReadings = charge,
                chargeStatus = BackgroundCar.raw(LiveCatalog.CHARGE_STATE)?.trim()?.toDoubleOrNull()
                    ?.takeIf { it in 0.0..5.0 && it % 1 == 0.0 }?.toInt())
        }
    }

    /**
     * Pure: whether Hub's POWER_KW is the charge rate the ICC's own data logs while plugged in (latched until the next
     * line, icc/HeadUnit.kt), not the pack's power: always with the car's own data alone; in the "Both" mode unless the
     * merge took it from the OBD adapter (CarFeed.kt), which reads the pack's real power. Never when [sig] marks it as the
     * pack's own ([CarKeys.POWER_IS_PACK]: read through the bridge, icc/BackgroundCar.kt).
     */
    fun powerIsChargeRate(source: org.oceanlive.nova.Source, from: Map<String, org.oceanlive.nova.FieldSource>, sig: Map<String, Double> = emptyMap()): Boolean = when {
        sig[CarKeys.POWER_IS_PACK] == 1.0 -> false
        source == org.oceanlive.nova.Source.HEAD_UNIT -> true
        source == org.oceanlive.nova.Source.HEAD_UNIT_OBD -> from[CarKeys.POWER_KW] != org.oceanlive.nova.FieldSource.OBD
        else -> false
    }

    /** Pure: one sample from Hub's readings ([sig], [vehicle]) and a live adapter's [snap]. [chargeRate]: see [powerIsChargeRate]. */
    fun sampleOf(sig: Map<String, Double>, vehicle: org.oceanlive.nova.link.Vehicle?, snap: org.oceanlive.nova.obd.Snapshot?, chargeRate: Boolean, at: Long, mono: Long): TripSample =
        TripSample(
            at = at,
            mono = mono,
            gear = vehicle?.gear?.takeIf { it != Gear.UNKNOWN },
            speedKmh = snap?.speedKmh ?: vehicle?.speedKmh,   // a live adapter first: Hub's speed is never null, and may be a stale 0
            powerKw = (if (chargeRate) null else sig[CarKeys.POWER_KW]) ?: snap?.powerKw,
            chargeRateKw = if (chargeRate && snap == null) sig[CarKeys.POWER_KW] else null,
            odometerKm = sig[CarKeys.ODOMETER_KM] ?: snap?.odometerKm,
            soc = sig[CarKeys.SOC] ?: snap?.soc,
            charging = sig[CarKeys.CHARGING]?.let { it >= 0.5 },
            driveState = sig[CarKeys.DRIVE_STATE]?.roundToInt(),
            outsideC = sig[CarKeys.OUTSIDE_C],
            chargerKwh = sig[CarKeys.CHARGER_KWH],
        )
}

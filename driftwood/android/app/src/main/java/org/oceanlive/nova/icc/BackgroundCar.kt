package org.oceanlive.nova.icc

import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.TripDetector
import org.oceanlive.nova.link.Gear
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The one reader of the car in the background: the battery %, range, power and charging that trips, the charging history
 * and Navigate need while no page is open, through the vehicle-data bridge and with nothing plugged in. HeadUnit hands
 * [signals] on with its own readings.
 *
 * One request of at most 16 readings ([NAMES]) every 5 s while driving or charging, every 30 s while parked (every 4 s whether it is plugged in), none while the
 * car is asleep, in Demo or without the bridge. While a page polls the same things (LiveCarData), its values are taken
 * instead of asking twice.
 *
 * Whatever else needs the car in the background, or a few more readings while its page is shown, joins with [also] and is
 * read on this thread; nobody starts a reader of its own. Read only: nothing is ever sent from here.
 */
object BackgroundCar {
    /** Whether the readings were compared with the car on the road (docs/vhal-confirmed.md); until then the trips say so (OwnerPreview.tellsGuess). */
    const val CONFIRMED = false

    /** What the car is doing, as far as the reading goes. */
    enum class Doing { DRIVING, CHARGING, PARKED, ASLEEP }

    const val BUSY_MS = 5_000L
    const val PARKED_MS = 30_000L
    /** A reading older than this isn't the car's any more. */
    const val STALE_MS = 60_000L
    /** The power while driving or charging: a gap longer than two missed looks is a gap, not the last power held on. */
    const val POWER_STALE_MS = 3 * BUSY_MS
    /** The charge cable goes in after the driver got out: a screen that went dark counts as asleep only after this. */
    const val DARK_MS = 5 * 60_000L
    /** How often the car's doing is looked at (nothing is read for it), and how long a bridge that isn't there is left alone. */
    const val TICK_MS = 2_000L
    const val ABSENT_MS = 5_000L

    /** The four tire lamps, in the order front left, front right, rear left, rear right. */
    val TIRE_LAMPS = listOf("FISKER_BUS1_ESP_TPMS_WARNLAMPFL", "FISKER_BUS1_ESP_TPMS_WARNLAMPFR", "FISKER_BUS1_ESP_TPMS_WARNLAMPRL", "FISKER_BUS1_ESP_TPMS_WARNLAMPRR")

    /** What changes while driving or charging. */
    private val QUICK = listOf(LiveCatalog.CHARGE_KW, LiveCatalog.SOC_SHOWN, LiveCatalog.RANGE, LiveCatalog.RANGE_VALID, LiveCatalog.CHARGE_STATE,
        LiveCatalog.CABLE, ChargeStartStop.CONNECT_LAMP, LiveCatalog.CHARGE_ADDED, LiveCatalog.TIME_TO_LIMIT, LiveCatalog.CHARGE_LIMIT)
    /** What changes slowly: every half minute is enough. */
    private val SLOW = listOf(LiveCatalog.OUTSIDE, LiveCatalog.OUTSIDE_VALID) + TIRE_LAMPS
    /** What says that the plug went in: soon, also in Park, as the driver is asked about that charge (ui/ChargeAsk.kt). */
    private val PLUG = listOf(LiveCatalog.CHARGE_KW, LiveCatalog.CHARGE_STATE, LiveCatalog.CABLE, ChargeStartStop.CONNECT_LAMP)
    const val PLUG_MS = 4_000L
    /** So new the cable's reading has to be to outweigh another one that says it charges. */
    const val CABLE_MS = 10_000L
    /** One request (VhalBridge.MAX_BATCH). */
    val NAMES: List<String> = QUICK + SLOW

    /** Pure: how often [name] is read while the car is [doing] that; null: not at all. [dark]: the screen is, so nobody is there to be asked. */
    fun everyMs(name: String, doing: Doing, dark: Boolean = false): Long? = when (doing) {
        Doing.DRIVING, Doing.CHARGING -> if (name in SLOW) PARKED_MS else BUSY_MS
        Doing.PARKED -> if (name in PLUG && !dark) PLUG_MS else PARKED_MS
        Doing.ASLEEP -> null
    }

    /**
     * Pure: what the car does. Out of Park or rolling is driving, whatever else is said. A dark screen is a car nobody
     * sits in: asleep, once it has been dark for a while ([darkMs], null: it is on) and nothing charges.
     */
    fun doingOf(gear: Gear?, speedKmh: Double?, charging: Boolean, darkMs: Long?): Doing = when {
        driven(gear, speedKmh) -> Doing.DRIVING
        charging -> Doing.CHARGING
        darkMs != null && darkMs >= DARK_MS -> Doing.ASLEEP
        else -> Doing.PARKED
    }

    private fun driven(gear: Gear?, speedKmh: Double?) = gear == Gear.D || gear == Gear.R || gear == Gear.N || (speedKmh ?: 0.0) > TripDetector.MOVING_KMH

    /**
     * Pure: whether the car charges: power flows in, with the cable known to be in. Never while driven (braking gives
     * power back too). Null: not known, also when power flows in and no cable is seen.
     */
    fun chargingOf(driven: Boolean, s: ChargeStartStop.State): Boolean? = when {
        s.powerKw == null -> null
        driven || !ChargeStartStop.charging(s) -> false
        ChargeStartStop.pluggedIn(s) -> true
        else -> null
    }

    /**
     * Pure: the readings by the names the rest of Driftwood knows (CarKeys), from the raw texts ([at]; null: not read, or
     * too old). Only what is there and makes sense: nothing stands for a reading that is missing.
     */
    fun signalsOf(driven: Boolean, at: (String) -> String?): Map<String, Double> {
        fun num(name: String) = LiveCatalog.convert(LiveCatalog.byProp.getValue(name), at(name)).number
        val out = HashMap<String, Double>()
        num(LiveCatalog.SOC_SHOWN)?.let { out[CarKeys.SOC] = it }
        if (num(LiveCatalog.RANGE_VALID) == 1.0) num(LiveCatalog.RANGE)?.let { out[CarKeys.RANGE_KM] = it; out[CarKeys.RANGE_ESTIMATED] = 0.0 }
        if (num(LiveCatalog.OUTSIDE_VALID) == 1.0) num(LiveCatalog.OUTSIDE)?.let { out[CarKeys.OUTSIDE_C] = it }
        val s = chargeState(at)
        s.powerKw?.let { out[CarKeys.POWER_KW] = it; out[CarKeys.POWER_IS_PACK] = 1.0 }
        chargingOf(driven, s)?.let { out[CarKeys.CHARGING] = if (it) 1.0 else 0.0 }
        num(LiveCatalog.CHARGE_ADDED)?.let { out[CarKeys.CHARGER_KWH] = it }
        return out
    }

    /** More than any Ocean's battery takes or gives, in kW: such a reading isn't one. */
    private const val MOST_KW = 500.0

    /** Pure: the charging readings as ChargeStartStop has them. */
    fun chargeState(at: (String) -> String?): ChargeStartStop.State {
        fun num(name: String) = at(name)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
        fun code(name: String) = num(name)?.takeIf { it == Math.floor(it) && kotlin.math.abs(it) < 1e6 }?.toInt()
        return ChargeStartStop.State(num(ChargeStartStop.POWER)?.takeIf { kotlin.math.abs(it) <= MOST_KW }, code(ChargeStartStop.CABLE), code(ChargeStartStop.STATUS),
            lamp = null, connectLamp = code(ChargeStartStop.CONNECT_LAMP))
    }

    /** One raw answer of the car, and when it was asked for. */
    class Read(val raw: String, val at: Long)
    /** Gear and speed as the head unit has them now (null: it has none). */
    class Moving(val gear: Gear?, val speedKmh: Double?)

    /** Somebody who reads along ([also]). */
    private class Joined(val names: List<String>, val every: (Doing, Long) -> Long?, val got: (Map<String, String>) -> Unit) { var askedAt = NEVER }

    /** The reading, with its clock, the bridge and the car behind plain functions (tests). */
    internal class Reader(
        private val readBatch: (List<VhalProps.Prop>) -> List<VhalBridge.Result>,
        private val available: () -> Boolean,
        private val moving: () -> Moving?,
        private val screenOn: () -> Boolean,
        private val demo: () -> Boolean,
        /** A page's own value of a reading and its age, while one is polling (LiveCarData); null: none. */
        private val page: (String) -> Pair<String, Long>?,
        private val now: () -> Long,
    ) {
        private val lock = Any()
        private val reads = HashMap<String, Read>()
        private val askedAt = HashMap<String, Long>()
        private val joined = ArrayList<Joined>()
        private var darkSince: Long? = null
        private var doingSince = NEVER

        @Volatile var doing = Doing.PARKED
            private set

        /** One look: reads what is due and returns how long until the next one. */
        fun look(): Long {
            val t = now()
            if (demo()) { forget(); return ABSENT_MS }
            val m = moving()
            val dark = if (screenOn()) { darkSince = null; null } else t - (darkSince ?: t.also { darkSince = it })
            val driven = driven(m?.gear, m?.speedKmh)
            val d = doingOf(m?.gear, m?.speedKmh, chargingOf(driven, chargeState(::raw)) == true, dark)
            // (all of it together from then on, and at once)
            if (d != doing || doingSince == NEVER) { doing = d; doingSince = t; synchronized(lock) { askedAt.clear() } }
            if (d == Doing.ASLEEP) return ABSENT_MS                       // not even whether the bridge is there
            val others = synchronized(lock) { joined.toList() }.filter { j -> j.every(d, t - doingSince)?.let { t - j.askedAt >= it } == true }
            val own = due(d, t)
            if (own.isEmpty() && others.isEmpty()) return wait(d, t)
            if (!available()) return ABSENT_MS
            if (own.isNotEmpty()) {
                val got = read(own)
                synchronized(lock) { for (n in own) { askedAt[n] = t; got[n]?.let { reads[n] = Read(it, t) } } }
            }
            for (j in others) {
                j.askedAt = t
                val got = HashMap<String, String>()
                for (chunk in j.names.chunked(VhalBridge.MAX_BATCH)) got += read(chunk)
                runCatching { j.got(got) }
            }
            return wait(d, now())
        }

        /** The answers by name; a reading without one isn't in it. */
        private fun read(names: List<String>): Map<String, String> {
            val props = names.mapNotNull { VhalProps.byName[it] }
            if (props.isEmpty()) return emptyMap()
            val res = readBatch(props)
            return props.withIndex().mapNotNull { (i, p) -> (res.getOrNull(i) as? VhalBridge.Result.Ok)?.value?.let { p.name to it } }.toMap()
        }

        /** Which of [NAMES] have to be asked for: what an open page reads anyway is taken from it. */
        private fun due(doing: Doing, t: Long): List<String> {
            for (n in NAMES) page(n)?.let { (raw, age) ->
                if (age in 0..STALE_MS) synchronized(lock) {
                    if (t - age > (reads[n]?.at ?: NEVER)) reads[n] = Read(raw, t - age)
                    askedAt[n] = t
                }
            }
            return synchronized(lock) { NAMES.filter { n -> everyMs(n, doing, darkSince != null)?.let { t - (askedAt[n] ?: NEVER) >= it - SLACK_MS } == true } }
        }

        private fun wait(doing: Doing, t: Long): Long {
            val (own, others) = synchronized(lock) { NAMES.mapNotNull { n -> everyMs(n, doing, darkSince != null)?.let { (askedAt[n] ?: t) + it - t } } to joined.toList() }
            val theirs = others.mapNotNull { j -> j.every(doing, t - doingSince)?.let { (if (j.askedAt == NEVER) t else j.askedAt) + it - t } }
            return (own + theirs).minOrNull()?.coerceIn(MIN_WAIT_MS, TICK_MS) ?: TICK_MS
        }

        /** [name] as the car last said it, while that counts. */
        fun raw(name: String, newer: Long = Long.MAX_VALUE): String? {
            val t = now()
            val r = synchronized(lock) { reads[name] } ?: return null
            val most = if (name == LiveCatalog.CHARGE_KW && (doing == Doing.DRIVING || doing == Doing.CHARGING)) POWER_STALE_MS else STALE_MS
            return r.raw.takeIf { t - r.at in 0..minOf(most, newer) }
        }

        fun signals(): Map<String, Double> = if (synchronized(lock) { reads.isEmpty() }) emptyMap() else
            moving().let { driven(it?.gear, it?.speedKmh) }.let { driven ->
                // power flows in, and only an older look at the cable says that it is out: not known then
                signalsOf(driven, ::raw).let { s -> if (!driven && s[CarKeys.CHARGING] == 0.0 && (s[CarKeys.POWER_KW] ?: 0.0) > TripDetector.CHARGE_KW && raw(ChargeStartStop.CABLE, CABLE_MS) == null) s - CarKeys.CHARGING else s }
            }

        fun forget() = synchronized(lock) { reads.clear(); askedAt.clear(); darkSince = null; doing = Doing.PARKED; doingSince = NEVER }

        fun also(names: List<String>, every: (Doing, Long) -> Long?, got: (Map<String, String>) -> Unit): AutoCloseable {
            val j = Joined(names.filter { it in VhalProps.byName }, every, got)
            synchronized(lock) { joined += j }
            val closed = AtomicBoolean(false)
            return AutoCloseable { if (closed.compareAndSet(false, true)) synchronized(lock) { joined -= j } }
        }
    }

    private const val NEVER = Long.MIN_VALUE / 2
    private const val MIN_WAIT_MS = 100L
    /** A look comes a moment early now and then: that is still its turn. */
    private const val SLACK_MS = 200L

    @Volatile private var app: android.content.Context? = null
    private val screen by lazy { app?.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager }

    private val reader = Reader(
        readBatch = { VhalBridge.readBatch(it) },
        available = { VhalBridge.available() },
        moving = {
            val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
            v?.takeIf { at != null && android.os.SystemClock.elapsedRealtime() - at in 0..org.oceanlive.nova.CarFeed.HEAD_UNIT_LOST_MS }?.let { Moving(it.gear, it.speedKmh) }
        },
        screenOn = { runCatching { screen?.isInteractive }.getOrNull() != false },
        demo = { org.oceanlive.nova.Demo.on.value },
        page = { n -> LiveCarData.latest(n)?.let { it.raw to LiveCarData.ageMs(it) } },
        now = { android.os.SystemClock.elapsedRealtime() },
    )

    private val wake = Semaphore(0)
    @Volatile private var thread: Thread? = null

    /** With the head unit's own readings (HeadUnit), in the builds that have it. */
    @Synchronized fun start(context: android.content.Context) {
        if (thread != null) return
        app = context.applicationContext
        thread = kotlin.concurrent.thread(name = "background-car", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val ms = runCatching { reader.look() }.getOrElse { if (it is InterruptedException) throw it else ABSENT_MS }
                    if (wake.tryAcquire(ms, TimeUnit.MILLISECONDS)) wake.drainPermits()
                }
            } catch (_: InterruptedException) {
            } finally { reader.forget() }
        }
    }

    @Synchronized fun stop() { thread?.interrupt(); thread = null }

    /** What it knows now, by CarKeys' names; empty without the bridge, in Demo, asleep, and in the builds without it. */
    fun signals(): Map<String, Double> = if (thread == null) emptyMap() else reader.signals()

    /** One of [NAMES] as the car last said it; null: not read, or too long ago. */
    fun raw(name: String): String? = if (thread == null) null else reader.raw(name)
    /** The same, no older than [newer] ms. */
    fun raw(name: String, newer: Long): String? = if (thread == null) null else reader.raw(name, newer)

    /** Whether the car can be asked now: the reader runs, not in Demo, and the bridge answers. Blocks a moment: off the main thread. */
    fun canAsk(): Boolean = thread != null && !org.oceanlive.nova.Demo.on.value && VhalBridge.available()

    /** What the car is doing; null while nothing reads. */
    val doing: Doing? get() = if (thread == null) null else reader.doing

    /**
     * Reads [names] (VhalProps names) as well, until the handle is closed: [every] says how often, from what the car is
     * doing and for how long it has (ms); null: not now. [got] has the answers by name on the reader's own thread, without
     * those that weren't read. Nothing comes while the car is asleep, in Demo or without the bridge: what is kept from
     * [got] has to get old by itself.
     */
    fun also(names: List<String>, every: (Doing, Long) -> Long?, got: (Map<String, String>) -> Unit): AutoCloseable =
        reader.also(names, every, got).also { wake.release() }
}

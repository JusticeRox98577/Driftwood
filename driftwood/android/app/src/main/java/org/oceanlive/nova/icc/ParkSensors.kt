package org.oceanlive.nova.icc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.link.Gear
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The car's 16 ultrasonic parking sensors, for the arcs around the car at the top of the Stock look
 * (ui/StockReadings.kt, rememberParkSensors). Read only: FISKER_BUS2_ADAS_USS_* are in the reviewed read-only tier.
 *
 * A picture, not a warning: the car's own chimes stay the warning. So an old arc is worse than none: they are gone the
 * moment a read fails, once the last one is [FRESH_MS] old (a slow bridge too, see [Engine.tick]), above [MAX_KMH], and
 * whenever the gear or the speed isn't known.
 *
 * What the values mean is known from cars with a Pulse (bb/PulseCan.kt: 0 off, 1..8 the zone with 1 the nearest, 9
 * clear, 15 fault), not yet seen on this car through the head unit: anything that isn't a zone draws nothing. They were not
 * compared with the car's own chimes yet ([CONFIRMED]); the line over them that said so is gone (the owner, 2027-01-01).
 */
object ParkSensors {
    /** Whether the arcs were seen to agree with the car's own chimes at walking pace (docs/vhal-confirmed.md): a near one drawn far is worse than none. */
    const val CONFIRMED = false

    enum class Side { FRONT, BACK, LEFT, RIGHT }

    /** [index]: front and back from the left to the right, the sides from the front to the back. */
    enum class Sensor(val side: Side, val index: Int) {
        F0(Side.FRONT, 0), F1(Side.FRONT, 1), F2(Side.FRONT, 2), F3(Side.FRONT, 3),
        B0(Side.BACK, 0), B1(Side.BACK, 1), B2(Side.BACK, 2), B3(Side.BACK, 3),
        L0(Side.LEFT, 0), L1(Side.LEFT, 1), L2(Side.LEFT, 2), L3(Side.LEFT, 3),
        R0(Side.RIGHT, 0), R1(Side.RIGHT, 1), R2(Side.RIGHT, 2), R3(Side.RIGHT, 3);

        val prop: String get() = "FISKER_BUS2_ADAS_USS_$name"
        /** How many zones it tells apart. */
        val zones: Int get() = if (side == Side.BACK) 8 else 4
    }

    /** The rings drawn round the car. */
    const val RINGS = 4
    /** The arcs show below this speed only. */
    const val MAX_KMH = 15.0
    /** Often enough for walking pace, and seldom enough that the car's buttons, which share the bridge's 20 requests a second, aren't kept waiting. */
    const val MOVING_MS = 400L
    const val PARKED_MS = 2_000L
    /** In Park, while something is in sight: sooner than [FRESH_MS], so that a standing car's arcs don't blink. */
    const val PARKED_SEEN_MS = 800L
    const val FRESH_MS = 1_000L

    /** Pure: the zone [raw] says for [s] (1 the nearest), or null: off, clear, a fault, not read, or a value not known. */
    fun zone(s: Sensor, raw: Int?): Int? = raw?.takeIf { it in 1..s.zones }

    /** Pure: the nearest ring lit for [zone] of [s], 1..[RINGS] (the farther ones are lit with it). */
    fun ring(s: Sensor, zone: Int): Int = if (s.zones == RINGS) zone else (zone + 1) / 2

    /** Pure: how long between two reads, or null: not read now. [kmh] null: the speed isn't known. */
    fun pollMs(gear: Gear?, kmh: Double?, seen: Boolean, demo: Boolean): Long? = when {
        demo -> null
        gear == Gear.P -> if (seen) PARKED_SEEN_MS else PARKED_MS
        gear != Gear.D && gear != Gear.N && gear != Gear.R -> null
        kmh == null || kmh.isNaN() || kotlin.math.abs(kmh) >= MAX_KMH -> null
        else -> MOVING_MS
    }

    /** Pure: the zones of one read ([raw]: a value per [Sensor], [Int.MIN_VALUE] not read), only those with something in them. */
    fun zones(raw: IntArray): Map<Sensor, Int> {
        var out: MutableMap<Sensor, Int>? = null            // most reads see nothing: no map made for them
        for (s in ALL) zone(s, raw.getOrNull(s.ordinal))?.let { z -> (out ?: java.util.EnumMap<Sensor, Int>(Sensor::class.java).also { out = it })[s] = z }
        return out ?: emptyMap()
    }
    private val ALL = Sensor.entries.toTypedArray()

    /** What the car does now: its gear and its speed (null: not known). */
    data class Motion(val gear: Gear?, val kmh: Double?)

    /** The reading, with its car, clock and threads replaceable (tests). */
    internal class Engine(
        private val motion: () -> Motion,
        private val demo: () -> Boolean,
        /** Reads all 16 into the array; false: nothing was read. Blocks. */
        private val read: (IntArray) -> Boolean,
        private val now: () -> Long,
        /** Runs a read, away from the thread that calls [tick]; false: it wasn't taken (the last watcher has just left). */
        private val launch: (Runnable) -> Boolean,
    ) {
        private val _zones = MutableStateFlow<Map<Sensor, Int>>(emptyMap())
        val zones: StateFlow<Map<Sensor, Int>> = _zones.asStateFlow()
        private val lock = Any()
        private val raw = IntArray(Sensor.entries.size)
        private var reading = false
        private var askedAt = Long.MIN_VALUE / 2
        private var goodAt = Long.MIN_VALUE / 2
        /** Off: nobody watches, and a read still on its way no longer counts. */
        private var on = false

        fun start() = synchronized(lock) { on = true; askedAt = Long.MIN_VALUE / 2 }
        fun stop() = synchronized(lock) { on = false; _zones.value = emptyMap() }

        private fun every(): Long? = motion().let { pollMs(it.gear, it.kmh, _zones.value.isNotEmpty(), demo()) }

        /**
         * One look, on its own thread so that a read held up by a slow bridge can't keep old arcs on the screen: takes
         * them away when they are too old, and asks for the next read when it is time. Returns when to look again.
         */
        fun tick(): Long {
            val every = every()
            synchronized(lock) {
                val t = now()
                if (every == null || t - goodAt > FRESH_MS) _zones.value = emptyMap()
                if (every != null && on && !reading && t - askedAt >= every) {
                    reading = true; askedAt = t
                    // one that never runs may not stand in the way of all that come after it
                    if (!launch(Runnable { readOnce(t) })) reading = false
                }
            }
            return if (every == MOVING_MS || _zones.value.isNotEmpty()) LOOK_MS else IDLE_MS
        }

        private fun readOnce(asked: Long) {
            val ok = runCatching { read(raw) }.getOrDefault(false)
            val still = runCatching { every() != null }.getOrDefault(false)     // it may have taken a while: still slow enough?
            synchronized(lock) {
                reading = false
                val good = ok && on && still && now() - asked <= FRESH_MS
                if (good) goodAt = asked
                _zones.value = if (good) zones(raw) else emptyMap()
            }
        }
    }

    /** How often it is looked whether an arc got too old, or the next read is due. */
    private const val LOOK_MS = 200L
    /** How often the gear and the speed are looked at while nothing is read (both are kept by the head unit's own poll). */
    private const val IDLE_MS = 500L

    /** The gear and the speed the head unit already reads (CarFeed, BridgeGear): the car itself is not asked again. */
    private fun carMotion(): Motion {
        val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
        val hu = v?.takeIf { at != null && android.os.SystemClock.elapsedRealtime() - at in 0..VhalBridge.GEAR_FRESH_MS }
        val esp = BridgeGear.fresh()
        val espKmh = esp?.speedKmh?.takeIf { esp.speedValid == GatedWrites.VALID }
        val gear = hu?.gear?.takeIf { it != Gear.UNKNOWN } ?: HeadUnit.bridgeGear(esp)?.takeIf { it != Gear.UNKNOWN }
        // both know a speed: the higher one counts
        return Motion(gear, listOfNotNull(hu?.speedCentiKmh?.let { it / 100.0 }, espKmh?.let { kotlin.math.abs(it) }).maxOrNull())
    }

    /** The 16 as one checked request, used again for every read; null: not all of them are in the readable list. */
    private val batch: VhalBridge.Batch? by lazy {
        Sensor.entries.mapNotNull { VhalProps.byName[it.prop] }.takeIf { it.size == Sensor.entries.size }?.let { VhalBridge.prepareBatch(it) }
    }
    private val replies = arrayOfNulls<String>(Sensor.entries.size)
    private fun readCar(out: IntArray): Boolean = batch?.let { VhalBridge.readBatchInto(it, replies, out) > 0 } ?: false

    @Volatile private var reader: ExecutorService? = null
    private val engine = Engine(::carMotion, { org.oceanlive.nova.Demo.on.value }, ::readCar, { android.os.SystemClock.elapsedRealtime() },
        { r -> runCatching { reader?.execute(r) != null }.getOrDefault(false) })

    /** What the sensors see now: a zone (1 the nearest) for each one with something near it; empty: draw nothing. */
    val zones: StateFlow<Map<Sensor, Int>> get() = previewZones ?: engine.zones
    @Volatile private var previewZones: StateFlow<Map<Sensor, Int>>? = null

    private val lock = Any()
    private var watchers = 0
    private var timer: ScheduledExecutorService? = null

    /** One more place that shows them; close the handle to let go. Nothing is read while nobody watches. */
    fun subscribe(): AutoCloseable {
        synchronized(lock) {
            if (++watchers == 1) {
                engine.start()
                reader = Executors.newSingleThreadExecutor { r -> Thread(r, "park-sensors-read").apply { isDaemon = true } }
                timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "park-sensors").apply { isDaemon = true } }
                    .also { look(it, 0) }
            }
        }
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) release() }
    }

    private fun look(t: ScheduledExecutorService, inMs: Long) {
        // a timer that was just shut down takes no more work
        runCatching { t.schedule({ look(t, runCatching { engine.tick() }.getOrDefault(IDLE_MS)) }, inMs, TimeUnit.MILLISECONDS) }
    }

    private fun release() = synchronized(lock) {
        if (--watchers > 0) return
        timer?.shutdownNow(); timer = null
        reader?.shutdown(); reader = null
        engine.stop()
    }

    /** Tests and previews: shows [z] whatever the car says (null: the car again). */
    internal fun setForPreview(z: Map<Sensor, Int>?) {
        previewZones = z?.let { MutableStateFlow(it) }
    }
    internal val previewing: Boolean get() = previewZones != null
}

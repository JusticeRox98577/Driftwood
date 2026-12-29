package org.oceanlive.nova.icc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the Stock look's climate page shows, read from the car (StockClimate hands it out): read only, off the main
 * thread, in batches of one connection each, and only while somebody watches. The page's own readings and the seats
 * every [TICK_MS], the vents and the rear lock every second round, the airbag mark every [AIRBAG_MS].
 *
 * Only a value that was read lately counts: after [STALE_MS] ([AIRBAG_STALE_MS]) without a new one it is null again,
 * and an answer that isn't one of the car's known codes is null at once. Unknown looks unknown.
 */
internal class StockClimateReader(
    private val readBatch: (List<VhalProps.Prop>) -> List<VhalBridge.Result>,
    private val now: () -> Long,
    /** Starts the loop on a thread of its own. */
    private val launch: (Runnable) -> Unit,
    /** Waits so long, or until [soon] wakes it. */
    private val sleep: (Long) -> Unit,
    /** Hears what each request brought, by name (null: nothing for that one): which of the controls the car has (StockClimate.CarHas). */
    private val heard: (Map<String, String?>) -> Unit = {},
) {
    private class Read(val raw: String, val at: Long)

    private val _readings = MutableStateFlow(StockClimate.Readings())
    val readings: StateFlow<StockClimate.Readings> = _readings.asStateFlow()
    private val _airbag = MutableStateFlow<Boolean?>(null)
    val airbag: StateFlow<Boolean?> = _airbag.asStateFlow()

    private val lock = Any()
    private val raw = HashMap<String, Read>()
    private var pages = 0
    private var marks = 0
    private var running = false
    /** Counts the loops started: an older one that ends late never says "stopped" for a newer one. */
    private var gen = 0
    private var round = 0L
    private var pageAt = NEVER
    private var markAt = NEVER

    val isRunning: Boolean get() = synchronized(lock) { running }

    /** One more climate page watching. */
    fun page(): AutoCloseable = watch({ pages++; pageAt = NEVER; round = 0 }) { pages-- }
    /** One more airbag mark watching. */
    fun mark(): AutoCloseable = watch({ marks++ }) { marks-- }

    private fun watch(more: () -> Unit, less: () -> Unit): AutoCloseable {
        val start = synchronized(lock) {
            more()
            publish()                                         // what is too old by now goes before it is shown again
            if (running) null else { running = true; ++gen }
        }
        if (start != null) launch(Runnable { loop(start) })
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) synchronized(lock) {
                less()
                // nobody looks after its age any more: gone, not kept
                if (marks == 0) { raw.remove(AIRBAG); _airbag.value = null; markAt = NEVER }
            }
        }
    }

    /** The next look at the page's readings is due now ([sleep] is woken by the caller). */
    fun soon() = synchronized(lock) { pageAt = NEVER; round = 0 }

    private fun loop(mine: Int) {
        try {
            while (true) {
                // "nobody watches" and "stopped" in one step: a page that comes in between starts a new loop
                synchronized(lock) {
                    if (mine != gen) return
                    if (pages == 0 && marks == 0) { running = false; return }
                }
                sleep(runCatching { look() }.getOrDefault(TICK_MS))
            }
        } finally {
            synchronized(lock) { if (mine == gen) running = false }
        }
    }

    /** While nobody watches nothing looks after the readings' age: called before they are shown again. */
    fun forgetOld() = synchronized(lock) { if (!running) publish() }

    /** One look: reads what is due, forgets what is old, and returns how long until the next one. */
    fun look(): Long {
        val batches = ArrayList<List<String>>(3)
        synchronized(lock) {
            val t = now()
            if (pages > 0 && t - pageAt >= TICK_MS) {
                pageAt = t
                batches += FAST
                if (round++ % 2 == 0L) batches += SLOW
            }
            if (marks > 0 && t - markAt >= AIRBAG_MS) { markAt = t; batches += AIRBAG_ONLY }
        }
        for (names in batches) {
            val props = names.mapNotNull { VhalProps.byName[it] }
            val at = now()                                    // from the asking on: the answer may be slow
            val res = if (props.size == names.size) readBatch(props) else emptyList()
            val got = names.withIndex().associate { (i, n) -> n to (res.getOrNull(i) as? VhalBridge.Result.Ok)?.value }
            heard(got)
            synchronized(lock) {
                for ((n, v) in got) if (v != null) raw[n] = Read(v, at)
                publish()
            }
        }
        return synchronized(lock) {
            publish()
            val t = now()
            minOf(if (pages > 0) pageAt + TICK_MS - t else TICK_MS, if (marks > 0) markAt + AIRBAG_MS - t else TICK_MS)
                .coerceIn(MIN_WAIT_MS, TICK_MS)               // looked at every TICK_MS at least, for what gets old
        }
    }

    private fun publish() {
        val t = now()
        raw.entries.removeAll { (n, r) -> t - r.at !in 0..(if (n == AIRBAG) AIRBAG_STALE_MS else STALE_MS) }
        _readings.value = decode { raw[it]?.raw }
        _airbag.value = airbagOf(raw[AIRBAG]?.raw)
    }

    companion object {
        const val TICK_MS = 2_000L
        const val STALE_MS = 10_000L
        const val AIRBAG_MS = 10_000L
        const val AIRBAG_STALE_MS = 25_000L
        private const val MIN_WAIT_MS = 100L
        private const val NEVER = Long.MIN_VALUE / 2

        private fun of(c: ClimateControl.Control) = LiveCatalog.CLIMATE_STATUS.getValue(c)
        private val POWER = ClimateControl.StockControl.POWER.status
        private val SYNC = ClimateControl.StockControl.SYNC.status
        private val DRIVER_SEAT = of(ClimateControl.Control.DRIVER_SEAT_HEAT)
        private val PASSENGER_SEAT = of(ClimateControl.Control.PASSENGER_SEAT_HEAT)
        private val REAR_LEFT = ClimateControl.StockControl.REAR_LEFT_SEAT.status
        private val REAR_RIGHT = ClimateControl.StockControl.REAR_RIGHT_SEAT.status
        private val REAR_LOCK = ClimateControl.StockControl.REAR_LOCK.status
        const val AIRBAG = "FISKER_BUS1_ACU_PASS_AIRBAG_LED"

        /** The page's readings and the seats: one batch (VhalBridge.MAX_BATCH). */
        val FAST: List<String> = listOf(POWER, SYNC, of(ClimateControl.Control.AC), of(ClimateControl.Control.AUTO),
            of(ClimateControl.Control.RECIRC), of(ClimateControl.Control.FRONT_DEFROST), of(ClimateControl.Control.REAR_DEFROST),
            of(ClimateControl.Control.WHEEL_HEAT), ClimateControl.AIRFLOW_DRIVER_STATUS, ClimateControl.Temp.DRIVER.status,
            ClimateControl.Temp.PASSENGER.status, LiveCatalog.FAN, DRIVER_SEAT, PASSENGER_SEAT, REAR_LEFT, REAR_RIGHT)
        /** The vents and the rear lock. */
        val SLOW: List<String> = ClimateControl.VentControl.entries.flatMap { listOf(it.upDownStatus, it.leftRightStatus) } + REAR_LOCK
        private val AIRBAG_ONLY = listOf(AIRBAG)

        /** Pure: a reading that says 1 for on and any other number for off (climate power, SYNC). */
        fun oneIsOn(raw: String?): Boolean? = ClimatePages.intOf(raw, Int.MIN_VALUE..Int.MAX_VALUE)?.let { it == 1 }

        /** Pure: whether [raw] is a reading of [c] at all: a car without that seat's heat or without the rear panel says something else, or nothing. */
        fun says(c: ClimateControl.StockControl, raw: String?): Boolean = when (c) {
            ClimateControl.StockControl.POWER, ClimateControl.StockControl.SYNC -> oneIsOn(raw) != null
            ClimateControl.StockControl.REAR_LEFT_SEAT, ClimateControl.StockControl.REAR_RIGHT_SEAT -> ClimateControl.seatLevel(ClimatePages.intOf(raw, 1..4)) != null
            ClimateControl.StockControl.REAR_LOCK -> lockedOf(raw) != null
        }

        /** Pure: the rear panel: 0 locked, 1 not; anything else isn't known. */
        fun lockedOf(raw: String?): Boolean? = when (ClimatePages.intOf(raw, 0..1)) { 0 -> true; 1 -> false; else -> null }

        /**
         * Pure: the passenger airbag's two lamps: 1 "off" lit, 2 "on" lit. Every other value (0 neither, 3 both: the
         * start-up check, 4..6 not in use, 7 invalid) says nothing about the airbag, so nothing is shown.
         */
        fun airbagOf(raw: String?): Boolean? = when (ClimatePages.intOf(raw, 1..2)) { 1 -> false; 2 -> true; else -> null }

        /** Pure: a vent from its two readings; null when neither says anything. */
        fun ventOf(upDown: String?, leftRight: String?): StockClimate.VentAt? {
            val lr = ClimatePages.intOf(leftRight, 1..ClimateControl.VENT_CLOSED)
            val y = ClimateControl.ventPercent(ClimatePages.intOf(upDown, ClimateControl.VENT_CODES))
            if (lr == null && y == null) return null
            return StockClimate.VentAt(ClimateControl.ventPercent(lr), y, lr?.let { it == ClimateControl.VENT_CLOSED })
        }

        /** Pure: the readings from the raw text of each property ([at]: null not read, or too old). */
        fun decode(at: (String) -> String?): StockClimate.Readings {
            fun onOff(name: String) = ClimatePages.onOff(at(name))
            fun seat(name: String) = ClimateControl.seatLevel(ClimatePages.intOf(at(name), 1..4))
            return StockClimate.Readings(
                power = oneIsOn(at(POWER)), sync = oneIsOn(at(SYNC)),
                ac = onOff(of(ClimateControl.Control.AC)), auto = onOff(of(ClimateControl.Control.AUTO)),
                recirc = ClimatePages.recirculates(at(of(ClimateControl.Control.RECIRC))),
                frontDefrost = onOff(of(ClimateControl.Control.FRONT_DEFROST)), rearDefrost = onOff(of(ClimateControl.Control.REAR_DEFROST)),
                wheel = onOff(of(ClimateControl.Control.WHEEL_HEAT)),
                airflow = ClimatePages.intOf(at(ClimateControl.AIRFLOW_DRIVER_STATUS), 0..5),
                driverC = ClimatePages.tempOf(at(ClimateControl.Temp.DRIVER.status)),
                passengerC = ClimatePages.tempOf(at(ClimateControl.Temp.PASSENGER.status)),
                fan = ClimatePages.intOf(at(LiveCatalog.FAN), 0..7),
                driverSeat = seat(DRIVER_SEAT), passengerSeat = seat(PASSENGER_SEAT),
                rearLeftSeat = seat(REAR_LEFT), rearRightSeat = seat(REAR_RIGHT),
                rearLocked = lockedOf(at(REAR_LOCK)),
                vents = StockClimate.Vent.entries.mapNotNull { v -> ventOf(at(v.control.upDownStatus), at(v.control.leftRightStatus))?.let { v to it } }.toMap(),
            )
        }
    }
}

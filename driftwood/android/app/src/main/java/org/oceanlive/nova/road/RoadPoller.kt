package org.oceanlive.nova.road

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * The Road view's polling (beta). READ-ONLY: it calls [VhalBridge.readAdasView] for the properties of [RoadProps] and nothing
 * else (RoadReadOnlyTest, RoadEngineTest). Runs on its own low-priority thread while a Road screen or card is shown
 * (ui/RoadScreen.kt subscribes on ON_START, lets go on ON_STOP) and the car is on; [RoadScheduler] picks each read
 * within the budget, [RoadDecode] turns the values into a [RoadScene].
 */
object RoadData {
    /** The polling, with its clock, reads and thread start replaceable (tests). */
    class Engine(
        private val read: (VhalProps.Prop) -> VhalBridge.Result,
        private val available: () -> Boolean,
        val now: () -> Long,
        private val launch: (Runnable) -> Unit,
        private val sleep: (Long) -> Unit,
        /** Whether the car is on: false pauses (null: unknown, counted as on). */
        private val carOn: () -> Boolean?,
        /** Our speed in km/h (for the cruise gap band), null when unknown. */
        private val speedKmh: () -> Double?,
        budgetPerSec: Int = RoadScheduler.DEFAULT_BUDGET,
        private val graceMs: Long = GRACE_MS,
    ) {
        private val _scene = MutableStateFlow(RoadScene.EMPTY)
        val scene: StateFlow<RoadScene> = _scene.asStateFlow()
        private val _raw = MutableStateFlow<Map<String, RawSample>>(emptyMap())
        /** The latest raw read per property (the debug panel). */
        val raw: StateFlow<Map<String, RawSample>> = _raw.asStateFlow()
        private val _decoded = MutableStateFlow<Map<Int, RoadDecode.Decoded>>(emptyMap())
        /** Each slot's decode, or why it isn't drawn (the debug panel). */
        val decoded: StateFlow<Map<Int, RoadDecode.Decoded>> = _decoded.asStateFlow()

        /** The raw-values panel is open: the signals only it shows are read too. */
        @Volatile var debug: Boolean = false
        /** Gets every sample read (the recorder), on the poller thread. */
        @Volatile var sink: ((RawSample) -> Unit)? = null

        val scheduler = RoadScheduler(budgetPerSec)
        private val lock = Any()
        private var subscribers = 0
        private var releasedAt = Long.MIN_VALUE / 2
        private var running = false
        private var stoppedAt: Long? = null

        // ---- poller-thread state (under lock where the UI reads it) ----
        private val values = HashMap<String, String>()      // last OK value per property
        private val valueAt = HashMap<String, Long>()
        private val samples = HashMap<String, RawSample>()
        private val validAt = HashMap<Int, Long>()
        private val lastAbsLong = HashMap<Int, Float>()
        private val probeHitAt = HashMap<Int, Long>()
        private val hardRejectAt = HashMap<Int, Long>()
        /** The last object drawn per slot: kept while the slot still holds something but its position reads 0 (seen on
         *  the car: the position drops to 0 between updates while size and confidence stay set). */
        private val lastObj = HashMap<Int, RoadObject>()
        private var lastValidAt: Long? = null
        private var startedAt = 0L
        private var anyRead = false
        /** Errors since the last good read, and when the last good one came (the "reads failing" status). */
        private var errorsInRow = 0
        private var lastOkAt: Long? = null
        private var lastBuild = Long.MIN_VALUE / 2
        private var planKey: Triple<Map<Int, RoadScheduler.Tier>, Set<VhalProps.Prop>, Boolean>? = null
        /** The current plan's period per property, and each active slot's position period (freshness windows). */
        private var periodOf: Map<String, Long> = emptyMap()
        private var posPeriod: Map<Int, Long> = emptyMap()
        /** The last drawn signed position per slot (held while a sign may have flipped). */
        private val lastLong = HashMap<Int, Float>()
        private val lastLat = HashMap<Int, Float>()
        /** When a magnitude last suggested its sign may have flipped (by sign property name). */
        private val suspectAt = HashMap<String, Long>()
        /** The magnitudes' last two reads (by property name), to see a minimum. */
        private val prevMag = HashMap<String, Float>()
        private val prevPrevMag = HashMap<String, Float>()
        private var lastPublishAt = Long.MIN_VALUE / 2
        private val readTimes = ArrayDeque<Long>()

        val isRunning: Boolean get() = synchronized(lock) { running }
        val subscriberCount: Int get() = synchronized(lock) { subscribers }
        /** The current (fitted) plan's period per property name, ms (the sensor health strip's thresholds). */
        val periods: Map<String, Long> get() = synchronized(lock) { periodOf }

        /** One more view watching; close the handle to let go (closing twice counts once). */
        fun subscribe(): AutoCloseable {
            var start = false
            synchronized(lock) {
                subscribers++
                if (!running) {
                    running = true; start = true
                    val n = now()
                    if (stoppedAt?.let { n - it > KEEP_AFTER_STOP_MS } == true) clearLocked()
                    stoppedAt = null
                    startedAt = n; anyRead = false; errorsInRow = 0; lastOkAt = null
                    scheduler.reset(); planKey = null
                }
            }
            if (start) launch(Runnable { loop() })
            val closed = AtomicBoolean(false)
            return AutoCloseable { if (closed.compareAndSet(false, true)) release() }
        }

        private fun release() = synchronized(lock) {
            subscribers = (subscribers - 1).coerceAtLeast(0)
            if (subscribers == 0) releasedAt = now()
        }

        private fun wanted(): Boolean = subscribers > 0 || now() - releasedAt < graceMs

        private fun clearLocked() {
            values.clear(); valueAt.clear(); samples.clear(); validAt.clear(); lastAbsLong.clear(); probeHitAt.clear()
            hardRejectAt.clear(); lastObj.clear(); lastValidAt = null; readTimes.clear()
            lastLong.clear(); lastLat.clear(); suspectAt.clear(); prevMag.clear(); prevPrevMag.clear()
            _raw.value = emptyMap(); _decoded.value = emptyMap(); _scene.value = RoadScene.EMPTY
        }

        /** The loop the background thread runs, until no view wants it. */
        internal fun loop() {
            var exited = false
            try {
                while (true) {
                    // decide to stop and mark it stopped under one lock, so a subscribe() can't slip in between
                    // (it would see this loop still running and start none)
                    synchronized(lock) {
                        if (!wanted()) {
                            running = false
                            val t = now()
                            when {
                                // a subscribe() came in meanwhile and started a new loop: that one carries on
                                running -> { exited = true; return }
                                // one came in without starting a loop (it saw this one running): keep going
                                subscribers > 0 -> running = true
                                else -> {
                                    stoppedAt = t
                                    _scene.value = _scene.value.copy(status = Status.PAUSED)
                                    exited = true
                                    return
                                }
                            }
                        }
                    }
                    val pause = runCatching { step() }.getOrDefault(ERROR_SLEEP_MS)
                    if (pause > 0) sleep(pause)
                }
            } finally {
                if (!exited) {
                    // only on an unexpected exception (sleep interrupted…): stop, and start again if a view still wants it
                    var restart = false
                    synchronized(lock) {
                        stopLocked()
                        if (subscribers > 0) { running = true; stoppedAt = null; restart = true }
                    }
                    if (restart) launch(Runnable { loop() })
                }
            }
        }

        private fun stopLocked() {
            running = false
            stoppedAt = now()
            _scene.value = _scene.value.copy(status = Status.PAUSED)
        }

        /** One step: at most one read. Returns how long to sleep before the next. */
        fun step(): Long {
            if (carOn() == false) {
                publishStatusOnly(Status.PAUSED)
                return PAUSED_SLEEP_MS
            }
            if (!available()) {
                publishStatusOnly(Status.NO_BRIDGE)
                return NO_BRIDGE_SLEEP_MS
            }
            val n = now()
            val plan = synchronized(lock) { val t = activeTiers(n); Triple(t, hotSigns(t.keys), debug) }
            if (plan != planKey) {
                val items = RoadScheduler.plan(plan.first, plan.third, plan.second, scheduler.budgetPerSec)
                scheduler.setItems(items)
                synchronized(lock) {
                    periodOf = items.associate { it.prop.name to it.periodMs }
                    posPeriod = RoadScheduler.positionPeriods(items)
                }
                planKey = plan
            }
            val prop = scheduler.next(n) ?: run {
                maybeBuild(n)
                return scheduler.waitMs(n).coerceIn(MIN_SLEEP_MS, RoadScheduler.IDLE_MS)
            }
            val res = runCatching { read(prop) }.getOrElse { VhalBridge.Result.Err(it.message ?: "error") }
            val t = now()
            val sample = when (res) {
                is VhalBridge.Result.Ok -> RawSample(prop.name, res.value ?: "", null, t)
                is VhalBridge.Result.Err -> RawSample(prop.name, null, res.message, t)
            }
            synchronized(lock) {
                readTimes.addLast(t)
                while (readTimes.isNotEmpty() && t - readTimes.first() > RATE_WINDOW_MS) readTimes.removeFirst()
                samples[prop.name] = sample
                if (sample.raw == null) errorsInRow++
                if (sample.raw != null) {
                    anyRead = true; errorsInRow = 0; lastOkAt = t
                    val before = values[prop.name]
                    values[prop.name] = sample.raw; valueAt[prop.name] = t
                    val slot = RoadProps.slotOf[prop.name]
                    if (slot != null) onSlotValue(RoadProps.slot(slot), prop, before, sample.raw, t)
                }
                _raw.value = HashMap(samples)
            }
            runCatching { sink?.invoke(sample) }
            if (res is VhalBridge.Result.Err && !available()) {
                publishStatusOnly(Status.NO_BRIDGE)
                return NO_BRIDGE_SLEEP_MS
            }
            maybeBuild(t)
            return 0L
        }

        /** Bookkeeping for one slot value just read (under lock). */
        private fun onSlotValue(s: RoadProps.SlotProps, prop: VhalProps.Prop, before: String?, raw: String, t: Long) {
            if (prop == s.longDist && (RoadDecode.float(raw) ?: 0f) != 0f) probeHitAt[s.n] = t
            // a magnitude that may just have crossed 0: its sign is read again at once (and the axis held till then)
            val sign = when (prop) { s.longDist -> s.longSign; s.latDist -> s.latSign; else -> null }
            if (sign != null && RoadDecode.SIGNS_NEEDED) {
                val mag = RoadDecode.float(raw)?.let { abs(it) }
                // a 0 between updates (the slot still holds the object) is no reading of where it is: it neither
                // counts as a crossing nor as a minimum next to the real readings around it
                if (mag != null && !(mag == 0f && RoadDecode.slotOccupied(s, values))) {
                    val cross = if (prop == s.longDist) RoadDecode.SIGN_CROSS_LONG_M else RoadDecode.SIGN_CROSS_LAT_M
                    val hot = if (prop == s.longDist) RoadDecode.SIGN_HOT_LONG_M else RoadDecode.SIGN_HOT_LAT_M
                    val p1 = prevMag[prop.name]
                    val p2 = prevPrevMag[prop.name]
                    val enteredCross = mag < cross && (p1 == null || p1 >= cross)
                    val minimum = p1 != null && p2 != null && p1 < hot && p1 < p2 && mag > p1
                    if (mag != 0f && (enteredCross || minimum)) { suspectAt[sign.name] = t; scheduler.forget(listOf(sign)) }
                    if (p1 != null) prevPrevMag[prop.name] = p1
                    prevMag[prop.name] = mag
                }
            }
            // another object in the slot (its id changed): the old one's attributes no longer apply, read them again
            if (prop == s.id && before != null && before != raw) {
                val attrs = listOf(s.width, s.length, s.height, s.classification, s.classConf, s.heading, s.conf, s.brakeLight)
                for (a in attrs) { values.remove(a.name); valueAt.remove(a.name) }
                scheduler.forget(attrs)
            }
        }

        /** Signs of active slots whose magnitude is small: a flip is near, so they are read as often as positions. */
        private fun hotSigns(active: Set<Int>): Set<VhalProps.Prop> {
            if (!RoadDecode.SIGNS_NEEDED) return emptySet()
            val out = HashSet<VhalProps.Prop>()
            for (n in active) {
                val s = RoadProps.slot(n)
                RoadDecode.float(values[s.longDist.name])?.let { if (abs(it) < RoadDecode.SIGN_HOT_LONG_M) out += s.longSign }
                RoadDecode.float(values[s.latDist.name])?.let { if (abs(it) < RoadDecode.SIGN_HOT_LAT_M) out += s.latSign }
            }
            return out
        }

        /** How long a slot stays polled closely after its last valid object: a few of its position periods. */
        private fun activeMs(slot: Int): Long = maxOf(ACTIVE_MS, ACTIVE_PERIODS * (posPeriod[slot] ?: 0L))

        private fun publishStatusOnly(s: Status) = synchronized(lock) {
            if (_scene.value.status != s) _scene.value = _scene.value.copy(status = s, atMs = now())
        }

        /** Slots worth polling closely, with their tiers. */
        private fun activeTiers(n: Long): Map<Int, RoadScheduler.Tier> {
            val count = RoadDecode.objectCount(fresh(n)) ?: 0
            val active = HashSet<Int>()
            for (s in 1..RoadProps.SLOT_COUNT) {
                val valid = validAt[s]?.let { n - it < activeMs(s) } == true
                val counted = RoadDecode.A_OBJNR_FILLS_FIRST_SLOTS && s <= count
                val probed = probeHitAt[s]?.let { n - it < PROBE_ACTIVE_MS } == true &&
                    hardRejectAt[s]?.let { n - it < HARD_REJECT_MS } != true
                if (valid || counted || probed) active += s
            }
            return RoadScheduler.tiers(active, lastAbsLong)
        }

        /** The values still fresh enough to use (positions and signs go stale sooner). */
        private fun fresh(n: Long): Map<String, String> {
            val out = HashMap<String, String>()
            for ((name, v) in values) {
                val at = valueAt[name] ?: continue
                if (n - at <= ttl(name)) out[name] = v
            }
            return out
        }

        /**
         * How long a value stays usable: positions [POSITION_TTL_MS], the rest [SLOW_TTL_MS], or [TTL_PERIODS] of the
         * value's current (fitted) period if that is longer, so a busy road's objects don't time out between reads.
         */
        private fun ttl(name: String): Long {
            val base = if (name.endsWith("_LONGDIST") || name.endsWith("_LATDIST")) POSITION_TTL_MS else SLOW_TTL_MS
            return maxOf(base, TTL_PERIODS * (periodOf[name] ?: 0L))
        }

        private fun maybeBuild(n: Long) {
            if (n - lastBuild < BUILD_EVERY_MS) return
            lastBuild = n
            synchronized(lock) { build(n) }
        }

        private fun build(n: Long) {
            val f = fresh(n)
            val objects = ArrayList<RoadObject>()
            val dec = HashMap<Int, RoadDecode.Decoded>()
            for (s in RoadProps.SLOTS) {
                val longAt = valueAt[s.longDist.name] ?: 0L
                val latAt = valueAt[s.latDist.name] ?: 0L
                val skew = (posPeriod[s.n] ?: RoadScheduler.POS_FAR_MS) + POS_SKEW_MARGIN_MS
                // an axis whose sign may have flipped since the sign was read keeps its last drawn value till then
                fun held(sign: VhalProps.Prop, last: Float?): Float? {
                    val at = suspectAt[sign.name] ?: return null
                    return if ((valueAt[sign.name] ?: Long.MIN_VALUE) <= at) last else null
                }
                val d = RoadDecode.decodeObject(s, f, longAt, latAt, skew,
                    held(s.longSign, lastLong[s.n]), held(s.latSign, lastLat[s.n]), lastLong[s.n], lastLat[s.n])
                dec[s.n] = d
                val period = posPeriod[s.n]
                val o = d.obj?.copy(posPeriodMs = period)
                // the slot still holds the object but its position reads 0 between updates: the last REAL position is
                // re-sent, marked held (the smoother keeps it still and fades it out if no real one follows), for at
                // most POSITION_TTL_MS after it was read
                // (only for that: any other rejection, e.g. a sign hold, out of range or an unpaired axis, clears it)
                val kept = if (o == null && d.reason == RoadDecode.POSITION_BETWEEN_UPDATES) lastObj[s.n]?.takeIf {
                    RoadDecode.slotOccupied(s, f) && n - it.lastSeenMs < POSITION_TTL_MS
                } else null
                if (o != null) {
                    objects += o; validAt[s.n] = n; lastValidAt = n; lastAbsLong[s.n] = abs(o.longM)
                    lastLong[s.n] = o.longM; lastLat[s.n] = o.latM; lastObj[s.n] = o
                } else if (kept != null) {
                    val h = if (kept.held && kept.posPeriodMs == period) kept else kept.copy(held = true, posPeriodMs = period)
                    lastObj[s.n] = h
                    objects += h
                    validAt[s.n] = n; lastValidAt = n   // still polled closely: the next real position comes soon
                } else {
                    lastObj.remove(s.n)
                    lastLong.remove(s.n); lastLat.remove(s.n)
                    if (d.hardReject) hardRejectAt[s.n] = n
                }
            }
            val failing = RoadDecode.readsFailing(errorsInRow, lastOkAt, startedAt, n)
            val status = RoadDecode.sceneStatus(true, false, anyRead, objects.size, lastValidAt, startedAt, n, failing)
            val rate = if (readTimes.size < 2) 0f else readTimes.size * 1000f / RATE_WINDOW_MS
            if (_decoded.value != dec) _decoded.value = dec
            // our speed: the value Driftwood already holds (no read here)
            val kmh = runCatching { speedKmh() }.getOrNull()
            val next = RoadScene(status, objects, RoadDecode.decodeLanes(f), RoadDecode.decodeConstruction(f),
                RoadDecode.decodeGap(f, kmh), n, rate,
                accPrimaryId = RoadDecode.accTargetId(f, RoadProps.Scene.ACC_PRIMARY_TARGET),
                accSecondaryId = RoadDecode.accTargetId(f, RoadProps.Scene.ACC_SECOND_TARGET),
                accState = RoadDecode.accState(f), egoSpeedMps = RoadDecode.egoSpeedMps(kmh))
            // only a real change is published (the screen recomposes on each), plus about once a second for the rate
            // and our speed (a speed change alone doesn't publish: at most ~1 Hz, spares the CPU)
            val old = _scene.value
            if (next.copy(atMs = 0L, readsPerSec = 0f, egoSpeedMps = null) != old.copy(atMs = 0L, readsPerSec = 0f, egoSpeedMps = null) ||
                n - lastPublishAt >= REPUBLISH_MS) {
                _scene.value = next
                lastPublishAt = n
            }
        }
    }

    const val GRACE_MS = 5_000L
    const val KEEP_AFTER_STOP_MS = 10_000L
    const val ACTIVE_MS = 2_000L
    const val PROBE_ACTIVE_MS = 3_000L
    const val HARD_REJECT_MS = 5_000L
    const val POSITION_TTL_MS = 4_500L
    /** Freshness and "still active" windows are at least this many of a value's (fitted) period. */
    const val TTL_PERIODS = 3L
    const val ACTIVE_PERIODS = 3L
    /** LONGDIST and LATDIST are paired when read within their period plus this. */
    const val POS_SKEW_MARGIN_MS = 1_000L
    /** An unchanged scene is published again this often (the debug panel's read rate). */
    const val REPUBLISH_MS = 1_000L
    const val SLOW_TTL_MS = 15_000L
    const val BUILD_EVERY_MS = 100L
    const val RATE_WINDOW_MS = 5_000L
    const val PAUSED_SLEEP_MS = 1_000L
    const val NO_BRIDGE_SLEEP_MS = 2_000L
    const val ERROR_SLEEP_MS = 500L
    const val MIN_SLEEP_MS = 10L

    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }

    @Volatile internal var engine = newEngine()

    private fun newEngine() = Engine(
        read = { VhalBridge.readAdasView(it) }, available = { VhalBridge.available() }, now = clock,
        launch = { r -> Thread(r, "RoadData").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start() },
        sleep = { Thread.sleep(it) },
        carOn = { runCatching { org.oceanlive.nova.Hub.state.value.vehicle?.ignition }.getOrNull() },
        // our speed only while the link is up: on a timeout the last vehicle state is kept, and a stale speed would
        // hide objects (unknown speed falls back to drawing everything)
        speedKmh = { runCatching { org.oceanlive.nova.Hub.state.value.takeIf { it.linkUp }?.vehicle?.speedKmh }.getOrNull() },
    )

    val scene: StateFlow<RoadScene> get() = engine.scene
    val raw: StateFlow<Map<String, RawSample>> get() = engine.raw
    val decoded: StateFlow<Map<Int, RoadDecode.Decoded>> get() = engine.decoded
    /** The current plan's period per property name (ms). */
    val periods: Map<String, Long> get() = engine.periods

    /** Starts the polling while the handle is open (ui/RoadScreen.kt does this). */
    fun subscribe(): AutoCloseable = engine.subscribe()

    var debug: Boolean
        get() = engine.debug
        set(v) { engine.debug = v }

    /** The engine's clock (ages in the debug panel). */
    fun now(): Long = engine.now()

    /** "Record 3 min" (the debug panel), once [attach] gave it a folder. */
    @Volatile var recorder: RoadRecorder? = null; private set

    fun recorder(context: android.content.Context): RoadRecorder =
        recorder ?: synchronized(this) {
            recorder ?: RoadRecorder(java.io.File(context.filesDir, "road"), clock).also { r ->
                recorder = r
                engine.sink = { s -> r.onSample(s) }
            }
        }
}

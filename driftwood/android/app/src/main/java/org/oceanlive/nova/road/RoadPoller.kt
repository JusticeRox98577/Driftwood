package org.oceanlive.nova.road

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Road view's polling (beta). READ-ONLY: it calls [VhalBridge.readAdasViewBatch] (GET lines only) for the
 * properties of [RoadProps] and nothing else (RoadReadOnlyTest, RoadEngineTest). Runs on its own low-priority thread
 * while a Road screen or card is shown (ui/RoadScreen.kt subscribes on ON_START, lets go on ON_STOP) and the car is
 * on. Every [RoadSnapshot.SNAPSHOT_MS] it reads a coherent snapshot ([RoadSnapshot]: each slot's fields on one
 * connection, the empty slots only looked into), [RoadDecode] turns each slot into an object (or says why not) and the
 * scene is published.
 */
object RoadData {
    /** The polling, with its clock, reads and thread start replaceable (tests). */
    class Engine(
        /** One property (tests); the batched read below defaults to it, one by one. */
        private val read: (VhalProps.Prop) -> VhalBridge.Result,
        private val available: () -> Boolean,
        val now: () -> Long,
        private val launch: (Runnable) -> Unit,
        private val sleep: (Long) -> Unit,
        /** Whether the car is on: false pauses (null: unknown, counted as on). */
        private val carOn: () -> Boolean?,
        /** Our speed in km/h (for the cruise gap band), null when unknown. */
        private val speedKmh: () -> Double?,
        private val graceMs: Long = GRACE_MS,
        /** Several properties on one connection, one result each in order (VhalBridge.readAdasViewBatch). */
        private val readBatch: (List<VhalProps.Prop>) -> List<VhalBridge.Result> = { ps -> ps.map(read) },
        /** The car's blind spot warnings (RoadProps.BLIND_SPOT, in order), for [RoadSideCheck]; null: not asked. */
        private val blindSpot: (() -> List<VhalBridge.Result>)? = null,
        /** Where what [RoadSideCheck] found is noted. */
        private val note: (String) -> Unit = {},
    ) {
        private val _scene = MutableStateFlow(RoadScene.EMPTY)
        val scene: StateFlow<RoadScene> = _scene.asStateFlow()
        private val _raw = MutableStateFlow<Map<String, RawSample>>(emptyMap())
        /** The latest raw read per property (the debug panel, Detection details). */
        val raw: StateFlow<Map<String, RawSample>> = _raw.asStateFlow()
        private val _decoded = MutableStateFlow<Map<Int, RoadDecode.Decoded>>(emptyMap())
        /** Each slot's decode, or why it isn't drawn (the debug panel, Detection details). */
        val decoded: StateFlow<Map<Int, RoadDecode.Decoded>> = _decoded.asStateFlow()

        /** The raw values are on the screen: every signal is read then, also those nothing is drawn from. */
        @Volatile var debug: Boolean = false
        /** The same for the detection details, and for a recording. */
        @Volatile var details: Boolean = false
        @Volatile var recording: () -> Boolean = { false }
        /** This car has left and right the other way round (the switch in the Road view's settings; [RoadDecode.toLeft]). */
        var swapped: Boolean
            get() = turned
            set(v) = synchronized(lock) { if (v != turned) { turned = v; lastObj.clear(); sides.reset() } }
        @Volatile private var turned = false
        /** Gets every sample read (the recorder), on the poller thread. */
        @Volatile var sink: ((RawSample) -> Unit)? = null

        private val lock = Any()
        private var subscribers = 0
        private var releasedAt = Long.MIN_VALUE / 2
        private var running = false
        private var stoppedAt: Long? = null

        // ---- poller-thread state (under lock where the UI reads it) ----
        private val values = HashMap<String, String>()      // last OK value per property
        private val valueAt = HashMap<String, Long>()
        private val samples = HashMap<String, RawSample>()
        /** The last object drawn per slot from a real position (held for a moment while its position reads 0). */
        private val lastObj = HashMap<Int, RoadObject>()
        /** Which slots hold something (index = slot - 1) and so are read whole, and how often in a row each read empty. */
        private val taken = BooleanArray(RoadProps.SLOT_COUNT) { true }
        private val empties = IntArray(RoadProps.SLOT_COUNT)
        /** What an empty slot's distance and length read when it was found empty: that is no new object. */
        private val leftOver = HashMap<String, String?>()
        private val sides = RoadSideCheck()
        private var lastRawAt = Long.MIN_VALUE / 2
        private var lastValidAt: Long? = null
        private var startedAt = 0L
        private var anyRead = false
        /** Connections with no good value since the last good one, and when the last good one came ("reads failing"). */
        private var errorsInRow = 0
        private var lastOkAt: Long? = null
        private var tick = 0L
        private var nextTickAt = Long.MIN_VALUE
        private var lastPublishAt = Long.MIN_VALUE / 2
        private val connTimes = ArrayDeque<Long>()

        val isRunning: Boolean get() = synchronized(lock) { running }
        val subscriberCount: Int get() = synchronized(lock) { subscribers }
        /** Each property's read period, ms (the sensor health strip's thresholds). */
        val periods: Map<String, Long> get() = RoadSnapshot.PERIODS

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
                    nextTickAt = Long.MIN_VALUE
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
            values.clear(); valueAt.clear(); samples.clear(); lastObj.clear(); lastValidAt = null; connTimes.clear()
            taken.fill(true); empties.fill(0); leftOver.clear()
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

        /** One step: one snapshot when it is due. Returns how long to sleep before the next. */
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
            if (nextTickAt != Long.MIN_VALUE && n < nextTickAt) return (nextTickAt - n).coerceIn(MIN_SLEEP_MS, RoadSnapshot.SNAPSHOT_MS)
            // a steady cadence; after a long stall (the thread starved) it starts afresh rather than catching up
            nextTickAt = if (nextTickAt == Long.MIN_VALUE || n - nextTickAt >= RoadSnapshot.SNAPSHOT_MS) n + RoadSnapshot.SNAPSHOT_MS
                else nextTickAt + RoadSnapshot.SNAPSHOT_MS
            val all = debug || details || recording()
            val nr = tick++
            if (all) taken.fill(true)
            val plan = if (all) RoadSnapshot.batches(nr) else RoadSnapshot.plan(nr, taken)
            for (batch in plan) if (!readInto(batch)) return NO_BRIDGE_SLEEP_MS
            // an empty slot has something in it now: the rest of it, at once and from one moment
            if (!all) {
                val found = RoadProps.SLOTS.filter { !taken[it.n - 1] && heldIn(RoadSnapshot.probe(it, nr)) }.map { it.n }
                for (n in found) { taken[n - 1] = true; empties[n - 1] = 0 }
                for (batch in RoadSnapshot.whole(found)) if (!readInto(batch)) return NO_BRIDGE_SLEEP_MS
            }
            val t = now()
            val errors = synchronized(lock) {
                // the raw values are looked at now and then only: a copy of them just as often
                if (all || t - lastRawAt >= RAW_EVERY_MS) { _raw.value = HashMap(samples); lastRawAt = t }
                build(t); errorsInRow
            }
            checkSides(t)
            // the bridge answers but no read works (this car hides these signals, or refuses them): asked now and then
            // only, until one read works again, instead of spending the connections the other car reads need
            if (errors >= FAILING_AFTER) { nextTickAt = t + FAILING_SLEEP_MS; return FAILING_SLEEP_MS }
            return (nextTickAt - t).coerceIn(MIN_SLEEP_MS, RoadSnapshot.SNAPSHOT_MS)
        }

        /** Whether [p]'s latest value says there is something in its slot: not 0, and not what the empty slot kept standing there. */
        private fun heldIn(p: VhalProps.Prop): Boolean {
            val v = samples[p.name]?.raw ?: return false
            return v != leftOver[p.name] && (RoadDecode.float(v) ?: 0f) != 0f
        }

        /** While something is near us on one side only, the car's blind spot warnings: do they come on the side it is drawn on? */
        private fun checkSides(t: Long) {
            val ask = blindSpot ?: return
            val objects = _scene.value.objects
            if (!sides.due(objects, t)) return
            val r = runCatching { ask() }.getOrNull() ?: return
            val v = RoadProps.BLIND_SPOT.indices.map { (r.getOrNull(it) as? VhalBridge.Result.Ok)?.value }
            if (recording()) sink?.let { k -> for ((i, p) in RoadProps.BLIND_SPOT.withIndex()) runCatching { k(RawSample(p.name, v[i], null, t)) } }
            synchronized(lock) { sides.saw(RoadDecode.int(v[0]), RoadDecode.int(v[1]), objects, t) }?.let { runCatching { note(it) } }
        }

        /** One connection's reads into the values. False: the bridge is gone (said so already). */
        private fun readInto(batch: List<VhalProps.Prop>): Boolean {
            val res = runCatching { readBatch(batch) }.getOrElse { e -> batch.map { VhalBridge.Result.Err(e.message ?: "error") } }
            val t = now()
            val got = ArrayList<RawSample>(batch.size)
            synchronized(lock) {
                connTimes.addLast(t)
                while (connTimes.isNotEmpty() && t - connTimes.first() > RATE_WINDOW_MS) connTimes.removeFirst()
                var ok = false
                for (i in batch.indices) {
                    val prop = batch[i]
                    val sample = when (val r = res.getOrNull(i) ?: VhalBridge.Result.Err("no response")) {
                        is VhalBridge.Result.Ok -> RawSample(prop.name, r.value ?: "", null, t)
                        is VhalBridge.Result.Err -> RawSample(prop.name, null, r.message, t, okAtMs = valueAt[prop.name])
                    }
                    samples[prop.name] = sample
                    got += sample
                    if (sample.raw != null) { ok = true; onValue(prop, sample.raw, t) }
                }
                if (ok) { anyRead = true; errorsInRow = 0; lastOkAt = t } else errorsInRow++
            }
            sink?.let { k -> for (x in got) runCatching { k(x) } }
            if (res.none { it.isOk } && !available()) {
                synchronized(lock) { _raw.value = HashMap(samples) }
                publishStatusOnly(Status.NO_BRIDGE)
                return false
            }
            return true
        }

        /** One value just read (under lock). Another object in the slot (its id changed): its slow attributes are dropped. */
        private fun onValue(prop: VhalProps.Prop, raw: String, t: Long) {
            val before = values[prop.name]
            values[prop.name] = raw; valueAt[prop.name] = t
            val slot = RoadProps.slotOf[prop.name] ?: return
            val s = RoadProps.slot(slot)
            if (prop == s.id && before != null && before != raw) {
                for (a in RoadSnapshot.extras(s)) { values.remove(a.name); valueAt.remove(a.name) }
            }
        }

        private fun publishStatusOnly(s: Status) = synchronized(lock) {
            if (_scene.value.status != s) _scene.value = _scene.value.copy(status = s, atMs = now())
        }

        /** The values still fresh enough to use: the snapshot's core fields for [CORE_TTL_MS], the rest [SLOW_TTL_MS]. */
        private fun fresh(n: Long): Map<String, String> {
            val out = HashMap<String, String>()
            for ((name, v) in values) {
                val slot = RoadProps.slotOf[name]
                if (slot != null && !taken[slot - 1]) continue                  // only looked into: nothing to decode
                val at = valueAt[name] ?: continue
                val ttl = if ((RoadSnapshot.PERIODS[name] ?: Long.MAX_VALUE) <= RoadSnapshot.SNAPSHOT_MS) CORE_TTL_MS else SLOW_TTL_MS
                if (n - at <= ttl) out[name] = v
            }
            return out
        }

        private fun build(n: Long) {
            val f = fresh(n)
            val objects = ArrayList<RoadObject>()
            val dec = HashMap<Int, RoadDecode.Decoded>()
            for (s in RoadProps.SLOTS) {
                if (!taken[s.n - 1]) { _decoded.value[s.n]?.let { dec[s.n] = it }; continue }
                val at = valueAt[s.longDist.name] ?: 0L
                // another object in the slot (a known id changed): the old one's position says nothing about this one
                val id = RoadDecode.int(f[s.id.name])
                val prev = lastObj[s.n]?.takeIf { p -> !(RoadDecode.knownId(id) && RoadDecode.knownId(p.id) && id != p.id) }
                val last = prev?.let { RoadDecode.Last(it.longM, it.longAtMs, it.latM, it.latAtMs) }
                val d = RoadDecode.decodeObject(s, f, at, last, turned)
                dec[s.n] = d
                val e = if (d.obj == null && d.reason?.startsWith(RoadDecode.EMPTY_PREFIX) == true) empties[s.n - 1] + 1 else 0
                empties[s.n - 1] = e
                if (e >= RoadSnapshot.EMPTY_READS) {
                    taken[s.n - 1] = false
                    leftOver[s.longDist.name] = values[s.longDist.name]; leftOver[s.length.name] = values[s.length.name]
                }
                val o = d.obj?.copy(posPeriodMs = RoadSnapshot.SNAPSHOT_MS)
                when {
                    o != null -> { objects += o; lastObj[s.n] = o; lastValidAt = n }
                    // the slot still holds the object but its position reads 0 between updates: the last REAL position is
                    // re-sent, marked held (the smoother keeps it still and fades it out if no real one follows), for at
                    // most POSITION_TTL_MS after it was read
                    d.reason == RoadDecode.POSITION_BETWEEN_UPDATES && prev != null && n - prev.lastSeenMs < POSITION_TTL_MS -> {
                        objects += if (prev.held) prev else prev.copy(held = true)
                        lastValidAt = n
                    }
                    else -> lastObj.remove(s.n)
                }
            }
            val failing = RoadDecode.readsFailing(errorsInRow, lastOkAt, startedAt, n)
            val status = RoadDecode.sceneStatus(true, false, anyRead, objects.size, lastValidAt, startedAt, n, failing)
            val rate = if (connTimes.size < 2) 0f else connTimes.size * 1000f / RATE_WINDOW_MS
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
    /** How long an occupied slot whose position reads 0 keeps its last real position (held), after that was read. */
    const val POSITION_TTL_MS = 2_000L
    /** The snapshot's fields stay usable this long without a good read (a failed connection or two). */
    const val CORE_TTL_MS = 1_500L
    const val SLOW_TTL_MS = 5_000L
    /** An unchanged scene is published again this often (the debug panel's read rate). */
    const val REPUBLISH_MS = 1_000L
    const val RATE_WINDOW_MS = 5_000L
    /** How often the raw values are handed out at most while nobody watches them closely (the sensor strip looks once a second). */
    const val RAW_EVERY_MS = 500L
    const val PAUSED_SLEEP_MS = 1_000L
    const val NO_BRIDGE_SLEEP_MS = 2_000L
    const val ERROR_SLEEP_MS = 500L
    /** After this many connections in a row without one good value (about a second's worth), a snapshot only this often. */
    const val FAILING_AFTER = 10
    const val FAILING_SLEEP_MS = 1_500L
    const val MIN_SLEEP_MS = 10L

    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }

    @Volatile internal var engine = newEngine()

    private fun newEngine() = Engine(
        read = { VhalBridge.readAdasView(it) }, readBatch = { VhalBridge.readAdasViewBatch(it) }, available = { VhalBridge.available() }, now = clock,
        launch = { r -> Thread(r, "RoadData").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start() },
        sleep = { Thread.sleep(it) },
        carOn = { runCatching { org.oceanlive.nova.Hub.state.value.vehicle?.ignition }.getOrNull() },
        // our speed only while the link is up: on a timeout the last vehicle state is kept, and a stale speed would
        // hide objects (unknown speed falls back to drawing everything)
        speedKmh = { runCatching { org.oceanlive.nova.Hub.state.value.takeIf { it.linkUp }?.vehicle?.speedKmh }.getOrNull() },
        blindSpot = { VhalBridge.readBatch(RoadProps.BLIND_SPOT) }, note = { org.oceanlive.nova.icc.DriveLog.add(it) },
    ).apply { recording = { recorder?.recording == true } }

    val scene: StateFlow<RoadScene> get() = engine.scene
    val raw: StateFlow<Map<String, RawSample>> get() = engine.raw
    val decoded: StateFlow<Map<Int, RoadDecode.Decoded>> get() = engine.decoded
    /** Each property's read period (ms). */
    val periods: Map<String, Long> get() = engine.periods

    /** Starts the polling while the handle is open (ui/RoadScreen.kt does this). */
    fun subscribe(): AutoCloseable = engine.subscribe()

    var debug: Boolean
        get() = engine.debug
        set(v) { engine.debug = v }
    /** The detection details are on the screen (every signal is read then). */
    var details: Boolean
        get() = engine.details
        set(v) { engine.details = v }
    /** Left and right the other way round (ui/RoadScreen.kt's RoadSidesPref). */
    var swapped: Boolean
        get() = engine.swapped
        set(v) { engine.swapped = v }

    /** The engine's clock (ages in the debug panel). */
    fun now(): Long = engine.now()

    /** "Record 3 min" (the debug panel), once [attach] gave it a folder. */
    @Volatile var recorder: RoadRecorder? = null; private set

    private val files by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "road-files").apply { isDaemon = true } } }
    /** Runs the recorder's file work (stop, flush) off the main thread, in order. */
    fun io(work: () -> Unit) { files.execute { runCatching(work) } }

    fun recorder(context: android.content.Context): RoadRecorder =
        recorder ?: synchronized(this) {
            recorder ?: RoadRecorder(java.io.File(context.filesDir, "road"), clock).also { r ->
                recorder = r
                engine.sink = { s -> r.onSample(s) }
            }
        }
}

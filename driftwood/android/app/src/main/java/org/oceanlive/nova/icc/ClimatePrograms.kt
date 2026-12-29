package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.ClimateProgram.Kind
import org.oceanlive.nova.icc.ClimateProgram.Part
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * "Warm me up" and "Clear the windows" on the car (icc/ClimateProgram.kt has the rules): what it reads and sends through
 * VhalBridge, the ten minutes, and the climate from before, kept so that it comes back after a short drive too. Any gear,
 * never in Demo. On a thread of its own: the car may take some seconds with the windshield defrost, and a tap elsewhere on
 * the climate doesn't wait for that.
 *
 * Nothing here looks at the car by itself: the time is one timer, and what the climate screens read anyway is passed on
 * ([observe]).
 */
object ClimatePrograms {
    private const val PREFS = "climate_program"
    private const val KEY = "run"

    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "climate-program").apply { isDaemon = true } } }

    private const val POWER = "FISKER_BUS1_ECC_ICCSYSSWTCMDFB"
    private const val BATTERY_LEVEL = "FISKER_BUS1_BCM_APPLIANCECLSLVL"
    private const val BATTERY_LOW = 3

    private fun status(p: Part): String = p.temp?.status ?: p.control?.let { LiveCatalog.CLIMATE_STATUS.getValue(it) } ?: POWER
    /** All of it in one request. */
    internal val READS: List<String> = Part.entries.map { status(it) } + BATTERY_LEVEL

    /** Pure: the climate from [READS]' answers; the driver's seat as last [sent] from here, as on every climate screen. */
    internal fun climate(raw: List<String?>, sent: Int?): Map<Part, Double> = buildMap {
        for ((i, p) in Part.entries.withIndex()) {
            val r = raw.getOrNull(i)
            when {
                p == Part.POWER -> StockClimateReader.oneIsOn(r)?.let { put(p, if (it) 1.0 else 0.0) }
                p == Part.SEAT -> (sent ?: ClimateControl.seatLevel(ClimatePages.intOf(r, 1..4)))?.let { put(p, it.toDouble()) }
                p.temp != null -> ClimatePages.tempOf(r)?.let { put(p, it) }
                p.toggle -> (if (p == Part.RECIRC) ClimatePages.recirculates(r) else ClimatePages.onOff(r))?.let { put(p, if (it) 1.0 else 0.0) }
                else -> ClimatePages.intOf(r, if (p == Part.FAN) 0..7 else 0..5)?.let { put(p, it.toDouble()) }
            }
        }
    }

    /** The climate as the car reads it now, in one request; empty: no answer. Off the main thread. */
    internal fun read(): Map<Part, Double> = Car.read()

    private object Car : ClimateProgramRun.Io {
        @Volatile private var low = false
        override fun read(): Map<Part, Double> {
            val props = READS.map { VhalProps.byName.getValue(it) }
            val raw = runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList()).map { (it as? VhalBridge.Result.Ok)?.value }
            low = ClimatePages.intOf(raw.lastOrNull(), 0..255) == BATTERY_LOW
            // automatic seat heat warms it already, and turns it down again by itself
            return climate(raw, ClimateActions.seats.value[true]).let { if (seatTaken()) it - Part.SEAT else it }
        }
        /** Not while the car saves its battery. */
        override fun seat() = !low
        override fun seatTaken() = AutoSeatHeatRunner.warmsDriver()
        override fun send(s: ClimateProgram.Step): String? {
            val r = runCatching {
                val c = s.part.control
                when {
                    s.part.temp != null -> ClimateControl.setTemp(s.part.temp, s.value)
                    c == null -> VhalBridge.Result.Err("nothing to send")
                    else -> VhalBridge.writeClimate(c, if (c.toggle) 1 else s.value.toInt())
                }
            }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
            if (r is VhalBridge.Result.Err) return r.message
            if (s.part == Part.FRONT) StockClimate.defrostPressed(s.value != 1.0)
            if (s.part == Part.SEAT) ClimateActions.noteSeat(true, s.value.toInt())
            return null
        }
        override fun sleep(ms: Long) = nap(ms)
        override fun now() = clock()
    }

    @Volatile internal var clock: () -> Long = { SystemClock.elapsedRealtime() }
    @Volatile internal var nap: (Long) -> Unit = { Thread.sleep(it) }
    private val run = ClimateProgramRun(Car)

    private val _state = MutableStateFlow(ClimateProgram.State())
    val state: StateFlow<ClimateProgram.State> = _state.asStateFlow()
    /** The program a tap is about right now, and whether it starts or ends: the car takes some seconds with it. */
    private val _busy = MutableStateFlow<Pair<Kind, Boolean>?>(null)
    val busy: StateFlow<Pair<Kind, Boolean>?> = _busy.asStateFlow()

    /** Pure: whether [k] is shown as running at [at]. One whose time is up isn't, though its climate still has to come back: a tap starts it anew. */
    fun shows(k: Kind, s: ClimateProgram.State, busy: Pair<Kind, Boolean>?, at: Long = clock()): Boolean = if (busy?.first == k) busy.second else s.kind == k && s.runs(at)

    /** What runs now; null: nothing, or one that only waits to give the climate back. */
    val running: ClimateProgram.State? get() = _state.value.takeIf { it.runs(clock()) }

    private fun publish() {
        val s = run.state
        if (s.kind != _state.value.kind || s.saved != _state.value.saved || s.set != _state.value.set || s.since != _state.value.since) save(s)
        _state.value = s
    }

    /** A tap on [k]: starts it or ends it, or what a word asked for ([want]). [done]: whether that worked, and the words for it (its own thread). */
    fun press(k: Kind, want: Boolean? = null, done: (Boolean, String) -> Unit = { _, _ -> }) {
        if (VhalBridge.demo()) { done(false, "Not in Demo: there is no real car"); return }
        _busy.value = k to (want ?: !shows(k, _state.value, _busy.value))
        worker.execute {
            val (ok, words) = synchronized(ClimateActions.gate) {
                val starts = want ?: !(run.state.kind == k && run.state.runs(clock()))
                // MAX A/C first gives back what it remembers: that is the driver's climate
                val stuck = if (starts) maxAway() else null
                (if (stuck != null) false to stuck else runCatching { run.press(k, want).let { run.worked to it } }.getOrElse { false to "${k.title}: ${it.message ?: "failed"}" })
                    .also { publish(); if (starts && run.state.kind == k && (run.worked || run.state.hold)) timer(ClimateProgram.LASTS_MS) }
            }
            _busy.value = null
            StockClimate.soon()
            done(ok, words)
        }
    }

    /** MAX A/C off; null, or why it isn't. */
    private fun maxAway(): String? {
        val (at, why) = ClimateActions.endMaxAc(run.state.sentAt)
        if (at != null) run.state = run.state.copy(sentAt = clock(), sent = at)
        return why
    }

    /**
     * A program ends because MAX A/C starts, or a driver's saved climate comes (icc/CarProfiles.kt); called on that one's thread,
     * with [ClimateActions.gate] held. The climate as it was left just now (null: nothing was sent since [last], MAX A/C's own
     * last command) and null, or null and why it couldn't go back.
     */
    internal fun makeWay(last: Long): Pair<Map<Part, Double>?, String?> {
        if (run.state.kind == null) return run.state.sent.takeIf { clock() - run.state.sentAt in 0..ClimateProgram.LAG_MS && run.state.sentAt > last } to null
        val words = run.end(asked = true, starts = true)
        publish()
        return if (run.state.kind == null) run.state.sent to null else null to words
    }

    // ---- the time ----

    @Volatile private var token = 0
    /** One look when the time is up, and a few more when the car couldn't be asked then. */
    private fun timer(ms: Long, tries: Int = 0) {
        val mine = ++token
        worker.schedule({ if (mine == token) timeUp(tries) }, ms, TimeUnit.MILLISECONDS)
    }

    private fun timeUp(tries: Int) {
        if (!run.state.over(clock())) return
        val words = synchronized(ClimateActions.gate) {
            if (!run.state.over(clock())) return          // somebody was quicker
            VhalBridge.byItself { runCatching { run.end(asked = false) }.getOrDefault("") }.also { publish() }
        }
        StockClimate.soon()
        if (run.state.kind == null) { ClimateOverlay.flash(words); return }
        AGAIN_MS.getOrNull(tries)?.let { timer(it, tries + 1) }
    }
    private val AGAIN_MS = listOf(20_000L, 40_000L, 60_000L, 120_000L)
    private const val LOOK_AGAIN_MS = 10_000L
    @Volatile private var lookedAt = Long.MIN_VALUE / 2

    /** What a climate screen just read (any thread): a program whose time is up goes back as soon as the climate is on. */
    fun observe(r: ClimatePages.Readings) {
        if (_state.value.kind == null) return
        val now = buildMap {
            for (p in Part.entries) if (p.toggle) r.toggles[p.control]?.let { put(p, if (it) 1.0 else 0.0) }
            r.fan?.let { put(Part.FAN, it.toDouble()) }; r.airflow?.let { put(Part.AIR, it.toDouble()) }
            r.driverT?.let { put(Part.DRIVER, it) }; r.passengerT?.let { put(Part.PASSENGER, it) }
            r.power?.let { put(Part.POWER, if (it) 1.0 else 0.0) }
        }
        if (Part.FAN !in now) return
        worker.execute {
            synchronized(ClimateActions.gate) { run.observe(now); publish() }
            val at = clock()
            if (run.state.over(at) && !ClimateProgram.off(now) && at - lookedAt >= LOOK_AGAIN_MS) { lookedAt = at; timeUp(AGAIN_MS.size) }
        }
    }

    // ---- over a restart ----

    @Volatile private var app: Context? = null

    private fun save(s: ClimateProgram.State) {
        val c = app ?: return
        runCatching { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, ClimateProgram.encode(s, BootId.now)).apply() }
    }

    /**
     * Driftwood started (on the car): a program that was running goes on, or, when the car's screen started anew meanwhile,
     * ends: a short drive must not leave the next one at 28 degrees.
     */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext
        if (app != null) return
        app = c
        worker.execute {
            synchronized(ClimateActions.gate) {
                if (run.state.kind != null) { save(run.state); return@execute }       // a tap was quicker
                val at = clock()
                run.state = ClimateProgram.decode(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null), BootId.now, at)
                _state.value = run.state
                if (run.state.kind != null) timer(if (run.state.over(at)) AGAIN_MS.first() else ClimateProgram.LASTS_MS - (at - run.state.since))
            }
        }
    }

    /** Tests and previews. */
    internal fun setForPreview(s: ClimateProgram.State, busy: Pair<Kind, Boolean>? = null) { run.state = s; _state.value = s; _busy.value = busy }
}

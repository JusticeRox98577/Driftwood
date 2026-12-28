package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.icc.CarProfileModel.Vent as At

/**
 * "Open the vents again when the car starts": on some cars a vent stays shut after the start although the car says it is open. What
 * the car says is not measured at the vent: it is the place its climate computer last sent the motor to, counted in steps. A motor
 * that lost its count, or was never moved again after the car slept, is somewhere else. Fisker's launcher moved all four again after
 * each start; with it hidden nobody does.
 *
 * So Driftwood does what the driver does by hand: each chosen vent that says it is open is closed, which takes its motor to the end,
 * and then opened again as it was. Once per start, only if the driver switched it on, and never while Fisker's launcher is there. A
 * vent that says it is closed stays closed. What still has to be opened again is written down first, so a restart of Driftwood in
 * between leaves none shut.
 *
 * Pure, with the car behind [Io] (VentsAtStartTest); [VentsAtStartRunner] knows when the car started.
 */
object VentsAtStart {
    interface Io {
        fun now(): Long
        fun sleep(ms: Long)
        /** Each vent as the car tells it; one that isn't read is missing. Empty: no answer at all. */
        fun read(): Map<StockClimate.Vent, At>
        /** Null: the car took it. */
        fun write(v: StockClimate.Vent, at: At): String?
        /** Somebody (a finger, a voice, a driver's own climate) moved [v] since [write] last did. */
        fun moved(v: StockClimate.Vent): Boolean
        /** Keeps what has to be opened again ([encode]; null: nothing). False: it couldn't be kept. */
        fun owe(record: String?): Boolean
    }

    /** The shortest a motor gets to close, and how long it is waited for at most. */
    const val CLOSE_MS = 6_000L
    const val CLOSE_MAX_MS = 15_000L
    /** Between two vents: their motors don't start together. */
    const val GAP_MS = 400L
    private const val LOOK_MS = 1_500L
    /**
     * So long after a vent was last sent somewhere, by whoever, it isn't touched: it is still on its way, and what it says is no
     * place to put it back to.
     */
    const val STILL_MS = 12_000L
    /** So long after its first look a start waits for vents that aren't read yet. */
    const val GIVE_UP_MS = 90_000L
    /** How often an opening is tried, and how long apart. */
    private const val TRIES = 8
    private const val AGAIN_MS = 5_000L

    /** Pure: "LEFT=5/7,RIGHT=6/6": a vent and its place, up-down and left-right; null: none. */
    fun encode(m: Map<StockClimate.Vent, At>): String? = m.entries.filter { !it.value.closed }.joinToString(",") { "${it.key.name}=${it.value.upDown}/${it.value.leftRight}" }.ifEmpty { null }
    /** Pure: [encode]'s way back; what isn't a place is left out. */
    fun decode(s: String?): Map<StockClimate.Vent, At> = s.orEmpty().split(',').mapNotNull { e ->
        val v = StockClimate.Vent.entries.firstOrNull { it.name == e.substringBefore('=') } ?: return@mapNotNull null
        val (y, x) = e.substringAfter('=').split('/').map { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        At.of(y, x)?.takeIf { !it.closed }?.let { v to it }
    }.toMap()

    /**
     * When the car's start gets it. The runner looks every few seconds; a start that finds a chosen vent not read yet (everything
     * else starts then too) isn't used up by that: it looks again for [GIVE_UP_MS], then does those it can read. [due]: a start
     * waits for it; [at]: now (ms, going on while the car sleeps). Not thread safe: the runner's thread alone.
     */
    class Start(due: Boolean, at: Long) {
        /** A start waits for it. */
        var due = due
            private set
        private var seen = at                                   // when the car was last on
        private var onSince: Long? = null
        private var lookedSince: Long? = null

        /** The car is [on] or not. Whether it has been on long enough to be sent something. */
        fun ready(on: Boolean, now: Long): Boolean {
            if (!on) { onSince = null; lookedSince = null; return false }
            if (now - seen >= LEFT_MS) { due = true; onSince = null; lookedSince = null }
            seen = now
            return now - (onSince ?: now.also { onSince = it }) >= READY_MS
        }

        /** The vents were [read] for this start: whether it is done now, once, with what was read; else they are looked at again. */
        fun goes(which: Set<StockClimate.Vent>, read: Set<StockClimate.Vent>, now: Long): Boolean {
            val since = lookedSince ?: now.also { lookedSince = it }
            if (!read.containsAll(which) && now - since < GIVE_UP_MS) return false
            over()
            return true
        }

        /** Nothing more at this start. */
        fun over() { due = false; lookedSince = null }
    }
    /** The screens were dark, or the car slept, this long: getting in again is a start. */
    const val LEFT_MS = 5 * 60_000L
    /** From the car being on to the first command: the climate computer comes up, and a driver's own climate goes out first. */
    const val READY_MS = 12_000L

    /** Closes and opens those of [which] that say they are open ([was]: as read just now). Returns what it did in words for the Drive log. Off the main thread. */
    fun run(which: Set<StockClimate.Vent>, io: Io, was: Map<StockClimate.Vent, At> = io.read()): String {
        val blind = which.filter { it !in was }
        return moveAll(which, io, was) + if (blind.isEmpty()) "" else " (not read: ${names(blind)})"
    }

    private fun moveAll(which: Set<StockClimate.Vent>, io: Io, was: Map<StockClimate.Vent, At>): String {
        if (was.isEmpty()) return "nothing sent"
        val open = was.filter { (v, at) -> v in which && !at.closed }
        if (open.isEmpty()) return "none of them says it is open, nothing sent"
        // on the car first: whatever happens to Driftwood from here, no vent stays shut
        if (!io.owe(encode(open))) return "it couldn't be written down, nothing sent"
        val shut = LinkedHashMap<StockClimate.Vent, At>()
        for ((v, at) in open) {
            if (shut.isNotEmpty()) io.sleep(GAP_MS)
            val why = io.write(v, CLOSED)
            // no clear answer: it may be closing all the same
            if (why == null || VhalBridge.unanswered(why)) shut[v] = at
        }
        if (shut.isEmpty()) { io.owe(null); return "the car didn't take it" }
        val from = io.now()
        while (true) {
            io.sleep(LOOK_MS)
            val gone = io.now() - from
            if (gone >= CLOSE_MAX_MS || (gone >= CLOSE_MS && io.read().let { r -> shut.keys.all { r[it]?.closed == true } })) break
        }
        return "closed ${names(shut.keys)}, " + open(shut, io)
    }

    /**
     * Opens [shut] again as they were, but not one that somebody has moved meanwhile. Where a vent says it is tells nothing about
     * that: a slow or sticking one is still on its way, anywhere between open and shut, and would stay there.
     */
    fun open(shut: Map<StockClimate.Vent, At>, io: Io): String {
        val left = LinkedHashMap(shut); val theirs = ArrayList<StockClimate.Vent>()
        for (i in 1..TRIES) {
            for ((v, at) in shut) {
                if (v !in left) continue
                if (io.moved(v)) { left -= v; theirs += v; continue }
                if (io.write(v, at) == null) left -= v
                io.sleep(GAP_MS)
            }
            io.owe(encode(left))
            if (left.isEmpty()) return (if (theirs.size < shut.size) "opened as before" else "not opened") + if (theirs.isEmpty()) "" else "; somebody else moved ${names(theirs)}"
            io.sleep(AGAIN_MS)
        }
        return "${names(left.keys)} not opened yet: the car doesn't answer"
    }

    private val CLOSED = At(null, ClimateControl.VENT_CLOSED)
    private fun names(v: Collection<StockClimate.Vent>) = v.joinToString { it.label.lowercase() }
}

/** When [VentsAtStart] runs: once after the car started, or woke from having been left. ICC only. */
object VentsAtStartRunner {
    private const val K_ON = "ventsAtStart"
    private const val K_WHICH = "ventsAtStartWhich"
    private const val K_BOOT = "ventsAtStartBoot"
    private const val K_OWED = "ventsOwed"
    private const val LOOK_MS = 3_000L

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun on(c: Context): Boolean = prefs(c).getBoolean(K_ON, false)
    fun setOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean(K_ON, on).apply()
    /** Which vents; all four until the driver chose. */
    fun which(c: Context): Set<StockClimate.Vent> = prefs(c).getString(K_WHICH, null)
        ?.split(',')?.mapNotNull { n -> StockClimate.Vent.entries.firstOrNull { it.name == n } }?.toSet() ?: StockClimate.Vent.entries.toSet()
    fun setWhich(c: Context, v: Set<StockClimate.Vent>) = prefs(c).edit().putString(K_WHICH, v.joinToString(",") { it.name }).apply()

    /** What it is doing, or did last, for the page; null: nothing yet. */
    private val state = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> get() = state

    /** Why it can't be done in this car now, or null. */
    fun notNow(): String? = when {
        VhalBridge.demo() -> "Not in Demo"
        !CameraCross.launcherGone(ClimateOverlay.launcher.value) -> "Fisker's launcher does this itself"
        VhalBridge.availableCached() != true -> "The car isn't answering yet"
        else -> null
    }

    private const val AT_WORK = "Closing and opening them now"
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var thread: Thread? = null

    private fun io(c: Context) = object : VentsAtStart.Io {
        override fun now() = SystemClock.elapsedRealtime()
        override fun sleep(ms: Long) = Thread.sleep(ms)
        override fun read(): Map<StockClimate.Vent, At> {
            val names = StockClimate.Vent.entries.flatMap { listOf(it.control.upDownStatus, it.control.leftRightStatus) }
            val r = VhalBridge.readBatch(names.map { VhalProps.byName.getValue(it) }).map { ClimatePages.intOf((it as? VhalBridge.Result.Ok)?.value, 1..ClimateControl.VENT_CLOSED) }
            return StockClimate.Vent.entries.mapIndexedNotNull { i, v -> At.of(r.getOrNull(2 * i), r.getOrNull(2 * i + 1))?.let { v to it } }.toMap()
        }
        override fun write(v: StockClimate.Vent, at: At): String? =
            (VhalBridge.byItself { VhalBridge.writeVent(v.control, at.upDown, at.leftRight, again = true) } as? VhalBridge.Result.Err)?.message
        override fun moved(v: StockClimate.Vent) = VhalBridge.ventMoved(v.control)
        override fun owe(record: String?): Boolean = prefs(c).edit().putString(K_OWED, record).commit()
    }

    private fun work(why: String, job: () -> String): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        try {
            state.value = AT_WORK
            val said = runCatching(job).getOrElse { if (it is InterruptedException) throw it; "failed (${it.javaClass.simpleName})" }
            DriveLog.add("Vents ($why): $said")
            state.value = "Last time: $said"
        } finally { busy.set(false) }
        return true
    }

    /** The driver's tap on "Do it now". */
    fun now(context: Context) {
        val c = context.applicationContext
        notNow()?.let { state.value = it; return }
        Thread({ runCatching { work("by hand") {
            if (!VhalBridge.ventsStill(VentsAtStart.STILL_MS)) {
                state.value = "Waiting until the vents stand still"
                while (!VhalBridge.ventsStill(VentsAtStart.STILL_MS)) Thread.sleep(500)
                state.value = AT_WORK
            }
            VentsAtStart.run(which(c), io(c))
        } } }, "vents-now").apply { isDaemon = true; start() }
    }

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        // an update or a crash isn't a start of the car, and one start gets it once
        val due = CarStart.isStart(c) && prefs(c).getString(K_BOOT, null) != BootId.now
        thread = Thread({ try { loop(c, due) } catch (_: InterruptedException) { } }, "vents-at-start").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }
    @Synchronized fun stop() { thread?.interrupt(); thread = null }

    private fun loop(c: Context, first: Boolean) {
        val start = VentsAtStart.Start(first, SystemClock.elapsedRealtime())
        while (true) {
            Thread.sleep(LOOK_MS)
            // the clock goes on while the car sleeps
            if (!start.ready(CarButtonsRunner.carOn(c), SystemClock.elapsedRealtime()) || notNow() != null) continue
            // left shut by an end of Driftwood in the middle
            VentsAtStart.decode(prefs(c).getString(K_OWED, null)).takeIf { it.isNotEmpty() }?.let { o -> work("left over") { VentsAtStart.open(o, io(c)) } }
            if (!start.due || StartRuns.wait(c) || CampingMode.state.value.active || !VhalBridge.ventsStill(VentsAtStart.STILL_MS)) continue
            if (!on(c)) { start.over(); continue }
            val which = which(c); val io = io(c); val was = io.read()
            if (!start.goes(which, was.keys, SystemClock.elapsedRealtime())) continue
            prefs(c).edit().putString(K_BOOT, BootId.now).commit()
            work("the car started") { VentsAtStart.run(which, io, was) }
        }
    }
}

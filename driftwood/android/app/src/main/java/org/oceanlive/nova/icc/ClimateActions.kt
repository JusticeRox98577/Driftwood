package org.oceanlive.nova.icc

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/**
 * The climate presses the strip (icc/ClimateOverlay.kt) and the full climate screen (ui/ClimateScreen.kt) share,
 * through the confirmed paths only: VhalBridge.writeClimate (ClimateControl's list), ClimateControl.setTemp
 * (VhalBridge.writeTemp) and the media volume. One at a time, never on the main thread; results come back as a note.
 */
object ClimateActions {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "climate-actions").apply { isDaemon = true } }

    private val maxState = MutableStateFlow(MaxAc.State())
    /** MAX A/C: engaged while it holds a remembered climate. */
    val maxAc: StateFlow<MaxAc.State> get() = maxState

    /** The last seat level sent from here per side (driver true): fallback for the strip when live feedback is unavailable. */
    private val seatsState = MutableStateFlow<Map<Boolean, Int>>(emptyMap())
    val seats: StateFlow<Map<Boolean, Int>> get() = seatsState

    /** A seat level sent elsewhere (automatic heated seats, icc/AutoSeatHeatRunner.kt), so the strip shows it too. */
    fun noteSeat(driver: Boolean, level: Int) { seatsState.value = seatsState.value + (driver to level) }

    /** Tests: nothing sent yet, as at the start of the process. */
    internal fun resetSeatsForTest() { seatsState.value = emptyMap() }

    fun run(job: () -> Unit) { worker.execute { runCatching(job) } }

    // A later explicit mode on the main screen wins over a direction still being cycled on the strip.
    private val directionVersion = java.util.concurrent.atomic.AtomicLong()
    internal fun supersedeDirection() { directionVersion.incrementAndGet() }
    internal fun directionRevision() = directionVersion.get()

    /** One climate press (toggle, seat level, fan level, airflow mode), then [done] with the result (worker thread). */
    fun send(c: ClimateControl.Control, value: Int, done: (VhalBridge.Result) -> Unit = {}) = press(c, value, null, done)

    /** The front defrost's press, a toggle. [was]: as the car last read (null: not read); StockClimate.defrostPressed has to know which way it goes. */
    fun frontDefrost(was: Boolean?, done: (VhalBridge.Result) -> Unit = {}) = press(ClimateControl.Control.FRONT_DEFROST, 1, was, done)

    private fun press(c: ClimateControl.Control, value: Int, was: Boolean?, done: (VhalBridge.Result) -> Unit) {
        if (c == ClimateControl.Control.AIRFLOW || c == ClimateControl.Control.AUTO || c == ClimateControl.Control.FRONT_DEFROST)
            supersedeDirection()
        run { sendNow(c, value, was, done) }
    }

    private fun sendNow(c: ClimateControl.Control, value: Int, was: Boolean?, done: (VhalBridge.Result) -> Unit) {
        val r = runCatching { VhalBridge.writeClimate(c, value) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
        if (r.isOk) when (c) {
            ClimateControl.Control.DRIVER_SEAT_HEAT -> seatsState.value = seatsState.value + (true to value)
            ClimateControl.Control.PASSENGER_SEAT_HEAT -> seatsState.value = seatsState.value + (false to value)
            // whoever ends the defrost right after this must not send the toggle once more while the car still reads as before
            ClimateControl.Control.FRONT_DEFROST -> StockClimate.defrostPressed(was)
            else -> {}
        }
        done(r)
    }

    /** Sets a temperature directly (the full climate screen's buttons step through CarButtonsRunner.temp instead). */
    fun setTemp(t: ClimateControl.Temp, celsius: Double, done: (VhalBridge.Result) -> Unit = {}) = run {
        done(runCatching { ClimateControl.setTemp(t, celsius) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") })
    }

    /**
     * One Android media volume step with Android's volume UI; [done] gets the new level and the maximum. Only the
     * fallback without the bridge: on the owner's car what is heard is the amplifier's volume (CarButtonsRunner.volume).
     */
    fun volume(c: Context, dir: Int, done: (Int?, Int?) -> Unit = { _, _ -> }) {
        val am = c.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return done(null, null)
        runCatching {
            // no FLAG_SHOW_UI: Android's panel would show a level that isn't what is heard on this car (AmpVolume)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        }
        val v = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
        val m = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
        done(v, m)
    }

    fun volumeNow(c: Context): Pair<Int?, Int?> {
        val am = c.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null to null
        return runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() to
            runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
    }

    // ---- MAX A/C ----

    private val SNAPSHOT_PROPS = listOf(LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.AC),
        LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.RECIRC), LiveCatalog.FAN,
        ClimateControl.Temp.DRIVER.status, ClimateControl.Temp.PASSENGER.status,
        LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.AUTO))

    /** Reads what MAX A/C remembers (worker thread; one batched, read-only request). */
    private fun snapshot(): MaxAc.Snapshot {
        val props = SNAPSHOT_PROPS.mapNotNull { VhalProps.byName[it] }
        val r = runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList())
            .map { (it as? VhalBridge.Result.Ok)?.value }
        return MaxAc.Snapshot(ClimatePages.onOff(r.getOrNull(0)), ClimatePages.recirculates(r.getOrNull(1)),
            ClimatePages.intOf(r.getOrNull(2), 0..7), ClimatePages.tempOf(r.getOrNull(3)), ClimatePages.tempOf(r.getOrNull(4)),
            ClimatePages.onOff(r.getOrNull(5)))
    }

    /** Runs [steps] in order: how many went through, and the first error's message (null: all did). */
    private fun runSteps(steps: List<MaxAc.Step>): Pair<Int, String?> {
        for ((i, s) in steps.withIndex()) {
            val r = runCatching {
                when (s) {
                    is MaxAc.Step.Toggle -> VhalBridge.writeClimate(s.control, 1)
                    is MaxAc.Step.Fan -> VhalBridge.writeClimate(ClimateControl.Control.FAN, s.level)
                    is MaxAc.Step.Temp -> ClimateControl.setTemp(s.t, s.celsius)
                }
            }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
            if (r is VhalBridge.Result.Err) return i to r.message
        }
        return steps.size to null
    }

    /**
     * A MAX A/C press: engage (remember, then AUTO off, A/C, recirculation, fan 7, both 18) or put the remembered
     * climate back. Refused when the climate wasn't read. An engage that fails partway is rolled back to the
     * remembered climate; if that fails too (or a restore fails), the remembered climate is held so the next press
     * puts it back. "Warm me up" or "Clear the windows" (icc/ClimatePrograms.kt) ends first.
     */
    fun pressMaxAc(note: (String) -> Unit) {
        supersedeDirection()
        runMaxAc(note)
    }

    private fun runMaxAc(note: (String) -> Unit) = run { synchronized(gate) {
        if (!maxState.value.engaged) {
            val (left, why) = ClimatePrograms.makeWay(maxState.value.since)
            if (why != null) { note(why); return@run }
            if (left != null) maxState.value = MaxAc.State(since = SystemClock.elapsedRealtime(), sent = maxSnapshot(left))
        }
        pressMaxNow(note)
    } }

    /** Held by whoever starts or ends MAX A/C or one of the two programs: only one of them runs at a time. */
    internal val gate = Any()

    private fun maxSnapshot(m: Map<ClimateProgram.Part, Double>) = MaxAc.Snapshot(m[ClimateProgram.Part.AC]?.let { it == 1.0 }, m[ClimateProgram.Part.RECIRC]?.let { it == 1.0 },
        m[ClimateProgram.Part.FAN]?.toInt(), m[ClimateProgram.Part.DRIVER], m[ClimateProgram.Part.PASSENGER], m[ClimateProgram.Part.AUTO]?.let { it == 1.0 })

    /**
     * MAX A/C ends because a program starts; on that one's thread, with [gate] held. The climate as it was left just now (null:
     * nothing was sent since [last], the program's own last command) and null, or null and why it couldn't go back.
     */
    internal fun endMaxAc(last: Long): Pair<Map<ClimateProgram.Part, Double>?, String?> {
        val was = maxState.value
        if (!was.engaged && (was.sent == null || was.since <= last || SystemClock.elapsedRealtime() - was.since !in 0..MaxAc.GRACE_MS)) return null to null
        var words = ""
        if (was.engaged) pressMaxNow { words = it }
        val s = maxState.value.sent
        if (maxState.value.engaged || s == null) return null to words
        fun on(b: Boolean?) = b?.let { if (it) 1.0 else 0.0 }
        return listOf(ClimateProgram.Part.AC to on(s.ac), ClimateProgram.Part.RECIRC to on(s.recirc), ClimateProgram.Part.FAN to s.fan?.toDouble(),
            ClimateProgram.Part.DRIVER to s.driverT, ClimateProgram.Part.PASSENGER to s.passengerT, ClimateProgram.Part.AUTO to on(s.auto))
            .mapNotNull { (p, v) -> v?.let { p to it } }.toMap() to null
    }

    private fun pressMaxNow(note: (String) -> Unit) {
        val prior = maxState.value
        val now = snapshot()
        val at = SystemClock.elapsedRealtime()
        val base = prior.base(now, at)
        val p = MaxAc.press(prior, now, at)
        // the car's readings lag from the last command on, not from the press
        fun since() = SystemClock.elapsedRealtime()
        when (p) {
            is MaxAc.Press.Refuse -> note(p.why)
            is MaxAc.Press.Engage -> {
                val (done, err) = runSteps(p.steps)
                if (err == null) { maxState.value = p.state.copy(since = since()); note("MAX A/C on"); return }
                val saved = p.state.saved!!
                // from what was sent: the car may still read the values from before
                val from = MaxAc.reached(base, p.steps, done)
                val back = MaxAc.plan(from, saved)
                val (undone, backErr) = runSteps(back)
                if (backErr == null) {
                    maxState.value = MaxAc.State(since = since(), sent = MaxAc.after(from, back))
                    note("MAX A/C: $err (climate put back${MaxAc.restoredNote(saved)})")
                } else {
                    maxState.value = MaxAc.failed(p, prior, since(), MaxAc.reached(from, back, undone))
                    note("MAX A/C: $err; press again to put the climate back")
                }
            }
            is MaxAc.Press.Restore -> {
                val (done, err) = runSteps(p.steps)
                if (err == null) { maxState.value = p.state.copy(since = since()); note("Climate put back" + MaxAc.restoredNote(prior.saved)) }
                else {
                    maxState.value = MaxAc.failed(p, prior, since(), MaxAc.reached(base, p.steps, done))
                    note("MAX A/C: $err; press again to finish putting the climate back")
                }
            }
        }
    }

    /** The strip's readings: MAX A/C is dropped once the owner changes any of its settings; the two programs see them too. */
    fun observe(r: ClimatePages.Readings) {
        ClimatePrograms.observe(r)
        val now = MaxAc.Snapshot(r.toggles[ClimateControl.Control.AC], r.toggles[ClimateControl.Control.RECIRC], r.fan, r.driverT,
            r.passengerT, r.toggles[ClimateControl.Control.AUTO])
        val next = MaxAc.observe(maxState.value, now, SystemClock.elapsedRealtime())
        if (next != maxState.value) maxState.value = next
    }
}

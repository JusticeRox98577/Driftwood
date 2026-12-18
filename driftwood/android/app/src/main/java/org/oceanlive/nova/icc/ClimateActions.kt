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

    /** The last seat level sent from here per side (driver true): their status reading is unconfirmed. */
    private val seatsState = MutableStateFlow<Map<Boolean, Int>>(emptyMap())
    val seats: StateFlow<Map<Boolean, Int>> get() = seatsState

    fun run(job: () -> Unit) { worker.execute { runCatching(job) } }

    /** One climate press (toggle, seat level, fan level, airflow mode), then [done] with the result (worker thread). */
    fun send(c: ClimateControl.Control, value: Int, done: (VhalBridge.Result) -> Unit = {}) = run {
        val r = runCatching { VhalBridge.writeClimate(c, value) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
        if (r.isOk) when (c) {
            ClimateControl.Control.DRIVER_SEAT_HEAT -> seatsState.value = seatsState.value + (true to value)
            ClimateControl.Control.PASSENGER_SEAT_HEAT -> seatsState.value = seatsState.value + (false to value)
            else -> {}
        }
        done(r)
    }

    /** Sets a temperature directly (the full climate screen's buttons step through CarButtonsRunner.temp instead). */
    fun setTemp(t: ClimateControl.Temp, celsius: Double, done: (VhalBridge.Result) -> Unit = {}) = run {
        done(runCatching { ClimateControl.setTemp(t, celsius) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") })
    }

    /** One media volume step with Android's volume UI; [done] gets the new level and the maximum. */
    fun volume(c: Context, dir: Int, done: (Int?, Int?) -> Unit = { _, _ -> }) {
        val am = c.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return done(null, null)
        runCatching {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI)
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
        ClimateControl.Temp.DRIVER.status, ClimateControl.Temp.PASSENGER.status)

    /** Reads what MAX A/C remembers (worker thread; one batched, read-only request). */
    private fun snapshot(): MaxAc.Snapshot {
        val props = SNAPSHOT_PROPS.mapNotNull { VhalProps.byName[it] }
        val r = runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList())
            .map { (it as? VhalBridge.Result.Ok)?.value }
        return MaxAc.Snapshot(ClimatePages.onOff(r.getOrNull(0)), ClimatePages.onOff(r.getOrNull(1)),
            ClimatePages.intOf(r.getOrNull(2), 0..7), ClimatePages.tempOf(r.getOrNull(3)), ClimatePages.tempOf(r.getOrNull(4)))
    }

    /** A MAX A/C press: engage (remember, then A/C, recirculation, fan 7, both LO) or put the remembered climate back. */
    fun pressMaxAc(note: (String) -> Unit) = run {
        val p = MaxAc.press(maxState.value, snapshot(), SystemClock.elapsedRealtime())
        val steps = when (p) { is MaxAc.Press.Engage -> p.steps; is MaxAc.Press.Restore -> p.steps }
        var err: String? = null
        for (s in steps) {
            val r = when (s) {
                is MaxAc.Step.Toggle -> VhalBridge.writeClimate(s.control, 1)
                is MaxAc.Step.Fan -> VhalBridge.writeClimate(ClimateControl.Control.FAN, s.level)
                is MaxAc.Step.Temp -> ClimateControl.setTemp(s.t, s.celsius)
            }
            if (r is VhalBridge.Result.Err) { err = r.message; break }
        }
        when {
            err != null -> { maxState.value = MaxAc.State(); note("MAX A/C: $err") }
            p is MaxAc.Press.Engage -> { maxState.value = p.state; note("MAX A/C on") }
            else -> { maxState.value = MaxAc.State(); note("Climate put back") }
        }
    }

    /** The strip's readings: MAX A/C is dropped once the owner changes any of its settings. */
    fun observe(r: ClimatePages.Readings) {
        val now = MaxAc.Snapshot(r.toggles[ClimateControl.Control.AC], r.toggles[ClimateControl.Control.RECIRC], r.fan, r.driverT, r.passengerT)
        val next = MaxAc.observe(maxState.value, now, SystemClock.elapsedRealtime())
        if (next != maxState.value) maxState.value = next
    }
}

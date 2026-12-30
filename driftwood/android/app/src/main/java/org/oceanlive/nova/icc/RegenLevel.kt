package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.car.Driving

/**
 * Settings, Driving, "Regenerative braking": the level the car starts with. The car goes back to High at every start, so the
 * chosen level is sent again then.
 *
 * - It changes how the car slows down when the pedal is let go, so it goes out in Park only, never in Demo, never on the main
 *   thread, and only as one of [LEVELS]: [VhalBridge.writeRegen], the only path that writes it. The generic head-unit path
 *   refuses it (its property is on the read-only list).
 * - At a start: once the car is ready and in Park, and once more a little later, as the car's own launcher may have sent its
 *   own level in between. A car that says it has the level already is sent nothing. Never while driving: a Driftwood that
 *   restarts on the road, or a level chosen there, waits for Park.
 * - What the car says afterwards ([STATUS]) is what the settings show.
 */
object RegenLevel {
    private const val TAG = "RegenLevel"
    const val SET = "FISKER_BUS1_ICC_REGENLVL"
    /** The car's own word on it: 0 off, 1 normal, 2 high, 3 invalid. */
    const val STATUS = "FISKER_BUS1_VCU_REGENLVLFB"

    const val OFF_LOW = 0
    const val NORMAL = 1
    const val HIGH = 2
    /** Nothing chosen: the car's own default stays. Never sent. */
    const val DISABLED = -1
    val LEVELS = OFF_LOW..HIGH

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("regen", Context.MODE_PRIVATE)
    fun savedLevel(c: Context): Int = chosen(prefs(c).getInt("level", DISABLED))
    fun save(c: Context, level: Int) = prefs(c).edit().putInt("level", chosen(level)).apply()

    /** Pure: a level that can be chosen; anything else is no choice. */
    fun chosen(level: Int): Int = if (level in LEVELS) level else DISABLED

    fun label(level: Int): String = when (level) {
        OFF_LOW -> "Off / Low"
        NORMAL -> "Normal"
        HIGH -> "High"
        else -> "Car default"
    }

    /** Pure: the level in the car's reply; null: not told, or not one of [LEVELS]. */
    fun levelOf(raw: String?): Int? = ClimatePages.intOf(raw, LEVELS)

    /** The level the car says it has. Off the main thread. */
    fun readCurrent(): Int? = levelOf((VhalBridge.read(STATUS) as? VhalBridge.Result.Ok)?.value)

    /** What became of the last sending, for the settings. */
    enum class Said { SENT, REFUSED, NOT_TAKEN }
    data class State(val current: Int? = null, val said: Said? = null)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val applying = Any()

    /** Sends the chosen level unless the car has it already, and reads it back. Off the main thread. Refused: at the next chance. */
    private fun applyNow(c: Context, why: String): Unit = synchronized(applying) {
        val level = savedLevel(c)
        if (level == DISABLED) return
        val had = readCurrent()
        if (had == level) { _state.value = State(had, Said.SENT); return }
        val r = VhalBridge.writeRegen(level)
        if (!r.isOk) { starts.owe(); _state.value = State(had, Said.REFUSED); return }
        runCatching { Thread.sleep(SETTLE_MS) }
        val now = readCurrent()
        _state.value = State(now, if (now == null || now == level) Said.SENT else Said.NOT_TAKEN)
        runCatching { Log.i(TAG, "level $level sent ($why), the car says ${now ?: "nothing"}") }
    }

    /** The settings: reads what the car has; [apply]: and sends the choice just made (in Park; else once the car is parked). */
    fun refresh(c: Context, apply: Boolean) {
        val app = c.applicationContext
        Thread({ runCatching { if (apply && savedLevel(app) != DISABLED) applyNow(app, "chosen") else _state.value = State(readCurrent()) } }, "RegenLevel-apply")
            .apply { isDaemon = true; start() }
    }

    // ---- at every start ----

    private const val POLL_MS = 3_000L
    private const val IDLE_MS = 15_000L
    private const val SETTLE_MS = 1_500L

    /**
     * Pure: when to send, one [look] every [POLL_MS]. The car turning ready owes a sending, which waits for Park however long
     * that takes; [AGAIN] looks later comes one more. A car that was ready already when Driftwood started counts as a start.
     */
    internal class Starts {
        private var wasReady = false
        private var owed = false
        private var again = 0

        /** A sending that was refused (not in Park, no bridge): it goes out at the next chance. */
        @Synchronized fun owe() { owed = true }

        /** True: send now. */
        @Synchronized fun look(ready: Boolean, parked: Boolean): Boolean {
            if (!ready) { wasReady = false; owed = false; again = 0; return false }
            if (!wasReady) { wasReady = true; owed = true; again = AGAIN }
            if (!parked) return false
            if (owed) { owed = false; return true }
            return again > 0 && --again == 0
        }

        companion object { const val AGAIN = 8 }
    }

    private val starts = Starts()

    @Volatile private var watcher: Thread? = null

    /** Starts the watcher once per process (ICC only). It sends nothing without a choice. */
    fun start(c: Context) {
        val app = c.applicationContext
        synchronized(this) {
            if (watcher != null) return
            watcher = Thread({
                while (true) {
                    val wait = runCatching { once(app) }.getOrDefault(IDLE_MS)
                    try { Thread.sleep(wait) } catch (e: InterruptedException) { return@Thread }
                }
            }, TAG).apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    private fun once(c: Context): Long {
        if (savedLevel(c) == DISABLED) return IDLE_MS
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        if (starts.look(DriverWarnings.ready(v), Driving.parked(v) && VhalBridge.available())) applyNow(c, "car start, in Park")
        return POLL_MS
    }
}

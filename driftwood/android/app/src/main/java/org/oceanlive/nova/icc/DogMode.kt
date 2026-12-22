package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.oceanlive.nova.link.Gear
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * Dog mode: a calm full-screen message for people looking in through the windows ("My driver will be back soon"),
 * with the climate, outside temperature and battery the car reports, on the main screen (ui/DogModeActivity.kt) and
 * a matching card on the driver display (ui/ClusterScreen.kt's ClusterApp).
 *
 * Rules:
 * - Park only: the head unit's own known P at speed 0, never Demo ([VhalBridge.writeGear]); an unknown gear counts as
 *   not parked. Leaving Park (another known gear, any speed) ends dog mode at once; a gear reading that only goes
 *   missing (the car locked or half asleep) ends it after [DogModeLogic.GEAR_LOST_MS], with a warning meanwhile.
 * - The one write is the AUTO press, through [VhalBridge.writeClimate] (icc/ClimateControl.kt's recipe: the climate
 *   marker, then ICC_ECCAUTOREQ = 1), sent only when AUTO reads an explicit 0 straight from the bridge just before. With AUTO unknown nothing is pressed (a toggle
 *   sent blind could turn it off) and the owner gets a hint to check it. Ending dog mode never changes the climate.
 * - Reads only through [LiveCarData] (entries of [VhalProps]); Driftwood can't read the cabin temperature.
 *
 * This file holds the pure logic ([DogModeLogic], unit-tested in DogModeTest) and the runtime ([DogMode]: state,
 * the 5 s guard, logging).
 */
object DogModeLogic {
    enum class Phase { IDLE, ACTIVE, WARNING, EXIT }

    enum class Warning(val banner: String) {
        CLIMATE_OFF("Climate is off"),
        BATTERY_LOW("Battery low"),
        CANT_CHECK("Can't check the climate"),
        GEAR_LOST("Gear reading missing"),
    }

    const val GUARD_MS = 5_000L
    /** How often the gear is looked at (it is local: the head unit's last reading, no bridge call). */
    const val PARK_CHECK_MS = 1_000L
    /** After the start, how long missing climate readings are given to arrive before "Can't check the climate". */
    const val READ_GRACE_MS = 15_000L
    /** How long dog mode keeps its screens and warnings up without a gear reading (nothing is sent to the car then). */
    const val GEAR_LOST_MS = 90_000L
    const val DEFAULT_BATTERY_MIN = 20
    val BATTERY_MIN_RANGE = 10..50

    const val PARK_ONLY = "Dog mode works in Park"
    const val CAMPING_ON = "Camping mode is on. End it first"
    const val NO_DEMO = "Dog mode needs the real car, not Demo"
    const val MESSAGE = "My driver will be back soon. Don't worry, the climate is on."
    const val MESSAGE_WARNING = "My driver will be back soon."
    /** Shown under the headline while the climate's own "on" reading hasn't arrived (no claim either way). */
    const val CHECKING = "Checking the climate…"
    const val CONFIRM = "Test this with no pet in the car first. Driftwood can't read the cabin temperature, and the car " +
        "may turn climate off when it's locked. Dog mode and the screens may also stop when the car is locked or goes " +
        "to sleep; Driftwood can't prevent that. Never leave a pet if you're not sure climate keeps running."
    /** Why dog mode ended on its own ([DogMode.State.endedBy]). */
    const val ENDED_LEFT_PARK = "left Park"
    const val ENDED_NO_GEAR = "lost the gear reading"
    const val ENDED_SCREEN_CLOSED = "screen closed"
    const val HINT_AUTO_UNKNOWN = "Driftwood couldn't read climate AUTO. Check that AUTO is on."
    const val HINT_CLIMATE_OFF = "Climate reads off. Turn it on on the car's climate screen."
    const val HINT_NO_BRIDGE = "Driftwood can't reach the climate. Check it on the car's climate screen."

    /** The climate's own "on" feedback and AUTO status (LiveCatalog, FISKER confidence). */
    const val CLIMATE_ON = "FISKER_BUS1_ECC_ICCSYSSWTCMDFB"
    val AUTO_STATUS: String = LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.AUTO)

    /** Pure: whether dog mode may run: [gear] is the head unit's write gear ([VhalBridge.writeGear], null = unknown). */
    fun parked(gear: Gear?, demo: Boolean): Boolean = !demo && gear == Gear.P

    /** What the gear says while dog mode runs. [LOST]: no usable reading, and nothing that says the car left Park. */
    enum class Parking { PARKED, LOST, LEFT }

    /**
     * Pure: [write]: the gear a write may go by ([VhalBridge.writeGear]: fresh, standing still); [last] and
     * [speedCentiKmh]: the head unit's last reading as it is, old or moving too. Demo, any speed or another known gear:
     * left Park.
     */
    fun parking(write: Gear?, last: Gear?, speedCentiKmh: Int?, demo: Boolean): Parking = when {
        demo -> Parking.LEFT
        write == Gear.P -> Parking.PARKED
        (speedCentiKmh ?: 0) != 0 -> Parking.LEFT
        last != null && last != Gear.UNKNOWN && last != Gear.P -> Parking.LEFT
        else -> Parking.LOST
    }

    /** Pure: null when dog mode may start, otherwise what to tell the owner. [camping]: camping mode runs or is starting. */
    fun mayStart(gear: Gear?, demo: Boolean, camping: Boolean = false): String? = when {
        demo -> NO_DEMO
        gear != Gear.P -> PARK_ONLY
        camping -> CAMPING_ON
        else -> null
    }

    /** What dog mode reads from the car (null: not known). */
    data class Readings(
        val bridge: Boolean,
        val climateOn: Boolean? = null,
        val autoOn: Boolean? = null,
        val batteryPct: Double? = null,
        val setC: Double? = null,
        val outsideC: Double? = null,
    )

    /** Pure: the readings from LiveCarData's values ([bridge]: whether the VHAL bridge answers). */
    fun readings(bridge: Boolean, live: Map<String, LiveCarData.Value>): Readings {
        fun n(name: String) = live[name]?.number
        fun onOff(name: String) = n(name)?.let { it == 1.0 }
        return Readings(
            bridge = bridge,
            climateOn = onOff(CLIMATE_ON),
            autoOn = onOff(AUTO_STATUS),
            batteryPct = n(LiveCatalog.SOC_SHOWN) ?: n(LiveCatalog.SOC_USABLE),
            setC = n(LiveCatalog.DRIVER_SET),
            outsideC = n(LiveCatalog.OUTSIDE),
        )
    }

    /**
     * Pure: a reading taken directly from the bridge just before the AUTO press: 1 is on, 0 is off, anything else
     * (a failed read included) is unknown. Only an explicit 0 lets AUTO be pressed (ICC_ECCAUTOREQ is a toggle).
     */
    fun explicitOnOff(raw: String?): Boolean? = when (raw?.trim()?.toDoubleOrNull()) {
        1.0 -> true
        0.0 -> false
        else -> null
    }

    /** Pure: [r] with the climate and AUTO readings replaced by the ones read just now (null: unknown). */
    fun withFreshClimate(r: Readings, climateOn: Boolean?, autoOn: Boolean?): Readings =
        r.copy(climateOn = climateOn, autoOn = autoOn)

    /** What to do at the start: press AUTO (only when it reads off), and a hint for the owner. */
    data class StartPlan(val pressAuto: Boolean, val hint: String?)

    /** Pure: AUTO is pressed only when it reads off; unknown is left alone (a toggle sent blind could turn it off). */
    fun startPlan(r: Readings): StartPlan = when {
        !r.bridge -> StartPlan(false, HINT_NO_BRIDGE)
        r.autoOn == false -> StartPlan(true, null)
        r.autoOn == null -> StartPlan(false, HINT_AUTO_UNKNOWN)
        r.climateOn == false -> StartPlan(false, HINT_CLIMATE_OFF)
        else -> StartPlan(false, null)
    }

    data class Status(val phase: Phase, val warnings: List<Warning> = emptyList())

    /**
     * Pure: one guard check while dog mode runs. Not parked (unknown included): [Phase.EXIT]. Otherwise a warning for
     * each problem: the bridge missing, the climate reading off (or, after [READ_GRACE_MS], no reading that says it is
     * on: neither the climate's own nor AUTO on), the battery below [batteryMin] %, the gear reading missing
     * ([gearLost], for up to [GEAR_LOST_MS]).
     */
    fun guard(phase: Phase, parked: Boolean, r: Readings, batteryMin: Int, sinceStartMs: Long, gearLost: Boolean = false): Status {
        if (phase == Phase.IDLE || phase == Phase.EXIT) return Status(phase)
        if (!parked) return Status(Phase.EXIT)
        val w = buildList {
            if (!r.bridge) add(Warning.CANT_CHECK)
            else if (r.climateOn == false) add(Warning.CLIMATE_OFF)
            else if (r.climateOn == null && r.autoOn != true && sinceStartMs >= READ_GRACE_MS) add(Warning.CANT_CHECK)
            if (r.batteryPct != null && r.batteryPct < batteryMin) add(Warning.BATTERY_LOW)
            if (gearLost) add(Warning.GEAR_LOST)
        }
        return Status(if (w.isEmpty()) Phase.ACTIVE else Phase.WARNING, w)
    }

    /**
     * The big message, with warnings the banner, and [note] (a neutral line while the climate readings are missing).
     * "The climate is on" is said only when the climate reads on and nothing is wrong.
     */
    data class Message(val headline: String, val banner: String?, val note: String? = null)

    fun message(warnings: List<Warning>, r: Readings): Message = when {
        warnings.isNotEmpty() -> Message(MESSAGE_WARNING, warnings.joinToString(" · ") { it.banner })
        r.climateOn == true -> Message(MESSAGE, null)
        r.climateOn == null && r.autoOn != true -> Message(MESSAGE_WARNING, null, CHECKING)
        else -> Message(MESSAGE_WARNING, null)
    }

    /** Pure: the battery threshold kept in its range. */
    fun batteryMin(v: Int): Int = v.coerceIn(BATTERY_MIN_RANGE.first, BATTERY_MIN_RANGE.last)

    /** Pure: "Dog mode on for 12 min" / "1 h 05 min" ("just started" under a minute). */
    fun elapsed(ms: Long): String {
        val min = (ms.coerceAtLeast(0) / 60_000).toInt()
        return when {
            min < 1 -> "Dog mode just started"
            min < 60 -> "Dog mode on for $min min"
            else -> String.format(Locale.ROOT, "Dog mode on for %d h %02d min", min / 60, min % 60)
        }
    }

    /** Pure: the main temperature: the car's set temperature when it reads, else outside. Null: neither. */
    fun mainTemp(r: Readings): Pair<String, Double>? =
        r.setC?.let { "Set to" to it } ?: r.outsideC?.let { "Outside" to it }

    /** Pure: the climate status in words. */
    fun climateText(r: Readings): String = when {
        r.climateOn == false -> "Off"
        r.climateOn == true && r.autoOn == true -> "On · AUTO"
        r.climateOn == true -> "On"
        r.autoOn == true -> "AUTO"
        else -> "—"
    }

    /**
     * Pure: the layout's slow drift against burn-in, in dp from the centre: two sines of 7 and 11 minutes, so the text
     * never sits in one place for long and never jumps.
     */
    fun drift(ms: Long, amplitude: Float = 28f): Pair<Float, Float> {
        val t = ms.toDouble()
        val x = sin(2 * PI * t / 420_000.0) * amplitude
        val y = sin(2 * PI * t / 660_000.0 + 1.0) * amplitude
        return x.toFloat() to y.toFloat()
    }
}

/**
 * Phone push alerts for dog mode: a later step. TODO(dog-mode-push): send the warnings to the owner's paired phone
 * (server command relay) when [warn] is called; for now nothing is sent and the warning only shows on the car's screens.
 */
fun interface DogModeAlerts { fun warn(warnings: List<DogModeLogic.Warning>) }

/** Dog mode's runtime: its state (both screens follow it), the guard, logging. */
object DogMode {
    private const val TAG = "DogMode"
    private const val PREFS = "dog_mode"
    private const val KEY_BATTERY_MIN = "battery_min"

    data class State(
        val phase: DogModeLogic.Phase = DogModeLogic.Phase.IDLE,
        val warnings: List<DogModeLogic.Warning> = emptyList(),
        val startedAt: Long = 0L,
        val readings: DogModeLogic.Readings = DogModeLogic.Readings(bridge = false),
        val hint: String? = null,
        /** Why it last ended (for the main screen's toast); null while running. */
        val endedBy: String? = null,
    ) {
        val active: Boolean get() = phase == DogModeLogic.Phase.ACTIVE || phase == DogModeLogic.Phase.WARNING
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val active: Boolean get() = _state.value.active
    /** Running or just starting (camping mode stays off meanwhile). */
    val busy: Boolean get() = active || starting

    /** Phone push alerts: a later step (see [DogModeAlerts]). */
    @Volatile var alerts: DogModeAlerts = DogModeAlerts { /* TODO(dog-mode-push): push to the owner's phone */ }

    private var scope: CoroutineScope? = null
    private var guardJob: Job? = null
    private var liveHandle: AutoCloseable? = null
    private val lock = Any()
    /** A start is under way (reading and maybe pressing AUTO): a second start returns at once, so AUTO is never pressed twice. */
    @Volatile private var starting = false

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Dog mode: $m") }
    }

    fun batteryMin(context: Context): Int = DogModeLogic.batteryMin(
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_BATTERY_MIN, DogModeLogic.DEFAULT_BATTERY_MIN))

    fun setBatteryMin(context: Context, v: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_BATTERY_MIN, DogModeLogic.batteryMin(v)).apply()
    }

    /** The head unit's gear for dog mode (null: unknown, stale, moving or Demo), the same rule as the bridge's writes. */
    fun gear(): Gear? = runCatching {
        val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
        VhalBridge.writeGear(v, at?.let { SystemClock.elapsedRealtime() - it }, org.oceanlive.nova.Demo.on.value)
    }.getOrNull()

    /** The head unit's last gear and speed as they are (see [DogModeLogic.parking]). */
    private fun parking(write: Gear?): DogModeLogic.Parking {
        val v = runCatching { org.oceanlive.nova.CarFeed.lastHeadUnitVehicle().first }.getOrNull()
        return DogModeLogic.parking(write, v?.gear, v?.speedCentiKmh, demo())
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    /** Null when dog mode may start now, otherwise what to tell the owner. Safe on the main thread (no bridge call). */
    fun mayStart(): String? = DogModeLogic.mayStart(gear(), demo(), CampingMode.busy)

    /**
     * Starts dog mode (off the main thread: it asks the bridge and may press AUTO). Returns null when it runs, otherwise
     * why not. The caller then opens ui/DogModeActivity.
     */
    fun start(context: Context): String? {
        DogModeLogic.mayStart(gear(), demo(), CampingMode.busy)?.let { log("start refused: $it"); return it }
        synchronized(lock) {
            if (_state.value.active || starting) return null
            starting = true
        }
        try {
            // looked at again now that camping mode can see this start: never both
            if (CampingMode.busy) { log("start refused: ${DogModeLogic.CAMPING_ON}"); return DogModeLogic.CAMPING_ON }
            return startOnce(context)
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    /** Reads [prop] from the bridge now (off the main thread): on, off, or null when it can't be read. */
    private fun readNow(prop: String): Boolean? = runCatching {
        val p = VhalProps.byName[prop] ?: return@runCatching null
        (VhalBridge.read(p) as? VhalBridge.Result.Ok)?.let { DogModeLogic.explicitOnOff(it.value) }
    }.getOrNull()

    private fun startOnce(context: Context): String? {
        val bridge = VhalBridge.available()
        // AUTO and climate are read straight from the bridge just before deciding: an older LiveCarData value could
        // say AUTO is off after the owner turned it on, and pressing the toggle then would turn it off.
        val live = DogModeLogic.readings(bridge, LiveCarData.values.value)
        val r = if (bridge) DogModeLogic.withFreshClimate(live, readNow(DogModeLogic.CLIMATE_ON), readNow(DogModeLogic.AUTO_STATUS))
            else DogModeLogic.withFreshClimate(live, null, null)
        val plan = DogModeLogic.startPlan(r)
        var hint = plan.hint
        if (plan.pressAuto) {
            val res = VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1)
            log("AUTO read off: pressed AUTO -> ${res.text()}")
            if (res is VhalBridge.Result.Err) hint = "Couldn't turn AUTO on (${res.message}). Check the climate on the car's screen."
        } else log("start: AUTO ${r.autoOn ?: "unknown"}, climate ${r.climateOn ?: "unknown"}; nothing pressed")
        val min = batteryMin(context)
        synchronized(lock) {
            if (_state.value.active) return null
            if (liveHandle == null) liveHandle = LiveCarData.subscribe()      // keep the readings coming while it runs
            val now = SystemClock.elapsedRealtime()
            _state.value = State(DogModeLogic.Phase.ACTIVE, emptyList(), now, r, hint)
            log("started (battery warning below $min%)")
            val s = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it }
            guardJob = s.launch { guardLoop(context.applicationContext) }
        }
        return null
    }

    /** Ends dog mode ([why] for the log). Never touches the climate. */
    fun stop(why: String) {
        synchronized(lock) {
            if (!_state.value.active) return
            guardJob?.cancel(); guardJob = null
            liveHandle?.close(); liveHandle = null
            _state.value = State(DogModeLogic.Phase.IDLE, endedBy = why)
            log("ended: $why (climate left as it is)")
        }
    }

    private suspend fun guardLoop(context: Context) {
        var lastGuard = Long.MIN_VALUE / 2
        var lastWarnings: List<DogModeLogic.Warning> = emptyList()
        var lostSince: Long? = null
        while (kotlin.coroutines.coroutineContext.isActive) {
            val now = SystemClock.elapsedRealtime()
            val cur = _state.value
            if (!cur.active) return
            val where = parking(gear())
            if (where == DogModeLogic.Parking.LEFT) { stop(DogModeLogic.ENDED_LEFT_PARK); return }
            val lost = where == DogModeLogic.Parking.LOST
            val since = if (lost) lostSince ?: now else null
            val changed = (since == null) != (lostSince == null)
            lostSince = since
            if (since != null && now - since >= DogModeLogic.GEAR_LOST_MS) { stop(DogModeLogic.ENDED_NO_GEAR); return }
            if (changed || now - lastGuard >= DogModeLogic.GUARD_MS) {
                lastGuard = now
                val r = DogModeLogic.readings(VhalBridge.available(), LiveCarData.values.value)
                val s = DogModeLogic.guard(cur.phase, true, r, batteryMin(context), now - cur.startedAt, gearLost = lost)
                synchronized(lock) {
                    if (_state.value.active) _state.value = _state.value.copy(phase = s.phase, warnings = s.warnings, readings = r)
                }
                if (s.warnings != lastWarnings) {
                    log(if (s.warnings.isEmpty()) "all clear" else "warning: ${s.warnings.joinToString { it.banner }}")
                    if (s.warnings.isNotEmpty()) runCatching { alerts.warn(s.warnings) }
                    lastWarnings = s.warnings
                }
            }
            delay(DogModeLogic.PARK_CHECK_MS)
        }
    }

    /** Back to idle without logging (tests). */
    internal fun resetForTest() {
        guardJob?.cancel(); guardJob = null; liveHandle?.close(); liveHandle = null
        scope?.cancel(); scope = null
        synchronized(lock) { starting = false }
        _state.value = State()
    }
}

package org.oceanlive.nova.icc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.oceanlive.nova.link.Gear
import java.util.Locale

/**
 * Camping mode (Settings, "Camping mode"; ICC only): for resting or sleeping in the parked car. While it is on,
 * Driftwood keeps the screen awake (the [CampingChip] and [CampingScreen] windows hold FLAG_KEEP_SCREEN_ON) and asks
 * once, at the start, for climate AUTO the way dog mode does. It then watches the car and turns itself off.
 *
 * By itself the car powers down when its body computer decides (about 10 minutes in Park). The optional "Keep the car
 * on" uses the car's own Workshop Mode, only in the owner's build, only through icc/GatedWrites.kt (the single writer),
 * locked until its test in the car is done, and only with the owner's confirmation at each start.
 * The other options (screen off, lights, sounds, fresh air, dry mode) are in icc/CampingCar.kt and
 * icc/CampingScreen.kt. Camping mode never repeats climate writes to look "busy" to the car.
 *
 * Rules:
 * - Only after the agreement ([CampingModeLogic.AGREEMENT_VERSION], saved on the car; a new text version asks again).
 * - Park only: the head unit's own known P at speed 0, never Demo ([VhalBridge.writeGear], through [DogMode.gear]);
 *   unknown is not Park. Checked here, in the runtime, not only on the screen.
 * - Turns itself off when: the car leaves Park (at once when the car itself says so or it moves), the gear reading is lost
 *   for [CampingModeLogic.NO_GEAR_CHECKS] seconds, the bridge or its power reading fails twice in a row, the car reports it
 *   is powering down, the high-voltage battery falls below the owner's floor (default 20 %, 10-50), the 12 V battery
 *   reads below [CampingModeLogic.V12_FLOOR] (when it can be read; while the car is kept on it must be readable), the
 *   owner's hours are over (default 10, 1-24), or the AUTO press at the start fails. It never retries: once off, the
 *   owner starts it again.
 * - Whatever ended it, everything it changed is put back ([CampingCar.putBack]), again and again until the car reads it
 *   back, and the owner is told when that takes long; what has to be put back is saved on the car, so a restart of
 *   Driftwood still does it ([atServiceStart]).
 * - An end that isn't the owner's own (nor driving off) stays on the screen until he has seen it, also when a restart of
 *   Driftwood cut camping mode off in the night (a mark is saved while it runs). It never starts again by itself.
 * - Never together with dog mode: each refuses to start while the other runs.
 * - Without the vehicle-data bridge (most cars) nothing can be watched or changed: then it only darkens the screen and
 *   mutes Driftwood's own sound, doesn't keep the screen awake, and says so.
 * - The one write in this file is the AUTO press through [VhalBridge.writeClimate] (sent only when AUTO reads an
 *   explicit 0, as in dog mode). Reads: LiveCarData (battery, 12 V) and read-only power-state entries of [VhalProps].
 * - Every start, end and power-state change goes to the Drive log ([DriveLog]), which stays on the car.
 *
 * Pure logic: [CampingModeLogic] (CampingModeTest). Runtime: [CampingMode].
 */
object CampingModeLogic {
    /** Raise this whenever [agreementText] changes in meaning: everyone is asked to agree again. */
    const val AGREEMENT_VERSION = 4

    const val AGREEMENT_TITLE = "Camping mode: please read"
    /** Pure: the agreement; [keepOn]: with what "Keep the car on" means (only the owner's build has it: [CampingMode.canKeepOn]). */
    fun agreementText(keepOn: Boolean): String = listOfNotNull(
        "Camping mode is for resting in your parked car. While it's on, Driftwood keeps its screen awake and asks the " +
            "car to keep the climate running on AUTO. It only works in Park. In a car without Driftwood's vehicle-data " +
            "connection it only darkens the screen and mutes Driftwood: it watches no battery and controls no climate.",
        "The car decides by itself when to power down, usually after about 10 minutes. " +
            (if (keepOn) "Unless \"Keep the car on\" is switched on and working, " else "") +
            "Driftwood can't keep your car on: the climate and the screens can stop at any time, without warning.",
        ("\"Keep the car on\" uses the car's own Workshop Mode. Workshop Mode keeps the car powered with no limit other " +
            "than Driftwood's automatic stops. If Driftwood crashes or loses its connection to the car, those stops " +
            "don't work and the car can stay on until its batteries are empty. When Driftwood runs again it tells you if " +
            "Workshop Mode is still on. Check it yourself before you leave the car.").takeIf { keepOn },
        ("Workshop Mode is made for work on the car. It may release the car's park lock, so the car could roll. Use " +
            "\"Keep the car on\" only on level ground with the parking brake on. Driftwood asks you to confirm that each time.").takeIf { keepOn },
        "Camping mode uses your car's batteries: the high-voltage battery that drives the car, and the 12 V battery " +
            "that starts it. Your car can end up with a flat or very low battery, or may not start.",
        "Driftwood turns camping mode off when the car leaves Park, when the battery reaches the minimum you set, when " +
            "the 12 V battery reads low, after the number of hours you set, or when it loses its connection to the car. " +
            "These checks can be wrong or late. They are not a promise.",
        "Keep fresh air coming in: leave a window slightly open or the ventilation on, and follow Fisker's owner's " +
            "manual. Driftwood's fresh-air check only reads the car's air setting. It doesn't measure the air.",
        "If you mute the car's sounds, you may not hear its chimes and alerts. Driftwood turns them back on when " +
            "camping mode ends. That can take a few seconds, or longer if it lost its connection to the car. Check them " +
            "before you drive.",
        "Never use camping mode to leave children, pets or anyone who needs care alone in the car.",
        "You use camping mode at your own risk. Ocean Live LLC is not responsible for a dead, flat or damaged battery, " +
            "towing, damage to your car, or any other loss that comes from using it.",
        "Try it in your driveway first.",
    ).joinToString("\n\n")
    const val AGREE_CHECKBOX = "I have read this and I agree"

    const val GUARD_MS = 5_000L
    /** How often the gear is looked at (local: the head unit's last reading, no bridge call). */
    const val PARK_CHECK_MS = 1_000L
    /**
     * A low or missing battery reading, or a missing connection, must be seen this many guard checks in a row (10 s)
     * before it ends camping.
     */
    const val CONFIRM_CHECKS = 2
    /** The gear unknown for this many looks in a row (about 10 s) ends camping: one missed answer in the night doesn't. */
    const val NO_GEAR_CHECKS = 10
    /** The 12 V battery unread for this many checks (about 10 s): the owner is told that nothing watches it. */
    const val NO_V12_HINT_CHECKS = 3
    /** While the car is kept on, the 12 V battery must be readable: this many checks without it (1 min) end camping. */
    const val NO_V12_CHECKS = 12
    const val DEFAULT_SOC_FLOOR = 20
    val SOC_FLOOR_RANGE = 10..50
    /** The 12 V battery below this (volts) ends camping. While the car is on its DC-DC keeps it near 13-14 V. */
    const val V12_FLOOR = 12.0

    /** FISKER_POWER_MODE values (Fisker's VehiclePowerMode) that mean the car is powering down or off. */
    val POWERING_DOWN = setOf(0, 1, 15)          // OFF, STANDBY, SHUTDOWN

    const val NEED_AGREEMENT = "Read and agree to camping mode's terms first"
    const val PARK_ONLY = "Camping mode works in Park"
    const val NO_DEMO = "Camping mode needs the real car, not Demo"
    const val DOG_ON = "Dog mode is on. End it first"
    const val NO_BRIDGE = "Camping mode needs Driftwood's vehicle-data connection, so it can watch the battery"
    const val NO_SOC = "Driftwood can't read the battery right now, so camping mode can't watch it"
    const val V12_LOW = "The 12 V battery reads low. Camping mode stays off"
    const val RESTORING = "Driftwood is still putting the car's settings back after the last time. Try again in a moment"
    const val LIMITED_NOTHING = "Without Driftwood's vehicle-data connection, camping mode can only darken the screen and " +
        "mute Driftwood. Switch one of them on first"
    /** Shown while it runs without the bridge. */
    const val LIMITED_HINT = "No vehicle-data connection: Driftwood only darkens the screen and mutes itself. It isn't " +
        "watching the battery, and it can't change the climate, the lights or the car's sounds. The car can power down by itself."

    const val ENDED_LEFT_PARK = "the car left Park"
    const val ENDED_NO_GEAR = "Driftwood lost the gear reading"
    const val ENDED_BRIDGE = "Driftwood lost its connection to the car"
    const val ENDED_POWER_DOWN = "the car is powering down"
    const val ENDED_NO_SOC = "Driftwood lost the battery reading"
    const val ENDED_LOW_SOC = "the battery reached your minimum"
    const val ENDED_LOW_12V = "the 12 V battery read low"
    const val ENDED_NO_12V = "Driftwood lost the 12 V battery reading"
    const val ENDED_MAX_HOURS = "your time limit was reached"
    const val ENDED_AUTO_FAILED = "the climate command failed"
    const val ENDED_BY_OWNER = "turned off"
    const val ENDED_GUARD_FAILED = "Driftwood's battery check stopped working"
    const val ENDED_RESTARTED = "Driftwood restarted"
    const val ENDED_CAR_OFF = "the car powered down"

    const val HINT_AUTO_UNKNOWN = "Driftwood couldn't read climate AUTO. Check the climate on the car's screen."
    const val HINT_NO_V12 = "The 12 V battery can't be read: Driftwood isn't watching it."
    const val HINT_CLIMATE_OFF = "Climate reads off. Turn it on on the car's climate screen if you want it."
    /** Said when camping ends: Driftwood has no climate-off command, so the owner is told. */
    const val CLIMATE_LEFT_ON = "The climate is left as it is; turn it off on the climate screen to save battery."

    fun agreed(storedVersion: Int): Boolean = storedVersion == AGREEMENT_VERSION

    fun socFloor(v: Int): Int = v.coerceIn(SOC_FLOOR_RANGE.first, SOC_FLOOR_RANGE.last)

    fun parked(gear: Gear?, demo: Boolean): Boolean = !demo && gear == Gear.P

    /** Whether the car still stands in Park, while camping mode runs. */
    enum class Park { IN, LEFT, UNKNOWN }

    /**
     * Pure: [gear] is [DogMode.gear] (null: unknown, stale, not standing still, Demo); [shown] and [speedCentiKmh] the head
     * unit's last fresh reading (null: none), [confirmed] whether the car itself says that gear now
     * ([HeadUnit.gearConfirmed]). LEFT only when the car moves or says so: the Car API's old D isn't driving off. This only
     * decides when camping mode ends; what may be written still needs [parked].
     */
    fun park(gear: Gear?, shown: Gear?, speedCentiKmh: Int?, confirmed: Boolean): Park = when {
        gear == Gear.P -> Park.IN
        speedCentiKmh != null && speedCentiKmh > HeadUnit.MOVING_CENTI_KMH -> Park.LEFT
        confirmed && (shown == Gear.D || shown == Gear.R || shown == Gear.N) -> Park.LEFT
        else -> Park.UNKNOWN
    }

    /** Pure: why one look at the gear ends camping mode, or null. [unknownLooks]: looks in a row, this one included, that were UNKNOWN. */
    fun parkEnds(p: Park, demo: Boolean, unknownLooks: Int): String? = when {
        demo -> ENDED_NO_GEAR
        p == Park.LEFT -> ENDED_LEFT_PARK
        p == Park.UNKNOWN && unknownLooks >= NO_GEAR_CHECKS -> ENDED_NO_GEAR
        else -> null
    }

    /**
     * Pure: what stays on the screen after an end the owner may have slept through; null: his own Off, or driving off.
     * [limited]: nothing was watched and the climate wasn't touched anyway.
     */
    fun endNotice(why: String, limited: Boolean): String? = when {
        why == ENDED_BY_OWNER || why == ENDED_LEFT_PARK -> null
        limited -> "Camping mode ended: $why."
        else -> "Camping mode ended: $why. Driftwood isn't watching the battery any more. $CLIMATE_LEFT_ON"
    }

    /** Pure: a moment that can still be told apart after a restart of the car's screen: which start of Android ([boot]), and when in it. */
    fun stamp(boot: String, elapsedMs: Long): String = "$boot;$elapsedMs"
    /** Pure: [stamp]'s time when it was in this start of Android ([boot]); null: an earlier one, or no stamp. */
    fun stampTime(s: String?, boot: String): Long? = s?.split(';')?.takeIf { it.size == 2 && it[0] == boot }?.get(1)?.toLongOrNull()

    /** Pure: null when camping mode may start now, otherwise what to tell the owner. */
    fun mayStart(agreed: Boolean, gear: Gear?, demo: Boolean, dogActive: Boolean, bridge: Boolean,
                 soc: Double?, v12: Double?, floor: Int): String? = when {
        !agreed -> NEED_AGREEMENT
        demo -> NO_DEMO
        gear != Gear.P -> PARK_ONLY
        dogActive -> DOG_ON
        !bridge -> NO_BRIDGE
        soc == null -> NO_SOC
        soc <= socFloor(floor) -> "The battery is at ${soc.toInt()}%, at or below your ${socFloor(floor)}% minimum"
        v12 != null && v12 < V12_FLOOR -> V12_LOW
        else -> null
    }

    /**
     * Pure: the start without the vehicle-data bridge: Park, the agreement, and at least one of the two things that work
     * then (the dark screen, Driftwood's own mute). Keeping the car on is never tried: nothing could watch it.
     */
    fun mayStartLimited(agreed: Boolean, gear: Gear?, demo: Boolean, dogActive: Boolean, o: CampingOptions): String? = when {
        !agreed -> NEED_AGREEMENT
        demo -> NO_DEMO
        gear != Gear.P -> PARK_ONLY
        dogActive -> DOG_ON
        o.keepOn -> NO_BRIDGE
        !o.screenOff && !o.quiet -> LIMITED_NOTHING
        else -> null
    }

    /** Pure: what still works without the bridge: everything that needs the car is off. */
    fun limited(o: CampingOptions): CampingOptions =
        CampingOptions(keepOn = false, screenOff = o.screenOff, lightsOff = false, quiet = o.quiet, freshAir = false,
            dryMinutes = 0, maxHours = o.maxHours)

    fun timeUp(elapsedMs: Long, maxHours: Int): Boolean = elapsedMs >= CampingCarLogic.maxHours(maxHours) * 3_600_000L

    /** Pure: whoever ended it is awake: the owner's Off. Only then may recirculation come back ([CampingCar.putBack]). */
    fun ownerAwake(reason: String): Boolean = reason == ENDED_BY_OWNER

    /**
     * What one guard check sees. [powerMode]: FISKER_POWER_MODE (null: the read failed). [keptOn]: Workshop Mode was
     * asked for, so the 12 V battery must be readable.
     */
    data class Check(
        val bridge: Boolean,
        val powerMode: Int?,
        val soc: Double?,
        val v12: Double?,
        val floor: Int,
        val elapsedMs: Long = 0L,
        val maxHours: Int = CampingCarLogic.DEFAULT_MAX_HOURS,
        val keptOn: Boolean = false,
    )

    /** Readings seen wrong in a row (a single odd reading doesn't end camping; two do). */
    data class Counters(val lowSoc: Int = 0, val noSoc: Int = 0, val lowV12: Int = 0, val noV12: Int = 0, val noBridge: Int = 0)

    sealed interface Decision {
        data class Keep(val counters: Counters) : Decision
        data class End(val reason: String) : Decision
    }

    /**
     * Pure: one guard check (the gear is looked at on its own: [parkEnds]). The car powering down ends it at once, as does
     * the time limit; the bridge or the power-mode read failing, a low or missing battery or a low 12 V must repeat for
     * [CONFIRM_CHECKS] checks (one missed read doesn't end the night), a missing 12 V while the car is kept on for
     * [NO_V12_CHECKS].
     */
    fun guard(c: Check, prev: Counters): Decision {
        if (c.powerMode != null && c.powerMode in POWERING_DOWN) return Decision.End(ENDED_POWER_DOWN)
        if (timeUp(c.elapsedMs, c.maxHours)) return Decision.End(ENDED_MAX_HOURS)
        val noBridge = if (!c.bridge || c.powerMode == null) prev.noBridge + 1 else 0
        val noSoc = if (c.soc == null) prev.noSoc + 1 else 0
        val lowSoc = if (c.soc != null && c.soc < socFloor(c.floor)) prev.lowSoc + 1 else 0
        // while the car is kept on, a missing reading doesn't clear a low one
        val lowV12 = if (c.v12 != null && c.v12 < V12_FLOOR) prev.lowV12 + 1 else if (c.v12 == null && c.keptOn) prev.lowV12 else 0
        val noV12 = if (c.keptOn && c.v12 == null) prev.noV12 + 1 else 0
        return when {
            noBridge >= CONFIRM_CHECKS -> Decision.End(ENDED_BRIDGE)
            noSoc >= CONFIRM_CHECKS -> Decision.End(ENDED_NO_SOC)
            lowSoc >= CONFIRM_CHECKS -> Decision.End(ENDED_LOW_SOC)
            lowV12 >= CONFIRM_CHECKS -> Decision.End(ENDED_LOW_12V)
            noV12 >= NO_V12_CHECKS -> Decision.End(ENDED_NO_12V)
            else -> Decision.Keep(Counters(lowSoc, noSoc, lowV12, noV12, noBridge))
        }
    }

    /** Pure: the AUTO press at the start, as dog mode: only when AUTO reads an explicit off; unknown is left alone. */
    data class StartPlan(val pressAuto: Boolean, val hint: String?)

    fun startPlan(autoOn: Boolean?, climateOn: Boolean?): StartPlan = when {
        autoOn == false -> StartPlan(true, null)
        autoOn == null -> StartPlan(false, HINT_AUTO_UNKNOWN)
        climateOn == false -> StartPlan(false, HINT_CLIMATE_OFF)
        else -> StartPlan(false, null)
    }

    /** Pure: battery used since the start, in whole percent (never below 0). Null when either reading is missing. */
    fun used(startSoc: Double?, soc: Double?): Int? =
        if (startSoc == null || soc == null) null else kotlin.math.round(startSoc - soc).toInt().coerceAtLeast(0)

    /** Pure: "12 min" / "1 h 05 min" ("under a minute"). */
    fun elapsed(ms: Long): String {
        val min = (ms.coerceAtLeast(0) / 60_000).toInt()
        return when {
            min < 1 -> "under a minute"
            min < 60 -> "$min min"
            else -> String.format(Locale.ROOT, "%d h %02d min", min / 60, min % 60)
        }
    }

    /** Pure: the status chip's text. */
    fun chipText(sinceMs: Long, used: Int?, soc: Double?): String = buildString {
        append("Camping · ").append(elapsed(sinceMs))
        used?.let { append(" · used ").append(it).append('%') }
        soc?.let { append(" · ").append(it.toInt()).append('%') }
    }
}

/** Camping mode's runtime: its state, the guard, the chip and the dark screen, putting everything back, logging. */
object CampingMode {
    private const val TAG = "CampingMode"
    private const val PREFS = "camping_mode"
    private const val KEY_AGREED = "agreed_version"
    private const val KEY_FLOOR = "soc_floor"
    private const val KEY_KEEP_ON = "keep_on"
    private const val KEY_SCREEN_OFF = "screen_off"
    private const val KEY_LIGHTS_OFF = "lights_off"
    private const val KEY_QUIET = "quiet"
    private const val KEY_FRESH_AIR = "fresh_air"
    private const val KEY_DRY = "dry_minutes"
    private const val KEY_HOURS = "max_hours"
    /** Set while camping mode runs ([CampingModeLogic.stamp] of its start; "~" before it: without the bridge); found at a start: it was cut off. */
    private const val KEY_RUNNING = "running"
    /** How and when it last ended, and the notice about it until the owner has seen it. */
    private const val KEY_ENDED = "ended_by"
    private const val KEY_ENDED_AT = "ended_at"
    private const val KEY_NOTICE = "notice"
    /** What has to be put back ([CampingBefore.encode]); empty when nothing has. */
    private const val KEY_BEFORE = "put_back"
    private const val POWER_MODE = "FISKER_POWER_MODE"
    /** Read for the Drive log only (their values' meaning is not confirmed on the car). */
    private val LOGGED = listOf("FISKER_BUS1_BCM_KL15_OFF_ANNOUNCEMENT", "FISKER_BUS1_BCM_PWRMOD", "FISKER_BUS1_BCM_PWRSAVEOUTPCMD")
    /** Putting back is tried this often, then every [PUT_BACK_SLOW_MS] until it is done. */
    private const val PUT_BACK_MS = 5_000L
    private const val PUT_BACK_FAST_TRIES = 12
    private const val PUT_BACK_SLOW_MS = 60_000L
    /** Still not back after this many tries: the owner is told (a message, and Settings until it is). */
    private const val PUT_BACK_TELL_TRIES = 3
    /** The climate's toggles are only put back this soon after the end (later the owner may have changed them). */
    private const val CLIMATE_BACK_MS = 60_000L

    data class State(
        val active: Boolean = false,
        val startedAt: Long = 0L,
        val startSoc: Double? = null,
        val soc: Double? = null,
        val v12: Double? = null,
        val powerMode: Int? = null,
        val hint: String? = null,
        /** Why it last ended (null while running or before the first run). */
        val endedBy: String? = null,
        /** What this run was started with. */
        val options: CampingOptions = CampingOptions(),
        /** Running without the vehicle-data bridge. */
        val limited: Boolean = false,
        /** Each part's state in words (kept after the end until the next start). */
        val lines: Map<CampingPart, CampingLine> = emptyMap(),
        /** Something the owner should see now (the screen woke for it). */
        val warning: String? = null,
        /** Ended, but not everything is back yet (Driftwood keeps trying). */
        val restoring: Boolean = false,
        /** After the end: what isn't back yet, or that the car may still be told not to power down. */
        val after: String? = null,
        /** How it ended, on the screen until the owner has seen it ([CampingModeLogic.endNotice]). */
        val notice: String? = null,
        /** The 12 V battery hasn't been read for a while: its floor isn't watched. */
        val noV12: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val active: Boolean get() = _state.value.active
    /** Running or just starting (dog mode stays off meanwhile). */
    val busy: Boolean get() = active || starting

    private var scope: CoroutineScope? = null
    private var guardJob: Job? = null
    private var tickJob: Job? = null
    private var restoreJob: Job? = null
    private var liveHandle: AutoCloseable? = null
    private val lock = Any()
    @Volatile private var starting = false
    /** Counts the runs, so that work left over from an earlier one stops. */
    @Volatile private var session = 0L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var app: Context? = null
    @Volatile private var car: CampingCar? = null
    /** When the last run ended, on this start's clock (null: before it, or not known): [CampingCarLogic.late]. */
    @Volatile private var endedAt: Long? = null
    /** What the last run left behind was looked at (once per process), or a new run made it void. */
    private var endLoaded = false

    /** This start of Android: the kernel's boot id (wall-clock fallback), as BackButtonService keeps it. */
    private val bootId: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000).toString()
    }

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Camping mode: $m") }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The owner's build has its own text, so agreeing to the public one doesn't count for it (nor the other way round). */
    private fun agreedKey(): String = if (canKeepOn) "${KEY_AGREED}_owner" else KEY_AGREED

    fun agreed(c: Context): Boolean = CampingModeLogic.agreed(prefs(c).getInt(agreedKey(), 0))

    /** The owner ticked the box and tapped Agree: saves the current agreement version. */
    fun agree(c: Context) {
        prefs(c).edit().putInt(agreedKey(), CampingModeLogic.AGREEMENT_VERSION).apply()
        log("agreement version ${CampingModeLogic.AGREEMENT_VERSION} accepted")
    }

    fun socFloor(c: Context): Int = CampingModeLogic.socFloor(prefs(c).getInt(KEY_FLOOR, CampingModeLogic.DEFAULT_SOC_FLOOR))
    fun setSocFloor(c: Context, v: Int) { prefs(c).edit().putInt(KEY_FLOOR, CampingModeLogic.socFloor(v)).apply() }

    /** Keeping the car on is offered only in the owner's build (GatedWrites refuses it elsewhere anyway). */
    val canKeepOn: Boolean get() = GatedWrites.ownerBuild()
    /** Why it can't be used yet (null: it can). */
    val keepOnLocked: String? get() = GatedWrites.workshopLocked()

    fun options(c: Context): CampingOptions {
        val d = CampingOptions(); val p = prefs(c)
        return CampingOptions(
            keepOn = keepOnLocked == null && p.getBoolean(KEY_KEEP_ON, d.keepOn),
            screenOff = p.getBoolean(KEY_SCREEN_OFF, d.screenOff),
            lightsOff = p.getBoolean(KEY_LIGHTS_OFF, d.lightsOff),
            quiet = p.getBoolean(KEY_QUIET, d.quiet),
            freshAir = p.getBoolean(KEY_FRESH_AIR, d.freshAir),
            dryMinutes = CampingCarLogic.dryMinutes(p.getInt(KEY_DRY, d.dryMinutes)),
            maxHours = CampingCarLogic.maxHours(p.getInt(KEY_HOURS, d.maxHours)),
        )
    }

    fun setOptions(c: Context, o: CampingOptions) {
        prefs(c).edit().putBoolean(KEY_KEEP_ON, o.keepOn).putBoolean(KEY_SCREEN_OFF, o.screenOff)
            .putBoolean(KEY_LIGHTS_OFF, o.lightsOff).putBoolean(KEY_QUIET, o.quiet).putBoolean(KEY_FRESH_AIR, o.freshAir)
            .putInt(KEY_DRY, CampingCarLogic.dryMinutes(o.dryMinutes)).putInt(KEY_HOURS, CampingCarLogic.maxHours(o.maxHours)).apply()
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    private fun soc(live: Map<String, LiveCarData.Value>): Double? =
        live[LiveCatalog.SOC_SHOWN]?.number ?: live[LiveCatalog.SOC_USABLE]?.number
    private fun v12(live: Map<String, LiveCarData.Value>): Double? = live[LiveCatalog.V12_VOLTS]?.number

    private fun readInt(name: String): Int? = runCatching {
        (VhalBridge.read(name) as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.toInt()
    }.getOrNull()

    private fun readOnOff(name: String): Boolean? = runCatching {
        (VhalBridge.read(name) as? VhalBridge.Result.Ok)?.let { DogModeLogic.explicitOnOff(it.value) }
    }.getOrNull()

    /** A quick, main-thread-safe check for the screen (no bridge call): null when Start may be tried. */
    fun quickCheck(c: Context): String? = when {
        demo() -> CampingModeLogic.NO_DEMO
        DogMode.gear() != Gear.P -> CampingModeLogic.PARK_ONLY
        DogMode.busy -> CampingModeLogic.DOG_ON
        !agreed(c) -> CampingModeLogic.NEED_AGREEMENT
        else -> null
    }

    private fun scope(): CoroutineScope = synchronized(lock) { scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope = it } }

    /** The optional parts, with what is still to be put back from the last run (also one that a restart cut off). */
    private fun car(c: Context): CampingCar = car ?: synchronized(lock) {
        car ?: CampingCar(
            loaded = CampingBefore.decode(prefs(c).getString(KEY_BEFORE, null)),
            // saved before each change (commit: on the disk, not only in memory)
            save = { b -> prefs(c).edit().putString(KEY_BEFORE, b.encode()).commit() },
            now = { SystemClock.elapsedRealtime() },
            sleep = { Thread.sleep(it) },
            log = { log(it) },
            publish = { m -> _state.update { it.copy(lines = m) } },
        ).also { car = it }
    }

    /** Camping mode keeps the ambient lighting off (AmbientLightRunner sends nothing meanwhile). */
    val holdsAmbient: Boolean get() = car?.holdsAmbient ?: false

    /**
     * Starts camping mode. Off the main thread (it asks the bridge and may press AUTO). Null when it runs, otherwise
     * why not. Every condition is checked here, whatever the screen showed. [tap]: made in the tap that confirmed "Keep
     * the car on" for this start (GatedWrites.confirm); without it the car isn't kept on, whatever was switched on.
     */
    fun start(context: Context, tap: GatedWrites.Token? = null): String? {
        val c = context.applicationContext ?: context
        app = c
        synchronized(lock) {
            if (_state.value.active || starting) return null
            starting = true
        }
        try {
            finishLast(c)?.let { log("start refused: $it"); return it }
            val o = options(c).let { if (tap?.confirmed == true) it else it.copy(keepOn = false) }
            if (!VhalBridge.available()) return startLimited(c, o)
            val handle = LiveCarData.subscribe()
            var keep = false
            try {
                // the battery may take a moment to arrive after subscribing
                var live = LiveCarData.values.value
                var waited = 0L
                fun waiting() = soc(live) == null || (o.keepOn && v12(live) == null)
                while (waiting() && waited < 6_000L) { Thread.sleep(500); waited += 500; live = LiveCarData.values.value }
                val floor = socFloor(c)
                val why = CampingModeLogic.mayStart(agreed(c), DogMode.gear(), demo(), DogMode.busy, VhalBridge.available(), soc(live), v12(live), floor)
                if (why != null) { log("start refused: $why"); return why }
                val power = readInt(POWER_MODE) ?: run { log("start refused: power mode read failed"); return CampingModeLogic.NO_BRIDGE }
                if (power in CampingModeLogic.POWERING_DOWN) { log("start refused: power mode $power"); return "The car is powering down" }
                // AUTO and climate read straight from the bridge just before deciding (AUTO is a toggle)
                val plan = CampingModeLogic.startPlan(readOnOff(DogModeLogic.AUTO_STATUS), readOnOff(DogModeLogic.CLIMATE_ON))
                if (plan.pressAuto) {
                    // checked again right before the write: the gear may have changed while reading
                    if (!CampingModeLogic.parked(DogMode.gear(), demo())) { log("start refused: left Park"); return CampingModeLogic.PARK_ONLY }
                    val res = VhalBridge.writeClimate(ClimateControl.Control.AUTO, 1)
                    log("AUTO read off: pressed AUTO -> ${res.text()}")
                    if (res is VhalBridge.Result.Err) return "Camping mode didn't start: ${CampingModeLogic.ENDED_AUTO_FAILED} (${res.message})"
                }
                val s = soc(live); val v = v12(live)
                val parts = car(c)
                parts.begin()
                val id = begin(c, handle, State(active = true, startedAt = SystemClock.elapsedRealtime(), startSoc = s, soc = s,
                    v12 = v, powerMode = power, hint = plan.hint, options = o),
                    "started: battery ${s?.toInt()}%, minimum $floor%, 12 V ${v ?: "unknown"}, power mode $power, $o" +
                        (plan.hint?.let { "; $it" } ?: "")) ?: return null
                keep = true
                // everything else only once the guard runs: whatever goes wrong from here ends in stop(), which undoes it
                scope().launch {
                    try {
                        parts.apply(o, agreed(c), tap, v12Known = v != null) { running(id) }
                        parts.snapshot()[CampingPart.KEEP_ON]?.let { if (it.warn && running(id)) warn(it.text) }
                    } catch (e: Throwable) {
                        runCatching { Log.w(TAG, "start failed", e) }
                        if (running(id)) stop(CampingModeLogic.ENDED_GUARD_FAILED)
                    }
                }
                return null
            } finally {
                if (!keep) handle.close()
            }
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    /** Without the bridge: the dark screen and Driftwood's own mute, Park watched, nothing in the car changed. */
    private fun startLimited(c: Context, o: CampingOptions): String? {
        CampingModeLogic.mayStartLimited(agreed(c), DogMode.gear(), demo(), DogMode.busy, o)?.let { log("start refused: $it (no bridge)"); return it }
        val l = CampingModeLogic.limited(o)
        begin(c, null, State(active = true, startedAt = SystemClock.elapsedRealtime(), hint = CampingModeLogic.LIMITED_HINT, options = l,
            limited = true), "started without the vehicle-data bridge: $l")
        return null
    }

    /** Camping mode runs from here: the state, the guard, then the chip, the dark screen and Driftwood's own mute. */
    private fun begin(c: Context, handle: AutoCloseable?, st: State, what: String): Long? {
        val sc = scope()
        val id = synchronized(lock) {
            if (_state.value.active) return null
            liveHandle = handle
            session++
            endLoaded = true
            _state.value = st
            log(what)
            // on the disk (not the main thread here): a restart of Driftwood in the night is told to the owner
            runCatching {
                prefs(c).edit().putString(KEY_RUNNING, (if (st.limited) "~" else "") + CampingModeLogic.stamp(bootId, st.startedAt))
                    .remove(KEY_ENDED).remove(KEY_ENDED_AT).remove(KEY_NOTICE).commit()
            }
            guardJob = sc.launch { guardLoop(c, st.limited) }
            session
        }
        if (st.options.quiet) quietSelf(true)
        runCatching { CampingChip.show(c) }
        if (st.options.screenOff) runCatching { CampingScreen.start(c, keepOn = !st.limited) }
        if (!running(id)) { CampingChip.show(c); CampingScreen.stop(); if (st.options.quiet) quietSelf(false) }   // ended meanwhile
        return id
    }

    private fun running(id: Long): Boolean = session == id && _state.value.active

    /** Driftwood's own voice (and its radio or file player, paused once) while camping mode is quiet. */
    private fun quietSelf(on: Boolean) {
        runCatching { org.oceanlive.nova.voice.VoiceTts.quiet = on }
        if (on) {
            runCatching { org.oceanlive.nova.voice.VoiceTts.stop() }
            main.post { runCatching { org.oceanlive.nova.bb.InApp.silence() } }     // also a station that is reconnecting
        }
    }

    /** Something the owner should see: on the chip, in Settings, and the dark screen wakes for it. */
    private fun warn(text: String) {
        log("warning: $text")
        _state.update { it.copy(warning = text) }
        runCatching { CampingChip.refresh() }
        runCatching { CampingScreen.wake() }
    }

    /**
     * Ends camping mode ([why] for the log and the screen) and puts back what it changed. The climate's AUTO is left
     * as it is.
     */
    fun stop(why: String) {
        val st = synchronized(lock) {
            if (!_state.value.active) return
            guardJob?.cancel(); guardJob = null
            tickJob?.cancel(); tickJob = null
            liveHandle?.close(); liveHandle = null
            val s = _state.value
            endedAt = SystemClock.elapsedRealtime()
            _state.update { it.copy(active = false, endedBy = why, warning = null, restoring = !s.limited, noV12 = false, notice = CampingModeLogic.endNotice(why, s.limited)) }
            val used = CampingModeLogic.used(s.startSoc, s.soc)
            log("ended: $why after ${CampingModeLogic.elapsed(SystemClock.elapsedRealtime() - s.startedAt)}" +
                (used?.let { ", used $it%" } ?: "") + " (climate left as it is)")
            s
        }
        runCatching { CampingScreen.stop() }
        if (st.options.quiet) quietSelf(false)
        val c = app ?: return
        val notice = CampingModeLogic.endNotice(why, st.limited)
        runCatching { saveEnd(c, why, endedAt, notice) }
        runCatching { CampingChip.show(c) }                          // gone, or the notice
        if (!st.limited) launchPutBack(c, why, CampingModeLogic.ownerAwake(why), workshop = true)
        else if (canKeepOn) runCatching { WorkshopPrompt.start(c) }      // it stood back while camping mode ran
        if (why != CampingModeLogic.ENDED_BY_OWNER && (notice == null || !CampingWindows.allowed(c))) {
            val more = if (st.limited) "" else " ${CampingModeLogic.CLIMATE_LEFT_ON}"
            main.post { runCatching { Toast.makeText(c, "Camping mode ended: $why.$more", Toast.LENGTH_LONG).show() } }
        }
    }

    // ---- how it ended ----

    private fun saveEnd(c: Context, why: String, at: Long?, notice: String?) {
        prefs(c).edit().remove(KEY_RUNNING).putString(KEY_ENDED, why).putString(KEY_ENDED_AT, at?.let { CampingModeLogic.stamp(bootId, it) })
            .putString(KEY_NOTICE, notice).apply()
    }

    /** The owner has seen how it ended (OK on the chip or in Settings), or drives. */
    fun dismissNotice(c: Context) {
        _state.update { it.copy(notice = null) }
        prefs(c).edit().remove(KEY_NOTICE).apply()
        CampingChip.show(c)
    }

    /** Whether the car stands in Park now: the head unit's last reading (no bridge call). */
    fun park(): CampingModeLogic.Park {
        val (v, at) = org.oceanlive.nova.CarFeed.lastHeadUnitVehicle()
        val now = v?.takeIf { at != null && SystemClock.elapsedRealtime() - at in 0..VhalBridge.GEAR_FRESH_MS }
        return CampingModeLogic.park(DogMode.gear(), now?.gear, now?.speedCentiKmh, now != null && now.gear == HeadUnit.confirmedGear)
    }

    /**
     * At the first start of this process: how the last run ended. When it was still running, a restart of Driftwood cut it
     * off (the owner is told: nothing watched the battery since), or the car powered down with it.
     */
    private fun loadLastEnd(c: Context) {
        synchronized(lock) {
            if (endLoaded || active || starting) return
            endLoaded = true
            val p = prefs(c)
            val running = p.getString(KEY_RUNNING, null)
            if (running == null) {
                endedAt = CampingModeLogic.stampTime(p.getString(KEY_ENDED_AT, null), bootId)
                _state.update { it.copy(endedBy = p.getString(KEY_ENDED, null), notice = p.getString(KEY_NOTICE, null)) }
            } else {
                val here = CampingModeLogic.stampTime(running.removePrefix("~"), bootId) != null
                val why = if (here) CampingModeLogic.ENDED_RESTARTED else CampingModeLogic.ENDED_CAR_OFF
                val notice = if (here) CampingModeLogic.endNotice(why, limited = running.startsWith("~")) else null
                endedAt = if (here) SystemClock.elapsedRealtime() else null
                log("was running when it was cut off: $why" + if (here) ". It isn't started again; the owner is told" else "")
                saveEnd(c, why, endedAt, notice)
                _state.update { it.copy(endedBy = why, notice = notice) }
            }
        }
        if (_state.value.notice != null) CampingChip.show(c)
    }

    // ---- putting it back ----

    /**
     * Puts everything back, tried again until it is done (the bridge may be gone). [CampingCar.putBack] waits for a
     * start that is still busy, so nothing it still changes is missed. [workshop] false: the app-start prompt
     * (icc/WorkshopPrompt.kt) deals with Workshop Mode. A mute from long ago is only undone in Park, and told.
     */
    private fun launchPutBack(c: Context, why: String, ownerAwake: Boolean, workshop: Boolean) {
        val parts = car(c)
        val sc = scope()
        synchronized(lock) {
            restoreJob?.cancel()
            _state.update { if (it.active) it else it.copy(restoring = true) }
            restoreJob = sc.launch {
                val t0 = SystemClock.elapsedRealtime()
                var tries = 0
                while (isActive) {
                    val soon = workshop && !DogMode.busy && SystemClock.elapsedRealtime() - t0 < CLIMATE_BACK_MS
                    val late = CampingCarLogic.late(endedAt, SystemClock.elapsedRealtime())
                    val muted = late && parts.before.mute && readInt(VhalBridge.WriteRules.MUTE_STATUS).let { it != null && it != 0 }
                    val done = runCatching { parts.putBack(why, ownerAwake, climate = soon, workshop = workshop, late = late) }
                        .getOrElse { log("putting back failed: ${it.message}"); false }
                    if (muted && !parts.before.mute) { log("owner told: ${CampingCarLogic.LATE_MUTE_OFF}"); toast(c, CampingCarLogic.LATE_MUTE_OFF) }
                    if (done) { if (tries > 0) log("everything is back as it was"); break }
                    tries++
                    if (tries == 1) log("not everything is back yet (${parts.before.encode()}): trying again")
                    // Workshop Mode may still be on and Driftwood can't end it: the owner is told on the screen
                    if (tries == 2 && parts.before.workshop) runCatching { WorkshopPrompt.start(c) }
                    if (tries >= PUT_BACK_TELL_TRIES) {
                        val left = CampingCarLogic.notBack(if (workshop) parts.before else parts.before.copy(workshop = false), late)
                        if (tries == PUT_BACK_TELL_TRIES && left != null) { log("owner told: $left"); toast(c, left) }
                        _state.update { if (it.active) it else it.copy(after = left) }
                    }
                    delay(if (tries < PUT_BACK_FAST_TRIES) PUT_BACK_MS else PUT_BACK_SLOW_MS)
                }
                if (!isActive) return@launch                      // a new start took over
                _state.update { if (it.active) it else it.copy(restoring = false, after = null) }
                tellPowerOff(c, parts)
                if (canKeepOn) runCatching { WorkshopPrompt.start(c) }   // also about a Workshop Mode that isn't Driftwood's
            }
        }
    }

    private fun toast(c: Context, text: String) { main.post { runCatching { Toast.makeText(c, text, Toast.LENGTH_LONG).show() } } }

    /** Workshop Mode is off, but its request not to power off still reads on (or can't be read): the owner checks the car. */
    private fun tellPowerOff(c: Context, parts: CampingCar, message: Boolean = true) {
        if (!parts.before.powerOff || parts.before.workshop) return
        if (message) { log("owner told: ${CampingCarLogic.POWER_OFF_NOTE}"); toast(c, CampingCarLogic.POWER_OFF_NOTE) }
        _state.update { if (it.active) it else it.copy(after = CampingCarLogic.POWER_OFF_NOTE) }
    }

    /** Before a new start: finishes putting the last run's changes back. Null when nothing is left, else what to say. */
    private fun finishLast(c: Context): String? {
        val parts = car(c)
        synchronized(lock) { restoreJob.also { restoreJob = null } }?.let { j -> runBlocking { j.cancelAndJoin() } }
        if (!parts.pending || parts.putBack("starting again", ownerAwake = true, climate = false)) {
            _state.update { it.copy(restoring = false, after = null) }      // the job that would have said so was stopped
            return null
        }
        launchPutBack(c, "starting again", ownerAwake = true, workshop = true)
        return CampingModeLogic.RESTORING
    }

    /**
     * NovaService started (ICC): says how the last run ended when a restart cut it off, puts back what it left changed, and asks about Workshop Mode
     * when the car still reads it active (icc/WorkshopPrompt.kt; the owner's build, or when Driftwood turned it on).
     */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext ?: context
        if (app == null) app = c
        scope().launch {
            runCatching { loadLastEnd(c) }.onFailure { log("reading how it last ended failed: ${it.message}") }
            val parts = runCatching { car(c) }.getOrNull() ?: return@launch
            val was = parts.before
            if (!active && !was.isEmpty) {
                log("Driftwood restarted while camping mode had changed the car (${was.encode()}): putting it back")
                if (was.copy(powerOff = false) != CampingBefore(workshop = true) && synchronized(lock) { restoreJob?.isActive != true }) launchPutBack(c, "Driftwood restarted", ownerAwake = false, workshop = false)
            }
            if (canKeepOn || was.workshop) WorkshopPrompt.start(c)
            if (was.powerOff && !was.workshop) {                       // Workshop Mode ended before the restart: look again
                for (i in 1..PUT_BACK_FAST_TRIES) { if (VhalBridge.available()) break; delay(PUT_BACK_MS) }
                if (!active) { parts.powerOffCheck(); tellPowerOff(c, parts, message = false) }
            }
        }
    }

    /** Workshop Mode's own reading (null: not read). Off the main thread. */
    fun workshopFeedback(): Int? = readInt(GatedWrites.WORKSHOP_FEEDBACK)
    /** The parking brake's own code (read only; null: not read). Off the main thread. */
    fun parkingBrake(): Int? = readInt(CampingCar.PARKING_BRAKE)
    /** Driftwood turned Workshop Mode on and hasn't seen it off since. */
    fun ownsWorkshop(): Boolean = car?.before?.workshop ?: false
    /** Turns Workshop Mode off (the prompt, Settings). Off the main thread; true once the car reads it off. */
    fun workshopOff(context: Context, reason: String): Boolean =
        runCatching {
            val c = context.applicationContext ?: context
            val parts = car(c)
            parts.workshopOffNow(reason).also { if (it) tellPowerOff(c, parts) }
        }.getOrElse { log("Workshop Mode off failed: ${it.message}"); false }

    // ---- the guard ----

    /**
     * The guard, so that it can't die and leave camping mode "on" with nothing watching (the chip would then keep the
     * screen awake with no battery floor): any error in a check ends camping mode.
     */
    private suspend fun guardLoop(c: Context, limited: Boolean) {
        try {
            if (limited) limitedChecks() else guardChecks(c)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { Log.w(TAG, "guard failed", e) }
            stop(CampingModeLogic.ENDED_GUARD_FAILED)
        }
    }

    private suspend fun limitedChecks() {
        var unknown = 0
        while (kotlin.coroutines.coroutineContext.isActive) {
            val st = _state.value
            if (!st.active) return
            val park = park()
            unknown = if (park == CampingModeLogic.Park.UNKNOWN) unknown + 1 else 0
            CampingModeLogic.parkEnds(park, demo(), unknown)?.let { stop(it); return }
            if (CampingModeLogic.timeUp(SystemClock.elapsedRealtime() - st.startedAt, st.options.maxHours)) { stop(CampingModeLogic.ENDED_MAX_HOURS); return }
            delay(CampingModeLogic.PARK_CHECK_MS)
        }
    }

    private suspend fun guardChecks(c: Context) {
        var lastGuard = Long.MIN_VALUE / 2
        var counters = CampingModeLogic.Counters()
        var unknown = 0
        var noV12 = 0
        val lastLogged = HashMap<String, Int?>()
        val parts = car(c)
        val id = session
        while (kotlin.coroutines.coroutineContext.isActive) {
            val st = _state.value
            if (!st.active) return
            val park = park()
            unknown = if (park == CampingModeLogic.Park.UNKNOWN) unknown + 1 else 0
            CampingModeLogic.parkEnds(park, demo(), unknown)?.let { stop(it); return }
            val now = SystemClock.elapsedRealtime()
            if (now - lastGuard >= CampingModeLogic.GUARD_MS) {
                lastGuard = now
                val bridge = VhalBridge.available()
                val power = if (bridge) readInt(POWER_MODE) else null
                val live = LiveCarData.values.value
                val check = CampingModeLogic.Check(bridge, power, soc(live), v12(live), socFloor(c),
                    elapsedMs = now - st.startedAt, maxHours = st.options.maxHours, keptOn = parts.before.workshop)
                when (val d = CampingModeLogic.guard(check, counters)) {
                    is CampingModeLogic.Decision.End -> { stop(d.reason); return }
                    is CampingModeLogic.Decision.Keep -> counters = d.counters
                }
                if (power != st.powerMode) log("power mode ${st.powerMode} -> $power")
                for (name in LOGGED) {
                    val v = readInt(name)
                    if (!lastLogged.containsKey(name) || lastLogged[name] != v) { log("${name.removePrefix("FISKER_BUS1_")} = ${v ?: "unread"}"); lastLogged[name] = v }
                }
                noV12 = if (check.v12 == null) noV12 + 1 else 0
                val unwatched = noV12 >= CampingModeLogic.NO_V12_HINT_CHECKS
                _state.update { if (it.active) it.copy(soc = check.soc ?: it.soc, v12 = check.v12, powerMode = power, noV12 = unwatched) else it }
                if (unwatched != st.noV12) {
                    log(if (unwatched) "the 12 V battery can't be read: not watched (the owner sees it)" else "the 12 V battery reads again: ${check.v12} V")
                    runCatching { CampingChip.refresh() }
                    if (unwatched) runCatching { CampingScreen.wake() }
                }
                // the options' own check, beside this loop: a slow write there never delays the Park check
                synchronized(lock) {
                    if (running(id) && tickJob?.isActive != true) tickJob = scope().launch { tick(parts, st.options, id, now - st.startedAt) }
                }
            }
            delay(CampingModeLogic.PARK_CHECK_MS)
        }
    }

    private fun tick(parts: CampingCar, o: CampingOptions, id: Long, sinceMs: Long) {
        try {
            val w = parts.tick(o, sinceMs) { running(id) }
            if (!running(id)) return
            if (w != null) warn(w)
            else if (_state.value.warning != null && parts.snapshot().values.none { it.warn }) {      // it's fine again
                _state.update { it.copy(warning = null) }
                runCatching { CampingChip.refresh() }
            }
        } catch (e: Throwable) {
            runCatching { Log.w(TAG, "check failed", e) }
            if (running(id)) stop(CampingModeLogic.ENDED_GUARD_FAILED)
        }
    }

    /** Back to idle without logging (tests). */
    internal fun resetForTest() {
        guardJob?.cancel(); guardJob = null; liveHandle?.close(); liveHandle = null
        tickJob = null; restoreJob = null
        scope?.cancel(); scope = null
        synchronized(lock) { starting = false; car = null; endLoaded = false; endedAt = null }
        _state.value = State()
    }
}

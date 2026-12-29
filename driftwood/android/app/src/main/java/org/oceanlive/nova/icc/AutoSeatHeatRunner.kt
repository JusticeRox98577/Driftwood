package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.oceanlive.nova.icc.AutoSeatHeat.Command
import org.oceanlive.nova.icc.AutoSeatHeat.Seat

/**
 * Settings, "Automatic heated seats" at run time (ICC only, off by default); the decisions are AutoSeatHeat's (pure,
 * tested). Started from NovaService once per car start (Android's boot id): it reads the car on its own thread
 * (one read-only batch every AutoSeatHeat.POLL_MS while it waits or warms; nothing at all once the drive's run is
 * done) and sends only through VhalBridge.writeClimate (DRIVER_SEAT_HEAT / PASSENGER_SEAT_HEAT 0..3, the WHEEL_HEAT
 * toggle): any gear, never Demo, never the main thread. No bridge: nothing, logged.
 *
 * The owner's own presses are seen through VhalBridge.climateSent (every seat or wheel heat press that isn't ours,
 * from the strip, the climate screen, a driver profile or a button) and through the car's own status readings
 * changing; either stops the automation for that seat for the rest of the drive.
 */
object AutoSeatHeatRunner {
    private const val TAG = "AutoSeatHeat"
    private const val PREFS = "nova"
    private const val K_ON = "autoSeatsOn"
    private const val K_BELOW = "autoSeatsBelowC"
    private const val K_LEVEL = "autoSeatsLevel"
    private const val K_PASSENGER = "autoSeatsPassenger"
    private const val K_WHEEL = "autoSeatsWheel"
    private const val K_STEP = "autoSeatsStepDown"
    private const val K_BOOT = "autoSeatsBootId"
    private const val K_STATE = "autoSeatsState"
    /** The driver profile's override for this drive ("": none; "1"/"0" on/off, then the level, then "1" once the fob was read). */
    private const val K_PROFILE = "autoSeatsProfile"

    /** What each look reads (read-only, one batch). */
    const val OUTSIDE = LiveCatalog.OUTSIDE
    const val OUTSIDE_VALID = LiveCatalog.OUTSIDE_VALID
    /** The passenger seat's belt-reminder mat (BCM): someone in the seat. Encoding unconfirmed (AutoSeatHeat.occupiedOf). */
    const val PASSENGER_MAT = "FISKER_BUS1_BCM_SBRMATSTPASS"
    val STATUS: Map<Seat, String> = Seat.entries.associateWith { LiveCatalog.CLIMATE_STATUS.getValue(it.control) }
    /** Whether the climate is on: its switch, and the fan and the A/C, as on the climate strip (StockStripPages.off). */
    private val CLIMATE: List<String> = listOf(DogModeLogic.CLIMATE_ON, LiveCatalog.FAN, LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.AC))
    private val READ_NAMES: List<String> = listOf(OUTSIDE, OUTSIDE_VALID, PASSENGER_MAT, CarProfiles.FOB) + Seat.entries.map { STATUS.getValue(it) } + CLIMATE

    // ---- settings ----

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): AutoSeatHeat.Settings {
        val p = prefs(c)
        val d = AutoSeatHeat.Settings()
        return AutoSeatHeat.sanitize(AutoSeatHeat.Settings(
            on = p.getBoolean(K_ON, d.on),
            belowC = p.getFloat(K_BELOW, d.belowC.toFloat()).toDouble(),
            driverLevel = p.getInt(K_LEVEL, d.driverLevel),
            passenger = AutoSeatHeat.Passenger.entries.firstOrNull { it.name == p.getString(K_PASSENGER, null) } ?: d.passenger,
            wheel = p.getBoolean(K_WHEEL, d.wheel),
            stepDown = AutoSeatHeat.StepDown.entries.firstOrNull { it.name == p.getString(K_STEP, null) } ?: d.stepDown,
        ))
    }

    fun save(c: Context, s: AutoSeatHeat.Settings) {
        val x = AutoSeatHeat.sanitize(s)
        prefs(c).edit().putBoolean(K_ON, x.on).putFloat(K_BELOW, x.belowC.toFloat()).putInt(K_LEVEL, x.driverLevel)
            .putString(K_PASSENGER, x.passenger.name).putBoolean(K_WHEEL, x.wheel).putString(K_STEP, x.stepDown.name).apply()
    }

    /** The car's temperature unit (Units.fahrenheit, as on the climate strip). */
    fun fahrenheit(): Boolean = runCatching {
        org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.value.units)
    }.getOrDefault(false)

    // ---- the drive's run ----

    private val lock = Any()
    @Volatile private var state: AutoSeatHeat.State? = null
    private val _status = MutableStateFlow<String?>(null)
    /** Settings' line about this drive (null: nothing this drive). */
    val status: StateFlow<String?> = _status.asStateFlow()

    /** The profile override locked in when the drive's run started warming (null: none). */
    @Volatile private var profileOn: Boolean? = null
    @Volatile private var profileLevel: Int? = null
    /** The key fob has been read this drive (so the profile override above is known, not just missing). */
    @Volatile private var fobRead: Boolean = false

    private var exec: ScheduledExecutorService? = null
    @Volatile private var appContext: Context? = null
    /** Set on our own thread while we send, so [VhalBridge.climateSent] can tell our presses from the owner's. */
    private val sending = ThreadLocal<Boolean>()

    private val bootId: String by lazy {
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000).toString()
    }

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Heated seats: $m") }
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    private fun setState(c: Context, s: AutoSeatHeat.State, forgetProfile: Boolean = false) {
        state = s
        _status.value = AutoSeatHeat.statusText(s)
        runCatching {
            prefs(c).edit().putString(K_BOOT, bootId).putString(K_STATE, AutoSeatHeat.encode(s))
                .apply { if (forgetProfile) remove(K_PROFILE) }.apply()
        }
    }

    /**
     * NovaService started (ICC): listens for the owner's own presses from now on, and once per car start, when the
     * feature (or a driver profile) has it on, waits for the outside temperature and decides. A Driftwood restart
     * within the same car start picks up the drive's run where it was (it never starts a second one), and with none to
     * pick up (switched on since the car started) nothing begins before the next car start (CarStart.kt).
     */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext
        appContext = c
        VhalBridge.climateSent = ::onClimateSent
        synchronized(lock) {
            if (exec != null) return
            val p = prefs(c)
            val saved = if (p.getString(K_BOOT, null) == bootId) AutoSeatHeat.decode(p.getString(K_STATE, null)) else null
            val s = when {
                saved != null -> AutoSeatHeat.takenUp(saved, CarStart.isStart(c))
                !CarStart.isStart(c) -> return
                !load(c).on && CarProfiles.load(c).none { it.autoSeatsOn == true } -> return
                else -> AutoSeatHeat.start(SystemClock.elapsedRealtime())
            }
            if (saved != null) p.getString(K_PROFILE, null)?.split(',')?.let { f ->
                profileOn = when (f.getOrNull(0)) { "1" -> true; "0" -> false; else -> null }
                profileLevel = f.getOrNull(1)?.toIntOrNull()
                fobRead = f.getOrNull(2) == "1"
            }
            // a new car start: the last drive's profile goes with it, or a restart before the fob is read would take it up
            if (saved == null) { profileOn = null; profileLevel = null; fobRead = false }
            setState(c, s, forgetProfile = saved == null)
            if (s.phase == AutoSeatHeat.Phase.DONE) return
            log(if (saved != null) "picked up this drive's run after a restart (${s.phase})" else "car start: waiting for the outside temperature")
            exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "auto-seat-heat").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay({ runCatching { tick(c) } }, 3_000, AutoSeatHeat.POLL_MS, TimeUnit.MILLISECONDS) }
        }
    }

    /** A climate press went through (VhalBridge, any thread): a seat or wheel press that isn't ours is the owner's. */
    private fun onClimateSent(control: ClimateControl.Control, value: Int) {
        // whoever sent it (a driver profile too), the climate screens show this level
        if (control == ClimateControl.Control.DRIVER_SEAT_HEAT) ClimateActions.noteSeat(true, value)
        if (control == ClimateControl.Control.PASSENGER_SEAT_HEAT) ClimateActions.noteSeat(false, value)
        val seat = AutoSeatHeat.seatOf(control) ?: return
        if (sending.get() == true) return
        val c = appContext ?: return
        synchronized(lock) {
            val s = state ?: return
            if (s.phase == AutoSeatHeat.Phase.DONE || s.seat(seat).overridden) return
            setState(c, AutoSeatHeat.manual(s, seat))
        }
        log("you set ${seat.label.lowercase()} ($value): left to you for this drive")
    }

    private fun stop() { synchronized(lock) { exec?.shutdown(); exec = null } }

    private fun readInt(raw: String?): Int? = CarProfileModel.parseRaw(raw)

    /** One look (our own thread). */
    private fun tick(c: Context) {
        if (state?.phase == AutoSeatHeat.Phase.DONE) { stop(); return }
        if (demo()) {
            synchronized(lock) { state?.let { setState(c, it.copy(phase = AutoSeatHeat.Phase.DONE, why = "not in Demo")) } }
            log("not in Demo: nothing sent"); stop(); return
        }
        val bridge = VhalBridge.available()
        var obs = AutoSeatHeat.Obs(bridge = bridge)
        var fob: Int? = null
        if (bridge) {
            val props = READ_NAMES.mapNotNull { VhalProps.byName[it] }
            val raw = if (props.size == READ_NAMES.size) runCatching { VhalBridge.readBatch(props) }.getOrDefault(emptyList())
                .map { (it as? VhalBridge.Result.Ok)?.value } else emptyList()
            fun at(name: String): String? = raw.getOrNull(READ_NAMES.indexOf(name))
            val valid = at(OUTSIDE_VALID)?.trim()?.toDoubleOrNull()?.let { it != 0.0 }
            obs = AutoSeatHeat.Obs(
                bridge = true,
                outsideC = at(OUTSIDE)?.trim()?.toDoubleOrNull(),
                outsideValid = valid,
                status = Seat.entries.associateWith { readInt(at(STATUS.getValue(it))) },
                occupied = AutoSeatHeat.occupiedOf(readInt(at(PASSENGER_MAT))),
                climateOff = StockStripPages.off(ClimatePages.Readings(power = StockClimateReader.oneIsOn(at(CLIMATE[0])),
                    fan = readInt(at(CLIMATE[1])), toggles = mapOf(ClimateControl.Control.AC to ClimatePages.onOff(at(CLIMATE[2]))))),
            )
            fob = readInt(at(CarProfiles.FOB))
        }
        val settings = load(c)
        val step = synchronized(lock) {
            val s = state ?: return
            if (s.phase == AutoSeatHeat.Phase.WAITING) {
                // a driver profile linked to the key fob the car reports now may override on/off and the level; until
                // the fob has been read (a valid reading), the decision waits (AutoSeatHeat.PROFILE_WAIT_MS at most)
                val profiles = CarProfiles.load(c)
                if (fob != null) {
                    val p = profiles.firstOrNull { it.fobSlot == fob }
                    profileOn = p?.autoSeatsOn; profileLevel = p?.autoSeatsLevel; fobRead = true
                    runCatching {
                        prefs(c).edit().putString(K_PROFILE,
                            "${profileOn?.let { if (it) "1" else "0" } ?: ""},${profileLevel ?: ""},1").apply()
                    }
                }
                val couldOverride = profiles.any { it.fobSlot != null && (it.autoSeatsOn != null || it.autoSeatsLevel != null) }
                obs = obs.copy(profileKnown = fobRead || !couldOverride)
            }
            val eff = AutoSeatHeat.effective(settings, profileOn, profileLevel)
            val st = AutoSeatHeat.tick(s, SystemClock.elapsedRealtime(), obs, eff, fahrenheit())
            if (st.state != s) setState(c, st.state)
            st
        }
        for (cmd in step.commands) {
            when (cmd) {
                is Command.Log -> log(cmd.text)
                is Command.Missed -> when (cmd.seat) {
                    Seat.DRIVER -> ClimateActions.noteSeat(true, 0)
                    Seat.PASSENGER -> ClimateActions.noteSeat(false, 0)
                    Seat.WHEEL -> {}
                }
                is Command.Note -> runCatching { ClimateOverlay.flash(cmd.text, c, refresh = true) }
                is Command.Level -> if (!send(c, cmd.seat, cmd.seat.control, cmd.level)) break
                is Command.WheelPress -> if (!send(c, Seat.WHEEL, ClimateControl.Control.WHEEL_HEAT, 1)) break
            }
        }
        if (state?.phase == AutoSeatHeat.Phase.DONE) stop()
    }

    /** One of our presses; false (and the run ends) when it failed. A seat the owner took over meanwhile is skipped. */
    private fun send(c: Context, seat: Seat, control: ClimateControl.Control, value: Int): Boolean {
        if (state?.seat(seat)?.overridden == true) return true
        sending.set(true)
        val r = try {
            runCatching { VhalBridge.writeClimate(control, value) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
        } finally { sending.set(false) }
        if (r is VhalBridge.Result.Err) {
            synchronized(lock) { state?.let { setState(c, AutoSeatHeat.failed(it, r.message)) } }
            log("${seat.label} = $value couldn't be sent (${r.message}): nothing more this drive")
            return false
        }
        when (seat) {
            Seat.DRIVER -> ClimateActions.noteSeat(true, value)
            Seat.PASSENGER -> ClimateActions.noteSeat(false, value)
            Seat.WHEEL -> {}
        }
        return true
    }

    /** The passenger seat's belt-reminder mat as Settings shows it (off the main thread): true someone, false nobody, null unknown. */
    fun readOccupied(): Boolean? = runCatching {
        val p = VhalProps.byName[PASSENGER_MAT] ?: return@runCatching null
        AutoSeatHeat.occupiedOf((VhalBridge.read(p) as? VhalBridge.Result.Ok)?.let { readInt(it.value) })
    }.getOrNull()

    /** Whether the driver's seat is warmed by this right now: it also turns it down again by itself. */
    fun warmsDriver(): Boolean = state?.let { it.phase == AutoSeatHeat.Phase.ACTIVE && it.seat(Seat.DRIVER).let { s -> s.managed && !s.overridden && s.level > 0 } } == true

    /** This drive's line, also when Settings opens before the service ran (from the saved state). */
    fun statusNow(c: Context): String? = _status.value ?: runCatching {
        val p = prefs(c)
        if (p.getString(K_BOOT, null) == bootId) AutoSeatHeat.statusText(AutoSeatHeat.decode(p.getString(K_STATE, null))) else null
    }.getOrNull()
}

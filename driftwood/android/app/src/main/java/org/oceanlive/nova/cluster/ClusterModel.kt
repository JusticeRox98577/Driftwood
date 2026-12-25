package org.oceanlive.nova.cluster

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.nav.Maneuver
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Which layout the driver display uses. */
enum class ClusterMode { DRIVE, REVERSE, PARK, CHARGING }

/** The driver display's settings (Settings, Driver display). */
data class ClusterSettings(val units: Units = Units.MI, val disabledLights: Set<String> = emptySet(),
    /** The layout picked (ClusterLayout's id); null: the look's own. */
    val layout: String? = null)

/** Everything the driver display draws, worked out from the car state. Pure. */
data class ClusterView(
    val mode: ClusterMode,
    val gear: Gear?,
    val units: Units,
    /** Speed in [units], whole numbers; null if not known. */
    val speed: Int?,
    val socPct: Double?,
    val rangeKm: Double?,
    val rangeEstimated: Boolean,
    val charging: Boolean,
    /** Ready to drive (the car's "ready" state): the dot lights green. */
    val ready: Boolean,
    val stateText: String,
    /** Drive power, kW: positive driving, negative regen; null if not known. */
    val driveKw: Double?,
    val regen: Boolean,
    val instantWhPerKm: Double?,
    val trip: TripStats,
    /** The lights to draw in the row (everything shown except the turn signals, which have their own arrows). */
    val lights: List<Telltale>,
    val turnLeft: Boolean,
    val turnRight: Boolean,
    val maneuver: Maneuver?,
    val driveMode: Int?,
    /** The car's own adaptive cruise, while driving and once the ICC has reported it; null otherwise. */
    val cruise: CruiseView? = null,
    /** The mandatory lights nothing is read for right now: neither on nor off, and the screen says so. */
    val unread: List<Telltale> = emptyList(),
    val outsideC: Double? = null,
    val odometerKm: Double? = null,
    /** Of [lights], those the car itself lets blink. */
    val blinking: Set<Telltale> = emptySet(),
    /** The car is switched on, or off; null: not read. */
    val ignition: Boolean? = null,
) {
    /** Every light shown, arrows included (what the tests check against the safety floor). */
    val allShown: List<Telltale>
        get() = lights + listOfNotNull(Telltale.TURN_LEFT.takeIf { turnLeft }, Telltale.TURN_RIGHT.takeIf { turnRight })
}

/** The factory adaptive cruise as the driver display shows it (from icc/Cruise.kt). Read-only. */
data class CruiseView(
    val status: org.oceanlive.nova.icc.Cruise.Status,
    /** Set speed in the display's units, whole numbers; null if not reported. */
    val setSpeed: Int?,
    /** Following-distance setting as the car numbers it (1 = closest); null if not reported. */
    val gap: Int?,
    /** A vehicle ahead is being followed: true / false, or null if not reported. */
    val leadSeen: Boolean?,
    /** Distance to it: metres for km units, feet for miles; null if not reported. */
    val leadDistance: Int?,
) {
    /** The line under the speed, e.g. "Cruise on · 65 mph · gap 3 · car ahead 105 ft". */
    fun text(units: Units): String = buildList {
        add(status.label)
        if (status == org.oceanlive.nova.icc.Cruise.Status.ACTIVE || status == org.oceanlive.nova.icc.Cruise.Status.STANDBY ||
            status == org.oceanlive.nova.icc.Cruise.Status.OVERRIDE) {
            setSpeed?.let { add("$it ${units.speed}") }
            gap?.let { add("gap $it") }
            when {
                leadDistance != null && leadSeen != false -> add("car ahead $leadDistance ${if (units == Units.MI) "ft" else "m"}")
                leadSeen == true -> add("car ahead")
            }
        }
    }.joinToString(" · ")

    companion object {
        /** Pure: from the signals, or null when the ICC hasn't reported cruise (or reports it off). */
        fun of(signals: Map<String, Double>, units: Units): CruiseView? {
            val status = org.oceanlive.nova.icc.Cruise.Status.of(signals[CarKeys.CRUISE_STATE]) ?: return null
            if (status == org.oceanlive.nova.icc.Cruise.Status.OFF) return null
            return CruiseView(
                status = status,
                setSpeed = signals[CarKeys.CRUISE_SET_KMH]?.let { units.speed(it).roundToInt() },
                gap = signals[CarKeys.CRUISE_GAP]?.roundToInt(),
                leadSeen = signals[CarKeys.LEAD_SEEN]?.let { it == 1.0 },
                leadDistance = signals[CarKeys.LEAD_DISTANCE_M]?.let { (if (units == Units.MI) it * 3.28084 else it).roundToInt() },
            )
        }
    }
}

object ClusterModel {
    /**
     * Pure: [signals] without a power that isn't the pack's. [chargeRate] (TripLog.powerIsChargeRate): POWER_KW is the
     * rate of the last charge, kept until the next one: right while charging, wrong for every kilometre after it.
     */
    fun drivePower(signals: Map<String, Double>, chargeRate: Boolean): Map<String, Double> =
        if (!chargeRate || charging(signals)) signals else signals - CarKeys.POWER_KW

    /**
     * Pure: the speed to show for [v], in the display's unit: never less than the true one, as UN R39 5.4 asks (and at most 10 %
     * and 4 km/h more), so a part of a unit counts as a whole one.
     */
    fun shownSpeed(v: Double): Int = ceil(v - 1e-6).toInt()

    private fun charging(signals: Map<String, Double>) = signals[CarKeys.CHARGING] == 1.0 || signals[CarKeys.DRIVE_STATE] == 2.0

    fun view(
        state: NovaState,
        given: Map<String, Double>,
        maneuver: Maneuver?,
        settings: ClusterSettings = ClusterSettings(),
        trip: TripStats = TripStats(),
        /** Whether the vehicle message's speed is the car's (link/Messages.kt, Vehicle.SPEED_SENT); a signal of its own goes first. */
        speedSent: Boolean = true,
    ): ClusterView {
        val signals = Telltales.valid(given)
        val v = state.vehicle
        val gear = v?.gear?.takeIf { it != Gear.UNKNOWN }
        val charging = charging(signals)
        val mode = when {
            gear == Gear.R -> ClusterMode.REVERSE
            // out of Park, or with no gear read, it is a drive whatever is said of a charge: the speed has the big place
            gear == Gear.P -> if (charging) ClusterMode.CHARGING else ClusterMode.PARK
            else -> ClusterMode.DRIVE
        }
        val ready = state.linkUp && v != null && v.ignition
        val stateText = when {
            !state.linkUp -> "Not connected"
            v == null -> StateWords.WAITING
            charging && (gear == Gear.P || gear == null) -> "Charging"
            !v.ignition -> "Car is off"
            gear == Gear.P -> "Ready · parked"
            gear == null -> "No gear signal"
            else -> "Ready"
        }
        val units = settings.units
        val driveKw = Efficiency.driveKw(signals[CarKeys.POWER_KW])
        val speedKmh = signals[CarKeys.SPEED_KMH] ?: v?.speedKmh?.takeIf { speedSent && it in Telltales.SPEEDS }
        val shown = Telltales.shown(Telltales.active(state, signals, speedKmh), settings.disabledLights)
        val arrows = setOf(Telltale.TURN_LEFT, Telltale.TURN_RIGHT, Telltale.HAZARD)
        return ClusterView(
            mode = mode, gear = gear, units = units,
            speed = if (state.linkUp && speedKmh != null) shownSpeed(units.speed(speedKmh)) else null,
            socPct = signals[CarKeys.SOC], rangeKm = signals[CarKeys.RANGE_KM],
            rangeEstimated = signals[CarKeys.RANGE_ESTIMATED] == 1.0, charging = charging,
            ready = ready, stateText = stateText,
            driveKw = driveKw, regen = Efficiency.regen(driveKw),
            instantWhPerKm = Efficiency.instantWhPerKm(driveKw, speedKmh),
            trip = trip,
            lights = shown.filter { it !in arrows },
            turnLeft = Telltale.TURN_LEFT in shown, turnRight = Telltale.TURN_RIGHT in shown,
            // Turn-by-turn is for driving; in R the camera takes the space.
            maneuver = maneuver?.takeIf { mode == ClusterMode.DRIVE },
            driveMode = signals[CarKeys.DRIVE_MODE]?.roundToInt(),
            cruise = if (mode == ClusterMode.DRIVE) CruiseView.of(signals, units) else null,
            unread = Telltales.unread(state, signals),
            outsideC = signals[CarKeys.OUTSIDE_C], odometerKm = signals[CarKeys.ODOMETER_KM],
            blinking = Telltales.blinking(signals), ignition = v?.ignition?.takeIf { state.linkUp },
        )
    }
}

/** The driver display's settings as state, so the cluster follows Settings at once. Backed by Prefs. */
object ClusterConfig {
    private val _settings = MutableStateFlow(ClusterSettings(Units.defaultFor(java.util.Locale.getDefault().country)))
    val settings: StateFlow<ClusterSettings> = _settings.asStateFlow()

    fun load(context: Context) {
        val p = Prefs(context)
        _settings.value = ClusterSettings(Units.of(p.units), p.clusterLightsOff, p.clusterLayout)
    }

    fun setUnits(context: Context, units: Units) {
        Prefs(context).units = units.id
        load(context)
    }

    fun setLayout(context: Context, layout: ClusterLayout) {
        Prefs(context).clusterLayout = layout.id
        load(context)
    }

    /** For the screenshot tests. */
    internal fun setForPreview(s: ClusterSettings) { _settings.value = s }

    /** Switches an optional light on or off. Mandatory lights can't be switched off: the call is ignored. */
    fun setLight(context: Context, t: Telltale, on: Boolean) {
        if (t.mandatory) return
        val p = Prefs(context)
        p.clusterLightsOff = if (on) p.clusterLightsOff - t.id else p.clusterLightsOff + t.id
        load(context)
    }
}

/** The current drive's trip meter, kept while the app runs (fed by the driver display). */
object Trips {
    val meter = TripMeter()
    private var wasReady = false
    private var heardAt: Long? = null

    /**
     * One reading; a new drive (the car becoming ready again) starts a new trip. [known] false: nothing is heard from
     * the car (the link is down for a moment), which says nothing about the drive, so the trip waits. After
     * [NEW_DRIVE_MS] of that it counts as over.
     */
    @Synchronized
    fun feed(nowMs: Long, ready: Boolean, driveKw: Double?, speedKmh: Double?, known: Boolean = true) {
        if (!known) return
        if (heardAt?.let { nowMs - it > NEW_DRIVE_MS } == true) wasReady = false
        heardAt = nowMs
        if (ready && !wasReady) meter.reset()
        wasReady = ready
        if (ready) meter.add(nowMs, driveKw, speedKmh)
    }

    @Synchronized
    fun stats() = TripStats(meter.recentWhPerKm, meter.tripWhPerKm, meter.tripKm)

    private const val NEW_DRIVE_MS = 15 * 60_000L
}

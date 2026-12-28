package org.oceanlive.nova.cluster

import org.oceanlive.nova.Demo
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.Turn
import kotlin.math.max
import kotlin.math.sin

/**
 * The driver display's demo: a 2-minute loop through every state (drive with turn-by-turn, a turn
 * signal, regen, reverse with the camera, park, charging), so the cluster can be built and shown without a
 * car. Used when Demo mode is on and for the development preview. The centre screen's demo car stays
 * parked (Demo.kt), so the launcher doesn't lock apps; only the driver display drives.
 *
 * A turn signal is the lamp itself, lit and dark in turn as a car's is; every other light that must be there is read as off,
 * so the demo has no "can't be read".
 *
 * The signals here (lights, drive mode, door, battery power on Nova hardware) have no CAN source yet:
 * see the TODO in car/Signals.kt CarKeys.
 */
object ClusterDemo {
    const val LOOP_S = 120.0

    data class Frame(val state: NovaState, val signals: Map<String, Double>, val maneuver: Maneuver?)

    val TURN = Maneuver(Turn.RIGHT, "0.3 mi", "Pacific Coast Hwy", "Google Maps")

    /** One moment of the drive, standing still: for the small pictures in Settings. */
    fun still(settings: ClusterSettings): ClusterView = frame(4.0).let { f -> ClusterModel.view(f.state, f.signals, TURN, settings, TripStats(176.0, 188.0, 42.3)) }

    /** The demo's way ahead, with an arrival and the battery there. The limit is one the demo's drive never passes. */
    fun trip(m: Maneuver, nowMs: Long, units: Units): ClusterTrip = ClusterTrip(m.turn, m.distance, m.street, limit = if (units == Units.MI) "70" else "110",
        arrivalMs = nowMs + 38 * 60_000L, left = "38 min", far = if (units == Units.MI) "24 mi" else "39 km", arrivalPct = 61)

    /** The demo's charge: as much power as [frame] says, a limit, and what came in so far. */
    fun charge(v: ClusterView, nowMs: Long): ClusterCharge = ClusterCharge.of(v.driveKw, 12.4, 80.0, nowMs + 25 * 60_000L, planned = false)

    /** 75 flashes a minute, half of each lit: within what cars do (60 to 120). */
    fun lit(s: Double): Boolean = (s / .4).toInt() % 2 == 0

    fun frame(t: Double): Frame {
        val s = ((t % LOOP_S) + LOOP_S) % LOOP_S
        val base = Demo.sampleState(t)
        val sig = Demo.sampleSignals(t).toMutableMap()
        for (k in Telltales.NEEDED) sig[k] = 0.0
        sig[CarKeys.ODOMETER_KM] = 19_860.0
        sig[CarKeys.DRIVE_MODE] = 0.0
        sig[CarKeys.TT_EARTH_MODE] = 1.0
        sig[CarKeys.TT_AUTO_HIGH_BEAM] = 1.0
        sig[CarKeys.TIRE_RL] = 276.0 // the demo's low tire is pumped up for the drive
        return when {
            s < 70 -> {
                // driving: speed waves between ~25 and ~65 mph, braking (regen) on the way down
                val kmh = 70.0 + 35.0 * sin(s / 9.0)
                val accel = 35.0 / 9.0 * kotlin.math.cos(s / 9.0)
                val kw = max(-45.0, 4.0 + kmh * kmh * .0028 + accel * 9.0)
                sig[CarKeys.POWER_KW] = -kw
                sig[CarKeys.TT_CRUISE] = 1.0
                // the car's own cruise following a car ahead (the driver display only shows what the ICC reports)
                sig[CarKeys.CRUISE_STATE] = 2.0
                sig[CarKeys.CRUISE_SET_KMH] = 104.6
                sig[CarKeys.CRUISE_GAP] = 3.0
                sig[CarKeys.LEAD_SEEN] = 1.0
                sig[CarKeys.LEAD_DISTANCE_M] = 32.0 + 6.0 * sin(s / 7.0)
                sig[CarKeys.TT_LANE_KEEP] = 1.0
                if (s in 20.0..26.0) sig[CarKeys.TT_TURN_RIGHT] = if (lit(s)) 1.0 else 0.0
                val toGo = max(0.0, 0.6 - s / 70.0 * 0.6)
                val m = if (s < 40) Maneuver(Turn.RIGHT, "%.1f mi".format(toGo), "Pacific Coast Hwy", "Google Maps")
                else Maneuver(Turn.SLIGHT_LEFT, "${(max(1.0, (70 - s) * 30)).toInt()} ft", "Ocean Ave", "Google Maps")
                Frame(base.copy(vehicle = Vehicle(Gear.D, (kmh * 100).toInt(), true)), sig, m)
            }
            s < 85 -> {
                sig[CarKeys.POWER_KW] = -1.5
                Frame(base.copy(vehicle = Vehicle(Gear.R, 300, true)), sig, null)
            }
            s < 95 -> Frame(base.copy(vehicle = Vehicle(Gear.P, 0, true)), sig, null)
            else -> {
                sig[CarKeys.CHARGING] = 1.0
                sig[CarKeys.POWER_KW] = 48.0
                sig[CarKeys.TT_CHARGE_PORT] = 1.0
                Frame(base.copy(vehicle = Vehicle(Gear.P, 0, false)), sig, null)
            }
        }
    }
}

package org.oceanlive.nova.car

import org.oceanlive.nova.link.CanFrame

/**
 * One value in a CAN frame, the way a DBC file describes it: bus, id, start bit, length, byte order, scale
 * and offset. The Ocean's frames are not identified yet (docs/software.md, open question 1); once they are,
 * add them to [Signals.ocean] and the dashboard shows them. Until then the dashboard uses what the
 * supervisor reports (gear, 12 V) and leaves the rest blank rather than guessing.
 */
data class Signal(
    val name: String,
    val bus: Int,
    val id: Long,
    val startBit: Int,
    val length: Int,
    val littleEndian: Boolean = true,
    val signed: Boolean = false,
    val scale: Double = 1.0,
    val offset: Double = 0.0,
    val unit: String = "",
) {
    /** The value in [f], or null if the frame is too short. DBC bit numbering. */
    fun decode(f: CanFrame): Double? {
        val d = f.data
        var raw = 0L
        if (littleEndian) {
            if (startBit + length > d.size * 8) return null
            for (i in 0 until length) {
                val bit = startBit + i
                if ((d[bit / 8].toInt() shr (bit % 8)) and 1 != 0) raw = raw or (1L shl i)
            }
        } else {
            // Motorola: startBit is the most significant bit; walk down, wrapping to the next byte's bit 7.
            var bit = startBit
            for (i in 0 until length) {
                if (bit / 8 >= d.size || bit < 0) return null
                raw = (raw shl 1) or ((d[bit / 8].toInt() shr (bit % 8)) and 1).toLong()
                bit = if (bit % 8 == 0) bit + 15 else bit - 1
            }
        }
        if (signed && length < 64 && raw and (1L shl (length - 1)) != 0L) raw -= 1L shl length
        return raw * scale + offset
    }
}

class Signals(private val list: List<Signal>) {
    private val byKey = list.groupBy { it.bus to it.id }
    private val values = HashMap<String, Double>()

    /** (bus, id, mask) to ask the supervisor for: exactly the frames this table decodes. */
    val filters: Map<Int, List<Pair<Long, Long>>> =
        list.groupBy { it.bus }.mapValues { (_, s) -> s.map { it.id to 0x1FFFFFFFL }.distinct() }

    fun feed(frames: List<CanFrame>): Boolean {
        var changed = false
        for (f in frames) for (s in byKey[f.bus to f.id].orEmpty()) {
            val v = s.decode(f) ?: continue
            if (values.put(s.name, v) != v) changed = true
        }
        return changed
    }

    operator fun get(name: String): Double? = values[name]
    fun snapshot(): Map<String, Double> = HashMap(values)

    companion object {
        /** The Ocean's signals. Empty until they are identified on a car. */
        val ocean: List<Signal> = emptyList()
    }
}

/**
 * Names the screens look up in Hub.signals. Give a [Signal] one of these names in [Signals.ocean] and the
 * home and car screens show it; until then they show a dash.
 */
object CarKeys {
    const val SOC = "soc"                 // %
    const val RANGE_KM = "range_km"       // km
    const val CHARGING = "charging"       // 1 = charging
    const val HV_TEMP = "hv_temp"         // °C
    const val TIRE_FL = "tire_fl"         // kPa
    const val TIRE_FR = "tire_fr"
    const val TIRE_RL = "tire_rl"
    const val TIRE_RR = "tire_rr"
    const val LOCKED = "locked"           // 1 = locked
    const val OUTSIDE_C = "outside_c"     // °C
    // From the OBD adapter (obd/ObdMapping.kt) on boxes without Nova hardware:
    const val RANGE_ESTIMATED = "range_est" // 1 = range_km is an estimate from battery %, shown with "≈"
    const val POWER_KW = "power_kw"       // kW, positive into the pack
    const val ODOMETER_KM = "odometer_km" // km
    const val DRIVE_STATE = "drive_state" // 0 parked, 1 driving, 2 charging (worked out from the readings)

    // ---- Driver display (cluster/, ui/ClusterScreen.kt) ----
    // TODO(CAN): every key below has NO CAN source yet. Their frames are pending the research build
    //  (docs/software.md, open question 1). Until a Signal in Signals.ocean carries one of these names the
    //  driver display leaves it dark or blank on a real car; the Demo drive (cluster/ClusterDemo.kt) feeds
    //  them so the screens can be built and tested. POWER_KW above is also still pending on Nova hardware
    //  (only the OBD path gives it today).
    const val DOOR_OPEN = "door_open"             // 1 = any door, the tailgate or the frunk is open
    const val DRIVE_MODE = "drive_mode"           // 0 Earth, 1 Fun, 2 Hyper
    // Warning and indicator lights, 1 = on (cluster/Telltales.kt). Some are also worked out from other values.
    const val TT_BRAKE = "tt_brake"
    const val TT_ABS = "tt_abs"
    const val TT_AIRBAG = "tt_airbag"
    const val TT_SEAT_BELT = "tt_belt"
    const val TT_ESC = "tt_esc"
    const val TT_STEERING = "tt_eps"
    const val TT_POWERTRAIN = "tt_powertrain"
    const val TT_REDUCED_POWER = "tt_reduced"
    const val TT_12V = "tt_12v"
    const val TT_LOW_SOC = "tt_lowsoc"
    const val TT_TURN_LEFT = "tt_left"
    const val TT_TURN_RIGHT = "tt_right"
    const val TT_HAZARD = "tt_hazard"
    const val TT_HIGH_BEAM = "tt_highbeam"
    const val TT_TPMS = "tt_tpms"
    const val TT_AUTO_HIGH_BEAM = "tt_autobeam"
    const val TT_EARTH_MODE = "tt_earth"
    const val TT_CRUISE = "tt_acc"
    const val TT_LANE_KEEP = "tt_lane"
    const val TT_AUTO_HOLD = "tt_hold"
    const val TT_CHARGE_PORT = "tt_port"
    const val TT_FROST = "tt_frost"

    // ---- The car's own adaptive cruise, as the ICC reports it (icc/Cruise.kt). Read-only. ----
    const val CRUISE_STATE = "cruise_state"       // icc.Cruise.Status code: 0 off, 1 ready, 2 on, 3 driver override, 4 unavailable
    const val CRUISE_SET_KMH = "cruise_set_kmh"   // km/h
    const val CRUISE_GAP = "cruise_gap"           // following-distance setting, as the car numbers it
    const val LEAD_SEEN = "lead_seen"             // 1 = the cruise is following a vehicle ahead
    const val LEAD_DISTANCE_M = "lead_m"          // m
}

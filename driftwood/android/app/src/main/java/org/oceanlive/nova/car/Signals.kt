package org.oceanlive.nova.car

import org.oceanlive.nova.link.CanFrame

/** What a light's signal tells, whatever numbers the car itself uses for it ([LampCodes]). */
object Lamp { const val OFF = 0.0; const val LIT = 1.0; const val BLINKING = 2.0 }

/**
 * The car's own numbers for one light, every one of them named: dark, lit, blinking. Any other number (an error code, a value
 * nobody has seen yet) is no reading: the light then counts as not read, never as off.
 */
data class LampCodes(val off: Set<Long>, val lit: Set<Long>, val blinking: Set<Long> = emptySet()) {
    fun of(raw: Long): Double? = when (raw) { in off -> Lamp.OFF; in lit -> Lamp.LIT; in blinking -> Lamp.BLINKING; else -> null }
}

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
    /**
     * Not heard for this long: it counts as not read ([Signals.expire]). No default, on purpose: about three times what was
     * measured between two of its frames on the car, and never more than [Signals.longestMs].
     */
    val staleMs: Long,
    /** For a light: what its numbers mean. Null: a number, [scale] and [offset] say which. */
    val lamp: LampCodes? = null,
    /** What the number can be on this car; anything else is no reading. */
    val range: ClosedFloatingPointRange<Double>? = null,
) {
    /** The value in [f], or null if the frame is too short or the number means nothing. */
    fun decode(f: CanFrame): Double? = raw(f)?.let(::meaning)

    /** What the raw number says; null: nothing (an error code, a light's number nobody knows). */
    fun meaning(raw: Long): Double? = if (lamp != null) lamp.of(raw) else (raw * scale + offset).takeIf { range == null || it in range }

    /** The number as it is in [f], or null if the frame is too short. DBC bit numbering. */
    fun raw(f: CanFrame): Long? {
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
        return raw
    }
}

class Signals(private val list: List<Signal>) {
    private val byKey = list.groupBy { it.bus to it.id }
    private val values = HashMap<String, Double>()
    private val heardAt = HashMap<String, Long>()

    /** (bus, id, mask) to ask the supervisor for: exactly the frames this table decodes. */
    val filters: Map<Int, List<Pair<Long, Long>>> =
        list.groupBy { it.bus }.mapValues { (_, s) -> s.map { it.id to 0x1FFFFFFFL }.distinct() }

    /** [now]: any clock that only goes forward, the same as [expire]'s. */
    fun feed(frames: List<CanFrame>, now: Long = 0): Boolean {
        var changed = false
        for (f in frames) for (s in byKey[f.bus to f.id].orEmpty()) {
            val raw = s.raw(f) ?: continue
            // heard, but saying nothing that can be true: not read, from this frame on
            val v = s.meaning(raw)
            if (v == null) { heardAt.remove(s.name); if (values.remove(s.name) != null) changed = true; continue }
            heardAt[s.name] = now
            if (values.put(s.name, v) != v) changed = true
        }
        return changed
    }

    /** Forgets what hasn't been heard for its [Signal.staleMs]: an old value must not pass for the car's now. True when something went. */
    fun expire(now: Long): Boolean {
        val old = list.filter { s -> heardAt[s.name]?.let { now - it > s.staleMs } == true }
        for (s in old) { values.remove(s.name); heardAt.remove(s.name) }
        return old.isNotEmpty()
    }

    operator fun get(name: String): Double? = values[name]
    fun snapshot(): Map<String, Double> = HashMap(values)

    companion object {
        /** The Ocean's signals. Empty until they are identified on a car. */
        val ocean: List<Signal> = emptyList()

        /** What a driver acts on in the same moment. */
        val QUICK: Set<String> = setOf(CarKeys.SPEED_KMH, CarKeys.TT_TURN_LEFT, CarKeys.TT_TURN_RIGHT, CarKeys.TT_HAZARD, CarKeys.TT_COLLISION, CarKeys.TT_HANDS_ON)

        /** The longest a signal may go unheard and still be shown: half a second for [QUICK] ones, two for the rest. */
        fun longestMs(name: String): Long = if (name in QUICK) 500 else 2_000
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
    // 1 = power_kw is what the pack really gives or takes now (icc/BackgroundCar.kt); without it, on the car's own data, it
    // is the rate of the last charge, kept until the next one (icc/HeadUnit.kt)
    const val POWER_IS_PACK = "power_is_pack"
    const val CHARGER_KWH = "charger_kwh" // kWh, the car's own count of what chargers gave it; only its growth means something
    const val ODOMETER_KM = "odometer_km" // km
    const val DRIVE_STATE = "drive_state" // 0 parked, 1 driving, 2 charging (worked out from the readings)

    // ---- Driver display (cluster/, ui/ClusterScreen.kt) ----
    // TODO(CAN): every key below has NO CAN source yet. Their frames are pending the research build
    //  (docs/software.md, open question 1). Until a Signal in Signals.ocean carries one of these names the
    //  driver display leaves it dark or blank on a real car; the Demo drive (cluster/ClusterDemo.kt) feeds
    //  them so the screens can be built and tested. POWER_KW above is also still pending on Nova hardware
    //  (only the OBD path gives it today).
    const val DOOR_OPEN = "door_open"             // 0 all closed, 1 = any door, the tailgate or the frunk is open
    const val DRIVE_MODE = "drive_mode"           // 0 Earth, 1 Fun, 2 Hyper
    const val SPEED_KMH = "speed_kmh"             // the car's speed from a frame of its own (link/Messages.kt, Vehicle.SPEED_SENT)
    // Warning and indicator lights, as [Lamp] says: 0 dark, 1 lit, for the tires also 2 blinking (cluster/Telltales.kt). Some are
    // also worked out from other values.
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
    // Further faults the rules put on the light for the brakes and on the one for the drive system (cluster/Telltales.kt, LampPart)
    const val TT_BRAKE_PADS = "tt_brake_pads"
    const val TT_BRAKE_POWER = "tt_brake_power"
    const val TT_BRAKE_MOTORS = "tt_brake_motors"
    const val TT_BATTERY = "tt_battery"
    const val TT_BATTERY_HOT = "tt_battery_hot"
    // the two turn signals are the lamps themselves: 1 while the lamp is lit, 0 while it is dark, so ours blinks with it
    const val TT_TURN_LEFT = "tt_left"
    const val TT_TURN_RIGHT = "tt_right"
    const val TT_HAZARD = "tt_hazard"
    const val TT_HIGH_BEAM = "tt_highbeam"
    const val TT_TPMS = "tt_tpms"
    const val TT_PARK_BRAKE = "tt_park"
    const val TT_ESC_OFF = "tt_escoff"
    const val TT_AEB = "tt_aeb"
    const val TT_COLLISION = "tt_collision"
    const val TT_HANDS_ON = "tt_handson"
    const val TT_REAR_FOG = "tt_rearfog"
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

package org.oceanlive.nova.cluster

import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Lamp
import org.oceanlive.nova.link.NovaState

/**
 * How a light is coloured on the driver display (ISO 2575 colour meaning). The colours are the same in every look, by day
 * and at night, and always on [GROUND]: a light's colour says what it means, so no look may touch it. Each stands out from
 * the ground by 7:1 or more (TelltalesTest). The red leans to orange, as the rules allow, because a pure red reaches only 5:1.
 */
enum class TelltaleColor(val argb: Int) {
    RED(0xFFFF6055.toInt()), AMBER(0xFFFFB200.toInt()), GREEN(0xFF3DDC5A.toInt()), BLUE(0xFF6EA8FF.toInt()), INFO(0xFFE6E7EA.toInt());

    companion object {
        /** What the lights stand on, in every look. */
        const val GROUND: Int = 0xFF000000.toInt()
    }
}

/**
 * The warning and indicator lights the driver display can show. [key] is the signal in Hub.signals that
 * lights it ([Lamp]: 0 dark, 1 lit). Those keys are in [CarKeys]; most have no CAN source yet (see the TODO there), so on
 * a real car they stay dark until the research build identifies them, and the Demo drive shows them.
 * A few are also worked out from values Nova already has ([Telltales.active]).
 *
 * [words]: what the line under the lights says while it is lit (a warning's only: cluster/WarningWords.kt).
 */
enum class Telltale(val id: String, val label: String, val color: TelltaleColor, val key: String, val words: String? = null) {
    // ---- mandatory (see Telltales.MANDATORY) ----
    BRAKE_FAULT("brake", "Brake fault", TelltaleColor.RED, CarKeys.TT_BRAKE, "Brake fault: stop safely"),
    ABS_FAULT("abs", "ABS fault", TelltaleColor.AMBER, CarKeys.TT_ABS, "ABS fault"),
    AIRBAG("airbag", "Airbag fault", TelltaleColor.RED, CarKeys.TT_AIRBAG, "Airbag fault"),
    SEAT_BELT("belt", "Seat belts", TelltaleColor.RED, CarKeys.TT_SEAT_BELT, "Fasten seat belts"),
    ESC_FAULT("esc", "Stability control fault", TelltaleColor.AMBER, CarKeys.TT_ESC, "Stability control fault"),
    STEERING_FAULT("eps", "Power steering fault", TelltaleColor.AMBER, CarKeys.TT_STEERING, "Power steering fault"),
    POWERTRAIN_FAULT("powertrain", "Drive system fault", TelltaleColor.RED, CarKeys.TT_POWERTRAIN, "Drive system fault: stop safely"),
    REDUCED_POWER("reduced", "Reduced power", TelltaleColor.AMBER, CarKeys.TT_REDUCED_POWER, "Reduced power"),
    LOW_12V("12v", "12 V battery low", TelltaleColor.RED, CarKeys.TT_12V, "12 V battery low"),
    LOW_SOC("lowsoc", "Battery low", TelltaleColor.AMBER, CarKeys.TT_LOW_SOC, "Battery low"),
    TURN_LEFT("left", "Left turn signal", TelltaleColor.GREEN, CarKeys.TT_TURN_LEFT),
    TURN_RIGHT("right", "Right turn signal", TelltaleColor.GREEN, CarKeys.TT_TURN_RIGHT),
    HAZARD("hazard", "Hazard lights", TelltaleColor.RED, CarKeys.TT_HAZARD),
    HIGH_BEAM("highbeam", "High beam", TelltaleColor.BLUE, CarKeys.TT_HIGH_BEAM),
    DOOR_OPEN("door", "Door or trunk open", TelltaleColor.RED, CarKeys.DOOR_OPEN, "Door or trunk open"),
    TPMS("tpms", "Tire pressure", TelltaleColor.AMBER, CarKeys.TT_TPMS, "Check tire pressure"),
    PARK_BRAKE("park", "Parking brake on", TelltaleColor.RED, CarKeys.TT_PARK_BRAKE, "Parking brake on"),
    ESC_OFF("escoff", "Stability control off", TelltaleColor.AMBER, CarKeys.TT_ESC_OFF, "Stability control off"),
    AEB_FAULT("aeb", "Emergency braking fault or off", TelltaleColor.AMBER, CarKeys.TT_AEB, "No emergency braking"),
    COLLISION("collision", "Collision warning", TelltaleColor.RED, CarKeys.TT_COLLISION, "Collision warning: brake"),
    HANDS_ON("handson", "Hands on the wheel", TelltaleColor.RED, CarKeys.TT_HANDS_ON, "Hands on the wheel"),
    REAR_FOG("rearfog", "Rear fog light", TelltaleColor.AMBER, CarKeys.TT_REAR_FOG),

    // ---- optional: the driver may hide these (on by default) ----
    AUTO_HIGH_BEAM("autobeam", "Auto high beam", TelltaleColor.GREEN, CarKeys.TT_AUTO_HIGH_BEAM),
    EARTH_MODE("earth", "Earth (eco) drive mode", TelltaleColor.GREEN, CarKeys.TT_EARTH_MODE),
    CRUISE_READY("acc", "Adaptive cruise available", TelltaleColor.INFO, CarKeys.TT_CRUISE),
    LANE_KEEP("lane", "Lane keeping available", TelltaleColor.INFO, CarKeys.TT_LANE_KEEP),
    AUTO_HOLD("hold", "Auto hold", TelltaleColor.GREEN, CarKeys.TT_AUTO_HOLD),
    CHARGE_PORT("port", "Charge port open", TelltaleColor.INFO, CarKeys.TT_CHARGE_PORT),
    FROST("frost", "Frost / icy road", TelltaleColor.INFO, CarKeys.TT_FROST),
    ;

    val mandatory: Boolean get() = this in Telltales.MANDATORY
}

/**
 * More faults the rules put on a light we have, each a signal of its own (docs/driver-display.md, "The rules, and our lights").
 * The light comes on for any of them, and counts as read only when all of them are.
 */
enum class LampPart(val light: Telltale, val key: String, val label: String) {
    BRAKE_PADS(Telltale.BRAKE_FAULT, CarKeys.TT_BRAKE_PADS, "Worn brake pads"),
    BRAKE_POWER(Telltale.BRAKE_FAULT, CarKeys.TT_BRAKE_POWER, "Brake power fault"),
    BRAKE_MOTORS(Telltale.BRAKE_FAULT, CarKeys.TT_BRAKE_MOTORS, "Motor braking fault"),
    BATTERY(Telltale.POWERTRAIN_FAULT, CarKeys.TT_BATTERY, "Drive battery fault"),
    BATTERY_HOT(Telltale.POWERTRAIN_FAULT, CarKeys.TT_BATTERY_HOT, "Drive battery too hot"),
}

object Telltales {
    /**
     * The safety floor. These lights can NOT be switched off in Settings, whatever is stored.
     *
     * Why: each one tells the driver about a failed or degraded safety system (brakes, ABS, airbags, belts,
     * stability control, steering, propulsion, the 12 V supply that keeps brakes and steering alive, a
     * nearly empty HV battery), about something other road users rely on (turn signals, hazards, high
     * beam), about a door or the trunk open while moving, or about tire pressure (kept at the owner's
     * request). Regulations (FMVSS 101 / UN R121) require these telltales in the driver's view, and when
     * Nova has the driver display Nova *is* the driver's view: the stock cluster is not on screen. Hiding
     * one could hide a fault the driver must act on. Settings shows them locked, "Required for safety".
     *
     * The last six came with the check against the rules (docs/driver-display.md): the parking brake (FMVSS 135),
     * stability control switched off (FMVSS 126), emergency braking failed or off and its collision warning (UN R152,
     * FMVSS 127), hands off the wheel (UN R79) and the rear fog light (UN R48).
     */
    val MANDATORY: Set<Telltale> = setOf(
        Telltale.BRAKE_FAULT, Telltale.ABS_FAULT, Telltale.AIRBAG, Telltale.SEAT_BELT, Telltale.ESC_FAULT,
        Telltale.STEERING_FAULT, Telltale.POWERTRAIN_FAULT, Telltale.REDUCED_POWER, Telltale.LOW_12V,
        Telltale.LOW_SOC, Telltale.TURN_LEFT, Telltale.TURN_RIGHT, Telltale.HAZARD, Telltale.HIGH_BEAM,
        Telltale.DOOR_OPEN, Telltale.TPMS,
        Telltale.PARK_BRAKE, Telltale.ESC_OFF, Telltale.AEB_FAULT, Telltale.COLLISION, Telltale.HANDS_ON, Telltale.REAR_FOG,
    )

    /** The lights Settings lets the driver hide. */
    val OPTIONAL: List<Telltale> = Telltale.entries.filter { it !in MANDATORY }

    /** Below this the 12 V light comes on (a healthy 12 V battery rests at 12.4-12.8 V, more while the DC-DC runs). */
    const val LOW_12V_MV = 11_800
    /** At or below this battery % the low-battery light comes on. */
    const val LOW_SOC_PCT = 10.0
    /** Below this tire pressure (kPa) the TPMS light comes on: 25 % under the Ocean's 283 kPa (41 psi) placard. */
    const val TPMS_LOW_KPA = 212.0
    /** The door light only counts while moving faster than this. */
    const val MOVING_KMH = 3.0
    /** What the car's speed can be, km/h. */
    val SPEEDS: ClosedFloatingPointRange<Double> = 0.0..260.0
    private val TIRES = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR)

    /** Every light's own signal and the further ones of [LampPart]: all that is asked for so that no mandatory light is a guess. */
    val NEEDED: Set<String> = Telltale.entries.filter { it.mandatory }.mapTo(LinkedHashSet()) { it.key } + LampPart.entries.map { it.key }

    private val LAMPS: Set<String> = Telltale.entries.mapTo(HashSet()) { it.key } + LampPart.entries.map { it.key }
    /** What a number can be; anything else is an error code. The car's own top speed is 205 km/h. */
    private val RANGES: Map<String, ClosedFloatingPointRange<Double>> = buildMap {
        put(CarKeys.SPEED_KMH, SPEEDS); put(CarKeys.SOC, 0.0..100.0); for (t in TIRES) put(t, 0.0..500.0)
    }

    /**
     * Pure: [signals] without what can't be true: a light that says anything but dark or lit (the tires' also blinking), a speed,
     * a battery percent or a tire pressure no car has. Left out they are not read, wherever they come from.
     */
    fun valid(signals: Map<String, Double>): Map<String, Double> {
        fun ok(k: String, v: Double) = if (k in LAMPS) v == Lamp.OFF || v == Lamp.LIT || v == Lamp.BLINKING && k == CarKeys.TT_TPMS else RANGES[k]?.let { v in it } ?: true
        return if (signals.all { (k, v) -> ok(k, v) }) signals else signals.filter { (k, v) -> ok(k, v) }
    }

    /** Pure: whether the tire light blinks: the car's sign for a fault of the pressure warning itself (FMVSS 138, S4.4(c)(2)). */
    fun blinking(signals: Map<String, Double>): Set<Telltale> = if (signals[CarKeys.TT_TPMS] == Lamp.BLINKING) setOf(Telltale.TPMS) else emptySet()

    /**
     * Which lights are on now: each light's own signal and its parts, plus what Nova can work out itself (12 V from the
     * supervisor, battery %, tire pressures, a door open while moving).
     */
    fun active(state: NovaState, given: Map<String, Double>, speedKmh: Double? = state.vehicle?.speedKmh): Set<Telltale> {
        val signals = valid(given)
        val on = Telltale.entries.filter { (signals[it.key] ?: Lamp.OFF) != Lamp.OFF }.toMutableSet()
        LampPart.entries.filter { signals[it.key] == Lamp.LIT }.mapTo(on) { it.light }
        // The door signal is a plain "a door is open"; the light is "open while moving". Without a speed: out of Park.
        on.remove(Telltale.DOOR_OPEN)
        val moving = speedKmh?.let { it > MOVING_KMH } ?: (state.vehicle?.gear != org.oceanlive.nova.link.Gear.P)
        if (signals[CarKeys.DOOR_OPEN] == Lamp.LIT && moving) on += Telltale.DOOR_OPEN
        state.status?.v12mV?.let { if (it in 1 until LOW_12V_MV) on += Telltale.LOW_12V }
        signals[CarKeys.SOC]?.let { if (it <= LOW_SOC_PCT) on += Telltale.LOW_SOC }
        val tires = TIRES.mapNotNull { signals[it] }
        if (tires.any { it < TPMS_LOW_KPA }) on += Telltale.TPMS
        // both arrows for the hazard lights; where the two lamps themselves are read, those say when (they blink with the car)
        if (Telltale.HAZARD in on && !(CarKeys.TT_TURN_LEFT in signals && CarKeys.TT_TURN_RIGHT in signals)) { on += Telltale.TURN_LEFT; on += Telltale.TURN_RIGHT }
        return on
    }

    /**
     * Pure: whether a light can be told on or off from [names], the signals there are, and the 12 V the box measures
     * itself ([v12]): its own signal, or what it is worked out from, and every one of its [LampPart]s. A light that can't isn't
     * dark, it is not read, and the screen says so.
     */
    fun readable(t: Telltale, names: Set<String>, v12: Boolean): Boolean = own(t, names, v12) && LampPart.entries.all { it.light != t || it.key in names }

    /** Pure: [readable] without the parts. */
    fun own(t: Telltale, names: Set<String>, v12: Boolean): Boolean = t.key in names || when (t) {
        Telltale.LOW_12V -> v12
        Telltale.LOW_SOC -> CarKeys.SOC in names
        Telltale.TPMS -> names.containsAll(TIRES)       // a sensor that says nothing any more is a fault too: then it isn't read
        Telltale.HAZARD -> CarKeys.TT_TURN_LEFT in names && CarKeys.TT_TURN_RIGHT in names
        else -> false
    }

    /** The mandatory lights nothing says anything about right now, in their order. */
    fun unread(state: NovaState, signals: Map<String, Double>): List<Telltale> =
        valid(signals).keys.let { names -> Telltale.entries.filter { it.mandatory && !readable(it, names, (state.status?.v12mV ?: 0) > 0) } }

    /** Whether a light is shown when on. Mandatory lights always are: a stored "off" for them is ignored. */
    fun enabled(t: Telltale, disabledIds: Set<String>): Boolean = t.mandatory || t.id !in disabledIds

    /**
     * The lights to draw: those [active] and enabled. The one place the screen asks, so a tampered
     * settings file can't hide a mandatory light.
     */
    fun shown(active: Set<Telltale>, disabledIds: Set<String>): List<Telltale> =
        Telltale.entries.filter { it in active && enabled(it, disabledIds) }

    /** What may be stored as "off": only optional lights' ids (Settings uses this when saving). */
    fun sanitize(disabledIds: Set<String>): Set<String> =
        disabledIds.filter { id -> OPTIONAL.any { it.id == id } }.toSet()
}

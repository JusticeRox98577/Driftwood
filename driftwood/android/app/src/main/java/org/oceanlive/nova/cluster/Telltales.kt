package org.oceanlive.nova.cluster

import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.NovaState

/** How a light is coloured on the driver display (ISO 2575 colour meaning). */
enum class TelltaleColor { RED, AMBER, GREEN, BLUE, INFO }

/**
 * The warning and indicator lights the driver display can show. [key] is the signal in Hub.signals that
 * lights it (1 = on). Those keys are in [CarKeys]; most have no CAN source yet (see the TODO there), so on
 * a real car they stay dark until the research build identifies them, and the Demo drive shows them.
 * A few are also worked out from values Nova already has ([Telltales.active]).
 */
enum class Telltale(val id: String, val label: String, val color: TelltaleColor, val key: String) {
    // ---- mandatory (see Telltales.MANDATORY) ----
    BRAKE_FAULT("brake", "Brake system fault", TelltaleColor.RED, CarKeys.TT_BRAKE),
    ABS_FAULT("abs", "ABS fault", TelltaleColor.AMBER, CarKeys.TT_ABS),
    AIRBAG("airbag", "Airbag / SRS fault", TelltaleColor.RED, CarKeys.TT_AIRBAG),
    SEAT_BELT("belt", "Seat belt reminder", TelltaleColor.RED, CarKeys.TT_SEAT_BELT),
    ESC_FAULT("esc", "Stability control (ESC) fault", TelltaleColor.AMBER, CarKeys.TT_ESC),
    STEERING_FAULT("eps", "Power steering fault", TelltaleColor.AMBER, CarKeys.TT_STEERING),
    POWERTRAIN_FAULT("powertrain", "Propulsion system fault", TelltaleColor.RED, CarKeys.TT_POWERTRAIN),
    REDUCED_POWER("reduced", "Reduced power", TelltaleColor.AMBER, CarKeys.TT_REDUCED_POWER),
    LOW_12V("12v", "Low 12 V battery / charging fault", TelltaleColor.RED, CarKeys.TT_12V),
    LOW_SOC("lowsoc", "Low high-voltage battery", TelltaleColor.AMBER, CarKeys.TT_LOW_SOC),
    TURN_LEFT("left", "Left turn signal", TelltaleColor.GREEN, CarKeys.TT_TURN_LEFT),
    TURN_RIGHT("right", "Right turn signal", TelltaleColor.GREEN, CarKeys.TT_TURN_RIGHT),
    HAZARD("hazard", "Hazard lights", TelltaleColor.RED, CarKeys.TT_HAZARD),
    HIGH_BEAM("highbeam", "High beam", TelltaleColor.BLUE, CarKeys.TT_HIGH_BEAM),
    DOOR_OPEN("door", "Door or trunk open while moving", TelltaleColor.RED, CarKeys.DOOR_OPEN),
    TPMS("tpms", "Tire pressure (TPMS)", TelltaleColor.AMBER, CarKeys.TT_TPMS),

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
     */
    val MANDATORY: Set<Telltale> = setOf(
        Telltale.BRAKE_FAULT, Telltale.ABS_FAULT, Telltale.AIRBAG, Telltale.SEAT_BELT, Telltale.ESC_FAULT,
        Telltale.STEERING_FAULT, Telltale.POWERTRAIN_FAULT, Telltale.REDUCED_POWER, Telltale.LOW_12V,
        Telltale.LOW_SOC, Telltale.TURN_LEFT, Telltale.TURN_RIGHT, Telltale.HAZARD, Telltale.HIGH_BEAM,
        Telltale.DOOR_OPEN, Telltale.TPMS,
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

    /**
     * Which lights are on now: each light's own signal, plus what Nova can work out itself (12 V from the
     * supervisor, battery %, tire pressures, a door open while moving).
     */
    fun active(state: NovaState, signals: Map<String, Double>): Set<Telltale> {
        val on = Telltale.entries.filter { signals[it.key] == 1.0 }.toMutableSet()
        val speed = state.vehicle?.speedKmh ?: 0.0
        // The door signal is a plain "a door is open"; the light is "open while moving".
        on.remove(Telltale.DOOR_OPEN)
        if (signals[CarKeys.DOOR_OPEN] == 1.0 && speed > MOVING_KMH) on += Telltale.DOOR_OPEN
        state.status?.v12mV?.let { if (it in 1 until LOW_12V_MV) on += Telltale.LOW_12V }
        signals[CarKeys.SOC]?.let { if (it <= LOW_SOC_PCT) on += Telltale.LOW_SOC }
        val tires = listOf(CarKeys.TIRE_FL, CarKeys.TIRE_FR, CarKeys.TIRE_RL, CarKeys.TIRE_RR).mapNotNull { signals[it] }
        if (tires.any { it < TPMS_LOW_KPA }) on += Telltale.TPMS
        if (on.contains(Telltale.HAZARD)) { on += Telltale.TURN_LEFT; on += Telltale.TURN_RIGHT }
        return on
    }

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

package org.oceanlive.nova.icc

/**
 * Driftwood's direct climate controls through the owner's VHAL bridge (ui/ClimateControls.kt). Each press is sent the
 * way Fisker's own climate service sends it (seen in its log on the car, docs/vhal-confirmed.md): the "climate request"
 * marker ICC_ECCSYSSWTCMD = 1, then the control's property, once. Toggles (A/C, AUTO, recirculation, defrost, wheel
 * heat) take 1 and a second press turns them off again; seat heat and fan take a level.
 *
 * These are ordinary climate controls Fisker allows while driving, so they work in any gear; never in Demo (no real
 * car), never on the main thread, and only these properties and values (VhalBridge.writeClimate).
 */
object ClimateControl {
    const val MARKER = "FISKER_BUS1_ICC_ECCSYSSWTCMD"

    enum class Control(val prop: String, val label: String, val values: IntRange) {
        AC("FISKER_BUS1_ICC_ACSWTREQ", "A/C", 1..1),
        AUTO("FISKER_BUS1_ICC_ECCAUTOREQ", "AUTO", 1..1),
        RECIRC("FISKER_BUS1_ICC_ECCINTEXTCIRCREQ", "Recirculate", 1..1),
        FRONT_DEFROST("FISKER_BUS1_ICC_MAXFRNTDEFRSTSET", "Front defrost", 1..1),
        REAR_DEFROST("FISKER_BUS1_ICC_REDEFRSTOPENREQ", "Rear defrost", 1..1),
        WHEEL_HEAT("FISKER_BUS1_ICC_SWH_REQ", "Wheel heat", 1..1),
        DRIVER_SEAT_HEAT("FISKER_BUS1_ICC_DRVRSEATHEATGREQ", "Driver seat heat", 0..3),
        PASSENGER_SEAT_HEAT("FISKER_BUS1_ICC_PASSSEATHEATGREQ", "Passenger seat heat", 0..3),
        FAN("FISKER_BUS1_ICC_AIRVOLSET", "Fan", 1..7);

        val toggle: Boolean get() = values == 1..1
    }

    val TOGGLES = Control.entries.filter { it.toggle }

    /** Pure: the control for [prop], or null when Driftwood may not send it this way. */
    fun of(prop: String): Control? = Control.entries.firstOrNull { it.prop == prop }

    /** Pure: null when [value] may be sent for [c], otherwise why not. */
    fun check(c: Control, value: Int, demo: Boolean): String? = when {
        demo -> "not in Demo"
        value !in c.values -> "value $value not allowed for ${c.label}"
        else -> null
    }

    /** Pure: the bridge commands for one press, in order (global properties: no area). */
    fun commands(c: Control, value: Int): List<String> {
        val marker = VhalProps.byName.getValue(MARKER).id
        val id = VhalProps.byName.getValue(c.prop).id
        return listOf("SETI $marker 1", "SETI $id $value")
    }

    // ---- set temperatures (the car's temperature rockers, icc/CarButtons.kt) ----

    /**
     * A set temperature: the head unit's own request ([prop], a FLOAT in °C, on WriteRules' head-unit list) and the
     * climate module's reading of it ([status]). NOT one of the any-gear [Control]s above: a set temperature is only
     * ever sent through VhalBridge.writeProp (WriteRules.checkProp: Park only, never while driving), one SETF, no
     * marker. Driving use needs the owner's approval of a new any-gear writable ID (not granted), and the recipe is
     * not yet confirmed on the car (docs/vhal-confirmed.md: a lone DRVRTSET used to be overwritten by Fisker's home
     * app within ~0.25 s; that app is now disabled).
     */
    enum class Temp(val prop: String, val status: String, val label: String) {
        DRIVER("FISKER_BUS1_ICC_DRVRTSET", "FISKER_BUS1_ECC_DRVRTSETSTS", "Driver"),
        PASSENGER("FISKER_BUS1_ICC_PASSTSET", "FISKER_BUS1_ECC_PASSTSETSTS", "Passenger"),
    }

    const val TEMP_MIN = 18.0
    const val TEMP_MAX = 32.0
    const val TEMP_STEP = 0.5

    /** Pure: [c] on the half degree (the only values sent). */
    fun halfDegree(c: Double): Double = Math.round(c * 2) / 2.0

    /**
     * Pure: one step from [base] ([dir] +1 warmer, -1 cooler), on the half degree, in TEMP_MIN..TEMP_MAX; null when
     * there is nothing to send that way. A press never goes the wrong way: cooler from a reading at or below 18 (LO,
     * 16, 17.5) and warmer from one at or above 32 (HI, 33) give null; warmer from below 18 gives 18, cooler from
     * above 32 gives 32. A base between half degrees goes to the next half degree that way (21.3 warmer: 21.5;
     * cooler: 21.0).
     */
    fun stepTemp(base: Double, dir: Int): Double? {
        val d = Integer.signum(dir)
        if (!base.isFinite() || d == 0) return null
        if (d < 0 && base <= TEMP_MIN) return null
        if (d > 0 && base >= TEMP_MAX) return null
        if (base < TEMP_MIN) return TEMP_MIN
        if (base > TEMP_MAX) return TEMP_MAX
        val h = base * 2
        val next = when {
            h == Math.rint(h) -> (h + d) / 2.0
            d > 0 -> Math.ceil(h) / 2.0
            else -> Math.floor(h) / 2.0
        }
        return next.coerceIn(TEMP_MIN, TEMP_MAX)
    }

    /** Pure: null when [celsius] may be sent for [t] (gear aside: WriteRules.checkProp decides that), otherwise why not. */
    fun checkTemp(t: Temp, celsius: Double, demo: Boolean): String? = when {
        demo -> "not in Demo"
        !celsius.isFinite() || celsius !in TEMP_MIN..TEMP_MAX -> "${t.label} temperature $celsius out of range"
        halfDegree(celsius) != celsius -> "${t.label} temperature $celsius not on the half degree"
        !VhalBridge.WriteRules.writable(VhalProps.byName.getValue(t.prop)) -> "not a head-unit command"
        else -> null
    }

    /** Pure: the value text sent ("21.5", "22.0"). */
    fun tempText(celsius: Double): String = String.format(java.util.Locale.ROOT, "%.1f", celsius)

    /**
     * Sets [t] to [celsius] through the existing Park-only head-unit path (VhalBridge.writeProp: WriteRules.checkProp,
     * propCommand). Refused without sending anything outside Park (gear unknown included), in Demo, out of range.
     */
    fun setTemp(t: Temp, celsius: Double): VhalBridge.Result {
        checkTemp(t, celsius, VhalBridge.demo())?.let { return VhalBridge.Result.Err("refused: $it") }
        return VhalBridge.writeProp(VhalProps.byName.getValue(t.prop), tempText(celsius))
    }

    /** Pure: the next fan level from [level] (the car's reading 0..7, null unknown) for [dir]; null: nothing to send. */
    fun stepFan(level: Int?, dir: Int): Int? {
        val l = level ?: return null
        val next = if (l <= 0) (if (dir > 0) 1 else return null) else (l + Integer.signum(dir)).coerceIn(1, 7)
        return if (next == l) null else next
    }
}

package org.oceanlive.nova.icc

/**
 * Driftwood's direct climate controls through the owner's VHAL bridge (ui/ClimateControls.kt). Each press is sent the
 * way Fisker's own climate service sends it (seen in its log on the car, docs/vhal-confirmed.md): the "climate request"
 * marker ICC_ECCSYSSWTCMD = 1, then the control's property, once. Toggles (A/C, AUTO, recirculation, defrost, wheel
 * heat) take 1 and a second press turns them off again; the fan takes a level; seat heat takes the car's own code for
 * a level ([seatCode]: 4 off, 3 low, 2 middle, 1 high).
 *
 * These are ordinary climate controls Fisker allows while driving, so they work in any gear (set temperatures too:
 * VhalBridge.writeTemp); never in Demo (no real
 * car), never on the main thread, and only these properties and values (VhalBridge.writeClimate).
 */
object ClimateControl {
    const val MARKER = "FISKER_BUS1_ICC_ECCSYSSWTCMD"

    /**
     * The any-gear climate list (WriteRules' climate list: VhalBridge.writeClimate sends only these). [marker]: sent
     * after the climate-request marker (the recipe of Fisker's own climate service); false: the property alone, exactly
     * as tested in the car.
     */
    enum class Control(val prop: String, val label: String, val values: IntRange, val marker: Boolean = true) {
        AC("FISKER_BUS1_ICC_ACSWTREQ", "A/C", 1..1),
        AUTO("FISKER_BUS1_ICC_ECCAUTOREQ", "AUTO", 1..1),
        RECIRC("FISKER_BUS1_ICC_ECCINTEXTCIRCREQ", "Recirculate", 1..1),
        FRONT_DEFROST("FISKER_BUS1_ICC_MAXFRNTDEFRSTSET", "Front defrost", 1..1),
        REAR_DEFROST("FISKER_BUS1_ICC_REDEFRSTOPENREQ", "Rear defrost", 1..1),
        WHEEL_HEAT("FISKER_BUS1_ICC_SWH_REQ", "Wheel heat", 1..1),
        DRIVER_SEAT_HEAT("FISKER_BUS1_ICC_DRVRSEATHEATGREQ", "Driver seat heat", 0..3),
        PASSENGER_SEAT_HEAT("FISKER_BUS1_ICC_PASSSEATHEATGREQ", "Passenger seat heat", 0..3),
        FAN("FISKER_BUS1_ICC_AIRVOLSET", "Fan", 1..7),
        /**
         * Airflow (air outlet) mode, confirmed in the owner's car 2026-12-18 (docs/vhal-confirmed.md): SETI
         * ICC_DRVRBLOWMODREQ (557843899) v alone, and the climate module's ECC_DRVRAIROUTLMOD and ECC_PASSAIROUTLMOD
         * both follow (the two sides are linked on this car). 1 face, 2 face + feet, 3 feet, 4 feet + windshield,
         * 5 windshield. ICC_PASSBLOWMODREQ (557843900) is untested and never sent.
         */
        AIRFLOW("FISKER_BUS1_ICC_DRVRBLOWMODREQ", "Airflow", 1..5, marker = false);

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

    /**
     * Pure: what the car takes for seat heat [level] (0 off, 1 low, 2 middle, 3 high): 4, 3, 2, 1, the same codes its
     * status readings use (LiveData). Everything in Driftwood counts in levels; only [commands] knows the codes. Until
     * 2.4.0 the level itself was sent, so 1 was the hottest and 3 the lowest (found by the owner, 2026-12-24).
     */
    fun seatCode(level: Int): Int = 4 - level

    /** Pure: the bridge commands for one press, in order (global properties: no area). [value]: a seat's level, not its code. */
    fun commands(c: Control, value: Int): List<String> {
        val id = VhalProps.byName.getValue(c.prop).id
        val sent = if (c == Control.DRIVER_SEAT_HEAT || c == Control.PASSENGER_SEAT_HEAT) seatCode(value) else value
        if (!c.marker) return listOf("SETI $id $sent")
        val marker = VhalProps.byName.getValue(MARKER).id
        return listOf("SETI $marker 1", "SETI $id $sent")
    }

    // ---- airflow mode ----

    /** The climate module's airflow readings (they follow ICC_DRVRBLOWMODREQ; both sides linked). */
    const val AIRFLOW_DRIVER_STATUS = "FISKER_BUS1_ECC_DRVRAIROUTLMOD"
    const val AIRFLOW_PASSENGER_STATUS = "FISKER_BUS1_ECC_PASSAIROUTLMOD"

    /** Pure: an airflow mode's name (1..5), or null for anything else. */
    fun airflowLabel(mode: Int?): String? = when (mode) {
        1 -> "Face"; 2 -> "Face and feet"; 3 -> "Feet"; 4 -> "Feet and windshield"; 5 -> "Windshield"; else -> null
    }

    /** Pure: the next airflow mode for a tap: 1, 2, 3, 4, 5, 1 (not read or out of range: 1). */
    fun airflowNext(mode: Int?): Int = if (mode == null || mode !in 1..5) 1 else mode % 5 + 1

    // ---- set temperatures ----

    /**
     * A set temperature: the head unit's own request ([prop], a FLOAT in °C) and the climate module's reading of it
     * ([status]). Confirmed in the owner's car 2026-12-18 with Fisker's home app disabled (docs/vhal-confirmed.md):
     * SETF ICC_DRVRTSET 22.0 alone, and ECC_DRVRTSETSTS and ECC_PASSTSETSTS both read 22.0 within a second and stay.
     * So it is an ordinary any-gear climate control (VhalBridge.writeTemp: never Demo, never the main thread, only
     * the values [checkTemp] allows, each logged). One SETF, no marker, as tested.
     */
    enum class Temp(val prop: String, val status: String, val label: String) {
        DRIVER("FISKER_BUS1_ICC_DRVRTSET", "FISKER_BUS1_ECC_DRVRTSETSTS", "Driver"),
        PASSENGER("FISKER_BUS1_ICC_PASSTSET", "FISKER_BUS1_ECC_PASSTSETSTS", "Passenger"),
    }

    /**
     * The range Driftwood sends, in half degrees. Only 22.0 was written in the car's test (docs/vhal-confirmed.md);
     * the ends LO (17.5) and HI (32.5) are only read, never sent, until a write of them is confirmed in the car.
     */
    const val TEMP_MIN = 18.0
    const val TEMP_MAX = 32.0
    const val TEMP_STEP = 0.5
    /** The car's HI as read (32.5 read on the owner's car). Shown as HI; never sent. */
    const val TEMP_HI = 32.5
    /** The car's LO as read (the climate module's readings start at 17.5). Shown as LO; never sent. */
    const val TEMP_LO = 17.5

    /** Pure: whether a reading is the car's HI (32.5 and above). */
    fun isHi(c: Double): Boolean = c >= TEMP_HI
    /** Pure: whether a reading is the car's LO (17.5 and below: 16 and 17.5 both read as LO). */
    fun isLo(c: Double): Boolean = c <= TEMP_LO

    /** Pure: [c] on the half degree (the only values sent). */
    fun halfDegree(c: Double): Double = Math.round(c * 2) / 2.0

    /**
     * Pure: one step from [base] ([dir] +1 warmer, -1 cooler), on the half degree, in TEMP_MIN..TEMP_MAX (the values
     * Driftwood sends); null when there is nothing to send that way. A press never goes the wrong way: cooler from 18
     * or below (LO included) and warmer from 32 or above (HI included) give null; warmer from LO gives 18, cooler from
     * HI gives 32. A base between half degrees goes to the next half degree that way (21.3 warmer: 21.5; cooler: 21.0).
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

    /** Pure: the value to send to get back to a reading of [c]: LO as 18, HI as 32, else on the half degree; null unread. */
    fun sendableTemp(c: Double?): Double? = when {
        c == null || !c.isFinite() -> null
        else -> halfDegree(c).coerceIn(TEMP_MIN, TEMP_MAX)
    }

    /**
     * Pure: one step as the owner sees it: [stepTemp], and in Fahrenheit ([fahrenheit]) on until the whole degree
     * shown changes (half a degree Celsius is 0.9 °F, so 22.5 and 23.0 both show 73°): a press always moves the number.
     */
    fun stepTempShown(base: Double, dir: Int, fahrenheit: Boolean): Double? {
        var n = stepTemp(base, dir) ?: return null
        if (!fahrenheit) return n
        while (tempDisplay(n, true) == tempDisplay(base, true)) n = stepTemp(n, dir) ?: break
        return n
    }

    /** Pure: null when [celsius] may be sent for [t], otherwise why not (18..32 in half degrees only). */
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
     * Pure: a set temperature as the strip and the climate screen show it: "HI" / "LO" at the car's ends, else in the
     * car's unit: "68°" (Fahrenheit, whole degrees) or "21.5°" / "22°" (Celsius). The car's value is always Celsius.
     */
    fun tempDisplay(celsius: Double?, fahrenheit: Boolean): String = when {
        celsius == null || !celsius.isFinite() -> "--°"
        isHi(celsius) -> "HI"
        isLo(celsius) -> "LO"
        fahrenheit -> "${Math.round(celsius * 9 / 5 + 32)}°"
        else -> halfDegree(celsius).let { if (it % 1.0 == 0.0) "${it.toInt()}°" else "$it°" }
    }

    /** Sets [t] to [celsius] (VhalBridge.writeTemp: any gear, never Demo or the main thread, [checkTemp]'s values only). */
    fun setTemp(t: Temp, celsius: Double): VhalBridge.Result = VhalBridge.writeTemp(t, celsius)

    /** Pure: the next fan level from [level] (the car's reading 0..7, null unknown) for [dir]; null: nothing to send. */
    fun stepFan(level: Int?, dir: Int): Int? {
        val l = level ?: return null
        val next = if (l <= 0) (if (dir > 0) 1 else return null) else (l + Integer.signum(dir)).coerceIn(1, 7)
        return if (next == l) null else next
    }

    /**
     * What one fan step does (the strip's fan "−" / "+", the scroll wheel, the fan rocker, the climate screen's − and +).
     * Lowering past 1: there is no confirmed fan-off write on this car (ICC_AIRVOLSET takes 1..7 only, and the climate
     * screen has no power-off), so it turns the A/C off instead (ICC_ACSWTREQ, the climate screen's own A/C press),
     * and only when the A/C reads on, so the press can never turn it on. Up from Off (a reading of 0) goes to 1.
     */
    sealed interface FanPlan {
        /** Send fan level [level]. */
        data class Send(val level: Int) : FanPlan
        /** At 1 going lower with the A/C on: press A/C (turns it off). */
        data object AcOff : FanPlan
        /** Up from the strip's Off (the A/C turned off by [AcOff] and still off): press A/C again (turns it back on). */
        data object AcOn : FanPlan
        /** Nothing sent; [note] says why. */
        data class Shown(val note: String) : FanPlan
    }

    /** Pure: the plan for a fan step from [level] (0..7, null not read) for [dir]; [acOn] the A/C reading (null unknown). */
    fun fanPlan(level: Int?, dir: Int, acOn: Boolean?, offByStrip: Boolean = false): FanPlan {
        val d = Integer.signum(dir)
        // the strip's Off: up presses A/C back on only when it reads off (never a press that could turn it off)
        if (offByStrip && acOn != true) return if (d > 0 && acOn == false) FanPlan.AcOn else FanPlan.Shown("Fan off")
        val l = level ?: return FanPlan.Shown("Fan speed not read: nothing sent")
        if (d < 0 && l == 1) return if (acOn == true) FanPlan.AcOff else FanPlan.Shown("Fan 1 (the lowest)")
        if (d < 0 && l <= 0) return FanPlan.Shown("Fan off")
        return stepFan(l, d)?.let { FanPlan.Send(it) } ?: FanPlan.Shown(if (l >= 7) "Fan 7 (the highest)" else "Fan $l of 7")
    }
}

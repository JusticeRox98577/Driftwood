package org.oceanlive.nova.icc

/**
 * The rear passengers' climate panel, pure (RearPanelTest; icc/RearPanelRunner.kt runs it). It is a remote control: it tells which of
 * its buttons is pressed and shows what the head unit sends it. Fisker's launcher did both; where that is gone nobody answers it,
 * so it stands at 00 and its buttons do nothing (seen on a car, 2026-12-30). Its power button switches the panel itself on and off
 * and the volume it shows is the amplifier's own: neither needs anybody.
 */
object RearPanel {
    enum class Button(val prop: String) {
        WARMER("FISKER_BUS1_RAC_TEMPCTRLNC"), COOLER("FISKER_BUS1_RAC_TEMPCTRDEC"),
        FAN_UP("FISKER_BUS1_RAC_BLOWCTRINC"), FAN_DOWN("FISKER_BUS1_RAC_BLOWCTRDEC"),
        AIR_LEFT("FISKER_BUS1_RAC_AIROUTLLEFTBTN"), AIR_RIGHT("FISKER_BUS1_RAC_AIROUTLRIGHTBTN"),
        SEAT_LEFT("FISKER_BUS1_RAC_SEATHREARLEFTBTN"), SEAT_RIGHT("FISKER_BUS1_RAC_SEATHREARRIGHTBTN"),
        LOUDER("FISKER_BUS1_RAC_VOLINC"), QUIETER("FISKER_BUS1_RAC_VOLDEC");
        /** Held, it goes on step by step; a seat or the air direction changes once. */
        val repeats: Boolean get() = this != AIR_LEFT && this != AIR_RIGHT && this != SEAT_LEFT && this != SEAT_RIGHT
    }

    /** ALL that is ever sent for the panel (VhalBridge.writeRear), with its values: what it shows, and the rear air direction. */
    enum class Out(val prop: String, val label: String, private val values: ClosedFloatingPointRange<Double>, private val step: Double = 1.0, private val also: Double? = null) {
        /** °C, also where the panel shows °F. */
        TEMP("FISKER_BUS1_ICC_REARTSETSYNC", "temperature shown", ClimateControl.TEMP_MIN..ClimateControl.TEMP_MAX, 0.5),
        /** 1 to 7; 15: no fan. */
        FAN("FISKER_BUS1_ICC_REARAIRVOLSETSYNC", "fan shown", 1.0..7.0, also = NO_FAN.toDouble()),
        /** The car's seat codes: 1 high .. 4 off. */
        SEAT_LEFT("FISKER_BUS1_ICC_REARLESEATHEATGSYNC", "left seat shown", 1.0..4.0),
        SEAT_RIGHT("FISKER_BUS1_ICC_REARRISEATHEATGSYNC", "right seat shown", 1.0..4.0),
        /** 0 °C, 1 °F. */
        UNIT("FISKER_BUS1_ICC_TEMPUNIT", "unit", 0.0..1.0),
        /** 1 face, 2 face and feet, 3 feet. Its 4 shuts the rear air off and isn't sent. */
        AIR("FISKER_BUS1_ICC_BACKROWAIROUTLMODREQ", "air direction", 1.0..3.0);

        fun takes(v: Double): Boolean = v.isFinite() && (v == also || v in values && v % step == 0.0)
        fun command(v: Double): String = VhalProps.byName.getValue(prop).let { p -> if (p.t == "F") "SETF ${p.id} ${ClimateControl.tempText(v)}" else "SETI ${p.id} ${v.toInt()}" }
    }
    const val NO_FAN = 15

    /** The panel and the climate, as the car reads them (null: not read). [heard]: its message arrives; [on], [unlocked]: as it says. */
    data class Readings(val heard: Boolean? = null, val on: Boolean? = null, val unlocked: Boolean? = null, val temp: Double? = null, val fan: Int? = null,
                        val power: Boolean? = null, val seatLeft: Int? = null, val seatRight: Int? = null, val air: Int? = null) {
        /** Its buttons can be pressed. */
        val answers: Boolean get() = heard == true && on == true && unlocked == true
    }

    /** What [Readings] is read from, in this order; the temperature is the driver's, on the car's side of the wheel. */
    fun readProps(rhd: Boolean): List<String> = listOf("FISKER_BUS1_RAC_0X381_STATUS", "FISKER_BUS1_RAC_REOPERPANSTS", "FISKER_BUS1_RAC_REOPERPANLOCKSTS",
        (if (rhd) ClimateControl.Temp.PASSENGER else ClimateControl.Temp.DRIVER).status, LiveCatalog.FAN, ClimateControl.StockControl.POWER.status,
        ClimateControl.StockControl.REAR_LEFT_SEAT.status, ClimateControl.StockControl.REAR_RIGHT_SEAT.status, "FISKER_BUS1_ECC_BACKROWAIROUTLMODSTS")

    /** Pure: whether the panel's own message, power and lock, read in the same look as its buttons, let them be pressed. Unread: no. */
    fun mayPress(status: Int, on: Int, unlocked: Int): Boolean = status == 0 && on == 1 && unlocked == 1

    fun readings(raw: List<Double?>): Readings {
        fun int(i: Int, r: IntRange) = raw.getOrNull(i)?.takeIf { it % 1.0 == 0.0 }?.toInt()?.takeIf { it in r }
        return Readings(heard = int(0, 0..1)?.let { it == 0 }, on = int(1, 0..1)?.let { it == 1 }, unlocked = int(2, 0..1)?.let { it == 1 },
            temp = raw.getOrNull(3)?.takeIf { it in 15.0..35.0 }, fan = int(4, 0..7), power = int(5, 0..255)?.let { it == 1 },
            seatLeft = int(6, 1..4), seatRight = int(7, 1..4), air = int(8, 0..3))
    }

    /** What the panel should show now; what isn't read is left as it stands there. */
    fun shows(r: Readings, fahrenheit: Boolean): Map<Out, Double> = buildMap {
        ClimateControl.sendableTemp(r.temp)?.let { put(Out.TEMP, it) }
        when { r.power == false || r.fan == 0 -> put(Out.FAN, NO_FAN.toDouble()); r.fan != null -> put(Out.FAN, r.fan.toDouble()) }
        r.seatLeft?.let { put(Out.SEAT_LEFT, it.toDouble()) }; r.seatRight?.let { put(Out.SEAT_RIGHT, it.toDouble()) }
        put(Out.UNIT, if (fahrenheit) 1.0 else 0.0)
    }

    /** The next air direction from the reading [now] (0 face, 1 face and feet, 2 feet, 3 shut), as [Out.AIR] takes it; null: not read. */
    fun nextAir(now: Int?, dir: Int): Int? = when (now) { null -> null; 3 -> 1; else -> Math.floorMod(now + Integer.signum(dir), 3) + 1 }

    /**
     * Its presses: 1 pressed, 2 held, as long as the finger is on it (0.2 to 0.5 s for a tap, seen on a car). A button that is already
     * down at the first look, or after a gap, counts only once it was let go.
     */
    class Presses {
        private val n = Button.entries.size
        private val was = IntArray(n) { CarButtons.UNREAD }
        private val since = LongArray(n)
        private val next = LongArray(n)
        private val counts = BooleanArray(n)

        fun reset() { was.fill(CarButtons.UNREAD); counts.fill(false) }

        /** [raw]: by [Button]'s order. [press]: the button, and whether it is a held one's repeat. */
        fun tick(raw: IntArray, now: Long, press: (Button, Boolean) -> Unit) {
            for (i in 0 until n) {
                val v = raw[i]; val before = was[i]
                was[i] = v
                if (v != 1 && v != 2) { counts[i] = false; continue }
                if (before == 0) { counts[i] = true; since[i] = now; next[i] = now + FIRST_REPEAT_MS; press(Button.entries[i], false) }
                else if (v == 2 && counts[i] && Button.entries[i].repeats && now >= next[i] && now - since[i] <= CarButtons.MAX_HOLD_MS) {
                    next[i] = now + REPEAT_MS; press(Button.entries[i], true)
                }
            }
        }
    }
    const val FIRST_REPEAT_MS = 700L
    const val REPEAT_MS = 400L
}

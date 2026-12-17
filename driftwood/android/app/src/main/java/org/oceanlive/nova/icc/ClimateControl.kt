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
}

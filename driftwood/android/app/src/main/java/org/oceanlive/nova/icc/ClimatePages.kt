package org.oceanlive.nova.icc

import kotlin.math.abs

/*
 * The climate display strip's pages (icc/ClimateOverlay.kt): the pure parts, tested without Android (ClimatePagesTest).
 *
 * Fisker's home app (and its strip) is disabled on the car, so nothing is pressed underneath any more: every button
 * goes through Driftwood's own paths (VhalBridge.writeClimate, writeTemp, the media volume). Exactly three pages,
 * changed only by swiping the bar left or right (no swap button, no page switch), each eight places from the
 * driver's side (mirrored for right-hand drive):
 *  1. Climate: driver temperature, chevron, fan + level, front defrost, rear defrost, volume + level, chevron,
 *     passenger temperature.
 *  2. Heat: driver seat heat, chevron, driver seat cooling (not available yet), wheel heat, MAX A/C, passenger seat
 *     cooling (not available), chevron, passenger seat heat.
 *  3. Air: driver airflow, chevron, A/C, recirculation, AUTO, fan + level, chevron, passenger airflow.
 * A chevron opens the full climate screen on the main display. Temperature, fan and volume are "adjustable": a tap
 * selects one, then a swipe up or down on it steps it. The owner's dock shortcuts are no longer on this strip: the
 * dock's own strip shows them, on by default ([dockStripOn]).
 *
 * No vent (air outlet) motor control: those need an in-car test first. Airflow MODE is confirmed (ClimateControl.AIRFLOW).
 */
object ClimatePages {
    const val CLIMATE = 0
    const val HEAT = 1
    const val AIR = 2
    const val PAGES = 3

    /** Places on every page. */
    const val SLOTS = 8

    /** How far a swipe must go to change the page, in the climate display's pixels (118-128 dpi: about 16-17 mm). */
    const val SWIPE_PX = 80f
    /** How far up or down a swipe on a selected temperature, fan or volume must go to step it once. */
    const val STEP_PX = 22f
    /** A finger that moved less than this is a tap. */
    const val TAP_SLOP_PX = 14f
    /** A selection (temperature, fan, volume) ends this long after the last touch. */
    const val SELECT_MS = 6_000L

    fun title(page: Int): String = when (page) {
        HEAT -> "Heat"
        AIR -> "Air"
        else -> "Climate"
    }

    /** One place on the bar. */
    sealed interface Slot {
        data class Temp(val driver: Boolean) : Slot
        /** Opens the full climate screen on the main display ([up]: drawn pointing up). */
        data class Chevron(val up: Boolean) : Slot
        data object Fan : Slot
        /** An on/off climate control (front / rear defrost, A/C, recirculation, AUTO, wheel heat). */
        data class Toggle(val control: ClimateControl.Control) : Slot
        data object Volume : Slot
        data class Seat(val driver: Boolean) : Slot
        /** Seat cooling: not available yet (no confirmed control), drawn greyed. */
        data class SeatCool(val driver: Boolean) : Slot
        data object MaxAc : Slot
        data class Airflow(val driver: Boolean) : Slot
    }

    /** Pure: page [page]'s places, from the driver's side. */
    fun page(page: Int): List<Slot> = when (page) {
        HEAT -> listOf(Slot.Seat(true), Slot.Chevron(up = true), Slot.SeatCool(true), Slot.Toggle(ClimateControl.Control.WHEEL_HEAT),
            Slot.MaxAc, Slot.SeatCool(false), Slot.Chevron(up = false), Slot.Seat(false))
        AIR -> listOf(Slot.Airflow(true), Slot.Chevron(up = false), Slot.Toggle(ClimateControl.Control.AC),
            Slot.Toggle(ClimateControl.Control.RECIRC), Slot.Toggle(ClimateControl.Control.AUTO), Slot.Fan,
            Slot.Chevron(up = true), Slot.Airflow(false))
        else -> listOf(Slot.Temp(true), Slot.Chevron(up = false), Slot.Fan, Slot.Toggle(ClimateControl.Control.FRONT_DEFROST),
            Slot.Toggle(ClimateControl.Control.REAR_DEFROST), Slot.Volume, Slot.Chevron(up = false), Slot.Temp(false))
    }

    /** Pure: the places left to right on the display ([rhd]: right-hand drive, the driver's side on the right). */
    fun laidOut(page: Int, rhd: Boolean): List<Slot> = page(page).let { if (rhd) it.reversed() else it }

    /** Pure: a place that a tap selects and a vertical swipe steps. */
    fun adjustable(s: Slot): Boolean = s is Slot.Temp || s == Slot.Fan || s == Slot.Volume

    /** Pure: whether the place does anything yet (seat cooling doesn't). */
    fun available(s: Slot): Boolean = s !is Slot.SeatCool

    const val UNAVAILABLE_NOTE = "Seat cooling isn't available yet"

    /** Pure: the climate control a place sends (VhalBridge.writeClimate), or null (temperature, volume, chevrons, MAX). */
    fun control(s: Slot): ClimateControl.Control? = when (s) {
        is Slot.Toggle -> s.control
        is Slot.Seat -> if (s.driver) ClimateControl.Control.DRIVER_SEAT_HEAT else ClimateControl.Control.PASSENGER_SEAT_HEAT
        is Slot.Airflow -> ClimateControl.Control.AIRFLOW          // both sides: the driver's request (they are linked)
        Slot.Fan -> ClimateControl.Control.FAN
        else -> null
    }

    // ---- gestures ----

    enum class Gesture { TAP, NEXT_PAGE, PREVIOUS_PAGE, STEP_UP, STEP_DOWN, NONE }

    /**
     * Pure: a finished touch that moved [dx], [dy]: a whole [SWIPE_PX] sideways (more across than down) changes the
     * page (left: the next); on a [selected] adjustable place, [STEP_PX] up or down (more down than across) steps it;
     * a finger that hardly moved is a tap; anything else does nothing.
     */
    fun gesture(dx: Float, dy: Float, selected: Boolean): Gesture = when {
        abs(dx) >= SWIPE_PX && abs(dx) > abs(dy) -> if (dx < 0) Gesture.NEXT_PAGE else Gesture.PREVIOUS_PAGE
        selected && abs(dy) >= STEP_PX && abs(dy) > abs(dx) -> if (dy < 0) Gesture.STEP_UP else Gesture.STEP_DOWN
        abs(dx) < TAP_SLOP_PX && abs(dy) < TAP_SLOP_PX -> Gesture.TAP
        else -> Gesture.NONE
    }

    /**
     * Pure: how many steps a vertical drag of [dy] so far gives on a selected place, [done] already taken during this
     * drag (so a long drag steps several times, one per [STEP_PX]). Positive: up (warmer, faster, louder).
     */
    fun dragSteps(dy: Float, done: Int): Int = ((-dy) / STEP_PX).toInt() - done

    /** Pure: the page after a swipe of [dx] on [page]: left to the next, right to the one before, never past the ends. */
    fun afterSwipe(page: Int, dx: Float, threshold: Float = SWIPE_PX): Int = when {
        abs(dx) < threshold -> page
        dx < 0 -> page + 1
        else -> page - 1
    }.coerceIn(0, PAGES - 1)

    /** Pure: the place under [x] on a bar from [left] to [right] with [slots] places (-1: outside). */
    fun slotAt(x: Float, left: Float, right: Float, slots: Int = SLOTS): Int {
        if (x < left || x >= right || right <= left) return -1
        return ((x - left) / ((right - left) / slots)).toInt().coerceIn(0, slots - 1)
    }

    // ---- what a place shows ----

    /** How a place is drawn: [ACTIVE] lit (glow, filled icon), [PLAIN] white at ~70%, [UNAVAILABLE] grey at ~30%. */
    enum class Tone(val alpha: Float) { ACTIVE(1f), PLAIN(.7f), UNAVAILABLE(.3f) }

    /**
     * The climate as the strip last read it (null: not read). Seat levels are the last sent from here (their status
     * reading is unconfirmed). [airflow] is the climate module's reading (1..5).
     */
    data class Readings(
        val driverT: Double? = null,
        val passengerT: Double? = null,
        val fan: Int? = null,
        val volume: Int? = null,
        val volumeMax: Int? = null,
        val toggles: Map<ClimateControl.Control, Boolean?> = emptyMap(),
        val seats: Map<Boolean, Int> = emptyMap(),
        val airflow: Int? = null,
        val maxAc: Boolean = false,
    )

    /** What a place shows: its [text] (null: icon only), [tone], [dots] (seat heat level 0..3, null: none) and words for a screen reader. */
    data class Look(val text: String?, val tone: Tone, val dots: Int?, val description: String)

    /** Pure: [s]'s look from [r], temperatures in °F when [fahrenheit]; [selected]: the place a swipe steps now. */
    fun look(s: Slot, r: Readings, fahrenheit: Boolean, selected: Boolean = false): Look = when (s) {
        is Slot.Temp -> {
            val t = if (s.driver) r.driverT else r.passengerT
            val who = if (s.driver) "Driver" else "Passenger"
            Look(ClimateControl.tempDisplay(t, fahrenheit), if (selected) Tone.ACTIVE else Tone.PLAIN, null,
                "$who temperature ${ClimateControl.tempDisplay(t, fahrenheit)}. " +
                    if (selected) "Swipe up for warmer, down for cooler" else "Tap, then swipe up or down")
        }
        is Slot.Chevron -> Look(null, Tone.PLAIN, null, "Open the climate screen")
        Slot.Fan -> Look(r.fan?.let { if (it == 0) "Off" else "$it" } ?: "-", if (selected) Tone.ACTIVE else Tone.PLAIN, null,
            "Fan ${r.fan?.let { if (it == 0) "off" else "$it of 7" } ?: "not known"}. " +
                if (selected) "Swipe up for faster, down for slower" else "Tap, then swipe up or down")
        Slot.Volume -> Look(r.volume?.toString() ?: "-", if (selected) Tone.ACTIVE else Tone.PLAIN, null,
            "Volume ${r.volume?.let { v -> r.volumeMax?.let { "$v of $it" } ?: "$v" } ?: "not known"}. " +
                if (selected) "Swipe up for louder, down for quieter" else "Tap, then swipe up or down")
        is Slot.Toggle -> {
            val on = r.toggles[s.control]
            Look(if (s.control == ClimateControl.Control.AUTO) "AUTO" else if (s.control == ClimateControl.Control.AC) "A/C" else null,
                if (on == true) Tone.ACTIVE else Tone.PLAIN, null,
                "${s.control.label} ${when (on) { true -> "on"; false -> "off"; null -> "state not known" }}. Tap to switch")
        }
        is Slot.Seat -> {
            val l = r.seats[s.driver]?.coerceIn(0, 3)
            val who = if (s.driver) "Driver" else "Passenger"
            Look(null, if ((l ?: 0) > 0) Tone.ACTIVE else Tone.PLAIN, l ?: 0,
                "$who seat heat ${when (l) { null -> "not known"; 0 -> "off"; else -> "level $l of 3" }}. " +
                    seatNext(l).let { if (it == 0) "Tap to turn off" else "Tap for level $it" })
        }
        is Slot.SeatCool -> Look(null, Tone.UNAVAILABLE, null, UNAVAILABLE_NOTE)
        Slot.MaxAc -> Look("MAX", if (r.maxAc) Tone.ACTIVE else Tone.PLAIN, null,
            if (r.maxAc) "MAX A/C on. Tap to put the climate back" else "MAX A/C. Tap for full cooling")
        is Slot.Airflow -> Look(null, if (r.airflow in 1..5) Tone.ACTIVE else Tone.PLAIN, null,
            "Airflow ${ClimateControl.airflowLabel(r.airflow)?.lowercase() ?: "not known"}. Tap for " +
                (ClimateControl.airflowLabel(ClimateControl.airflowNext(r.airflow))?.lowercase() ?: "the next"))
    }

    /** Pure: a seat's next level for a tap, from its [level] now (null: not known, taken as off): 0, 1, 2, 3, 0. */
    fun seatNext(level: Int?): Int = ((level ?: 0).coerceIn(0, 3) + 1) % 4

    /** Pure: the value a tap on [s] sends ([level]: a seat's level or the airflow mode now). Toggles send 1. */
    fun valueFor(s: Slot, level: Int? = null): Int = when (s) {
        is Slot.Seat -> seatNext(level)
        is Slot.Airflow -> ClimateControl.airflowNext(level)
        else -> 1
    }

    /** Pure: a set temperature from its reading's raw text (°C), or null when not read or out of the car's range. */
    fun tempOf(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 15.0..35.0 }

    /** Pure: an on/off status reading's raw text: true for 1, false for 0, null when not read or anything else. */
    fun onOff(raw: String?): Boolean? = when (raw?.trim()?.toDoubleOrNull()) {
        1.0 -> true
        0.0 -> false
        else -> null
    }

    /** Pure: a whole-number reading in [range], or null. */
    fun intOf(raw: String?, range: IntRange): Int? =
        raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it == Math.floor(it) }?.toInt()?.takeIf { it in range }

    /** The readings the strip polls while it shows (one batched, read-only bridge request). */
    val STATUS_PROPS: List<String> = listOf(
        ClimateControl.Temp.DRIVER.status, ClimateControl.Temp.PASSENGER.status, LiveCatalog.FAN,
        ClimateControl.AIRFLOW_DRIVER_STATUS,
    ) + listOf(ClimateControl.Control.AC, ClimateControl.Control.AUTO, ClimateControl.Control.RECIRC,
        ClimateControl.Control.FRONT_DEFROST, ClimateControl.Control.REAR_DEFROST, ClimateControl.Control.WHEEL_HEAT)
        .map { LiveCatalog.CLIMATE_STATUS.getValue(it) } + listOf(VhalBridge.WriteRules.VOLUME_STATUS)

    /** Where the amplifier's volume reading (AMP_MAIVOLSETSTS: what is heard) is in [STATUS_PROPS]. */
    const val VOLUME_INDEX = 10

    /** How often the strip rereads the car while it shows. */
    const val POLL_MS = 2_000L

    /**
     * Pure: the readings from a batch's raw texts (in [STATUS_PROPS] order), keeping [old]'s seats and MAX. The volume
     * is the amplifier's reading (of AmpVolume.MAX) when it was read, else [old]'s (Android's, without the bridge).
     */
    fun readings(raw: List<String?>, old: Readings): Readings {
        fun at(i: Int) = raw.getOrNull(i)
        val toggles = listOf(ClimateControl.Control.AC, ClimateControl.Control.AUTO, ClimateControl.Control.RECIRC,
            ClimateControl.Control.FRONT_DEFROST, ClimateControl.Control.REAR_DEFROST, ClimateControl.Control.WHEEL_HEAT)
            .mapIndexed { k, c -> c to onOff(at(4 + k)) }.toMap()
        val amp = AmpVolume.reading(at(VOLUME_INDEX))
        return old.copy(driverT = tempOf(at(0)), passengerT = tempOf(at(1)), fan = intOf(at(2), 0..7),
            airflow = intOf(at(3), 1..5), toggles = toggles,
            volume = amp ?: old.volume, volumeMax = if (amp != null) AmpVolume.MAX else old.volumeMax)
    }

    /**
     * The strip's sizes, in the climate display's own pixels (1280 x 400, only the top [STRIP_H] rows shown). Kept here
     * so the tests can check them: each place at least 48 dp both ways at the display's [DPI].
     */
    object Sizes {
        const val WIDTH = 1280
        const val STRIP_H = 66
        const val DPI = 128
        /** The bar's inset in the black strip. */
        const val INSET = 4
        const val RADIUS = 28f
        const val ICON_PX = 34f
        const val TEXT_PX = 26f

        /** Pure: 48 dp in this display's pixels (rounded up). */
        fun minTouchPx(dpi: Int = DPI): Int = Math.ceil(48.0 * dpi / 160.0).toInt()
        fun barW(): Int = WIDTH - 2 * INSET
        fun barH(): Int = STRIP_H - 2 * INSET
        fun slotW(slots: Int = SLOTS): Float = barW().toFloat() / slots
        /** Pure: [px] pixels as millimetres on this display. */
        fun mm(px: Float, dpi: Int = DPI): Float = px / dpi * 25.4f
    }

    /** The bar's gradient: navy at the ends, brighter royal blue in the middle (the owner's community mockups). */
    const val BAR_END = 0xFF1A2390.toInt()
    const val BAR_MID = 0xFF2B3BC4.toInt()

    /**
     * Pure: whether the dock's own strip shows. [saved]: the owner's choice in Settings, Dock shortcuts (null: never
     * chosen). The climate display strip no longer carries the shortcuts, so unchosen it is on everywhere
     * ([climateDisplay] is kept for the callers; it no longer turns the dock's strip off).
     */
    @Suppress("UNUSED_PARAMETER")
    fun dockStripOn(saved: Boolean?, climateDisplay: Boolean): Boolean = saved ?: true
}

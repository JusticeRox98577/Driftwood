package org.oceanlive.nova.icc

import kotlin.math.abs

/*
 * The climate display strip's pages (icc/ClimateOverlay.kt): the pure parts, tested without Android (ClimatePagesTest).
 *
 * Every button goes through Driftwood's own paths (VhalBridge.writeClimate, writeTemp, the media volume); nothing is pressed
 * underneath. Two pages, and a third for who wants it, changed only by swiping the bar left or right, each from the driver's
 * side (mirrored for right-hand drive):
 *  1. Climate: driver temperature, fan, front defrost, Climate, rear defrost, volume, passenger temperature. They stand over
 *     the car's own keys for them, so they have no "−" and "+": a tap on a temperature is SYNC, on the fan the climate on or off
 *     (holding it: AUTO), on the volume the speakers off or on, as on the OV Oops strip (icc/StockStripPages.kt).
 *  2. Comfort: driver seat heat, wheel heat, A/C, AUTO, Climate, MAX A/C, recirculation, airflow, passenger seat heat.
 *  3. Adjust (off unless switched on): "−" and "+" for both temperatures, the fan and the volume; MAX A/C, Climate, AUTO.
 * "Climate" (in the middle of every page) opens the full climate screen on the main display. One tap on a "−" or "+" is one
 * step ([zoneAt], [tapAction]). No selecting, no dragging up or down (that never worked on the car: see [zoneAt]). The owner's
 * dock shortcuts are on the dock's own strip, on by default ([dockStripOn]).
 *
 * No vent (air outlet) motor control: those need an in-car test first. Airflow MODE is confirmed (ClimateControl.AIRFLOW).
 */
object ClimatePages {
    const val CLIMATE = 0
    const val COMFORT = 1
    /** Off unless the driver switches it on (ClimateOverlay.adjustPageEnabled), as on OV Oops. */
    const val ADJUST = 2
    const val PAGES = 3
    fun pageCount(adjust: Boolean): Int = if (adjust) PAGES else PAGES - 1

    /** Places on the first and the third page, and on the second, which has none with a "−" and a "+". */
    const val SLOTS = 7
    const val COMFORT_SLOTS = 9

    /** The fan held this long asks for AUTO. */
    const val HOLD_MS = 550L
    /** Pure: whether holding a finger on [s] of [page] does something of its own. */
    fun holds(page: Int, s: Slot): Boolean = page == CLIMATE && s == Slot.Fan

    /** How far a swipe must go to change the page, in the climate display's pixels (118-128 dpi: about 16-17 mm). */
    const val SWIPE_PX = 80f
    /**
     * A finger that moved less than this (either way) is a tap; past it sideways the page starts to follow the finger.
     * About 4 mm: a tap in a moving car wobbles, and must not be taken for the start of a swipe.
     */
    const val TAP_SLOP_PX = 20f
    /** The width of the "−" and "+" hit areas at each end of an adjustable place (about 11 mm at 128 dpi). */
    const val STEP_HIT_PX = 56f
    /** From the middle of a "−" or "+" to where the words between them may begin. */
    const val STEP_CLEAR_PX = 16f

    /** Pure: how far the middle of the "−" and "+" of a theme of the driver's own is from the ends of a place [w] wide: inside the hit areas, and leaving room between them. */
    fun stepAt(w: Float): Float = minOf(22f, w / 8f)

    fun title(page: Int): String = when (page) {
        COMFORT -> "Comfort"
        ADJUST -> "Adjust"
        else -> "Climate"
    }

    /** One place on the bar. */
    sealed interface Slot {
        data class Temp(val driver: Boolean) : Slot
        /** Opens the full climate screen on the main display (drawn as a small thermometer and "Climate"). */
        data object OpenClimate : Slot
        data object Fan : Slot
        /** An on/off climate control (front / rear defrost, A/C, recirculation, AUTO, wheel heat). */
        data class Toggle(val control: ClimateControl.Control) : Slot
        data object Volume : Slot
        data class Seat(val driver: Boolean) : Slot
        data object MaxAc : Slot
        data class Airflow(val driver: Boolean) : Slot
    }

    /** Pure: page [page]'s places, from the driver's side. */
    fun page(page: Int): List<Slot> = when (page) {
        COMFORT -> listOf(Slot.Seat(true), Slot.Toggle(ClimateControl.Control.WHEEL_HEAT), Slot.Toggle(ClimateControl.Control.AC),
            Slot.Toggle(ClimateControl.Control.AUTO), Slot.OpenClimate, Slot.MaxAc, Slot.Toggle(ClimateControl.Control.RECIRC),
            Slot.Airflow(true), Slot.Seat(false))
        ADJUST -> listOf(Slot.Temp(true), Slot.Fan, Slot.MaxAc, Slot.OpenClimate, Slot.Toggle(ClimateControl.Control.AUTO), Slot.Volume, Slot.Temp(false))
        else -> listOf(Slot.Temp(true), Slot.Fan, Slot.Toggle(ClimateControl.Control.FRONT_DEFROST), Slot.OpenClimate,
            Slot.Toggle(ClimateControl.Control.REAR_DEFROST), Slot.Volume, Slot.Temp(false))
    }

    /**
     * Pure: the places left to right on the display ([rhd]: right-hand drive, the driver's side on the right). On the first
     * page only the temperatures change ends: the fan and the volume stay over the car's own keys for them.
     */
    fun laidOut(page: Int, rhd: Boolean): List<Slot> = page(page).let { l ->
        when {
            !rhd -> l
            page == COMFORT -> l.reversed()
            else -> l.map { if (it is Slot.Temp) Slot.Temp(!it.driver) else it }
        }
    }

    /** Pure: a place with a "−" and a "+" (temperature, fan, volume). */
    fun adjustable(s: Slot): Boolean = s is Slot.Temp || s == Slot.Fan || s == Slot.Volume

    /** Pure: whether [s] has its "−" and "+" on [page]: only on the third. On the first they are figures over the car's own keys. */
    fun steps(page: Int, s: Slot): Boolean = adjustable(s) && page == ADJUST

    /** Where in a place a tap lands: its "−" end (left), its middle, or its "+" end (right). */
    enum class Zone { MINUS, MIDDLE, PLUS }

    /**
     * Pure: the zone of [x] in a place from [left] to [right]: the first [hit] pixels are its "−", the last its "+"
     * (never more than a third of the place each). "−" is always on the left and "+" on the right, on both drive sides.
     *
     * Why this replaced select-then-drag: the old strip drew two tiny arrows beside a selected value that looked like
     * buttons but were only decoration. A tap on them was a tap on the selected place, which ended the selection
     * (temperature, fan) or turned the speakers off (volume): nothing ever stepped. The only real input was a vertical
     * drag of 22 px begun on an already-selected place, on a bar 58 px (11 mm) tall, after a first tap that had to stay
     * within 14 px: in a moving car that hardly ever happened.
     */
    fun zoneAt(x: Float, left: Float, right: Float, hit: Float = STEP_HIT_PX): Zone {
        val h = minOf(hit, (right - left) / 3f)
        return when {
            x < left + h -> Zone.MINUS
            x >= right - h -> Zone.PLUS
            else -> Zone.MIDDLE
        }
    }

    /** What a tap does: one step down or up, speakers off or on, press the place, or nothing. */
    enum class TapAction { STEP_DOWN, STEP_UP, MUTE, PRESS, SYNC, POWER, NONE }

    /**
     * Pure: a tap on [s] in [zone]. On temperature, fan and volume the "−" steps down and the "+" up; the middle of
     * the volume place turns the speakers off or on; the middle of a temperature or the fan does nothing. Without them
     * ([steps]) a temperature is SYNC, the fan the climate's switch and the volume the speakers. Every other place is pressed wherever it is tapped.
     */
    fun tapAction(s: Slot, zone: Zone, steps: Boolean = true): TapAction = when {
        !adjustable(s) -> TapAction.PRESS
        !steps -> when (s) { Slot.Fan -> TapAction.POWER; Slot.Volume -> TapAction.MUTE; else -> TapAction.SYNC }
        zone == Zone.MINUS -> TapAction.STEP_DOWN
        zone == Zone.PLUS -> TapAction.STEP_UP
        s == Slot.Volume -> TapAction.MUTE
        else -> TapAction.NONE
    }

    /** Pure: a step's direction (-1, +1) for [a], 0 for anything else. */
    fun stepDir(a: TapAction): Int = when (a) {
        TapAction.STEP_DOWN -> -1
        TapAction.STEP_UP -> 1
        else -> 0
    }

    /** One tap's target: the place's index on the bar, the place, and where in it. */
    data class Hit(val index: Int, val slot: Slot, val zone: Zone)

    /**
     * Pure: what is under [x] on page [page] of a bar from [left] to [right] ([rhd]: right-hand drive). A finger just
     * outside the bar's ends (its inset) counts as the end place; null only for an empty bar.
     */
    fun hitAt(x: Float, left: Float, right: Float, page: Int, rhd: Boolean): Hit? {
        if (right <= left) return null
        val slots = laidOut(page, rhd)
        val i = slotAt(x.coerceIn(left, right - .01f), left, right, slots.size)
        if (i < 0) return null
        val w = (right - left) / slots.size
        return Hit(i, slots[i], zoneAt(x, left + w * i, left + w * (i + 1)))
    }

    /** Pure: the climate control a place sends (VhalBridge.writeClimate), or null (temperature, volume, Climate, MAX). */
    fun control(s: Slot): ClimateControl.Control? = when (s) {
        is Slot.Toggle -> s.control
        is Slot.Seat -> if (s.driver) ClimateControl.Control.DRIVER_SEAT_HEAT else ClimateControl.Control.PASSENGER_SEAT_HEAT
        is Slot.Airflow -> ClimateControl.Control.AIRFLOW          // both sides: the driver's request (they are linked)
        Slot.Fan -> ClimateControl.Control.FAN
        else -> null
    }

    // ---- gestures ----

    enum class Gesture { TAP, NEXT_PAGE, PREVIOUS_PAGE, NONE }

    /**
     * Pure: a finished touch that moved [dx], [dy]: a whole [SWIPE_PX] sideways (more across than down) changes the
     * page (left: the next); a finger that moved less than [TAP_SLOP_PX] both ways is a tap; anything else (a short
     * slide, an up or down drag) does nothing.
     */
    fun gesture(dx: Float, dy: Float): Gesture = when {
        abs(dx) >= SWIPE_PX && abs(dx) > abs(dy) -> if (dx < 0) Gesture.NEXT_PAGE else Gesture.PREVIOUS_PAGE
        abs(dx) < TAP_SLOP_PX && abs(dy) < TAP_SLOP_PX -> Gesture.TAP
        else -> Gesture.NONE
    }

    /**
     * Pure: whether a touch that ended as a [Gesture.TAP] really taps: not when the page followed the finger on the
     * way ([swiped]: it went past the tap slop sideways and came back), which was visibly a swipe.
     */
    fun tapAfter(swiped: Boolean): Boolean = !swiped

    /** Pure: whether a touch that has moved [dx], [dy] so far is a swipe (the page follows the finger from then on). */
    fun swiping(dx: Float, dy: Float): Boolean = abs(dx) >= TAP_SLOP_PX && abs(dx) > abs(dy)

    /** Pure: the page after a swipe of [dx] on [page]: left to the next, right to the one before, never past the ends. */
    fun afterSwipe(page: Int, dx: Float, threshold: Float = SWIPE_PX, pages: Int = PAGES): Int = when {
        abs(dx) < threshold -> page
        dx < 0 -> page + 1
        else -> page - 1
    }.coerceIn(0, pages - 1)

    /** Pure: the place under [x] on a bar from [left] to [right] with [slots] places (-1: outside). */
    fun slotAt(x: Float, left: Float, right: Float, slots: Int = SLOTS): Int {
        if (x < left || x >= right || right <= left) return -1
        return ((x - left) / ((right - left) / slots)).toInt().coerceIn(0, slots - 1)
    }

    // ---- what a place shows ----

    /** How a place is drawn: [ACTIVE] on, [PLAIN] not. */
    enum class Tone { ACTIVE, PLAIN }

    /**
     * The climate as the strip last read it (null: not read). The stock strip reads front seat levels, falling back to the last sent level. [airflow] is the climate module's reading (1..5).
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
        /** The speakers turned off (AmpMute.isMuted): the speaker is drawn with a slash. */
        val muted: Boolean = false,
        /** Turned off from the strip by lowering the fan past 1 (the A/C press), while the A/C still reads off. */
        val fanOff: Boolean = false,
        /** The climate is on, and SYNC (icc/StockStripPages.kt). */
        val power: Boolean? = null,
        val sync: Boolean? = null,
    )

    /** What a place shows: its [text] (null: icon only), [tone], [dots] (seat heat level 0..3, null: none) and words for a screen reader. */
    data class Look(val text: String?, val tone: Tone, val dots: Int?, val description: String)

    /** Pure: [s]'s look from [r], temperatures in °F when [fahrenheit]. */
    fun look(s: Slot, r: Readings, fahrenheit: Boolean, steps: Boolean = true): Look = when (s) {
        is Slot.Temp -> {
            val t = if (s.driver) r.driverT else r.passengerT
            val who = if (s.driver) "Driver" else "Passenger"
            Look(ClimateControl.tempDisplay(t, fahrenheit), Tone.PLAIN, null,
                "$who temperature ${ClimateControl.tempDisplay(t, fahrenheit)}. " + if (steps) "Tap minus for cooler, plus for warmer"
                    else if (r.sync == true) "Linked with the other side. Tap to separate them" else "Tap to link both sides")
        }
        Slot.OpenClimate -> Look("Climate", Tone.PLAIN, null, "Open the climate screen")
        Slot.Fan -> if (r.fanOff || r.fan == 0 || StockClimate.off(r.power, r.fan, r.toggles[ClimateControl.Control.AC])) Look("Off", Tone.PLAIN, null, if (steps) "Fan off. Tap plus to turn it on" else "Fan off. Tap to turn the climate on")
            else Look(r.fan?.toString() ?: "-", Tone.PLAIN, null,
            "Fan ${r.fan?.let { "$it of 7" } ?: "not known"}. " + if (steps) "Tap minus for slower, plus for faster" else "Tap to turn the climate off, hold for AUTO")
        Slot.Volume -> if (r.muted) Look("Off", Tone.PLAIN, null,
            if (steps) "Speakers off. Tap the speaker or plus to turn them on" else "Speakers off. Tap to turn them on")
        else Look(r.volume?.toString() ?: "-", Tone.PLAIN, null,
            "Volume ${r.volume?.let { v -> r.volumeMax?.let { "$v of $it" } ?: "$v" } ?: "not known"}. " +
                if (steps) "Tap minus for quieter, plus for louder, the speaker to turn the speakers off" else "Tap to turn the speakers off")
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
        Slot.MaxAc -> Look("MAX", if (r.maxAc) Tone.ACTIVE else Tone.PLAIN, null,
            if (r.maxAc) "MAX A/C on. Tap to put the climate back" else "MAX A/C. Tap for full cooling")
        is Slot.Airflow -> Look(null, if (r.airflow in 1..5) Tone.ACTIVE else Tone.PLAIN, null,
            "Airflow ${ClimateControl.airflowLabel(r.airflow)?.lowercase() ?: "not known"}. Tap for " +
                (ClimateControl.airflowLabel(ClimateControl.airflowNext(r.airflow))?.lowercase() ?: "the next"))
    }

    /**
     * Pure: what the strip shows at once after one step [dir] on [s] (before the car is reread): the temperature one
     * shown step on (as CarButtonsRunner.temp sends it), the fan one level on (lowering from 1 is left as it is: that
     * may turn the A/C off or do nothing, ClimateControl.fanPlan), the volume one on (left as it is while the speakers
     * are off: "+" then puts back the remembered level, which the runner reports). Unknown values stay unknown.
     */
    fun stepped(r: Readings, s: Slot, dir: Int, fahrenheit: Boolean): Readings = when (s) {
        is Slot.Temp -> {
            val t = if (s.driver) r.driverT else r.passengerT
            val n = t?.let { ClimateControl.stepTempShown(it, dir, fahrenheit) } ?: t
            if (s.driver) r.copy(driverT = n) else r.copy(passengerT = n)
        }
        Slot.Fan -> when {
            r.fanOff -> if (dir > 0) r.copy(fanOff = false) else r
            dir < 0 && r.fan == 1 && r.toggles[ClimateControl.Control.AC] == true -> r.copy(fanOff = true)
            else -> r.copy(fan = ClimateControl.stepFan(r.fan, dir) ?: r.fan)
        }
        Slot.Volume -> if (r.muted || r.volume == null) r
            else r.copy(volume = (r.volume + Integer.signum(dir)).coerceIn(0, r.volumeMax ?: AmpVolume.MAX))
        else -> r
    }

    /** A value shown from a tap, kept over the car's (lagging) reading for a moment ([held]). */
    enum class Held { DRIVER_T, PASSENGER_T, FAN, VOLUME }

    /** Pure: which value a step on [s] changes (null: none). */
    fun heldFor(s: Slot): Held? = when (s) {
        is Slot.Temp -> if (s.driver) Held.DRIVER_T else Held.PASSENGER_T
        Slot.Fan -> Held.FAN
        Slot.Volume -> Held.VOLUME
        else -> null
    }

    /** A value that just went out to the car, from the strip or with the car's own keys. */
    sealed interface Sent {
        /** Both sides when they are linked. */
        data class Temp(val driver: Boolean, val passenger: Boolean, val celsius: Double) : Sent
        /** [level] null: the fan went [off], or came back, with the A/C. */
        data class Fan(val level: Int?, val off: Boolean) : Sent
        data class Volume(val level: Int, val max: Int?, val muted: Boolean) : Sent
    }

    /** Pure: the values [s] sets. */
    fun heldFor(s: Sent): Set<Held> = when (s) {
        is Sent.Temp -> setOfNotNull(Held.DRIVER_T.takeIf { s.driver }, Held.PASSENGER_T.takeIf { s.passenger })
        is Sent.Fan -> setOf(Held.FAN)
        is Sent.Volume -> setOf(Held.VOLUME)
    }

    /** Pure: [r] with [s] in it, but for what a [newer] step already shows further on. */
    fun withSent(r: Readings, s: Sent, newer: Set<Held> = emptySet()): Readings = when (s) {
        is Sent.Temp -> r.copy(driverT = if (s.driver && Held.DRIVER_T !in newer) s.celsius else r.driverT,
            passengerT = if (s.passenger && Held.PASSENGER_T !in newer) s.celsius else r.passengerT)
        is Sent.Fan -> if (Held.FAN in newer) r else r.copy(fan = s.level ?: r.fan, fanOff = s.off)
        is Sent.Volume -> if (Held.VOLUME in newer) r else r.copy(volume = s.level, volumeMax = s.max ?: r.volumeMax, muted = s.muted)
    }

    /**
     * Pure: the car's fresh reading [read], but with the values in [held] (stepped from here less than
     * CarButtons.PENDING_MS ago) kept as [shown] has them: the car's reading follows a moment after a write, and an
     * old reading in between would make the number jump back.
     */
    fun held(read: Readings, shown: Readings, held: Set<Held>): Readings = read.copy(
        driverT = if (Held.DRIVER_T in held) shown.driverT else read.driverT,
        passengerT = if (Held.PASSENGER_T in held) shown.passengerT else read.passengerT,
        fan = if (Held.FAN in held) shown.fan else read.fan,
        volume = if (Held.VOLUME in held) shown.volume else read.volume,
        volumeMax = if (Held.VOLUME in held) shown.volumeMax else read.volumeMax,
        muted = if (Held.VOLUME in held) shown.muted else read.muted,
    )

    /** Pure: a seat's next level for a tap, from its [level] now (null: not known, taken as off): off, 3, 2, 1, off, warmest first. */
    fun seatNext(level: Int?): Int = if (level == null || level <= 0) 3 else level.coerceAtMost(3) - 1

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

    /** Pure: whether the cabin air recirculates, from the car's reading of it: 0 recirculating, 1 outside air. */
    fun recirculates(raw: String?): Boolean? = onOff(raw)?.not()

    /** Pure: whether [c] is on, from its status reading's raw text. */
    fun isOn(c: ClimateControl.Control, raw: String?): Boolean? = if (c == ClimateControl.Control.RECIRC) recirculates(raw) else onOff(raw)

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
            .mapIndexed { k, c -> c to isOn(c, at(4 + k)) }.toMap()
        val amp = AmpVolume.reading(at(VOLUME_INDEX))
        return old.copy(driverT = tempOf(at(0)), passengerT = tempOf(at(1)), fan = intOf(at(2), 0..7),
            airflow = intOf(at(3), 1..5), toggles = toggles,
            volume = amp ?: old.volume, volumeMax = if (amp != null) AmpVolume.MAX else old.volumeMax)
    }

    /**
     * The strip's sizes, in the climate display's own pixels (1280 x 400, only the top [STRIP_H] rows shown). Kept here
     * so the tests can check them: each place at least 48 dp both ways at the display's [DPI].
     */
    /** How many places wide a note's pill may be at most (the middle ones: the ends' "−" and "+" stay in sight). */
    const val NOTE_PLACES = 3

    object Sizes {
        const val WIDTH = 1280
        const val STRIP_H = 66
        const val DPI = 128
        /** The bar's inset in the black strip. */
        const val INSET = 4
        const val RADIUS = 28f
        const val ICON_PX = 40f
        const val TEXT_PX = 26f
        /**
         * The numbers are what is read while driving, and the display is only 66 px high: as large as fits between "−" and "+".
         * Fahrenheit has no halves, so its temperatures can be larger still.
         */
        const val VALUE_PX = 40f
        const val WARMTH_F_PX = 48f
        /** A/C, AUTO, MAX; and "Climate". */
        const val WORD_PX = 34f
        const val NAME_PX = 28f
        /** What a heated seat and the heated wheel are drawn in while they warm. */
        const val WARM = 0xFFFF6656.toInt()
        /** A note's text when it doesn't fit at [TEXT_PX] in the pill. */
        const val NOTE_SMALL_PX = 20f

        /** Pure: 48 dp in this display's pixels (rounded up). */
        fun minTouchPx(dpi: Int = DPI): Int = Math.ceil(48.0 * dpi / 160.0).toInt()
        fun barW(): Int = WIDTH - 2 * INSET
        fun barH(): Int = STRIP_H - 2 * INSET
        fun slotW(slots: Int = SLOTS): Float = barW().toFloat() / slots
        /** Pure: [px] pixels as millimetres on this display. */
        fun mm(px: Float, dpi: Int = DPI): Float = px / dpi * 25.4f
    }

    /**
     * Pure: whether the dock's own strip shows. [saved]: the owner's choice in Settings, Dock shortcuts (null: never
     * chosen). The climate display strip no longer carries the shortcuts, so unchosen it is on everywhere
     * ([climateDisplay] is kept for the callers; it no longer turns the dock's strip off).
     */
    @Suppress("UNUSED_PARAMETER")
    fun dockStripOn(saved: Boolean?, climateDisplay: Boolean): Boolean = saved ?: true
}

/** Pure: whether the strip shows the fan as Off: it was turned off from the strip and the A/C still doesn't read on. */
fun fanOffShown(offByStrip: Boolean, acOn: Boolean?): Boolean = offByStrip && acOn != true

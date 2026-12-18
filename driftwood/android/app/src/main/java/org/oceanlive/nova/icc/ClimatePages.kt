package org.oceanlive.nova.icc

import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.Shortcut
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules
import kotlin.math.abs

/*
 * The climate display strip's pages (icc/ClimateOverlay.kt): the pure parts, tested without Android.
 *  - Page 1, Climate: Fisker's own buttons (Link, Front, Rear, Mute, Passenger), pressed underneath as before, and
 *    Recirculation, sent through the owner's VHAL bridge (ClimateControl.Control.RECIRC, VhalBridge.writeClimate).
 *  - Page 2, Heat: driver seat heat, steering-wheel heat, A/C and passenger seat heat, together (the owner's
 *    mockups). Seat and wheel heat go through VhalBridge.writeClimate; A/C is Fisker's own A/C button, pressed
 *    underneath (see [Ctl.Ac]): an ordinary A/C toggle. No max-A/C or heated-mirrors function is offered: neither is
 *    a confirmed ClimateControl entry on this car yet.
 *  - Page 3, Shortcuts: Climate AUTO, then the owner's shortcuts: the same catalog and the same saved choice as
 *    Settings, Dock shortcuts (ui/DockStripLogic.kt, DockShortcuts), with the same rules (StripRules): what taps
 *    through Fisker's screens works in Park only, an unknown gear is not Park, FiPilot only opens its page.
 * The owner swipes the strip left (next page) or right (previous page), or taps the page switch beside the swap
 * button (easier while driving), which goes round the pages.
 *
 * No vent (air outlet) direction page yet, on purpose: the powered vents need an in-car test before Driftwood sends
 * anything to them. The candidates, for that test (not used anywhere, and not in ClimateControl):
 *   write (ICC -> ECC), FISKER_BUS1_ICC_{LE,MIDLE,MIDRI,RI}OUTL{UPDWN,LERI,DAMPR}MOTACTVCMD, 557843713-557843724
 *     (LEOUTLUPDWN 557843713, LEOUTLLERI 557843714, LEOUTLDAMPR 557843715, MIDLE... 557843716-718,
 *      RI... 557843722-724, MIDRI... 557843719-721; see VhalProps)
 *   status (read), FISKER_BUS1_ECC_*OUTL*MOTACTVSTS, 557842718-557842729.
 * Their values and ranges are unknown; adding them needs a ClimateControl entry and a test in the car first.
 *
 * Why the dock's own strip goes off by default on the car: the owner asked for the shortcuts on the climate display,
 * and two strips with the same buttons on two screens is the confusing part. Where the climate display strip is on,
 * the dock's strip starts off ([dockStripOn]); Settings, Dock shortcuts turns it back on. Without the climate display
 * strip (turned off, an AI box, a phone) the dock's strip stays on, as the only place for the shortcuts.
 */
object ClimatePages {
    const val CLIMATE = 0
    const val HEAT = 1
    /** Temperatures and fan (Fisker's own bar showed them; with Fisker's home app disabled, Driftwood's does). */
    const val AIR = 2
    const val SHORTCUTS = 3
    const val PAGES = 4

    /**
     * Buttons a page shows: 3 each side of the swap button and the page switch, as Fisker's strip has. On the
     * 1280 px climate display that is about 176 px a button at the strip's 66 px ([Sizes]), wide enough for a glyph
     * and a word ("Passenger"); longer names (apps) end in "…".
     */
    const val SLOTS = 6

    /** How far a swipe must go to change the page, in the climate display's pixels (118-128 dpi: about 16-17 mm). */
    const val SWIPE_PX = 80f

    /** The page's name, as the page switch shows it. */
    fun title(page: Int): String = when (page) {
        HEAT -> "Heat"
        AIR -> "Air"
        SHORTCUTS -> "More"
        else -> "Climate"
    }

    // ---- pages 1 and 2: the climate buttons ----

    /** One button on the Climate or Heat page. */
    sealed interface Ctl {
        /** One of Fisker's strip buttons, pressed underneath (ClimateStrip). */
        data class Fisker(val b: ClimateStrip.Button) : Ctl
        /** Recirculation on or off: ClimateControl.Control.RECIRC; its state from FISKER_BUS1_ECC_CIRCSTS when read. */
        data object Recirc : Ctl
        /**
         * A/C on or off: Fisker's own A/C strip button pressed underneath, exactly as the strip's A/C button always did
         * (ClimateStrip.Button.AC). Labelled plainly "A/C" because that is all it does. TODO: a max-A/C button only
         * once a max-A/C ClimateControl entry is confirmed on the car (none is in ClimateControl or docs/vhal-confirmed.md).
         */
        data object Ac : Ctl
        /** Seat heat (driver or passenger): each tap the next level, off, 1, 2, 3, off. */
        data class Seat(val driver: Boolean) : Ctl
        /** Steering-wheel heat on or off. */
        data object Wheel : Ctl
        /**
         * One set-temperature step ([dir] +1 warmer, -1 cooler) for the driver's or passenger's side: the same step as
         * the car's temperature rockers (CarButtonsRunner.temp: ClimateControl.setTemp, the Park-only
         * VhalBridge.writeProp path; refused while driving).
         */
        data class Temp(val driver: Boolean, val dir: Int) : Ctl
        /** One fan step ([dir] +1 faster, -1 slower): ClimateControl.Control.FAN, as the fan rocker (CarButtonsRunner.fan). */
        data class Fan(val dir: Int) : Ctl
    }

    /** Pure: the Climate page, left and right of the middle (driver's side first; ClimateOverlay mirrors it for RHD). */
    fun climatePage(): Pair<List<Ctl?>, List<Ctl?>> =
        listOf<Ctl?>(Ctl.Fisker(ClimateStrip.Button.LINK), Ctl.Recirc, Ctl.Fisker(ClimateStrip.Button.FRONT_DEFROST)) to
            listOf<Ctl?>(Ctl.Fisker(ClimateStrip.Button.REAR_DEFROST), Ctl.Fisker(ClimateStrip.Button.MUTE),
                Ctl.Fisker(ClimateStrip.Button.PASSENGER_UNLINK))

    /**
     * Pure: the Heat page: the driver's seat at the driver's edge, the wheel, A/C by the middle; the passenger's
     * seat at the passenger's edge (the places between are left free, so each seat sits in front of its own person).
     */
    fun heatPage(): Pair<List<Ctl?>, List<Ctl?>> =
        listOf<Ctl?>(Ctl.Seat(driver = true), Ctl.Wheel, Ctl.Ac) to listOf<Ctl?>(null, null, Ctl.Seat(driver = false))

    /**
     * Pure: the Air page: the driver's cooler and warmer at the driver's edge, the fan's slower and faster by the
     * middle, the passenger's cooler and warmer at the passenger's edge.
     */
    fun airPage(): Pair<List<Ctl?>, List<Ctl?>> =
        listOf<Ctl?>(Ctl.Temp(driver = true, dir = -1), Ctl.Temp(driver = true, dir = 1), Ctl.Fan(-1)) to
            listOf<Ctl?>(Ctl.Fan(1), Ctl.Temp(driver = false, dir = -1), Ctl.Temp(driver = false, dir = 1))

    /**
     * Pure: the bridge control for a button that is pressed underneath on Fisker's strip ([fiskerButton]) when the
     * bridge answers: A/C, front and rear defrost have a ClimateControl entry, so they no longer depend on Fisker's
     * strip app (gone with Fisker's home app disabled). Link, Mute and Passenger unlink have none: null.
     */
    fun bridgeFallback(ctl: Ctl): ClimateControl.Control? = when (fiskerButton(ctl)) {
        ClimateStrip.Button.AC -> ClimateControl.Control.AC
        ClimateStrip.Button.FRONT_DEFROST -> ClimateControl.Control.FRONT_DEFROST
        ClimateStrip.Button.REAR_DEFROST -> ClimateControl.Control.REAR_DEFROST
        else -> null
    }

    /** Pure: a set temperature from its reading's raw text (°C), or null when not read or out of the car's range. */
    fun tempOf(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 15.0..35.0 }

    /** Pure: a temperature step button: "−"/"+" and the side's set temperature ([celsius], null: not read). */
    fun tempLook(driver: Boolean, dir: Int, celsius: Double?): Look {
        val who = if (driver) "Driver" else "Passenger"
        val now = celsius?.let { ClimateControl.tempText(it) + "°" }
        val label = if (dir < 0) "Cooler" else now ?: who
        return Look(if (dir < 0) "−" else "+", label, lit = false, known = celsius != null,
            description = "$who temperature ${now ?: "not known"}. Tap for ${if (dir < 0) "cooler" else "warmer"}")
    }

    /** Pure: a fan step button ([level] 0..7 from its reading; null: not read). */
    fun fanLook(dir: Int, level: Int?): Look {
        val now = when (level) { null -> "not known"; 0 -> "off"; else -> "$level of 7" }
        val label = if (dir < 0) "Fan" else if (level == null || level == 0) "Fan" else "Fan $level"
        return Look(if (dir < 0) "−" else "+", label, lit = false, known = level != null,
            description = "Fan $now. Tap for ${if (dir < 0) "slower" else "faster"}")
    }

    /** Pure: the bridge control a button sends (VhalBridge.writeClimate), or null for one pressed underneath. */
    fun control(ctl: Ctl): ClimateControl.Control? = when (ctl) {
        Ctl.Recirc -> ClimateControl.Control.RECIRC
        Ctl.Wheel -> ClimateControl.Control.WHEEL_HEAT
        is Ctl.Seat -> if (ctl.driver) ClimateControl.Control.DRIVER_SEAT_HEAT else ClimateControl.Control.PASSENGER_SEAT_HEAT
        Ctl.Ac, is Ctl.Fisker, is Ctl.Temp, is Ctl.Fan -> null
    }

    /** Pure: the Fisker button pressed underneath for [ctl], or null for one sent through the bridge. */
    fun fiskerButton(ctl: Ctl): ClimateStrip.Button? = when (ctl) {
        is Ctl.Fisker -> ctl.b
        Ctl.Ac -> ClimateStrip.Button.AC
        else -> null
    }

    /** Pure: a seat's next level for a tap, from its [level] now (null: not known, taken as off): 0, 1, 2, 3, 0. */
    fun seatNext(level: Int?): Int = ((level ?: 0).coerceIn(0, 3) + 1) % 4

    /** Pure: the value a tap on [ctl] sends ([level]: a seat's level now). Toggles send 1 (a second tap turns off). */
    fun valueFor(ctl: Ctl, level: Int? = null): Int = if (ctl is Ctl.Seat) seatNext(level) else 1

    /** Pure: an on/off status reading's raw text: true for 1, false for 0, null when not read or anything else. */
    fun onOff(raw: String?): Boolean? = when (raw?.trim()?.toDoubleOrNull()) {
        1.0 -> true
        0.0 -> false
        else -> null
    }

    /** How old a live reading may be for the strip to show it instead of reading the bridge itself. */
    const val LIVE_MAX_AGE_MS = 3 * LiveCarData.TICK_MS

    /**
     * Pure: a live reading's on/off, only while Driftwood is polling ([polling]) and the reading is recent ([ageMs] up
     * to [LIVE_MAX_AGE_MS]); else null, and the strip reads the bridge. The live map keeps its last values after the
     * polling stops, so an old reading must not stand in for the car's state.
     */
    fun liveOnOff(raw: String?, polling: Boolean, ageMs: Long?): Boolean? =
        if (polling && raw != null && ageMs != null && ageMs in 0..LIVE_MAX_AGE_MS) onOff(raw) else null

    /** How a button looks: its glyph, its word, lit (on), and [known]: false draws it neutral (state not read). */
    data class Look(val glyph: String, val label: String, val lit: Boolean, val known: Boolean, val description: String)

    /** The neutral recirculation glyph (the state not read): an open circle arrow, never lit. */
    const val RECIRC_GLYPH = "↻"

    /** Pure: the recirculation button for its state ([on] from FISKER_BUS1_ECC_CIRCSTS; null: not read). */
    fun recircLook(on: Boolean?): Look = when (on) {
        true -> Look(RECIRC_GLYPH, "Recirc", lit = true, known = true, description = "Recirculation on. Tap for fresh air")
        false -> Look(RECIRC_GLYPH, "Recirc", lit = false, known = true, description = "Fresh air. Tap to recirculate")
        null -> Look(RECIRC_GLYPH, "Recirc", lit = false, known = false, description = "Recirculation, state not known. Tap to switch")
    }

    /** Pure: a seat heat button for its [level] (null: not known). */
    fun seatLook(driver: Boolean, level: Int?): Look {
        val who = if (driver) "Driver" else "Passenger"
        val l = level?.coerceIn(0, 3)
        val now = when (l) { null -> "not known"; 0 -> "off"; else -> "level $l of 3" }
        val next = seatNext(l).let { if (it == 0) "Tap to turn off" else "Tap for level $it" }
        return Look("♨", if (l == null || l == 0) "Seat" else "Seat $l", lit = (l ?: 0) > 0, known = l != null,
            description = "$who seat heat $now. $next")
    }

    /** Pure: the steering-wheel heat button ([on] from its status reading; null: not read). */
    fun wheelLook(on: Boolean?): Look = Look("◎", "Wheel", lit = on == true, known = on != null,
        description = "Steering wheel heat ${when (on) { true -> "on"; false -> "off"; null -> "not known" }}")

    /** Pure: the A/C button (Fisker's A/C underneath, a toggle: its state isn't read here). */
    fun acLook(): Look = Look("❄", "A/C", lit = false, known = true, description = "A/C. Tap to switch it on or off")

    /**
     * The strip's sizes, in the climate display's own pixels (it is drawn in pixels: 1280 x 400, only the top [STRIP_H]
     * rows shown). Kept here so the tests can check them: each button at least 48 dp both ways at the display's
     * [DPI], and the words big enough to read at a glance.
     */
    object Sizes {
        const val WIDTH = 1280
        /** Only the top of the climate display shows (and only it takes touches): about 66 of its 400 rows. */
        const val STRIP_H = 66
        /** The climate display's density, taken at the high end of its estimate (more pixels per dp: the stricter). */
        const val DPI = 128
        const val ROW_PAD_H = 8
        const val ROW_PAD_V = 4
        /** Space either side of each button (so 2 x [CELL_MARGIN] between two). */
        const val CELL_MARGIN = 4
        const val CELL_PAD = 6
        const val GLYPH_PX = 36f
        const val LABEL_PX = 25f
        const val GLYPH_GAP = 8
        const val RADIUS = 26f
        /** The page switch's width. */
        const val SWITCH_W = 76
        /** The swap button's size. */
        const val SWAP = STRIP_H - 10
        /** The middle: the swap button (with 12 px around), the switch (with 4 + 4) and 12 px more. */
        const val MIDDLE_W = SWAP + 12 + SWITCH_W + 8 + 12

        /** Pure: 48 dp in this display's pixels (rounded up). */
        fun minTouchPx(dpi: Int = DPI): Int = Math.ceil(48.0 * dpi / 160.0).toInt()

        /** Pure: one button's width with [slots] buttons around the middle. */
        fun cellW(slots: Int = SLOTS): Float = (WIDTH - 2 * ROW_PAD_H - MIDDLE_W).toFloat() / slots - 2 * CELL_MARGIN

        /** Pure: one button's height. */
        fun cellH(): Int = STRIP_H - 2 * ROW_PAD_V

        /**
         * Pure: roughly how wide a glyph and [label] are drawn (Roboto: about 0.52 em a letter on average, measured
         * on "Passenger"; a symbol glyph about 1 em), with the button's inside padding: to check the usual words fit
         * without "…" ("⇉ Passenger": about 172 of the 175 px).
         */
        fun needed(label: String): Float = GLYPH_PX + GLYPH_GAP + label.length * LABEL_PX * 0.52f + 2 * CELL_PAD

        /** Pure: [px] pixels as millimetres on this display. */
        fun mm(px: Float, dpi: Int = DPI): Float = px / dpi * 25.4f
    }

    /** One button on the Shortcuts page. */
    sealed interface Item {
        /** Climate AUTO (Fisker's AUTO, pressed by the Driftwood back button in Park). */
        data object Auto : Item
        /** One of the owner's shortcuts. */
        data class Short(val s: Shortcut) : Item
        /** A free place: opens Settings, Dock shortcuts on the main screen to choose them. */
        data object Choose : Item
    }

    /**
     * Pure: the Shortcuts page for the owner's [shortcuts] (DockShortcuts.parse of the saved choice) on [place]: AUTO
     * first (with Fisker's app), the owner's shortcuts in their order (AUTO not twice), at most [SLOTS], and Choose in
     * the first free place, if there is one.
     */
    fun shortcutsPage(shortcuts: List<Shortcut>, place: ShortcutPlace, slots: Int = SLOTS): List<Item> {
        val autoOk = ShortcutId.CLIMATE_AUTO in DockShortcuts.available(place)
        val items = buildList<Item> {
            if (autoOk) add(Item.Auto)
            shortcuts.filter { !(autoOk && it.id == ShortcutId.CLIMATE_AUTO) }.forEach { add(Item.Short(it)) }
        }.take(slots)
        return if (items.size < slots) items + Item.Choose else items
    }

    /** Pure: [items] in [slots] places, split either side of the centre (null: an empty place). */
    fun sides(items: List<Item>, slots: Int = SLOTS): Pair<List<Item?>, List<Item?>> {
        val all = List(slots) { items.getOrNull(it) }
        val half = (slots + 1) / 2
        return all.take(half) to all.drop(half)
    }

    /** What a tap on a Shortcuts page button does, decided before anything touches Fisker's app. */
    enum class Gate { RUN, PARK_ONLY, TEACH }

    /**
     * Pure: the dock's rules, unchanged: AUTO only in Park and only once taught (StripRules.auto); a shortcut that taps
     * through Fisker's screens only in Park (StripRules.gate); [parked] is false for an unknown gear.
     */
    fun gate(item: Item, parked: Boolean, autoLearned: Boolean): Gate = when (item) {
        Item.Auto -> when (StripRules.auto(parked, autoLearned)) {
            StripRules.Auto.PARK_ONLY -> Gate.PARK_ONLY
            StripRules.Auto.TEACH -> Gate.TEACH
            StripRules.Auto.RUN -> Gate.RUN
        }
        is Item.Short -> if (StripRules.gate(item.s.id, parked) == StripGate.PARK_ONLY) Gate.PARK_ONLY else Gate.RUN
        Item.Choose -> Gate.RUN
    }

    /**
     * Pure: whether the strip takes a gesture away from the button it started on (the button then gets no click). Only
     * a real swipe, a whole [SWIPE_PX] sideways and more sideways than up or down: a press that drifts less, as a finger
     * does in a moving car, stays a press of that button (it was one before the pages, in a plain frame).
     */
    fun intercepts(dx: Float, dy: Float): Boolean = abs(dx) >= SWIPE_PX && abs(dx) > abs(dy)

    /**
     * Pure: the page after a swipe of [dx] pixels on [page]: left (dx < 0) to the next page, right to the one before;
     * shorter than [threshold], the page stays. Never past either end.
     */
    fun afterSwipe(page: Int, dx: Float, threshold: Float = SWIPE_PX): Int = when {
        abs(dx) < threshold -> page
        dx < 0 -> page + 1
        else -> page - 1
    }.coerceIn(0, PAGES - 1)

    /** Pure: the page switch's tap: the next page, round to the first after the last. */
    fun flip(page: Int): Int = (page.coerceIn(0, PAGES - 1) + 1) % PAGES

    /** Pure: the page switch's word: where a tap goes. */
    fun switchLabel(page: Int): String = title(flip(page))

    /**
     * Pure: whether the dock's own strip shows. [saved]: the owner's choice in Settings, Dock shortcuts (null: never
     * chosen). [climateDisplay]: the climate display strip is really up (the car, ClimateOverlay.shown: its window added, not just
     * switched on, so a missing display 1 or overlay permission leaves the dock's strip on). Unchosen, the
     * dock's strip is off where the climate display has the shortcuts, on everywhere else.
     */
    fun dockStripOn(saved: Boolean?, climateDisplay: Boolean): Boolean = saved ?: !climateDisplay
}

package org.oceanlive.nova.icc

import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.Shortcut
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules
import kotlin.math.abs

/*
 * The climate display strip's two pages (icc/ClimateOverlay.kt): the pure parts, tested without Android.
 *  - Page 1, Climate: Fisker's own buttons (Link, A/C, Front, Rear, Mute, Passenger), pressed underneath as before.
 *  - Page 2, Shortcuts: Climate AUTO, then the owner's shortcuts: the same catalog and the same saved choice as
 *    Settings, Dock shortcuts (ui/DockStripLogic.kt, DockShortcuts), with the same rules (StripRules): what taps
 *    through Fisker's screens works in Park only, an unknown gear is not Park, FiPilot only opens its page.
 * The owner swipes the strip left or right, or taps the page switch beside the swap button (easier while driving).
 *
 * Why the dock's own strip goes off by default on the car: the owner asked for the shortcuts on the climate display,
 * and two strips with the same buttons on two screens is the confusing part. Where the climate display strip is on,
 * the dock's strip starts off ([dockStripOn]); Settings, Dock shortcuts turns it back on. Without the climate display
 * strip (turned off, an AI box, a phone) the dock's strip stays on, as the only place for the shortcuts.
 */
object ClimatePages {
    const val CLIMATE = 0
    const val SHORTCUTS = 1
    const val PAGES = 2

    /**
     * Buttons a page shows: 3 each side of the swap button and the page switch, as Fisker's strip has. On the
     * 1280 px climate display that is about 175 px a button at the strip's 66 px, wide enough for a glyph and a word
     * ("Directions"); longer names (apps) end in "…".
     */
    const val SLOTS = 6

    /** How far a swipe must go to change the page, in the climate display's pixels (118 dpi: about 17 mm). */
    const val SWIPE_PX = 80f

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
     * Pure: the page after a swipe of [dx] pixels on [page]: left (dx < 0) to Shortcuts, right to Climate; shorter
     * than [threshold], the page stays. Never past either end.
     */
    fun afterSwipe(page: Int, dx: Float, threshold: Float = SWIPE_PX): Int = when {
        abs(dx) < threshold -> page.coerceIn(0, PAGES - 1)
        dx < 0 -> SHORTCUTS
        else -> CLIMATE
    }

    /** Pure: the page switch's tap: the other page. */
    fun flip(page: Int): Int = if (page == SHORTCUTS) CLIMATE else SHORTCUTS

    /** Pure: the page switch's word: where a tap goes. */
    fun switchLabel(page: Int): String = if (page == SHORTCUTS) "Climate" else "More"

    /**
     * Pure: whether the dock's own strip shows. [saved]: the owner's choice in Settings, Dock shortcuts (null: never
     * chosen). [climateDisplay]: the climate display strip is really up (the car, ClimateOverlay.shown: its window added, not just
     * switched on, so a missing display 1 or overlay permission leaves the dock's strip on). Unchosen, the
     * dock's strip is off where the climate display has the shortcuts, on everywhere else.
     */
    fun dockStripOn(saved: Boolean?, climateDisplay: Boolean): Boolean = saved ?: !climateDisplay
}

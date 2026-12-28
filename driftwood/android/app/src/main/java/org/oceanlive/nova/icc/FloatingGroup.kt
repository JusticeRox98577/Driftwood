package org.oceanlive.nova.icc

import kotlin.math.hypot

/**
 * The floating buttons (mic, Back, Home, swap) as one group: a vertical stack that is dragged as a whole and, on
 * release, snaps to the nearest of a few fixed spots on the left or right edge (top, upper third, middle, lower
 * third, bottom). Only the spot (an [Anchor]) is saved, so it fits any screen size and both orientations.
 * All pure; BackButtonService.kt does the windows.
 */
object FloatingGroup {
    enum class Side { LEFT, RIGHT }

    /** An edge and one of [SLOTS] heights on it (0 top .. 4 bottom). */
    data class Anchor(val side: Side, val slot: Int) {
        fun encode() = "${side.name}:$slot"
    }

    /** The screen in pixels, the bands Nova keeps clear (status bar on top, climate strip/dock below) and the gap to the edges. */
    data class Area(val w: Int, val h: Int, val top: Int = 0, val bottom: Int = 0, val margin: Int = 0)

    /** Where each slot's group centre wants to be, as a share of the screen height (then kept inside the clear band). */
    val SLOT_CENTRES = listOf(0.0, 1.0 / 3, 0.5, 2.0 / 3, 1.0)
    val SLOTS = SLOT_CENTRES.size
    const val MIDDLE = 2

    /** The order of the buttons from the top of the stack, by their tags (Back's tag is "" for its old saved spot). */
    val ORDER = listOf("mic_", "", "home_", "swap_")

    /** Taps held at least this long are long presses (opens the car's own screen), as before. */
    const val LONG_MS = 600L
    /** A press becomes a drag only past this many dp from where it went down, however long it was held. */
    const val SLOP_DP = 12f
    /** The snap animation's length. */
    const val SNAP_MS = 150L

    /** On the driver's edge, in the middle. */
    fun defaultAnchor(rhd: Boolean) = Anchor(if (rhd) Side.RIGHT else Side.LEFT, MIDDLE)

    /** The same height on the other edge (the driving side was switched). */
    fun mirror(a: Anchor) = a.copy(side = if (a.side == Side.LEFT) Side.RIGHT else Side.LEFT)

    /** A saved anchor back, or null when it is missing or unreadable. */
    fun decode(s: String?): Anchor? {
        val parts = s?.split(":") ?: return null
        if (parts.size != 2) return null
        val side = runCatching { Side.valueOf(parts[0]) }.getOrNull() ?: return null
        val slot = parts[1].toIntOrNull()?.takeIf { it in 0 until SLOTS } ?: return null
        return Anchor(side, slot)
    }

    /** Height of a stack of [count] buttons of [size], [step] apart (top to top). */
    fun groupHeight(count: Int, size: Int, step: Int): Int = if (count <= 0) 0 else (count - 1) * step + size

    /** Each button's top-left in a stack whose top-left is [x], [y]. */
    fun buttonSpots(x: Int, y: Int, count: Int, step: Int): List<Pair<Int, Int>> = List(count.coerceAtLeast(0)) { i -> x to y + i * step }

    /** A [gw] x [gh] group moved so all of it is on a [w] x [h] screen. */
    fun clampGroup(x: Int, y: Int, gw: Int, gh: Int, w: Int, h: Int): Pair<Int, Int> =
        x.coerceIn(0, (w - gw).coerceAtLeast(0)) to y.coerceIn(0, (h - gh).coerceAtLeast(0))

    /** Where the group goes while the finger is [dx], [dy] from where it went down, the group then at [startX], [startY]. */
    fun dragTo(startX: Int, startY: Int, dx: Float, dy: Float, gw: Int, gh: Int, w: Int, h: Int): Pair<Int, Int> =
        clampGroup(startX + dx.toInt(), startY + dy.toInt(), gw, gh, w, h)

    /** The group's top-left at [a]: on the edge with the margin, inside the clear band (or just on screen if it doesn't fit). */
    fun anchorSpot(a: Anchor, area: Area, gw: Int, gh: Int): Pair<Int, Int> {
        val x = (if (a.side == Side.LEFT) area.margin else area.w - gw - area.margin).coerceIn(0, (area.w - gw).coerceAtLeast(0))
        val screenMax = (area.h - gh).coerceAtLeast(0)
        val yMax = (area.h - area.bottom - area.margin - gh).coerceIn(0, screenMax)
        val yMin = (area.top + area.margin).coerceIn(0, yMax)
        val centre = SLOT_CENTRES[a.slot.coerceIn(0, SLOTS - 1)] * area.h
        val y = Math.round(centre - gh / 2.0).toInt().coerceIn(yMin, yMax)
        return x to y
    }

    /** The anchor whose spot is closest to a group now at [x], [y] (the first on a tie), of those that are clear of [menu]. */
    fun nearestAnchor(x: Int, y: Int, area: Area, gw: Int, gh: Int, menu: Rect? = null): Anchor {
        var best = Anchor(Side.LEFT, 0); var bestD = Double.MAX_VALUE
        for (side in Side.values()) for (slot in 0 until SLOTS) {
            val a = Anchor(side, slot)
            val (ax, ay) = anchorSpot(a, area, gw, gh)
            if (menu != null && menu.touches(ax, ay, gw, gh)) continue
            val d = hypot((ax - x).toDouble(), (ay - y).toDouble())
            if (d < bestD) { bestD = d; best = a }
        }
        return best
    }

    // ---- over OV Oops' own pages: its menu stands on the driver's edge, where the group would be ----

    /** A part of the screen, in pixels. */
    data class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
        fun touches(ox: Int, oy: Int, ow: Int, oh: Int): Boolean = ox < x + w && x < ox + ow && oy < y + h && y < oy + oh
    }

    /** The buttons that do nothing there, by their tags: Home, which the menu has too. */
    val LEFT_OUT = setOf("home_")

    /**
     * Where a [gw] x [gh] group stands beside OV Oops' [menu]: at the anchor the driver has [chosen], unless that lies on the menu
     * (null: none chosen yet); else next to the [car] at the top of the page, on the menu's side, where nothing else is. A page
     * without the car's picture fills the screen beside the menu, and its words begin at its left for either driving side: there
     * it is at the page's right end, in the middle, or a third from the foot ([low]: the map, whose speed limit stands in the
     * middle). [rhd]: the menu is on the right.
     */
    fun besideMenu(chosen: Anchor?, area: Area, menu: Rect, car: Rect?, gw: Int, gh: Int, rhd: Boolean, low: Boolean = false): Pair<Int, Int> {
        chosen?.let { a -> anchorSpot(a, area, gw, gh).let { (x, y) -> if (!menu.touches(x, y, gw, gh)) return x to y } }
        if (car != null && car.h >= gh && car.w >= gw + 2 * area.margin)
            return (if (rhd) car.x + car.w - area.margin - gw else car.x + area.margin) to car.y + (car.h - gh) / 2
        val (x, y) = anchorSpot(Anchor(Side.RIGHT, if (low) MIDDLE + 1 else MIDDLE), area, gw, gh)
        return (if (rhd) (menu.x - area.margin - gw).coerceAtLeast(0) else x) to y
    }

    /**
     * Whether a press has become a drag: the finger moved more than [SLOP_DP] (in dp, [density] px per dp) from where it
     * went down. How long it was held does not matter, so a long press jittering in a bumpy car stays a long press.
     */
    fun startsDrag(dx: Float, dy: Float, density: Float): Boolean =
        hypot(dx.toDouble(), dy.toDouble()) / density.coerceAtLeast(0.1f) > SLOP_DP

    enum class Release { TAP, LONG, DROP }

    /** What lifting the finger does: drops a dragged group, else a tap or (held [LONG_MS]) a long press. */
    fun release(dragging: Boolean, heldMs: Long): Release = when {
        dragging -> Release.DROP
        heldMs > LONG_MS -> Release.LONG
        else -> Release.TAP
    }

    /**
     * The anchor for a spot saved by the old lone Back button at [x], [y]: the group's top is moved up by Back's place
     * in the stack ([backIndex] x [step]) so the group lands where Back was, with Back where the finger left it.
     */
    fun migrateOldSpot(x: Int, y: Int, backIndex: Int, step: Int, area: Area, gw: Int, gh: Int): Anchor =
        nearestAnchor(x, y - backIndex.coerceAtLeast(0) * step, area, gw, gh)

    /** The present buttons' tags in stack order; unknown tags go last, in the order given. */
    fun ordered(tags: List<String>): List<String> = tags.sortedBy { t -> ORDER.indexOf(t).let { if (it < 0) ORDER.size else it } }
}

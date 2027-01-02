package org.oceanlive.nova.ui

/** A place on Driftwood's part of the screen, in dp from its left and its top. */
data class FrameBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    /** Whether the two share more than an edge. */
    fun overlaps(o: FrameBox): Boolean = x < o.right - .01f && o.x < right - .01f && y < o.bottom - .01f && o.y < bottom - .01f
}

/**
 * Where everything of the Stock look's frame goes (ui/StockFrame.kt), in dp. Pure, for the tests. The numbers in
 * [of] are for all of the Ocean's screen, 1350 x 2400 dp.
 */
data class StockSizes(
    val kind: Kind,
    val status: FrameBox,
    /** The menu's column; its keys start at the top of it. */
    val menu: FrameBox,
    val keyW: Float, val keyH: Float,
    /** Over and under the menu's divider line, and the line itself. */
    val dividerGap: Float, val dividerW: Float,
    /** The menu's icons against the stock size (a 50 dp home mark). */
    val icon: Float,
    /** Null: not on this screen. */
    val car: FrameBox?,
    val map: FrameBox?,
    val road: FrameBox?,
    val page: FrameBox,
    val media: FrameBox?,
    /** The keys stand in the middle of a column that is much higher than they are ([panelLayout]). */
    val menuCentered: Boolean = false,
) {
    /** UPRIGHT and TURNED: the Ocean's own screen; SMALL: every other one (an AI box, down to 800 x 480). */
    enum class Kind { UPRIGHT, TURNED, SMALL }

    /** What the open page leaves room for. */
    enum class Slot {
        /** The big map, and Home's own cards under it. */
        HOME,
        /** The car, the map, the page, the media bar. */
        UNDER_MAP,
        /** The same without the map: the page has its room too (Settings and Car, long ones). */
        TALL,
        /** Pages that are a map or a picture themselves: no map card beside them. */
        WIDE,
    }

    val small: Boolean get() = kind == Kind.SMALL
    /** Whether the menu is taller than its place (then it scrolls). */
    fun scrolls(keys: Int, divider: Boolean): Boolean = menuHeight(keys, divider) > menu.h + .5f
    fun menuHeight(keys: Int, divider: Boolean): Float = keys * keyH + if (divider) DIVIDER_LINE + 2 * dividerGap else 0f

    companion object {
        const val W = 1350f
        const val STATUS = 80f
        const val MAP = 300f
        const val PAGE = 1086f
        const val MEDIA = 192f
        /** Between the map and the page, and between the page and the media bar. */
        const val GAP = 20f
        const val GAP_MEDIA = 19f
        /** Home's two cards. */
        const val HOME_ROW = 717f
        const val DIVIDER_LINE = 4f
        const val KEY_H = 140f
        /** The least height the car is still drawn in; with less, the page takes it. */
        const val CAR_MIN = 240f
        const val KEY_MIN = 64f
        const val SMALL_KEY_MIN = 52f
        private const val ROAD = 380f
        private const val ROAD_MIN = 200f
        /** What stays of Home's map beside the Road card. */
        private const val MAP_MIN = 300f

        fun slot(tab: Tab): Slot = when (tab) {
            Tab.HOME -> Slot.HOME
            Tab.NAVIGATE, Tab.ROUTE, Tab.CHARGE, Tab.ROAD -> Slot.WIDE
            Tab.SETTINGS, Tab.CAR -> Slot.TALL
            else -> Slot.UNDER_MAP
        }

        /**
         * The frame on a screen of [w] x [h] with [keys] keys in the menu. [lift]: the owner's Dock position (its default
         * leaves 62 dp at the foot). [rhd]: the menu on the right, everything else mirrored with it.
         * [road]: Home's Road card is on.
         */
        fun of(w: Float, h: Float, keys: Int, slot: Slot, lift: Float = DockLift.DEFAULT.toFloat(), rhd: Boolean = false, road: Boolean = false,
               divider: Boolean = true): StockSizes {
            val z = when {
                w <= h && h >= 1500f -> upright(w, h, keys, slot, lift, road, divider)
                w > h && w >= 1800f && h >= 900f -> turned(w, h, keys, slot, road, divider)
                else -> small(w, h, keys, slot, divider)
            }
            return if (rhd) z.mirrored(w) else z
        }

        private fun upright(w: Float, h: Float, keys: Int, slot: Slot, lift: Float, road: Boolean, divider: Boolean): StockSizes {
            val u = minOf(1f, w / W)
            val x = 180f * u
            val cw = w - 19f * u - x
            // half a dp up: at the car's .8 px a dp every card then starts on a whole pixel
            val foot = h - (lift + 18f) - .5f
            val under = MAP + GAP + PAGE + GAP_MEDIA + MEDIA
            val left = foot - STATUS - under
            // under 240 dp there is no car, and the page has what is left (or gives up what is missing)
            val car = if (left >= CAR_MIN) left else 0f
            val page = PAGE + if (car > 0f) 0f else left
            val top = STATUS + car
            val media = FrameBox(x, foot - MEDIA, cw, MEDIA)
            fun card(y: Float, height: Float) = FrameBox(x, y, cw, height)
            val menu = FrameBox(0f, top, x, foot - top)
            val gap = 40f
            val key = ((menu.h - if (divider) DIVIDER_LINE + 2 * gap else 0f) / keys.coerceAtLeast(1)).coerceIn(KEY_MIN, KEY_H)
            val home = foot - top - HOME_ROW - GAP                       // Home's map: all that its two cards leave
            val roadH = if (road && slot == Slot.HOME) minOf(ROAD, home - MAP_MIN - GAP).takeIf { it >= ROAD_MIN } else null
            return StockSizes(
                Kind.UPRIGHT, status = FrameBox(0f, 0f, w, STATUS), menu = menu, keyW = 110f * u, keyH = key, dividerGap = gap, dividerW = 80f * u,
                icon = iconScale(110f * u, key),
                // the whole width: the car stands in the middle of the screen, not of the cards
                car = if (car > 0f) FrameBox(0f, STATUS, w, car) else null,
                map = when (slot) {
                    Slot.HOME -> card(top, home - (roadH?.let { it + GAP } ?: 0f))
                    Slot.UNDER_MAP -> card(top, MAP)
                    Slot.TALL, Slot.WIDE -> null
                },
                road = roadH?.let { card(top + home - it, it) },
                page = when (slot) {
                    Slot.HOME -> card(foot - HOME_ROW, HOME_ROW)
                    Slot.UNDER_MAP -> card(top + MAP + GAP, page)
                    Slot.TALL, Slot.WIDE -> card(top, MAP + GAP + page)
                },
                media = if (slot == Slot.HOME) null else media,
            )
        }

        /** The Ocean's screen on its side: the car, the map and the media bar in a column beside the menu, the page right of it. */
        private fun turned(w: Float, h: Float, keys: Int, slot: Slot, road: Boolean, divider: Boolean): StockSizes {
            val x = 180f; val col = 560f; val edge = 19f
            val height = h - STATUS - edge
            val foot = STATUS + height
            val car = height - GAP_MEDIA - MEDIA - if (slot == Slot.TALL) 0f else MAP
            val px = x + col + GAP
            val pw = w - px - edge
            val menu = FrameBox(0f, STATUS, x, height)
            val gap = 24f
            val key = ((height - if (divider) DIVIDER_LINE + 2 * gap else 0f) / keys.coerceAtLeast(1)).coerceIn(KEY_MIN, KEY_H)
            val roadH = if (road && slot == Slot.HOME) (height - HOME_ROW - GAP).takeIf { it >= ROAD_MIN } else null
            return StockSizes(
                Kind.TURNED, status = FrameBox(0f, 0f, w, STATUS), menu = menu, keyW = 110f, keyH = key, dividerGap = gap, dividerW = 80f,
                icon = iconScale(110f, key),
                car = if (slot == Slot.WIDE) null else FrameBox(x, STATUS, col, car),
                map = when (slot) {
                    Slot.HOME -> FrameBox(x, STATUS + car, col, height - car)
                    Slot.UNDER_MAP -> FrameBox(x, STATUS + car, col, MAP)
                    Slot.TALL, Slot.WIDE -> null
                },
                road = roadH?.let { FrameBox(px, foot - it, pw, it) },
                page = if (slot == Slot.WIDE) FrameBox(x, STATUS, w - x - edge, height)
                    else FrameBox(px, STATUS, pw, height - (roadH?.let { it + GAP } ?: 0f)),
                media = if (slot == Slot.UNDER_MAP || slot == Slot.TALL) FrameBox(x, foot - MEDIA, col, MEDIA) else null,
            )
        }

        /** No car up there and no map but on Home: the menu, the page, and a slim media bar where there is height for it. */
        private fun small(w: Float, h: Float, keys: Int, slot: Slot, divider: Boolean): StockSizes {
            val status = 48f; val x = 84f; val edge = 12f; val gap = 10f; val foot = h - 8f
            val cw = w - x - edge
            val height = foot - status
            val key = (height / (keys + if (divider) .3f else 0f)).coerceIn(SMALL_KEY_MIN, 110f)
            val media = if (h >= 680f && slot != Slot.HOME) 96f else 0f
            val map = if (slot != Slot.HOME) 0f else if (w > h) height * .32f else height * .42f
            val top = status + if (map > 0f) map + gap else 0f
            return StockSizes(
                Kind.SMALL, status = FrameBox(0f, 0f, w, status),
                // down to the very edge: eight keys just fit an 800 x 480 screen
                menu = FrameBox(0f, status, x, h - status), keyW = 72f, keyH = key,
                dividerGap = 6f, dividerW = 48f, icon = .6f,
                car = null, map = if (map > 0f) FrameBox(x, status, cw, map) else null, road = null,
                page = FrameBox(x, top, cw, foot - top - if (media > 0f) media + gap else 0f),
                media = if (media > 0f) FrameBox(x, foot - media, cw, media) else null,
            )
        }

        /** The menu's icons keep their size until the key gets lower than they and some air need. */
        private fun iconScale(keyW: Float, keyH: Float): Float = minOf(1f, keyW / 110f, keyH / 84f).coerceAtLeast(.6f)
    }

    /** The same frame for a driver on the right. */
    private fun mirrored(width: Float): StockSizes {
        fun FrameBox.m() = copy(x = width - right)
        return copy(menu = menu.m(), car = car?.m(), map = map?.m(), road = road?.m(), page = page.m(), media = media?.m())
    }
}

/** Portrait Home only. Keep the projection size stable when the driver raises the dock. */
internal fun StockSizes.withProjection(keys: Int, divider: Boolean): StockSizes? {
    if (kind != StockSizes.Kind.UPRIGHT || car == null || map == null) return null
    val width = status.w
    val top = status.bottom
    val div = if (divider) StockSizes.DIVIDER_LINE + 2 * dividerGap else 0f
    val height = panelHeight(width)
    val y = top + height + StockSizes.GAP
    if (width < 700f || menu.bottom - y < div + keys * StockSizes.KEY_MIN) return null
    // The Home cards have a compact layout. Use it before squeezing the video or overview.
    val pageTop = maxOf(page.y, y + StockSizes.CAR_MIN + StockSizes.GAP)
    if (page.bottom - pageTop < 400f) return null
    val rail = menu.copy(y = y, h = menu.bottom - y)
    val key = minOf(keyH, (rail.h - div) / keys.coerceAtLeast(1))
    return copy(map = FrameBox(0f, top, width, height), road = null,
        car = FrameBox(page.x, y, page.w, pageTop - StockSizes.GAP - y),
        page = page.copy(y = pageTop, h = page.bottom - pageTop),
        menu = rail, keyH = key, icon = minOf(icon, key / StockSizes.KEY_H))
}

/** Music already has transport controls. Give their duplicate strip's space back to its column. */
internal fun StockSizes.forPage(tab: Tab): StockSizes {
    val bar = media ?: return this
    if (tab != Tab.MEDIA) return this
    return if (kind == StockSizes.Kind.TURNED)
        copy(media = null, map = map?.copy(h = bar.bottom - map.y))
    else copy(media = null, page = page.copy(h = bar.bottom - page.y))
}

/** Keep the same player bounds and menu across pages. Only Home has the overview. */
internal fun StockSizes.projectedPage(tab: Tab, home: StockSizes, more: Boolean = false): StockSizes? {
    if (kind != StockSizes.Kind.UPRIGHT || home.map == null || home.car == null) return null
    if (tab == Tab.HOME && !more) return home
    if (!tab.supportsPanel()) return null
    val top = home.menu.y
    val height = page.bottom - top
    if (height < 400f) return null
    return copy(map = home.map, car = null, road = null,
        page = page.copy(y = top, h = height), menu = home.menu,
        keyH = home.keyH, icon = home.icon)
}

/** Keep the OV Oops controls at their 50/50 split height on the portrait ICC.
 * The overview receives all additional space when the divider moves up. */
internal fun StockSizes.withDockedOverview(): StockSizes {
    val region = map ?: return this
    val extra = (page.h - 743f).coerceAtLeast(0f)
    return copy(car = region.copy(h = region.h + extra), map = null,
        page = page.copy(y = page.y + extra, h = page.h - extra))
}

// Both frames must request the same video size when the driver changes themes.
private fun panelHeight(width: Float) = width * 800f / 1080f

internal fun Tab.supportsPanel() = when (this) {
    Tab.HOME, Tab.MEDIA, Tab.WATCH, Tab.PHONE, Tab.BATTERY, Tab.CAR, Tab.STATUS, Tab.APPS, Tab.STORE, Tab.CLIMATE, Tab.SETTINGS -> true
    else -> false
}

internal fun portraitPanel(width: Float, height: Float): FrameBox? {
    val top = StockSizes.STATUS
    val h = panelHeight(width)
    if (width >= height || width < 700f || height - top - h < 800f) return null
    return FrameBox(0f, top, width, h)
}

/** Pages that show Driftwood navigation while the player is hidden. */
internal fun Tab.panelMap(more: Boolean) = when (this) {
    Tab.HOME -> !more
    Tab.MEDIA, Tab.WATCH, Tab.PHONE, Tab.STATUS, Tab.APPS, Tab.STORE, Tab.CLIMATE -> true
    else -> false
}

internal fun StockSizes.panelLayout(target: StockSizes?, tab: Tab, more: Boolean, docked: Boolean, playing: Boolean): StockSizes {
    if (docked) return withDockedOverview()
    if (target == null) return this
    if (playing || tab.panelMap(more)) return target
    // Energy and Settings have no map when the player is hidden. Let the
    // page use the overview's space, keeping the bottom strip in its usual place.
    // Car keeps the car itself over its page, with its sensors and cameras, as on Home (the owner, 2027-01-01)
    if (tab == Tab.HOME || tab == Tab.CAR || !tab.supportsPanel()) return this
    val top = status.bottom + StockSizes.GAP
    return copy(car = null, map = null, road = null, page = page.copy(y = top, h = page.bottom - top),
        // the column is as high as the page now; its keys stay in the middle of it instead of going up with its top
        menu = menu.copy(y = top, h = menu.bottom - top), menuCentered = true)
}

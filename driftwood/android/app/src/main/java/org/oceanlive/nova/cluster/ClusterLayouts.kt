package org.oceanlive.nova.cluster

import kotlin.math.min

/** The layouts of the driver display (Settings, Driver display). */
enum class ClusterLayout(val id: String, val title: String, val line: String) {
    /** Driftwood's first one, with its power gauge: the other looks' own. */
    GAUGES("gauges", "Gauges", "Power and efficiency beside the speed"),
    /** The main one: the map and the song, the speed in the middle, the way ahead. */
    THIRDS("thirds", "Map, speed, turns", "The map and your song, the speed in the middle, the next turn"),
    CALM("calm", "Calm", "Speed and gear, the next turn and the song in words"),
    MUSIC("music", "Music", "The song big beside your speed; the map while nothing plays"),
    ;

    companion object {
        /** Pure: the layouts a look offers: OV Oops the three made for it, every other look its own one as well. */
        fun offered(stock: Boolean): List<ClusterLayout> = if (stock) listOf(THIRDS, CALM, MUSIC) else entries.toList()

        /** Pure: the one to show for what is saved ([id]; null: nothing picked yet). */
        fun of(id: String?, stock: Boolean): ClusterLayout = offered(stock).let { all -> all.firstOrNull { it.id == id } ?: all.first() }
    }
}

/** A rectangle in the display's own units ([ClusterPlaces.Frame]). */
data class Area(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
    fun overlaps(o: Area): Boolean = x < o.right - EPS && o.x < right - EPS && y < o.bottom - EPS && o.y < bottom - EPS
    fun holds(o: Area): Boolean = o.x >= x - EPS && o.right <= right + EPS && o.y >= y - EPS && o.bottom <= bottom + EPS

    /** Mirrored in a display [width] wide. */
    fun mirrored(width: Float) = copy(x = width - right)

    private companion object { const val EPS = .01f }
}

/**
 * Where everything on the driver display stands, for any size of it. Pure, and the one place that says so: the screen
 * (ui/ClusterThirds.kt, ui/ClusterBoard.kt) draws into these rectangles and nowhere else, and the tests check them.
 *
 * What must be seen (speed with its unit, gear, every light, the warnings' words, battery percent) gets its place first; a
 * map, a song or a line gets what is left.
 *
 * The car's display is 1920 x 360, very flat ([isFlat]): there all of that stands in the middle third, at the same places in
 * every layout, and the layouts differ in what the thirds beside it hold ([thirds]). On a taller display the lights are a
 * band along the top ([tall]); there the map goes from edge to edge under the plain ground that speed, gear and battery
 * stand on.
 */
class ClusterPlaces private constructor(
    val frame: Frame,
    /** The lights' own dark ground, along the top. Null on a flat display: there each light has its own, as big as its place. */
    val band: Area?,
    /** Each mandatory light's own place, lit or not. The arrows are [left] and [right]. */
    val lamps: Map<Telltale, Area>,
    /** The lights a driver may hide, at the end of the words' line. */
    val extra: Map<Telltale, Area>,
    val left: Area, val right: Area, val words: Area,
    val speed: Area, val unit: Area, val gear: Area, val battery: Area,
    /** The ground under speed, unit, gear and battery, on a flat display under the lights too: drawn over the map, never see-through. */
    val quiet: Area,
    val parts: Map<Part, Area>,
    /** The speed's size, in units. */
    val speedSize: Float,
    /** A light's height, in units. */
    val lampSize: Float,
) {
    /**
     * What fills the rest. On a flat display: [CARD] is the song on the map, [SONG] the song in the map's stead, [TRIP] the
     * way ahead (or, without a trip, range and the last drive; charging, the charge), and [TIME] has the outside temperature with it.
     */
    enum class Part { MAP, TURN, LIMIT, ARRIVAL, SONG, POWER, LINE, OUTSIDE, TIME, STATE, CARD, TRIP, /** The percent the car charges to, beside the percent it has. */ GOAL }

    val flat: Boolean get() = band == null

    /**
     * Where the driver's own lights that are lit stand. On the flat display those at the foot stand together in its middle,
     * however many they are; everywhere else each has its place for good. While no gear is read the box that says so ([noGear])
     * takes some of that room: then they stand beside it, four at most.
     */
    fun extras(lit: Collection<Telltale>, gearRead: Boolean = true): Map<Telltale, Area> {
        val on = extra.filterKeys { it in lit }
        if (!flat) return on
        val foot = on.keys.filter { it != Telltale.AUTO_HIGH_BEAM }.let { if (gearRead) it else it.take(4) }
        val room = state(icons = true, gearRead)
        val middle = if (gearRead) frame.w / 2 + 1 else room.x + room.w / 2
        return on.filterKeys { it == Telltale.AUTO_HIGH_BEAM || it in foot }
            .mapValues { (t, a) -> if (t in foot) a.copy(x = middle - (foot.size * FOOT_STEP - (FOOT_STEP - a.w)) / 2 + FOOT_STEP * foot.indexOf(t)) else a }
    }

    /**
     * The quiet words between gear and battery on the flat display: on the gear's own line, or, with [icons] under them, higher.
     * While no gear is read, the box that says so ([noGear]) stands before them.
     */
    fun state(icons: Boolean, gearRead: Boolean): Area {
        val a = parts.getValue(Part.STATE); val x = if (gearRead) a.x else noGear.right + 8
        return Area(x, if (icons) a.y else a.y + 16, a.right - x, a.h)
    }

    /** Beside P R N D, on the flat display: a dash in a box while no gear is read. */
    val noGear: Area get() = parts.getValue(Part.STATE).let { Area(it.x, it.y + 10, 40f, 40f) }

    /** [unit]: pixels in one unit; the display is [w] x [h] units. */
    data class Frame(val unit: Float, val w: Float, val h: Float)

    /** All that nothing may lie over or stand in, with a name for the tests. */
    val safety: List<Pair<String, Area>>
        get() = lamps.map { it.key.id to it.value } +
            listOf("left" to left, "right" to right, "words" to words, "speed" to speed, "unit" to unit, "gear" to gear, "battery" to battery)

    companion object {
        /** The display is this many units tall, or taller where it isn't wide enough for [MIN_W]. */
        const val H = 480f
        const val MIN_W = 1180f

        /** The sizes of the display Driftwood had before (ui/ClusterScreen.kt), of 480: nothing here may be smaller. */
        const val SPEED_LEAST = 150f
        const val LAMP_LEAST = 34f
        const val ARROW_LEAST = 44f

        private const val EDGE = 14f
        private const val GAP = 10f
        private const val LAMP = 36f
        /** An arrow lights an area as big as FMVSS 108 asks (a circle of 3/16 in) on a display of the car's size: docs/driver-display.md. */
        private const val ARROW = 54f
        private const val ARROW_W = 64f
        private const val CARD = 296f

        /** The mandatory lights in their places, red first, then amber, then blue (the arrows stand by themselves). */
        val ORDER: List<Telltale> = Telltale.entries
            .filter { it.mandatory && it !in setOf(Telltale.TURN_LEFT, Telltale.TURN_RIGHT, Telltale.HAZARD) }.sortedBy { it.color.ordinal }

        /** How many times as wide as high a light is: these three carry a word, which the US rules want readable. */
        fun wide(t: Telltale): Float = when (t) {
            Telltale.BRAKE_FAULT -> 3.55f
            Telltale.PARK_BRAKE -> 3.1f
            Telltale.ABS_FAULT -> 2.05f
            else -> 1f
        }

        /** The car's own display, whose pixels are the units of [thirds]. */
        const val FLAT_W = 1920f
        const val FLAT_H = 360f
        /** From this many times as wide as high the three thirds have room beside each other. */
        private const val FLAT = 4.6f

        fun isFlat(widthPx: Float, heightPx: Float): Boolean = widthPx >= heightPx * FLAT

        /** The unit for a display of [widthPx] x [heightPx]. */
        fun frame(widthPx: Float, heightPx: Float): Frame {
            val u = (if (isFlat(widthPx, heightPx)) min(heightPx / FLAT_H, widthPx / FLAT_W) else min(heightPx / H, widthPx / MIN_W)).coerceAtLeast(.01f)
            return Frame(u, widthPx / u, heightPx / u)
        }

        /**
         * The places for [layout] on a display of [widthPx] x [heightPx]. [rhd]: the wheel is on the right. [guiding]: a next
         * turn has its place. [charging]: the car charges in Park, so the battery has the big place.
         */
        fun of(layout: ClusterLayout, widthPx: Float, heightPx: Float, rhd: Boolean = false, guiding: Boolean = false, charging: Boolean = false): ClusterPlaces {
            val f = frame(widthPx, heightPx)
            return if (isFlat(widthPx, heightPx)) thirds(f, charging) else tall(f, layout, rhd, guiding)
        }

        /** A light on the flat display. */
        const val FLAT_LAMP = 40f
        /** The high beam's drawing, of which 20 by 15 parts of 24 are the light: lit it is as big as the US rules ask (a circle of 3/16 in). */
        const val FLAT_BEAM = 62f
        private const val FOOT_STEP = 34f
        const val FLAT_SPEED = 200f
        /** The speed while the car charges in Park. */
        const val FLAT_SPEED_SMALL = 52f
        /** The words BRAKE, PARK and ABS: capitals 3.2 mm high on the car's display, as the US rules ask (docs/driver-display.md). */
        const val FLAT_WORD = 35.7f
        /** The arrows' drawing, of which 20 by 17 parts of 24 are the arrow. */
        const val FLAT_ARROW = 63f

        /**
         * The flat display: numbers in the car's own pixels. The middle third (640 to 1279)
         * has what must be seen: the lights left and right of the speed and beside the time, each at one place for good, red
         * ones on the left, amber ones on the right. Nothing of it depends on the layout or on the side of the wheel.
         */
        private fun thirds(f: Frame, charging: Boolean): ClusterPlaces {
            val dx = (f.w - FLAT_W) / 2; val dy = (f.h - FLAT_H) / 2
            fun at(x: Float, y: Float, w: Float, h: Float) = Area(x + dx, y + dy, w, h)
            fun lamp(cx: Float, cy: Float) = at(cx - FLAT_LAMP / 2, cy - FLAT_LAMP / 2, FLAT_LAMP, FLAT_LAMP)
            val rows = floatArrayOf(84f, 128f, 172f, 216f)
            val l = floatArrayOf(670f, 724f, 778f); val r = floatArrayOf(1142f, 1196f, 1250f)
            val lamps = linkedMapOf(
                Telltale.BRAKE_FAULT to at(642f, 64f, 164f, FLAT_LAMP), Telltale.PARK_BRAKE to at(642f, 108f, 164f, FLAT_LAMP),
                Telltale.AIRBAG to lamp(l[0], rows[2]), Telltale.SEAT_BELT to lamp(l[1], rows[2]), Telltale.POWERTRAIN_FAULT to lamp(l[2], rows[2]),
                Telltale.LOW_12V to lamp(l[0], rows[3]), Telltale.DOOR_OPEN to lamp(l[1], rows[3]), Telltale.HANDS_ON to lamp(l[2], rows[3]),
                Telltale.COLLISION to lamp(838f, 31f),
                Telltale.AEB_FAULT to lamp(1134f, 31f), Telltale.REAR_FOG to lamp(1186f, 31f),
                Telltale.ABS_FAULT to at(1120f, 64f, 98f, FLAT_LAMP), Telltale.ESC_FAULT to lamp(r[2], rows[0]),
                Telltale.ESC_OFF to lamp(r[2], rows[1]), Telltale.STEERING_FAULT to lamp(r[2], rows[2]),
                Telltale.TPMS to lamp(r[0], rows[3]), Telltale.REDUCED_POWER to lamp(r[1], rows[3]), Telltale.LOW_SOC to lamp(r[2], rows[3]),
                Telltale.HIGH_BEAM to at(714f, 8f, 56f, 46f),
            )
            // the driver's own choice of lights: beside the high beam, and at the foot of the middle
            val extra = LinkedHashMap<Telltale, Area>()
            extra[Telltale.AUTO_HIGH_BEAM] = at(777f, 14f, 34f, 34f)
            Telltales.OPTIONAL.filter { it != Telltale.AUTO_HIGH_BEAM }.forEachIndexed { i, t -> extra[t] = at(861f + FOOT_STEP * i, 314f, 30f, 30f) }
            val big = at(812f, 62f, 296f, 144f)
            val corner = at(1076f, 284f, 198f, 60f)
            val third = 640f + dx
            val parts = LinkedHashMap<Part, Area>()
            parts[Part.MAP] = Area(0f, 0f, third, f.h)
            parts[Part.CARD] = Area(20f, f.h - 128, 300f, 108f)
            parts[Part.SONG] = Area(24f, 20f + dy, third - 48, 320f)
            parts[Part.TRIP] = Area(f.w - third + 20, 20f + dy, third - 44, 320f)
            parts[Part.LIMIT] = at(1120f, 109f, 74f, 78f)
            parts[Part.TIME] = at(864f, 12f, 192f, 38f)
            parts[Part.STATE] = at(858f, 284f, 208f, 30f)
            if (charging) { parts[Part.GOAL] = at(1120f, 152f, 106f, 36f); parts -= Part.LIMIT }
            return ClusterPlaces(
                f, null, lamps, extra, at(642f, 4f, 66f, 52f), at(1212f, 4f, 66f, 52f), words = at(646f, 248f, 628f, 34f),
                // charging: on the gear's line, as the percent is while driving
                speed = if (charging) corner.copy(w = 132f, h = 43f) else big,
                unit = if (charging) corner.copy(x = corner.x + 132, y = corner.y + 2, w = 66f, h = 58f) else at(860f, 208f, 200f, 32f),
                gear = at(646f, 286f, 206f, 56f), battery = if (charging) big.copy(h = 176f) else corner,
                quiet = Area(third, 0f, f.w - 2 * third, f.h), parts = parts,
                speedSize = if (charging) FLAT_SPEED_SMALL else FLAT_SPEED, lampSize = FLAT_LAMP,
            )
        }

        private fun tall(f: Frame, layout: ClusterLayout, rhd: Boolean, guiding: Boolean): ClusterPlaces {
            // on a display less wide than the car's, units are smaller than its height would make them: grow by as much
            val k = f.h / H
            val lamp = LAMP * k; val gap = 6 * k; val arrow = ARROW * k
            // ---- the lights ----
            fun widthOf(l: List<Telltale>) = l.sumOf { (lamp * wide(it)).toDouble() }.toFloat() + gap * (l.size - 1)
            val room = f.w - 2 * (EDGE + GAP + ARROW_W * k + GAP)
            val rows = if (widthOf(ORDER) <= room) listOf(ORDER) else ORDER.partition { it.color == TelltaleColor.RED }.toList()
            val top = EDGE + 6
            val rowH = 44 * k
            val lamps = LinkedHashMap<Telltale, Area>()
            rows.forEachIndexed { r, row ->
                var x = (f.w - widthOf(row)) / 2
                val y = top + r * (rowH + 2) + (rowH - lamp) / 2
                for (t in row) { lamps[t] = Area(x, y, lamp * wide(t), lamp); x += lamp * wide(t) + gap }
            }
            val left = Area(EDGE + GAP, top + (rowH - arrow) / 2, ARROW_W * k, arrow)
            val wordsY = top + rows.size * (rowH + 2) + 4
            val wordsH = maxOf(LAMP_LEAST * k, 34f)
            // the driver's own choice of lights at the far end of the line, each in its place too
            val extra = LinkedHashMap<Telltale, Area>()
            val small = LAMP_LEAST * k
            var ex = f.w - EDGE - GAP - 6 - Telltales.OPTIONAL.size * (small + 6) + 6
            val wordsRight = ex - GAP
            for (t in Telltales.OPTIONAL) { extra[t] = Area(ex, wordsY, small, small); ex += small + 6 }
            val words = Area(EDGE + 18, wordsY, wordsRight - EDGE - 18, wordsH)
            val band = Area(EDGE, EDGE - 4, f.w - 2 * EDGE, wordsY + wordsH + 6 - (EDGE - 4))

            // ---- below them ----
            val y0 = band.bottom + 8
            val stripH = 36f
            val strip = Area(EDGE, f.h - stripH - 8, f.w - 2 * EDGE, stripH)
            val y1 = strip.y - 6
            val parts = LinkedHashMap<Part, Area>()
            fun side(a: Area) = if (rhd) a.mirrored(f.w) else a       // written for the wheel on the left
            val outside = Area(strip.right - 260, strip.y, 120f, stripH)
            val time = Area(strip.right - 130, strip.y, 130f, stripH)
            val state = Area(strip.x, strip.y, 230f, stripH)
            val line = Area(state.right + GAP, strip.y, outside.x - state.right - 2 * GAP, stripH)

            if (layout == ClusterLayout.CALM || layout == ClusterLayout.GAUGES) {
                // speed in the middle, a card on each side of it
                val mid = Area(EDGE + CARD + GAP, y0, f.w - 2 * (EDGE + CARD + GAP), y1 - y0)
                val size = min(176f * k, mid.w / 2.2f)
                val gearH = 60f * min(k, 1.3f); val unitH = 28f * min(k, 1.3f)
                val speedH = size * .86f
                val air = ((mid.h - speedH - unitH - gearH) / 3).coerceIn(0f, 26f)
                val tall = speedH + unitH + gearH + air
                val sy = mid.y + (mid.h - tall) / 2
                val speed = Area(mid.x, sy, mid.w, speedH)
                val unit = Area(mid.x, speed.bottom, mid.w, unitH)
                val gear = Area(mid.x, unit.bottom + air, mid.w, gearH)
                val battery = side(Area(EDGE, y0, CARD, y1 - y0))
                parts[Part.POWER] = side(Area(f.w - EDGE - CARD, y0, CARD, y1 - y0))
                parts[Part.STATE] = state; parts[Part.LINE] = line; parts[Part.OUTSIDE] = outside; parts[Part.TIME] = time
                return ClusterPlaces(f, band, lamps, extra, left, left.mirrored(f.w), words, speed, unit, gear, battery,
                    Area(mid.x, mid.y, mid.w, mid.h), parts, size, lamp)
            }

            // speed, gear and battery on one plain ground on the driver's side, the map or the song towards the middle of the car
            val size = SPEED_LEAST * k
            val panelW = 356f * k
            val inset = if (layout == ClusterLayout.THIRDS) 8f else 0f
            val panel = Area(EDGE, y0 + inset, panelW, y1 - y0 - 2 * inset)
            val pad = 14f
            val speedH = size * .84f; val unitH = 24f * min(k, 1.3f); val gearH = 46f * min(k, 1.3f); val batH = 50f * min(k, 1.3f)
            val air = ((panel.h - speedH - unitH - gearH - batH) / 5).coerceAtLeast(0f)
            val speed = Area(panel.x + pad, panel.y + air, panel.w - 2 * pad, speedH)
            val unit = Area(speed.x, speed.bottom, speed.w, unitH)
            val gear = Area(speed.x, unit.bottom + air * 1.2f, speed.w, gearH)
            val battery = Area(speed.x, panel.bottom - air * 1.2f - batH, speed.w, batH)
            val rest = Area(panel.right + EDGE, panel.y, f.w - panel.right - 2 * EDGE, panel.h)
            if (layout == ClusterLayout.THIRDS) {
                parts[Part.MAP] = Area(0f, y0, f.w, y1 - y0)
                if (guiding) {
                    parts[Part.TURN] = Area(rest.x, rest.y, 372f, 92f)
                    parts[Part.LIMIT] = Area(rest.x, rest.bottom - 84, 76f, 84f)
                    parts[Part.ARRIVAL] = Area(rest.right - 340, rest.bottom - 84, 340f, 84f)
                }
            } else {
                val turnH = 86f
                parts[Part.SONG] = if (guiding) rest.copy(h = rest.h - turnH - GAP) else rest
                if (guiding) {
                    val y = rest.bottom - turnH
                    // where it gets narrow the street needs the room more than the limit
                    val limit = if (rest.w >= 780) 76 + GAP else 0f
                    parts[Part.TURN] = Area(rest.x, y, rest.w - GAP - limit - 320, turnH)
                    if (limit > 0) parts[Part.LIMIT] = Area(rest.right - 320 - limit, y, 76f, turnH)
                    parts[Part.ARRIVAL] = Area(rest.right - 320, y, 320f, turnH)
                }
            }
            val power = Area(outside.x - 130, strip.y, 120f, stripH)
            parts[Part.STATE] = state; parts[Part.LINE] = line.copy(w = power.x - GAP - line.x)
            parts[Part.POWER] = power; parts[Part.OUTSIDE] = outside; parts[Part.TIME] = time
            // the wheel on the right: speed on that side, and the cards with it; the strip along the bottom reads as before
            val cards = setOf(Part.TURN, Part.LIMIT, Part.ARRIVAL, Part.SONG)
            return ClusterPlaces(f, band, lamps, extra, left, left.mirrored(f.w), words, side(speed), side(unit), side(gear), side(battery), side(panel),
                parts.mapValuesTo(LinkedHashMap()) { (p, a) -> if (p in cards) side(a) else a }, size, lamp)
        }
    }
}

/** What Driftwood can put into a rectangle inside the car's own driver display. */
enum class InlayPart { MAP, TURN, SONG, LINE, CHARGE }

/**
 * The same map, song and line for a rectangle that is given (ui/ClusterInlay.kt): the car's own program keeps drawing speed,
 * gear and every light round it, so there is none of that here. Where the rectangle is and how big is the caller's; how it
 * gets on screen is not decided here. Pure. Sizes in units, one unit being [unitPx][of] pixels: a pixel of the car's display.
 *
 * The song is a card on the map, at its bottom left, as on Driftwood's own display ([ClusterPlaces.Part.CARD]).
 */
object InlayPlaces {
    /** Lower or narrower than this: one line, nothing else is readable. */
    const val LINE_ONLY_H = 100f
    const val LINE_ONLY_W = 300f
    /** Lower than this a map has no road ahead to show: the song, or the line, has the place. */
    const val MAP_H = 200f
    /** From this width the charge has as much of it as a third of the display, and the song what is left beside it. */
    const val WIDE = 1000f
    private const val EDGE = 24f
    private const val CARD_EDGE = 20f
    private const val CARD_W = 300f
    private const val CARD_H = 108f
    private const val SONG_W = 592f
    private const val TURN_H = 96f
    private const val TURN_W = 340f
    private const val THIRD = 640f

    /**
     * [free]: pixels at the top that stay the car's own (its turn card): nothing of ours is drawn there. [charging]: the car
     * charges in Park, so the charge has the map's place. [centred]: the rectangle stands in the middle of the display, so what
     * doesn't fill it stands in its middle too, not at its left edge.
     */
    fun of(widthPx: Float, heightPx: Float, unitPx: Float, wants: Set<InlayPart> = InlayPart.entries.toSet(), guiding: Boolean = false, song: Boolean = false,
        charging: Boolean = false, free: Float = 0f, centred: Boolean = false): Map<InlayPart, Area> {
        val w = widthPx / unitPx; val top = free / unitPx; val h = heightPx / unitPx - top
        if (h <= 0) return emptyMap()
        val all = Area(0f, top, w, h)
        val turn = InlayPart.TURN in wants && guiding
        val music = InlayPart.SONG in wants && song
        // small: one line with what matters most
        if (h < LINE_ONLY_H || w < LINE_ONLY_W) return if (InlayPart.LINE in wants) mapOf(InlayPart.LINE to all) else emptyMap()
        if (charging && InlayPart.CHARGE in wants) return charge(all, music, centred)
        if (InlayPart.MAP !in wants || h < MAP_H) {
            // no map: the next turn first, then the song, else the line
            if (turn && music && h >= TURN_H + 8 + CARD_H) return mapOf(InlayPart.TURN to all.copy(h = TURN_H), InlayPart.SONG to all.copy(y = top + TURN_H + 8, h = h - TURN_H - 8))
            if (turn && music && w >= 2 * TURN_W + 3 * EDGE) return mapOf(InlayPart.TURN to all.copy(w = w / 2 - EDGE / 2), InlayPart.SONG to all.copy(x = w / 2 + EDGE / 2, w = w / 2 - EDGE / 2))
            if (turn) return mapOf(InlayPart.TURN to all)
            if (music) return mapOf(InlayPart.SONG to if (h < MAP_H) lying(all, centred) else all)
            return mapOf(InlayPart.LINE to all).filterKeys { it in wants }
        }
        val out = linkedMapOf(InlayPart.MAP to all)
        if (music && w >= CARD_W + 2 * CARD_EDGE) out[InlayPart.SONG] = Area(CARD_EDGE, all.bottom - CARD_EDGE - CARD_H, CARD_W, CARD_H)
        // on the map at its top right, where the card and the car aren't
        if (turn && h >= TURN_H + 2 * CARD_EDGE + CARD_H) (if (w >= 760) Area(w - CARD_EDGE - TURN_W, top + CARD_EDGE, TURN_W, TURN_H) else if (h >= 340) Area(CARD_EDGE, top + CARD_EDGE, w - 2 * CARD_EDGE, TURN_H) else null)
            ?.let { if (out[InlayPart.SONG]?.overlaps(it) != true) out[InlayPart.TURN] = it }
        return out
    }

    /** The song's card lying in [a]: as high as it always is, as wide as there is room for. */
    private fun lying(a: Area, centred: Boolean): Area {
        val w = minOf(a.w - 2 * EDGE, SONG_W); val h = minOf(CARD_H, a.h)
        return Area(a.x + if (centred) (a.w - w) / 2 else EDGE, a.y + (a.h - h) / 2, w, h)
    }

    /** The charge, and the song where there is room for both. Where the song needs all the width it lies under the charge. */
    private fun charge(all: Area, music: Boolean, centred: Boolean): Map<InlayPart, Area> {
        val under = CARD_H + 2 * CARD_EDGE - 4
        return when {
            all.w >= WIDE -> {
                val right = all.copy(x = all.right - THIRD, w = THIRD)
                val left = Area(all.x + EDGE, all.y + CARD_EDGE, all.w - THIRD - 2 * EDGE, all.h - 2 * CARD_EDGE)
                if (!music || all.h < CARD_H) mapOf(InlayPart.CHARGE to if (centred) all.copy(x = (all.w - THIRD) / 2, w = THIRD) else all.copy(w = THIRD))
                // the big song needs the room it has on Driftwood's own display, else it is the card
                else mapOf(InlayPart.SONG to if (left.w >= 480 && left.h >= MAP_H) left else Area(left.x, left.y + (left.h - CARD_H) / 2, left.w, CARD_H), InlayPart.CHARGE to right)
            }
            music && all.h - under >= 200 -> mapOf(InlayPart.CHARGE to all.copy(h = all.h - under), InlayPart.SONG to Area(EDGE, all.bottom - CARD_EDGE - CARD_H, all.w - 2 * EDGE, CARD_H))
            else -> mapOf(InlayPart.CHARGE to all)
        }
    }
}

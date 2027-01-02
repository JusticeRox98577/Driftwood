package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.ui.StripPic
import kotlin.math.max
import kotlin.math.min

/**
 * The climate strip of the Stock look: as the car draws its own, on black by day and at night, with a thin scroll bar at
 * its foot and up to two more views beside it for what the car's own doesn't have. The pure parts (where everything is, what it
 * shows, what a tap does), tested in StockStripPagesTest; icc/StockStripFace.kt draws them, and icc/ClimateOverlay.kt has
 * the window, the readings and the presses, the same as for every other look.
 *
 *  1. As in the car: driver temperature, fan, windshield defrost, Climate, rear defrost, volume, passenger temperature.
 *  2. Comfort: driver seat heat, wheel heat, A/C, AUTO, Climate, SYNC, recirculation, air direction, passenger seat heat.
 *  3. Adjust (optional): minus and plus for both temperatures, the fan and the volume; MAX A/C, and Climate (the page on the main screen).
 *
 * In a car with the wheel on the right the two temperatures change ends, and the fan, the defrosts and the volume stay
 * where they are: over the car's own keys, which are in the same order in every car. The second view, which no key belongs
 * to, is mirrored. Minus stays left of plus. All numbers are pixels of the
 * climate display ([W] x [H]).
 */
object StockStripPages {
    const val STOCK = 0
    const val COMFORT = 1
    const val ADJUST = 2
    const val PAGES = 3

    const val W = 1280f
    const val H = 66f
    /** The car's strip is laid out in dp, and this display has 118 to the inch. */
    private const val DP = 118f / 160f
    /** The free edge at both ends (4 dp). */
    const val EDGE = 3f
    /** The line the words and the car's own signs are centred on. */
    const val MID_Y = 34f

    fun title(page: Int): String = when (page) { COMFORT -> "Comfort"; ADJUST -> "Adjust"; else -> "Climate" }

    /** The strip goes back to its first view by itself this long after the last touch, step or note on another one: the defrosts are only there. */
    const val RETURN_MS = 20_000L
    /** So long after it began to, a tap does nothing: it was meant for what stood there before. */
    const val JUST_MOVED_MS = 700L

    // ---- the scroll bar ----

    const val BAR_LEFT = 520f
    const val BAR_W = 240f
    const val BAR_TOP = 59f
    const val BAR_BOTTOM = 63f
    fun pageCount(adjustEnabled: Boolean) = if (adjustEnabled) PAGES else PAGES - 1

    /** Pure: the left end of the bar's bright part while the strip stands at [at] (0 the first view, 2 the last, and between them). */
    fun thumb(at: Float, count: Int = PAGES): Float = BAR_LEFT + at.coerceIn(0f, count - 1f) * (BAR_W / count)

    /**
     * Pure: where the strip stands while a finger that came down at [from] has moved [dx] (past the tap slop): it goes with
     * the finger, a little stiffly past its ends.
     */
    fun follow(from: Float, dx: Float, count: Int = PAGES): Float {
        val slop = ClimatePages.TAP_SLOP_PX
        val at = from - (if (dx > slop) dx - slop else if (dx < -slop) dx + slop else 0f) / W
        val last = count - 1f
        return when { at < 0f -> at / 4f; at > last -> last + (at - last) / 4f; else -> at }
    }

    // ---- the places ----

    enum class Item { DRIVER, FAN, FRONT, REAR, VOLUME, PASSENGER, DRIVER_SEAT, WHEEL, AC, AUTO, SYNC, RECIRC, AIR, PASSENGER_SEAT, MAX_AC, CLIMATE }

    private class Box(val item: Item, val from: Float, val to: Float)

    /** One place: what it holds, the box that is drawn in ([from] to [to]), and the stretch of the strip its taps come from ([left] to [right]). */
    data class Place(val item: Item, val from: Float, val to: Float, val left: Float, val right: Float) {
        val mid: Float get() = (from + to) / 2
    }

    private fun dp(item: Item, x: Float, w: Float) = Box(item, EDGE + x * DP, EDGE + (x + w) * DP)
    private fun round(item: Item, mid: Float, half: Float) = Box(item, mid - half, mid + half)

    /** From the driver's side, for a car with the wheel on the left. */
    private fun boxes(page: Int, has: StockClimate.Offers): List<Box> = when (page) {
        STOCK -> listOf(dp(Item.DRIVER, 0f, 215f), dp(Item.FAN, 370f, 160f), round(Item.FRONT, 490f, 43f),
            round(Item.CLIMATE, 640f, 89f), round(Item.REAR, 790f, 43f),
            dp(Item.VOLUME, 1205f, 200f), Box(Item.PASSENGER, W - EDGE - 215f * DP, W - EDGE))
        COMFORT -> buildList {
            // Keep the shortcut centered even when this car has no SYNC reading.
            fun side(start: Float, items: List<Item>) {
                val step = 551f / items.size
                items.forEachIndexed { i, item -> add(Box(item, start + i * step, start + (i + 1) * step)) }
            }
            side(0f, listOf(Item.DRIVER_SEAT, Item.WHEEL, Item.AC, Item.AUTO))
            add(round(Item.CLIMATE, 640f, 89f))
            side(729f, listOf(Item.SYNC, Item.RECIRC, Item.AIR, Item.PASSENGER_SEAT).filter { it != Item.SYNC || has.sync })
        }
        // the same space between all of them, so that no plus looks like a pair with the next one's minus
        else -> listOf(round(Item.DRIVER, 116f, 102f), round(Item.FAN, 352.8f, 112f), round(Item.MAX_AC, 561.6f, 74f), round(Item.CLIMATE, 720.4f, 62f),
            round(Item.VOLUME, 922.2f, 117f), round(Item.PASSENGER, W - 116f, 102f))
    }

    /**
     * Pure: the places of [page] from left to right. Neighbours meet half way between their boxes and the end ones reach
     * the display's edge, so every pixel belongs to one of them. SYNC has a place of its own where the car [has] it.
     */
    fun places(page: Int, rhd: Boolean, has: StockClimate.Offers): List<Place> {
        val b = boxes(page, has).let { l ->
            when {
                !rhd -> l
                page == COMFORT -> l.map { Box(it.item, W - it.to, W - it.from) }.reversed()
                else -> l.map { Box(when (it.item) { Item.DRIVER -> Item.PASSENGER; Item.PASSENGER -> Item.DRIVER; else -> it.item }, it.from, it.to) }
            }
        }
        return b.mapIndexed { i, x ->
            Place(x.item, x.from, x.to, if (i == 0) 0f else (b[i - 1].to + x.from) / 2, if (i == b.lastIndex) W else (x.to + b[i + 1].from) / 2)
        }
    }

    // ---- what a tap does ----

    sealed interface Act {
        /** A button as on the other looks' strip (ClimateOverlay.tap). */
        data class Press(val slot: Slot) : Act
        /** One step down (-1) or up (1), as with the car's own keys. */
        data class Step(val slot: Slot, val dir: Int) : Act
        data object Mute : Act
        data object Sync : Act
        data object Power : Act
        data object AutoOn : Act
        /** Slides to the third view, where the value under the finger has its minus and plus. */
        data object ToAdjust : Act
        /** Nothing: a figure between its minus and its plus, where nobody could say which way a tap goes. */
        data object None : Act
    }

    data class Target(val left: Float, val right: Float, val act: Act) { val w: Float get() = right - left }

    /** How far in from the ends of the volume's box its minus and plus reach; the speaker is between them. */
    private const val STEP_W = 56f
    /** The signs' middles, from the ends of their box: 28 px or more from where the next place's taps begin, as on the other looks' strip. */
    private const val SIGN_IN = 17f
    /** The middle of a temperature and of the fan on the third view, this far to each side of it. */
    private const val STILL_HALF = 22f

    /** The same place on the other looks' strip, with its press or steps; SYNC has none there. */
    private fun slot(i: Item): Slot? = when (i) {
        Item.DRIVER -> Slot.Temp(true)
        Item.PASSENGER -> Slot.Temp(false)
        Item.FAN -> Slot.Fan
        Item.VOLUME -> Slot.Volume
        Item.FRONT -> Slot.Toggle(Control.FRONT_DEFROST)
        Item.REAR -> Slot.Toggle(Control.REAR_DEFROST)
        Item.DRIVER_SEAT -> Slot.Seat(true)
        Item.PASSENGER_SEAT -> Slot.Seat(false)
        Item.WHEEL -> Slot.Toggle(Control.WHEEL_HEAT)
        Item.AC -> Slot.Toggle(Control.AC)
        Item.AUTO -> Slot.Toggle(Control.AUTO)
        Item.RECIRC -> Slot.Toggle(Control.RECIRC)
        Item.AIR -> Slot.Airflow(true)
        Item.MAX_AC -> Slot.MaxAc
        Item.CLIMATE -> Slot.OpenClimate
        Item.SYNC -> null
    }

    /**
     * Pure: where [page] takes taps and what each one does, from left to right without a gap. On the first view a
     * temperature is SYNC on and off and the fan the climate on and off, as in the car; for one that this car hasn't got
     * ([has]) nothing is sent and the strip can slide to the optional third view instead.
     */
    fun targets(page: Int, rhd: Boolean, has: StockClimate.Offers): List<Target> = places(page, rhd, has).flatMap { p ->
        fun whole(a: Act) = listOf(Target(p.left, p.right, a))
        val s = slot(p.item)
        when {
            s == null -> whole(Act.Sync)
            page == ADJUST && p.item == Item.VOLUME ->
                listOf(Target(p.left, p.from + STEP_W, Act.Step(s, -1)), Target(p.from + STEP_W, p.to - STEP_W, Act.Mute), Target(p.to - STEP_W, p.right, Act.Step(s, 1)))
            page == ADJUST && ClimatePages.adjustable(s) ->
                listOf(Target(p.left, p.mid - STILL_HALF, Act.Step(s, -1)), Target(p.mid - STILL_HALF, p.mid + STILL_HALF, Act.None), Target(p.mid + STILL_HALF, p.right, Act.Step(s, 1)))
            p.item == Item.VOLUME -> whole(Act.Mute)
            p.item == Item.FAN -> whole(if (has.power) Act.Power else Act.ToAdjust)
            s is Slot.Temp -> whole(if (has.sync) Act.Sync else Act.ToAdjust)
            else -> whole(Act.Press(s))
        }
    }

    /** Pure: what a tap at [x] is on; outside the display's edge the end place counts. */
    fun target(x: Float, page: Int, rhd: Boolean, has: StockClimate.Offers): Target = targets(page, rhd, has).let { t -> t.firstOrNull { x < it.right } ?: t.last() }
    fun hit(x: Float, page: Int, rhd: Boolean, has: StockClimate.Offers): Act = target(x, page, rhd, has).act

    /** How long the touched place stays lit, the sign that a tap was taken, and how high it is. */
    const val LIT_MS = 250L
    const val LIT_TOP = 2f
    const val LIT_BOTTOM = 56f

    /** Pure: the stretch that lights up behind the sign of [t]; an end place's goes on past the display's edge. */
    fun lit(t: Target, page: Int, rhd: Boolean, has: StockClimate.Offers, temperatureWidth: Float? = null): Pair<Float, Float> {
        // Leave the link clear. The tap target still includes the full temperature and link.
        if (page == STOCK && t.act == Act.Sync && temperatureWidth != null) {
            val end = EDGE + temperatureWidth.coerceIn(36f, TEMP_ROOM) + 5f
            return if (t.left == 0f) -5f to end else W - end to W + 5f
        }
        val p = places(page, rhd, has).first { (t.left + t.right) / 2 < it.right }
        val (from, to) = when {
            t.act is Act.Step -> (if (t.act.dir < 0) p.from + SIGN_IN else p.to - SIGN_IN).let { it - 30f to it + 30f }
            t.w < p.right - p.left -> t.left to t.right
            else -> p.from - 8f to p.to + 8f
        }
        return (if (t.left == 0f) from else max(from, t.left + 2f)) to (if (t.right == W) to else min(to, t.right - 2f))
    }

    /** The windshield defrost takes one tap in this time, as in the car: its press is a toggle and the car follows slowly. */
    const val FRONT_AGAIN_MS = 2_000L
    fun frontMayGo(sinceMs: Long): Boolean = sinceMs >= FRONT_AGAIN_MS

    /** Pure: what a tap on the fan asks of the climate: true on, false off ([StockClimate.runs]); a fan that stands is to blow. Null: not read, nothing is sent. */
    fun powerPress(r: Readings): Boolean? = StockClimate.runs(r.power, r.fan, r.toggles[Control.AC])?.let { !it || r.fan == 0 }

    // ---- the climate's switch, SYNC and the seats ----

    /** Two more of the car's readings in the strip's own request. */
    val MORE_STATUS: List<String> = listOf(ClimateControl.StockControl.POWER.status, ClimateControl.StockControl.SYNC.status)

    val SEAT_STATUS = listOf(Control.DRIVER_SEAT_HEAT, Control.PASSENGER_SEAT_HEAT)
        .map { LiveCatalog.CLIMATE_STATUS.getValue(it) }

    /** Pure: [r] with them, from the raw texts of ClimatePages.STATUS_PROPS + [MORE_STATUS]; not asked for or not answered: not known. */
    fun more(raw: List<String?>, r: Readings): Readings {
        fun on(i: Int) = StockClimateReader.oneIsOn(raw.getOrNull(ClimatePages.STATUS_PROPS.size + i))
        val first = ClimatePages.STATUS_PROPS.size + MORE_STATUS.size
        fun level(i: Int) = ClimateControl.seatLevel(ClimatePages.intOf(raw.getOrNull(first + i), 1..4))
        var seats = r.seats
        level(0)?.let { seats = seats + (true to it) }
        level(1)?.let { seats = seats + (false to it) }
        return r.copy(power = on(0), sync = on(1), seats = seats)
    }

    /** Pure: which of the names in the strip's request brought something, as StockClimate.heard wants it: the two count as asked for also once they are left out. */
    fun heard(raw: List<String?>): Map<String, String?> = (ClimatePages.STATUS_PROPS + MORE_STATUS).withIndex().associate { (i, n) -> n to raw.getOrNull(i) }

    // ---- what is drawn ----

    enum class Ink(val argb: Int) {
        WHITE(0xFFFFFFFF.toInt()),
        /** Off, and what the car hasn't said. */
        GREY(0xFF767778.toInt()),
        /** Minus and plus, which always work: as light as the scroll bar's bright part. */
        STEP(0xFFD6D7DC.toInt()),
        ON(0xFFF4C729.toInt()), HEAT(0xFFFF6914.toInt()), HI(0xFFEC9748.toInt()), LO(0xFF5E7CF9.toInt()),
    }

    sealed interface Mark
    /** A picture with its top left corner at [x], [y]; [ink] null: in its own colours. */
    data class Pic(val pic: StripPic, val x: Float, val y: Float, val ink: Ink?) : Mark
    enum class Align { LEFT, MIDDLE, RIGHT }
    /** A word whose [align] is at [x], at a [size] that fits its place. */
    data class Word(val text: String, val x: Float, val align: Align, val size: Float, val ink: Ink) : Mark
    /** A minus or a plus round [x]. */
    data class Sign(val x: Float, val plus: Boolean) : Mark

    const val TEXT_PX = 48f
    const val WORD_PX = 38f
    const val SMALL_WORD_PX = 34f
    const val SIGN_PX = 20f
    /** The room a temperature has: "21.5°" fits at full size in the car's own wide font too. */
    const val TEMP_ROOM = 142f

    /** The space SYNC's link needs beside a temperature: at 100 px from the edge, further in after a longer number. */
    private const val LINK_AT = 100f
    private const val LINK_GAP = 6f

    /** Pure: the climate reads off ([StockClimate.off]). */
    fun off(r: Readings): Boolean = StockClimate.off(r.power, r.fan, r.toggles[Control.AC])

    /** Pure: a set temperature's words and their colour. */
    fun temp(celsius: Double?, off: Boolean, fahrenheit: Boolean): Pair<String, Ink> = when {
        off -> "OFF" to Ink.GREY
        celsius == null || !celsius.isFinite() -> NOT_READ to Ink.GREY
        ClimateControl.isHi(celsius) -> "HI" to Ink.HI
        ClimateControl.isLo(celsius) -> "LO" to Ink.LO
        else -> ClimateControl.tempDisplay(celsius, fahrenheit) to Ink.WHITE
    }
    const val NOT_READ = "--"

    private fun lit(on: Boolean?, ink: Ink = Ink.ON): Ink = when (on) { true -> ink; false -> Ink.WHITE; null -> Ink.GREY }

    /** Pure: [size], or as much smaller as it takes for all of [texts] to fit their room. */
    private fun fit(size: Float, width: (String, Float) -> Float, vararg texts: Pair<String, Float>): Float =
        texts.fold(size) { s, (t, room) -> width(t, size).let { w -> if (w > room) min(s, size * room / w) else s } }

    /**
     * Pure: everything on [page] for [r], the bar and the notes aside. [width] measures a text at a size in the font it is
     * drawn in, so a longer number makes room for itself.
     */
    fun marks(page: Int, r: Readings, fahrenheit: Boolean, rhd: Boolean, has: StockClimate.Offers, width: (String, Float) -> Float): List<Mark> = buildList {
        val off = off(r)
        val places = places(page, rhd, has)
        val temps = mapOf(Item.DRIVER to temp(r.driverT, off, fahrenheit), Item.PASSENGER to temp(r.passengerT, off, fahrenheit))
        val tempPx = fit(TEXT_PX, width, *temps.values.map { it.first to TEMP_ROOM }.toTypedArray())
        // Fit switch labels together. The navigation shortcut has less visual weight.
        val wordPx = fit(if (page == ADJUST) SMALL_WORD_PX else WORD_PX, width, *places.filter { it.item in WORDS }.map { word(it.item) to it.to - it.from - (if (page == ADJUST) 0f else WORD_GAP) }.toTypedArray())
        for (p in places) {
            fun number(text: String, at: Float, room: Float, ink: Ink) = add(Word(text, at, Align.LEFT, fit(TEXT_PX, width, text to room), ink))
            fun sign(pic: StripPic, ink: Ink?, y: Float = 0f) = add(Pic(pic, p.mid - pic.w / 2f, y, ink))
            if (page == ADJUST && slot(p.item)?.let { ClimatePages.adjustable(it) } == true) { add(Sign(p.from + SIGN_IN, plus = false)); add(Sign(p.to - SIGN_IN, plus = true)) }
            when (p.item) {
                Item.DRIVER, Item.PASSENGER -> {
                    val (text, ink) = temps.getValue(p.item)
                    if (page == ADJUST) add(Word(text, p.mid, Align.MIDDLE, tempPx, ink))
                    else {
                        val left = p.left == 0f
                        add(Word(text, if (left) EDGE else W - EDGE, if (left) Align.LEFT else Align.RIGHT, tempPx, ink))
                        if (r.sync == true && !off) {
                            val at = EDGE + max(LINK_AT, width(text, tempPx) + LINK_GAP)
                            add(Pic(StripPic.LINK, if (left) at else W - at - StripPic.LINK.w, 0f, Ink.WHITE))
                        }
                    }
                }
                Item.FAN -> {
                    val still = off || r.fanOff || r.fan == 0
                    val known = still || r.fan != null
                    val text = r.fan?.toString() ?: NOT_READ
                    // Centre the whole group over the physical fan rocker. The bitmap includes side padding.
                    val digits = if (still) 0f else width(text, TEXT_PX).coerceAtMost(60f)
                    val at = if (page == ADJUST) p.mid - 52f else 303f - (StripPic.FAN.w + digits) / 2f
                    add(Pic(if (still) StripPic.FAN_OFF else StripPic.FAN, at, 0f, if (still || !known) Ink.GREY else Ink.WHITE))
                    if (!still) number(text, at + StripPic.FAN.w, 60f, if (known) Ink.WHITE else Ink.GREY)
                }
                Item.VOLUME -> {
                    val at = if (page == ADJUST) p.mid - 64f else p.from + (p.to - p.from - StripPic.SPEAKER.w) * .3f
                    val ink = if (r.muted || r.volume != null) Ink.WHITE else Ink.GREY
                    add(Pic(if (r.muted) StripPic.MUTED else StripPic.SPEAKER, at, 0f, ink))
                    if (!r.muted) number(r.volume?.toString() ?: NOT_READ, at + StripPic.SPEAKER.w, 78f, ink)
                }
                Item.FRONT -> sign(StripPic.FRONT, lit(r.toggles[Control.FRONT_DEFROST]))
                Item.REAR -> sign(StripPic.REAR, lit(r.toggles[Control.REAR_DEFROST]))
                // Use the physical side for the icon and the driver designation for the level.
                Item.DRIVER_SEAT, Item.PASSENGER_SEAT -> sign(StripPic.seat(left = p.left == 0f, level = r.seats[p.item == Item.DRIVER_SEAT] ?: 0), null, 1f)
                Item.WHEEL -> sign(StripPic.WHEEL, lit(r.toggles[Control.WHEEL_HEAT], Ink.HEAT))
                Item.RECIRC -> sign(StripPic.RECIRC, lit(r.toggles[Control.RECIRC]))
                Item.AIR -> StripPic.air(r.airflow).let { sign(it, if (it == StripPic.AIR_NONE) Ink.GREY else null) }
                Item.AC -> add(Word(word(p.item), p.mid, Align.MIDDLE, wordPx, lit(r.toggles[Control.AC])))
                Item.AUTO -> add(Word(word(p.item), p.mid, Align.MIDDLE, wordPx, lit(r.toggles[Control.AUTO])))
                Item.SYNC -> add(Word(word(p.item), p.mid, Align.MIDDLE, wordPx, lit(r.sync)))
                Item.MAX_AC -> add(Word(word(p.item), p.mid, Align.MIDDLE, wordPx, if (r.maxAc) Ink.ON else Ink.WHITE))
                Item.CLIMATE -> {
                    val label = word(p.item)
                    val size = fit(wordPx * .85f, width, label to p.to - p.from - WORD_GAP)
                    add(Word(label, p.mid, Align.MIDDLE, size, Ink.WHITE))
                }
            }
        }
    }

    private val WORDS = setOf(Item.AC, Item.AUTO, Item.SYNC, Item.MAX_AC)
    /** What stays free between two words whose boxes meet. */
    private const val WORD_GAP = 16f
    private fun word(i: Item): String = when (i) { Item.AC -> "A/C"; Item.AUTO -> "AUTO"; Item.SYNC -> "SYNC"; Item.MAX_AC -> "MAX A/C"; else -> "CLIMATE" }

    // ---- a note ----

    /** A note's pill, over the middle of the strip and clear of the scroll bar. */
    const val NOTE_TOP = 2f
    const val NOTE_BOTTOM = 56f
    private const val NOTE_IN = 22f
    /** The most a long note may take; the temperatures always stay in sight. */
    const val NOTE_WIDE = 480f
    /** So wide it leaves out a minus and a plus of the third view, but not yet the fan or the volume themselves. */
    private const val NOTE_WIDER = 428f
    /** As wide as it gets otherwise: on the third view the fan and the volume keep their minus and plus. */
    fun noteMax(page: Int): Float = if (page == ADJUST) 330f else NOTE_WIDE

    /** A note's lines at their [size], and how wide its pill is. */
    data class Note(val lines: List<String>, val size: Float, val w: Float)

    /** Pure: [text] in one line, else in a smaller one, else in two, else in a wider pill; only what is longer still ends in "…". */
    fun note(text: String, page: Int, width: (String, Float) -> Float): Note {
        for (most in if (page == ADJUST) listOf(noteMax(page), NOTE_WIDER, NOTE_WIDE) else listOf(NOTE_WIDE)) {
            val room = most - 2 * NOTE_IN
            for (size in listOf(26f, 21f)) width(text, size).let { w -> if (w <= room) return Note(listOf(text), size, w + 2 * NOTE_IN) }
            // (Japanese and Chinese have no spaces: a line may end at any sign, but the next doesn't begin with a full stop)
            val gap = if (CJK.containsMatchIn(text)) "" else " "
            val words = if (gap.isEmpty()) CJK_PARTS.findAll(text).map { it.value }.toList() else text.split(' ')
            val n = (words.size downTo 1).firstOrNull { width(words.take(it).joinToString(gap), NOTE_SMALL) <= room } ?: 0
            val first = if (n == 0) cut(text, NOTE_SMALL, room, width) else words.take(n).joinToString(gap).trimEnd()
            val rest = if (n == 0) "" else words.drop(n).joinToString(gap).trimStart()
            val whole = n > 0 && width(rest, NOTE_SMALL) <= room
            if (!whole && most < NOTE_WIDE) continue
            val lines = listOf(first, if (whole) rest else cut(rest, NOTE_SMALL, room, width)).filter { it.isNotEmpty() }
            return Note(lines, NOTE_SMALL, lines.maxOf { width(it, NOTE_SMALL) } + 2 * NOTE_IN)
        }
        error("no width left")
    }
    private const val NOTE_SMALL = 20f
    private val CJK = Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff]")
    private val CJK_PARTS = Regex("(?:[A-Za-z0-9./-]+|.)[、。，：）)」]*")

    private fun cut(text: String, size: Float, room: Float, width: (String, Float) -> Float): String {
        if (text.isEmpty()) return text
        var s = text
        while (s.length > 1 && width("$s…", size) > room) s = s.dropLast(1)
        return s.trimEnd() + "…"
    }

    /**
     * What is left of a view beside a note: [shown], without every sign, word and figure the pill touches, so that no
     * piece of one sticks out; and the stretch from [left] to [right] where a tap is one on the note: its pill and the
     * places that aren't in sight because of it. Such a tap takes the note away and does nothing else.
     */
    class Beside(val shown: List<Mark>, val left: Float, val right: Float)

    /** What stays free on both sides of the pill. */
    private const val NOTE_CLEAR = 4f

    /** Pure: [n] over [page] with its [marks], while the view stands [dx] beside its place; the result is in the view's own pixels. */
    fun beside(n: Note, page: Int, marks: List<Mark>, rhd: Boolean, has: StockClimate.Offers, dx: Float, width: (String, Float) -> Float): Beside {
        val from = (W - n.w) / 2 - dx; val to = from + n.w
        val places = places(page, rhd, has)
        // a picture and its figure go together, a minus or a plus alone
        fun part(x: Float, dir: Int) = places.indexOfFirst { x < it.right } to dir
        fun span(m: Mark): Pair<Float, Float> = when (m) {
            is Pic -> m.x to m.x + m.pic.w
            is Sign -> m.x - SIGN_PX / 2 to m.x + SIGN_PX / 2
            is Word -> width(m.text, m.size).let { w -> when (m.align) { Align.LEFT -> m.x to m.x + w; Align.MIDDLE -> m.x - w / 2 to m.x + w / 2; Align.RIGHT -> m.x - w to m.x } }
        }
        val spans = marks.map { m -> span(m).let { (a, b) -> Triple(m, part((a + b) / 2, if (m is Sign) (if (m.plus) 1 else -1) else 0), a < to + NOTE_CLEAR && b > from - NOTE_CLEAR) } }
        val touched = spans.filter { it.third }.map { it.second }.toSet()
        // no minus or plus without the figure it belongs to
        val gone = touched + touched.filter { it.second == 0 }.flatMap { (i, _) -> listOf(i to -1, i to 1) }
        val under = if (gone.isEmpty()) emptyList() else targets(page, rhd, has).filter { t -> part((t.left + t.right) / 2, (t.act as? Act.Step)?.dir ?: 0) in gone }
        return Beside(if (gone.isEmpty()) marks else spans.filter { it.second !in gone }.map { it.first }, min(from, under.minOfOrNull { it.left } ?: from), max(to, under.maxOfOrNull { it.right } ?: to))
    }

    // ---- a value that was just sent ----

    /**
     * Pure: whether [s] is in sight on [page], [r] being shown with it already: then nothing has to say the same in words.
     * The second view has no figures, and a temperature isn't there while the climate reads off.
     */
    fun inSight(page: Int, s: ClimatePages.Sent, r: Readings): Boolean = page != COMFORT && !(s is ClimatePages.Sent.Temp && off(r))
}

/**
 * The strip's request to the car, [read] with the names it asks for. With [StockStripPages.MORE_STATUS] in it; but the car answers a request as a whole, and one reading it never answers would take all the
 * others along. When nothing comes back, the request goes out again without the two; if that one is answered, twice in a
 * row, they are left out for as long as Driftwood runs ([left]). The strip shows them as not read then.
 */
internal class StripRequest(private val left: () -> Unit = {}, private val read: (List<String>) -> List<VhalBridge.Result>) {
    var asksMore = true
        private set
    private var alone = 0
    private var seatsAvailable = true

    /** One thread at a time. */
    fun raw(): List<String?> {
        fun List<VhalBridge.Result>.texts() = map { (it as? VhalBridge.Result.Ok)?.value }
        if (!asksMore) return read(ClimatePages.STATUS_PROPS).texts()
        val names = ClimatePages.STATUS_PROPS + StockStripPages.MORE_STATUS
        fun answered(results: List<VhalBridge.Result>) = results.any { (it as? VhalBridge.Result.Err)?.message != VhalBridge.NO_REPLY }
        // Normally a single batch of 15. If seats alone break a batch, preserve the other controls.
        val all = if (seatsAvailable) {
            val full = read(names + StockStripPages.SEAT_STATUS)
            if (answered(full)) full else read(names).also { if (it.any { result -> result.isOk }) seatsAvailable = false }
        } else read(names)
        if (answered(all)) { alone = 0; return all.texts() }
        val without = read(ClimatePages.STATUS_PROPS)
        if (without.any { it.isOk } && ++alone == 2) { asksMore = false; left() }
        return without.texts()
    }
}

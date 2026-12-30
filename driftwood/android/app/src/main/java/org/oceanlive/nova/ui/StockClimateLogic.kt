package org.oceanlive.nova.ui

import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VentMemory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The pure parts of the Stock look's climate page (ui/StockClimateScreen.kt): where things sit, what glows with which
 * air direction, and what a drag or a tap on a vent means. Tested in StockClimateLogicTest.
 *
 * The page is laid out in a space of its own, [W] x [H] dp, and scaled as a whole.
 */
object StockClimateLogic {
    /**
     * What a driver's saved climate holds (icc/CarProfiles.kt), with the car's reading of each; "–": not read. [sent]:
     * the seat levels last sent from here (driver true), which count before the reading for now ([seat]).
     */
    fun kept(r: StockClimate.Readings, sent: Map<Boolean, Int> = emptyMap(), fahrenheit: Boolean = false): List<Pair<String, String>> {
        fun on(v: Boolean?) = when (v) { true -> "On"; false -> "Off"; null -> "–" }
        fun heat(v: Int?) = when (v) { null -> "–"; 0 -> "Off"; else -> "Level $v" }
        fun temp(c: Double?) = if (c == null) "–" else ClimateControl.tempDisplay(c, fahrenheit)
        return listOf("Temperature" to listOf(temp(r.driverC), temp(r.passengerC)).distinct().joinToString(" and "), "Air" to (ClimateControl.airflowLabel(r.airflow) ?: "–"),
            "Vents" to if (r.vents.isEmpty()) "–" else "All ${r.vents.size}".takeIf { r.vents.size == StockClimate.Vent.entries.size } ?: "${r.vents.size}",
            "A/C" to on(r.ac), "AUTO" to on(r.auto), "Recirculation" to on(r.recirc), "Fan" to (r.fan?.let { if (it == 0) "Off" else "$it" } ?: "–"),
            "Driver seat heat" to heat(seat(r, true, sent)), "Passenger seat heat" to heat(seat(r, false, sent)))
    }

    const val W = 1151f
    const val HEADER = 120f
    const val BODY = 802f
    const val FOOTER = 164f
    const val H = HEADER + BODY + FOOTER

    /** The least the page shrinks for a low screen: its smallest keys are still a finger wide; below that the middle scrolls. */
    const val LEAST = .62f

    /** The page's scale in a card of [w] x [h] dp: never larger than stock, never wider than the card. */
    fun scale(w: Float, h: Float): Float = minOf(1f, w / W, (h / H).coerceAtLeast(LEAST)).coerceAtLeast(.1f)

    /** On a low card: the header, the pills' line and the footer without the air round their keys. */
    const val HEADER_LOW = 84f
    const val PILLS_LOW = 90f
    const val FOOTER_LOW = 116f
    /** The part of the body with the dash and the seats, from its [BODY] top; what is under the seat keys only fades out. */
    const val STAGE_TOP = 150f
    const val STAGE_H = 586f
    /** The least the dash and seats shrink: their knobs and keys are 36 dp then, and still take a 48 dp touch. */
    const val STAGE_LEAST = .36f

    /**
     * How the page stands in its card. [scale]: of the header, the pills and the footer; [stage]: of the dash and the
     * seats. On a [low] card these two part: the keys stay a finger wide, and the dash with its knobs and both seat keys
     * shrinks into what is left between them; [scrolls]: not even that fits.
     */
    data class Fit(val scale: Float, val stage: Float, val low: Boolean, val scrolls: Boolean) {
        val header: Float get() = if (low) HEADER_LOW else HEADER
        val footer: Float get() = if (low) FOOTER_LOW else FOOTER
    }

    fun fit(w: Float, h: Float): Fit {
        val s = scale(w, h)
        if (h / s >= H - 1f) return Fit(s, s, low = false, scrolls = false)
        val left = h - (HEADER_LOW + PILLS_LOW + FOOTER_LOW) * s
        val stage = minOf(s, left / STAGE_H)
        return Fit(s, stage.coerceAtLeast(minOf(s, STAGE_LEAST)), low = true, scrolls = stage < STAGE_LEAST)
    }

    /** How wide (in the stage's own dp at [stage]) a key's touch has to be to take 48 dp: as wide as the key where that is more. */
    fun touch(key: Float, stage: Float): Float = maxOf(key, 48f / stage)

    // ---- header and footer: what the car hasn't got leaves no gap ----

    enum class Head(val label: String) {
        POWER("Climate"), SYNC("SYNC"), AC("A/C"), AUTO("AUTO"), RECIRC("Recirculation"),
        FRONT("Windshield defrost"), REAR("Rear defrost")
    }
    const val HEADER_KEY = 150f

    /** How far right of its word's middle a key's line stands (only SYNC's is off). */
    fun lineOff(key: Head): Float = if (key == Head.SYNC) 3.75f else 0f

    /** The two defrosters stay together, with the same signs as on the strip. */
    fun header(o: StockClimate.Offers): List<Pair<Head, Float>> {
        val keys = Head.entries.filter { (it != Head.POWER || o.power) && (it != Head.SYNC || o.sync) }
        return keys.mapIndexed { i, k -> k to (i + .5f) * W / keys.size }
    }

    enum class Foot { REAR_LEFT, MAX_AC, WARM, DOG, LOCK, MORE, REAR_RIGHT }

    /** Keep the seat controls at the ends even if only one of them is available. */
    fun footer(rearLeft: Boolean, lock: Boolean, rearRight: Boolean): List<Pair<Foot, Float>> = buildList {
        val edge = if (rearLeft || rearRight) W / 7f else 0f
        if (rearLeft) add(Foot.REAR_LEFT to edge / 2)
        val middle = listOfNotNull(Foot.MAX_AC, Foot.WARM, Foot.DOG, Foot.LOCK.takeIf { lock }, Foot.MORE)
        val step = (W - 2 * edge) / middle.size
        middle.forEachIndexed { i, key -> add(key to edge + step * (i + .5f)) }
        if (rearRight) add(Foot.REAR_RIGHT to W - edge / 2)
    }

    // ---- air direction ----

    /** The pill's four choices, left to right, as the car's own codes: feet, face, face and feet, feet and windshield. */
    val PILL = listOf(3, 1, 2, 4)

    /** The lit tab: the last one while the front defrost is on; none for the windshield alone, no air or no reading. */
    fun pill(airflow: Int?, frontDefrost: Boolean?): Int? =
        if (frontDefrost == true) PILL.lastIndex else PILL.indexOf(airflow ?: -1).takeIf { it >= 0 }

    /** Where air comes out, as the page shows it: rings on the four knobs, clouds at the feet, a cloud on the windshield. */
    data class Air(val vents: Boolean, val feet: Boolean, val window: Boolean) {
        val any: Boolean get() = vents || feet || window
    }

    private val NONE = Air(false, false, false)

    /** Where air goes in [airflow] (1..5, the car's codes). The front defrost puts it all on the windshield. */
    fun outlets(airflow: Int?, frontDefrost: Boolean?): Air = when {
        frontDefrost == true -> Air(false, false, true)
        airflow == 1 -> Air(true, false, false)
        airflow == 2 -> Air(true, true, false)
        airflow == 3 -> Air(false, true, false)
        airflow == 4 -> Air(false, true, true)
        airflow == 5 -> Air(false, false, true)
        else -> NONE
    }

    /** What glows: the outlets in use, and nothing at all while the climate is [off] (StockClimate.off) or its fan reads off. */
    fun glow(off: Boolean, fan: Int?, airflow: Int?, frontDefrost: Boolean?): Air =
        if (off || fan == 0) NONE else outlets(airflow, frontDefrost)

    /** The knobs belong to the dash vents: shown while air goes there and the climate isn't [off]. */
    fun knobs(off: Boolean, airflow: Int?, frontDefrost: Boolean?): Boolean = !off && outlets(airflow, frontDefrost).vents

    /** First-use text for the controls offered on Home and the strip. */
    fun news(o: StockClimate.Offers, confirmed: (ClimateControl.StockControl) -> Boolean = { it.confirmed }): String? = news(newNames(o, confirmed))

    fun news(names: List<String>): String? =
        if (names.isEmpty()) null else OwnerPreview.NEW + ": " + if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()

    /** Pure: their names, as on the page. */
    fun newNames(o: StockClimate.Offers, confirmed: (ClimateControl.StockControl) -> Boolean = { it.confirmed }): List<String> {
        fun new(vararg c: ClimateControl.StockControl) = c.any { !confirmed(it) }
        return listOfNotNull(
            "Power".takeIf { o.power && new(ClimateControl.StockControl.POWER) }, "SYNC".takeIf { o.sync && new(ClimateControl.StockControl.SYNC) },
            "Rear".takeIf { o.rearLock && new(ClimateControl.StockControl.REAR_LOCK) },
            "the rear seats".takeIf { (o.rearLeft || o.rearRight) && new(ClimateControl.StockControl.REAR_LEFT_SEAT, ClimateControl.StockControl.REAR_RIGHT_SEAT) })
    }

    /** The glow moves only with a fan that reads as running and Motion effects on; else it is lit and at rest. */
    fun moves(motion: Boolean, air: Air, fan: Int?): Boolean = motion && air.any && (fan ?: 0) > 0

    /** The air direction for the windshield alone, which the stock pill has no key for. */
    const val WINDSHIELD_ONLY = 5

    /** Whether all air goes to the windshield by that direction (the front defrost is another thing); null: not read. */
    fun windshieldOnly(airflow: Int?, frontDefrost: Boolean?): Boolean? = airflow?.let { it == WINDSHIELD_ONLY && frontDefrost != true }

    /** What a press on its switch sends, from the state it shows: off goes back to the nearest direction the stock page has. */
    fun windshieldPress(on: Boolean?): Int = if (on == true) 4 else WINDSHIELD_ONLY

    /** The windshield's cloud has one colour: the left side's temperature, as the stock page sets it, else the other's. */
    fun windowTemp(left: Double?, right: Double?): Double? = left ?: right

    // ---- seats ----

    /**
     * Use the observed front seat level when available. Fall back to the last command for missing readings.
     * An unverified sensor stuck at off must still let taps cycle down through the levels.
     */
    fun seat(r: StockClimate.Readings, driver: Boolean, sent: Map<Boolean, Int>, readingFirst: Boolean = ClimateControl.FRONT_SEAT_READING_CONFIRMED): Int? {
        val read = if (driver) r.driverSeat else r.passengerSeat
        return if (readingFirst) read ?: sent[driver] else sent[driver] ?: read
    }

    /** A rear seat's level, by the same rule as [seat] and for the same reason: its reading was never seen to follow either. */
    fun rearSeat(r: StockClimate.Readings, left: Boolean, sent: Map<Boolean, Int>, readingFirst: Boolean = ClimateControl.REAR_SEATS_CONFIRMED): Int? {
        val read = if (left) r.rearLeftSeat else r.rearRightSeat
        return if (readingFirst) read ?: sent[left] else sent[left] ?: read
    }

    /** A rear seat's next level for a tap: off, 3, 2, 1, off, as every seat's (ClimatePages.seatNext); null, not read: it sends nothing then. */
    fun seatNext(level: Int?): Int? = level?.let { ClimatePages.seatNext(it) }

    // ---- vents ----

    /** A vent's field and its knob, dp; the knob's middle travels the rest of the field each way. */
    const val FIELD_W = 255f
    const val FIELD_H = 312f
    const val KNOB = 100f
    const val TRAVEL_X = (FIELD_W - KNOB) / 2
    const val TRAVEL_Y = (FIELD_H - KNOB) / 2
    /** Less movement than this is a tap. */
    const val TAP_DP = 8f
    /** How long a knob (or a seat's level) stays as it was just sent before it shows what the car says again. */
    const val HOLD_MS = 3_000L

    /** The fields' middles, left to right as seen from the seats (the same in a right-hand-drive car). */
    val VENT_X = mapOf(StockClimate.Vent.LEFT to 193f, StockClimate.Vent.MID_LEFT to 448f, StockClimate.Vent.MID_RIGHT to 703f,
        StockClimate.Vent.RIGHT to 958f)

    /** A knob's place from the middle of its field (any unit) as the percent sent: -100 left or top, 100 right or bottom. */
    fun percent(place: Float, travel: Float): Int =
        if (travel <= 0f || place.isNaN()) 0 else (place / travel * 100f).roundToInt().coerceIn(-100, 100)

    fun place(percent: Int, travel: Float): Float = percent.coerceIn(-100, 100) / 100f * travel

    /** What a vent's reading means for its knob. */
    sealed interface Knob {
        data class At(val x: Int, val y: Int) : Knob
        data object Closed : Knob
        /** Not read, or only half of it. */
        data object Unknown : Knob
    }

    fun knob(at: StockClimate.VentAt?): Knob = when {
        at == null -> Knob.Unknown
        at.closed == true -> Knob.Closed
        at.x != null && at.y != null -> Knob.At(at.x, at.y)
        else -> Knob.Unknown
    }

    /** What a tap on the knob does: closes the vent, or opens a closed one where it last stood ([last], else the middle). */
    fun tapped(knob: Knob, last: Knob.At?): Knob = if (knob == Knob.Closed) last ?: Knob.At(0, 0) else Knob.Closed

    /**
     * One touch on a knob, from the finger down (at [x], [y] from the field's middle, in pixels) to the finger up. While it
     * moves only the place changes; what it means for the car is known, and asked, when the finger has lifted.
     */
    class Touch(var x: Float, var y: Float, private val travelX: Float, private val travelY: Float, private val slop: Float) {
        private val fromX = x
        private val fromY = y
        /** It went further than a tap does; coming back to the start doesn't make it one again. */
        var dragged = false
            private set

        /** The finger is [dx], [dy] from where it went down. */
        fun move(dx: Float, dy: Float) {
            if (hypot(dx, dy) >= slop) dragged = true
            if (!dragged) return
            x = (fromX + dx).coerceIn(-travelX, travelX)
            y = (fromY + dy).coerceIn(-travelY, travelY)
        }

        /** What the lifted finger asks for: the place it dragged the knob to, else what a tap does. */
        fun lifted(knob: Knob, last: Knob.At?): Knob = if (dragged) Knob.At(percent(x, travelX), percent(y, travelY)) else tapped(knob, last)
    }

    /** One step of the spoken controls: 20 percent from where it stands, from the middle when that isn't known. */
    fun nudge(knob: Knob, dx: Int, dy: Int): Knob.At {
        val at = knob as? Knob.At ?: Knob.At(0, 0)
        return Knob.At((at.x + 20 * dx).coerceIn(-100, 100), (at.y + 20 * dy).coerceIn(-100, 100))
    }

    /** Where a vent points, in words for TalkBack. */
    fun words(knob: Knob): String = when (knob) {
        Knob.Closed -> "closed"
        Knob.Unknown -> "position not known"
        is Knob.At -> listOfNotNull(
            when { knob.y < -10 -> "${-knob.y} percent up"; knob.y > 10 -> "${knob.y} percent down"; else -> null },
            when { knob.x < -10 -> "${-knob.x} percent left"; knob.x > 10 -> "${knob.x} percent right"; else -> null },
        ).joinToString(", ").ifEmpty { "straight ahead" }
    }

    /**
     * Where one vent's knob stands on the page: where the finger left it, exactly, for as long as the car agrees. The car
     * tells a vent's place only in steps of 20 percent, and halfway places while its motor runs. Shown as read, a knob
     * jumped back after a drag, and the others twitched at every tap. [now]: time since boot.
     */
    internal data class VentDisplay(val knob: Knob, val remembered: Boolean = false) {
        val description get() = (if (remembered) "Last setting, " else "") + words(knob)
    }

    class VentPlace {
        private var shown: Knob = Knob.Unknown
        private var before: Knob = Knob.Unknown
        private var beforeOpen: Knob.At? = null
        private var sentAt = NEVER
        /** Where it last stood open: a closed vent opens there again. */
        @get:Synchronized var lastOpen: Knob.At? = null
            private set

        /** [k] was just sent. */
        @Synchronized fun sent(k: Knob, now: Long) { before = shown; beforeOpen = lastOpen; sentAt = now; show(k) }

        /** The car didn't take [k] after all; a newer one that is on its way stays. */
        @Synchronized fun refused(k: Knob) { if (shown == k && sentAt != NEVER) { sentAt = NEVER; lastOpen = beforeOpen; show(before) } }

        /** The remembered position is only a visual fallback. Live feedback takes priority after the motor settles. */
        @Synchronized internal fun display(at: StockClimate.VentAt?, entry: VentMemory.Entry, now: Long): VentDisplay {
            val read = knob(at)
            if (now - sentAt in 0 until SETTLE_MS) return VentDisplay(shown)
            val saved = entry.saved ?: return VentDisplay(shown(read, now))
            val open = if (saved.x != null && saved.y != null) Knob.At(saved.x, saved.y) else null
            if (open != null) lastOpen = open
            val moving = entry.sentAt?.let { now - it in 0 until SETTLE_MS } == true
            if (!moving && read != Knob.Unknown) return VentDisplay(shown(read, now))
            val fallback = when {
                saved.closed && (moving || at?.closed != false) -> Knob.Closed
                open == null -> Knob.Unknown
                moving -> open
                else -> Knob.At(at?.x ?: open.x, at?.y ?: open.y)
            }
            show(fallback)
            return VentDisplay(fallback, remembered = !moving && fallback != Knob.Unknown)
        }

        /** What to show now that the car says [read]. */
        @Synchronized fun shown(read: Knob, now: Long): Knob {
            val moving = now - sentAt in 0 until SETTLE_MS
            // not read: only what was sent a moment ago is known
            if (read == Knob.Unknown) return if (moving) shown else read
            if (!moving && !same(shown, read)) show(read)
            return shown
        }

        private fun show(k: Knob) { shown = k; if (k is Knob.At) lastOpen = k }
    }
    private const val NEVER = Long.MIN_VALUE / 2
    /** A vent's motor has arrived, and its place was read again after that ([StockClimateReader] reads the vents every 4 s). */
    const val SETTLE_MS = VentMemory.SETTLE_MS

    /** Whether the car means the same place, a step more or less: what lies between two steps may be told as either. */
    fun same(a: Knob, b: Knob): Boolean = if (a is Knob.At && b is Knob.At) near(a.x, b.x) && near(a.y, b.y) else a == b
    private fun near(a: Int, b: Int) = abs(ClimateControl.ventCode(a) - ClimateControl.ventCode(b)) <= 1

    // ---- the rings between a vent and its knob ----

    /** One lap of a ring from the vent to the knob, and of the clouds' breath. */
    const val RING_MS = 1_800L
    const val BREATH_MS = 3_000L

    /** At rest: two rings on the way, (the third is behind the knob). */
    val RINGS_AT_REST = floatArrayOf(.155f, .58f)

    /** The way ring [i] (0..2) has gone after [ms]: a third of a lap apart. */
    fun ringAt(i: Int, ms: Long): Float = ((ms % RING_MS) / RING_MS.toFloat() + i / 3f) % 1f

    /** A ring's radius in dp on its way ([at] 0..1): it opens as it comes nearer. */
    fun ringRadius(at: Float): Float = 19.5f + 22f * at

    /** A ring fades in as it leaves the vent, and out behind the knob. */
    fun ringAlpha(at: Float): Float = when {
        at < .1f -> at / .1f
        at > .6f -> ((.88f - at) / .28f).coerceAtLeast(0f)
        else -> 1f
    }

    /** The clouds' strength after [ms] (1 at rest and at the start of every breath). */
    fun breath(ms: Long): Float = if (ms < 0) 1f else .84f + .16f * cos(2 * PI * (ms % BREATH_MS) / BREATH_MS).toFloat()

    // ---- "More" ----

    /** What Driftwood adds to the page, one tap deeper. */
    enum class More { WARM, CLEAR, MAX_AC, FRONT_DEFROST, REAR_DEFROST, AUTO_SEATS, VENTS, DOG, CAMPING, DRIVERS, FAN, TEMP_LEFT, TEMP_RIGHT, WINDSHIELD }

    /**
     * The options in reading order, two abreast (ui/StockMore.kt): the programs and the defrosts first, then temperature and fan
     * (they are on the climate display already). Both temperatures stand side by side, as the seats do. [icc]: with what
     * only the Ocean's own head unit has.
     */
    fun more(icc: Boolean): List<More> {
        val first = buildList {
            add(More.WARM); add(More.CLEAR)
            add(More.MAX_AC); add(More.FRONT_DEFROST); add(More.REAR_DEFROST)
            if (icc) add(More.AUTO_SEATS)
            add(More.VENTS)
            add(More.DOG)
            if (icc) add(More.CAMPING)
            add(More.DRIVERS)
        }
        val temps = listOf(More.TEMP_LEFT, More.TEMP_RIGHT)
        return if (first.size % 2 == 1) first + More.FAN + temps + More.WINDSHIELD else first + temps + More.FAN + More.WINDSHIELD
    }
}

/** Home and the lower strip share their first-use record. The climate page only reports operational issues. */
internal object StockClimateNews {
    private const val KEY = "climateNewsSaid"

    /** What the strip has of them. */
    fun keys(o: StockClimate.Offers) = StockClimate.Offers(o.power, o.sync, rearLeft = false, rearRight = false, rearLock = false)
    /** And what Home has. */
    fun seats(o: StockClimate.Offers) = StockClimate.Offers(power = false, sync = false, rearLeft = o.rearLeft, rearRight = o.rearRight, rearLock = false)

    /** The words for those of [o] that weren't named yet, and they count as named from now on; null: all of them were. */
    fun take(context: android.content.Context, o: StockClimate.Offers): String? = runCatching {
        val p = context.applicationContext.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
        val said = p.getStringSet(KEY, null).orEmpty().toSet()
        val new = StockClimateLogic.newNames(o) - said
        if (new.isNotEmpty()) p.edit().putStringSet(KEY, said + new).apply()
        StockClimateLogic.news(new)
    }.getOrNull()
}

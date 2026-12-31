package org.oceanlive.nova.media

import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.icc.VhalBridge.WriteRules
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Pure: the car's own sound settings (SoundRulesTest): the equalizer's tones and presets, where the sound plays, and surround.
 * Levels and places are the plain numbers the car takes, -10 to 10. [CarSound] sends them.
 */
object SoundRules {
    /** Whether it was heard in a car (docs/vhal-confirmed.md); until then the page says that it is new. */
    const val CONFIRMED = false
    val LEVELS = -10..10

    /**
     * The equalizer's sliders, from the deepest to the highest. [band]: its number in the car's equalizer; the outer two have
     * none, they are car signals ([signal]) and only where the car's amplifier has them ([five]).
     */
    enum class Tone(val label: String, val band: Int?, val signal: String? = null) {
        SUB("Deep bass", null, WriteRules.SUB_BASS_SET), BASS("Bass", 0), MID("Mid", 1), TREBLE("Treble", 2), HIGH("High treble", null, WriteRules.HIGH_TREBLE_SET);
        val outer: Boolean get() = signal != null
    }
    /** The sliders a car has: all [five], or the middle three. */
    fun sliders(five: Boolean): List<Tone> = Tone.entries.filter { five || !it.outer }

    /** Pure: what stands under Surround. The biggest sound system ([els]) is ELS STUDIO 3D, whose surround has a name of its own, as in the car's own settings. */
    fun surroundLine(els: Boolean): String = if (els) "ELS STUDIO 3D with DJX 3D Surround. In Park only" else "Sound from all around you. In Park only"

    /** Whether the car says it has the biggest of its three sound systems: 0, 1 or 2 is its size. Anything else says nothing. */
    fun biggest(size: String?): Boolean? = when (size?.trim()) { "2" -> true; "0", "1" -> false; else -> null }

    /**
     * Whether the car has all five tones: its amplifier reads a number for both outer ones ([low], [high]; null: none came). That
     * decides, whatever size the car says. Only a car that says it has the biggest sound system ([biggest]) is believed with
     * numbers that can't be levels too, and with 0 for both, which may just as well be readings nobody ever filled.
     */
    fun five(low: Int?, high: Int?, biggest: Boolean?): Boolean = when {
        low == null || high == null -> false
        biggest == true -> low >= 0 && high >= 0
        else -> low in OUTER_READS && high in OUTER_READS && (low != 0 || high != 0)
    }
    private val OUTER_READS = 0..20

    /** The levels. The outer two are null until the driver sets them: the car keeps what it has there, and nothing of them goes out. */
    data class Tones(val sub: Int? = null, val bass: Int = 0, val mid: Int = 0, val treble: Int = 0, val high: Int? = null) {
        fun level(t: Tone): Int? = when (t) { Tone.SUB -> sub; Tone.BASS -> bass; Tone.MID -> mid; Tone.TREBLE -> treble; Tone.HIGH -> high }
        fun with(t: Tone, level: Int): Tones = when (t) { Tone.SUB -> copy(sub = level); Tone.BASS -> copy(bass = level); Tone.MID -> copy(mid = level); Tone.TREBLE -> copy(treble = level); Tone.HIGH -> copy(high = level) }
        /** Without the outer two, where the car hasn't got them. */
        fun on(five: Boolean): Tones = if (five) this else copy(sub = null, high = null)
        /** With 0 for those of the [outer] two that aren't set. */
        fun filled(outer: Collection<Tone> = OUTER): Tones = copy(sub = sub ?: if (Tone.SUB in outer) 0 else null, high = high ?: if (Tone.HIGH in outer) 0 else null)
        /** All that is set at 0: one that isn't stays as the car has it, as nobody could bring that back. */
        fun flat(): Tones = Tones(sub?.let { 0 }, 0, 0, 0, high?.let { 0 })
    }
    val OUTER: List<Tone> = Tone.entries.filter { it.outer }

    /** Where it plays. [side]: towards the driver (-10) or the passenger (10); [front]: front is 10, back is -10; 0, 0 is the middle. */
    data class Place(val side: Int = 0, val front: Int = 0)

    /** The places one tap away. */
    enum class Area(val label: String, val place: Place) {
        ALL("Everyone", Place()), DRIVER("Driver", Place(-10, 10)), PASSENGER("Passenger", Place(10, 10)), FRONT("Front", Place(0, 10)), BACK("Back", Place(0, -10));
        companion object {
            /** The one [p] is; null: somewhere else. */
            fun of(p: Place): Area? = entries.firstOrNull { it.place == p }
            fun nearest(p: Place): Area = entries.minBy { val x = it.place.side - p.side; val y = it.place.front - p.front; x * x + y * y }
        }
    }

    /** What one tap sets the sliders to. */
    enum class Preset(val label: String, val line: String, val tones: Tones) {
        FLAT("Flat", "As the music was made", Tones(0, 0, 0, 0, 0)),
        BASS("Bass boost", "More of the deep tones", Tones(4, 6, 0, 0, 0)),
        VOICES("Voices", "For podcasts and talk", Tones(-6, -4, 4, 2, 0)),
        BRIGHT("Bright", "Clear, high tones", Tones(0, 0, 1, 5, 4)),
        NIGHT("Night", "Less bass, for quiet", Tones(-8, -6, 0, -2, -2));
        companion object {
            /** The one [t] is; null: the driver's own, or not all of it is set yet. */
            fun of(t: Tones, five: Boolean): Preset? = entries.firstOrNull { it.tones.on(five) == t.on(five) }
        }
    }
    /** The driver's own last setting, beside the presets once there is one. */
    const val MINE = "Mine"
    const val MINE_LINE = "As you set it yourself"
    const val UNSET_LINE = "Where it says –, the car keeps its own"

    /** [surround]: null until the driver chooses: then the car keeps its own. [mine]: the tones the driver set by hand last; null: none yet. */
    data class Settings(val tones: Tones = Tones(), val place: Place = Place(), val surround: Boolean? = null, val mine: Tones? = null) {
        /** Every tone at 0 and the place in the middle. Surround stays, and so does [mine]: what was set by hand is one tap away after a Reset too. */
        fun reset(five: Boolean): Settings = copy(tones = Preset.FLAT.tones.on(five), place = Place())
    }

    /** The choices on the page, and which of them is lit (null: none, while the first slider is being moved). */
    fun choices(s: Settings): List<String> = Preset.entries.map { it.label } + listOfNotNull(MINE.takeIf { s.mine != null })
    fun chosen(s: Settings, five: Boolean): Int? = Preset.of(s.tones, five)?.ordinal ?: Preset.entries.size.takeIf { s.mine?.on(five) == s.tones.on(five) }
    /** What a tap on one of [choices] makes of [s]: every tone is set then. Mine is what plays from now on, with what it didn't have yet. */
    fun choose(s: Settings, choice: Int, five: Boolean): Settings {
        val preset = Preset.entries.getOrNull(choice)
        val tones = (preset?.tones ?: (s.mine ?: s.tones).filled()).on(five)
        return s.copy(tones = tones, mine = if (preset == null && five) tones else s.mine)
    }
    /** What plays, in a few words. As long as an outer tone isn't set, what its sign means: that slider says nothing about the car. */
    fun line(s: Settings, five: Boolean): String = Preset.of(s.tones, five)?.line ?: if (five && OUTER.any { s.tones.level(it) == null }) UNSET_LINE else MINE_LINE

    /** [now] as it is kept after [before]: tones set anew that are no preset are the driver's own from now on. */
    fun keep(before: Settings, now: Settings, five: Boolean): Settings =
        now.copy(mine = if (now.tones == before.tones || Preset.of(now.tones, five) != null) before.mine else now.tones)

    fun shown(level: Int?): String = if (level == null) "–" else if (level > 0) "+$level" else if (level < 0) "−${-level}" else "0"

    // ---- a finger on a slider, or on the drawing of the car ----

    /** A slider's length in parts: one for each level, and four for 0, which is easy to hit that way. */
    private const val PARTS = 24f
    private const val ZERO = 2f
    /** The level a finger means [at] of the way down: 0 is the top (10), 1 the bottom (-10). */
    fun levelAt(at: Float): Int {
        val up = (.5f - at.coerceIn(0f, 1f)) * PARTS
        return if (abs(up) <= ZERO) 0 else (ceil(abs(up) - ZERO).toInt() * if (up < 0) -1 else 1).coerceIn(LEVELS)
    }
    /** How far down a level stands: the middle of its part. */
    fun wayDown(level: Int): Float = .5f - (if (level > 0) level + ZERO - .5f else if (level < 0) level - ZERO + .5f else 0f) / PARTS

    /** The place a finger means, [x] of the way from the left to the right and [y] from the front to the back. [rhd]: the driver sits on the right. */
    fun placeAt(x: Float, y: Float, rhd: Boolean): Place = Place(levelAt(x) * if (rhd) 1 else -1, levelAt(y))
    /** The other way round: how far to the right a place is drawn, and how far down. */
    fun across(p: Place, rhd: Boolean): Float = wayDown(balance(p, rhd) * -1)
    fun down(p: Place): Float = wayDown(p.front)

    /** In words, for who can't see the drawing. */
    fun words(p: Place): String = Area.of(p)?.label ?: listOfNotNull(
        if (p.front > 0) "to the front" else if (p.front < 0) "to the back" else null,
        if (p.side < 0) "to the driver's side" else if (p.side > 0) "to the passenger's side" else null).joinToString(", ").replaceFirstChar { it.uppercaseChar() }

    /** While a finger drags, at most one change goes out in this time. */
    const val EVERY_MS = 250L
    /** How long the next one waits, after one at [last] (null: none yet). */
    fun wait(last: Long?, now: Long): Long = if (last == null) 0L else (last + EVERY_MS - now).coerceIn(0L, EVERY_MS)

    // ---- what goes out ----

    /** Left is -10, right 10; the driver sits on the right in a right-hand drive car. */
    fun balance(p: Place, rhd: Boolean): Int = if (rhd) -p.side else p.side

    /** What the car itself says it takes; null: it didn't say. */
    data class Takes(val tones: IntRange? = null, val sides: IntRange? = null, val ends: IntRange? = null)
    /** [level] inside what is known to be taken, and inside [car]'s own word on it; one that can't be a range round 0 counts for nothing. */
    fun within(level: Int, car: IntRange?): Int = level.coerceIn(LEVELS).let { if (car != null && car.first < 0 && car.last > 0) it.coerceIn(car) else it }

    sealed interface Send
    data class Level(val band: Int, val level: Int) : Send
    data class Balance(val value: Int) : Send
    data class Fade(val value: Int) : Send

    /** What goes to the car's sound library, from [was] (null: nothing yet, so all of it) to [now]. The outer tones and surround go their own way ([CarSound]). */
    fun plan(was: Settings?, now: Settings, rhd: Boolean, takes: Takes = Takes()): List<Send> = buildList {
        for (t in Tone.entries) if (t.band != null && (was == null || was.tones.level(t) != now.tones.level(t))) add(Level(t.band, within(now.tones.level(t) ?: 0, takes.tones)))
        if (was == null || balance(was.place, rhd) != balance(now.place, rhd)) add(Balance(within(balance(now.place, rhd), takes.sides)))
        if (was == null || was.place.front != now.place.front) add(Fade(within(now.place.front, takes.ends)))
    }

    /** The outer tones that are set and aren't as in [now] yet, by what went out last for each ([was]; one that isn't there: not known). */
    fun outer(was: Map<Tone, Int>, now: Tones): List<Tone> = OUTER.filter { t -> now.level(t).let { it != null && it != was[t] } }

    /** Why nothing is sent now, in words; null: it goes out. Fisker's launcher sets the sound itself, and both would fight. */
    fun why(launcher: FiskerLauncher.State?, demo: Boolean): String? = when {
        demo -> "Not in Demo: there is no real car"
        launcher == null -> "Still looking for Fisker's launcher. Try again"
        launcher == FiskerLauncher.State.INSTALLED -> LAUNCHER
        else -> null
    }
    const val LAUNCHER = "Fisker's launcher sets the sound itself. Hide it first"

    // ---- what the amplifier shows of it ----

    /** What the amplifier read for the [tones], for the [side] and for front and back ([ends]); what isn't there wasn't read. */
    data class Heard(val tones: Map<Tone, Int>, val side: Int?, val ends: Int?)

    /**
     * Whether the amplifier shows nothing of the change from [before] to [after]: it read numbers for what changed, and not one of
     * them moved from [was] to [now]. Their scale isn't known, so more than that can't be told; and what it says nothing about
     * isn't held against it.
     */
    fun unmoved(before: Settings, after: Settings, was: Heard, now: Heard): Boolean {
        val read = Tone.entries.filter { t -> after.tones.level(t) != null && before.tones.level(t) != after.tones.level(t) }.map { was.tones[it] to now.tones[it] } +
            listOfNotNull((was.side to now.side).takeIf { before.place.side != after.place.side }, (was.ends to now.ends).takeIf { before.place.front != after.place.front })
        val both = read.filter { it.first != null && it.second != null }
        return both.isNotEmpty() && both.all { it.first == it.second }
    }
    const val UNMOVED = "The car shows no change. Listen whether you hear one"
    /** What becomes of surround that was set to [want], by what the amplifier [reads] then; null: it is so. */
    fun surroundKept(want: Boolean, reads: Boolean?): String? = when (reads) {
        want -> null
        null -> "The car doesn't say whether surround is ${if (want) "on" else "off"} now"
        else -> "The car kept surround ${if (reads) "on" else "off"}"
    }

    // ---- kept ----

    /**
     * The first five are as Driftwood kept them when it only had three tones and five places, so that such a version still reads
     * them; then the outer tones (empty: not set), the exact place, and the driver's own tones if there are any.
     */
    fun encode(s: Settings): String = listOf(s.tones.bass, s.tones.mid, s.tones.treble, Area.nearest(s.place).name, s.surround ?: "", s.tones.sub ?: "", s.tones.high ?: "", s.place.side, s.place.front).plus(
        s.mine?.let { m -> Tone.entries.map { m.level(it) ?: "" } }.orEmpty()).joinToString(",")

    /** Null: nothing was ever chosen (or it can't be read): then nothing is sent at the start either. */
    fun decode(text: String?): Settings? = runCatching {
        val p = text!!.split(',')
        fun level(i: Int) = p[i].toInt().also { require(it in LEVELS) }
        val area = Area.valueOf(p[3])
        val old = p.size < 9
        fun outer(i: Int) = if (p[i].isEmpty()) null else level(i)
        // the outer tones weren't there yet: not set, so nothing of them goes out by itself
        val tones = Tones(bass = level(0), mid = level(1), treble = level(2), sub = if (old) null else outer(5), high = if (old) null else outer(6))
        // what was set with minus and plus is the driver's own too
        val mine = if (old) tones.takeIf { Preset.of(it, five = false) == null } else if (p.size < 14) null else Tones(outer(9), level(10), level(11), level(12), outer(13))
        Settings(tones, if (old) area.place else Place(level(7), level(8)), p[4].toBooleanStrictOrNull(), mine)
    }.getOrNull()
}

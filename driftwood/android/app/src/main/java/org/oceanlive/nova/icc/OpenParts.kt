package org.oceanlive.nova.icc

import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.ui.Lang

/**
 * What is open on the car, in plain words: the doors, the trunk, the windows, the rear window and the roof, from the car's
 * own readings (OpenPartsTest). Nothing is read here: icc/OpenWatch.kt does that, ui/OpenCar.kt draws it.
 *
 * What a value means was seen on a car for the front left window and the two small ones only. Each other part counts once
 * this car has said both, closed and open ([Seen]): a signal that never changes says nothing. Until then it isn't lit, isn't
 * told, and stands on Car data as it always did. The rear window doesn't count at all until somebody has seen which end of
 * its scale is closed ([Part.guess]). Nothing here ever takes a part that wasn't read for closed.
 */
object OpenParts {
    /** Whether the doors and windows were compared with the car (docs/vhal-confirmed.md): by its owner, 2027-01-01. Until then the pages said so. */
    const val CONFIRMED = true
    /** The same for which tire the car means by its warning: not yet, so that still says so (OwnerPreview.tellsGuess). */
    const val WHEELS_CONFIRMED = false

    enum class Kind { DOOR, TRUNK, WINDOW, REAR_WINDOW, ROOF }

    /** [settled]: both ends of its scale were seen on a car already. [status]: the car's own word beside it, 0 closed, 1 open. */
    enum class Part(val label: String, val prop: String, val kind: Kind, val settled: Boolean = false, val status: String? = null) {
        DRIVER_DOOR("driver door", "FISKER_BUS1_BCM_DRFRNTDOORSTS", Kind.DOOR),
        PASSENGER_DOOR("passenger door", "FISKER_BUS1_BCM_PASFRNTDOORSTS", Kind.DOOR),
        REAR_LEFT_DOOR("rear left door", "FISKER_BUS1_BCM_LEREDOORSTS", Kind.DOOR),
        REAR_RIGHT_DOOR("rear right door", "FISKER_BUS1_BCM_RIREDOORSTS", Kind.DOOR),
        TRUNK("trunk", "FISKER_BUS1_PLGM_TRSTS", Kind.TRUNK),
        FRONT_LEFT("front left window", "FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO", Kind.WINDOW, settled = true),
        FRONT_RIGHT("front right window", "FISKER_BUS2_BCM_AP_FL_RIFRNTWINPOSNINFO", Kind.WINDOW),
        REAR_LEFT("rear left window", "FISKER_BUS2_BCM_AP_FL_LEREWINPOSNINFO", Kind.WINDOW),
        REAR_RIGHT("rear right window", "FISKER_BUS2_BCM_AP_FL_RIREWINPOSNINFO", Kind.WINDOW),
        /** The two small ones behind the rear doors, which the Ocean's drivers call the doggy windows. Cars disagree on their scale ([Scale]). */
        SMALL_LEFT("left doggy window", "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO", Kind.WINDOW, settled = true, status = "FISKER_BUS2_BCM_AP_TL_LEREWINSTS"),
        SMALL_RIGHT("right doggy window", "FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO", Kind.WINDOW, settled = true, status = "FISKER_BUS2_BCM_AP_TL_RIREWINSTS"),
        /** The glass of the tailgate: on a car whose doggy windows have [Scale.ZERO] it is 0 closed too (2027-01-01). On the others nobody has looked. */
        REAR_WINDOW("rear window", "FISKER_BUS2_BCM_AP_RW_WINPOSNINFO", Kind.REAR_WINDOW),
        /** In percent, 0 closed and 100 all the way back: seen on a car on its bus as the roof opened. */
        ROOF("roof", "FISKER_BUS1_BCM_SUNROOFPOSNINFO", Kind.ROOF);

        /**
         * Which end of its scale is closed is a guess: having seen both doesn't tell which is which, so it is never open and never
         * closed here, but on a car whose other small windows say which scale it has ([Seen.both]).
         */
        val guess: Boolean get() = kind == Kind.REAR_WINDOW
    }

    private val DOGGY = setOf(Part.SMALL_LEFT, Part.SMALL_RIGHT)
    val NAMES: List<String> = Part.entries.map { it.prop } + Part.entries.mapNotNull { it.status }

    /** Down at 96.5, up at 0; the rear window is taken to be the other way round, up at 127.5. */
    private const val DOWN = 96.5
    private const val SMALL_UP = 127.5
    /** Less than this much open, in percent, is closed: a window's rest isn't quite its end. */
    private const val SHUT = .5

    /** Pure: what the car says of [p], from its [answer] to each name: the value alone, or with the status behind it ("92.5/1"). */
    fun raw(p: Part, answer: (String) -> String?): String? {
        val v = answer(p.prop) ?: return null
        val s = p.status?.let(answer) ?: return v
        return "$v/$s"
    }

    /**
     * The two scales a doggy window was seen with: [ZERO] reads 0 closed and 92.5 all the way down, [HIGH] 127.5 closed and 0 all the
     * way down. Which one a car has, it says itself whenever the window is closed: the status is 0 then, and the position at that end.
     */
    enum class Scale { ZERO, HIGH }
    internal const val ZERO_DOWN = 92.5
    /** The tailgate's glass on a car with [Scale.ZERO]: 0 closed, 98 all the way open (2027-01-01). */
    internal const val TAILGATE_DOWN = 98.0
    /** From here on it stands at the closed end of [Scale.HIGH]; [Scale.ZERO] never reads more than 100. */
    private const val HIGH_SHUT = SMALL_UP - SMALL_UP * SHUT / 100

    private class Doggy(val at: Double, val status: Int?)
    private fun doggy(raw: String?): Doggy? {
        val (v, s) = (raw ?: return null).split('/').let { it[0].trim().toDoubleOrNull() to it.getOrNull(1)?.trim()?.toDoubleOrNull() }
        if (v == null || !v.isFinite() || v < 0 || v > 130) return null
        return Doggy(v, when (s) { 0.0 -> 0; 1.0 -> 1; else -> null })
    }

    /**
     * Pure: the scale this reading shows, or null. [owners]: the car whose 127.5 was looked at with the window closed; whether its
     * status says 0 then hasn't been read yet, so there the position does.
     */
    fun scale(p: Part, raw: String?, owners: Boolean = OwnerPreview.untriedCommands): Scale? {
        val d = (if (p in DOGGY) doggy(raw) else null) ?: return null
        return when {
            d.at >= HIGH_SHUT && (d.status == 0 || owners) -> Scale.HIGH
            d.status == 0 && d.at / ZERO_DOWN * 100 < SHUT -> Scale.ZERO
            else -> null
        }
    }

    /** How far down in percent on [scale]; null: not on that scale, or the status says otherwise ([owners]: not looked at, see [scale]). */
    private fun percent(d: Doggy, scale: Scale, owners: Boolean): Double? {
        val pc = if (scale == Scale.HIGH) (SMALL_UP - d.at) / SMALL_UP * 100 else if (d.at > 100) return null else d.at / ZERO_DOWN * 100
        val byStatus = d.status?.let { it == 1 } ?: return pc.takeIf { owners && scale == Scale.HIGH }
        return pc.takeIf { (pc >= SHUT) == byStatus || (owners && scale == Scale.HIGH) }
    }

    /** Pure: how far a small window is open in percent, its position alone on [scale]; null: not on that scale. */
    fun glass(at: Double, scale: Scale, down: Double = ZERO_DOWN): Double? = if (scale == Scale.HIGH) (SMALL_UP - at) / SMALL_UP * 100 else if (at > 100) null else at / down * 100

    /** Pure: whether [raw] (the car's own value) says [p] is open; null: not read, or a value nobody knows. */
    fun isOpen(p: Part, raw: String?, scale: Scale? = scale(p, raw), owners: Boolean = OwnerPreview.untriedCommands): Boolean? {
        if (p in DOGGY) {
            val d = doggy(raw) ?: return null
            if (scale != null) return percent(d, scale, owners)?.let { it >= SHUT }
            // the scale isn't known yet: open is only what is open on both of them, and says so itself
            return if (d.status == 1 && d.at / ZERO_DOWN * 100 >= SHUT && d.at < HIGH_SHUT) true else null
        }
        val v = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (p == Part.REAR_WINDOW && scale == Scale.ZERO) return if (v < 0) null else glass(v, scale, TAILGATE_DOWN)?.let { it >= SHUT }
        return when (p.kind) {
            Kind.DOOR, Kind.TRUNK -> when (v) { 0.0 -> false; 1.0 -> true; else -> null }
            Kind.ROOF -> when { v == 0.0 -> false; v > 0 && v <= 100 -> true; else -> null }
            Kind.WINDOW, Kind.REAR_WINDOW -> percent(p, v)?.let { it >= SHUT }
        }
    }

    /** How far down the window [p] is, in percent; null: a value nobody knows. */
    private fun percent(p: Part, v: Double): Double? {
        val small = p == Part.REAR_WINDOW
        return if (v < 0 || v > (if (small) 130.0 else 100.0)) null else if (small) (SMALL_UP - v) / SMALL_UP * 100 else v / DOWN * 100
    }

    /** From this share on a window is all the way down: it rests a little before its end. */
    const val ALL_DOWN = .95f

    /** Pure: how far down the window [p] is, 0 up .. 1 down, or how far back the roof; null: neither, not read, or nobody knows its scale. */
    fun amount(p: Part, raw: String?, scale: Scale? = scale(p, raw), owners: Boolean = OwnerPreview.untriedCommands): Float? {
        if (p.kind != Kind.WINDOW && p.kind != Kind.ROOF) return null
        if (p in DOGGY) return doggy(raw)?.let { d -> scale?.let { percent(d, it, owners) } }?.let { (it / 100).toFloat().coerceIn(0f, 1f) }
        val v = raw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (p.kind == Kind.ROOF) return if (v in 0.0..100.0) (v / 100).toFloat() else null
        return percent(p, v)?.let { (it / 100).toFloat().coerceIn(0f, 1f) }
    }

    /** Which parts this car has been seen closed, and open; kept on the car (icc/OpenWatch.kt). */
    data class Seen(val closed: Set<Part> = emptySet(), val open: Set<Part> = emptySet(), val scales: Map<Part, Scale> = emptyMap(),
                    /** Doggy windows whose status was seen at 1 away from both closed ends: it works, so its 0 can be believed. */
                    val works: Set<Part> = emptySet()) {
        /**
         * The scale to read [raw] by; null: not known, or not to be trusted. 0 with a status of 0 is [Scale.ZERO] closed, but on a car
         * known as [Scale.HIGH] it may be a window that is all the way down beside a status nobody fills in: only one that works decides that.
         */
        fun scaleFor(p: Part, raw: String?): Scale? = if (p == Part.REAR_WINDOW) Scale.ZERO.takeIf { scales.isNotEmpty() && scales.values.all { s -> s == it } } else when (val now = scale(p, raw)) {
            null -> scales[p]
            Scale.ZERO -> now.takeIf { scales[p] != Scale.HIGH || p in works }
            Scale.HIGH -> now
        }
        /** Both of its values are known, and which is which, so what it says now counts. */
        fun both(p: Part): Boolean = if (p in DOGGY) p in scales else if (p == Part.REAR_WINDOW && scaleFor(p, null) != null) true else p.settled || !p.guess && p in closed && p in open

        /** With what the car says now; this very object when that is nothing new. */
        fun with(raw: (Part) -> String?): Seen {
            // the doggy windows' scale is the newest one the car showed: a value from before it was awake doesn't stay
            val s = scales + DOGGY.mapNotNull { p -> scaleFor(p, raw(p))?.let { p to it } }
            val w = works + DOGGY.filter { p -> doggy(raw(p))?.let { it.status == 1 && it.at < HIGH_SHUT && it.at / ZERO_DOWN * 100 >= SHUT } == true }
            val now = (Part.entries - DOGGY).associateWith { isOpen(it, raw(it)) }
            val c = closed + now.filterValues { it == false }.keys; val o = open + now.filterValues { it == true }.keys
            return if (c.size == closed.size && o.size == open.size && s == scales && w.size == works.size) this else Seen(c, o, s, w)
        }

        fun text(): String = closed.joinToString(",") { it.name } + ";" + open.joinToString(",") { it.name } +
            (if (scales.isEmpty() && works.isEmpty()) "" else ";" + scales.entries.joinToString(",") { "${it.key.name}=${it.value.name}" }) +
            if (works.isEmpty()) "" else ";" + works.joinToString(",") { it.name }

        companion object {
            fun of(text: String?): Seen {
                val (c, o) = (text ?: "").split(';').let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
                fun parts(s: String) = s.split(',').mapNotNull { n -> Part.entries.firstOrNull { it.name == n } }.toSet()
                val scales = (text ?: "").split(';').getOrElse(2) { "" }.split(',').mapNotNull { e ->
                    val p = DOGGY.firstOrNull { it.name == e.substringBefore('=') }; val s = Scale.entries.firstOrNull { it.name == e.substringAfter('=', "") }
                    if (p != null && s != null) p to s else null
                }.toMap()
                return Seen(parts(c) - DOGGY, parts(o) - DOGGY, scales, parts((text ?: "").split(';').getOrElse(3) { "" }).filter { it in DOGGY }.toSet())
            }
        }
    }

    /** The parts as they are now: [open] and [closed] ones that count, [maybe]: reads open, but was never seen closed. [read]: any answer at all. [amount]: how far down each open window is ([OpenParts.amount]). */
    data class Now(val open: List<Part> = emptyList(), val maybe: List<Part> = emptyList(), val closed: Set<Part> = emptySet(), val read: Boolean = false,
                   val amount: Map<Part, Float> = emptyMap(),
                   /** A doggy window's status says open, but nobody can tell yet whether it is. */
                   val unsure: Boolean = false)

    fun now(seen: Seen, raw: (Part) -> String?): Now {
        val open = ArrayList<Part>(); val maybe = ArrayList<Part>(); val closed = HashSet<Part>()
        var read = false
        val amount = HashMap<Part, Float>(); var unsure = false
        for (p in Part.entries) {
            val scale = seen.scaleFor(p, raw(p))
            val is0 = isOpen(p, raw(p), scale).takeIf { !p.guess || scale != null } ?: run { if (p in DOGGY && doggy(raw(p))?.status == 1) unsure = true; null } ?: continue
            read = true
            if (is0) amount(p, raw(p), scale)?.let { amount[p] = it }
            when {
                seen.both(p) || scale != null -> if (is0) open += p else closed += p
                is0 -> maybe += p
            }
        }
        return Now(open, maybe, closed, read, amount.filterKeys { it in open }, unsure)
    }

    /** How far [p] is open for the words: a roof all the way back is just open, it isn't down. */
    private fun far(p: Part, amount: Map<Part, Float>): Float? = amount[p]?.takeIf { p != Part.ROOF || it < ALL_DOWN }

    /** "partly open", "all the way down"; "open" where nobody knows how far. */
    private fun how(a: Float?): String = when { a == null -> "open"; a >= ALL_DOWN -> "all the way down"; else -> "partly open" }

    /** "Trunk open", "roof partly open": [names] as they are written. */
    private fun isOpen(names: String, a: Float?): String = Lang.fill("{0} " + how(a), names)

    /** Pure: [parts], which are open, with how far where that says something: "Trunk open, both doggy windows partly open". */
    fun opened(parts: List<Part>, amount: Map<Part, Float>): String {
        val doggy = parts.filter { it in DOGGY }.takeIf { d -> d.isNotEmpty() && d.all { it in amount } }.orEmpty()
        val rest = parts - doggy.toSet()
        val out = ArrayList<String>()
        if (rest.isNotEmpty()) out += isOpen(names(rest), rest.singleOrNull()?.let { far(it, amount) })
        if (doggy.size == 1) out += isOpen(Lang.t(doggy[0].label), amount[doggy[0]])
        if (doggy.size == 2) {
            val (l, r) = listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT).map { how(amount[it]) }
            out += if (l == r) isOpen(Lang.t("both doggy windows"), amount[Part.SMALL_LEFT]) else Lang.fill("left doggy window {0}, right one {1}", Lang.t(l), Lang.t(r))
        }
        return big(out.joinToString(Lang.comma))
    }

    /** "Trunk", "Trunk and rear left window", "2 doors, trunk and 3 windows": several of a kind are counted. */
    fun names(parts: List<Part>): String {
        val out = ArrayList<String>()
        for (k in Kind.entries) {
            val of = parts.filter { it.kind == k }
            when { of.isEmpty() -> {}; of.size == 1 -> out += Lang.t(of[0].label); else -> out += Lang.t("${of.size} ${if (k == Kind.DOOR) "doors" else "windows"}") }
        }
        return list(out)
    }

    private fun list(words: List<String>): String = if (words.size < 2) words.joinToString("") else words.dropLast(1).joinToString(Lang.comma) + Lang.t(" and ") + words.last()
    private fun big(s: String) = s.replaceFirstChar { it.uppercase() }

    /**
     * The Car page's words: what is open, else what is known to be closed, by name; "All closed" only when every part was
     * read just now and counts. Null: the car has said nothing.
     */
    fun words(n: Now): String? = when {
        !n.read -> null
        n.open.isNotEmpty() -> opened(n.open, n.amount)
        n.maybe.isNotEmpty() -> big(Lang.fill("{0} may be open", names(n.maybe)))
        n.closed.size == Part.entries.size -> "All closed"
        else -> {
            // a car that says nothing clear of its doggy windows: then it is the doors' windows that are closed, and it says so
            val all = Part.entries.filter { it.kind == Kind.WINDOW }.all { it in n.closed }
            fun whole(k: Kind) = Part.entries.filter { it.kind == k && it !in DOGGY }.all { it in n.closed }
            val windows = if (all) "windows" else "door windows"
            val known = listOfNotNull("doors".takeIf { whole(Kind.DOOR) }, windows.takeIf { whole(Kind.WINDOW) }, "trunk".takeIf { whole(Kind.TRUNK) },
                "rear window".takeIf { whole(Kind.REAR_WINDOW) }, "roof".takeIf { whole(Kind.ROOF) })
            if (known.size < 2 && !whole(Kind.DOOR) && !whole(Kind.WINDOW)) "Nothing open, as far as the car says".takeIf { !n.unsure } else big(Lang.fill("{0} closed", list(known.map { Lang.t(it) })))
        }
    }

    /** The card's sentence as the driver gets out: "The rear left window is still partly open". */
    fun stillOpen(parts: List<Part>, amount: Map<Part, Float> = emptyMap()): String {
        val how = parts.map { how(far(it, amount)) }.distinct().singleOrNull() ?: "open"
        return if (parts.toSet() == DOGGY) Lang.t("Both doggy windows are still $how") else if (parts.size == 1) Lang.fill("The {0} is still $how", Lang.t(parts[0].label)) else Lang.fill("The {0} are still open", names(parts))
    }

    /** What one forgets when getting out. The doors aren't in it: they stand open just then because people get out. */
    fun left(n: Now): List<Part> = n.open.filter { it.kind != Kind.DOOR }
}

/**
 * Which tire the car means: its four lamps, one a wheel, and the pressures where something gives them (the Ocean itself has
 * none). A lamp says "look at this one", never how low it is, and dark lamps never say that a tire is right.
 */
object LowTire {
    enum class Wheel(val label: String) { FRONT_LEFT("front left"), FRONT_RIGHT("front right"), REAR_LEFT("rear left"), REAR_RIGHT("rear right") }

    /** [wheels]: the ones it means; [warns]: the car warns, but not which; [dark]: all four lamps read and off. */
    data class Lamps(val wheels: List<Wheel> = emptyList(), val warns: Boolean = false, val dark: Boolean = false)

    /** Pure: from the four lamps in the order of [Wheel] (BackgroundCar.TIRE_LAMPS). 0 is off, 1 lit, 2 blinking; one that can't be read or says anything else: no word. */
    fun of(lamps: List<String?>): Lamps {
        val v = lamps.map { it?.trim()?.toDoubleOrNull()?.takeIf { x -> x == 0.0 || x == 1.0 || x == 2.0 } }
        if (v.size != Wheel.entries.size || v.any { it == null }) return Lamps()
        val lit = Wheel.entries.filter { v[it.ordinal] != 0.0 }
        // all four alike is a system that warns as a whole (it does while it learns), not four low tires
        return when (lit.size) { 0 -> Lamps(dark = true); Wheel.entries.size -> Lamps(warns = true); else -> Lamps(lit) }
    }

    /** "Front left tire: check it", "Front left and rear left tires: check them". */
    fun words(wheels: List<Wheel>): String? = when (wheels.size) {
        0 -> null
        1 -> wheels[0].label.replaceFirstChar { it.uppercase() } + " tire: check it"
        else -> (wheels.dropLast(1).joinToString(", ") { it.label } + " and " + wheels.last().label).replaceFirstChar { it.uppercase() } + " tires: check them"
    }
}

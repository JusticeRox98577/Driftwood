package org.oceanlive.nova.voice

import org.oceanlive.nova.voice.VoiceIntent.Climate

/** What a climate command is about ([VoiceIntent.Climate]; voice/ClimateByVoice.kt does it). */
enum class ClimateAction {
    /** [Climate.value]: the degrees that were said, half ones too; from 40 up they are Fahrenheit. */
    TEMPERATURE,
    /** [Climate.value]: by so many degrees; null: by two. */
    WARMER, COOLER,
    /** [Climate.value]: 1 to 7, 0 off; null: on. */
    FAN, FAN_UP, FAN_DOWN,
    /** [Climate.value]: 1 on, 0 off. */
    AC, AUTO, RECIRC, FRONT_DEFROST, REAR_DEFROST, WHEEL_HEAT, MAX_AC, POWER,
    /** [Climate.value]: 1 start, 0 end; ten minutes each (icc/ClimateProgram.kt). */
    WARM_ME_UP, CLEAR_WINDOWS,
    /** [Climate.value]: the level, 0 off to 3 warmest. */
    SEAT,
    /** [Climate.value]: where the air comes out, 1 to 5 (icc/ClimateControl.kt AIRFLOW). */
    AIR,
    VENTS_AT, VENTS_AWAY, VENTS_CENTER, VENTS_CLOSE,
}

/** Whom it is for: "my seat", "the passenger's", "both". */
enum class ClimateSide { DRIVER, PASSENGER, BOTH }

/**
 * The words of a climate or volume command, understood on the car (ClimateWordsTest). Pure. Careful by design: a
 * question, a "don't", two different numbers, and anything about locks, windows or where a seat stands are no climate
 * command.
 */
internal object ClimateWords {
    // ---- numbers ----

    private val UNITS = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen").withIndex().associate { (i, w) -> w to i }
    private val TENS = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").withIndex().associate { (i, w) -> w to (i + 2) * 10 }
    /** Words that sound like a number, heard for one at the very end ("seventy to", "fan to to"). */
    private val SOUNDS = mapOf("to" to 2, "too" to 2, "for" to 4)

    /** Pure: [n], 0 to 99, as it is said. */
    fun spoken(n: Int): String {
        UNITS.entries.firstOrNull { it.value == n }?.let { return it.key }
        val tens = TENS.entries.first { it.value == n / 10 * 10 }.key
        return if (n % 10 == 0) tens else tens + " " + UNITS.entries.first { it.value == n % 10 }.key
    }

    /** Pure: the numbers said in [ws], in their order: "seventy two", "21", "twenty one point five", "21 and a half". */
    fun numbers(ws: List<String>): List<Double> {
        val out = ArrayList<Double>()
        var i = 0
        while (i < ws.size) {
            val tens = TENS[ws[i]]
            var n = (tens ?: UNITS[ws[i]] ?: ws[i].toIntOrNull())?.toDouble()
            i++
            if (n == null) continue
            if (tens != null) {
                val unit = UNITS[ws.getOrNull(i)]?.takeIf { it in 1..9 } ?: SOUNDS[ws.getOrNull(i)]?.takeIf { i == ws.lastIndex }
                if (unit != null) { n += unit; i++ }
            }
            val half = ws.getOrNull(i) == "point" && ws.getOrNull(i + 1) in setOf("five", "5")
            if (half) { n += .5; i += 2 }
            else if (ws.getOrNull(i) == "point" && ws.getOrNull(i + 1) in setOf("zero", "0")) i += 2
            else if (ws.drop(i).take(3) == listOf("and", "a", "half")) { n += .5; i += 3 }
            out += n
        }
        return out
    }

    /** Pure: the one number of a command; null: none, or several that differ (nobody knows which was meant). */
    fun number(ws: List<String>): Double? {
        val said = numbers(ws)
        if (said.isEmpty()) {
            // "fan to", "fan to to": the last one is a two. "Set the fan to" broke off: no number
            val last = SOUNDS[ws.lastOrNull()] ?: return null
            val before = ws.getOrNull(ws.size - 2)
            return if (before in SOUNDS || ws.size == 2 && before in setOf("fan", "volume")) last.toDouble() else null
        }
        // "fan two three": the first was the "to"
        val meant = if (said.size == 2 && said[0] == 2.0 && "to" !in ws) said.drop(1) else said
        return meant.distinct().singleOrNull()
    }

    // ---- what a command may not be ----

    private val QUESTION = setOf("what", "how", "why", "when", "where", "who", "which", "is", "are", "am", "was", "were", "does", "do", "did",
        "will", "would", "should", "could", "can", "has", "have", "if", "whats", "tell")
    /** The first word of another kind of command. */
    private val ELSE = setOf("play", "listen", "launch", "find", "navigate", "search", "show", "take", "drive", "call", "plan")
    private val NOT = setOf("not", "never", "without")
    /** The charge limit, a speed, a clock, the music, the weather: their numbers and words are no climate. */
    private val OTHER = setOf("percent", "percentage", "charge", "charging", "charger", "limit", "battery", "miles", "mile", "kilometers", "kilometer", "mph",
        "speed", "cruise", "minutes", "minute", "hours", "hour", "timer", "alarm", "brightness", "screen", "lane", "lanes", "outside", "weather", "range", "reserve",
        "song", "track", "station", "playlist", "call", "phone", "volume", "sound", "music", "radio", "channel", "fm")
    /** Never by voice, whatever else is said. */
    private val REFUSED = setOf("lock", "locks", "unlock", "door", "doors", "trunk", "frunk", "tailgate", "boot", "sunroof", "roof", "mirror", "mirrors", "horn", "honk",
        "lights", "light", "headlights", "wiper", "wipers", "hazard", "hazards", "park", "gear", "brake", "brakes", "precondition", "preconditioning")
    private val WINDOW = setOf("window", "windows")
    private val OPENING = setOf("open", "close", "roll", "crack", "down", "up", "lower", "raise", "drop")
    /** What moves a seat or the wheel. */
    private val MOVING = setOf("back", "backward", "backwards", "forward", "forwards", "recline", "position", "move", "massage", "fold", "tilt", "adjust")
    private val COLD = setOf("cool", "cooler", "cooled", "cooling", "cold", "colder", "ventilate", "ventilated", "ventilation")

    private val GLASS = setOf("windshield", "windscreen", "window", "windows", "glass")
    private val DEFROST = setOf("defrost", "defroster", "defrosting", "defog", "defogger", "demist", "demister", "deice")
    private val REAR = setOf("rear", "back", "behind")
    private val HEAT = setOf("heat", "heated", "heating", "heater", "warm", "warmer", "warming", "hot", "hotter", "toasty")
    private val ROOM = setOf("temperature", "climate", "ac", "aircon", "heat", "heater", "heating", "thermostat", "cabin", "degree", "degrees", "air")
    private val OFF = setOf("off", "disable", "deactivate", "stop")
    private val ON = setOf("on", "enable", "activate", "start")
    /** ("medium" is heard for "media" elsewhere, so clean() has made it that.) */
    private val MIDDLE = arrayOf("medium", "media", "middle", "mid", "half")
    private val LITTLE = arrayOf("bit", "little", "slightly", "touch")

    private class Said(s: String) {
        val list = s.split(' ').filter { it.isNotEmpty() }
        private val padded = " " + list.joinToString(" ") + " "
        private val set = list.toSet()
        val number = number(list)
        fun has(vararg w: String) = w.any { it in set }
        fun any(w: Set<String>) = w.any { it in set }
        fun phrase(vararg p: String) = p.any { padded.contains(" $it ") }
        fun exactly(vararg p: String) = p.any { padded == " $it " }
        /** On, off, or null: neither was said. */
        val switch: Boolean? get() = when { any(OFF) -> false; any(ON) -> true; else -> null }
        val ac: Boolean get() = has("ac", "aircon") || phrase("air conditioning", "air conditioner", "air con")

        val side: ClimateSide get() = when {
            has("my", "me") -> ClimateSide.DRIVER
            has("both", "everyone", "everybody", "us", "all", "our", "we", "seats") -> ClimateSide.BOTH
            has("passenger", "passengers", "her", "his", "their", "him") -> ClimateSide.PASSENGER
            else -> ClimateSide.DRIVER
        }
        /** The vents of one side when it was said, else all four. */
        val vents: ClimateSide get() = if (has("my", "me", "driver", "drivers", "passenger", "passengers")) side else ClimateSide.BOTH
    }

    private fun switched(a: ClimateAction, on: Boolean?) = Climate(a, if (on == false) 0.0 else 1.0)

    /** A climate command in [clean] (VoiceCommands.clean's words), or null: it isn't one, or not surely. */
    fun parse(clean: String): Climate? {
        val t = Said(clean)
        val first = t.list.firstOrNull() ?: return null
        if (first in QUESTION || first in ELSE || t.any(NOT) || t.any(REFUSED)) return null
        // all the windows at once, with the ten minutes; one of them ("the windshield") is its own defrost
        if (t.has("clear", "clearing") && t.has("windows", "glass") && !t.any(REAR) && !t.any(OPENING) && !t.has("windshield", "windscreen")) return switched(ClimateAction.CLEAR_WINDOWS, t.switch)
        if (t.phrase("warm me up", "warm us up", "warming me up", "warming us up") && t.number == null && !t.has(*LITTLE)) return switched(ClimateAction.WARM_ME_UP, t.switch)
        val defrost = t.any(DEFROST) || (t.has("clear") && t.any(GLASS)) || (t.any(WINDOW) && t.any(HEAT))
        if (t.any(WINDOW) && (!defrost || t.any(OPENING))) return null
        if (defrost) return switched(if (t.any(REAR)) ClimateAction.REAR_DEFROST else ClimateAction.FRONT_DEFROST, t.switch)
        vents(t)?.let { return it }
        if (t.has("seat", "seats")) return seat(t)
        if (t.has("steering", "wheel")) return if (t.any(HEAT) && !t.any(MOVING)) switched(ClimateAction.WHEEL_HEAT, t.switch) else null
        fan(t)?.let { return it }
        if (t.phrase("outside air", "fresh air")) return switched(ClimateAction.RECIRC, t.switch == false)
        if (t.any(OTHER)) return null
        return air(t) ?: switches(t) ?: temperature(t)
    }

    private fun vents(t: Said): Climate? {
        val vent = t.has("vent", "vents")
        val aimed = t.has("point", "aim", "blow", "direct") && t.has("air")
        if (!vent && !aimed || t.has("feet", "foot", "windshield", "windscreen") || !vent && t.has("face")) return null
        val somebody = t.has("me", "us", "face", "driver", "passenger", "everyone", "everybody", "both", "her", "him")
        return when {
            t.has("away") || t.phrase("off me") -> Climate(ClimateAction.VENTS_AWAY, side = t.side)
            t.has("close", "shut", "closed", "off") -> Climate(ClimateAction.VENTS_CLOSE, side = t.vents)
            somebody && t.has("point", "aim", "blow", "direct", "turn", "at") -> Climate(ClimateAction.VENTS_AT, side = t.side)
            t.has("center", "centre", "middle", "straight", "open") -> Climate(ClimateAction.VENTS_CENTER, side = t.vents)
            else -> null
        }
    }

    /** Heat only: these seats have no cooling, the rear ones aren't by voice, and nothing here moves one. */
    private fun seat(t: Said): Climate? {
        if (t.any(COLD) || t.any(REAR)) return null
        val heat = t.any(HEAT)
        if (!heat && (t.any(MOVING) || t.has("up", "down"))) return null
        val n = t.number
        val level = when {
            t.switch == false -> 0
            n != null -> if (n in 0.0..3.0 && n % 1.0 == 0.0) n.toInt() else return null
            t.has("low", "lowest", "minimum", *LITTLE) -> 1
            t.has(*MIDDLE) -> 2
            heat || t.has("high", "highest", "maximum", "max", "full", "on") -> 3
            else -> return null
        }
        return Climate(ClimateAction.SEAT, level.toDouble(), t.side)
    }

    private fun fan(t: Said): Climate? {
        if (t.phrase("more air", "stronger air")) return Climate(ClimateAction.FAN_UP)
        if (t.phrase("less air")) return Climate(ClimateAction.FAN_DOWN)
        if (!t.has("fan", "fans", "blower")) return null
        return when {
            t.number != null -> Climate(ClimateAction.FAN, t.number)
            t.has("max", "maximum", "highest", "full", "fastest", "high") -> Climate(ClimateAction.FAN, 7.0)
            t.has("min", "minimum", "lowest", "slowest", "low") -> Climate(ClimateAction.FAN, 1.0)
            t.has(*MIDDLE) -> Climate(ClimateAction.FAN, 4.0)
            t.has("auto", "automatic") -> null
            t.has("up", "faster", "higher", "increase", "more", "raise", "stronger") -> Climate(ClimateAction.FAN_UP)
            t.has("down", "slower", "lower", "decrease", "less", "reduce", "weaker", "quieter") -> Climate(ClimateAction.FAN_DOWN)
            t.switch != null -> Climate(ClimateAction.FAN, if (t.switch == true) null else 0.0)
            else -> null
        }
    }

    private fun air(t: Said): Climate? {
        val feet = t.has("feet", "foot", "floor")
        val face = t.has("face", "chest")
        if (!feet && !t.has("air", "airflow", "blow")) return null
        val glass = t.has("windshield", "windscreen", "glass")
        val mode = when { face && feet -> 2; glass && feet -> 4; face -> 1; feet -> 3; glass -> 5; else -> return null }
        return Climate(ClimateAction.AIR, mode.toDouble())
    }

    private fun switches(t: Said): Climate? {
        val climate = t.has("climate", "hvac")
        val plain = t.number == null
        return when {
            t.ac && t.has("max", "maximum", "full") || t.exactly("cool me down", "cool us down") -> switched(ClimateAction.MAX_AC, t.switch)
            t.has("recirculation", "recirculate", "recirculating") -> switched(ClimateAction.RECIRC, t.switch)
            t.has("auto", "automatic") && (climate || t.ac || t.has("heat", "fan", "temperature", "air") || t.list.all { it in setOf("auto", "automatic", "on", "off", "turn") }) ->
                switched(ClimateAction.AUTO, t.switch)
            t.ac && plain && t.switch != null -> switched(ClimateAction.AC, t.switch)
            plain && t.switch != null && climate || plain && t.switch == false && t.has("heat", "heater", "heating") -> switched(ClimateAction.POWER, t.switch)
            else -> null
        }
    }

    private fun temperature(t: Said): Climate? {
        val down = t.has("cooler", "colder") || t.phrase("too hot", "too warm", "i am hot", "i am warm", "we are hot", "it is hot", "it is warm", "cool it down", "cool down",
            "temperature down", "turn down the temperature", "lower the temperature", "decrease the temperature", "reduce the temperature", "turn down the heat", "turn the heat down", "heat down", "lower the heat")
        val up = !down && (t.has("warmer", "hotter", "heat", "heater", "heating") || t.phrase("too cold", "too cool", "too chilly", "i am cold", "i am freezing", "we are cold", "we are freezing",
            "it is cold", "it is freezing", "warm it up", "warm me up", "warm us up", "warm up", "temperature up", "turn up the temperature", "raise the temperature", "increase the temperature"))
        val n = t.number
        if (n == null) return when {
            numbers(t.list).isNotEmpty() -> null                   // more than one: which?
            down || up -> Climate(if (down) ClimateAction.COOLER else ClimateAction.WARMER, if (t.has(*LITTLE)) 1.0 else null, t.side)
            else -> null
        }
        // "two degrees warmer", "cooler by three"
        if ((down || up) && n in 1.0..9.0) return if (n % 1.0 == 0.0) Climate(if (down) ClimateAction.COOLER else ClimateAction.WARMER, n, t.side) else null
        // "set it to 70", "make it 21"; "turn it up to 20" is the volume
        val set = t.has("set", "make", "put", "change", "turn") && t.has("it", "to", "everything")
        val room = t.any(ROOM)
        val loud = !room && n <= 40 && t.has("up", "down")
        return if (room || set && !loud && (n in 14.0..36.0 || n in 55.0..95.0)) Climate(ClimateAction.TEMPERATURE, n, t.side) else null
    }

    // ---- the volume ----

    /** Pure: the level in "volume twelve", "turn it up to 15"; null: no number, or none that can be one. */
    fun volume(clean: String): Int? = number(clean.split(' ').filter { it.isNotEmpty() })?.takeIf { it % 1.0 == 0.0 && it in 0.0..100.0 }?.toInt()

    // ---- what the microphone listens for ----

    /** These commands for the engine's small grammar (VoiceCommands.vocabulary). */
    val COMMANDS: List<String> = listOf(
        "make it warmer", "make it cooler", "warmer", "cooler", "a bit warmer", "a bit cooler", "i'm cold", "i'm hot", "too hot", "too cold", "temperature up", "temperature down",
        "fan up", "fan down", "turn the fan up", "turn the fan down", "more air", "less air", "fan to maximum", "fan to minimum",
        "turn on the a c", "turn off the a c", "a c on", "a c off", "turn off the air conditioning", "max a c", "max a c off", "cool me down", "warm me up", "stop warming me up", "clear the windows", "stop clearing the windows",
        "climate on auto", "climate auto off", "recirculation on", "recirculation off", "fresh air",
        "defrost the front", "defrost the windshield", "defrost the back", "defrost off", "front defrost on", "front defrost off", "rear defrost on", "rear defrost off",
        "warm up my seat", "heat my seat", "seat heat off", "turn off my seat heat", "seat heat to low", "seat heat to medium", "seat heat to high",
        "warm up the passenger seat", "turn off the passenger seat heat", "heat both seats", "heat the steering wheel", "steering wheel heat off",
        "point the vents at me", "point the vents at the passenger", "point the vents away from me", "center the vents", "close the vents", "open the vents",
        "air to my face", "air to my feet", "air to my face and feet", "air to the windshield",
        "unmute",
    )

    /** Beginnings and ends that go with a number. */
    val STEMS: List<String> = listOf("set it to", "set the temperature to", "degrees", "point five", "degrees warmer", "degrees cooler", "fan to", "fan speed", "set the fan to",
        "volume", "volume to", "set the volume to", "turn it up to", "turn it down to", "for the passenger", "on both sides", "seat heat")

    /** The numbers: volume, fan and Celsius, then Fahrenheit. */
    val NUMBERS: List<String> = ((1..32) + (64..90)).flatMap { spoken(it).split(' ') }.distinct()
}

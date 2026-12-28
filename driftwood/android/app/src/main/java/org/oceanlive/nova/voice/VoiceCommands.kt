package org.oceanlive.nova.voice


/** What the driver asked for, worked out from the recognised words by [VoiceCommands.parse]. */
sealed interface VoiceIntent {
    /** Open a tab. [page]: a page inside it ("trips" = Battery, History). */
    data class OpenTab(val tab: VoiceTab, val page: String? = null) : VoiceIntent
    /** Open an installed app. [query]: the words heard; [label]: the matching app's label when the parser was given the app list. */
    data class OpenApp(val query: String, val label: String? = null) : VoiceIntent
    /** [level]: the volume that was said, for [MediaAction.VOLUME]. */
    data class Media(val action: MediaAction, val level: Int? = null) : VoiceIntent
    /** Open the Charge tab (with the DC fast filter when [fast]) and look for chargers. */
    data class FindCharger(val fast: Boolean) : VoiceIntent
    /** Directions (a geo: link) to the nearest charger, DC fast only when [fast]. */
    data class NavigateToCharger(val fast: Boolean) : VoiceIntent
    /** The way to a saved place, by its name: Home, Work, or any other favourite. */
    data class GoTo(val name: String) : VoiceIntent
    /** Directions to a place that isn't saved: only the copilot can look one up. */
    data class NavigateElsewhere(val place: String) : VoiceIntent
    data class Status(val what: StatusKind) : VoiceIntent
    /** The climate, the seats' heat and the vents (voice/ClimateWords.kt): done on the car, never sent anywhere. */
    data class Climate(val action: ClimateAction, val value: Double? = null, val side: ClimateSide = ClimateSide.DRIVER) : VoiceIntent
    /** Locks, windows, lights and the rest of the car: not by voice. */
    data class CarControl(val text: String) : VoiceIntent
    /** Nova's own turn-by-turn: end the trip, or mute / unmute its voice prompts. */
    data class Navigation(val action: NavAction) : VoiceIntent
    data object Help : VoiceIntent
    data object Cancel : VoiceIntent
    /** Nothing matched ([text] is the cleaned words, maybe empty). */
    data class Unknown(val text: String) : VoiceIntent
    /** A free question for the copilot (dictated, copilot on and signed in). Never a car control. */
    data class AskCopilot(val question: String) : VoiceIntent
}

/**
 * Nova's tabs as the parser knows them: the same names as ui/MainActivity.kt's Tab (VoiceActions maps them with
 * Tab.valueOf; the Phone page isn't among them: nothing about calls goes by voice), kept separate so the parser stays free of Compose and runs in plain unit tests.
 */
enum class VoiceTab(val label: String) {
    HOME("Home"), MEDIA("Media"), WATCH("Watch"), CAR("Car"), BATTERY("Battery"), CHARGE("Charge"), ROUTE("Route"), CLIMATE("Climate"),
    APPS("Apps"), STORE("Store"), STATUS("Status"), SETTINGS("Settings"), NAVIGATE("Navigate"), ROAD("Road"),
}

enum class NavAction { STOP, MUTE, UNMUTE }

enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS, VOLUME_UP, VOLUME_DOWN, VOLUME, MUTE, UNMUTE }

enum class StatusKind { BATTERY, RANGE, BATTERY_12V, OUTSIDE_TEMP }

/**
 * Recognised text to [VoiceIntent]. Pure (no Android), so it is unit-tested as it is (VoiceCommandsTest).
 *
 * Tolerant by design: wake words and filler ("hey Nova, could you please...") are dropped, contractions expanded,
 * known mis-hearings mapped ("paws" -> pause, "how much rain" -> range), other near-misses of the command words
 * corrected by edit distance, and tab and app names matched fuzzily. [vocabulary] is the phrase list for the
 * engine's constrained grammar (VoiceGrammar.json adds "[unk]").
 */
object VoiceCommands {

    // ---------------------------------------------------------------- tabs

    /** Words for each tab, first = the canonical one (spoken in replies, used in the grammar). */
    internal val TAB_WORDS: List<Pair<VoiceIntent.OpenTab, List<String>>> = listOf(
        VoiceIntent.OpenTab(VoiceTab.HOME) to listOf("home", "home screen", "main screen", "start screen", "main"),
        VoiceIntent.OpenTab(VoiceTab.MEDIA) to listOf("media", "music", "now playing", "player", "music player", "audio", "songs", "radio"),
        VoiceIntent.OpenTab(VoiceTab.WATCH) to listOf("watch", "video", "videos", "tv", "movies", "television"),
        VoiceIntent.OpenTab(VoiceTab.CAR) to listOf("car", "vehicle", "ocean", "car screen", "tires", "tyres"),
        VoiceIntent.OpenTab(VoiceTab.BATTERY) to listOf("battery", "batteries", "energy", "battery screen", "battery details"),
        VoiceIntent.OpenTab(VoiceTab.BATTERY, "trips") to listOf("history", "trips", "trip history", "trip log", "charging history", "drives", "trip"),
        VoiceIntent.OpenTab(VoiceTab.CHARGE) to listOf("charge", "chargers", "charging", "charger map", "charging stations", "charger", "charge screen"),
        // Not "route planner": that is ABRP (VoiceCommands.matchApp).
        VoiceIntent.OpenTab(VoiceTab.ROUTE) to listOf("trip planner", "energy planner", "planner"),
        VoiceIntent.OpenTab(VoiceTab.CLIMATE) to listOf("climate", "climate control", "hvac", "climate screen"),
        VoiceIntent.OpenTab(VoiceTab.APPS) to listOf("apps", "applications", "app drawer", "all apps", "app list", "programs"),
        VoiceIntent.OpenTab(VoiceTab.STORE) to listOf("store", "app store", "shop", "nova store", "play store"),
        VoiceIntent.OpenTab(VoiceTab.STATUS) to listOf("status", "system status", "diagnostics"),
        VoiceIntent.OpenTab(VoiceTab.ROAD) to listOf("road view", "driver assist view"),
        // Not "maps": that is an app's name. clean() turns "navigation" into "navigate".
        VoiceIntent.OpenTab(VoiceTab.NAVIGATE) to listOf("navigation", "map", "navigate", "nav"),
        VoiceIntent.OpenTab(VoiceTab.SETTINGS) to listOf("settings", "setting", "preferences", "setup", "configuration", "config"),
        // Settings, Help: the Nova guide inside Nova (ui/HelpScreen.kt)
        VoiceIntent.OpenTab(VoiceTab.SETTINGS, "help") to listOf("help", "guide", "user guide", "help screen", "help page", "manual",
            "nova guide", "user manual", "owners manual", "instructions"),
    )

    /** Settings, Help (the guide). */
    val HELP_SCREEN = VoiceIntent.OpenTab(VoiceTab.SETTINGS, "help")

    /** Spoken name of a tab ("History" for Battery's trips page). */
    fun tabName(t: VoiceIntent.OpenTab): String = when (t.page) { "trips" -> "History"; "help" -> "Help"; else -> t.tab.label }

    // ---------------------------------------------------------------- normalising

    private val CONTRACTIONS = listOf(
        "what's" to "what is", "whats" to "what is", "how's" to "how is", "hows" to "how is", "where's" to "where is",
        "wheres" to "where is", "it's" to "it is", "that's" to "that is", "i'd" to "i would", "i'm" to "i am",
        "im" to "i am", "let's" to "let us", "lets" to "let us", "don't" to "do not", "dont" to "do not",
        "aren't" to "are not", "can't" to "can not", "cant" to "can not", "i've" to "i have", "there's" to "there is",
        "wanna" to "want to", "gonna" to "going to", "gimme" to "give me",
    ).toMap()

    /** Known mis-hearings of single words (small models swap similar sounds). */
    private val ALIASES = mapOf(
        "paws" to "pause", "pours" to "pause", "pose" to "pause", "pores" to "pause", "paused" to "pause", "pausing" to "pause",
        "necks" to "next", "nest" to "next", "skipped" to "skip",
        "lauder" to "louder", "lowder" to "louder", "loader" to "louder",
        "quitter" to "quieter", "softer" to "quieter",          // ("quite": clean(), only when it is all that was said)
        "chargers" to "chargers", "charter" to "charger", "charters" to "chargers", "charges" to "chargers", "charcher" to "charger",
        "super charger" to "supercharger", "superchargers" to "supercharger",
        "batter" to "battery", "battle" to "battery", "buttery" to "battery", "batteries" to "battery",
        "medium" to "media", "meteor" to "media", "medias" to "media",
        "sittings" to "settings", "setings" to "settings",
        "navigation" to "navigate", "navigator" to "navigate", "navigated" to "navigate", "navigates" to "navigate",
        "nearby" to "nearby", "neatest" to "nearest", "nearer" to "nearest", "dearest" to "nearest",
        "kilometres" to "kilometers", "kilometre" to "kilometer", "km" to "kilometers", "kms" to "kilometers",
        "temp" to "temperature", "temperatures" to "temperature",
        "unpause" to "resume", "replay" to "previous",
        "nevermind" to "never mind",
    )

    /** Multi-word mis-hearings and spellings, on the joined text. */
    private val PHRASE_ALIASES = listOf(
        Regex("(\\d)[.,](\\d)") to "$1 point $2",        // "21.5", before the signs go
        Regex("\\b(12|twelve)\\s*-?\\s*(v|volts?|vaults?|bolts?|vault|bolt)\\b") to "twelve volt",
        Regex("\\b12v\\b") to "twelve volt",
        Regex("\\bsuper\\s+chargers?\\b") to "supercharger",
        Regex("\\bclimb it\\b") to "climate",
        Regex("\\bset ins\\b") to "settings",
        Regex("\\bplay list\\b") to "playlist",
        Regex("\\bhow much rain\\b") to "how much range",
        Regex("\\bwhat is my rain\\b") to "what is my range",
        Regex("\\bstate of charge\\b") to "soc",
        Regex("\\bs o c\\b") to "soc",
        Regex("\\bd c\\b") to "dc",
        Regex("\\ba c\\b") to "ac",
        Regex("\\bt v\\b") to "tv",
        Regex("\\bh vac\\b|\\bh v a c\\b") to "hvac",
        Regex("\\bapp store\\b") to "app store",
    )

    /** Wake words and politeness at the start, repeated ("ok nova please can you ..."). */
    private val LEADING = listOf(
        "hey nova", "hi nova", "ok nova", "okay nova", "hello nova", "nova", "hey", "hi", "hello", "ok", "okay", "so", "and",
        "um", "uh", "er", "erm", "hmm", "please", "can you", "could you", "would you", "will you", "can i", "could i",
        "i want to", "i would like to", "i would like", "i want", "i need you to", "let us", "go ahead and", "just", "kindly",
        "yeah", "yes", "well",
    ).sortedByDescending { it.length }

    /** Dropped wherever they are. */
    private val FILLER = setOf("um", "uh", "er", "erm", "hmm", "please", "kindly", "unk", "thanks", "thank", "you'd")

    /** The command words a near-miss may be corrected to (edit distance, same first letter). */
    private val KEYWORDS = listOf(
        "battery", "charger", "chargers", "charging", "range", "climate", "settings", "media", "music", "navigate",
        "directions", "nearest", "closest", "pause", "resume", "previous", "louder", "quieter", "volume",
        "temperature", "outside", "history", "store", "cancel", "status", "station", "stations", "twelve",
        "supercharger", "applications", "preferences", "weather", "percent", "percentage",
    )

    /** Real words that look like near-misses of a keyword and must stay as they are. */
    private val KEEP = setOf(
        "change", "charge", "charm", "stage", "stars", "start", "state", "stay", "store", "story", "rage", "orange", "strange",
        "status", "statue", "stations", "station", "music", "magic", "volume", "column", "close", "closer", "cancel",
        "camel", "nearly", "pass", "past", "pace", "louder", "lower", "power", "tower", "media", "meet", "medic",
        "twelve", "travel", "weather", "whether", "feather", "leather", "setting", "settings", "battery", "chargers",
        "charger", "charging", "outside", "percent", "present", "history", "mystery", "resume", "reuse", "previous",
    )

    internal fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** How many edits a word of this length may be off and still count. */
    private fun allowed(len: Int) = when { len >= 8 -> 2; len >= 4 -> 1; else -> 0 }

    private fun correct(word: String): String {
        if (word in KEEP || word in KEYWORDS || word.length < 4) return word
        var best: String? = null
        var bestD = Int.MAX_VALUE
        for (k in KEYWORDS) {
            if (k[0] != word[0]) continue
            val d = levenshtein(word, k)
            if (d in 1..allowed(minOf(word.length, k.length)) && d < bestD) { best = k; bestD = d }
        }
        return best ?: word
    }

    /** Lower case, digits as words where it matters, punctuation gone, contractions expanded, aliases applied (not yet trimmed). */
    internal fun words(text: String): List<String> {
        var s = text.lowercase().replace('’', '\'').replace("[unk]", " ")
        for ((re, to) in PHRASE_ALIASES) s = re.replace(s, to)
        s = s.replace(Regex("[^a-z0-9' ]+"), " ")
        val out = ArrayList<String>()
        for (raw in s.split(' ')) {
            if (raw.isBlank()) continue
            val w0 = raw.trim('\'')
            val w = CONTRACTIONS[w0] ?: w0.replace("'", "")
            for (part in w.split(' ')) if (part.isNotEmpty()) out += part
        }
        // phrase aliases again on the expanded words (e.g. "what's my rain" -> "what is my rain")
        var joined = out.joinToString(" ")
        for ((re, to) in PHRASE_ALIASES) joined = re.replace(joined, to)
        return joined.split(' ').filter { it.isNotEmpty() }
    }

    /** The cleaned text the rules look at: aliases, near-miss corrections, filler and wake words removed. */
    fun clean(text: String): String {
        val ws = words(text).flatMap { w -> (ALIASES[w] ?: correct(w)).split(' ') }.filter { it !in FILLER }
        var s = ws.joinToString(" ")
        var changed = true
        while (changed) {
            changed = false
            for (l in LEADING) if (s == l || s.startsWith("$l ")) { s = s.removePrefix(l).trim(); changed = true; break }
        }
        // trailing politeness
        for (t in listOf("for me", "now", "please", "nova", "right now", "thanks", "thank you")) if (s.endsWith(" $t")) s = s.removeSuffix(" $t").trim()
        // "quieter" misheard; inside a sentence "quite" is itself ("is it quite cold outside")
        if (s == "quite" || s == "make it quite") s = s.removeSuffix("quite") + "quieter"
        return s
    }

    /** Words heard, without corrections (for app names, which shouldn't be "corrected" to command words). */
    private fun rawClean(text: String): String {
        var s = words(text).filter { it !in FILLER }.joinToString(" ")
        var changed = true
        while (changed) {
            changed = false
            for (l in LEADING) if (s == l || s.startsWith("$l ")) { s = s.removePrefix(l).trim(); changed = true; break }
        }
        return s
    }

    // ---------------------------------------------------------------- matching helpers

    private class Text(val s: String) {
        val padded = " $s "
        val words = s.split(' ').filter { it.isNotEmpty() }.toSet()
        fun has(vararg ws: String) = ws.any { it in words }
        fun phrase(vararg ps: String) = ps.any { padded.contains(" $it ") }
        fun starts(vararg ps: String) = ps.any { s == it || s.startsWith("$it ") }
        fun exactly(vararg ps: String) = ps.any { s == it }
    }

    private val OPEN_VERBS = listOf(
        "take me to the", "take me to", "bring me to", "switch over to", "switch to", "change to", "go back to", "go to the", "go to",
        "show me the", "show me", "pull up", "bring up", "open up", "open the", "open", "show", "display", "launch", "start",
        "run", "view", "see", "load", "navigate to", "go", "back to", "get me to", "i want to see", "let me see", "take me", "bring me",
    ).sortedByDescending { it.length }

    /** Dropped around a tab or app name: "the settings page", "my apps", "spotify app". */
    private val NAME_NOISE = setOf("the", "my", "a", "an", "tab", "screen", "page", "menu", "section", "panel", "app", "application", "please", "up", "for", "me", "to")

    private val TAB_NOISE = NAME_NOISE - setOf("app", "application")

    private fun stripNoise(s: String, noise: Set<String>) = s.split(' ').filter { it.isNotEmpty() && it !in noise }.joinToString(" ")

    private fun compact(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")

    /** A tab for these words (exact, then a near miss), or null. */
    internal fun matchTab(name: String): VoiceIntent.OpenTab? {
        val n = stripNoise(name, TAB_NOISE).trim()
        if (n.isEmpty()) return null
        for ((t, ws) in TAB_WORDS) if (n in ws) return t
        val c = compact(n)
        var best: VoiceIntent.OpenTab? = null
        var bestD = Int.MAX_VALUE
        for ((t, ws) in TAB_WORDS) for (w in ws) {
            val cw = compact(w)
            val d = levenshtein(c, cw)
            if (d <= allowed(minOf(c.length, cw.length)) && d < bestD) { best = t; bestD = d }
        }
        return best
    }

    /**
     * The best app label for [query] (words heard), or null. Exact (ignoring spaces and case), then a label word or the
     * label's start, then a near miss on the joined letters ("spot if i" = Spotify, "ways" = Waze).
     */
    fun matchApp(query: String, labels: Collection<String>): String? {
        val q = compact(stripNoise(query.lowercase(), NAME_NOISE))
        if (q.length < 2 || labels.isEmpty()) return null
        labels.firstOrNull { compact(it) == q }?.let { return it }
        aliasMatch(query, labels)?.let { return it }
        var best: String? = null
        var bestScore = 0.0
        for (label in labels) {
            val l = compact(label)
            if (l.isEmpty()) continue
            val words = label.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            val score = when {
                l == q -> 1.0
                words.any { it == q } && q.length >= 3 -> 0.92
                l.startsWith(q) && q.length >= 4 -> 0.88
                q.length >= 3 && sound(q) == sound(l) -> 0.86
                q.length >= 3 && words.any { it.length >= 3 && sound(q) == sound(it) } -> 0.8
                else -> {
                    val d = levenshtein(q, l)
                    val wordD = words.filter { it.length >= 3 }.minOfOrNull { levenshtein(q, it) * 1.0 / maxOf(q.length, it.length) } ?: 1.0
                    val whole = 1.0 - d.toDouble() / maxOf(q.length, l.length)
                    maxOf(whole, 1.0 - wordD - 0.05)
                }
            }
            if (score > bestScore) { bestScore = score; best = label }
        }
        return if (bestScore >= 0.72) best else null
    }

    /**
     * A rough sound key, so "ways" = Waze and "spot if i" = Spotify: c/ck/q as k (s before e/i/y), z as s, ph as f,
     * every vowel run as one "a", doubled letters once, a final vowel dropped.
     */
    internal fun sound(word: String): String {
        val w = word.lowercase().replace(Regex("[^a-z]"), "")
        val sb = StringBuilder()
        var i = 0
        while (i < w.length) {
            val ch = w[i]
            val nx = w.getOrNull(i + 1)
            val m = when {
                ch == 'p' && nx == 'h' -> { i++; 'f' }
                ch == 'c' && nx == 'k' -> { i++; 'k' }
                ch == 'c' && (nx == 'e' || nx == 'i' || nx == 'y') -> 's'
                ch == 'c' || ch == 'q' -> 'k'
                ch == 'z' -> 's'
                ch == 'x' -> 's'
                ch in "aeiouy" -> 'a'
                ch == 'h' && sb.isNotEmpty() && sb.last() != 'a' -> null
                else -> ch
            }
            if (m != null && (sb.isEmpty() || sb.last() != m)) sb.append(m)
            i++
        }
        if (sb.length > 2 && sb.last() == 'a') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    // ---------------------------------------------------------------- rules

    private val CHARGER_WORDS = arrayOf("charger", "chargers", "supercharger", "superchargers")
    private val CHARGER_PHRASES = arrayOf(
        "charging station", "charging stations", "charge point", "charge points", "charging point", "charging points",
        "place to charge", "somewhere to charge", "charging spot", "ev station", "fast charge", "fast charging", "dc charging",
        "rapid charging", "public charging",
    )
    /** Asking for a place to charge: not a question about the battery, although "charge" is in it. */
    private val WHERE_TO_CHARGE = arrayOf("where can i charge", "where do i charge", "where to charge", "find charging")
    /** The same, or saying that it is time to. As a question ("do I need to charge") these are about the battery. */
    private val NEED_CHARGE = arrayOf(*WHERE_TO_CHARGE, "i need to charge", "i need a charge", "need charging")
    private val FAST_WORDS = arrayOf("fast", "dc", "rapid", "quick", "supercharger", "superchargers", "high", "hpc", "ccs", "fastest", "quickest")
    private val STRONG_NAV = arrayOf("navigate", "directions", "direction", "route", "drive", "guide", "steer", "head")
    private val WEAK_NAV = arrayOf("take me to", "bring me to", "get me to", "go to", "lead me to", "how do i get to", "head to", "drive me to", "way to")
    private val NEAR = arrayOf("nearest", "closest", "nearby", "near", "close", "around", "next", "one", "a", "any", "local", "fastest", "quickest")

    private val CAR_NOUNS = arrayOf(
        "ac", "heat", "heater", "heating", "cooling", "fan", "fans", "defrost", "defroster", "defog", "demister", "seat", "seats",
        "lights", "light", "headlights", "wipers", "wiper", "hazards", "hazard", "trunk", "frunk", "tailgate", "boot", "window",
        "windows", "sunroof", "roof", "door", "doors", "mirror", "mirrors", "horn", "steering", "wheel", "climate",
        "temperature", "aircon", "conditioning", "conditioner", "blower", "recirculation", "vents", "vent", "locks", "lock",
        "precondition", "preconditioning", "cabin",
    )
    private val CAR_VERBS = arrayOf("turn", "switch", "set", "make", "raise", "lower", "increase", "decrease", "open", "close",
        "lock", "unlock", "start", "stop", "put", "activate", "enable", "disable", "heat", "cool", "warm", "honk", "roll", "crack", "pop", "fold")

    private val VOLUME_OBJECTS = arrayOf("it", "this", "that", "music", "the music", "the volume", "volume", "sound", "the sound", "audio", "the audio", "the radio", "radio", "media")

    private val STATUS_ASK = arrayOf("what", "how", "is", "tell", "check", "give", "whats", "much", "many", "do", "am", "level", "report", "read", "say", "status")

    // ---------------------------------------------------------------- saved places

    /** What leads to a place. Not "go" alone: "go home" is the Home page. */
    private val GO_VERBS = listOf("take me to", "take me", "bring me to", "bring me", "get me to", "get me", "drive me to", "drive me", "drive to", "drive", "navigate me to",
        "navigate to", "navigate", "directions to", "directions", "give me directions to", "route to", "head to", "head", "go to", "start navigate to", "show me the way to", "the way to")
        .sortedByDescending { it.length }

    /** "Take me home", "go to work", "drive to the gym" with a place called Gym among [places] (their names), or null. */
    private fun goTo(s: String, places: Collection<String>): VoiceIntent.GoTo? {
        val verb = GO_VERBS.firstOrNull { s.startsWith("$it ") } ?: return null
        val to = s.removePrefix(verb).trim().split(' ').filter { it !in setOf("the", "my", "to") }.joinToString(" ")
        if (to.isEmpty() || verb == "go to" && to.startsWith("home")) return null
        savedPlace(to, places)?.let { return VoiceIntent.GoTo(it) }
        return when {
            to == "home" || to in setOf("house", "place") && " my " in s -> VoiceIntent.GoTo(org.oceanlive.nova.nav.NavPlaces.HOME)
            to == "work" || to == "office" -> VoiceIntent.GoTo(org.oceanlive.nova.nav.NavPlaces.WORK)
            else -> null
        }
    }

    /** The one of [places] that [said] names: the same letters, or a near miss of them. */
    private fun savedPlace(said: String, places: Collection<String>): String? {
        val q = compact(said)
        if (q.length < 2) return null
        fun name(p: String) = compact(clean(p).split(' ').filter { it !in setOf("the", "my") }.joinToString(" "))
        places.firstOrNull { compact(it) == q || name(it) == q }?.let { return it }
        return places.map { it to levenshtein(q, name(it)) }.filter { (p, d) -> d <= allowed(minOf(q.length, name(p).length)) }.minByOrNull { it.second }?.first
    }

    /**
     * The intent for [text]. [apps]: labels of the launchable apps; with them, a bare app name ("spotify") or "play
     * spotify" opens the app and [VoiceIntent.OpenApp.label] is filled in. Without them, "open X" still gives OpenApp(X).
     * [places]: the names of the saved places.
     */
    fun parse(text: String, apps: Collection<String> = emptyList(), places: Collection<String> = emptyList()): VoiceIntent {
        val s = clean(text)
        if (s.isEmpty()) return VoiceIntent.Unknown("")
        val t = Text(s)

        // --- Nova's navigation (before cancel: "cancel the route" ends the trip, it doesn't close the panel).
        // clean() has already turned "navigation" into "navigate".
        if (t.phrase("unmute navigate", "unmute the navigate", "unmute directions", "unmute the directions", "unmute guidance",
                "unmute the guidance", "turn navigate voice on", "navigate voice on")) return VoiceIntent.Navigation(NavAction.UNMUTE)
        if (t.phrase("mute navigate", "mute the navigate", "mute directions", "mute the directions", "mute guidance",
                "mute the guidance", "turn navigate voice off", "navigate voice off", "quiet navigate")) return VoiceIntent.Navigation(NavAction.MUTE)
        if (t.phrase("stop navigate", "stop the navigate", "end navigate", "end the navigate", "cancel navigate",
                "cancel the navigate", "exit navigate", "stop navigating", "stop guidance", "end guidance", "cancel the route",
                "cancel route", "end the route", "end route", "stop the route", "stop directions", "stop the directions",
                "cancel directions", "cancel the directions", "end the trip", "end trip")) return VoiceIntent.Navigation(NavAction.STOP)

        // --- cancel
        if (t.exactly("cancel", "never mind", "stop listening", "forget it", "forget about it", "nothing", "no", "nope",
                "go away", "dismiss", "exit", "quit", "bye", "goodbye", "that is all", "no thanks", "no thank you", "never mind that",
                "ignore", "ignore that", "abort", "not now", "close", "done", "nothing thanks") ||
            t.starts("cancel", "never mind", "forget it", "stop listening", "ignore that", "abort")) return VoiceIntent.Cancel

        // --- the Help screen (the guide): "help", "open help", "show me the user guide"
        if (t.exactly("help", "help me", "i need help", "open help", "show help", "show me help", "open the help", "get help",
                "open the guide", "show the guide", "open the user guide", "show me the guide", "open the manual", "how do i use nova",
                "how does nova work") ||
            t.phrase("help screen", "help page", "user guide", "nova guide", "user manual")) return HELP_SCREEN

        // --- what can I say (the list of commands on the voice panel)
        if (t.phrase("what can i say", "what can you do", "what do you do", "what can i ask", "what should i say", "what are the commands",
                "list commands", "list of commands", "what are my options", "how does this work", "what do i say", "voice commands",
                "show commands", "what commands", "which commands", "show me what i can say", "examples") ||
            t.exactly("commands", "options", "what", "what can i do")) return VoiceIntent.Help

        val fast = t.has(*FAST_WORDS) || t.phrase("high power")
        val chargerish = t.has(*CHARGER_WORDS) || t.phrase(*CHARGER_PHRASES)

        // --- directions to a charger
        val strongNav = t.has(*STRONG_NAV) || t.phrase("give me directions", "directions to")
        val weakNav = t.phrase(*WEAK_NAV)
        if (chargerish && (strongNav || (weakNav && (t.has(*NEAR) || t.has("charger", "supercharger"))))) return VoiceIntent.NavigateToCharger(fast)
        if (t.phrase("where can i charge", "where do i charge", "where to charge") && strongNav) return VoiceIntent.NavigateToCharger(fast)

        // --- the way to a saved place, and the climate ("go to media", "start climate" are pages)
        val opensTab = matchOpen(t)
        if (!t.starts("go to") || opensTab == null) goTo(s, places)?.let { return it }
        if (opensTab == null) ClimateWords.parse(s)?.let { return it }

        // --- the speakers off and on (after "mute directions")
        if (t.exactly("mute", "mute it", "mute the sound", "mute the music", "mute music", "mute the car", "mute the radio", "mute the audio", "mute everything", "sound off",
                "speakers off", "turn off the sound", "turn the sound off", "turn off the speakers")) return VoiceIntent.Media(MediaAction.MUTE)
        if (t.exactly("unmute", "unmute it", "unmute the sound", "unmute the music", "unmute music", "unmute the car", "unmute the radio", "sound on", "speakers on",
                "turn on the sound", "turn the sound on", "turn the sound back on", "turn on the speakers")) return VoiceIntent.Media(MediaAction.UNMUTE)

        // --- volume (before car controls: "turn it up" has no car noun, "turn up the heat" does)
        val volumeUp = t.has("louder") || t.phrase("volume up", "turn up the volume", "turn the volume up", "increase the volume",
                "increase volume", "raise the volume", "raise volume", "more volume", "pump it up", "crank it up", "crank it", "make it louder",
                "up the volume", "volume higher", "too quiet", "can not hear", "turn up the music", "turn the music up", "turn it up",
                "turn this up", "turn that up", "turn up", "turn the sound up", "turn up the sound", "turn the radio up", "turn up the radio") &&
                !t.has(*CAR_NOUNS)
        val volumeDown = t.has("quieter") || t.phrase("volume down", "turn down the volume", "turn the volume down", "decrease the volume",
                "decrease volume", "lower the volume", "lower volume", "reduce the volume", "reduce volume", "less volume", "too loud",
                "make it quieter", "down the volume", "volume lower", "turn down the music", "turn the music down", "turn it down",
                "turn this down", "turn that down", "turn down", "turn the sound down", "turn down the sound", "turn the radio down",
                "turn down the radio", "not so loud") && !t.has(*CAR_NOUNS)
        // "volume twelve", "turn it up to 15"; "turn it up two" is only louder
        if (if (volumeUp || volumeDown) t.has("to") else t.has("volume")) ClimateWords.volume(s)?.let { return VoiceIntent.Media(MediaAction.VOLUME, it) }
        if (volumeUp && !volumeDown) return VoiceIntent.Media(MediaAction.VOLUME_UP)
        if (volumeDown && !volumeUp) return VoiceIntent.Media(MediaAction.VOLUME_DOWN)
        if (t.exactly("lower", "softer", "quieter please")) return VoiceIntent.Media(MediaAction.VOLUME_DOWN)

        // --- status questions (before car controls: "what is the outside temperature" isn't setting anything)
        val placeToCharge = t.phrase(*WHERE_TO_CHARGE) || t.phrase(*CHARGER_PHRASES)
        statusOf(t)?.takeUnless { it == StatusKind.BATTERY && placeToCharge }?.let { return VoiceIntent.Status(it) }

        // --- the rest of the car: refused by voice
        val carVerb = t.has(*CAR_VERBS) || t.phrase("roll down", "roll up")
        if (opensTab == null) {
            if ((carVerb && t.has(*CAR_NOUNS)) ||
                t.phrase("i am cold", "i am hot", "i am freezing", "i am warm", "too hot", "too cold", "it is hot", "it is cold",
                    "warmer", "cooler", "colder", "hotter", "heated seats", "seat heating", "seat heat", "air conditioning", "drive mode",
                    "hyper mode", "earth mode", "fun mode", "lock the car", "unlock the car", "lock car", "unlock car", "temperature up",
                    "temperature down", "fan speed", "defrost", "defog", "honk") ||
                t.has("unlock", "precondition", "preconditioning", "defroster", "honk") ||
                (t.has("climate", "ac", "heat", "fan", "aircon") && t.has("on", "off", "up", "down", "higher", "lower", "max", "auto")) ||
                (t.has("temperature", "heat", "fan") && t.words.any { it.toIntOrNull() != null || it in NUMBER_WORDS })) return VoiceIntent.CarControl(s)
        }

        // --- chargers (find)
        if (chargerish || t.phrase(*NEED_CHARGE) || t.phrase("low on charge", "running low")) {
            val finder = t.has("find", "nearest", "closest", "search", "look", "looking", "locate", "nearby", "near", "any", "where", "list",
                    "fast", "dc", "rapid", "supercharger", "need", "show", "around", "local", "get", "is", "are", "there", "low", "quickest", "fastest")
            val bareTab = t.exactly("chargers", "charger", "charger map", "charging stations") ||
                (opensTab != null && opensTab.tab == VoiceTab.CHARGE && !t.has("find", "nearest", "closest", "search", "look", "locate", "nearby", "near", "where", "fast", "dc", "rapid", "supercharger"))
            if (bareTab) return VoiceIntent.OpenTab(VoiceTab.CHARGE)
            if (finder) return VoiceIntent.FindCharger(fast)
        }

        // --- media
        mediaOf(t, s, apps, text)?.let { return it }

        // --- tabs and apps
        if (opensTab != null) return opensTab
        val verb = OPEN_VERBS.firstOrNull { t.starts(it) }
        if (verb != null) {
            val restClean = s.removePrefix(verb).trim()
            val restRaw = stripLeadingVerb(rawClean(text))
            if (restClean.isEmpty()) return VoiceIntent.Unknown(s)
            matchTab(restClean)?.let { return it }
            val label = matchApp(restRaw, apps) ?: matchApp(restClean, apps)
            if (label != null) return VoiceIntent.OpenApp(stripNoise(restRaw, NAME_NOISE).ifEmpty { restClean }, label)
            if (verb.startsWith("navigate") || verb == "take me to" || verb == "take me to the" || verb == "get me to")
                return VoiceIntent.NavigateElsewhere(stripNoise(restRaw, NAME_NOISE))
            val q = stripNoise(restRaw, NAME_NOISE).ifEmpty { stripNoise(restClean, NAME_NOISE) }
            return if (q.isEmpty()) VoiceIntent.Unknown(s) else VoiceIntent.OpenApp(q)
        }
        if (strongNav && t.has("navigate", "directions", "route")) {
            val place = s.split(' ').dropWhile { it in setOf("navigate", "directions", "direction", "route", "give", "me", "get", "to", "the", "a", "me") }.joinToString(" ")
            return VoiceIntent.NavigateElsewhere(place)
        }
        // a bare app name
        matchApp(rawClean(text), apps)?.let { return VoiceIntent.OpenApp(rawClean(text), it) }
        return VoiceIntent.Unknown(s)
    }

    private val NUMBER_WORDS = setOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "sixty", "seventy",
        "eighty", "twenty", "eighteen", "nineteen", "seventeen", "sixteen", "fifteen", "degrees")

    private fun stripLeadingVerb(raw: String): String {
        val v = OPEN_VERBS.firstOrNull { raw == it || raw.startsWith("$it ") } ?: return raw
        return raw.removePrefix(v).trim()
    }

    /** "open settings", "settings", "go home", "show me the battery": a tab, else null. */
    private fun matchOpen(t: Text): VoiceIntent.OpenTab? {
        val verb = OPEN_VERBS.firstOrNull { t.starts(it) }
        val rest = if (verb != null) t.s.removePrefix(verb).trim() else t.s
        if (rest.isEmpty()) return null
        val n = stripNoise(rest, TAB_NOISE)
        // exact words only here (a verb-less near miss is too eager); the near-miss tab match runs later with a verb
        for ((tab, ws) in TAB_WORDS) if (n in ws) return tab
        return null
    }

    private fun statusOf(t: Text): StatusKind? {
        val ask = t.has(*STATUS_ASK) || t.phrase("tell me", "how about", "what about")
        // 12 V
        if (t.phrase("twelve volt", "small battery", "aux battery", "auxiliary battery", "low voltage battery", "starter battery",
                "accessory battery", "lead acid", "lv battery", "twelve v")) return StatusKind.BATTERY_12V
        // outside temperature
        val outside = t.has("outside", "outdoor", "outdoors", "ambient", "exterior") || t.phrase("out there", "out side")
        // "How hot is it in here", "is the battery cold": Driftwood has no answer to those; the outside temperature is none
        val elsewhere = !outside && (t.has("inside", "indoors", "cabin", "interior", "battery") || t.phrase("in here", "in the car", "in this car"))
        if (!elsewhere && ((t.has("temperature", "degrees", "cold", "hot", "warm", "chilly", "freezing") && outside) ||
            t.phrase("how cold is it", "how hot is it", "how warm is it", "what is the temperature", "what temperature is it",
                "what is the weather", "how is the weather", "what is it like outside", "temperature outside", "is it cold", "is it hot",
                "is it freezing") ||
            t.exactly("weather", "temperature", "outside temperature", "outside", "the weather", "the temperature"))) return StatusKind.OUTSIDE_TEMP
        // range
        if (t.has("range") && !t.has("open", "show", "set", "change") ||
            t.phrase("how far can i go", "how far can i drive", "how far can i get", "how far can we go", "how far can we get",
                "how far will", "how far do i", "miles left", "miles do i have", "miles remaining", "kilometers left", "kilometers remaining",
                "how many miles", "how many kilometers", "distance left", "distance to empty", "how far to empty", "miles to empty")) return StatusKind.RANGE
        // battery / state of charge
        val batteryWord = t.has("battery", "soc", "juice", "percent", "percentage") || (t.has("charge") && !t.has("charger", "chargers"))
        if (batteryWord && (ask || t.has("left", "remaining", "level", "status", "full", "empty", "low", "percent", "percentage"))) {
            if (t.has("open", "show") && !t.has("level", "percent", "percentage", "left", "remaining", "soc")) return null
            return StatusKind.BATTERY
        }
        if (t.phrase("am i charging", "is it charging", "are we charging", "is the car charging", "how full", "how much charge",
                "how much battery", "how much juice", "charge level", "battery level", "soc")) return StatusKind.BATTERY
        return null
    }

    private val PLAY_OBJECTS = setOf("", "music", "song", "songs", "something", "some music", "it", "audio", "the radio", "radio", "the music",
        "again", "media", "my music", "the song", "track", "the track", "a song", "on", "the media", "playing", "it again", "anything",
        "back", "some songs", "tunes", "some tunes")

    private fun mediaOf(t: Text, s: String, apps: Collection<String>, original: String): VoiceIntent? {
        val songish = t.has("song", "track", "tune", "one", "music", "chapter", "episode", "station")
        if (t.exactly("next", "skip", "next one", "skip it", "skip this", "forward", "next please", "skip ahead") ||
            t.phrase("next song", "next track", "skip song", "skip this song", "skip the song", "skip track", "skip this track",
                "play next", "play the next", "next station", "next episode", "next chapter", "skip forward", "different song",
                "another song", "skip this one", "change the song", "change song", "change track") ||
            (t.has("next", "skip") && songish)) return VoiceIntent.Media(MediaAction.NEXT)
        if (t.exactly("previous", "back", "go back", "previous one", "last one", "rewind", "previous please") ||
            t.phrase("previous song", "previous track", "last song", "last track", "go back a song", "back a song", "back one song",
                "song back", "play the last", "play the previous", "play previous", "previous station", "previous episode",
                "previous chapter", "skip back", "skip backwards", "go back one", "the one before", "play that again", "play it again") ||
            (t.has("previous") && songish)) return VoiceIntent.Media(MediaAction.PREVIOUS)
        if (t.has("pause") || t.exactly("stop", "silence", "be quiet", "shut up", "hush", "stop it", "hold on", "music off",
                "radio off", "stop playing", "stop the music", "stop music", "stop the song", "stop the radio", "stop audio") ||
            t.phrase("stop the music", "stop music", "stop playing", "stop the song", "turn off the music", "turn the music off",
                "turn off music", "turn off the radio", "turn the radio off", "silence the music",
                "stop the radio", "kill the music")) return VoiceIntent.Media(MediaAction.PAUSE)
        // "play music on spotify", "play something from pocket casts": open that app
        if (t.has("play", "listen") && (t.has("on") || t.has("from"))) {
            val raw = rawClean(original)
            val after = raw.substringAfterLast(" on ", "").ifEmpty { raw.substringAfterLast(" from ", "") }
            matchApp(after, apps)?.let { return VoiceIntent.OpenApp(after, it) }
        }
        if (t.has("resume") || t.exactly("play", "continue", "keep playing", "music on", "radio on", "start the music",
                "start music", "carry on", "go on", "play play") ||
            t.phrase("play music", "play some music", "play the music", "play something", "start playing", "continue playing",
                "turn on the music", "turn the music on", "turn on music", "turn on the radio", "turn the radio on", "keep playing",
                "start the music", "put on some music", "put some music on", "put on music")) return VoiceIntent.Media(MediaAction.PLAY)
        if (t.starts("play")) {
            val rest = s.removePrefix("play").trim().removePrefix("the ").trim()
            if (rest in PLAY_OBJECTS) return VoiceIntent.Media(MediaAction.PLAY)
            // "play spotify" / "play music on spotify": open that app
            val rawRest = rawClean(original).removePrefix("play").trim()
            val onApp = rawRest.substringAfterLast(" on ", rawRest).substringAfterLast(" from ", rawRest)
            val label = matchApp(onApp, apps) ?: matchApp(rawRest, apps)
            if (label != null) return VoiceIntent.OpenApp(onApp, label)
            // "play jazz": Nova can't search; resume what was playing
            return VoiceIntent.Media(MediaAction.PLAY)
        }
        return null
    }

    // ---------------------------------------------------------------- grammar and help

    /** The group of [HELP] that is only there where the climate can be asked for ([help]). */
    const val CLIMATE_HELP = "Climate"

    /** [HELP] as this car has it: without the climate where it isn't by voice. */
    fun help(climate: Boolean): List<Pair<String, List<String>>> = if (climate) HELP else HELP.filter { it.first != CLIMATE_HELP }

    /** Example phrases for "what can I say", grouped as shown on screen. */
    val HELP: List<Pair<String, List<String>>> = listOf(
        "Screens" to listOf("Open media", "Show the battery", "Go to settings", "Open trip history"),
        "Apps" to listOf("Open Spotify", "Open YouTube"),
        "Music" to listOf("Play", "Pause", "Next song", "Previous song", "Louder", "Quieter", "Volume 12", "Mute"),
        CLIMATE_HELP to listOf("Warm me up", "Clear the windows", "Set it to 70", "Warm up my seat", "Point the vents at me", "Warmer", "Fan to three", "A/C on", "Defrost the front", "Air to my feet"),
        "Charging" to listOf("Find a charger", "Nearest fast charger", "Navigate to the nearest charger"),
        "Questions" to listOf("What's my battery?", "How much range?", "How's my 12 volt battery?", "What's the outside temperature?"),
        "Navigation" to listOf("Take me home", "Go to work", "Stop navigation", "Mute directions", "Unmute directions"),
        "Other" to listOf("Help", "What can I say?", "Cancel"),
    )

    /** The spoken help: short; the panel lists the phrases ([HELP]). */
    const val HELP_SPOKEN = "Here are some things you can say."

    /** Phrases every grammar gets (besides the tab phrases). Lower case, as the model's lexicon spells words. */
    private val PHRASES = listOf(
        // cancel and help
        "cancel", "never mind", "forget it", "stop listening", "no thanks", "nothing", "go away",
        "what can i say", "what can you do", "help", "open help", "user guide", "what are my options", "voice commands",
        // media
        "play", "pause", "resume", "stop", "stop the music", "mute", "play music", "play some music", "keep playing", "continue",
        "next", "skip", "next song", "next track", "skip this song", "previous", "previous song", "previous track", "last song", "go back",
        "louder", "quieter", "softer", "volume up", "volume down", "turn it up", "turn it down", "turn up the volume",
        "turn down the volume", "lower the volume", "raise the volume", "too loud", "turn on the music", "turn off the music",
        // navigation
        "stop navigation", "end navigation", "cancel navigation", "cancel the route", "end the trip", "mute navigation",
        "mute directions", "unmute navigation", "unmute directions",
        // chargers
        "find a charger", "find chargers", "find a fast charger", "nearest charger", "nearest fast charger", "closest charger",
        "closest fast charger", "find a supercharger", "where can i charge", "find a charging station", "dc fast charger",
        "navigate to the nearest charger", "navigate to the nearest fast charger", "take me to the nearest charger",
        "take me to the nearest fast charger", "directions to the nearest charger", "directions to a fast charger",
        "navigate to a charger", "drive to the closest charger",
        // saved places
        "take me home", "drive me home", "navigate home", "take me to work", "drive me to work", "navigate to work", "go to work",
        // status
        "what's my battery", "what is my battery", "what's my charge", "what's my state of charge", "battery level", "how much battery",
        "how much charge do i have", "how much range", "what's my range", "how far can i go", "how many miles left",
        "how many kilometers left", "how's my twelve volt battery", "how is the twelve volt battery", "twelve volt battery",
        "what's the outside temperature", "what is the temperature outside", "how cold is it", "how hot is it", "outside temperature",
        "am i charging",
        "turn on the air conditioning", "turn on the heat", "heated seats", "defrost",
        // the rest of the car (recognised so the answer can say that it isn't by voice)
        "set the temperature", "lock the car", "unlock the car", "open the trunk", "open the front trunk",
        // filler the model should hear rather than guess at
        "hey nova", "nova", "please", "can you", "could you", "i want to", "the", "my", "a", "to", "on",
    )

    private val TAB_VERBS = listOf("open", "show", "go to", "show me the", "open the", "switch to")

    /**
     * The phrases for the engine's constrained grammar (VoiceGrammar.json adds "[unk]"). [appLabels]: launchable apps'
     * labels, so "open <app>" can be recognised; labels are lower-cased and stripped of symbols here. [places]: the saved
     * places' names, for "take me to <place>": they are only listened for on the car.
     */
    fun vocabulary(appLabels: Collection<String> = emptyList(), places: Collection<String> = emptyList()): List<String> {
        val out = LinkedHashSet<String>()
        out += PHRASES
        out += ClimateWords.COMMANDS
        out += ClimateWords.STEMS
        out += ClimateWords.NUMBERS
        for (p in places) norm(p).takeIf { it.length in 2..40 }?.let { n -> for (v in listOf("take me to", "navigate to", "drive to", "go to")) out += "$v $n" }
        for ((_, ws) in TAB_WORDS) for (w in ws.take(3)) {
            out += w
            for (v in TAB_VERBS) out += "$v $w"
        }
        for (label in appLabels) for (l in spokenForms(label)) {
            out += l
            out += "open $l"
            out += "launch $l"
            out += "play $l"
        }
        return out.toList()
    }

    /**
     * Words the speech model knows for app names it doesn't (a grammar phrase with an unknown word is dropped whole),
     * keyed by the label's letters. Matched by [matchApp] too.
     */
    private val APP_ALIASES: Map<String, List<String>> = mapOf(
        "waze" to listOf("ways"),
        "deezer" to listOf("teaser", "easier"),
        "abrp" to listOf("a better route planner", "route planner", "a b r p"),
        "plugshare" to listOf("plug share"),
        "coastplay" to listOf("coast play", "carplay", "car play", "android auto", "apple carplay"),
        "youtube" to listOf("you tube"),
        "tunein" to listOf("tune in"),
        "osmand" to listOf("o s m and", "osm and"),
    )

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9' ]+"), " ").trim().replace(Regex("\\s+"), " ")

    /** The ways [label] may be said: as written, split where its capitals are ("PlugShare" = "plug share"), aliases. */
    internal fun spokenForms(label: String): List<String> {
        val l = norm(label)
        if (l.isEmpty() || l.length > 40) return emptyList()
        val split = norm(label.replace(Regex("([a-z])([A-Z])"), "$1 $2"))
        val key = l.replace(Regex("[^a-z0-9]"), "")
        val words = l.split(' ')
        val perWord = words.joinToString(" ") { w -> APP_ALIASES[w]?.first() ?: w }   // "youtube music" = "you tube music"
        return (listOf(l, split, perWord) + APP_ALIASES[key].orEmpty()).distinct()
    }

    /** The label in [labels] that [query] names through an alias ("ways" = Waze), or null. */
    private fun aliasMatch(query: String, labels: Collection<String>): String? {
        val q = compact(stripNoise(norm(query), NAME_NOISE))
        if (q.isEmpty()) return null
        return labels.firstOrNull { label ->
            spokenForms(label).drop(1).any { f -> compact(stripNoise(f, NAME_NOISE)) == q }
        }
    }
}

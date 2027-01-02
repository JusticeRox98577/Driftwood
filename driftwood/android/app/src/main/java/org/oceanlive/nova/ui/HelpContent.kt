package org.oceanlive.nova.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Nova's in-car Help (Settings, Help; ui/HelpScreen.kt): the Nova guide from the website, bundled as
 * assets/help/nova_help.json. That file is made by tools/help/make_help.py from the website's guide plus
 * tools/help/nova-help-extra.json (the features the website doesn't cover yet), so there is one source of truth:
 * never edit the JSON by hand, change the guide or the extra file and run the script.
 *
 * Everything here is pure (no Compose), so the parse, the search and the buttons are unit-tested (HelpContentTest).
 */
data class HelpAction(val id: String, val label: String)

/** One topic: a title, its lines ("• " bullets and "1. " steps are kept as written) and its buttons. */
data class HelpEntry(val id: String, val title: String, val lines: List<String>, val actions: List<HelpAction>) {
    // the words to search, split once (the guide is searched as the owner types)
    internal val titleTokens: Set<String> by lazy { HelpContent.tokens(title) }
    internal val lineTokens: List<Set<String>> by lazy { lines.map { HelpContent.tokens(it) } }
    internal val normal: List<String> by lazy { (listOf(title) + lines).map { HelpContent.normalize(it) } }
}

data class HelpSection(val id: String, val title: String, val entries: List<HelpEntry>)

data class HelpDoc(val title: String, val sections: List<HelpSection>) {
    val entryCount: Int get() = sections.sumOf { it.entries.size }
}

/** A search hit: where it is, and the line to show under its title (the first line that matched). */
data class HelpHit(val section: Int, val entry: Int, val sectionTitle: String, val title: String, val snippet: String, val score: Int)

/** Where a Help button goes. */
sealed interface HelpTarget {
    /** Settings, opened at the section with this title (the Group's title in SettingsScreen). [then]: what to do there. */
    data class Settings(val group: String, val then: String? = null) : HelpTarget
    /** A dock tab, by Tab's name ("NAVIGATE"). */
    data class OpenTab(val tab: String) : HelpTarget
    /** Something Nova does at once ("check_updates", "tour", "drive_check", "whos_driving", "try_voice", "buttons"). */
    data class Do(val what: String) : HelpTarget
}

object HelpContent {
    const val ASSET = "help/nova_help.json"
    /** The guide in [lang]; [ASSET] where there is none. */
    fun asset(lang: String) = "help/nova_help.$lang.json"

    /** What a "do:" button may ask for; anything else (a newer asset in an older app) shows no button. */
    val DO = setOf("check_updates", "test_mic", "tour", "drive_check", "whos_driving", "try_voice", "buttons")

    /**
     * Pure: the asset's JSON as a [HelpDoc]. Bad entries are skipped, not fatal; a broken file gives an empty doc. An entry
     * marked "preview" is about something only the owner's and the testers' builds have: left out without [preview]; one
     * marked "owner" is about what only the owner's own car has so far ([owners]).
     */
    fun parse(json: String, preview: Boolean = org.oceanlive.nova.OwnerPreview.enabled, owners: Boolean = org.oceanlive.nova.OwnerPreview.untriedCommands): HelpDoc {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return HelpDoc("Driftwood guide", emptyList())
        val sections = root.optJSONArray("sections") ?: JSONArray()
        val out = ArrayList<HelpSection>()
        for (i in 0 until sections.length()) {
            val s = sections.optJSONObject(i) ?: continue
            val title = s.optString("title").trim()
            if (title.isEmpty()) continue
            val entries = s.optJSONArray("entries") ?: JSONArray()
            val es = ArrayList<HelpEntry>()
            for (j in 0 until entries.length()) {
                val e = entries.optJSONObject(j) ?: continue
                if (!preview && e.optBoolean("preview") || !owners && e.optBoolean("owner")) continue
                val et = e.optString("title").trim()
                val lines = strings(e.optJSONArray("lines"))
                if (et.isEmpty() || lines.isEmpty()) continue
                val acts = e.optJSONArray("actions") ?: JSONArray()
                val actions = (0 until acts.length()).mapNotNull { k ->
                    val a = acts.optJSONObject(k) ?: return@mapNotNull null
                    val id = a.optString("id"); val label = a.optString("label")
                    if (id.isBlank() || label.isBlank() || target(id) == null) null else HelpAction(id, label)
                }
                es += HelpEntry(e.optString("id").ifBlank { "e$j" }, et, lines, actions)
            }
            if (es.isNotEmpty()) out += HelpSection(s.optString("id").ifBlank { "s$i" }, title, es)
        }
        return HelpDoc(root.optString("title").ifBlank { "Driftwood guide" }, out)
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }

    /** Pure: where the button [id] goes ("settings:Voice", "tab:NAVIGATE", "do:tour"), or null when unknown. */
    fun target(id: String): HelpTarget? {
        val (kind, what) = id.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } ?: return null
        if (what.isEmpty()) return null
        return when (kind) {
            "settings" -> HelpTarget.Settings(what)
            "tab" -> if (what.all { it.isUpperCase() || it == '_' }) HelpTarget.OpenTab(what) else null
            // the mic test lives in Settings, Voice: open it there and start the quick test
            "do" -> when (what) {
                "test_mic" -> HelpTarget.Settings("Voice", then = "test_mic")
                in DO -> HelpTarget.Do(what)
                else -> null
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- search

    /** Pure: [s] in lower case with only letters and digits, words split by single spaces ("Wi-Fi" -> "wi fi"). */
    fun normalize(s: String): String =
        s.lowercase().replace('’', '\'').replace("'", "").replace(NOT_WORD, " ").trim()

    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val NOT_WORD_OR_HYPHEN = Regex("[^\\p{L}\\p{N}-]+")

    /** Pure: the words of [s] to match on: each word, plus hyphenated or split words joined ("wi-fi" also gives "wifi"). */
    internal fun tokens(s: String): Set<String> {
        val out = HashSet<String>()
        for (raw in s.lowercase().replace('’', '\'').replace("'", "").split(NOT_WORD_OR_HYPHEN)) {
            if (raw.isBlank()) continue
            val parts = raw.split('-').filter { it.isNotEmpty() }
            out += parts
            if (parts.size > 1) out += parts.joinToString("")
        }
        return out
    }

    /** Pure: [word] (from the query) matches one of [tokens]: a word starting with it ("mic" -> microphone), or its singular. */
    internal fun matches(word: String, tokens: Set<String>): Boolean {
        if (word in tokens) return true
        val stem = if (word.length > 3 && word.endsWith("s")) word.dropLast(1) else word
        return tokens.any { it.startsWith(stem) && (stem.length >= 2 || it == stem) }
    }

    /**
     * Pure: entries matching every word of [query], best first. A word in the title counts most, then the section's
     * title, then the text; the whole query found as it is adds a bonus. Short words ("a", "to") are ignored unless
     * they're all there is. At most [limit] hits.
     */
    fun search(doc: HelpDoc, query: String, limit: Int = 30): List<HelpHit> {
        val all = normalize(query).split(' ').filter { it.isNotEmpty() }
        val words = all.filter { it.length >= 2 && it !in STOP }.ifEmpty { all.filter { it.length >= 2 } }
        if (words.isEmpty()) return emptyList()
        val phrase = normalize(query)
        val hits = ArrayList<HelpHit>()
        doc.sections.forEachIndexed { si, s ->
            val secTokens = tokens(s.title)
            s.entries.forEachIndexed { ei, e ->
                var score = 0
                for (w in words) {
                    score += when {
                        matches(w, e.titleTokens) -> 6
                        matches(w, secTokens) -> 3
                        e.lineTokens.any { matches(w, it) } -> 1
                        else -> { score = -1; break }
                    }
                }
                if (score < 0) return@forEachIndexed
                if (words.size > 1 && e.normal.any { it.contains(phrase) }) score += 4
                hits += HelpHit(si, ei, s.title, e.title, snippet(e, words), score)
            }
        }
        return hits.sortedWith(compareByDescending<HelpHit> { it.score }.thenBy { it.section }.thenBy { it.entry }).take(limit)
    }

    internal val STOP = setOf("the", "a", "an", "to", "of", "in", "on", "is", "it", "my", "i", "how", "do", "does", "what", "why",
        "can", "and", "or", "for", "with", "nova")

    /** Pure: the first line of [e] holding a query word, cut to about [max] characters around it. */
    internal fun snippet(e: HelpEntry, words: List<String>, max: Int = 140): String {
        val line = e.lines.getOrNull(e.lineTokens.indexOfFirst { t -> words.any { matches(it, t) } }) ?: e.lines.first()
        if (line.length <= max) return line
        val low = line.lowercase()
        val at = words.map { w -> low.indexOf(w) }.filter { it >= 0 }.minOrNull() ?: 0
        val start = (at - max / 3).coerceAtLeast(0)
        val end = (start + max).coerceAtMost(line.length)
        return (if (start > 0) "…" else "") + line.substring(start, end).trim() + (if (end < line.length) "…" else "")
    }

    // ---------------------------------------------------------------- loading

    @Volatile private var cached: HelpDoc? = null
    @Volatile private var cachedLang: String? = null

    fun forget() { cached = null; cachedLang = null }

    /** The bundled guide (read once, then kept). Call off the main thread. Another language has its own file. */
    fun load(context: Context): HelpDoc {
        val lang = Lang.code()
        cached?.takeIf { cachedLang == lang }?.let { return it }
        val asset = if (lang == Lang.EN) ASSET else asset(lang)
        val doc = runCatching {
            context.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) }
        }.recoverCatching {
            context.assets.open(ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
        }.map { parse(it) }.getOrElse { HelpDoc("Driftwood guide", emptyList()) }
        if (doc.sections.isNotEmpty()) { cached = doc; cachedLang = lang }
        return doc
    }
}

/**
 * Asks Settings to open one of its sections (a Help button: "Voice settings", "Charger key"): the Group with that
 * title opens and scrolls into view (ui/Components.kt Group). [then] is a step for that section to take once
 * ("test_mic": Settings, Voice starts the quick microphone test), kept apart so it outlives the scroll.
 * Settings' own search also names a row in the section, and the section this one sits in, if any (ui/SettingsSearch.kt);
 * in OV Oops also the option of a first view that is meant, by its name in StockFirst, and not the section behind "More".
 */
object SettingsFocus {
    data class Request(val group: String, val id: Long, val at: Long, val outer: String? = null, val dev: Boolean = false, val option: String? = null)

    /** How long a request may still be acted on (Settings has to be composed first). */
    const val FRESH_MS = 4_000L

    private val _flow = MutableStateFlow<Request?>(null)
    val flow: StateFlow<Request?> = _flow.asStateFlow()

    private val _then = MutableStateFlow<Pair<Request, String>?>(null)
    val then: StateFlow<Pair<Request, String>?> = _then.asStateFlow()

    private var nextId = 1L

    @Synchronized
    fun request(group: String, then: String? = null, now: Long = System.currentTimeMillis(), outer: String? = null, dev: Boolean = false, option: String? = null): Request {
        val r = Request(group, nextId++, now, outer, dev, option)
        _flow.value = r
        _then.value = then?.let { r to it }
        return r
    }

    /** Pure: [r] is for the section titled [title] and still fresh at [now]. */
    fun isFor(r: Request?, title: String, now: Long = System.currentTimeMillis()): Boolean =
        r != null && r.group.equals(title, ignoreCase = true) && now - r.at in 0..FRESH_MS

    /** Pure: [r] is for a section inside the one titled [title] (Adapter in Car data), which has to open first. */
    fun isInside(r: Request?, title: String, now: Long = System.currentTimeMillis()): Boolean =
        r?.outer != null && r.outer.equals(title, ignoreCase = true) && now - r.at in 0..FRESH_MS

    /** The Group opened for [r]. */
    fun done(r: Request) { _flow.compareAndSet(r, null) }

    /** The step [what] for section [title], taken once (null when there's none, it's for another section or stale). */
    fun takeThen(title: String, what: String, now: Long = System.currentTimeMillis()): Boolean {
        val p = _then.value ?: return false
        if (p.second != what || !p.first.group.equals(title, ignoreCase = true) || now - p.first.at !in 0..(FRESH_MS * 2)) return false
        return _then.compareAndSet(p, null)
    }
}

/**
 * Pure: which Settings sections (and "do:" buttons) this Nova actually draws. SettingsScreen draws its sections by
 * these same rules, and Help leaves out a button whose section isn't there (on a box without it the tap would just
 * close Help). A section not listed here is always drawn.
 */
object SettingsSections {
    /** Only on the Ocean's own head unit. */
    val ICC_ONLY = setOf("Wi-Fi", "Car's internet", "Dock position", "ABRP live data", "Driftwood while driving", "Start with the car",
        "Car buttons", "Fisker's launcher", "Automatic heated seats", "Charging", "Tires",
        "Close background apps", "Camping mode", "Sound", "Steering wheel", "Tell me what's open", "Car health", "Screen sleep time",
        "Driver warnings", "Regenerative braking", org.oceanlive.nova.icc.TurnCamera.TITLE)
    const val DRIVER_DISPLAY = "Driver display"
    /** Only without Nova hardware (an AI box or the head unit). */
    val NO_HARDWARE_ONLY = setOf("Driving side", "Motion effects", "Car data")
    /** Only when this Nova has the tab they set up. */
    val WITH_TAB = mapOf("Phone" to Tab.PHONE, "Chargers" to Tab.CHARGE, "Map" to Tab.NAVIGATE, "Route planner" to Tab.ROUTE, "Road view" to Tab.ROAD)
    /** "do:" buttons for the head unit alone (the tour, the drive check, the words beside the floating buttons). */
    val ICC_ONLY_DO = setOf("tour", "drive_check", "buttons")

    /** [cluster]: a second display is there, or the demo car runs (without Nova hardware or an ICC, "Driver display" needs one). */
    fun shown(title: String, hardware: Boolean, icc: Boolean, platformTabs: Collection<Tab>, cluster: Boolean = false): Boolean = when {
        title == DRIVER_DISPLAY -> hardware || icc || cluster
        title in ICC_ONLY -> icc
        title in NO_HARDWARE_ONLY -> !hardware
        else -> WITH_TAB[title]?.let { it in platformTabs } ?: true
    }

    /** Whether Help may show a button for [target] here. */
    fun available(target: HelpTarget, hardware: Boolean, icc: Boolean, platformTabs: Collection<Tab>, cluster: Boolean = false): Boolean = when (target) {
        is HelpTarget.Settings -> shown(target.group, hardware, icc, platformTabs, cluster)
        is HelpTarget.Do -> target.what !in ICC_ONLY_DO || icc
        is HelpTarget.OpenTab -> true          // tabs are checked against the dock's own list
    }
}

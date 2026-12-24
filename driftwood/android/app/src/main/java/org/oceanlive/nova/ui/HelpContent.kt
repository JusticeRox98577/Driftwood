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
    /** Settings, opened at this section. [then]: what to do there. */
    data class Settings(val section: SettingsSection, val then: String? = null) : HelpTarget
    /** A dock tab, by Tab's name ("NAVIGATE"). */
    data class OpenTab(val tab: String) : HelpTarget
    /** Something Nova does at once ("check_updates", "tour", "drive_check", "whos_driving", "try_voice"). */
    data class Do(val what: String) : HelpTarget
}

object HelpContent {
    const val ASSET = "help/nova_help.json"

    /** What a "do:" button may ask for; anything else (a newer asset in an older app) shows no button. */
    val DO = setOf("check_updates", "test_mic", "tour", "drive_check", "whos_driving", "try_voice")

    /** Pure: the asset's JSON as a [HelpDoc]. Bad entries are skipped, not fatal; a broken file gives an empty doc. */
    fun parse(json: String): HelpDoc {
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

    /** Pure: where the button [id] goes ("settings:voice": a section's id, "tab:NAVIGATE", "do:tour"), or null when unknown. */
    fun target(id: String): HelpTarget? {
        val (kind, what) = id.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } ?: return null
        if (what.isEmpty()) return null
        return when (kind) {
            "settings" -> SettingsSection.of(what)?.let { HelpTarget.Settings(it) }
            "tab" -> if (what.all { it.isUpperCase() || it == '_' }) HelpTarget.OpenTab(what) else null
            // the mic test lives in Settings, Voice: open it there and start the quick test
            "do" -> when (what) {
                "test_mic" -> HelpTarget.Settings(SettingsSection.VOICE, then = "test_mic")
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

    private val NOT_WORD = Regex("[^a-z0-9]+")
    private val NOT_WORD_OR_HYPHEN = Regex("[^a-z0-9-]+")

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

    /** The bundled guide (read once, then kept). Call off the main thread. */
    fun load(context: Context): HelpDoc = cached ?: runCatching {
        context.assets.open(ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
    }.map { parse(it) }.getOrElse { HelpDoc("Driftwood guide", emptyList()) }.also { if (it.sections.isNotEmpty()) cached = it }
}

/**
 * Asks Settings to open one of its sections (a Help button: "Voice settings", "Charger key"): that Group
 * opens and scrolls into view (ui/Components.kt Group). [then] is a step for that section to take once
 * ("test_mic": Settings, Voice starts the quick microphone test), kept apart so it outlives the scroll.
 * A section inside another one (SettingsSection.outer) opens that one first. The sections go by their ids, not their titles.
 */
object SettingsFocus {
    data class Request(val section: SettingsSection, val id: Long, val at: Long)

    /** How long a request may still be acted on (Settings has to be composed first). */
    const val FRESH_MS = 4_000L

    private val _flow = MutableStateFlow<Request?>(null)
    val flow: StateFlow<Request?> = _flow.asStateFlow()

    private val _then = MutableStateFlow<Pair<Request, String>?>(null)
    val then: StateFlow<Pair<Request, String>?> = _then.asStateFlow()

    private var nextId = 1L

    @Synchronized
    fun request(section: SettingsSection, then: String? = null, now: Long = System.currentTimeMillis()): Request {
        val r = Request(section, nextId++, now)
        _flow.value = r
        _then.value = then?.let { r to it }
        return r
    }

    /** Pure: [r] is recent enough to act on at [now]. */
    fun fresh(r: Request, now: Long = System.currentTimeMillis()): Boolean = now - r.at in 0..FRESH_MS

    /** Pure: [r] is for [section] and still fresh at [now]. */
    fun isFor(r: Request?, section: SettingsSection, now: Long = System.currentTimeMillis()): Boolean =
        r != null && r.section == section && fresh(r, now)

    /** Pure: [r] is for a section inside [section] (Adapter in Car data), which has to open first. */
    fun isInside(r: Request?, section: SettingsSection, now: Long = System.currentTimeMillis()): Boolean =
        r != null && r.section.outer == section && fresh(r, now)

    /** The Group opened for [r]. */
    fun done(r: Request) { _flow.compareAndSet(r, null) }

    /** The step [what] for [section], taken once (null when there's none, it's for another section or stale). */
    fun takeThen(section: SettingsSection, what: String, now: Long = System.currentTimeMillis()): Boolean {
        val p = _then.value ?: return false
        if (p.second != what || p.first.section != section || now - p.first.at !in 0..(FRESH_MS * 2)) return false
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
    val ICC_ONLY = setOf(SettingsSection.WIFI, SettingsSection.DOCK_POSITION, SettingsSection.ABRP, SettingsSection.DRIVING,
        SettingsSection.START_WITH_CAR, SettingsSection.CAR_BUTTONS, SettingsSection.FISKER_LAUNCHER, SettingsSection.HEATED_SEATS,
        SettingsSection.CHARGING, SettingsSection.TIRES, SettingsSection.BACKGROUND_APPS, SettingsSection.CAMPING)
    /** Only with Nova hardware. */
    val HARDWARE_ONLY = setOf(SettingsSection.DEMO, SettingsSection.SCREEN, SettingsSection.DRIFTWOOD_LINK, SettingsSection.THIS_DRIFTWOOD)
    /** Only without Nova hardware (an AI box or the head unit). */
    val NO_HARDWARE_ONLY = setOf(SettingsSection.DRIVING_SIDE, SettingsSection.MOTION, SettingsSection.CAR_DATA)
    /** Only when this Nova has the tab they set up. */
    val WITH_TAB = mapOf(SettingsSection.CHARGERS to Tab.CHARGE, SettingsSection.MAP to Tab.NAVIGATE,
        SettingsSection.ROUTE_PLANNER to Tab.ROUTE, SettingsSection.ROAD_VIEW to Tab.ROAD)
    /** "do:" buttons that About shows only on the head unit (the tour, the drive check). */
    val ICC_ONLY_DO = setOf("tour", "drive_check")

    /** [cluster]: a second display is there, or the demo car runs (without Nova hardware or an ICC, "Driver display" needs one). */
    fun shown(section: SettingsSection, hardware: Boolean, icc: Boolean, platformTabs: Collection<Tab>, cluster: Boolean = false): Boolean = when {
        section == SettingsSection.DRIVER_DISPLAY -> hardware || icc || cluster
        section in ICC_ONLY -> icc
        section in HARDWARE_ONLY -> hardware
        section in NO_HARDWARE_ONLY -> !hardware
        else -> WITH_TAB[section]?.let { it in platformTabs } ?: true
    }

    /** The page [section] is on. The dashcam's leftover clips (DashcamLeftover) stay under About while Developer options are off. */
    fun page(section: SettingsSection, dev: Boolean): SettingsCategory =
        if (section == SettingsSection.DASHCAM && !dev) SettingsCategory.UPDATES else section.category

    /**
     * What the start page of Settings lists: each category this Nova has a section for, in order, with the line that
     * says what is in it. Developer tools only on the head unit while [dev], Developer options, is on.
     */
    fun categories(hardware: Boolean, icc: Boolean, platformTabs: Collection<Tab>, cluster: Boolean, dev: Boolean): List<Pair<SettingsCategory, String>> =
        SettingsCategory.entries.filter { it != SettingsCategory.DEVELOPER || (icc && dev) }.mapNotNull { c ->
            val here = SettingsSection.entries.filter { it.category == c && it.outer == null && shown(it, hardware, icc, platformTabs, cluster) }
            if (here.isEmpty()) null
            else c to here.map { it.says }.filter { it.isNotEmpty() }.joinToString(", ").replaceFirstChar { it.uppercase() }
        }

    /** Whether Help may show a button for [target] here. */
    fun available(target: HelpTarget, hardware: Boolean, icc: Boolean, platformTabs: Collection<Tab>, cluster: Boolean = false): Boolean = when (target) {
        is HelpTarget.Settings -> shown(target.section, hardware, icc, platformTabs, cluster)
        is HelpTarget.Do -> target.what !in ICC_ONLY_DO || icc
        is HelpTarget.OpenTab -> true          // tabs are checked against the dock's own list
    }
}

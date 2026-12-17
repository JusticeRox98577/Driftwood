package org.oceanlive.nova.nav

import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.route.Place

/**
 * The place-search result list, shared by the Navigate and Route tabs. Nova never picks a search result by itself:
 * the list shows each place (name, address line, distance, a "web" badge when the smart search found it) in the
 * gateway's order (near ones first, far ones after, each marked), and the owner taps one, even when it is the only
 * one. Pure; unit-tested.
 */
object PlaceList {
    /** Beyond this a result is "far" (the gateway's FAR_KM): listed after the near ones, its distance says "away". */
    const val FAR_KM = 50.0
    /** A search still running after this long, for a business-like query, says "Searching the web…". */
    const val WEB_AFTER_MS = 1_500L

    /** Over the list when the gateway found one address at more than one map point (its note, if it sent none). */
    const val CONFLICT_NOTE = "This address has more than one map point. Pick the right one."

    /**
     * The small amber label on a result whose address has more than one map point ("2 map points"; the count of
     * conflicting results with the same name and address line in [all], at least 2), or null for an ordinary one.
     */
    fun conflictLabel(p: Place, all: List<Place>): String? {
        if (p.hit?.conflict != true) return null
        val n = all.count { it.hit?.conflict == true && it.name == p.name && it.detail == p.detail }
        return "${maxOf(2, n)} map points"
    }

    /** [conflictLabel] for the Navigate tab's list. */
    fun conflictLabel(p: NavPlace, all: List<NavPlace>): String? {
        if (p.hit?.conflict != true) return null
        return "${maxOf(2, all.count { it.hit?.conflict == true && it.name == p.name && it.label == p.label })} map points"
    }

    /**
     * Search results with their conflicting ones together (one address, more than one map point: the gateway sends
     * them side by side), so a reorder never parts them; the gateway's order kept otherwise.
     */
    fun keepConflictsTogether(list: List<Place>): List<Place> {
        val out = ArrayList<Place>(list.size)
        val done: MutableSet<Place> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        for (p in list) {
            if (done.contains(p)) continue
            if (p.hit?.conflict == true) {
                list.filter { it.hit?.conflict == true && it.name == p.name && it.detail == p.detail && !done.contains(it) }.forEach { out += it; done += it }
            } else { out += p; done += p }
        }
        return out
    }

    /** "2.4 mi", "800 m", or "312 mi away" for a far result, in the owner's units; null without a distance. */
    fun distanceText(km: Double?, imperial: Boolean, far: Boolean): String? {
        if (km == null || !km.isFinite()) return null
        val d = NavFormat.distance(km * 1000, imperial)
        return if (far) "$d away" else d
    }

    private val COORDS = Regex("^\\s*-?\\d{1,2}(\\.\\d+)?\\s*[,; ]\\s*-?\\d{1,3}(\\.\\d+)?\\s*$")
    // The gateway's classifyQuery (hardware/src/maps.ts), ported: postcodes, house-number patterns and street words.
    private val POSTCODES = listOf(
        Regex("^\\d{5}(-\\d{4})?$"), Regex("^[A-Za-z]\\d[A-Za-z][ -]?\\d[A-Za-z]\\d$"),
        Regex("^[A-Za-z]{1,2}\\d[A-Za-z\\d]?\\s*\\d[A-Za-z]{2}$"), Regex("^\\d{4}\\s?[A-Za-z]{2}$"),
        Regex("^\\d{3}[ -]?\\d{2,3}$"), Regex("^\\d{4,6}$"),
    )
    private val HOUSE_FIRST = Regex("^\\d+[A-Za-z]?([-/]\\d+[A-Za-z]?)?,?\\s+\\p{L}")
    private val HOUSE_LAST = Regex("\\p{L}{3,}\\s+\\d+[A-Za-z]?(\\s*[-/]\\s*\\d+)?(,|$)")
    private val WORDS_THEN_HOUSE = Regex("^(\\p{L}[\\p{L}'.-]*\\s+){2,}\\d+[A-Za-z]?(\\s*[-/]\\s*\\d+)?(,|$)")
    private val GLUED = Regex("(strasse|straße|str\\.|weg|allee|platz|gasse|straat|laan|gatan|vägen|veien|katu|vej|gade)\\b", RegexOption.IGNORE_CASE)
    private val STREET = Regex("(^|[\\s,])(" + listOf(
        "street", "st", "avenue", "ave", "av", "road", "rd", "boulevard", "blvd", "drive", "dr", "lane", "ln", "way", "court", "ct",
        "place", "pl", "terrace", "highway", "hwy", "parkway", "pkwy", "freeway", "route", "rte", "circle", "cir", "trail", "trl",
        "square", "sq", "crescent", "close", "pike", "turnpike", "expressway", "expy",
        "strasse", "straße", "str", "weg", "allee", "platz", "gasse", "ring", "damm", "chaussee",
        "rue", "chemin", "quai", "impasse", "allée",
        "calle", "avenida", "carrera", "via", "viale", "piazza", "corso", "rua", "praça",
        "laan", "straat", "gracht", "plein", "kade", "vej", "gade", "gata", "gatan", "vägen", "veien", "katu", "tie", "ulica", "ul",
    ).joinToString("|") + ")\\.?($|[\\s,])", RegexOption.IGNORE_CASE)

    /**
     * Whether the gateway sends [q] straight to its smart (web) search: a business or kind of place rather than an
     * address, postcode or coordinates. A port of the gateway's classifyQuery, for the waiting label and the "web
     * search wasn't used" note; the gateway decides (and an address that finds nothing also goes to the web search,
     * so how long the car waits doesn't depend on this: [waitsForWeb]).
     */
    fun likelyWeb(q: String): Boolean {
        val s = q.trim().replace(Regex("\\s+"), " ")
        if (s.length < 2 || COORDS.matches(s)) return false
        if (POSTCODES.any { it.matches(s) }) return false
        if (HOUSE_FIRST.containsMatchIn(s) || WORDS_THEN_HOUSE.containsMatchIn(s)) return false
        if (HOUSE_LAST.containsMatchIn(s) && STREET.containsMatchIn(s.replace(Regex("\\d+"), " "))) return false
        if (STREET.containsMatchIn(s) || GLUED.containsMatchIn(s)) {
            val words = s.split(Regex("[\\s,]+")).count { it.isNotEmpty() }
            if (s.contains(',') || s.any(Char::isDigit) || Regex("&| and | at ", RegexOption.IGNORE_CASE).containsMatchIn(s) || words <= 3) return false
        }
        return true
    }

    /**
     * Whether a search waits for the gateway's web search (and answers "still searching" rather than falling back to
     * Nominatim's free-text guess when it runs long): whenever the caller waits for it and the car has a position,
     * whatever the query looks like. The gateway may send any query there ("7-Eleven", or "Starbucks Main St" after
     * the address search finds nothing), so the car's guess at its choice never decides this.
     */
    fun waitsForWeb(hasPosition: Boolean, callerWaits: Boolean): Boolean = hasPosition && callerWaits

    /** The search button's text while a search runs: a business-like search says it is asking the web. */
    fun searchingLabel(q: String, elapsedMs: Long): String =
        if (likelyWeb(q) && elapsedMs >= WEB_AFTER_MS) "Searching the web…" else "Searching…"

    /** A line under the results when the gateway couldn't use its web search ([unavailable] is its reason). */
    fun note(unavailable: String?): String? = when (unavailable) {
        null, "" -> null
        "daily_limit", "car_daily", "rate_limited", "network" -> "Web search limit reached for today: showing map matches only."
        "budget" -> "Web search is paused this month: showing map matches only."
        "signin_required", "not_enabled", "blocked" -> "Web search isn't on for this account: showing map matches only."
        else -> "Web search didn't answer: showing map matches only."
    }

    /**
     * Search results with their distance measured from the car's own position [here] (the Route tab sends the gateway
     * a position rounded to 0.1°), far ones (> [FAR_KM]) after the near ones, the gateway's order kept otherwise.
     * Without a position the results stay as they came.
     */
    fun measured(list: List<Place>, here: LatLon?): List<Place> {
        if (here == null) return list
        val out = list.map { p ->
            if (p.hit == null) p
            else {
                val km = Geo.distanceKm(here, LatLon(p.lat, p.lon))
                p.copy(hit = p.hit.copy(km = km, far = km > FAR_KM))
            }
        }
        return keepConflictsTogether(out.filter { it.hit?.far != true } + out.filter { it.hit?.far == true })
    }
}

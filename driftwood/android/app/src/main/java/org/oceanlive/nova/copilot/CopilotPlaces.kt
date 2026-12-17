package org.oceanlive.nova.copilot

import org.json.JSONArray
import org.json.JSONObject
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import kotlin.math.roundToInt

/**
 * How the copilot's navigate_to and plan_route turn the driver's words into one place, without ever guessing: the
 * car searches (the map gateway's smart search for businesses), then [decide] either goes to the one place the words
 * clearly mean, or hands the candidates back to Claude (no coordinates: id, name, address, distance, direction) so it
 * asks the driver, who picks one by its id ("p2"). A place far from the car (over [FAR_KM]), or at an unknown
 * distance (no position), is always asked about, unless it is a town or region named as such on plan_route ("Chicago"
 * for a trip). Pure; unit-tested.
 */
object CopilotPlaces {
    /**
     * Further than this from the car, a place is confirmed with the driver first (the "routed me 300 miles away" bug).
     * The same line as the result lists' "away" ([org.oceanlive.nova.nav.PlaceList.FAR_KM]) and the gateway's FAR_KM.
     */
    const val FAR_KM = org.oceanlive.nova.nav.PlaceList.FAR_KM
    /** Results this close together are the same place (an entrance and the building, the web's and the map's copy). */
    const val SAME_PLACE_M = 300.0
    /** At most this many candidates go back to Claude (it reads them out). */
    const val MAX_CANDIDATES = 4

    /**
     * One search result as [decide] sees it. [own]: coordinates or one of the driver's favourites / recents.
     * [conflict]: the gateway found this address at more than one map point, far apart (never picked by itself).
     */
    data class Cand(
        val name: String,
        val label: String?,
        val lat: Double,
        val lon: Double,
        val km: Double?,
        val web: Boolean = false,
        val confidence: Double? = null,
        val category: String? = null,
        val own: Boolean = false,
        val conflict: Boolean = false,
    )

    sealed class Pick {
        /** Go to candidate [index] without asking. */
        data class Go(val index: Int) : Pick()
        /**
         * Ask the driver: [reason] "far" (the best match is far away), "several" (more than one fits), "no_position"
         * (the car's position is unknown, so nothing is known to be near) or "unverified" (the web search couldn't be
         * used and the only match is a map guess) or "conflict" (the address has more than one map point, far
         * apart, and the map can't tell which is right).
         */
        data class Ask(val reason: String) : Pick()
        object None : Pick()
    }

    private val TOWN_CLASSES = setOf("place", "boundary")

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** A town or region the query names ("Chicago", "Chicago, Illinois" for the result "Chicago"). */
    fun isTown(query: String, c: Cand): Boolean {
        if (c.category !in TOWN_CLASSES) return false
        val q = norm(query); val n = norm(c.name)
        return n.isNotEmpty() && (q == n || q.startsWith("$n "))
    }

    private fun same(a: Cand, b: Cand) = Geo.distanceKm(LatLon(a.lat, a.lon), LatLon(b.lat, b.lon)) * 1000 <= SAME_PLACE_M

    /**
     * Which of [cands] (nearest first, as the search ranked them) the driver's [query] means, or that Claude must ask.
     * Goes by itself only when there is no doubt: the driver's own place; the only match within [FAR_KM]; matches that
     * are all the same spot; a clear favourite (confidence at least 0.75 and 0.3 above the next); or a town named as
     * such (a far one only when [farTownOk], plan_route's trips). Everything else is asked: several near matches
     * ("Starbucks": which one?), only far ones, or ones at an unknown distance (no position: a candidate without a km
     * is never "near"). [webMissed]: the search was business-like and its web search didn't answer (only map guesses,
     * the free-text matching that caused the wrong-place report), so nothing goes by itself except the driver's own
     * place or a town named as such. Results with conflict (one address, more than one map point) are always asked
     * about ("conflict"), whatever else holds: the map's points disagree, so neither is known to be right.
     */
    fun decide(query: String, cands: List<Cand>, webMissed: Boolean = false, farTownOk: Boolean = true): Pick {
        if (cands.isEmpty()) return Pick.None
        val top = cands[0]
        if (top.own) return Pick.Go(0)
        if (cands.any { it.conflict }) return Pick.Ask("conflict")
        val near = cands.withIndex().filter { (_, c) -> c.km != null && c.km <= FAR_KM }
        if (near.isEmpty()) {
            val onlyTown = isTown(query, top) && cands.drop(1).none { isTown(query, it) && !same(it, top) }
            return when {
                // a town named as such at an unknown distance, or a far one for a trip
                onlyTown && (top.km == null || farTownOk) -> Pick.Go(0)
                top.km == null -> Pick.Ask("no_position")
                else -> Pick.Ask("far")
            }
        }
        val (i, best) = near[0]
        val others = near.drop(1).map { it.value }.filter { !same(it, best) }
        if (webMissed) {
            return if (isTown(query, best) && others.none { isTown(query, it) }) Pick.Go(i)
                   else Pick.Ask(if (others.isEmpty()) "unverified" else "several")
        }
        if (others.isEmpty()) return Pick.Go(i)
        if (isTown(query, best) && others.none { isTown(query, it) }) return Pick.Go(i)
        val bc = best.confidence ?: 0.5
        val next = others.maxOf { it.confidence ?: 0.5 }
        if (bc >= 0.75 && bc - next >= 0.3) return Pick.Go(i)
        return Pick.Ask("several")
    }

    /**
     * The tool result that asks the driver: each candidate with an id (from [idFor]), name and address as untrusted
     * map data, distance and direction from the car ([here]) in [units], far ones marked. [tool]: how Claude goes on
     * ("navigate_to" with charger_id, or "plan_route" with destination set to the id).
     */
    fun askJson(query: String, reason: String, cands: List<Cand>, here: LatLon?, units: String, tool: String, idFor: (Cand) -> String): JSONObject {
        val list = JSONArray()
        // the address's map points first, so every one of them is read out
        val shown = (if (reason == "conflict") cands.filter { it.conflict } + cands.filter { !it.conflict } else cands).take(MAX_CANDIDATES)
        for (c in shown) {
            val o = JSONObject().put("id", idFor(c)).put("name", CopilotTools.untrusted(c.name) ?: "place")
            CopilotTools.untrusted(c.label?.takeIf { it != c.name }, 90)?.let { o.put("address", it) }
            c.km?.let { o.put("distance_$units", CopilotTools.dist(it, units)) }
            if (here != null) o.put("direction", CopilotTools.compass(Geo.bearing(here, LatLon(c.lat, c.lon))))
            if (c.km != null && c.km > FAR_KM) o.put("far", true)
            if (c.web) o.put("found_by", "web search")
            if (c.conflict) o.put("same_address_other_point", true)
            list.put(o)
        }
        val how = if (tool == CopilotTools.PLAN_ROUTE) "call plan_route with destination set to its id (for example \"${idFor(shown[0])}\")"
                  else "call navigate_to with charger_id set to its id (for example \"${idFor(shown[0])}\")"
        val q = CopilotTools.untrusted(query, 60)
        val why = when (reason) {
            "far" -> "The closest match for \"$q\" is far from the car${cands[0].km?.let { " (about ${CopilotTools.dist(it, units).roundToInt()} $units)" } ?: ""}, so it may not be the place the driver means."
            "no_position" -> "Driftwood doesn't know where the car is right now, so it can't tell which match for \"$q\" is nearby."
            "unverified" -> "The web search couldn't be used for \"$q\", and the map's guess may not be the place the driver means."
            "conflict" -> "The map has more than one point for \"$q\" (the same address, ${cands.count { it.conflict }} places far apart), and it can't tell which is right. Give each one's distance and direction so the driver can tell them apart."
            else -> "Several places match \"$q\"."
        }
        return JSONObject().put("needs_choice", true).put("reason", reason)
            .put("message", "$why Nothing was started. Read the choices to the driver briefly (name, street, distance) and ask which one; then $how. If none is right, ask for the street or town.")
            .put("candidates", list).put("data_note", CopilotTools.THIRD_PARTY_NOTE)
    }
}

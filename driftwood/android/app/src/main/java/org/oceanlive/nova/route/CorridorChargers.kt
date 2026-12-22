package org.oceanlive.nova.route

import org.oceanlive.nova.charge.Charger
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.charge.Plug
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Chargers along a route, without the network: the Overpass corridor query (charge/ChargerData parses the reply),
 * projecting chargers onto the route, and pruning them to a few good candidates per stretch for the stop planner.
 */
object CorridorChargers {
    /** How far off the route a charger may be (straight line), km. */
    const val CORRIDOR_KM = 5.0
    /** What the searches ask for: the query line is rounded (up to ~0.8 km off), [project] then keeps [CORRIDOR_KM]. */
    const val SEARCH_KM = 6.0
    /** Each Overpass query covers this much route (smaller queries are kinder to the shared servers). */
    const val CHUNK_KM = 250.0
    /** Spacing of the query line's points along the route. */
    const val LINE_STEP_KM = 5.0
    /** Candidates kept per [BUCKET_KM] of route. */
    const val BUCKET_KM = 25.0
    const val PER_BUCKET = 3

    /**
     * The route cut into overlapping chunks, each a list of points every [stepKm], two at least. Rounded to ~1 km: the
     * line goes to the charger services and starts and ends where the trip does (PRIVACY.md); cache-friendly too.
     */
    fun chunks(p: RouteProfile, chunkKm: Double = CHUNK_KM, stepKm: Double = LINE_STEP_KM): List<List<LatLon>> {
        val total = p.totalKm
        val out = ArrayList<List<LatLon>>()
        var a = 0.0
        while (a < total - 1.0 || out.isEmpty()) {
            val b = if (a + chunkKm >= total - 1.0) total else a + chunkKm
            val pts = ArrayList<LatLon>()
            var km = a
            while (km < b) { val i = p.indexAt(km); pts.add(round(LatLon(p.lat[i], p.lon[i]))); km += stepKm }
            pts.add(round(if (b >= total) p.end else p.indexAt(b).let { LatLon(p.lat[it], p.lon[it]) }))
            // (only repeats in a row go: a road that comes back past the same spot keeps its way on from there)
            out.add(pts.filterIndexed { i, q -> i == 0 || q != pts[i - 1] }.let { if (it.size < 2) listOf(it[0], it[0]) else it })
            a = b
        }
        return out
    }

    private fun round(p: LatLon) = LatLon(Math.round(p.lat * 100) / 100.0, Math.round(p.lon * 100) / 100.0)

    /** The Overpass query for charging stations within [radiusM] of the line through [line]. */
    fun overpassQuery(line: List<LatLon>, radiusM: Int = (CORRIDOR_KM * 1000).toInt(), timeoutS: Int = 60): String {
        val coords = line.joinToString(",") { String.format(Locale.US, "%.3f,%.3f", it.lat, it.lon) }
        val a = "around:$radiusM,$coords"
        return "[out:json][timeout:$timeoutS];(node[amenity=charging_station]($a);way[amenity=charging_station]($a););out center tags 1500;"
    }

    /** A stable cache key for a chunk. */
    fun chunkKey(line: List<LatLon>): String = "c" + Integer.toHexString(line.joinToString(";") { "${it.lat},${it.lon}" }.hashCode()) +
        "_" + line.size

    /**
     * Where each charger meets the route. Chargers further than [maxOffKm] from every segment start are dropped.
     * Flat-earth distances (fine for a few km), coarse then fine search: ~chargers x segments / 10 operations.
     */
    fun project(chargers: List<Charger>, p: RouteProfile, maxOffKm: Double = CORRIDOR_KM): List<RouteCharger> {
        val n = p.size
        if (n == 0) return emptyList()
        val kmPerDegLat = 111.2
        val out = ArrayList<RouteCharger>()
        val seen = HashSet<String>()
        for (c in chargers) {
            if (!seen.add(c.id)) continue
            val kx = kmPerDegLat * cos(Math.toRadians(c.lat))
            fun d2(i: Int): Double { val dy = (p.lat[i] - c.lat) * kmPerDegLat; val dx = (p.lon[i] - c.lon) * kx; return dx * dx + dy * dy }
            var best = -1; var bestD = Double.MAX_VALUE
            var i = 0
            while (i < n) { val d = d2(i); if (d < bestD) { bestD = d; best = i }; i += 8 }
            // The coarse pass can only be off by the 8-segment stride (8 km): refine around it, and around the end.
            if (sqrt(bestD) > maxOffKm + 8.0) continue
            for (j in maxOf(0, best - 8)..minOf(n - 1, best + 8)) { val d = d2(j); if (d < bestD) { bestD = d; best = j } }
            val off = sqrt(bestD)
            if (off > maxOffKm) continue
            out.add(RouteCharger(c, p.startKm[best], off))
        }
        return out.sortedBy { it.kmAlong }
    }

    /**
     * DC networks whose sites are fast chargers with CCS even when OpenStreetMap has no power or socket tags (common in
     * the US: many Electrify America or EVgo sites carry only a name and operator; in Europe Ionity, Fastned...). Not
     * Tesla in North America (NACS, no Supercharger access for the Ocean; in Europe most Superchargers take CCS2 cars)
     * and not plain ChargePoint (mostly AC). The same list as hardware/src/stopplan.ts DC_NETWORKS.
     */
    val DC_NETWORKS = listOf(
        "electrify america", "electrify canada", "evgo", "ionna", "francis energy", "rivian adventure", "rivian charging",
        "mercedes-benz high-power", "mercedes-benz hpc", "mercedes benz high power", "pilot", "flying j", "love's", "loves travel",
        "bp pulse", "circle k", "walmart", "sam's club", "ev connect fast", "shell recharge fast", "petro-canada", "flo fast",
        // Europe
        "ionity", "fastned", "allego", "enbw", "aral pulse", "instavolt", "gridserve", "electra", "atlante", "zunder",
        "powerdot", "e.on", "clever", "ewe go", "osprey", "tesla supercharger",
    )

    /** Pure: roughly Europe, where most Superchargers are open to CCS2 cars. */
    fun inEurope(lat: Double, lon: Double): Boolean = lat in 34.0..72.0 && lon in -25.0..45.0

    /** Pure: [name] in [text] as a whole word or phrase ("electra" isn't in "electrify", "pilot" isn't in "autopilot"). */
    fun hasName(text: String, name: String): Boolean {
        fun word(i: Int) = i in text.indices && text[i].isLetterOrDigit()
        var at = text.indexOf(name)
        while (at >= 0) {
            if (!word(at - 1) && !word(at + name.length)) return true
            at = text.indexOf(name, at + 1)
        }
        return false
    }

    /** Pure: a station with neither power nor plugs tagged whose name or operator is a [DC_NETWORKS] network: maybe DC. */
    fun maybeDc(c: Charger): Boolean {
        if (c.maxKw != null || c.plugs.isNotEmpty()) return false
        val text = listOfNotNull(c.name, c.operator).joinToString(" ").lowercase(Locale.US)
        if (("tesla" in text || "supercharger" in text) && !inEurope(c.lat, c.lon)) return false
        return DC_NETWORKS.any { hasName(text, it) }
    }

    /** Assumed power of a [maybeDc] station (the stop planner plans it at this and says the power isn't listed). */
    const val MAYBE_DC_KW = 50.0
    /** A maybe-DC station is kept only when no known DC charger is within this many km along the route. */
    const val MAYBE_NEAR_KM = 10.0

    /** Fit for the Ocean on a road trip: DC, fast enough, public, working, a CCS plug (or no plug data). */
    fun usable(c: Charger, minKw: Double): Boolean {
        if (!c.dcFast && !maybeDc(c)) return false
        if ((c.maxKw ?: 50.0) < minKw) return false
        if (c.operational == false) return false
        val access = c.access?.lowercase()
        if (access != null && access in setOf("private", "no", "permissive_no", "employees", "residents", "delivery")) return false
        // The Ocean charges on CCS. A NACS-only (Tesla) site without CCS can't be used without an adapter.
        if (c.plugs.isNotEmpty() && Plug.CCS !in c.plugs) return false
        return true
    }

    /**
     * Keeps the best [perBucket] usable chargers in every [bucketKm] of route: known DC chargers first (fastest, then
     * closest to the road), then [maybeDc] ones, each only when no known DC charger is within [MAYBE_NEAR_KM] along
     * the route. Bounds the stop planner's work (a 1000 km route gives at most ~120 candidates).
     */
    fun prune(list: List<RouteCharger>, minKw: Double, bucketKm: Double = BUCKET_KM, perBucket: Int = PER_BUCKET): List<RouteCharger> {
        val ok = list.filter { usable(it.charger, minKw) }
        val known = ok.filter { !maybeDc(it.charger) }
        val maybe = ok.filter { m -> maybeDc(m.charger) && known.none { kotlin.math.abs(it.kmAlong - m.kmAlong) <= MAYBE_NEAR_KM } }
        return (known + maybe)
            .groupBy { (it.kmAlong / bucketKm).toInt() }
            .flatMap { (_, g) ->
                g.sortedWith(compareBy<RouteCharger> { maybeDc(it.charger) }.thenByDescending { minOf(it.kw, 250.0) }.thenBy { it.offKm })
                    .take(perBucket)
            }
            .sortedBy { it.kmAlong }
    }
}

/**
 * How the search for chargers along a route went, for the plan's notes: [OK] every stretch answered; [PARTIAL] some
 * stretches have no data ([missing] of [total]); [FAILED] none answered, so "no charger found" would be untrue.
 * [skipped]: the trip needed no search.
 */
data class ChargerSearch(
    val status: Status = Status.OK,
    val missing: Int = 0,
    val total: Int = 0,
    val outOfTime: Boolean = false,
    val truncated: Boolean = false,
    val skipped: Boolean = false,
) {
    enum class Status { OK, PARTIAL, FAILED }

    companion object {
        val SKIPPED = ChargerSearch(skipped = true)

        /**
         * Pure: the status of a search over [total] stretches of which [missing] have no or only partial data, [failed]
         * of them none at all from any source (FAILED only when every stretch failed).
         */
        fun of(total: Int, missing: Int, outOfTime: Boolean = false, truncated: Boolean = false, failed: Int = missing): ChargerSearch = ChargerSearch(
            status = when {
                total > 0 && failed >= total -> Status.FAILED
                missing > 0 || outOfTime -> Status.PARTIAL
                else -> Status.OK
            },
            missing = missing, total = total, outOfTime = outOfTime, truncated = truncated)
    }
}

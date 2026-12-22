package org.oceanlive.nova.charge

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The charger map's data, without Android: the model, parsing the OpenStreetMap Overpass and Open Charge Map replies,
 * distances and the on-disk cache. Kept free of android.* so the unit tests run it as it is (org.json is the real
 * library in tests). Chargers.kt does the network, location and state on top of this.
 */

/** A plug type, in the order the chips show them. [dc]: a DC fast-charging connector. TESLA_AC: Tesla's destination posts. */
enum class Plug(val label: String, val dc: Boolean) {
    CCS("CCS", true), NACS("NACS", true), CHADEMO("CHAdeMO", true), TYPE2("Type 2", false), TYPE1("Type 1", false), TESLA_AC("Tesla AC", false);
}

/** A latitude/longitude in degrees. */
data class LatLon(val lat: Double, val lon: Double)

/** One public charging station. */
data class Charger(
    val id: String,
    val lat: Double,
    val lon: Double,
    val name: String,
    val operator: String? = null,
    /** The highest output of any of its connectors, kW; null if nobody tagged it. */
    val maxKw: Double? = null,
    val plugs: List<Plug> = emptyList(),
    /** How many cars can charge at once. */
    val capacity: Int? = null,
    /** OSM access=* (yes, customers, private...). */
    val access: String? = null,
    /** true paid, false free, null unknown. */
    val fee: Boolean? = null,
    val openingHours: String? = null,
    val address: String? = null,
    /** Live status from Open Charge Map ("Operational", "Not Operational"...), when known. */
    val status: String? = null,
    val operational: Boolean? = null,
    val source: String = "osm",
) {
    val pos get() = LatLon(lat, lon)

    /** A DC fast charger: 40 kW or more, or (with no kW tagged) a DC connector. Never one with only AC plugs (43 kW Type 2). */
    val dcFast: Boolean get() = (plugs.isEmpty() || plugs.any { it.dc }) && (maxKw?.let { it >= 40.0 } ?: plugs.any { it.dc })

    /** As far as the data says: working, and open to the public. */
    val inService: Boolean get() = operational != false && (access == null || access.lowercase() !in NOT_PUBLIC)

    /**
     * Fit for Driftwood to pick by itself for the Ocean (voice, the copilot): in service, at least [minKw], and a plug the
     * car takes (or no plug data). With [fast], or from 40 kW, that is DC on CCS: not a NACS-only or CHAdeMO-only site.
     */
    fun fits(fast: Boolean, minKw: Double = 0.0): Boolean {
        if (!inService) return false
        if (minKw > 0 && !(maxKw?.let { it >= minKw } ?: (dcFast && minKw <= 50))) return false
        if (fast || minKw >= 40) return dcFast && (plugs.isEmpty() || Plug.CCS in plugs)
        return plugs.isEmpty() || plugs.any { it == Plug.CCS || it == Plug.TYPE2 || it == Plug.TYPE1 }
    }

    /** Text to copy or share: the address, else the name and coordinates. */
    val addressOrCoords: String
        get() = address ?: "$name, " + String.format(Locale.US, "%.5f, %.5f", lat, lon)

    private companion object {
        val NOT_PUBLIC = setOf("private", "no", "permissive_no", "employees", "residents", "delivery")
    }
}

/** A charger with its distance (km) and bearing (degrees from north) from the car. */
data class NearCharger(val charger: Charger, val km: Double, val bearing: Double)

object Geo {
    private const val R_KM = 6371.0088

    fun distanceKm(a: LatLon, b: LatLon): Double {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1; val dl = Math.toRadians(b.lon - a.lon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * R_KM * asin(min(1.0, sqrt(h)))
    }

    fun bearing(a: LatLon, b: LatLon): Double {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat); val dl = Math.toRadians(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** km east and north of [origin] (flat projection: fine for the few tens of km the map shows). */
    fun offsetKm(origin: LatLon, p: LatLon): Pair<Double, Double> {
        val east = Math.toRadians(p.lon - origin.lon) * R_KM * cos(Math.toRadians(origin.lat))
        val north = Math.toRadians(p.lat - origin.lat) * R_KM
        return east to north
    }

    /** [list] with distances from [here], nearest first. */
    fun sortByDistance(list: List<Charger>, here: LatLon): List<NearCharger> =
        list.map { NearCharger(it, distanceKm(here, it.pos), bearing(here, it.pos)) }.sortedBy { it.km }

    /** A round length for a scale bar no longer than [maxKm]: 1, 2 or 5 times a power of ten. */
    fun niceScale(maxKm: Double): Double {
        if (maxKm <= 0) return 0.0
        var p = 1e-3
        while (p * 10 <= maxKm) p *= 10
        return listOf(5.0, 2.0, 1.0).map { it * p }.first { it <= maxKm }
    }
}

object ChargerParse {
    private val multiplier = Regex("^\\s*\\d+\\s*[x×*]\\s*", RegexOption.IGNORE_CASE)
    private val number = Regex("(\\d+(?:[.,]\\d+)?)\\s*(mw|kva|kw|w|v|a)?", RegexOption.IGNORE_CASE)
    /** Between listed values: ; / | or a comma followed by a space ("22 kW, 50 kW"); "7,4" is a decimal comma. */
    private val separator = Regex("[;/|]|,\\s")

    /**
     * A power tag as kW: "50 kW", "22kW", "7,4 kW", "2x150 kW", "50000 W", "11 kW;22 kW" (the highest), "150" (kW;
     * a bare number over 1000 is taken as W). Volts and amps ("400 V 32 A") are not power, and a number without a unit
     * counts only when it is the whole value. Null when it isn't a plausible charger power (1-1000 kW).
     */
    fun kw(value: String?): Double? {
        if (value.isNullOrBlank()) return null
        var best: Double? = null
        for (part in value.split(separator)) {
            val text = part.replace(multiplier, "").trim()
            for (m in number.findAll(text)) {
                val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
                val kw = when (m.groupValues[2].lowercase()) {
                    "mw" -> v * 1000
                    "kw", "kva" -> v
                    "w" -> v / 1000
                    "v", "a" -> continue
                    else -> if (m.value != text) continue else if (v > 1000) v / 1000 else v
                }
                if (kw in 1.0..1000.0) best = max(best ?: 0.0, kw)
            }
        }
        return best
    }

    /** The plug an OSM socket:<type> name stands for, or null for ones Nova doesn't list (schuko, cee...). */
    fun plugOfSocket(type: String): Plug? = when (type.lowercase()) {
        "type2_combo", "type1_combo", "ccs", "tesla_supercharger_ccs" -> Plug.CCS
        "chademo" -> Plug.CHADEMO
        "type2", "type2_cable", "type2_socket" -> Plug.TYPE2
        "type1", "type1_cable", "j1772" -> Plug.TYPE1
        "nacs", "j3400", "tesla_supercharger" -> Plug.NACS
        "tesla_destination" -> Plug.TESLA_AC    // a wall connector (11-22 kW), not a Supercharger
        else -> null
    }

    /** A connector named in free text (Open Charge Map's titles). */
    fun plugOfTitle(title: String?): Plug? {
        val t = title?.lowercase() ?: return null
        return when {
            "ccs" in t || "combo" in t -> Plug.CCS
            "chademo" in t -> Plug.CHADEMO
            "nacs" in t || "j3400" in t || "tesla" in t -> Plug.NACS
            "type 2" in t || "mennekes" in t || "iec 62196-2" in t -> Plug.TYPE2
            "type 1" in t || "j1772" in t -> Plug.TYPE1
            else -> null
        }
    }

    /** Plugs and the highest kW from an OSM element's tags. */
    fun plugsAndKw(tags: Map<String, String>): Pair<List<Plug>, Double?> {
        val plugs = sortedSetOf<Plug>()
        var kw: Double? = null
        for ((k, v) in tags) {
            if (!k.startsWith("socket:")) continue
            val parts = k.split(':')
            val plug = plugOfSocket(parts.getOrElse(1) { "" })
            when {
                parts.size == 2 -> if (plug != null && v.trim().lowercase() !in setOf("no", "0")) plugs += plug
                parts.size == 3 && parts[2] == "output" -> kw(v)?.let { o ->
                    kw = max(kw ?: 0.0, o)
                    if (plug != null) plugs += plug
                }
            }
        }
        if (kw == null) kw = kw(tags["charging_station:output"]) ?: kw(tags["maxpower"]) ?: kw(tags["output"])
        return plugs.toList() to kw
    }

    private fun JSONObject.tags(): Map<String, String> {
        val t = optJSONObject("tags") ?: return emptyMap()
        val out = HashMap<String, String>()
        for (k in t.keys()) out[k] = t.optString(k)
        return out
    }

    private fun address(t: Map<String, String>): String? {
        val street = listOfNotNull(t["addr:street"], t["addr:housenumber"]).joinToString(" ").ifBlank { null }
        val town = listOfNotNull(t["addr:postcode"], t["addr:city"]).joinToString(" ").ifBlank { null }
        return listOfNotNull(street, town).joinToString(", ").ifBlank { null } ?: t["addr:full"]
    }

    /** The chargers in an Overpass reply ("[out:json]", nodes and ways "out center tags"). Bad elements are skipped. */
    fun overpass(body: String): List<Charger> {
        val els = JSONObject(body).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<Charger>(els.length())
        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            val c = e.optJSONObject("center")
            val lat = if (e.has("lat")) e.optDouble("lat") else c?.optDouble("lat") ?: Double.NaN
            val lon = if (e.has("lon")) e.optDouble("lon") else c?.optDouble("lon") ?: Double.NaN
            if (lat.isNaN() || lon.isNaN()) continue
            val t = e.tags()
            if (t["amenity"] != null && t["amenity"] != "charging_station") continue
            val (plugs, kw) = plugsAndKw(t)
            val op = t["operator"] ?: t["network"] ?: t["brand"]
            out += Charger(
                id = "osm:${e.optString("type", "node")}/${e.optLong("id")}",
                lat = lat, lon = lon,
                name = t["name"] ?: t["brand"] ?: op ?: "Charging station",
                operator = op,
                maxKw = kw, plugs = plugs,
                capacity = t["capacity"]?.trim()?.toIntOrNull(),
                access = t["access"],
                fee = when (t["fee"]?.lowercase()) { "yes" -> true; "no" -> false; else -> null },
                openingHours = t["opening_hours"],
                address = address(t),
            )
        }
        return out
    }

    /**
     * The chargers in an Overpass reply, or null when it isn't a good one: not JSON (an HTML error page from a mirror),
     * or a "remark" saying the query failed (Overpass answers 200 with "runtime error: Query timed out" and empty or
     * partial elements). Such a reply must not be cached or trusted as "no chargers here".
     */
    fun overpassOrNull(body: String): List<Charger>? {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val remark = o.optString("remark", "")
        if (remark.contains("error", ignoreCase = true) || remark.contains("timed out", ignoreCase = true)) return null
        if (!o.has("elements")) return null
        return runCatching { overpass(body) }.getOrNull()
    }

    /** Several Overpass replies as one: every element once. Only for replies [overpassOrNull] could read. */
    fun joinOverpass(bodies: List<String>): String {
        if (bodies.size == 1) return bodies[0]
        val seen = HashSet<String>()
        val all = JSONArray()
        for (b in bodies) {
            val els = JSONObject(b).optJSONArray("elements") ?: continue
            for (i in 0 until els.length()) {
                val e = els.optJSONObject(i) ?: continue
                if (seen.add("${e.optString("type")}/${e.optLong("id")}")) all.put(e)
            }
        }
        return JSONObject().put("elements", all).toString()
    }

    /** The chargers in an Open Charge Map /v3/poi reply (compact=false, verbose=false). */
    fun openChargeMap(body: String): List<Charger> {
        val arr = JSONArray(body)
        val out = ArrayList<Charger>(arr.length())
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val a = p.optJSONObject("AddressInfo") ?: continue
            val lat = a.optDouble("Latitude"); val lon = a.optDouble("Longitude")
            if (lat.isNaN() || lon.isNaN()) continue
            val plugs = sortedSetOf<Plug>()
            var kw: Double? = null
            p.optJSONArray("Connections")?.let { cs ->
                for (j in 0 until cs.length()) {
                    val c = cs.optJSONObject(j) ?: continue
                    plugOfTitle(c.optJSONObject("ConnectionType")?.optString("Title"))?.let { plugs += it }
                    val k = c.optDouble("PowerKW")
                    if (!k.isNaN() && k in 1.0..1000.0) kw = max(kw ?: 0.0, k)
                }
            }
            val status = p.optJSONObject("StatusType")
            val street = a.optString("AddressLine1").ifBlank { null }
            val town = listOf(a.optString("Postcode"), a.optString("Town")).filter { it.isNotBlank() && it != "null" }
                .joinToString(" ").ifBlank { null }
            val op = p.optJSONObject("OperatorInfo")?.optString("Title")?.takeIf { it.isNotBlank() && !it.startsWith("(Unknown") }
            out += Charger(
                id = "ocm:${p.optLong("ID")}",
                lat = lat, lon = lon,
                name = a.optString("Title").ifBlank { op ?: "Charging station" },
                operator = op,
                maxKw = kw, plugs = plugs.toList(),
                capacity = p.optInt("NumberOfPoints", 0).takeIf { it > 0 },
                address = listOfNotNull(street, town).joinToString(", ").ifBlank { null },
                status = status?.optString("Title")?.ifBlank { null },
                operational = if (status != null && status.has("IsOperational") && !status.isNull("IsOperational"))
                    status.optBoolean("IsOperational") else null,
                source = "ocm",
            )
        }
        return out
    }

    /**
     * OSM chargers with Open Charge Map's added: an OCM site within [matchM] metres of an OSM one gives it its live
     * status and fills what OSM lacks (kW, plugs, operator, address); the others are added as they are.
     */
    fun merge(osm: List<Charger>, ocm: List<Charger>, matchM: Double = 60.0): List<Charger> {
        val used = HashSet<String>()
        val merged = osm.map { o ->
            val m = ocm.filter { it.id !in used }.minByOrNull { Geo.distanceKm(o.pos, it.pos) }
                ?.takeIf { Geo.distanceKm(o.pos, it.pos) * 1000 <= matchM } ?: return@map o
            used += m.id
            o.copy(
                maxKw = o.maxKw ?: m.maxKw,
                plugs = (o.plugs + m.plugs).distinct().sorted(),
                operator = o.operator ?: m.operator,
                address = o.address ?: m.address,
                capacity = o.capacity ?: m.capacity,
                status = m.status, operational = m.operational,
            )
        }
        return merged + ocm.filter { it.id !in used }
    }
}

/**
 * Replies saved on disk per area (one file a ~11 km square), so the ICC asks Overpass at most once a day for where it
 * is. A file is one header line ("v1 savedAt lat lon radiusKm") and the raw reply.
 */
class ChargerCache(private val dir: File) {
    data class Entry(val savedAt: Long, val lat: Double, val lon: Double, val radiusKm: Double, val body: String)

    /**
     * Saves [body]. The header keeps the centre of [at]'s ~0.1-degree square, not the car's own fix, so the cache isn't
     * a log of where the car was. Never throws: false when the disk is full (the caller just keeps the reply in memory).
     */
    fun save(key: String, savedAt: Long, at: LatLon, radiusKm: Double, body: String): Boolean {
        val tmp = File(dir, "$key.tmp")
        return try {
            dir.mkdirs()
            val f = File(dir, "$key.json")
            val c = squareCentre(at)
            tmp.writeText(String.format(Locale.US, "v1 %d %.2f %.2f %.1f\n", savedAt, c.lat, c.lon, radiusKm) + body)
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) error("rename") }
            true
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            false
        }
    }

    fun load(key: String): Entry? = read(File(dir, "$key.json"), header = false)

    /** The header only (when and where it was saved, its radius); the body is left on disk. */
    fun header(key: String): Entry? = read(File(dir, "$key.json"), header = true)

    /**
     * The saved area of [prefix] ("osm" / "ocm": the two reply formats differ) whose centre is nearest [at], within
     * [maxKm] and passing [accept] (e.g. still fresh, or covering the car). Reads headers only to choose.
     */
    fun nearest(
        at: LatLon, maxKm: Double, prefix: String = "osm", body: Boolean = true,
        accept: (Entry, Double) -> Boolean = { _, _ -> true },
    ): Pair<String, Entry>? {
        val files = dir.listFiles { f -> f.name.startsWith(prefix + "_") && f.name.endsWith(".json") } ?: return null
        val best = files.mapNotNull { f -> read(f, header = true)?.let { e -> Triple(f, e, Geo.distanceKm(at, LatLon(e.lat, e.lon))) } }
            .filter { it.third <= maxKm && accept(it.second, it.third) }.minByOrNull { it.third } ?: return null
        val e = if (body) read(best.first, header = false) ?: return null else best.second
        return best.first.name.removeSuffix(".json") to e
    }

    /**
     * Removes files older than [maxAgeMs], leftover temporary files, and all but the newest [maxFiles] files / [maxBytes]
     * in all (the disk is small). Never throws.
     */
    fun prune(now: Long, maxAgeMs: Long = 14 * DAY, maxFiles: Int = 24, maxBytes: Long = 8L shl 20) {
        runCatching {
            val files = dir.listFiles() ?: return
            val dated = files.map { it to (read(it, header = true)?.savedAt ?: 0L) }.sortedByDescending { it.second }
            var bytes = 0L
            dated.forEachIndexed { i, (f, t) ->
                bytes += f.length()
                if (i >= maxFiles || bytes > maxBytes || now - t > maxAgeMs || f.name.endsWith(".tmp")) f.delete()
            }
        }
    }

    private fun read(f: File, header: Boolean): Entry? = runCatching {
        if (!f.isFile) return null
        f.bufferedReader().use { r ->
            val h = r.readLine()?.split(' ') ?: return null
            if (h.size < 5 || h[0] != "v1") return null
            Entry(h[1].toLong(), h[2].toDouble(), h[3].toDouble(), h[4].toDouble(), if (header) "" else r.readText())
        }
    }.getOrNull()

    companion object {
        const val DAY = 24 * 60 * 60 * 1000L

        /** Whether a reply saved at [savedAt] is still good at [now] (one from the "future", a clock jump, isn't). */
        fun fresh(savedAt: Long, now: Long, ttlMs: Long): Boolean = now >= savedAt && now - savedAt < ttlMs

        /** The centre of the ~0.1-degree square [at] is in (what the cache keeps instead of the fix). */
        fun squareCentre(at: LatLon): LatLon =
            LatLon((kotlin.math.floor(at.lat * 10) + 0.5) / 10, (kotlin.math.floor(at.lon * 10) + 0.5) / 10)

        /** [at] rounded to 0.01 degree (~1 km): what is sent to the servers for a 25-80 km search. */
        fun coarse(at: LatLon): LatLon =
            LatLon(kotlin.math.round(at.lat * 100) / 100, kotlin.math.round(at.lon * 100) / 100)

        /** The cache key of the ~0.1-degree square [at] is in. */
        fun key(prefix: String, at: LatLon): String =
            String.format(Locale.US, "%s_%d_%d", prefix, kotlin.math.floor(at.lat * 10).toLong(), kotlin.math.floor(at.lon * 10).toLong())
                .replace('-', 'm')
    }
}

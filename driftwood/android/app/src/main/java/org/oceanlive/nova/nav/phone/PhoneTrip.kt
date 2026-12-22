package org.oceanlive.nova.nav.phone

import org.json.JSONArray
import org.json.JSONObject

/** A place in a trip from the phone. */
data class PhonePlace(val name: String, val lat: Double, val lon: Double)

/**
 * A charging stop the owner picked on the phone. [kw]: the charger's power, if listed. The est_* figures are the
 * server's estimate for the phone's screen only: the car works out its own charge-to % (owner's choice).
 */
data class PhoneStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val chargerId: String?,
    val kw: Double?,
    val kmFromStart: Double?,
    val estArrivePct: Double?,
    val estChargeToPct: Double?,
)

/**
 * A trip planned in the Ocean Live app or on the web page (hardware/src/trip.ts, trip JSON v1), as the car's poll
 * received it: the server's id and version, its status, and the trip itself. [origin] null: start from wherever the
 * car is. [eco]: the Eco route ("eco" profile), else the fastest.
 */
data class PhoneTrip(
    val id: String,
    val version: Int,
    val status: String,
    val name: String,
    val origin: PhonePlace?,
    val destination: PhonePlace,
    val eco: Boolean,
    val stops: List<PhoneStop>,
    val startSocPct: Double?,
    val reservePct: Double?,
    val plannedKm: Double?,
    val plannedMin: Double?,
) {
    /** The ETag the server sends for this version (without quotes): "<id>.<version>". */
    val etag: String get() = "$id.$version"

    companion object {
        const val MAX_STOPS = 5
        const val MAX_NAME = 120
        private val ID = Regex("^[A-Za-z0-9_-]{22}$")
        private val CHARGER_ID = Regex("^(?:(?:node|way|relation)/\\d{1,15}|ocm/\\d{1,12})$")
        /** Control characters and the direction-override / isolate characters, removed from names (as the server does). */
        private val BAD_CHARS = Regex("[\\p{Cc}\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")

        /**
         * Pure: a server reply `{trip: {id, version, status, trip: <v1>}}` (or the inner object itself) as a trip, applying
         * the server's rules again (trip.ts validateTrip). Null for anything malformed; never throws.
         */
        fun parse(text: String?): PhoneTrip? = runCatching {
            val o = JSONObject(text ?: return null)
            parse(o.optJSONObject("trip")?.takeIf { it.has("id") } ?: o)
        }.getOrNull()

        /** Pure: the device label the server stored with the trip in [text] when a car took it, or null. */
        fun takenBy(text: String?): String? = runCatching {
            val o = JSONObject(text ?: return null).getJSONObject("trip")
            if (o.isNull("taken_by")) null else o.optString("taken_by")
        }.getOrNull()

        fun parse(o: JSONObject): PhoneTrip? = runCatching { parseOrThrow(o) }.getOrNull()

        private class Bad : Exception()

        private fun parseOrThrow(o: JSONObject): PhoneTrip {
            val id = o.optString("id")
            if (!ID.matches(id)) throw Bad()
            val version = o.opt("version").let { if (it is Number && it.toDouble() == Math.floor(it.toDouble())) it.toInt() else throw Bad() }
            if (version < 0) throw Bad()
            val status = o.optString("status", "ready")
            val t = o.optJSONObject("trip") ?: throw Bad()
            if (t.has("v") && !t.isNull("v") && t.opt("v").let { it !is Number || it.toInt() != 1 }) throw Bad()
            val destination = place(t.opt("destination"), "Destination") ?: throw Bad()
            val origin = if (t.isNull("origin") || !t.has("origin")) null else place(t.opt("origin"), "Start") ?: throw Bad()
            val eco = when (t.opt("profile")) {
                null, JSONObject.NULL, "fastest" -> false
                "eco" -> true
                else -> throw Bad()
            }
            val raw = if (t.isNull("stops") || !t.has("stops")) JSONArray() else t.optJSONArray("stops") ?: throw Bad()
            if (raw.length() > MAX_STOPS) throw Bad()
            val stops = (0 until raw.length()).map { i ->
                val s = raw.optJSONObject(i) ?: throw Bad()
                val p = place(s, "Stop ${i + 1}") ?: throw Bad()
                val cid = if (s.isNull("charger_id") || !s.has("charger_id")) null else s.opt("charger_id")
                if (cid != null && (cid !is String || !CHARGER_ID.matches(cid))) throw Bad()
                PhoneStop(p.name, p.lat, p.lon, cid as String?, num(s, "kw", 1.0, 1000.0),
                    num(s, "km_from_start", 0.0, 20_000.0), num(s, "est_arrive_pct", -100.0, 100.0), num(s, "est_charge_to_pct", 10.0, 100.0))
            }
            val planned = t.optJSONObject("planned")
            return PhoneTrip(id, version, status, cleanName(t.opt("name"), destination.name), origin, destination, eco, stops,
                num(t, "start_soc_pct", 1.0, 100.0), num(t, "reserve_pct", 0.0, 50.0),
                planned?.let { num(it, "km", 0.0, 20_000.0) }, planned?.let { num(it, "min", 0.0, 30_000.0) })
        }

        /** A name as plain text: control and direction characters removed, trimmed, at most [MAX_NAME] characters. */
        fun cleanName(v: Any?, fallback: String): String {
            val s = (v as? String)?.replace(BAD_CHARS, "")?.trim()?.take(MAX_NAME)?.trim()
            return if (s.isNullOrEmpty()) fallback else s
        }

        private fun place(v: Any?, fallback: String): PhonePlace? {
            val o = v as? JSONObject ?: return null
            val lat = o.opt("lat") as? Number ?: return null
            val lon = o.opt("lon") as? Number ?: return null
            val la = lat.toDouble(); val lo = lon.toDouble()
            if (!la.isFinite() || !lo.isFinite() || la !in -90.0..90.0 || lo !in -180.0..180.0) return null
            return PhonePlace(cleanName(o.opt("name"), fallback), la, lo)
        }

        /** An optional number inside [lo]..[hi]: null when missing; out of range or not a number is malformed. */
        private fun num(o: JSONObject, key: String, lo: Double, hi: Double): Double? {
            if (!o.has(key) || o.isNull(key)) return null
            val x = (o.opt(key) as? Number)?.toDouble() ?: throw Bad()
            if (!x.isFinite() || x < lo || x > hi) throw Bad()
            return x
        }
    }
}

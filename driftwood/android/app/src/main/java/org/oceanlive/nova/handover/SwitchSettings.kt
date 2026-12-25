package org.oceanlive.nova.handover

import org.json.JSONArray
import org.json.JSONObject

/** How Nova stores a setting in SharedPreferences. JSON_LIST: a string holding a JSON array (the route planner's places). */
enum class SwitchKind { STRING, INT, FLOAT, BOOL, STRING_SET, JSON_LIST }

/** One setting that may move from test Nova to public Nova: prefs [file] / [key], with its type and allowed values. */
data class SwitchAllowed(
    val file: String,
    val key: String,
    val kind: SwitchKind,
    val range: ClosedRange<Double>? = null,
    val choices: Set<String>? = null,
    val maxLen: Int = 200,
    /** JSON_LIST only: the most entries kept. */
    val maxItems: Int = 32,
)

/**
 * The settings that carry over to public Nova, and nothing else: the same list as Nova Switch's
 * (android/switcher/.../logic/SettingsFilter.kt, ALLOWED; a unit test keeps the two the same). The driver-profile set
 * (profile/ProfileModel.kt) plus a few harmless car-local switches. Never API keys or tokens, installId, update state,
 * grants, crash or boot ids, developer switches or history (docs/nova-switch.md).
 *
 * Format: {"v":1,"prefs":{"<file>":{"<key>":<value>}}}. A STRING_SET is a JSON array of strings, a JSON_LIST a string
 * holding a JSON array (as Nova stores it).
 */
object SwitchSettings {
    const val VERSION = 1
    const val MAX_BYTES = 256 * 1024

    private fun r(a: Number, b: Number) = a.toDouble()..b.toDouble()

    val ALLOWED: List<SwitchAllowed> = listOf(
        // the driver-profile set
        SwitchAllowed("nova", "theme", SwitchKind.STRING, maxLen = 40),
        SwitchAllowed("nova", "dockHidden", SwitchKind.STRING_SET, maxLen = 40),
        SwitchAllowed("nova", "dockLift", SwitchKind.INT, r(0, 400)),
        SwitchAllowed("nova", "units", SwitchKind.STRING, choices = setOf("mi", "km")),
        SwitchAllowed("nova", "mediaSource", SwitchKind.STRING, maxLen = 40),
        SwitchAllowed("back_button", "floatAnchor", SwitchKind.STRING, maxLen = 80),
        SwitchAllowed("nav_map_theme", "mode", SwitchKind.STRING, maxLen = 40),
        SwitchAllowed("nova_route", "favourites", SwitchKind.JSON_LIST, maxLen = 64 * 1024),
        SwitchAllowed("nova_route", "recents", SwitchKind.JSON_LIST, maxLen = 64 * 1024),
        SwitchAllowed("nova_route", "reserve", SwitchKind.INT, r(0, 50)),
        SwitchAllowed("nova_route", "stopMin", SwitchKind.INT, r(3, 40)),
        SwitchAllowed("nova_route", "minKw", SwitchKind.INT, r(20, 350)),
        SwitchAllowed("nova_route", "z", SwitchKind.FLOAT, r(0, 2)),
        SwitchAllowed("nova_route", "cruiseCap", SwitchKind.INT, r(0, 200)),
        // car-local switches
        SwitchAllowed("nova", "clusterLightsOff", SwitchKind.STRING_SET, maxLen = 40),
        SwitchAllowed("nova", "clusterOn", SwitchKind.BOOL),
        SwitchAllowed("nova", "clusterDisplay", SwitchKind.INT, r(-1, 16)),
        SwitchAllowed("nova", "novaAtStart", SwitchKind.BOOL),
        SwitchAllowed("nova", "openFiPilotOnStart", SwitchKind.BOOL),
        SwitchAllowed("nova", "climateAutoOnStart", SwitchKind.BOOL),
        SwitchAllowed("nova", "climateStrip", SwitchKind.BOOL),
        SwitchAllowed("nova", "climateStripMode", SwitchKind.STRING, maxLen = 20),
        SwitchAllowed("nova", "driveOverlay", SwitchKind.BOOL),
        SwitchAllowed("nova", "novaHome", SwitchKind.BOOL),
        SwitchAllowed("nova", "freeMemoryOnStart", SwitchKind.BOOL),
        SwitchAllowed("voice", "hey_nova", SwitchKind.BOOL),
        SwitchAllowed("voice", "natural_voice", SwitchKind.BOOL),
        SwitchAllowed("voice", "natural_voice_name", SwitchKind.STRING, maxLen = 60),
        SwitchAllowed("dashcam", "enabled", SwitchKind.BOOL),
        SwitchAllowed("dashcam", "clipMinutes", SwitchKind.INT, r(1, 30)),
        SwitchAllowed("dashcam", "camera", SwitchKind.STRING, maxLen = 40),
        SwitchAllowed("dashcam", "loopGb", SwitchKind.INT, r(1, 512)),
        SwitchAllowed("dashcam", "storage", SwitchKind.STRING, choices = setOf("USB", "INTERNAL")),
    )

    val FILES: Set<String> = ALLOWED.map { it.file }.toSet()
    private val byFileKey: Map<Pair<String, String>, SwitchAllowed> = ALLOWED.associateBy { it.file to it.key }

    fun allowed(file: String, key: String): SwitchAllowed? = byFileKey[file to key]

    /**
     * Pure: the settings document test Nova hands over. [stored] gives what SharedPreferences [file] holds for a key
     * (String, Int, Long, Float, Boolean or Set<String>; null when not set). Only allow-listed keys are read, and each
     * value is checked like on the way in; a value that doesn't fit is left out (public Nova keeps its default).
     */
    fun export(stored: (file: String, key: String) -> Any?): JSONObject {
        val prefs = JSONObject()
        for (a in ALLOWED) {
            val raw = stored(a.file, a.key) ?: continue
            val v = clean(a, toJson(a, raw) ?: continue) ?: continue
            (prefs.optJSONObject(a.file) ?: JSONObject().also { prefs.put(a.file, it) }).put(a.key, v)
        }
        return JSONObject().put("v", VERSION).put("prefs", prefs)
    }

    /** A SharedPreferences value in the document's form. */
    private fun toJson(a: SwitchAllowed, v: Any): Any? = when (a.kind) {
        SwitchKind.STRING_SET -> (v as? Set<*>)?.let { s -> JSONArray(s.map { it.toString() }.sorted()) }
        SwitchKind.FLOAT -> (v as? Number)?.toDouble()
        else -> v
    }

    /**
     * Pure: the settings public Nova takes from [raw], ready to store: (setting, value as SharedPreferences takes it:
     * String, Int, Float, Boolean, Set<String>). Only allow-listed keys with the right type and a sane value; each
     * place of the favourites and recents is checked field by field; the cluster's lights go through [sanitizeLights]
     * (Telltales.sanitize). Empty when [raw] isn't a settings document.
     */
    fun forImport(raw: String, sanitizeLights: (Set<String>) -> Set<String>): List<Pair<SwitchAllowed, Any>> {
        if (raw.length > MAX_BYTES) return emptyList()
        val doc = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (doc.optInt("v", -1) != VERSION) return emptyList()
        val prefs = doc.optJSONObject("prefs") ?: return emptyList()
        val out = ArrayList<Pair<SwitchAllowed, Any>>()
        for (a in ALLOWED) {
            val m = prefs.optJSONObject(a.file) ?: continue
            if (!m.has(a.key)) continue
            val v = clean(a, m.opt(a.key)) ?: continue
            val stored: Any = when (a.kind) {
                SwitchKind.STRING_SET -> {
                    val set = (v as JSONArray).let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() }
                    if (a.file == "nova" && a.key == "clusterLightsOff") sanitizeLights(set) else set
                }
                SwitchKind.FLOAT -> (v as Double).toFloat()
                SwitchKind.JSON_LIST -> places(v as String, if (a.key == "favourites") MAX_FAVOURITES else MAX_RECENTS) ?: continue
                else -> v
            }
            out += a to stored
        }
        return out
    }

    /** The value in the form the document carries it, or null when it doesn't fit [a] (the same rules as Nova Switch's). */
    fun clean(a: SwitchAllowed, v: Any?): Any? = when (a.kind) {
        SwitchKind.STRING -> (v as? String)?.takeIf { it.length <= a.maxLen && (a.choices == null || it in a.choices) && it.none { c -> c.isISOControl() } }
        SwitchKind.BOOL -> v as? Boolean
        SwitchKind.INT -> (v as? Number)?.takeIf { it is Int || it is Long || (it.toDouble() == Math.floor(it.toDouble())) }
            ?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() && (a.range == null || it in a.range) }?.toInt()
        SwitchKind.FLOAT -> (v as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() && (a.range == null || it in a.range) }
        SwitchKind.STRING_SET -> (v as? JSONArray)?.takeIf { it.length() <= 64 }?.let { arr ->
            val items = (0 until arr.length()).map { arr.opt(it) }
            if (items.all { it is String && it.length <= a.maxLen && it.none { c -> c.isISOControl() } }) JSONArray(items.distinct()) else null
        }
        SwitchKind.JSON_LIST -> {
            val s = when (v) { is String -> v; is JSONArray -> v.toString(); else -> null }
            s?.takeIf { it.length <= a.maxLen }?.let { runCatching { JSONArray(it) }.getOrNull() }
                ?.takeIf { arr -> arr.length() <= a.maxItems && (0 until arr.length()).all { arr.opt(it) is JSONObject } }
                ?.let { s }
        }
    }

    const val MAX_FAVOURITES = 8      // RoutePrefs.MAX_FAVOURITES
    const val MAX_RECENTS = 12        // RoutePrefs.MAX_RECENTS
    private val PLACE_KINDS = setOf("SEARCH", "RECENT", "FAVOURITE", "CHARGER", "COORDS")   // route/RouteModels.kt PlaceKind

    /**
     * Pure: a places list (favourites or recents) rebuilt from only the fields Nova's Place has (route/RouteModels.kt):
     * name (text), lat, lon (on the globe), kind (one of PlaceKind), detail (text, optional), here (stays in this car). An entry that doesn't fit is
     * left out; at most [max]. Null when nothing is left.
     */
    fun places(raw: String, max: Int): String? {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            if (out.length() >= max) break
            val o = arr.optJSONObject(i) ?: continue
            val name = (o.opt("name") as? String)?.takeIf { okText(it, 200) && it.isNotBlank() } ?: continue
            val lat = (o.opt("lat") as? Number)?.toDouble()?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: continue
            val lon = (o.opt("lon") as? Number)?.toDouble()?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: continue
            val kind = (o.opt("kind") as? String)?.takeIf { it in PLACE_KINDS } ?: "FAVOURITE"
            val p = JSONObject().put("name", name).put("lat", lat).put("lon", lon).put("kind", kind)
            if (o.has("detail")) (o.opt("detail") as? String)?.takeIf { okText(it, 500) }?.let { p.put("detail", it) }
            if (o.opt("here") == true) p.put("here", true)
            out.put(p)
        }
        return if (out.length() > 0) out.toString() else null
    }

    private fun okText(s: String, max: Int) = s.length <= max && s.none { it.isISOControl() }
}

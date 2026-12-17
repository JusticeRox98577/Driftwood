package org.oceanlive.novaswitch.logic

import org.json.JSONArray
import org.json.JSONObject

/** How Nova stores a setting in SharedPreferences. JSON_LIST: a string holding a JSON array (the route planner's places). */
enum class Kind { STRING, INT, FLOAT, BOOL, STRING_SET, JSON_LIST }

/** One setting that may move from test Nova to public Nova: prefs [file] / [key], with its type and allowed values. */
data class Allowed(
    val file: String,
    val key: String,
    val kind: Kind,
    val range: ClosedRange<Double>? = null,
    val choices: Set<String>? = null,
    val maxLen: Int = 200,
    /** JSON_LIST only: the most entries kept (Nova keeps 8 favourites and 12 recents). */
    val maxItems: Int = 32,
)

/**
 * The settings that carry over, and nothing else. The base is Nova's driver-profile set (profile/ProfileModel.kt),
 * which was made portable and secret-free, plus a few harmless car-local switches. Never: API keys and tokens
 * (chargers ocm_key, copilot token, ABRP, box pairing, profile sessions), installId, update state, grants, crash and
 * boot ids, developer switches, history (drive log, trips). See docs/nova-switch.md.
 *
 * The format both Nova builds use: {"v":1,"prefs":{"<file>":{"<key>":<value>}}}.
 * Values: strings, numbers, booleans; a STRING_SET is a JSON array of strings; a JSON_LIST is a string holding a
 * JSON array (as Nova stores it) or the array itself.
 */
object SettingsFilter {
    const val VERSION = 1
    /** Bigger than any real export (the places lists are the bulk). */
    const val MAX_BYTES = 256 * 1024
    /** Settings older than this are wiped, not served. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private fun r(a: Number, b: Number) = a.toDouble()..b.toDouble()

    val ALLOWED: List<Allowed> = listOf(
        // the driver-profile set
        Allowed("nova", "theme", Kind.STRING, maxLen = 40),
        Allowed("nova", "dockHidden", Kind.STRING_SET, maxLen = 40),
        Allowed("nova", "dockLift", Kind.INT, r(0, 400)),
        Allowed("nova", "units", Kind.STRING, choices = setOf("mi", "km")),
        Allowed("nova", "mediaSource", Kind.STRING, maxLen = 40),
        Allowed("back_button", "floatAnchor", Kind.STRING, maxLen = 80),
        Allowed("nav_map_theme", "mode", Kind.STRING, maxLen = 40),
        Allowed("nova_route", "favourites", Kind.JSON_LIST, maxLen = 64 * 1024),
        Allowed("nova_route", "recents", Kind.JSON_LIST, maxLen = 64 * 1024),
        Allowed("nova_route", "reserve", Kind.INT, r(0, 50)),
        Allowed("nova_route", "stopMin", Kind.INT, r(3, 40)),
        Allowed("nova_route", "minKw", Kind.INT, r(20, 350)),
        Allowed("nova_route", "z", Kind.FLOAT, r(0, 2)),
        Allowed("nova_route", "cruiseCap", Kind.INT, r(0, 200)),
        // car-local switches, harmless on the same car (public Nova re-sanitises clusterLightsOff with Telltales.sanitize)
        Allowed("nova", "clusterLightsOff", Kind.STRING_SET, maxLen = 40),
        Allowed("nova", "clusterOn", Kind.BOOL),
        Allowed("nova", "clusterDisplay", Kind.INT, r(-1, 16)),
        Allowed("nova", "novaAtStart", Kind.BOOL),
        Allowed("nova", "openFiPilotOnStart", Kind.BOOL),
        Allowed("nova", "climateAutoOnStart", Kind.BOOL),
        Allowed("nova", "climateStrip", Kind.BOOL),
        Allowed("nova", "climateStripMode", Kind.STRING, maxLen = 20),
        Allowed("nova", "driveOverlay", Kind.BOOL),
        Allowed("nova", "novaHome", Kind.BOOL),
        Allowed("nova", "freeMemoryOnStart", Kind.BOOL),
        Allowed("voice", "hey_nova", Kind.BOOL),
        Allowed("voice", "natural_voice", Kind.BOOL),
        Allowed("voice", "natural_voice_name", Kind.STRING, maxLen = 60),
        Allowed("dashcam", "enabled", Kind.BOOL),
        Allowed("dashcam", "clipMinutes", Kind.INT, r(1, 30)),
        Allowed("dashcam", "camera", Kind.STRING, maxLen = 40),
        Allowed("dashcam", "loopGb", Kind.INT, r(1, 512)),
        Allowed("dashcam", "storage", Kind.STRING, choices = setOf("USB", "INTERNAL")),
    )

    private val byFileKey: Map<Pair<String, String>, Allowed> = ALLOWED.associateBy { it.file to it.key }

    fun allowed(file: String, key: String): Allowed? = byFileKey[file to key]

    /**
     * Keeps only allow-listed settings with the right type and a sane value; drops everything else, quietly.
     * Returns the cleaned document (same format), or null when [raw] isn't a settings document at all.
     */
    fun filter(raw: String): JSONObject? {
        if (raw.length > MAX_BYTES) return null
        val doc = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (doc.optInt("v", -1) != VERSION) return null
        val prefs = doc.optJSONObject("prefs") ?: return null
        val out = JSONObject()
        for (file in prefs.keys()) {
            val m = prefs.optJSONObject(file) ?: continue
            val kept = JSONObject()
            for (key in m.keys()) {
                val a = allowed(file, key) ?: continue
                val v = clean(a, m.opt(key)) ?: continue
                kept.put(key, v)
            }
            if (kept.length() > 0) out.put(file, kept)
        }
        return JSONObject().put("v", VERSION).put("prefs", out)
    }

    /** The value in the form Nova stores it, or null when it doesn't fit [a]. */
    fun clean(a: Allowed, v: Any?): Any? = when (a.kind) {
        Kind.STRING -> (v as? String)?.takeIf { it.length <= a.maxLen && (a.choices == null || it in a.choices) && it.none { c -> c.isISOControl() } }
        Kind.BOOL -> v as? Boolean
        Kind.INT -> (v as? Number)?.takeIf { it is Int || it is Long || (it.toDouble() == Math.floor(it.toDouble())) }
            ?.toDouble()?.takeIf { !it.isNaN() && (a.range == null || it in a.range) }?.toInt()
        Kind.FLOAT -> (v as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() && (a.range == null || it in a.range) }
        Kind.STRING_SET -> (v as? JSONArray)?.takeIf { it.length() <= 64 }?.let { arr ->
            val items = (0 until arr.length()).map { arr.opt(it) }
            if (items.all { it is String && it.length <= a.maxLen && it.none { c -> c.isISOControl() } }) JSONArray(items.distinct()) else null
        }
        // a list of places: every entry must be a JSON object (public Nova still checks each field itself)
        Kind.JSON_LIST -> {
            val s = when (v) { is String -> v; is JSONArray -> v.toString(); else -> null }
            s?.takeIf { it.length <= a.maxLen }?.let { runCatching { JSONArray(it) }.getOrNull() }
                ?.takeIf { arr -> arr.length() <= a.maxItems && (0 until arr.length()).all { arr.opt(it) is JSONObject } }
                ?.let { s }
        }
    }

    fun expired(stagedAtMs: Long, nowMs: Long): Boolean = stagedAtMs <= 0 || nowMs - stagedAtMs > MAX_AGE_MS || nowMs < stagedAtMs - 60_000
}

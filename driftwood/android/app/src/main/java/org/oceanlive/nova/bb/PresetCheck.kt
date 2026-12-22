package org.oceanlive.nova.bb

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Checks on dashboard presets, which can come from a file anyone made. Pure, unit-tested (PresetCheckTest). */
object PresetCheck {
    /** The type letter of a stored setting, as presets write it ("b", "s", "i", "l", "f", "ss"); null for anything else. */
    fun typeOf(v: Any?): String? = when (v) {
        is Boolean -> "b"
        is String -> "s"
        is Int -> "i"
        is Long -> "l"
        is Float -> "f"
        is Set<*> -> "ss"
        else -> null
    }

    /**
     * The settings of an imported preset that can be used: skipped keys ([skip]) left out, each value really of the
     * type it says, and of the type that setting has in the app where that is known ([known]: key to type letter).
     * Null when it isn't a preset (no layout, or one that doesn't exist).
     */
    fun clean(src: JSONObject, skip: Set<String>, known: Map<String, String>): JSONObject? {
        val out = JSONObject()
        for (k in src.keys()) {
            if (k in skip || k == "_bg" || k.length > 64) continue
            val e = src.optJSONObject(k) ?: continue
            val t = e.optString("t")
            val v = value(t, e.opt("v")) ?: continue
            if (known[k]?.let { it != t } == true) continue
            out.put(k, JSONObject().put("t", t).put("v", when (v) {
                is Float -> v.toDouble()
                is Set<*> -> JSONArray(v.toList())
                else -> v
            }))
        }
        val layout = out.optJSONObject("layout") ?: return null
        return out.takeIf { layout.optString("t") == "i" && layout.optInt("v", 0) in 1..5 }
    }

    /** [v] as a setting of type [t]; null when it isn't one. */
    fun value(t: String, v: Any?): Any? = when (t) {
        "b" -> v as? Boolean
        "s" -> v as? String
        "i" -> (v as? Number)?.toDouble()?.takeIf { it % 1.0 == 0.0 && it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt()
        "l" -> (v as? Number)?.takeIf { it.toDouble() % 1.0 == 0.0 }?.toLong()
        "f" -> (v as? Number)?.toFloat()?.takeIf { !it.isNaN() && !it.isInfinite() }
        "ss" -> (v as? JSONArray)?.let { a -> (0 until a.length()).map { a.opt(it) as? String ?: return null }.toSet() }
        else -> null
    }

    /** Background pictures (file name to last change) no preset uses any more; one just written may not be in its preset yet. */
    fun unusedBgs(files: Map<String, Long>, used: Set<String>, now: Long): List<String> =
        files.filter { (name, at) -> name.removeSuffix(".jpg") !in used && now - at > 10 * 60_000L }.keys.toList()
}

/**
 * The dashboard's settings, where a value of the wrong type (from a bad preset file) reads as not set: Android throws
 * then, and the dashboard would crash each time it is built.
 */
class SafePrefs(private val p: SharedPreferences) : SharedPreferences by p {
    private inline fun <T> or(d: T, read: () -> T): T = try { read() } catch (e: ClassCastException) { d }
    override fun getString(key: String?, defValue: String?): String? = or(defValue) { p.getString(key, defValue) }
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = or(defValues) { p.getStringSet(key, defValues) }
    override fun getInt(key: String?, defValue: Int): Int = or(defValue) { p.getInt(key, defValue) }
    override fun getLong(key: String?, defValue: Long): Long = or(defValue) { p.getLong(key, defValue) }
    override fun getFloat(key: String?, defValue: Float): Float = or(defValue) { p.getFloat(key, defValue) }
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = or(defValue) { p.getBoolean(key, defValue) }
}

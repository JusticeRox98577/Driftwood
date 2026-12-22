package org.oceanlive.nova.icc

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The owner's app library on hardware.oceanlive.org (apps.ts there): apps the owner wants on the head
 * unit, installed by Nova through the unit's own ADB. Private: the server answers only a library ID the
 * owner approved, and this unit's ID is made here once and shown in Settings.
 */
object AppLibrary {
    /** Pure: a library ID as shown on screen (it works like a password: the files sent to this car, its app library, remote diagnostics). */
    fun short(id: String): String = if (id.length <= 6) id else id.take(6) + "…"

    data class App(val pkg: String, val label: String, val version: Long, val size: Long, val url: String, val sha256: String? = null)

    @Synchronized fun id(context: Context): String {
        val p = org.oceanlive.nova.SecretPrefs.of(context)
        p.getString("libraryId", null)?.let { return it }
        val id = java.security.SecureRandom().let { r -> ByteArray(16).also(r::nextBytes) }.joinToString("") { "%02x".format(it) }
        p.edit().putString("libraryId", id).apply()
        return id
    }

    /** The apps, or an error message. Blocking. */
    fun list(context: Context): Result<List<App>> = runCatching {
        val c = URL("${org.oceanlive.nova.BoxApi.BASE}/api/apps?id=${id(context)}").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        if (c.responseCode == 403) error("Not approved yet: send your Library ID to be approved.")
        if (c.responseCode != 200) error("HTTP ${c.responseCode}")
        val arr = JSONObject(c.inputStream.bufferedReader().readText()).getJSONArray("apps")
        (0 until arr.length()).map { i -> arr.getJSONObject(i).let {
            App(it.getString("package"), it.getString("label"), it.getLong("version"), it.getLong("size"), it.getString("url").let { u -> if (u.startsWith("http")) u else org.oceanlive.nova.BoxApi.BASE + u },
                it.optString("sha256").takeIf { h -> h.isNotBlank() })   // none for a link to the maker's own download
        } }
    }

    /** Installed versionCode of [pkg], or null. */
    fun installed(context: Context, pkg: String): Long? = runCatching {
        @Suppress("DEPRECATION") context.packageManager.getPackageInfo(pkg, 0).versionCode.toLong()
    }.getOrNull()
}

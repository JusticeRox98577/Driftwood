package org.oceanlive.nova.icc

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Nova store's catalog (appstore.ts on hardware.oceanlive.org): open-source apps from F-Droid that
 * run on this head unit (Android 8.1, x86_64), one short record each. Downloaded once a day and kept in a
 * file, so opening the store and searching never waits on the network.
 */
object Store {
    data class App(
        val pkg: String, val name: String, val summary: String, val categories: List<String>,
        val version: String, val versionCode: Long, val size: Long, val url: String, val updated: Long,
        /** The APK's SHA-256 (hex) from F-Droid's index; empty in a catalog without it. */
        val sha256: String = "",
    ) {
        /** Lower-case text the search matches against. */
        val haystack = "$name $pkg $summary ${categories.joinToString(" ")}".lowercase()
    }

    data class Catalog(val apps: List<App>, val categories: List<String>, val builtAt: Long)

    private const val DAY = 24 * 3600 * 1000L
    private fun file(context: Context) = File(context.filesDir, "store-catalog.json")

    /** The catalog: the saved copy if it is under a day old (or [refresh] is false and one exists), else downloaded. Blocking. */
    fun load(context: Context, refresh: Boolean = false): Result<Catalog> = runCatching { load(file(context), refresh, download = ::download) }

    /**
     * The saved copy when it is over a day old, to show while [load] asks the network for a new one; null when there
     * is none (or a fresh one: [load] gives it at once). Blocking.
     */
    fun stale(context: Context): Catalog? = runCatching {
        val f = file(context)
        if (f.exists() && System.currentTimeMillis() - f.lastModified() >= DAY) parse(f.readText()) else null
    }.getOrNull()

    /** Pure: one row per package, the newest version of each (an app may be in the catalog and in the owner's library). */
    fun <T> newest(rows: List<T>, pkg: (T) -> String, version: (T) -> Long): List<T> =
        rows.groupBy(pkg).values.map { same -> same.maxBy(version) }

    /** [load] on [f] with the [download] passed in (it leaves a readable catalog in [f], or throws). One at a time. */
    @Synchronized
    internal fun load(f: File, refresh: Boolean, now: Long = System.currentTimeMillis(), download: (File) -> Unit): Catalog {
        val fresh = f.exists() && now - f.lastModified() < DAY
        var got = false
        if (refresh || !fresh) {
            runCatching { download(f) }.onSuccess { got = true }.onFailure { if (!f.exists()) throw it }   // offline: use the old copy
        }
        return try { parse(f.readText()) } catch (e: Exception) {
            f.delete()                             // a copy cut short by a stop: get a whole one now, not tomorrow
            if (got) throw e
            download(f); parse(f.readText())
        }
    }

    private fun download(f: File) {
        val c = URL("${org.oceanlive.nova.BoxApi.BASE}/api/store/catalog").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000
        if (c.responseCode != 200) error("The store answered HTTP ${c.responseCode}")
        val tmp = File(f.path + ".part")
        try {
            c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o); o.fd.sync() } }   // on disk before it replaces the old one
            parse(tmp.readText())                      // only keep a catalog that reads
            if (!tmp.renameTo(f)) error("Can't save the catalog")
        } finally { tmp.delete() }
    }

    fun parse(text: String): Catalog {
        val o = JSONObject(text)
        val arr = o.getJSONArray("apps")
        val apps = ArrayList<App>(arr.length())
        val count = HashMap<String, Int>()
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            if (!a.getString("u").startsWith("https://", ignoreCase = true)) continue      // never downloaded (AppInstaller): not listed
            val cats = a.optJSONArray("c")?.let { c -> (0 until c.length()).map { c.getString(it) } } ?: emptyList()
            cats.forEach { count[it] = (count[it] ?: 0) + 1 }
            apps += App(a.getString("p"), a.optString("n", a.getString("p")), a.optString("s"), cats,
                a.optString("v"), a.optLong("vc"), a.optLong("z"), a.getString("u"), a.optLong("t"), a.optString("h"))
        }
        val categories = count.entries.sortedByDescending { it.value }.map { it.key }
        return Catalog(apps, categories, o.optLong("built"))
    }

    /** Pure: the id of [pkg]'s install job on Nova's installer (update/InstallCenter.kt); the Store's row bar reads it. */
    fun jobId(pkg: String) = "store:$pkg"

    /** Pure: the package a Store install job is for, or null for another job. */
    fun pkgOfJob(id: String): String? = id.removePrefix("store:").takeIf { id.startsWith("store:") && it.isNotEmpty() }

    /** Pure: the apps matching [query] (every word must appear) in [category] (null: all). Best matches first. */
    fun search(apps: List<App>, query: String, category: String?): List<App> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val hits = apps.filter { a -> (category == null || category in a.categories) && words.all { it in a.haystack } }
        if (words.isEmpty()) return hits
        val q = query.trim().lowercase()
        return hits.sortedBy { a -> val n = a.name.lowercase(); when { n == q -> 0; n.startsWith(q) -> 1; q in n -> 2; else -> 3 } }
    }
}

package org.oceanlive.nova.nav.map

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.oceanlive.nova.replace

/**
 * The map styles kept on disk ([NavMap] picks which). A copy is written beside the old one, synced and renamed over it,
 * so a power cut or a full disk never leaves half a style; one that is damaged all the same is deleted when read.
 */
internal object StyleCache {
    /** The style in [f], or null when there is none or it's damaged (then it's deleted, to be downloaded again). */
    fun read(f: File): String? {
        if (!f.exists()) return null
        val json = runCatching { f.readText() }.getOrNull() ?: return null
        if (complete(json)) return json
        f.delete(); versionFile(f).delete()
        return null
    }

    /** Keeps [json] in [f] with the server's [version] (null: unknown). False when it couldn't be kept (the old copy stays). */
    fun save(f: File, json: String, version: String?): Boolean {
        var tmp: File? = null
        return try {
            f.parentFile?.mkdirs()
            // what a power cut left behind
            f.parentFile?.listFiles { x -> x.name.endsWith(".tmp") && System.currentTimeMillis() - x.lastModified() > 3_600_000L }?.forEach { it.delete() }
            tmp = File.createTempFile(f.name, ".tmp", f.parentFile)
            FileOutputStream(tmp).use { it.write(json.toByteArray()); it.fd.sync() }
            if (!tmp.replace(f)) throw IOException("rename")
            // after the style: cut short in between, the old version makes the new copy be fetched again, never kept wrongly
            val v = versionFile(f)
            if (version != null) v.writeText(version) else v.delete()
            true
        } catch (e: IOException) { false } finally { tmp?.delete() }
    }

    /** The server's version [f] was saved with (our styles only), or null. */
    fun version(f: File): String? = versionFile(f).takeIf { it.exists() }?.let { runCatching { it.readText().trim() }.getOrNull() }

    /** Pure: a whole style (JSON with its layers), not the start of one. */
    fun complete(json: String): Boolean = runCatching { JSONObject(json).getJSONArray("layers").length() > 0 }.getOrDefault(false)

    private fun versionFile(f: File) = File(f.path + ".v")
}

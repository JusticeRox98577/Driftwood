package org.oceanlive.nova.route

import java.io.File
import java.security.MessageDigest

/**
 * The planner's disk cache: cacheDir/route/<kind>/<sha1 of key>.txt, first line the save time (wall ms), the rest the
 * text. Each kind has its own lifetime; [prune] keeps the whole cache under [MAX_BYTES], oldest first.
 * Plain java.io, so tested on the JVM. Callers run it on Dispatchers.IO.
 */
class RouteCache(private val root: File) {
    enum class Kind(val ttlMs: Long) {
        GEOCODE(30 * DAY),
        ROUTE(7 * DAY),           // the processed profile only, not the raw reply
        ELEVATION(180 * DAY),
        WEATHER(60 * 60_000L),
        CHARGERS(7 * DAY),
    }

    private fun file(kind: Kind, key: String) = File(File(root, kind.name.lowercase()), sha1(key) + ".txt")

    fun get(kind: Kind, key: String, now: Long = System.currentTimeMillis(), allowStale: Boolean = false): String? = runCatching {
        val f = file(kind, key)
        if (!f.exists()) return null
        val text = f.readText()
        val nl = text.indexOf('\n')
        if (nl < 0) return null
        val saved = text.substring(0, nl).toLong()
        if (!allowStale && (now < saved || now - saved >= kind.ttlMs)) return null
        text.substring(nl + 1)
    }.getOrNull()

    fun put(kind: Kind, key: String, value: String, now: Long = System.currentTimeMillis()): Boolean = runCatching {
        val f = file(kind, key)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText("$now\n$value")
        tmp.renameTo(f) || run { f.delete(); tmp.renameTo(f) }
    }.getOrDefault(false)

    /** Drops expired files (twice their lifetime, so offline use keeps stale ones a while) and the oldest past [maxBytes]. */
    fun prune(now: Long = System.currentTimeMillis(), maxBytes: Long = MAX_BYTES) {
        runCatching {
            val all = ArrayList<Pair<File, Long>>()
            for (k in Kind.entries) {
                val files = File(root, k.name.lowercase()).listFiles() ?: continue
                for (f in files) {
                    if (f.name.endsWith(".tmp") || now - f.lastModified() > 2 * k.ttlMs) { f.delete(); continue }
                    all.add(f to f.lastModified())
                }
            }
            var total = all.sumOf { it.first.length() }
            for ((f, _) in all.sortedBy { it.second }) {
                if (total <= maxBytes) break
                total -= f.length(); f.delete()
            }
        }
    }

    companion object {
        const val DAY = 24 * 60 * 60_000L
        const val MAX_BYTES = 8L shl 20

        fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

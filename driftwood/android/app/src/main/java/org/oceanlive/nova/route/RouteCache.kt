package org.oceanlive.nova.route

import java.io.File
import org.oceanlive.nova.replace
import java.security.MessageDigest

/**
 * The planner's disk cache: cacheDir/route/<kind>/<sha1 of key>.txt, first line the save time (wall ms), the rest the
 * text. Each kind has its own lifetime; [prune] keeps the whole cache under [MAX_BYTES], oldest first ([put] runs it
 * by itself at most once an hour, so every caller's files are covered).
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
        if (pruneDue()) prune()
        // its own name per write: two writers never share one, and prune() leaves it alone while it is new
        val tmp = File.createTempFile(f.name, ".tmp", f.parentFile)
        try {
            tmp.writeText("$now\n$value")
            synchronized(prunedAt) { tmp.replace(f) }   // never while prune() looks at the old one: it would delete the new
        } finally { tmp.delete() }                  // (gone already when the rename worked)
    }.getOrDefault(false)

    /** Whether [put] should prune now: once an hour per folder (the clock that never jumps). */
    private fun pruneDue(): Boolean = synchronized(prunedAt) {
        val t = System.nanoTime() / 1_000_000
        val last = prunedAt[root.path]
        if (last != null && t - last < PRUNE_EVERY_MS) false else { prunedAt[root.path] = t; true }
    }

    /**
     * Drops expired files (twice their lifetime, so offline use keeps stale ones a while), the oldest past [maxBytes]
     * and unfinished writes older than [TMP_MAX_MS] (a newer one is still being written).
     */
    fun prune(now: Long = System.currentTimeMillis(), maxBytes: Long = MAX_BYTES): Unit = synchronized(prunedAt) {
        runCatching {
            val all = ArrayList<Pair<File, Long>>()
            for (k in Kind.entries) {
                val files = File(root, k.name.lowercase()).listFiles() ?: continue
                for (f in files) {
                    val age = now - f.lastModified()
                    if (f.name.endsWith(".tmp")) { if (age > TMP_MAX_MS) f.delete(); continue }
                    if (age > 2 * k.ttlMs) { f.delete(); continue }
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
        const val TMP_MAX_MS = 10 * 60_000L
        const val PRUNE_EVERY_MS = 60 * 60_000L
        /** When [put] last pruned each cache folder (ms, monotonic). */
        private val prunedAt = HashMap<String, Long>()

        fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

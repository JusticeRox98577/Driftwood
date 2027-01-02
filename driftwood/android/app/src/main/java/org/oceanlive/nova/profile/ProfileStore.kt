package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The profiles on this car: one JSON file per profile in Nova's private storage (filesDir/profiles/<id>.json, which
 * holds a linked profile's session token too) and index.json with the order, the driver now, the last one chosen and
 * the "ask at start" switch. Plain java.io (tested on the JVM); every write goes to a temporary file first, is forced
 * to the storage and then renamed, so a power cut never leaves half a file. The version before stays as "<name>.bak"
 * and is read when the file itself is missing or damaged.
 */
class ProfileStore(private val dir: File) {
    data class Index(
        val order: List<String> = emptyList(),
        val active: String? = null,
        val last: String? = null,
        val askAtStart: Boolean = true,
        /** [active]'s settings are only on their way into the app's own: a start that finds this puts them in place first. */
        val switching: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().put("order", JSONArray(order)).put("askAtStart", askAtStart)
            .apply { if (switching) put("switching", true);  active?.let { put("active", it) }; last?.let { put("last", it) } }

        companion object {
            fun fromJson(o: JSONObject?): Index {
                if (o == null) return Index()
                val a = o.optJSONArray("order")
                val order = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).takeIf(::validId) }
                return Index(order.distinct(), o.optString("active").takeIf(::validId), o.optString("last").takeIf(::validId),
                    o.optBoolean("askAtStart", true), o.optBoolean("switching", false))
            }
        }
    }

    fun loadIndex(): Index = Index.fromJson(read(File(dir, INDEX)))

    fun saveIndex(i: Index) = write(File(dir, INDEX), i.toJson())

    /** Every profile, in the index's order (files the index doesn't list come last). */
    fun loadAll(index: Index = loadIndex()): List<Profile> {
        val names = dir.list().orEmpty().map { it.removeSuffix(BAK) }.filter { it.endsWith(".json") && it != INDEX }.distinct()
        val all = names.mapNotNull { n -> read(File(dir, n))?.let(Profile::fromJson)?.takeIf { "${it.id}.json" == n } }
        val pos = index.order.withIndex().associate { (i, id) -> id to i }
        return all.sortedWith(compareBy({ pos[it.id] ?: Int.MAX_VALUE }, { it.name }))
    }

    fun save(p: Profile) {
        require(validId(p.id))
        val f = File(dir, "${p.id}.json")
        write(f, p.toJson())
        // Unlinked or signed out: the token must not live on in the version before.
        val old = File(dir, f.name + BAK)
        if (p.token == null && !parse(old)?.optString("token").isNullOrEmpty()) old.delete()
    }

    /** The profile's file, the version before it and a temporary one a crash may have left (they may hold the session token too). */
    fun delete(id: String) { if (validId(id)) for (end in listOf(BAK, ".tmp", "")) File(dir, "$id.json$end").delete() }

    private fun parse(f: File): JSONObject? = runCatching { if (f.isFile) JSONObject(f.readText()) else null }.getOrNull()
    private fun read(f: File): JSONObject? = parse(f) ?: parse(File(dir, f.name + BAK))

    private fun write(f: File, o: JSONObject) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        java.io.FileOutputStream(tmp).use { it.write(o.toString().toByteArray()); it.fd.sync() }
        if (parse(f) != null) f.renameTo(File(dir, f.name + BAK))       // a damaged file never replaces the good one before it
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("can't save ${f.name}") } }
    }

    companion object {
        const val INDEX = "index.json"
        private const val BAK = ".bak"
        private val ID = Regex("^[a-z0-9]{6,32}$")
        fun validId(s: String?): Boolean = s != null && ID.matches(s)
        fun newId(): String = java.security.SecureRandom().let { r -> ByteArray(8).also(r::nextBytes) }.joinToString("") { "%02x".format(it) }
    }
}

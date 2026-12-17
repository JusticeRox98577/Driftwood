package org.oceanlive.nova.profile

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The profiles on this car: one JSON file per profile in Nova's private storage (filesDir/profiles/<id>.json, which
 * holds a linked profile's session token too) and index.json with the order, the driver now, the last one chosen and
 * the "ask at start" switch. Plain java.io (tested on the JVM); every write goes to a temporary file first and is
 * then renamed, so a power cut never leaves half a file.
 */
class ProfileStore(private val dir: File) {
    data class Index(
        val order: List<String> = emptyList(),
        val active: String? = null,
        val last: String? = null,
        val askAtStart: Boolean = true,
    ) {
        fun toJson(): JSONObject = JSONObject().put("order", JSONArray(order)).put("askAtStart", askAtStart)
            .apply { active?.let { put("active", it) }; last?.let { put("last", it) } }

        companion object {
            fun fromJson(o: JSONObject?): Index {
                if (o == null) return Index()
                val a = o.optJSONArray("order")
                val order = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).takeIf(::validId) }
                return Index(order.distinct(), o.optString("active").takeIf(::validId), o.optString("last").takeIf(::validId),
                    o.optBoolean("askAtStart", true))
            }
        }
    }

    fun loadIndex(): Index = Index.fromJson(read(File(dir, INDEX)))

    fun saveIndex(i: Index) = write(File(dir, INDEX), i.toJson())

    /** Every profile, in the index's order (files the index doesn't list come last). */
    fun loadAll(index: Index = loadIndex()): List<Profile> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != INDEX }.orEmpty()
        val all = files.mapNotNull { f -> read(f)?.let(Profile::fromJson)?.takeIf { "${it.id}.json" == f.name } }
        val pos = index.order.withIndex().associate { (i, id) -> id to i }
        return all.sortedWith(compareBy({ pos[it.id] ?: Int.MAX_VALUE }, { it.name }))
    }

    fun save(p: Profile) { require(validId(p.id)); write(File(dir, "${p.id}.json"), p.toJson()) }

    /** The profile's file, and a temporary one a crash may have left (it may hold the session token too). */
    fun delete(id: String) { if (validId(id)) { File(dir, "$id.json").delete(); File(dir, "$id.json.tmp").delete() } }

    private fun read(f: File): JSONObject? = runCatching { if (f.isFile) JSONObject(f.readText()) else null }.getOrNull()

    private fun write(f: File, o: JSONObject) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("can't save ${f.name}") } }
    }

    companion object {
        const val INDEX = "index.json"
        private val ID = Regex("^[a-z0-9]{6,32}$")
        fun validId(s: String?): Boolean = s != null && ID.matches(s)
        fun newId(): String = java.security.SecureRandom().let { r -> ByteArray(8).also(r::nextBytes) }.joinToString("") { "%02x".format(it) }
    }
}

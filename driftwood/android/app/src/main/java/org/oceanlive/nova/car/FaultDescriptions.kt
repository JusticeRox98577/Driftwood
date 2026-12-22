package org.oceanlive.nova.car

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Plain-language fault-code descriptions for the Ocean: what a code means, likely causes and what to do, in Ocean
 * Live's own words. Downloaded on request (Settings, "Fault code descriptions") from the hardware server, the same
 * list Ocean Live uses, and kept on this box. The server answers 404 until the owner publishes the list, which shows as
 * "not available yet".
 *
 * Lookup only: the owner types a code they saw (in Ocean Live, on the car's screen or on a service report). Driftwood
 * does not read fault codes from the car (obd/ReadOnly.kt allows only 22xxxx reads, and the head unit's VHAL has no
 * fault list), and nothing here sends anything to the car.
 */
object FaultDescriptions {
    const val URL = "https://hardware.oceanlive.org/api/dtc-catalog"
    private const val FILE = "dtc-descriptions.json"
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val CODE = Regex("^[PCBU][0-9A-F]{4}([0-9A-F]{2})?$")

    data class Entry(
        val code: String,
        val name: String,
        val module: String?,
        val impact: String?,
        val causes: List<String>,
        val steps: List<String>,
    )

    sealed interface Fetch {
        data class Loaded(val count: Int) : Fetch
        /** The server has nothing to give (404): not published yet. */
        data object Unavailable : Fetch
        /** No connection, a server error or a file that isn't a description list. */
        data object Failed : Fetch
    }

    @Volatile private var table: Map<String, Entry> = emptyMap()
    @Volatile private var loadedFrom: File? = null

    val count: Int get() = table.size

    /** Pure: a typed code made comparable ("p0a0d-00" -> "P0A0D00"); null if it isn't a fault code. */
    fun normalize(input: String): String? {
        val c = input.uppercase().filter { it.isLetterOrDigit() }
        return c.takeIf { CODE.matches(it) }
    }

    /** Pure: reads the served list ({"dtcLabels": {code: {name, ecu, causes, steps, impact}}}). Null if nothing usable. */
    fun parse(text: String): Map<String, Entry>? {
        val root = try { JSONObject(text) } catch (_: Exception) { return null }
        val labels = root.optJSONObject("dtcLabels") ?: return null
        val out = LinkedHashMap<String, Entry>()
        for (key in labels.keys()) {
            val code = normalize(key) ?: continue
            val o = labels.optJSONObject(key) ?: continue
            val name = o.optString("name").trim().takeIf { it.isNotEmpty() } ?: continue
            out[code] = Entry(
                code = code,
                name = name,
                module = o.optString("ecu").trim().takeIf { it.isNotEmpty() },
                impact = o.optString("impact").trim().takeIf { it.isNotEmpty() },
                causes = strings(o.optJSONArray("causes")),
                steps = strings(o.optJSONArray("steps")),
            )
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf { s -> s.isNotEmpty() } }

    /** Pure: the description for a typed code; a 7-character code falls back to its 5-character base. */
    fun lookup(table: Map<String, Entry>, input: String): Entry? {
        val c = normalize(input) ?: return null
        return table[c] ?: if (c.length == 7) table[c.take(5)] else null
    }

    fun lookup(input: String): Entry? = lookup(table, input)

    private fun file(context: Context) = File(context.filesDir, FILE)

    /** Loads the saved copy once per process. Call off the main thread. */
    fun load(context: Context) {
        val f = file(context)
        if (loadedFrom == f) return
        table = try { read(f) } catch (_: Exception) { emptyMap() }
        loadedFrom = f
    }

    /** The list in [f]; empty when there is none. One that can't be read as a list is of no use and goes. */
    internal fun read(f: File): Map<String, Entry> {
        if (!f.exists()) return emptyMap()
        return parse(f.readText()) ?: emptyMap<String, Entry>().also { f.delete() }
    }

    /** Puts [text] in [f] whole or not at all: a full disk or a power cut never leaves half a list there. */
    internal fun save(f: File, text: String) {
        val tmp = File(f.path + ".tmp")
        try {
            java.io.FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(f)) throw java.io.IOException("couldn't save ${f.name}")
        } finally { tmp.delete() }
    }

    /** Removes the saved copy. */
    fun remove(context: Context) {
        file(context).delete()
        table = emptyMap()
    }

    /** Downloads the list and keeps it on this box. Blocking: call off the main thread. Read-only towards the car. */
    fun download(context: Context, url: String = URL): Fetch {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Accept", "application/json")
            }
            when (c.responseCode) {
                200 -> {
                    val bytes = c.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_BYTES) return Fetch.Failed
                        }
                        out.toByteArray()
                    }
                    val text = bytes.toString(Charsets.UTF_8)
                    val parsed = parse(text) ?: return Fetch.Failed
                    save(file(context), text)
                    table = parsed
                    loadedFrom = file(context)
                    Fetch.Loaded(parsed.size)
                }
                404 -> Fetch.Unavailable
                else -> Fetch.Failed
            }
        } catch (_: Exception) {
            Fetch.Failed
        } finally {
            c?.disconnect()
        }
    }
}

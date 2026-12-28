package org.oceanlive.nova.icc

import android.content.Context
import java.net.InetSocketAddress
import java.net.Socket

/**
 * What the vehicle-data bridge says about itself and about the car's camera picture, on its command port
 * ([VhalBridge.PORT]). None of it is needed for the cameras: the car draws its picture itself and any bridge can ask for a
 * view. Version [LOOKS] can also look whether the picture is up, for Developer tools' camera test. Nothing here writes to
 * the car. Everything blocks: off the main thread.
 */
object CameraBridge {
    /** The first bridge that only looks at the car's picture. Version 2 opened the camera itself, away from the car's own program: it is never asked. */
    const val LOOKS = 3
    private const val CONNECT_MS = 2_000
    private const val ANSWER_MS = 5_000
    private const val PROBE_MS = 20_000
    /** More lines of an answer come right behind the first; the bridge keeps the connection open after them. */
    private const val MORE_MS = 300
    private const val MAX_LINES = 12

    /** Pure: "OK 2 2.0-cam" as (2, "2.0-cam"); null: no version in it (a bridge from before VER). */
    fun parseVersion(reply: String?): Pair<Int, String>? {
        val p = reply?.trim()?.split(Regex("\\s+")) ?: return null
        if (p[0] != "OK") return null
        return (p.getOrNull(1)?.toIntOrNull() ?: return null) to p.drop(2).joinToString(" ")
    }

    fun version(): Pair<Int, String>? = parseVersion(ask("VER", ANSWER_MS))

    /**
     * Pure: the version that runs, by its [reply] to VER; null: it didn't answer. The very first one doesn't know the question and
     * says so (ERR): that is version 1. Until 2.11.4 it was taken for the installed one, so an update that waited for a restart was
     * shown as running.
     */
    fun running(reply: String?): Int? = parseVersion(reply)?.first ?: if (reply?.trim()?.startsWith("ERR") == true) 1 else null
    fun running(): Int? = running(ask("VER", ANSWER_MS))

    /** Whether the car's picture is up, where, and whether it moves, in the bridge's own lines; null: this bridge can't look, or didn't answer. */
    fun probe(version: Int?): String? = if (version == null || version < LOOKS) null else ask("CAM PROBE", PROBE_MS, MAX_LINES)?.trim()

    /**
     * Driftwood up to 2.5.3 could hold the car's camera through version 2 of the bridge. If it was stopped with it, since the
     * car's screen started, it is given back here, tried for a minute.
     */
    fun giveBackLeft(context: Context) {
        val p = (context.applicationContext ?: context).getSharedPreferences(VhalBridge.CAR_STATE_PREFS, Context.MODE_PRIVATE)
        if (p.getString(KEY_HELD, null) != BootId.now) return
        Thread({
            for (i in 0 until 60) { if (ask("CAM STOP", ANSWER_MS)?.startsWith("OK") == true) break; Thread.sleep(1_000) }
            p.edit().remove(KEY_HELD).apply()
        }, "camera-give-back").apply { isDaemon = true; start() }
    }
    private const val KEY_HELD = "camera_held"

    /** One line to the bridge; its answer (up to [lines] lines), or null when there is none. */
    private fun ask(line: String, answerMs: Int, lines: Int = 1): String? = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(VhalBridge.HOST, port), CONNECT_MS)
            s.soTimeout = answerMs
            s.getOutputStream().apply { write((line + "\n").toByteArray(Charsets.US_ASCII)); flush() }
            val r = s.getInputStream().bufferedReader()
            val out = ArrayList<String>()
            out += r.readLine() ?: return@use null
            s.soTimeout = MORE_MS
            while (out.size < lines) out += (try { r.readLine() } catch (e: java.net.SocketTimeoutException) { null }) ?: break
            out.joinToString("\n")
        }
    }.getOrNull()
    /** The bridge's command port (another one in tests). */
    @Volatile internal var port = VhalBridge.PORT
}

package org.oceanlive.nova.send

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

/** Pure: Send to car's server mode rules (tested in SendRulesTest). */
object ServerSendRules {
    /** Server files are at most 200 MB (hardware/src/carsend.ts MAX_FILE). */
    const val MAX_FILE = 200L * 1024 * 1024
    /** While the screen is open: look for a file this often. */
    const val OPEN_POLL_MS = 5_000L
    /** After it closed: once a minute... */
    const val AFTER_POLL_MS = 60_000L
    /** ...for this long (the slot's own lifetime). */
    const val AFTER_MS = 30 * 60_000L

    /**
     * Pure: how long to wait before the next look, or null to stop. [open]: the screen is open; [closedAt]: when it
     * closed (null: never opened a slot this time); [now]: same clock.
     */
    fun nextPoll(open: Boolean, closedAt: Long?, now: Long): Long? = when {
        open -> OPEN_POLL_MS
        closedAt == null -> null
        now - closedAt < AFTER_MS -> AFTER_POLL_MS
        else -> null
    }

    /** A key already saved but not yet deleted on the server is remembered this long (the server keeps files a day). */
    const val REMEMBER_MS = 24 * 60 * 60_000L

    /** What to do with one file the server lists. */
    enum class Action { FETCH, DELETE_ONLY, SKIP }

    /**
     * Pure: [key] (listed with [size] bytes) for car [id]. Not the car's own: [Action.SKIP] (the server refuses it
     * anyway). Already saved ([saved]: only its DELETE failed) or over [MAX_FILE] (the car would never take it):
     * [Action.DELETE_ONLY], so it isn't saved twice nor listed again for a day. Otherwise [Action.FETCH].
     */
    fun action(id: String, key: String, size: Long, saved: Boolean): Action = when {
        !ownKey(id, key) -> Action.SKIP
        saved || size > MAX_FILE -> Action.DELETE_ONLY
        else -> Action.FETCH
    }

    /** Pure: the slot token inside a server key (car-send/<id>/<token>/<name>), or null. */
    fun tokenOf(key: String): String? = key.split('/').getOrNull(2)?.takeIf { SendToken.wellFormed(it) }

    /** Pure: whether the server link (slot [token], expiring at [expiresAt] wall-clock ms) can still be shown at [now]. */
    fun slotLive(token: String, expiresAt: Long, now: Long, used: Set<String>): Boolean = now < expiresAt && token !in used

    /** Pure: [expires] ("2026-12-19T10:30:00.000Z") as epoch ms, or [fallback] when missing or unreadable. */
    fun expiresAt(expires: String?, fallback: Long): Long = runCatching { java.time.Instant.parse(expires!!).toEpochMilli() }.getOrDefault(fallback)

    /** Pure: whether a key the server listed belongs to car [id] (it never lists others; checked anyway). */
    fun ownKey(id: String, key: String): Boolean {
        val p = key.split('/')
        return p.size == 4 && p[0] == "car-send" && p[1] == id && SendToken.wellFormed(p[2]) && p[3].isNotEmpty() && p[3] != "." && p[3] != ".."
    }
}

/**
 * Send to car via the server (hardware.oceanlive.org, src/carsend.ts), for a phone that isn't on the car's Wi-Fi. The
 * car asks for a slot (its link goes in the QR code), then looks for the file every 5 s while the screen is open and
 * once a minute for 30 minutes after; each file is downloaded into the same Downloads folder and deleted from the
 * server. Any Driftwood car can use it (the server limits links per car and overall). Uses the car's
 * library ID, like RemoteDiag.
 */
object ServerSend {
    /** One server link: [expiresAt] in wall-clock ms (the worker says when; 30 minutes if it doesn't). */
    data class Slot(val token: String, val url: String, val expiresAt: Long)

    @Volatile var status: String = ""; private set
    @Volatile private var open = false
    @Volatile private var closedAt: Long? = null
    @Volatile private var polling = false
    /** Keys saved here whose DELETE on the server hasn't worked yet (key -> when saved): never saved twice. */
    private val saved = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val _usedTokens = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    /** Slots whose file has arrived (one file per slot): the screen drops their link. */
    val usedTokens: kotlinx.coroutines.flow.StateFlow<Set<String>> = _usedTokens

    private fun id(context: Context) = org.oceanlive.nova.icc.AppLibrary.id(context)
    private val base get() = org.oceanlive.nova.BoxApi.BASE

    private fun conn(url: String, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply { requestMethod = method; connectTimeout = 15_000; readTimeout = 30_000 }

    /** Asks the server for an upload link. Blocking. */
    fun slot(context: Context): Result<Slot> = runCatching {
        val c = conn("$base/api/car/send/slot?id=${id(context)}", "POST")
        c.doOutput = true; c.setFixedLengthStreamingMode(0); c.outputStream.close()
        when (c.responseCode) {
            200 -> JSONObject(c.inputStream.bufferedReader().readText()).let { j ->
                val token = j.getString("token"); val url = j.getString("url")
                require(SendToken.wellFormed(token) && url.startsWith("https://")) { "The server's answer looks wrong." }
                val fallback = System.currentTimeMillis() + ServerSendRules.AFTER_MS
                // never trust a later time than the slot's own 30 minutes
                Slot(token, url, minOf(ServerSendRules.expiresAt(j.optString("expires", ""), fallback), fallback))
            }
            403 -> error("The server doesn't take files for this car (car ID ${org.oceanlive.nova.icc.AppLibrary.short(id(context))}).")
            429 -> error("Too many links this hour. Try again later, or use the car's Wi-Fi.")
            else -> error("The server answered ${c.responseCode}.")
        }
    }

    /**
     * Takes back a link that a new one replaced, so nobody who saw the old code can still send with it. Best effort (it
     * runs out after 30 minutes anyway; a server without this answers 405). Blocking.
     */
    fun cancel(context: Context, slot: Slot) {
        if (slot.token in _usedTokens.value) return
        runCatching { conn("$base/api/car/send/slot?id=${id(context)}&token=${slot.token}", "DELETE").run { responseCode; disconnect() } }
    }

    /** The screen opened ([on]) or closed: polling follows (ServerSendRules.nextPoll). */
    fun screen(context: Context, on: Boolean) {
        open = on
        if (!on && polling) closedAt = android.os.SystemClock.elapsedRealtime()
    }

    /** Starts looking for files (after a slot was made). */
    fun startPolling(context: Context) {
        val app = context.applicationContext
        closedAt = null
        if (polling) return
        polling = true
        thread(isDaemon = true, name = "send-to-car-poll") {
            try {
                while (true) {
                    runCatching { fetchPending(app) }.onFailure { status = "Can't reach the server: ${it.message}" }
                    val wait = ServerSendRules.nextPoll(open, closedAt, android.os.SystemClock.elapsedRealtime()) ?: break
                    Thread.sleep(wait)
                }
            } finally { polling = false }
        }
    }

    /** Deletes a file on the server; true when it's gone (deleted now, or already). */
    private fun delete(q: String): Boolean = runCatching { conn("$base/api/car/send/file?$q", "DELETE").responseCode.let { it in 200..299 || it == 404 } }.getOrDefault(false)

    /** Downloads every waiting file, then deletes it on the server. Blocking. */
    fun fetchPending(context: Context) {
        val id = id(context)
        val c = conn("$base/api/car/send/pending?id=$id")
        if (c.responseCode != 200) { status = "The server answered ${c.responseCode}"; return }
        val files = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("files") ?: return
        val now = System.currentTimeMillis()
        saved.entries.removeIf { now - it.value > ServerSendRules.REMEMBER_MS }
        for (i in 0 until files.length()) {
            val o = files.optJSONObject(i) ?: continue
            val key = o.optString("key")
            val size = o.optLong("size")
            val q = "id=$id&key=${URLEncoder.encode(key, "UTF-8")}"
            when (ServerSendRules.action(id, key, size, saved.containsKey(key))) {
                ServerSendRules.Action.SKIP -> continue
                ServerSendRules.Action.DELETE_ONLY -> {
                    if (size > ServerSendRules.MAX_FILE && !saved.containsKey(key)) status = "Skipped a file over 200 MB"
                    if (delete(q)) saved.remove(key)
                    continue
                }
                ServerSendRules.Action.FETCH -> Unit
            }
            val dir = ReceivedFiles.dir(context).apply { mkdirs() }
            // never fill the car: leave it on the server (for a day) until there is room
            if (!SendSpace.fits(dir.usableSpace, size)) { status = "Not enough free space on the car for ${SendNames.sanitize(key.substringAfterLast('/'))}"; continue }
            val d = conn("$base/api/car/send/file?$q")
            if (d.responseCode != 200) continue
            val tmp = File(dir, ".send-${SendToken.generate()}.part")
            var ok = false
            try {
                d.inputStream.use { inp -> tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var n: Int; var total = 0L
                    while (inp.read(buf).also { n = it } > 0) {
                        total += n
                        if (total > ServerSendRules.MAX_FILE) error("too big")
                        out.write(buf, 0, n)
                    }
                    ok = total > 0
                } }
            } catch (_: Exception) { ok = false }
            if (!ok) { tmp.delete(); continue }
            val final = synchronized(LocalSendServer::class.java) {
                File(dir, SendNames.unique(SendNames.sanitize(key.substringAfterLast('/'))) { File(dir, it).exists() }).takeIf { tmp.renameTo(it) }
            }
            if (final == null) { tmp.delete(); continue }
            // remembered until the DELETE works, so a failed DELETE never means the same file saved again next poll
            saved[key] = now
            if (delete(q)) saved.remove(key)
            ServerSendRules.tokenOf(key)?.let { t -> _usedTokens.value = _usedTokens.value + t }
            ReceivedFiles.received(context, final)
            status = "Received ${final.name}"
        }
    }
}

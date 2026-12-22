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

    /** A download that failed this often waits for the owner (they open Send to car again), so it can't use up their data. */
    const val MAX_TRIES = 5

    /** Pure: how long to wait after [fails] failed downloads of one file (15 s, 30 s, 1 min, 2 min), or null to give up. */
    fun retryWait(fails: Int): Long? = if (fails >= MAX_TRIES) null else 15_000L shl (fails - 1).coerceAtLeast(0)

    /** A temporary file nobody has written to for this long is a leftover (a transfer gives up after 30 s without data). */
    const val LEFTOVER_MS = 10 * 60_000L
    private val PART = Regex("\\.send-[0-9a-f]{32}\\.part")

    /**
     * Pure: whether [name], last written at [modified], is a part file left by a transfer that was cut off (the car
     * switched off, Driftwood killed or updated). Nothing else in Downloads is ever one. Both times on the wall clock; a
     * time well ahead of [now] is from before the car's clock was set right.
     */
    fun leftover(name: String, modified: Long, now: Long): Boolean = PART.matches(name) && Math.abs(now - modified) > LEFTOVER_MS

    /** Pure: when a new slot's after-close time starts: not yet while the screen is [open], [now] when it already closed. */
    fun closedAtFor(open: Boolean, now: Long): Long? = if (open) null else now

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

    /** Pure: whether the server link (slot [token], expiring at [expiresAt]) can still be shown at [now] (same clock). */
    fun slotLive(token: String, expiresAt: Long, now: Long, used: Set<String>): Boolean = now < expiresAt && token !in used

    /** Pure: [expires] ("2026-12-19T10:30:00.000Z") as epoch ms, or [fallback] when missing or unreadable. */
    fun expiresAt(expires: String?, fallback: Long): Long = runCatching { java.time.Instant.parse(expires!!).toEpochMilli() }.getOrDefault(fallback)

    /**
     * Pure: how long a new slot lives, from the server's own clock: its [expires] minus [serverNow] (the answer's Date
     * header; 0 when missing), at most [AFTER_MS]. Never the car's wall clock, which can be wrong by hours.
     */
    fun lifeMs(expires: String?, serverNow: Long): Long {
        val end = expiresAt(expires, 0L)
        return if (end <= 0L || serverNow <= 0L) AFTER_MS else (end - serverNow).coerceIn(0L, AFTER_MS)
    }

    /**
     * Pure: what the server calls the car with this [secret] (hardware/src/carsend.ts carOf): its SHA-256, 64 hex digits.
     * Files are listed under it; it doesn't open anything.
     */
    fun carId(secret: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(secret.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Pure: whether a key the server listed belongs to car [id] (it never lists others; checked anyway). */
    fun ownKey(id: String, key: String): Boolean {
        val p = key.split('/')
        return p.size == 4 && p[0] == "car-send" && p[1] == id && SendToken.wellFormed(p[2]) && p[3].isNotEmpty() && p[3] != "." && p[3] != ".."
    }
}

/**
 * This car's own secret for Send to car's server mode: 256 random bits, made once on the car. It is the only thing that
 * lists, fetches and deletes the files sent to this car, so it is never shown, never logged, sent only to
 * hardware.oceanlive.org's Send to car (in a header, not the URL), and kept in a file of its own that Android's backups
 * leave out (res/xml/backup_rules.xml, data_extraction_rules.xml). Not the library ID: that one is shown on the screen.
 */
internal object SendSecret {
    const val PREFS = "send_secret"
    private const val KEY = "secret"

    @Synchronized fun get(context: Context): String {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getString(KEY, null)?.let { return it }
        val s = generate()
        p.edit().putString(KEY, s).apply()
        return s
    }

    /** 256 random bits as 64 hex digits. */
    fun generate(): String = SendToken.generate() + SendToken.generate()
}

/**
 * Send to car via the server (hardware.oceanlive.org, src/carsend.ts), for a phone that isn't on the car's Wi-Fi. The
 * car asks for a slot (its link goes in the QR code), then looks for the file every 5 s while the screen is open and
 * once a minute for 30 minutes after; each file is downloaded into the same Downloads folder and deleted from the
 * server. Any Driftwood car can use it (the server limits links per car and overall). The car proves who it is with
 * [SendSecret].
 */
object ServerSend {
    /** One server link: [expiresAt] on the car's elapsedRealtime clock (the server says how long; at most 30 minutes). */
    data class Slot(val token: String, val url: String, val expiresAt: Long)

    @Volatile var status: String = ""; private set
    @Volatile private var open = false
    @Volatile private var closedAt: Long? = null
    /** The thread looking for files, or null. Changed only under this object's lock, together with [closedAt]. */
    private var poller: Thread? = null
    /** Keys saved here whose DELETE on the server hasn't worked yet (key -> when saved): never saved twice. */
    private val saved = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Downloads that failed (key -> how often, and when the next try may start on elapsedRealtime; null: gave up). */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Failure>()
    private data class Failure(val count: Int, val nextAt: Long?)
    private val _trouble = kotlinx.coroutines.flow.MutableStateFlow("")
    /** For the screen: a file the car stopped trying to download, or "". */
    val trouble: kotlinx.coroutines.flow.StateFlow<String> = _trouble
    private val _usedTokens = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    /** Slots whose file has arrived (one file per slot): the screen drops their link. */
    val usedTokens: kotlinx.coroutines.flow.StateFlow<Set<String>> = _usedTokens

    private val base get() = org.oceanlive.nova.BoxApi.BASE
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** One request with this car's [secret]. [block] reads the answer; the connection is closed whatever happens. */
    private inline fun <T> request(secret: String, url: String, method: String = "GET", block: (HttpURLConnection) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.instanceFollowRedirects = false   // the secret goes to this server only
            c.setRequestProperty("Authorization", "Bearer $secret")
            return block(c)
        } finally {
            runCatching { c.errorStream?.close() }
            c.disconnect()
        }
    }

    /** Asks the server for an upload link. Blocking. */
    fun slot(context: Context): Result<Slot> = runCatching {
        request(SendSecret.get(context), "$base/api/car/send/slot", "POST") { c ->
            c.doOutput = true; c.setFixedLengthStreamingMode(0); c.outputStream.close()
            when (c.responseCode) {
                200 -> JSONObject(c.inputStream.bufferedReader().use { it.readText() }).let { j ->
                    val token = j.getString("token"); val url = j.getString("url")
                    require(SendToken.wellFormed(token) && url.startsWith("https://")) { "The server's answer looks wrong." }
                    Slot(token, url, clock() + ServerSendRules.lifeMs(j.optString("expires", ""), c.date))
                }
                401, 403 -> error("The server didn't accept this car. Update Driftwood, or use the car's Wi-Fi.")
                429 -> error("Too many links this hour. Try again later, or use the car's Wi-Fi.")
                else -> error("The server answered ${c.responseCode}.")
            }
        }
    }

    /**
     * The screen opened ([on]) or closed: polling follows (ServerSendRules.nextPoll). Opening it also clears leftovers of
     * cut-off transfers, and tries files again that the car had given up on.
     */
    @Synchronized fun screen(context: Context, on: Boolean) {
        open = on
        if (!on) { if (poller != null) closedAt = clock(); return }
        val app = context.applicationContext
        thread(isDaemon = true, name = "send-to-car-clean") { runCatching { removeLeftovers(app) } }
        _trouble.value = ""
        if (failed.isNotEmpty()) { failed.clear(); startPolling(app) }
    }

    /** Starts looking for files (after a slot was made). The screen may have closed while the server was asked. */
    @Synchronized fun startPolling(context: Context) {
        val app = context.applicationContext
        closedAt = ServerSendRules.closedAtFor(open, clock())
        if (poller != null) return
        poller = thread(isDaemon = true, name = "send-to-car-poll") {
            while (true) {
                runCatching { fetchPending(app) }.onFailure { status = "Can't reach the server: ${it.message}" }
                // stopping is decided under the lock, so a slot made at this moment starts a new thread
                val wait = synchronized(this) { ServerSendRules.nextPoll(open, closedAt, clock()).also { if (it == null) poller = null } } ?: break
                Thread.sleep(wait)
            }
        }
    }

    /** Deletes part files of cut-off transfers, this mode's and the same-Wi-Fi one's (LocalSendServer). Blocking. */
    private fun removeLeftovers(context: Context) {
        val dirs = listOfNotNull(ReceivedFiles.dir(context), context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)).distinct()
        val wall = System.currentTimeMillis()
        for (d in dirs) d.listFiles()?.forEach { if (ServerSendRules.leftover(it.name, it.lastModified(), wall)) it.delete() }
    }

    /** Deletes a file on the server; true when it's gone (deleted now, or already). */
    private fun delete(secret: String, url: String): Boolean =
        runCatching { request(secret, url, "DELETE") { c -> c.responseCode.let { it in 200..299 || it == 404 } } }.getOrDefault(false)

    /** Counts a failed download of [key]; after ServerSendRules.MAX_TRIES the screen says so and it waits for the owner. */
    private fun noteFailure(key: String, name: String) {
        val n = (failed[key]?.count ?: 0) + 1
        val wait = ServerSendRules.retryWait(n)
        failed[key] = Failure(n, wait?.let { clock() + it })
        status = "Couldn't download $name"
        if (wait == null) _trouble.value = "Couldn't download $name. Close Send to car and open it again to retry."
    }

    /** Downloads every waiting file, then deletes it on the server. Blocking. */
    fun fetchPending(context: Context) {
        val secret = SendSecret.get(context)
        val id = ServerSendRules.carId(secret)
        val files = request(secret, "$base/api/car/send/pending") { c ->
            if (c.responseCode != 200) { status = "The server answered ${c.responseCode}"; return }
            JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("files")
        } ?: return
        val now = System.currentTimeMillis()
        saved.entries.removeIf { now - it.value > ServerSendRules.REMEMBER_MS }
        for (i in 0 until files.length()) {
            val o = files.optJSONObject(i) ?: continue
            val key = o.optString("key")
            val size = o.optLong("size")
            val url = "$base/api/car/send/file?key=${URLEncoder.encode(key, "UTF-8")}"
            when (ServerSendRules.action(id, key, size, saved.containsKey(key))) {
                ServerSendRules.Action.SKIP -> continue
                ServerSendRules.Action.DELETE_ONLY -> {
                    if (size > ServerSendRules.MAX_FILE && !saved.containsKey(key)) status = "Skipped a file over 200 MB"
                    if (delete(secret, url)) saved.remove(key)
                    continue
                }
                ServerSendRules.Action.FETCH -> Unit
            }
            val f = failed[key]
            if (f != null && (f.nextAt == null || clock() < f.nextAt)) continue
            val name = SendNames.sanitize(key.substringAfterLast('/'))
            val dir = ReceivedFiles.dir(context).apply { mkdirs() }
            // never fill the car: leave it on the server (for a day) until there is room
            if (!SendSpace.fits(dir.usableSpace - SendSpace.promised, size)) { status = "Not enough free space on the car for $name"; continue }
            val tmp = File(dir, ".send-${SendToken.generate()}.part")
            val ok = try { request(secret, url) { d -> d.responseCode == 200 && save(d.inputStream, tmp, size) } } catch (_: Exception) { false }
            val final = if (!ok) null else synchronized(LocalSendServer::class.java) {
                File(dir, SendNames.unique(name) { File(dir, it).exists() }).takeIf { tmp.renameTo(it) }
            }
            if (final == null) { tmp.delete(); noteFailure(key, name); continue }
            failed.remove(key)
            // remembered until the DELETE works, so a failed DELETE never means the same file saved again next poll
            saved[key] = now
            if (delete(secret, url)) saved.remove(key)
            ServerSendRules.tokenOf(key)?.let { t -> _usedTokens.value = _usedTokens.value + t }
            ReceivedFiles.received(context, final)
            status = "Received ${final.name}"
        }
    }

    /** Writes [inp] to [to]; true only when exactly the [size] bytes the server listed arrived. */
    internal fun save(inp: java.io.InputStream, to: File, size: Long): Boolean {
        var total = 0L
        inp.use { to.outputStream().use { out ->
            val buf = ByteArray(64 * 1024); var n: Int
            while (inp.read(buf).also { n = it } > 0) {
                total += n
                if (total > size) return false
                out.write(buf, 0, n)
            }
        } }
        return total > 0 && total == size
    }
}

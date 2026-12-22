package org.oceanlive.nova.icc

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Remote diagnostics, for the owner's own car only (remote.ts on hardware.oceanlive.org). While the owner has it
 * on (Developer options), Nova asks the server every 20 s for a command for this car (the ICC can only connect
 * out), runs it through the car's ADB and sends the output back. The car must be approved on the server, which takes
 * commands only with the release key; the car itself trusts the server (it has no signature to check). Uses the car's
 * library ID. Only while Developer options is on.
 */
object RemoteDiag {
    /** After a command, poll fast for this long. */
    private const val BURST_MS = 180_000L
    @Volatile private var lastJobAt = Long.MIN_VALUE / 2

    @Volatile private var running = false
    /** Each start and stop moves this on: a poller from before (still asleep or waiting on the network) then stops. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var worker: Thread? = null
    @Volatile var status = "Off"; private set
    @Volatile var last = ""; private set

    fun enabled(c: Context) = org.oceanlive.nova.SecretPrefs.of(c).getBoolean("remoteDiag", false)
    fun setEnabled(c: Context, on: Boolean) {
        org.oceanlive.nova.SecretPrefs.of(c).edit().putBoolean("remoteDiag", on).apply()
        if (on) start(c) else stop()
    }

    private fun stop() {
        running = false
        generation.incrementAndGet()
        worker?.interrupt()                                  // wake it from its sleep: it sees the new generation and ends
        worker = null
        status = "Off"
    }

    /**
     * Pure: the wait before the next ask after [fails] failed asks in a row (not approved yet, or no server): 20 s, then
     * 60 s, then 5 min, instead of every 20 s for good. 0 fails: the normal [burst] or 20 s wait.
     */
    fun waitMs(fails: Int, burst: Boolean): Long = when {
        fails <= 0 -> if (burst) 2_000L else 20_000L
        fails == 1 -> 20_000L
        fails == 2 -> 60_000L
        else -> 300_000L
    }

    fun start(context: Context) {
        val app = context.applicationContext
        if (!enabled(app) || running || !org.oceanlive.nova.ui.DevMode.on(app)) return
        running = true
        val mine = generation.incrementAndGet()
        fun live() = running && generation.get() == mine
        val id = AppLibrary.id(app)
        val shortId = AppLibrary.short(id)                  // the whole ID opens this car's files: not on screen by itself
        val base = org.oceanlive.nova.BoxApi.BASE
        worker = thread(name = "remote-diag", isDaemon = true) {
            status = "Waiting for commands (car ID $shortId)"
            var fails = 0
            while (live()) {
                var failed = false
                runCatching {
                    val c = URL("$base/api/remote/next?id=$id").openConnection() as HttpURLConnection
                    try {
                    c.connectTimeout = 15_000; c.readTimeout = 20_000
                    when (c.responseCode) {
                        200 -> {
                            val job = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                            if (!live()) return@runCatching             // switched off while asking: don't run it
                            val n = job.getString("n"); val cmd = job.getString("command")
                            last = cmd; status = "Running: ${cmd.take(60)}"
                            lastJobAt = android.os.SystemClock.elapsedRealtime()
                            // The camera probe and VHAL commands are handled here; anything else runs in the car's shell.
                            val out = if (cmd.trim() == org.oceanlive.nova.dashcam.CamProbe.COMMAND) {
                                status = "Camera probe (Park only)"
                                runCatching { org.oceanlive.nova.dashcam.CamProbe.run(app) }.getOrElse { "(failed: ${it.message})" }
                            } else if (cmd.trim().startsWith(VhalRemote.COMMAND + " ")) {
                                status = "Car data (VHAL) command"
                                runCatching { VhalRemote.run(cmd, log = { LocalAdb.exec(it, 30_000) }) }.getOrElse { "(failed: ${it.message})" }
                            } else runCatching { LocalAdb.exec(cmd, 120_000) }.getOrElse { "(failed: ${it.message})" }
                            val p = URL("$base/api/remote/result?id=$id&n=$n").openConnection() as HttpURLConnection
                            try {
                                p.requestMethod = "POST"; p.doOutput = true; p.connectTimeout = 15_000; p.readTimeout = 30_000
                                val body = out.toByteArray(Charsets.UTF_8).let { if (it.size > 4_000_000) it.copyOf(4_000_000) else it }
                                p.setFixedLengthStreamingMode(body.size)
                                p.outputStream.use { it.write(body) }
                                if (p.responseCode != 200) runCatching { p.errorStream?.close() }
                            } finally { p.disconnect() }
                            if (live()) status = "Waiting for commands (car ID $shortId)"
                        }
                        204 -> Unit
                        403 -> { failed = true; runCatching { c.errorStream?.close() }
                            if (live()) status = "This car isn't approved for remote diagnostics yet (car ID $shortId)" }
                        else -> { failed = true; runCatching { c.errorStream?.close() }; if (live()) status = "Server answered ${c.responseCode}" }
                    }
                    } finally { c.disconnect() }
                }.onFailure { failed = true; if (live()) status = "Can't reach the server: ${it.message}" }
                fails = if (failed) fails + 1 else 0
                // Burst: right after a command, look for the next one every 2 s for 3 minutes (testing goes fast),
                // otherwise every 20 s; after failures (not approved, no network) 20 s, 60 s, then every 5 min.
                val burst = android.os.SystemClock.elapsedRealtime() - lastJobAt < BURST_MS
                try { Thread.sleep(waitMs(fails, burst)) } catch (_: InterruptedException) { break }
            }
            if (generation.get() == mine) status = "Off"
        }
    }
}

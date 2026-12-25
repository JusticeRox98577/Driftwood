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
 *
 * Commands for the car's shell run while the gear is read as P. In any other gear, and without one, only those run that
 * surely just read, and only on the owner's own car ([RemoteRead]); they get half a minute, so that they don't hold up what
 * else asks the car on the road. A command queued more than [MAX_AGE_MS] ago is refused. It switches itself off
 * [MAX_ON_MS] after it was switched on, except on the owner's own car while [stays] is on. Changing car settings ("nova-vhal
 * set") needs a second switch, off by default, which never lasts longer than that.
 * Every command is noted in the Drive log, and in Park a short message shows it on the screen: outside Park nothing should
 * draw the driver's eye.
 */
object RemoteDiag {
    /** After a command, poll fast for this long. */
    private const val BURST_MS = 180_000L
    /** The longest a command may take outside Park. */
    private const val ROAD_MS = 30_000L
    @Volatile private var lastJobAt = Long.MIN_VALUE / 2

    @Volatile private var running = false
    /** Each start and stop moves this on: a poller from before (still asleep or waiting on the network) then stops. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var worker: Thread? = null
    @Volatile var status = "Off"; private set
    @Volatile var last = ""; private set

    private fun prefs(c: Context) = org.oceanlive.nova.SecretPrefs.of(c)
    fun enabled(c: Context) = prefs(c).getBoolean("remoteDiag", false)
    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("remoteDiag", on)
            .putLong(KEY_UNTIL, if (on) System.currentTimeMillis() + MAX_ON_MS else 0L)
            .apply { if (!on) putBoolean(KEY_MAY_SET, false) }.apply()
        DriveLog.add("remote diagnostics ${if (on) "on" else "off"}")
        if (on) start(c) else stop()
    }

    /** It stays on for this long. */
    const val MAX_ON_MS = 4 * 3600_000L
    /** A command waits on the server for this long at most. */
    const val MAX_AGE_MS = 10 * 60_000L
    private const val KEY_UNTIL = "remoteDiagUntil"
    private const val KEY_MAY_SET = "remoteDiagSet"

    private const val KEY_SET_UNTIL = "remoteDiagSetUntil"
    private const val KEY_STAYS = "remoteDiagStays"
    private const val KEY_GIVEN = "remoteDiagGiven"

    /** Whether remote commands may also change settings (nova-vhal set): until it's switched off, or [MAX_ON_MS] are over where the rest [stays] on. */
    fun maySet(c: Context) = prefs(c).getBoolean(KEY_MAY_SET, false) && (!stays(c) || leftMs(prefs(c).getLong(KEY_SET_UNTIL, 0L), System.currentTimeMillis()) > 0)
    fun setMaySet(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_MAY_SET, on).putLong(KEY_SET_UNTIL, if (on) System.currentTimeMillis() + MAX_ON_MS else 0L).apply()

    /** "Keep it on": no time limit, also over a restart of the car. The owner's own car only. */
    fun stays(c: Context): Boolean = org.oceanlive.nova.OwnerPreview.untriedCommands && prefs(c).getBoolean(KEY_STAYS, false)
    fun setStays(c: Context, on: Boolean) {
        if (!org.oceanlive.nova.OwnerPreview.untriedCommands) return
        prefs(c).edit().putBoolean(KEY_STAYS, on).putLong(KEY_UNTIL, System.currentTimeMillis() + MAX_ON_MS).apply()
        DriveLog.add("remote diagnostics ${if (on) "stay on" else "go off after ${MAX_ON_MS / 3600_000} hours"}")
        if (enabled(c)) { stop(); start(c) }                 // the poller takes its time limit when it starts
    }

    /** Pure: whether this build switches it on by itself now: only one of the [owners] own that says so ([own]), and only once. Never on anybody else's car. */
    internal fun givesOnce(own: Boolean, owners: Boolean, given: Boolean): Boolean = own && owners && !given
    /** A build that comes with it on (BuildConfig.OWN_SWITCHES) switches it on once; off stays off after that. */
    private fun giveOnce(c: Context) {
        if (!givesOnce(org.oceanlive.nova.BuildConfig.OWN_SWITCHES, org.oceanlive.nova.OwnerPreview.untriedCommands, prefs(c).getBoolean(KEY_GIVEN, false))) return
        prefs(c).edit().putBoolean(KEY_GIVEN, true).putBoolean(KEY_STAYS, true).putBoolean("remoteDiag", true).putLong(KEY_UNTIL, System.currentTimeMillis() + MAX_ON_MS).apply()
        DriveLog.add("remote diagnostics on, and stay on")
    }

    /** Pure: how much longer it stays on at [nowMs] (wall clock: it holds over a restart), 0 when that time passed or can't be right. */
    fun leftMs(untilMs: Long, nowMs: Long): Long = (untilMs - nowMs).let { if (it in 1..MAX_ON_MS) it else 0L }

    /** Pure: whether the command [n] (the server's clock when it was queued, in ms) may still run at [serverNowMs] (the same clock). */
    fun fresh(n: String, serverNowMs: Long): Boolean =
        n.toLongOrNull()?.let { serverNowMs - it in -60_000L..MAX_AGE_MS } == true

    private fun say(c: Context, text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { android.widget.Toast.makeText(c, text, android.widget.Toast.LENGTH_LONG).show() }
        }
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
        if (running || !org.oceanlive.nova.ui.DevMode.on(app)) return
        giveOnce(app)
        if (!enabled(app)) return
        val forGood = stays(app)
        val left = if (forGood) MAX_ON_MS else leftMs(prefs(app).getLong(KEY_UNTIL, 0L), System.currentTimeMillis())
        if (left == 0L) {                                    // also the first start of a version that has the limit
            say(app, "Remote diagnostics switched off: they stay on for ${MAX_ON_MS / 3600_000} hours at most")
            setEnabled(app, false); return
        }
        val until = android.os.SystemClock.elapsedRealtime() + left
        running = true
        val mine = generation.incrementAndGet()
        fun live() = running && generation.get() == mine
        say(app, "Remote diagnostics are on: Ocean Live can run checks on this car")
        val id = AppLibrary.id(app)
        val shortId = AppLibrary.short(id)                  // the whole ID works like a password: not on screen by itself
        val base = org.oceanlive.nova.BoxApi.BASE
        worker = thread(name = "remote-diag", isDaemon = true) {
            status = "Waiting for commands (car ID $shortId)"
            var fails = 0
            while (live()) {
                if (!forGood && android.os.SystemClock.elapsedRealtime() >= until) {
                    say(app, "Remote diagnostics switched off after ${MAX_ON_MS / 3600_000} hours")
                    setEnabled(app, false); break
                }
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
                            val fresh = fresh(n, c.date.takeIf { it > 0 } ?: System.currentTimeMillis())
                            DriveLog.add("remote diagnostics${if (fresh) "" else " (too old, refused)"}: ${cmd.replace('\n', ' ').take(80)}")
                            // looked at once: whether it is shown and whether it runs go by the same answer
                            val vehicle = org.oceanlive.nova.Hub.state.value.vehicle
                            val parked = org.oceanlive.nova.car.Driving.parked(vehicle)
                            if (fresh && parked) say(app, "Remote diagnostics: ${cmd.replace('\n', ' ').take(60)}")
                            // The camera probe and VHAL commands are handled here; anything else runs in the car's shell.
                            val out = if (!fresh) "(refused: this command was queued more than ${MAX_AGE_MS / 60_000} minutes ago)"
                            else if (cmd.trim() == org.oceanlive.nova.dashcam.CamProbe.COMMAND) {
                                status = "Camera probe (Park only)"
                                runCatching { org.oceanlive.nova.dashcam.CamProbe.run(app) }.getOrElse { "(failed: ${it.message})" }
                            } else if (cmd.trim().startsWith(VhalRemote.COMMAND + " ")) {
                                status = "Car data (VHAL) command"
                                runCatching { VhalRemote.run(cmd, log = { LocalAdb.exec(it, 30_000) }, maySet = maySet(app)) }.getOrElse { "(failed: ${it.message})" }
                            } else RemoteRead.refusal(cmd, parked, org.oceanlive.nova.OwnerPreview.untriedCommands, "${vehicle?.gear ?: "not read"}")
                                ?: runCatching { if (parked) LocalAdb.exec(cmd, 120_000) else LocalAdb.exec(cmd.trim(), 20_000, totalMs = ROAD_MS) }.getOrElse { LocalAdb.failedText(it) }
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

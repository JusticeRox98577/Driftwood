package org.oceanlive.nova.car

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.HistoryProvider
import org.oceanlive.nova.nav.GpsStatus
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.guide.NavGeo
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** One point of a route: [sec] seconds after the trip's start, the position in 1e-5 degrees (about 1 m). */
data class RoutePoint(val sec: Int, val lat5: Int, val lon5: Int) {
    val lat: Double get() = lat5 / 1e5
    val lon: Double get() = lon5 / 1e5
}

/**
 * Thins the positions of one trip while it is driven. Pure, so tested. A position is kept when the car turned, went
 * [STEP_M], or some time passed on the move; a standing car adds none. At [MAX_POINTS] every other point goes and the
 * steps double, so a long trip gets coarser instead of longer.
 */
class RouteBuilder(private val start: Long, restored: List<RoutePoint> = emptyList()) {
    private val kept = ArrayList(restored.take(MAX_POINTS))
    val points: List<RoutePoint> get() = kept
    private var scale = 1
    /** The bearing the car had at the last kept point. */
    private var keptBearing: Double? = null
    /** The last position taken (kept or not), and when on the clock that never jumps (null: from before a restart). */
    private var last: RoutePoint? = kept.lastOrNull()
    private var lastMono: Long? = null
    private var jumps = 0

    /** A new fix, [mono] on the never-jumping clock, [wall] in UTC ms. True when it was kept. */
    fun add(lat: Double, lon: Double, accuracyM: Double, wall: Long, mono: Long): Boolean {
        if (!lat.isFinite() || !lon.isFinite() || abs(lat) > 90 || abs(lon) > 180 || (abs(lat) < 1e-4 && abs(lon) < 1e-4)) return false
        if (!(accuracyM <= MAX_ACCURACY_M)) return false
        val prev = last
        val pm = lastMono
        val moved = prev?.let { NavGeo.distanceM(it.lat, it.lon, lat, lon) } ?: 0.0
        // a jump no car drives; a few in a row are where the car really is (the position before was the wrong one)
        if (pm != null && moved > 100 + MAX_MPS * (mono - pm).coerceAtLeast(0) / 1000.0 && ++jumps < 5) return false
        if (jumps >= 5 && kept.size == 1) kept.clear()             // only that wrong one so far: not the start of the trip
        jumps = 0
        // the wall clock may be set during a trip: the time never runs back
        val sec = ((wall - start) / 1000).coerceIn((prev?.sec ?: 0).toLong(), Int.MAX_VALUE.toLong()).toInt()
        val p = RoutePoint(sec, (lat * 1e5).roundToInt(), (lon * 1e5).roundToInt())
        val bearing = if (prev != null && moved >= 10) NavGeo.bearing(prev.lat, prev.lon, lat, lon) else null
        last = p; lastMono = mono
        val from = kept.lastOrNull() ?: return keep(p, null)
        val d = NavGeo.distanceM(from.lat, from.lon, lat, lon)
        if (d < maxOf(MIN_M, accuracyM)) return false
        val kb = keptBearing
        val turned = bearing != null && kb != null && abs((bearing - kb + 540) % 360 - 180) >= TURN_DEG && d >= MIN_M * scale
        if (kb == null && bearing != null) keptBearing = bearing
        return if (turned || d >= STEP_M * scale || sec - from.sec >= STEP_SEC * scale) keep(p, bearing) else false
    }

    private fun keep(p: RoutePoint, bearing: Double?): Boolean {
        if (kept.size >= MAX_POINTS) {
            val thinner = kept.filterIndexed { i, _ -> i % 2 == 0 }
            kept.clear(); kept.addAll(thinner); scale *= 2
        }
        kept += p; keptBearing = bearing ?: keptBearing
        return true
    }

    /** The finished route of the trip that ended at [end]: with the last position, and no time after the end. */
    fun finish(end: Long): List<RoutePoint> {
        val l = last; val k = kept.lastOrNull()
        val all = if (l != null && k != null && (l.sec - k.sec >= 60 || NavGeo.distanceM(k.lat, k.lon, l.lat, l.lon) >= 10)) kept + l else kept
        val endSec = ((end - start) / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        return all.map { if (it.sec > endSec) it.copy(sec = endSec) else it }
    }

    companion object {
        /** Kept per trip (one more with the last position): 12 bytes each. */
        const val MAX_POINTS = 1500
        const val STEP_M = 200.0
        const val STEP_SEC = 60
        const val MIN_M = 25.0
        const val TURN_DEG = 15.0
        const val MAX_ACCURACY_M = 50.0
        const val MAX_MPS = 90.0
    }
}

/**
 * The routes of finished trips, beside the trip history (car/TripLog.kt): recorded only while the owner has "Share trips,
 * routes, charges and 12V history with CoastPlay/CoastPilot" on (icc/HistoryProvider.kt, Settings, Trips), only during a trip TripLog
 * records, from the positions the live map already gets (nav/LiveMap.kt). TripLog knows nothing of it, so nothing here can
 * disturb the trip history.
 *
 * One small file per trip, named by its start, in noBackupFilesDir: never in a backup, an upload or a hand-over. No
 * position is ever logged or put into an error. A route goes when its trip goes (500 trips, "Clear history"), the oldest
 * go past [MAX_TOTAL] bytes, and all of them go at once when the switch is turned off or CoastPlay is no longer on the car.
 */
object TripRoutes {
    private const val DIR = "trip_routes"
    private const val TRASH = "trip_routes_deleted_"
    private const val MAGIC = 0x44525431      // "DRT1"
    private const val RECORD = 12
    private const val POLL_MS = 2_000L
    private const val SAVE_MS = 60_000L
    /** Longer than Android takes to put an update of CoastPlay in. */
    private const val LOOK_AGAIN_MS = 15_000L
    /** A fix older than this is not where the car is now (a tunnel). */
    private const val FRESH_MS = 10_000L
    const val MAX_TOTAL = 6L * 1024 * 1024
    /** With less than this free, no route is written (the car needs the room more). */
    private const val MIN_FREE = 50L * 1024 * 1024
    /** A route starting later than this after its trip, or ending earlier than this before the end, doesn't say where the trip did. */
    const val START_WITHIN_SEC = 120
    const val END_WITHIN_SEC = 300

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The switch, and how often it changed: what belongs to an earlier setting is never written after a later one. */
    private data class Sharing(val on: Boolean, val turn: Int)
    private val sharing = MutableStateFlow(Sharing(false, 0))
    private val lock = Any()
    @Volatile private var started = false

    /** The trip whose route is being recorded or finished now (its start), or null. */
    @Volatile var current: Long? = null
        private set

    /** NovaService, after TripLog.start; once per process. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        watchCoastPlay(app)
        // CoastPlay may have been installed or removed while Driftwood wasn't running. But Android also says "not installed"
        // for a moment while an update of it goes in: nothing is recorded then, and it is asked again before the routes go.
        if (HistoryProvider.shared(app) && HistoryProvider.coastPlayHere(app.packageManager) == false)
            scope.launch { delay(LOOK_AGAIN_MS); HistoryProvider.refresh(app) }
        else HistoryProvider.refresh(app)
        scope.launch {
            combine(TripLog.live, sharing) { l, s -> l?.takeIf { it.trip && s.on }?.let { Recording(it.since, it.sinceMono, s.turn) } }.distinctUntilChanged()
                .collectLatest { if (it != null) record(app, it.start, it.startMono, it.turn) }
        }
        scope.launch {
            while (!TripLog.complete) delay(1_000)
            TripLog.trips.collect { trips -> runCatching { tidy(app, trips.take(TripStore.MAX_TRIPS).map { it.start }.toSet()) } }
        }
    }

    /** The trip a route is recorded for: its [start] now, and on the never-jumping clock (null after a restart in mid-trip). */
    private data class Recording(val start: Long, val startMono: Long?, val turn: Int)

    /** CoastPlay installed or updated, or removed (not only replaced by its update): sharing ends or comes back with it, a trip being recorded included. */
    private fun watchCoastPlay(app: Context) {
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val replaced = i.action == Intent.ACTION_PACKAGE_REMOVED && i.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                    if (i.data?.schemeSpecificPart in CoastPlaySwap.PACKAGES && !replaced) scope.launch { HistoryProvider.refresh(app) }
                }
            }, IntentFilter(Intent.ACTION_PACKAGE_REMOVED).apply { addAction(Intent.ACTION_PACKAGE_ADDED); addDataScheme("package") },
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    /** The switch: off deletes every route at once, also the one being recorded. */
    fun setOn(context: Context, on: Boolean) {
        val app = context.applicationContext
        synchronized(lock) {
            if (sharing.value.on != on) sharing.value = Sharing(on, sharing.value.turn + 1)
            // out of reach at once (this may be the main thread), then deleted
            if (!on) runCatching { dir(app).renameTo(File(app.noBackupFilesDir, "$TRASH${System.nanoTime()}")) }
        }
        scope.launch {
            synchronized(lock) {
                if (!sharing.value.on) runCatching { dir(app).deleteRecursively() }      // couldn't be renamed
                app.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith(TRASH) }.forEach { runCatching { it.deleteRecursively() } }
            }
        }
    }

    /** "Clear history": every route but the one being recorded. */
    fun clearFinished(context: Context) {
        val app = context.applicationContext
        scope.launch { synchronized(lock) { (current ?: TripLog.resumed).let { on -> files(app).forEach { (s, f) -> if (s != on) f.delete() } } } }
    }

    private suspend fun record(app: Context, start: Long, startMono: Long?, turn: Int) {
        current = start
        val route = RouteBuilder(start, read(app, start))          // a restart in mid-trip carries on
        var seen: Any? = null
        var dirty = false
        var savedAt = SystemClock.elapsedRealtime()
        try {
            runCatching { LiveMap.startTrip(app) }
            while (true) {
                runCatching {
                    val now = SystemClock.elapsedRealtime()
                    val l = LiveMap.location.value
                    if (l != null && l !== seen) {
                        seen = l
                        if (l.provider == LocationManager.GPS_PROVIDER && (GpsStatus.ageMs(l) ?: Long.MAX_VALUE) in 0..FRESH_MS &&
                            route.add(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy.toDouble() else 0.0, wallNow(start, startMono, now), now)) dirty = true
                    }
                    if (dirty && now - savedAt >= SAVE_MS) { savedAt = now; dirty = false; write(app, start, turn, route.points) }
                }
                delay(POLL_MS)
            }
        } finally {
            runCatching { LiveMap.endTrip(app) }
            // the trip was added to the history before it stopped being live; not there: too short, or cleared, or it goes
            // on under another start
            val next = startNow(start, startMono, TripLog.live.value)
            runCatching {
                val trip = TripLog.trips.value.firstOrNull { it.start == start }
                if (trip != null) write(app, start, turn, route.finish(trip.end))
                else if (next != null) {
                    synchronized(lock) { file(app, start).renameTo(file(app, next)) }
                    write(app, next, turn, route.points)            // the next recorder reads it and carries on
                } else synchronized(lock) { file(app, start).delete() }
            }
            current = null
            if (next == null) runCatching { HistoryProvider.tripsChanged(app) }      // only now with its route
        }
    }

    /**
     * Pure: the time a position taken at [now] on the never-jumping clock is given: from the trip's start on that clock, so
     * one taken between the car's clock being set and the trip's start following it isn't hours off. Without it (after a
     * restart in mid-trip) the car's clock is all there is.
     */
    fun wallNow(start: Long, startMono: Long?, now: Long, clock: Long = System.currentTimeMillis()): Long =
        if (startMono != null) start + (now - startMono) else clock

    /**
     * Pure: the new start of the trip that was recorded under [start], when it still goes on ([live]) and the car's clock was
     * only set right (TripDetector works the start out anew); null when it is over, or its start is the same.
     */
    fun startNow(start: Long, startMono: Long?, live: LiveRecording?): Long? =
        live?.takeIf { it.trip && startMono != null && it.sinceMono == startMono && it.since != start }?.since

    private fun dir(c: Context) = File(c.noBackupFilesDir, DIR)
    private fun file(c: Context, start: Long) = File(dir(c), "$start.bin")
    private fun files(c: Context): List<Pair<Long, File>> =
        dir(c).listFiles().orEmpty().mapNotNull { f -> f.name.removeSuffix(".bin").toLongOrNull()?.let { it to f } }

    /** Through a temporary file, so a full disk or a power cut leaves the file before it. */
    private fun write(c: Context, start: Long, turn: Int, points: List<RoutePoint>) = synchronized(lock) {
        if (sharing.value != Sharing(true, turn) || points.isEmpty()) return@synchronized
        val f = file(c, start)
        val tmp = File(f.path + ".tmp")
        try {
            f.parentFile?.mkdirs()
            if (c.noBackupFilesDir.usableSpace < MIN_FREE) return@synchronized
            tmp.writeBytes(encode(points))
            tmp.renameTo(f)
        } catch (_: Exception) {
        } finally { tmp.delete() }
    }

    /** The saved route of the trip that started at [start], empty when there is none. Not on the main thread. */
    fun read(c: Context, start: Long): List<RoutePoint> =
        runCatching { file(c, start).takeIf { it.exists() }?.readBytes()?.let(::decode) }.getOrNull().orEmpty()

    /** Deletes the routes of trips that are no longer in the history ([trips]: their starts), then the oldest past [MAX_TOTAL]. */
    private fun tidy(c: Context, trips: Set<Long>) = synchronized(lock) {
        val now = System.currentTimeMillis()
        dir(c).listFiles().orEmpty().filter { it.name.endsWith(".tmp") }.forEach { it.delete() }    // cut off in mid-write
        val all = files(c)
        toDelete(all.map { Saved(it.first, it.second.length(), now - it.second.lastModified()) }, trips, current ?: TripLog.resumed)
            .forEach { file(c, it).delete() }
    }

    data class Saved(val start: Long, val bytes: Long, val ageMs: Long)

    /**
     * Pure: which of the [saved] routes go. One without a trip in the history stays for 15 min after it was written: after a
     * restart its trip may still be open. Never [current], the drive that goes on.
     */
    fun toDelete(saved: List<Saved>, trips: Set<Long>, current: Long?, maxTotal: Long = MAX_TOTAL): Set<Long> {
        val out = HashSet<Long>()
        var total = 0L
        for (s in saved.sortedByDescending { it.start }) {
            if (s.start == current) { total += s.bytes; continue }
            if (s.start !in trips && s.ageMs !in 0..15 * 60_000L) { out += s.start; continue }
            total += s.bytes
            if (total > maxTotal) out += s.start
        }
        return out
    }

    /** Pure: [points] as saved: a mark, then 12 bytes each. */
    fun encode(points: List<RoutePoint>): ByteArray =
        ByteBuffer.allocate(4 + points.size * RECORD).putInt(MAGIC).apply { points.forEach { putInt(it.sec).putInt(it.lat5).putInt(it.lon5) } }.array()

    /** Pure: what [encode] made; damaged data gives the points up to the damage. */
    fun decode(bytes: ByteArray): List<RoutePoint> {
        if (bytes.size < 4) return emptyList()
        val b = ByteBuffer.wrap(bytes)
        if (b.int != MAGIC) return emptyList()
        val out = ArrayList<RoutePoint>()
        while (b.remaining() >= RECORD && out.size <= RouteBuilder.MAX_POINTS) {
            val p = RoutePoint(b.int, b.int, b.int)
            if (p.sec < (out.lastOrNull()?.sec ?: 0) || abs(p.lat5) > 9_000_000 || abs(p.lon5) > 18_000_000) break
            out += p
        }
        return out
    }
}

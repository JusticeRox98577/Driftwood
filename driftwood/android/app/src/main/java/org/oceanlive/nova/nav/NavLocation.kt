package org.oceanlive.nova.nav

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread
import android.os.SystemClock
import org.oceanlive.nova.nav.guide.Fix
import org.oceanlive.nova.nav.guide.NavGeo

/**
 * GPS for guidance: the same LocationManager source as [LiveMap] (the Navigate card), but once a second and on its own
 * thread, only while the Navigate screen is open or a trip is running. Each fix goes to [onFix] on that thread.
 */
object NavLocation {
    private var thread: HandlerThread? = null
    private var listener: LocationListener? = null
    /** Holders by name, counted: NovaApp is composed twice, so two "screen" holders can be open at once. */
    private val users = HashMap<String, Int>()
    /** Speed worked out from the last two fixes, for fixes that carry none (network fixes, some GNSS chips). */
    @Volatile private var derivedSpeed = 0.0
    @Volatile var onFix: ((Fix, Location) -> Unit)? = null
    @Volatile var last: Location? = null
        private set

    /** Starts updates for [who] ("screen", "trip"); the first user starts the GPS. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun acquire(context: Context, who: String) {
        users[who] = (users[who] ?: 0) + 1
        if (listener != null) return
        val app = context.applicationContext
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        LiveMap.start(app)
        // where the car is now, not where it was when the GPS was last let go
        last = GpsStatus.freshest(last, LiveMap.location.value, GpsStatus.lastKnown(app))
        val t = HandlerThread("nav-loc").also { it.start() }
        val l = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                // ignore the network provider once GPS is giving fixes (it jumps around)
                val prev = last
                if (loc.provider == LocationManager.NETWORK_PROVIDER && prev != null && prev.provider == LocationManager.GPS_PROVIDER &&
                    gpsFresh(prev.elapsedRealtimeNanos, loc.elapsedRealtimeNanos)) return
                if (!loc.hasSpeed() && prev != null) {
                    val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1_000_000L
                    NavGeo.speedFrom(prev.distanceTo(loc).toDouble(), dt)?.let { derivedSpeed = it }
                }
                last = loc
                onFix?.invoke(toFix(loc), loc)
            }
            @Deprecated("") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        thread = t; listener = l
        register(lm, l, t)
    }

    /**
     * Pure: a GPS fix taken at [gpsNs] still counts at [nowNs]. Both by the boot clock: a fix's own time is the
     * satellites' for GPS and the head unit's clock for the network, which can be hours apart.
     */
    internal fun gpsFresh(gpsNs: Long, nowNs: Long): Boolean = (nowNs - gpsNs) / 1_000_000L < GpsStatus.GPS_KEEPS_MS

    /** Asks both providers for updates; true when at least one took them (else no permission, or no provider). */
    @SuppressLint("MissingPermission")
    private fun register(lm: LocationManager, l: LocationListener, t: HandlerThread): Boolean {
        var any = false
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try { lm.requestLocationUpdates(p, 1000L, 0f, l, t.looper); any = true }
            catch (e: SecurityException) { GpsStatus.logRefused("NavLocation $p", e) }
            catch (e: Exception) { /* no such provider on this device */ }
        }
        registered = any
        return any
    }

    /** Whether Android is sending updates (false: it refused them, e.g. no location permission yet). */
    @Volatile var registered = false
        private set

    /**
     * Asks for updates again after location access was granted or location switched on (no restart of the app):
     * the live map too, and the best last-known position meanwhile.
     */
    @Synchronized
    fun refresh(context: Context) {
        val app = context.applicationContext
        LiveMap.refresh(app)
        if (last == null) last = LiveMap.location.value ?: GpsStatus.lastKnown(app)
        val l = listener ?: return
        val t = thread ?: return
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        runCatching { lm.removeUpdates(l) }
        register(lm, l, t)
    }

    @Synchronized
    fun release(context: Context, who: String) {
        val n = (users[who] ?: return) - 1
        if (n > 0) users[who] = n else users.remove(who)
        if (users.isNotEmpty()) return
        val l = listener ?: return
        runCatching { context.applicationContext.getSystemService(LocationManager::class.java)?.removeUpdates(l) }
        thread?.quitSafely()
        thread = null; listener = null; registered = false
    }

    /**
     * A guidance fix. Speed: the GPS's, else the car's own (from the link), else worked out from the last two fixes,
     * so prompt timing isn't left at 0 km/h. Time: when the fix was taken, not delivered (late fixes after a tunnel).
     */
    fun toFix(l: Location): Fix {
        val carKmh = org.oceanlive.nova.Hub.state.value.vehicle?.speedKmh
        val speed = when {
            l.hasSpeed() -> l.speed.toDouble()
            carKmh != null -> carKmh / 3.6
            else -> derivedSpeed
        }
        val taken = l.elapsedRealtimeNanos / 1_000_000L
        return Fix(
            lat = l.latitude, lon = l.longitude,
            accuracyM = if (l.hasAccuracy()) l.accuracy.toDouble() else 0.0,
            bearing = if (l.hasBearing() && l.hasSpeed() && l.speed > 1f) l.bearing.toDouble() else null,
            speedMps = speed,
            timeMs = if (taken > 0) taken else SystemClock.elapsedRealtime(),
        )
    }
}

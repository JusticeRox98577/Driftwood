package org.oceanlive.nova.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock

/** Why the car's position isn't there (or [OK] when it is). */
enum class GpsState { NO_PERMISSION, LOCATION_OFF, NO_FIX_YET, OK }

/**
 * Where the position for Navigate comes from and, when there is none, why: no location permission (on the ICC it is
 * only granted over the car's ADB, which some cars don't answer), location switched off, or no fix yet. The rules
 * are pure ([classify], [pickLastKnown], [isApproximate]) and tested; [state] and [lastKnown] read Android.
 */
object GpsStatus {
    /** A last-known position may start a route (marked approximate) when it is at most this old. */
    const val LAST_KNOWN_MAX_AGE_MS = 30 * 60_000L
    /** A position older than this is "approximate" (the GPS hasn't confirmed it just now). */
    const val FRESH_MS = 2 * 60_000L
    /** How long planning waits for a GPS fix in all (it shows progress meanwhile). */
    const val FIX_WAIT_MS = 45_000L

    /**
     * The state from what Android says: no permission at all comes first, then a position (whatever the providers
     * say, a position is a position), then no provider that gives fixes switched on ([locationOn]), else waiting
     * for the first fix.
     */
    fun classify(fine: Boolean, coarse: Boolean, locationEnabled: Boolean, hasFix: Boolean): GpsState = when {
        !fine && !coarse -> GpsState.NO_PERMISSION
        hasFix -> GpsState.OK
        !locationEnabled -> GpsState.LOCATION_OFF
        else -> GpsState.NO_FIX_YET
    }

    /** One provider's last-known position: [ageMs] since it was taken (null: unknown), its accuracy (null: none). */
    data class LastKnown(val provider: String, val ageMs: Long?, val accuracyM: Float?)

    /**
     * The best of the providers' last-known positions, or null when none is usable: at most [maxAgeMs] old (an
     * unknown or negative age is not trusted). The freshest wins; within the same minute, the more accurate one
     * (a position with no accuracy counts as the worst).
     */
    fun pickLastKnown(all: List<LastKnown>, maxAgeMs: Long = LAST_KNOWN_MAX_AGE_MS): LastKnown? =
        all.filter { val a = it.ageMs; a != null && a >= 0 && a <= maxAgeMs }
            .minWithOrNull(compareBy<LastKnown>({ it.ageMs!! / 60_000L }, { it.accuracyM ?: Float.MAX_VALUE }, { it.ageMs!! }))

    /** A network position (a guess, often hundreds of metres off) doesn't replace a GPS fix younger than this. */
    const val GPS_KEEPS_MS = 10_000L

    /**
     * Pure: which of positions of these ages is the freshest (its index); one of unknown or impossible age only when
     * there's no other. [gps]: which of them the GPS gave; the freshest of those wins over a network one that is less
     * than [GPS_KEEPS_MS] newer.
     */
    fun freshestOf(agesMs: List<Long?>, gps: List<Boolean> = emptyList()): Int? {
        fun age(i: Int): Long = agesMs[i]?.takeIf { it >= 0 } ?: Long.MAX_VALUE
        val best = agesMs.indices.minByOrNull(::age) ?: return null
        if (gps.getOrElse(best) { true }) return best
        return agesMs.indices.filter { gps.getOrElse(it) { false } && age(it) - age(best) < GPS_KEEPS_MS }.minByOrNull(::age) ?: best
    }

    /**
     * Pure: whether a route may start at a position this old, [waitedMs] after asking. A few seconds old: at once. An
     * older one (up to [FRESH_MS]; the live map takes one every 30 s when Driftwood isn't on screen) would start the
     * route behind a moving car, so the GPS gets a moment to give a newer one first.
     */
    fun startNow(ageMs: Long?, waitedMs: Long): Boolean =
        ageMs != null && !isApproximate(ageMs) && (ageMs <= JUST_NOW_MS || waitedMs >= NEWER_WAIT_MS)

    private const val JUST_NOW_MS = 4_000L
    private const val NEWER_WAIT_MS = 2_000L

    /** A start position this old (null: unknown) isn't a fix of just now, so the screen says the start is approximate. */
    fun isApproximate(ageMs: Long?): Boolean = ageMs == null || ageMs < 0 || ageMs > FRESH_MS

    /** The line the Navigate screen shows for [s] (null when there's nothing to say). */
    fun message(s: GpsState): String? = when (s) {
        GpsState.NO_PERMISSION -> "Driftwood doesn't have location access."
        GpsState.LOCATION_OFF -> "Location is turned off."
        GpsState.NO_FIX_YET -> "No GPS fix yet. The car may be under cover: try again in a moment."
        GpsState.OK -> null
    }

    /** The button that fixes [s] (null: nothing the driver can tap). */
    fun action(s: GpsState): String? = when (s) {
        GpsState.NO_PERMISSION -> "Allow location"
        GpsState.LOCATION_OFF -> "Turn on location"
        GpsState.NO_FIX_YET -> "Try again"
        GpsState.OK -> null
    }

    /** The waiting line with progress, e.g. "Getting a GPS fix… 12 s". */
    fun waitingLine(elapsedMs: Long): String = "Getting a GPS fix… ${(elapsedMs / 1000).coerceAtLeast(0)} s"

    // --- Android ---

    fun hasPermission(context: Context): Boolean = granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
        granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun granted(context: Context, p: String) =
        runCatching { context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /**
     * Pure: location is usable when the GPS or the network provider is on ([gpsOn] false also when the device has no
     * GPS provider): network-only ("battery saving") mode still gives fixes, so it isn't "location off".
     */
    fun locationOn(gpsOn: Boolean, networkOn: Boolean): Boolean = gpsOn || networkOn

    /** Whether any provider that gives fixes (GPS or network) is switched on. */
    fun locationEnabled(context: Context): Boolean = locationOn(gpsEnabled(context), providerEnabled(context, LocationManager.NETWORK_PROVIDER))

    private fun providerEnabled(context: Context, p: String): Boolean = runCatching {
        context.applicationContext.getSystemService(LocationManager::class.java)?.isProviderEnabled(p)
    }.getOrNull() ?: false

    fun gpsEnabled(context: Context): Boolean = runCatching {
        context.applicationContext.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER)
    }.getOrNull() ?: false

    /** The device has a GPS and it is switched off ("battery saving": positions from the network only, if any come). */
    fun gpsSwitchedOff(context: Context): Boolean = !gpsEnabled(context) && runCatching {
        context.applicationContext.getSystemService(LocationManager::class.java)?.allProviders?.contains(LocationManager.GPS_PROVIDER)
    }.getOrNull() == true

    /**
     * The state now; [hasFix]: a fix of just now is there (the session's or the live map's). A position seeded from
     * last-known doesn't count, so location switched off still shows.
     */
    fun state(context: Context, hasFix: Boolean = freshest(NavLocation.last, LiveMap.location.value)?.let { !isApproximate(ageMs(it)) } ?: false): GpsState =
        classify(
            fine = granted(context, Manifest.permission.ACCESS_FINE_LOCATION),
            coarse = granted(context, Manifest.permission.ACCESS_COARSE_LOCATION),
            locationEnabled = locationEnabled(context),
            hasFix = hasFix,
        )

    /** How long ago [l] was taken (by the boot clock, which the car can't get wrong; else by the wall clock). */
    fun ageMs(l: Location): Long? {
        val n = l.elapsedRealtimeNanos
        if (n > 0) return (SystemClock.elapsedRealtimeNanos() - n) / 1_000_000L
        return if (l.time > 0) System.currentTimeMillis() - l.time else null
    }

    /** The most recently taken of [all] ([freshestOf]), or null when none is there. */
    fun freshest(vararg all: Location?): Location? = all.filterNotNull().let { l ->
        freshestOf(l.map(::ageMs), l.map { it.provider == LocationManager.GPS_PROVIDER })?.let(l::get)
    }

    /** What the gps, network and passive providers each know last. */
    @android.annotation.SuppressLint("MissingPermission")
    fun allLastKnown(context: Context): List<Location> {
        if (!hasPermission(context)) return emptyList()
        val lm = context.applicationContext.getSystemService(LocationManager::class.java) ?: return emptyList()
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
    }

    /** The best of them ([pickLastKnown]), or null. */
    fun lastKnown(context: Context, maxAgeMs: Long = LAST_KNOWN_MAX_AGE_MS): Location? {
        val found = allLastKnown(context)
        val cands = found.map { LastKnown(it.provider ?: "", ageMs(it), if (it.hasAccuracy()) it.accuracy else null) }
        val best = pickLastKnown(cands, maxAgeMs) ?: return null
        return found[cands.indexOf(best)]
    }

    /** A clear line in the logs when Android refused location updates (instead of no position, silently). */
    private val loggedAt = HashMap<String, Long>()

    fun logRefused(where: String, e: Throwable) {
        val now = SystemClock.elapsedRealtime()
        synchronized(loggedAt) {
            val prev = loggedAt[where]
            if (prev != null && now - prev < 60_000L) return      // once a minute per place: the screens retry often
            loggedAt[where] = now
        }
        val line = "location: $where refused (${e.javaClass.simpleName}: ${e.message?.take(120)}); no location permission?"
        runCatching { android.util.Log.w("GpsStatus", line) }
        runCatching { org.oceanlive.nova.icc.DriveLog.add(line) }
    }
}

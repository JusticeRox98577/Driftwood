package org.oceanlive.nova.car

import android.content.Context
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.charge.Chargers
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.GpsStatus
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavPlaces

/**
 * The place the nearest utilities are looked up for (UtilityAreas.kt): the saved Home, since a plan is for charging there, else where the car
 * is. Only handed to that list: not kept, not logged, not sent.
 */
object UtilityPlace {
    /** At once, without asking for anything: null without a saved Home and without location access or a position of the last day. */
    fun known(context: Context): LatLon? = runCatching { NavPlaces.named(NavPlaces.favourites(context), NavPlaces.HOME, null)?.place?.let { LatLon(it.lat, it.lon) } }.getOrNull()
        ?: last(context, DAY_MS)

    /** After a press, with location access: a position of the last hour, else one look for a new one. */
    suspend fun look(context: Context): LatLon? = last(context, HOUR_MS)
        ?: context.applicationContext.getSystemService(LocationManager::class.java)?.let { lm -> withTimeoutOrNull(LOOK_MS) { Chargers.singleFix(lm) }?.let(::of) }

    private fun last(context: Context, maxAgeMs: Long): LatLon? = if (!GpsStatus.hasPermission(context)) null else
        GpsStatus.freshest(LiveMap.location.value, GpsStatus.lastKnown(context, maxAgeMs))?.takeIf { (GpsStatus.ageMs(it) ?: -1L) in 0..maxAgeMs }?.let(::of)
    private fun of(l: Location) = LatLon(l.latitude, l.longitude)

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS
    private const val LOOK_MS = 10_000L
}

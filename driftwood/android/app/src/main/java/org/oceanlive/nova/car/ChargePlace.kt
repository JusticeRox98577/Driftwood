package org.oceanlive.nova.car

import android.content.Context
import android.location.Location
import org.oceanlive.nova.charge.Geo
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.GpsStatus
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavLocation
import org.oceanlive.nova.nav.NavPlaces

/**
 * Whether a charge is at home: the car stands at the map's own "Home" (nav/NavPlaces.kt), the one "take me home" leads to. Only the answer
 * is kept with the charge, never where the car was.
 */
internal object ChargePlace {
    /** So near is at home: a driveway, or the street before it. */
    const val NEAR_M = 150.0
    /** A position further off than this says nothing. */
    const val VAGUE_M = 250f
    /** The car doesn't move while it charges, so where it was parked hours ago still holds (a garage has no GPS). GPS may be lost so long before the car stands: the last of the way into a garage. */
    const val LOST_MS = 3 * 60_000L
    /** Older than this it is from another day, and maybe from before a move nobody recorded. */
    const val OLDEST_MS = 24 * 3600_000L
    /** Without a drive on record a position has to be this new. */
    const val NEW_MS = 10 * 60_000L

    /** Pure: whether a position taken at [taken] says where the car stands at [now], when its last drive ended at [parked] (null: not known). */
    fun tells(taken: Long, parked: Long?, now: Long): Boolean = if (parked == null) now - taken <= NEW_MS else taken >= parked - LOST_MS

    /** Pure: [here] against [home]; null: one of them isn't known well enough. */
    fun atHome(home: LatLon?, here: LatLon?, accuracyM: Float?): Boolean? {
        if (home == null || here == null || (accuracyM ?: 0f) > VAGUE_M) return null
        return Geo.distanceKm(home, here) * 1000 <= NEAR_M + (accuracyM ?: 0f)
    }

    /** The saved Home; off the main thread. */
    fun home(c: Context) = NavPlaces.named(NavPlaces.favourites(c), NavPlaces.HOME, null)?.place

    /** [parked]: when the last drive ended. */
    fun look(c: Context, parked: Long?): Boolean? = runCatching {
        val home = home(c) ?: return null
        val now = System.currentTimeMillis()
        // of those that say where the car stands the newest: a newer one that is too vague takes nothing from a good one
        fun good(l: Location?) = l?.takeIf { (if (it.hasAccuracy()) it.accuracy else 0f) <= VAGUE_M && GpsStatus.ageMs(it)?.let { age -> age <= OLDEST_MS && tells(now - age, parked, now) } == true }
        val at = GpsStatus.freshest(good(NavLocation.last), good(LiveMap.location.value), *GpsStatus.allLastKnown(c).map(::good).toTypedArray()) ?: return null
        atHome(LatLon(home.lat, home.lon), LatLon(at.latitude, at.longitude), if (at.hasAccuracy()) at.accuracy else null)
    }.getOrNull()
}

/** Sees the plug go in: from not charging, for a while, to charging. What the car did before the first look says nothing. */
internal class PlugWatch {
    private var idleSince: Long? = null
    /** [charging] null: not read. Whether a charge began just now, at [now]. */
    fun see(charging: Boolean?, now: Long): Boolean {
        if (charging == null) return false
        if (!charging) { if (idleSince == null) idleSince = now; return false }
        val since = idleSince ?: return false
        idleSince = null
        return now - since >= IDLE_MS
    }
    /** The cable is known to be out at [now]: what charges next is a new plug, however soon. */
    fun out(now: Long) { idleSince = minOf(idleSince ?: now, now - IDLE_MS) }
    companion object { /** A charger that only pauses for a moment begins nothing new. */ const val IDLE_MS = 3_000L }
}

/**
 * What the energy in the battery cost, taken over the charges that put it there: home, public and fast together, with what was lost on
 * the way. [home], [public], [fast]: each one's share of the energy, where it is known.
 */
internal data class DrivingPrice(val rate: Double, val charges: Int, val home: Double, val public: Double, val fast: Double) {
    companion object {
        private const val BEFORE_MS = 30 * 86_400_000L
        private const val LEAST_KWH = 5.0

        /**
         * Pure: for driving from [from] to [until]: the priced charges since a month before it began. Too little in them, the latest ones before.
         * Never what was charged afterwards. Null: none has a price, so the standard rate has to do.
         */
        fun of(charges: List<ChargeSession>, from: Long, until: Long = from): DrivingPrice? {
            return ofPriced(priced(charges), from, until)
        }
        /** Those that say what energy cost, newest first. */
        fun priced(charges: List<ChargeSession>) = charges.filter { it.cost != null && it.addedKwh > 0 }.sortedByDescending { it.start }
        /** As [of], with [priced] made once for many drives: only the charges round the drive are looked at. */
        fun ofPriced(priced: List<ChargeSession>, from: Long, until: Long = from): DrivingPrice? {
            // the first that began by then (one that ended by then did too)
            var a = 0; var b = priced.size
            while (a < b) { val m = (a + b) / 2; if (priced[m].start > until) a = m + 1 else b = m }
            val near = ArrayList<ChargeSession>(); val before = ArrayList<ChargeSession>()
            for (i in a until priced.size) {
                val c = priced[i]
                if (c.end > until) continue
                if (c.start >= from - BEFORE_MS) near += c else if (near.size + before.size < 5) before += c else break
            }
            val used = if (near.sumOf { it.addedKwh } >= LEAST_KWH) near else near + before
            val kwh = used.sumOf { it.addedKwh }
            if (kwh <= 0) return null
            fun share(s: ChargeSource) = used.filter { it.source() == s }.sumOf { it.addedKwh } / kwh
            return DrivingPrice(used.sumOf { it.cost!! } / kwh, used.size, share(ChargeSource.Home), share(ChargeSource.Public), share(ChargeSource.Fast))
        }
    }
}

/**
 * Pure: what each of [drives] cost a kWh: what the charges before it did, else [standard]. By the drive's start.
 */
internal fun drivingRates(drives: List<Trip>, charges: List<ChargeSession>, standard: Double?): Map<Long, Double> = buildMap {
    val priced = DrivingPrice.priced(charges)
    for (t in drives) (DrivingPrice.ofPriced(priced, t.start)?.rate ?: standard)?.let { put(t.start, it) }
}

/** What kind of charge it was, as far as it is known: by where the car stood, else by the rate it was given. */
internal fun ChargeSession.source(): ChargeSource? = when {
    dc -> ChargeSource.Fast
    detail.home != null && hasInput -> if (detail.home) ChargeSource.Home else ChargeSource.Public
    else -> ChargeSource.entries.find { it.name == detail.source }
}

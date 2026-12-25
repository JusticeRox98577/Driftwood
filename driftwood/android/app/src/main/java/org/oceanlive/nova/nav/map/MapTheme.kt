package org.oceanlive.nova.nav.map

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin

/**
 * Day or night map: the light style by day, the dark one at night. Auto follows the sun at the car's position
 * ([Sun], pure), or at a position guessed from the time zone when there's no position yet; the owner can pin Day or
 * Night in Settings, Map. The open map checks once a minute and when the setting changes ([NavMap]).
 */
object MapTheme {
    enum class Mode(val label: String) { AUTO("Auto"), DAY("Day"), NIGHT("Night") }

    private const val PREFS = "nav_map_theme"
    private const val KEY = "mode"
    private val _mode = MutableStateFlow(Mode.AUTO)
    /** The setting; read from disk once ([load]). */
    val mode: StateFlow<Mode> = _mode
    @Volatile private var loaded = false

    fun load(c: Context): Mode {
        if (!loaded) {
            val s = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            _mode.value = Mode.entries.firstOrNull { it.name == s } ?: Mode.AUTO
            loaded = true
        }
        return _mode.value
    }

    /** Reads the saved choice again (a driver profile was just put in place, profile/Profiles.kt). */
    fun reload(c: Context): Mode {
        loaded = false
        return load(c)
    }

    fun set(c: Context, m: Mode) {
        loaded = true
        _mode.value = m
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, m.name).apply()
    }

    /**
     * Pure: whether the map should be the night one. [lat]/[lon] null: no position yet, so the sun at a position
     * guessed from the time zone ([guessPosition]) decides. (It used to be the clock, night 19:00 to 07:00: a map
     * opened before the first fix on a December evening, 17:47 in Pullman with the sun down since 16:00, came up in
     * the day style.)
     */
    fun night(mode: Mode, lat: Double?, lon: Double?, nowMs: Long, tz: TimeZone = TimeZone.getDefault()): Boolean = when (mode) {
        Mode.DAY -> false
        Mode.NIGHT -> true
        Mode.AUTO -> (if (lat != null && lon != null) Sun.isNight(lat, lon, nowMs) else null)
            ?: guessPosition(tz).let { (la, lo) -> Sun.isNight(la, lo, nowMs) }
            ?: nightByHour(Calendar.getInstance(tz).apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY))
    }

    /**
     * Pure: a rough position from a time zone, for the sun when there is no fix yet: the longitude its standard offset
     * stands for (15 degrees an hour), latitude 40 north, or 35 south for a southern-hemisphere zone. Sunset is then
     * within about half an hour of the car's at mid latitudes, far better than a fixed 19:00.
     */
    fun guessPosition(tz: TimeZone): Pair<Double, Double> {
        val lon = (tz.rawOffset / 3_600_000.0 * 15.0).coerceIn(-180.0, 180.0)
        val south = SOUTH.any { tz.id.startsWith(it) }
        return (if (south) -35.0 else 40.0) to lon
    }
    private val SOUTH = listOf("Australia/", "Antarctica/", "Pacific/Auckland", "Pacific/Chatham", "NZ", "America/Argentina/",
        "America/Buenos_Aires", "America/Sao_Paulo", "America/Santiago", "America/Montevideo", "America/Asuncion", "America/La_Paz",
        "America/Lima", "Africa/Johannesburg", "Africa/Maputo", "Africa/Harare", "Africa/Windhoek", "Indian/Mauritius", "Brazil/", "Chile/")

    /** Pure: the last resort (a time zone the sun can't use). */
    fun nightByHour(hour: Int): Boolean = hour < DAY_FROM_HOUR || hour >= NIGHT_FROM_HOUR

    /**
     * Now, at the last known position (Navigate's GPS, else the Navigate card's, else the one remembered from an
     * earlier drive), so a map opened before the first fix doesn't start on the clock's guess and then switch.
     * The time is the satellites' when there is a fix ([clockMs]): a head unit whose wall clock is off by hours (its
     * clock set to local time with the zone left at UTC, or a zone that isn't the car's) would otherwise put the sun
     * in the wrong place and show the day map at night. Each change of the answer is logged (tag NavMap) with what
     * decided it, but never the position: a log can end up in a public bug report.
     */
    fun nightNow(c: Context): Boolean {
        val loc = org.oceanlive.nova.nav.NavLocation.last ?: org.oceanlive.nova.nav.LiveMap.location.value
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var lat = loc?.latitude; var lon = loc?.longitude
        var source = "fix"
        if (lat != null && lon != null) {
            // remembered to about 50 km: plenty for sunrise/sunset, and rarely written
            val rl = round(lat * 2) / 2; val ro = round(lon * 2) / 2
            if (p.getFloat(KEY_LAT, Float.NaN).toDouble() != rl || p.getFloat(KEY_LON, Float.NaN).toDouble() != ro)
                p.edit().putFloat(KEY_LAT, rl.toFloat()).putFloat(KEY_LON, ro.toFloat()).apply()
        } else {
            lat = p.getFloat(KEY_LAT, Float.NaN).toDouble().takeIf { !it.isNaN() }
            lon = p.getFloat(KEY_LON, Float.NaN).toDouble().takeIf { !it.isNaN() }
            source = if (lat != null) "remembered" else "clock"
        }
        val wall = System.currentTimeMillis()
        val now = if (loc == null) wall else clockMs(wall, loc.time, loc.elapsedRealtimeNanos / 1_000_000L, android.os.SystemClock.elapsedRealtime())
        val mode = load(c)
        val night = night(mode, lat, lon, now)
        if (night != lastAnswer) {
            lastAnswer = night
            runCatching {
                android.util.Log.i("NavMap", "map theme ${if (night) "night" else "day"}: mode=$mode position=$source " +
                    "time=${java.time.Instant.ofEpochMilli(now)} wall=${java.time.Instant.ofEpochMilli(wall)} tz=${TimeZone.getDefault().id}")
            }
        }
        return night
    }
    @Volatile private var lastAnswer: Boolean? = null

    /** Whether the sun is down at the car now, whatever Day or Night the map is pinned to; at the last known place, else by the time zone. */
    fun darkOutside(c: Context): Boolean {
        val loc = org.oceanlive.nova.nav.NavLocation.last ?: org.oceanlive.nova.nav.LiveMap.location.value
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun kept(key: String) = p.getFloat(key, Float.NaN).toDouble().takeIf { !it.isNaN() }
        val wall = System.currentTimeMillis()
        val now = if (loc == null) wall else clockMs(wall, loc.time, loc.elapsedRealtimeNanos / 1_000_000L, android.os.SystemClock.elapsedRealtime())
        return night(Mode.AUTO, loc?.latitude ?: kept(KEY_LAT), loc?.longitude ?: kept(KEY_LON), now)
    }

    /**
     * Pure: the time to judge the sun by. [fixTimeMs]: the fix's UTC time (from the satellites for a GPS fix),
     * [fixElapsedMs]: when it was made on the elapsed-realtime clock, [elapsedNowMs]: that clock now. When the fix's
     * time moved on by the time since the fix disagrees with the wall clock by more than [CLOCK_SLACK_MS] (a wall clock
     * hours off), the fix's is used; a fix with no usable time, or one older than [FIX_MAX_AGE_MS], keeps the wall clock.
     */
    fun clockMs(wallMs: Long, fixTimeMs: Long, fixElapsedMs: Long, elapsedNowMs: Long): Long {
        if (fixTimeMs < MIN_PLAUSIBLE_MS || fixElapsedMs <= 0L) return wallMs
        val age = elapsedNowMs - fixElapsedMs
        if (age !in 0..FIX_MAX_AGE_MS) return wallMs
        val gnss = fixTimeMs + age
        return if (kotlin.math.abs(gnss - wallMs) > CLOCK_SLACK_MS) gnss else wallMs
    }
    const val CLOCK_SLACK_MS = 2 * 60_000L
    const val FIX_MAX_AGE_MS = 12 * 3_600_000L
    /** 2020-01-01: a fix time before this is a receiver that hasn't got the time yet. */
    private const val MIN_PLAUSIBLE_MS = 1_577_836_800_000L

    private const val KEY_LAT = "last_lat"
    private const val KEY_LON = "last_lon"

    const val DAY_FROM_HOUR = 7
    const val NIGHT_FROM_HOUR = 19

    /**
     * Sunrise and sunset (pure; the usual solar-position approximation, a minute or two off at mid latitudes): the
     * sun's centre 0.833 deg below the horizon (refraction and the disc's radius), for the solar day nearest [nowMs].
     */
    object Sun {
        data class Times(val riseMs: Long, val setMs: Long)

        private const val J2000 = 2451545.0
        private const val UNIX_EPOCH_JD = 2440587.5
        private const val DAY_MS = 86_400_000.0
        private fun rad(d: Double) = d * PI / 180.0
        private fun deg(r: Double) = r * 180.0 / PI

        /** Null in polar day or polar night (the sun doesn't cross the horizon that day): see [isNight]. */
        fun times(lat: Double, lon: Double, nowMs: Long): Times? = solve(lat, lon, nowMs).let { it as? Result.Crosses }?.t

        /** Whether the sun is down at [lat]/[lon] (east positive) at [nowMs]; null for an impossible position. */
        fun isNight(lat: Double, lon: Double, nowMs: Long): Boolean? {
            if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return when (val r = solve(lat, lon, nowMs)) {
                Result.AlwaysUp -> false
                Result.AlwaysDown -> true
                is Result.Crosses -> nowMs < r.t.riseMs || nowMs > r.t.setMs
            }
        }

        private sealed class Result {
            object AlwaysUp : Result()
            object AlwaysDown : Result()
            data class Crosses(val t: Times) : Result()
        }

        private fun solve(lat: Double, lon: Double, nowMs: Long): Result {
            val jd = nowMs / DAY_MS + UNIX_EPOCH_JD
            // the solar day whose local noon is nearest now (lon east positive: noon is at 12:00 UTC - lon/15 h)
            val n = round(jd - J2000 + lon / 360.0)
            val jStar = n - lon / 360.0
            val m = (357.5291 + 0.98560028 * jStar).mod(360.0)
            val mr = rad(m)
            val c = 1.9148 * sin(mr) + 0.02 * sin(2 * mr) + 0.0003 * sin(3 * mr)
            val lambda = rad((m + c + 180.0 + 102.9372).mod(360.0))
            val transit = J2000 + jStar + 0.0053 * sin(mr) - 0.0069 * sin(2 * lambda)
            val decl = asin(sin(lambda) * sin(rad(23.4397)))
            val cosW = (sin(rad(-0.833)) - sin(rad(lat)) * sin(decl)) / (cos(rad(lat)) * cos(decl))
            if (cosW < -1.0) return Result.AlwaysUp
            if (cosW > 1.0) return Result.AlwaysDown
            val w = deg(acos(cosW)) / 360.0
            fun ms(j: Double) = floor((j - UNIX_EPOCH_JD) * DAY_MS).toLong()
            return Result.Crosses(Times(ms(transit - w), ms(transit + w)))
        }
    }
}

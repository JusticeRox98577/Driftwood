package org.oceanlive.nova.nav

import androidx.compose.ui.graphics.toArgb
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ColorMatrixColorFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

/**
 * The live map behind the Navigate card: OpenStreetMap through osmdroid (tiles, caching), recoloured dark to
 * match Nova, centred on the car's GPS position. Not for navigation (that's the nav app); it shows where you are.
 */
object LiveMap {
    private val _location = MutableStateFlow<Location?>(null)
    val location: StateFlow<Location?> = _location.asStateFlow()
    private var listening = false
    private var listener: LocationListener? = null
    /** Who needs every fix, counted: "home" (Driftwood's own screen), "overlay" (Driftwood over the car's driving lock,
     *  which stops that screen: icc/DriveOverlay.kt) "abrp" (live data being sent)
     *  and "trip" (a trip's route being recorded: car/TripRoutes.kt). */
    private val holders = HashMap<String, Int>()
    /** Asked for by a screen or navigation (then it stays on), not only by a trip's route ([startTrip]). */
    private var wanted = false

    /** Updates while a trip's route is recorded (car/TripRoutes.kt). */
    @Synchronized
    fun startTrip(context: Context) {
        hold(context, "trip", true)
        listen(context)
    }

    /** The trip is over: updates stop again if they were only on for it. */
    @Synchronized
    fun endTrip(context: Context) {
        if (!wanted && listening) {
            stopListening(context)
            _location.value = null
        }
        hold(context, "trip", false)
    }

    /**
     * Starts GPS updates (Driftwood has location permission on the ICC when the car's ADB granted it). Location
     * switched off stays off: only the owner turns it on (Navigate's "Turn on location", [enableGpsOverAdb]), and the
     * updates then come by themselves. When Android refuses them (no permission yet), the next call tries again.
     *
     * Every 2 s while someone needs them ([hold]), else every 30 s: enough for the readers that look once (chargers
     * nearby, the copilot, the map's day and night), and the GPS can rest in between.
     */
    @Synchronized
    fun start(context: Context) {
        wanted = true
        listen(context)
    }

    private fun stopListening(context: Context) {
        listener?.let { l -> runCatching { context.applicationContext.getSystemService(LocationManager::class.java)?.removeUpdates(l) } }
        listening = false
    }

    @SuppressLint("MissingPermission")
    private fun listen(context: Context) {
        if (listening) return
        val app = context.applicationContext
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        val listener = this.listener ?: object : LocationListener {
            override fun onLocationChanged(l: Location) { _location.value = l }
            @Deprecated("") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }.also { this.listener = it }
        var any = false
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                // only a recent one (an older one may be from before a reboot, somewhere else)
                lm.getLastKnownLocation(p)?.let { l ->
                    val age = GpsStatus.ageMs(l)
                    if (_location.value == null && age != null && age in 0..GpsStatus.LAST_KNOWN_MAX_AGE_MS) _location.value = l
                }
                if (holders.isEmpty()) lm.requestLocationUpdates(p, 30_000L, 0f, listener, Looper.getMainLooper())
                else lm.requestLocationUpdates(p, 2000L, 5f, listener, Looper.getMainLooper())
                any = true
            } catch (e: SecurityException) { GpsStatus.logRefused("LiveMap $p", e) }
            catch (e: Exception) { /* no such provider on this device */ }
        }
        if (_location.value == null) GpsStatus.lastKnown(app)?.let { _location.value = it }
        listening = any
    }

    /** [who] needs every fix ([on]) or no longer does. Changes the rate of running updates only; never starts them. */
    @Synchronized
    fun hold(context: Context, who: String, on: Boolean) {
        val before = holders.isEmpty()
        val n = (holders[who] ?: 0) + (if (on) 1 else -1)
        if (n > 0) holders[who] = n else holders.remove(who)
        if (listening && holders.isEmpty() != before) { stopListening(context); listen(context) }
    }

    /** Registers again (after location access was granted or location switched on). */
    @Synchronized
    fun refresh(context: Context) {
        stopListening(context)
        start(context)
    }

    /**
     * Switches the head unit's GPS on, for every app, through the car's ADB: only when the owner asked for it
     * (Navigate's "Turn on location"). Blocking: off the main thread. True when it's on now.
     * Only on a head unit whose ADB answers; elsewhere false straight away.
     */
    fun enableGpsOverAdb(context: Context): Boolean {
        if (!runCatching { org.oceanlive.nova.Platform.isIcc(context.applicationContext) }.getOrDefault(false)) return false
        // a short probe first: on a head unit whose ADB doesn't answer, give up in about 1.5 s (not 2 x 15 s)
        if (!org.oceanlive.nova.icc.LocalAdb.answersNow()) return false
        return runCatching { org.oceanlive.nova.icc.LocalAdb.exec("settings put secure location_providers_allowed +gps", 15_000); true }.getOrDefault(false)
    }

    /**
     * A dark version of the OpenStreetMap colours for the current look: brightness inverted and mostly grey, so
     * white land goes near black and dark lines light up toward the look's map tint (Ocean: its navy blue).
     */
    private fun dark(p: org.oceanlive.nova.ui.NovaPalette): ColorMatrixColorFilter {
        val t = p.mapTint
        fun row(s: Float) = floatArrayOf(-.3f * s, -.59f * s, -.11f * s, 0f, 255f * s)
        return ColorMatrixColorFilter(row(t.red) + row(t.green) + row(t.blue) + floatArrayOf(0f, 0f, 0f, 1f, 0f))
    }

    /** A map view for the card: no gestures (a tap opens the nav app), zoom 16, the car's position marker. */
    fun view(context: Context): MapView {
        Configuration.getInstance().apply {
            userAgentValue = "OceanLiveNova/${context.packageName}"
            osmdroidBasePath = context.cacheDir
            osmdroidTileCache = java.io.File(context.cacheDir, "tiles")
        }
        return MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(false)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            isClickable = false
            restyle(this, org.oceanlive.nova.ui.Themes.current.palette)
            controller.setZoom(16.0)
            setOnTouchListener { _, _ -> false }
        }
    }

    /** The tile colours and the marker in the look [p] (again only when the look changed). */
    private fun restyle(map: MapView, p: org.oceanlive.nova.ui.NovaPalette) {
        if (map.tag === p) return   // the view's tag holds the look it's drawn in
        map.tag = p
        // a light look (Driftwood by day) shows OpenStreetMap's own light colours; the dark looks their dark version
        map.overlayManager.tilesOverlay.setColorFilter(if (p.light) null else dark(p))
        (map.overlays.firstOrNull { it is Marker } as? Marker)?.icon = mark(map, p)
    }

    /** The car's mark in the current look: the Stock look's arrow, every other look's dot. */
    private fun mark(map: MapView, p: org.oceanlive.nova.ui.NovaPalette): android.graphics.drawable.Drawable =
        if (org.oceanlive.nova.ui.Themes.current.stock) org.oceanlive.nova.ui.StockArrow(map.resources.displayMetrics.density) else dot(p)

    /** The car's position: an accent dot with a ring in the text colour (a different hue from the accent in every look). */
    private fun dot(p: org.oceanlive.nova.ui.NovaPalette) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(p.accent.toArgb()); setStroke(6, p.ink.toArgb()); setSize(36, 36)
    }

    /**
     * Moves the map and the marker to [l]. Reads the current look, so called from a Compose AndroidView's update,
     * a change of look in Settings recolours the tiles and the marker straight away.
     */
    fun show(map: MapView, l: Location) {
        val look = org.oceanlive.nova.ui.Themes.current.palette
        val p = GeoPoint(l.latitude, l.longitude)
        val marker = (map.overlays.firstOrNull { it is Marker } as? Marker) ?: Marker(map).also {
            it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            it.icon = mark(map, look)
            it.setInfoWindow(null)
            map.overlays.add(it)
        }
        restyle(map, look)
        marker.position = p
        // only the arrow turns; standing still a position has no bearing, and it keeps the last one (osmdroid counts the other way round)
        if (!org.oceanlive.nova.ui.Themes.current.stock) marker.rotation = 0f else if (l.hasBearing()) marker.rotation = -l.bearing
        map.controller.setCenter(p)
        map.invalidate()
    }
}

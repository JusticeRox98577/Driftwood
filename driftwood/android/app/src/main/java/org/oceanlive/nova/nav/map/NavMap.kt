package org.oceanlive.nova.nav.map

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.tile.TileOperation
import org.oceanlive.nova.nav.NavApi
import org.oceanlive.nova.nav.guide.NavRoute
import java.io.File
import kotlin.math.roundToInt

/**
 * Whether to try the vector map at all, and what happened last time. MapLibre needs OpenGL ES 3.0; a native crash
 * can't be caught, so a flag (with Nova's process id) is written before MapLibre's own code runs (making the map, then
 * loading a style) and cleared once it has drawn (or closed normally). It isn't there while a style downloads, which can
 * take a while and can't crash. If a different Nova process finds it, the last one died in between. Once may be the car
 * switched off at that moment; twice in a row is the map, and the Navigate screen uses the no-map guidance view and
 * offers "Try the map again". The map is tried again by itself a day later (then one more death turns it off again).
 * The same process finding its own flag is just the other copy of the screen (main screen and driving overlay)
 * still loading, not a crash.
 */
object NavMapGate {
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("nav_map", Context.MODE_PRIVATE)

    fun glesOk(c: Context): Boolean = runCatching {
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
    }.getOrDefault(false)

    enum class Verdict { OK, NO_GL, CRASHED, UNFINISHED, NEW_CRASH }

    /**
     * Pure. [crashedAt]: when a crash was recorded (0: never); [attemptPid]: the process that started the map and
     * hasn't seen it draw yet (0: none); [unfinishedBefore]: how many starts in a row before that one also ended early.
     */
    fun verdict(gles: Boolean, crashedAt: Long, attemptPid: Int, myPid: Int, now: Long, unfinishedBefore: Int = 1): Verdict = when {
        !gles -> Verdict.NO_GL
        crashedAt > 0 && now - crashedAt in 0 until RETRY_AFTER_MS -> Verdict.CRASHED
        attemptPid != 0 && attemptPid != myPid -> if (unfinishedBefore > 0) Verdict.NEW_CRASH else Verdict.UNFINISHED
        else -> Verdict.OK
    }

    /** Null when the map may start, else why not (for the fallback view). */
    fun blocked(c: Context): String? {
        val prefs = p(c)
        val now = System.currentTimeMillis()
        return when (verdict(glesOk(c), prefs.getLong("crashedAt", 0L), prefs.getInt("attemptPid", 0), android.os.Process.myPid(), now, prefs.getInt("unfinished", 0))) {
            Verdict.NO_GL -> "This screen's graphics can't draw the map (needs OpenGL ES 3.0)."
            Verdict.CRASHED -> CRASH_TEXT
            Verdict.NEW_CRASH -> { prefs.edit().putLong("crashedAt", now).remove("attemptPid").apply(); CRASH_TEXT }
            Verdict.UNFINISHED -> { prefs.edit().putInt("unfinished", 1).remove("attemptPid").apply(); null }
            Verdict.OK -> null
        }
    }

    /** Written at once (commit): it has to be on disk before a native crash could happen. */
    fun begin(c: Context) { p(c).edit().putInt("attemptPid", android.os.Process.myPid()).commit() }
    /** [begin] off the calling thread, for a screen that must not wait for the disk. Cancelled meanwhile: the note goes again. */
    suspend fun beginAside(c: Context) {
        try { withContext(NonCancellable + Dispatchers.IO) { begin(c) } } finally { if (!currentCoroutineContext().isActive) closed(c) }
        currentCoroutineContext().ensureActive()
    }
    fun drew(c: Context) { p(c).edit().remove("attemptPid").remove("unfinished").apply() }
    /** Closed normally, or nothing of MapLibre's runs for now (the style is downloading). */
    fun closed(c: Context) { p(c).edit().remove("attemptPid").apply() }
    /** "Try the map again" (an unfinished start before stays counted until the map has drawn). */
    fun reset(c: Context) { p(c).edit().remove("crashedAt").remove("attemptPid").apply() }

    private const val CRASH_TEXT = "The map stopped Driftwood last time, so it's off."
    const val RETRY_AFTER_MS = 24 * 3_600_000L
}

/**
 * The one MapLibre map of the Navigate screen: made when the screen opens, destroyed when it closes (nothing of
 * MapLibre loads before that). 30 fps at most, flat (no tilt, no 3D buildings), the trimmed dark style, the route as
 * one line (simplified to ~5 m) and the car as an arrow that glides linearly between GPS fixes, with the camera.
 * The style is Ocean Live's own (our tiles) when it works, else OpenFreeMap's: [MapStyleChoice] decides, and a style
 * MapLibre can't load or tiles that keep failing (while the internet works) switch this map to OpenFreeMap once.
 * Light by day and dark at night ([MapTheme]: the sun at the car's position, or the owner's setting); the open map
 * switches when the sun sets or rises or the setting changes. Whatever style loads is painted in the Nova look
 * ([StyleRecolor] with [MapPalette] from the look's colour [tokens], once per style load), in the theme asked for,
 * so a day copy used at night still shows as night. The route is the look's accent on a casing that contrasts with
 * the map (white at night, dark by day), above every road, bridge and tunnel and below the labels
 * ([StyleRecolor.routeBelow]); the car arrow is the accent too.
 */
class NavMap(private val context: Context, private val onFailed: (String) -> Unit, private val onUserGesture: () -> Unit, private var tokens: MapPalette.Tokens,
    /**
     * On the driver display: the pixels in one of its units. Everything on the map is as big as the glass needs it ([GLASS]), not
     * as Android guesses from a display it knows nothing about; in quieter colours ([MapPalette.calm]) and with less on it
     * ([StyleTrim.forDriver]). Null: the Navigate screen.
     */
    private val glass: Float? = null,
    /** [NavMapGate.beginAside] has run for this map. */ noted: Boolean = false) {
    val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var drawnRev = -1
    /** The route on screen (a trip ended or failed keeps its rev but sets the route to null: compared too). */
    private var drawnRoute: NavRoute? = null
    /** The car arrow glides from the last fix to the new one over [EASE_MS], in step with the camera. */
    private var puckAnim: android.animation.ValueAnimator? = null
    private var puckLat = Double.NaN
    private var puckLon = Double.NaN
    private var puckBearing = 0.0
    private var drewOnce = false
    private var styleJob: Job? = null
    /** Which style is loading or on screen; null before the first one. */
    private var styleKind: MapStyleChoice.Kind? = null
    private val tileHealth = MapStyleChoice.TileHealth()
    /** This map already switched to OpenFreeMap once (never again, so two broken styles can't loop). */
    private var switched = false
    /** The theme asked for by the style loading or on screen (null before the first): a change reloads the style. */
    private var wantNight: Boolean? = null
    /** The last [overview] asked for before the map was there: done as soon as it is. */
    private var pendingView: (() -> Unit)? = null
    /** The last [showCar], done again on each new style: arrow and camera (a parked car may get no other fix for a long time). */
    private var lastCar: (() -> Unit)? = null
    /** On the driver display ([forDriver]): what covers the map at its two sides, px, and how often it draws. Null: the Navigate screen. */
    private var driver: Driver? = null
    private data class Driver(val left: Double, val right: Double, val low: Double, val fps: Int)

    private fun palette(night: Boolean) = if (glass != null) MapPalette.forDriver(tokens, night) else MapPalette.from(tokens, night)

    init {
        if (!noted) NavMapGate.begin(context)
        MapLibre.getInstance(context.applicationContext)
        val opts = MapLibreMapOptions.createFromAttributes(context)
            .compassEnabled(false).logoEnabled(false).attributionEnabled(false)
            .textureMode(false)
            .foregroundLoadColor(palette(MapTheme.nightNow(context)).background)
        glass?.let { opts.pixelRatio(pixelRatio(it)) }
        // where the car is, not the middle of the ocean, until the first camera move
        org.oceanlive.nova.nav.LiveMap.location.value?.let {
            opts.camera(CameraPosition.Builder().target(LatLng(it.latitude, it.longitude)).zoom(AREA_ZOOM).build())
        }
        view = MapView(context, opts)
        view.onCreate(null)
        view.setMaximumFps(MAX_FPS)
        view.addOnDidFailLoadingMapListener { msg ->
            // only with working internet: offline, OpenFreeMap couldn't load either
            if (!(styleKind == MapStyleChoice.Kind.OCEAN_LIVE && online() && fallBack())) onFailed("The map didn't load: $msg")
        }
        // our own tiles failing again and again (server down, archive missing): OpenFreeMap instead, once. Errors
        // while the device has no working internet (a dead spot, a tunnel) don't count.
        view.addOnTileActionListener { op, _, _, _, _, _, sourceId ->
            if (styleKind != MapStyleChoice.Kind.OCEAN_LIVE || sourceId == ROUTE_SRC || sourceId == CAR_SRC) return@addOnTileActionListener
            when (op) {
                TileOperation.Error -> if (online() && tileHealth.onError()) view.post { fallBack() }
                TileOperation.EndParse, TileOperation.LoadFromCache -> tileHealth.onLoaded()
                else -> {}
            }
        }
        view.addOnDidFinishRenderingFrameListener(object : MapView.OnDidFinishRenderingFrameListener {
            override fun onDidFinishRenderingFrame(fully: Boolean, encodingMs: Double, renderingMs: Double) {
                if (!drewOnce && style != null) {
                    drewOnce = true; NavMapGate.drew(context)
                    view.post { view.removeOnDidFinishRenderingFrameListener(this) }   // only the first frame matters
                }
            }
        })
        view.getMapAsync { m ->
            map = m
            NavMapGate.closed(context)   // the map is made; the style may take a while to download
            m.uiSettings.apply {
                isCompassEnabled = false; isLogoEnabled = false; isAttributionEnabled = false
                isTiltGesturesEnabled = false; isRotateGesturesEnabled = false
            }
            m.setPrefetchZoomDelta(0)   // no extra tiles fetched around the view: less memory and data
            m.setMinZoomPreference(3.0); m.setMaxZoomPreference(18.0)
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onUserGesture()
            }
            pendingView?.invoke(); pendingView = null
            if (driver != null) m.uiSettings.setAllGesturesEnabled(false)
            loadStyle(m)
            watchTheme()
        }
    }

    private fun loadStyle(m: MapLibreMap) {
        styleJob?.cancel()
        styleJob = scope.launch {
            val night = withContext(Dispatchers.IO) { MapTheme.nightNow(context) }
            wantNight = night
            val got = try { styleSoon(night) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }   // closed or restyled meanwhile: not a failure
                catch (e: Exception) { null }
            if (got == null) { onFailed(NO_STYLE); return@launch }
            // painted in the Nova look for the theme asked for (also when only the other theme's copy could be had)
            val palette = palette(night)
            val painted = withContext(Dispatchers.Default) {
                val json = if (glass == null) got.json else runCatching { StyleTrim.forDriver(got.json, NAME.toDouble()) }.getOrDefault(got.json)
                runCatching { StyleRecolor.recolor(json, palette) }.getOrDefault(json)
                    .let { it to runCatching { StyleRecolor.routeBelow(it) }.getOrNull() }
            }
            styleKind = got.kind
            if (!drewOnce) NavMapGate.beginAside(context)
            m.setStyle(Style.Builder().fromJson(painted.first)) { s ->
                style = s
                addLayers(s, palette, painted.second)
                drawnRev = -1; drawnRoute = null; puckLat = Double.NaN
                MapStyleChoice.Session.loaded(got.kind)
                pending?.invoke()
                lastCar?.invoke()
            }
        }
    }

    /** Sunset or sunrise (checked once a minute) or the Day / Night setting changed: the other style, route kept. */
    private fun watchTheme() {
        fun check() {
            val m = map ?: return
            val want = wantNight ?: return
            scope.launch {
                val now = withContext(Dispatchers.IO) { MapTheme.nightNow(context) }
                if (now != want && map === m && wantNight == want) restyle(m)
            }
        }
        scope.launch { MapTheme.mode.drop(1).collect { check() } }
        scope.launch { while (true) { delay(THEME_CHECK_MS); check() } }
    }

    /** Loads the style again ([loadStyle] picks it); the route on screen comes back on the new one. */
    private fun restyle(m: MapLibreMap) {
        style = null   // the old Style object can't be used once a new one loads; showRoute queues meanwhile
        val route = drawnRoute; val rev = drawnRev
        if (rev != -1) pending = { showRoute(route, rev) }
        drawnRev = -1; drawnRoute = null
        loadStyle(m)
    }

    /** The look has other colours now: the same map is painted again. */
    fun paint(t: MapPalette.Tokens) {
        if (t == tokens) return
        tokens = t
        map?.let { restyle(it) }
    }

    /** Our style or its tiles failed: OpenFreeMap for a while ([MapStyleChoice.Session.RETRY_MS]; this map at most once). */
    private fun fallBack(): Boolean {
        if (styleKind != MapStyleChoice.Kind.OCEAN_LIVE || switched) return false
        val m = map ?: return false
        switched = true
        MapStyleChoice.Session.fallBack()
        styleKind = MapStyleChoice.Kind.OPENFREEMAP
        restyle(m)
        return true
    }

    private fun online(): Boolean = online(context)

    /** A style ready for MapLibre: its JSON, whose it is, and whether it is a dark one. */
    private class Loaded(val json: String, val kind: MapStyleChoice.Kind, val night: Boolean)

    /**
     * [styleJson], but never waited for long when there is a copy to show ([spare]): after [SPARE_AFTER_MS] the copy is
     * used, and what still arrives (the list, a newer style) is kept for the next map.
     */
    private suspend fun styleSoon(night: Boolean): Loaded {
        val job = scope.async(Dispatchers.IO) { styleJson(night) }
        withTimeoutOrNull(SPARE_AFTER_MS) { job.join() }
        if (!job.isCompleted) withContext(Dispatchers.IO) { spare(night) }?.let { return it }
        return job.await()
    }

    /** A copy for [night], however old: ours first, but not while it's given up or the server doesn't offer it. */
    private fun spare(night: Boolean): Loaded? {
        val s = MapStyleChoice.Session
        val ours = if (s.fellBack || s.offersOwn == false) null else read(MapStyleChoice.Kind.OCEAN_LIVE, night)
        return ours ?: read(MapStyleChoice.Kind.OPENFREEMAP, night)
    }

    /**
     * The trimmed style for [night] (or the other theme when that's all there is) and which one it is: a day-old copy
     * in filesDir when there is one (one copy per kind and theme, ours only while its version matches the server's),
     * else downloaded and trimmed, in [MapStyleChoice]'s order. The gateway's list is read first when online and
     * not read in the last [MapStyleChoice.Session.LIST_TTL_MS], so our style is picked up soon after the server
     * starts offering it, a style changed on the server (new version) is fetched on the next map, and a cached copy
     * of ours isn't used once the list stops naming it (own tiles turned off, or a car outside their region). The list
     * is asked for once at most, and not again for [MapStyleChoice.Session.LIST_RETRY_MS] after it didn't answer.
     */
    private suspend fun styleJson(night: Boolean): Loaded {
        val ol = MapStyleChoice.Kind.OCEAN_LIVE; val ofm = MapStyleChoice.Kind.OPENFREEMAP
        val session = MapStyleChoice.Session
        var asked = false
        suspend fun readList(): String? {
            asked = true
            val got = try { NavApi.styleList(context) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { null }
            if (got == null) { session.listFailedAt = android.os.SystemClock.elapsedRealtime(); return null }
            session.checkedList = true
            session.offersOwn = MapStyleChoice.offersOwn(got)
            session.versions = MapStyleChoice.versions(got)
            session.listReadAt = android.os.SystemClock.elapsedRealtime()
            session.listFailedAt = 0L
            return got
        }
        fun failedLately() = session.listFailedLately(android.os.SystemClock.elapsedRealtime())
        var list: String? = if (session.listDue(android.os.SystemClock.elapsedRealtime()) && online()) readList() else null
        val fb = session.fellBack
        val ownKey = if (night) MapStyleChoice.DARK_KEY else MapStyleChoice.LIGHT_KEY
        if (!fb && session.offersOwn != false && usable(ol, night, session.versions[ownKey])) read(ol, night)?.let { return it }
        // OpenFreeMap's without asking further, unless the server offers ours (then ours is fetched below)
        if (session.freeMapFirst(android.os.SystemClock.elapsedRealtime()) && fresh(cacheFile(ofm, night))) read(ofm, night)?.let { return it }
        if (list == null && !asked && !failedLately()) list = readList()
        for (cand in MapStyleChoice.candidates(list, org.oceanlive.nova.route.MapGateway.baseUrl(context), session.fellBack, night)) {
            if (usable(cand.kind, cand.night, cand.version)) read(cand.kind, cand.night)?.let { return it }
            val got = try { StyleTrim.trim(NavApi.fetchText(context, cand.url)) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { null }
            if (got == null) {
                // our style didn't download although the list names it and the internet works: OpenFreeMap for a while
                if (cand.kind == ol && list != null && online()) session.fallBack()
                continue
            }
            // kept for next time; a full disk only means it's downloaded again
            StyleCache.save(cacheFile(cand.kind, cand.night), got, cand.version)
            return Loaded(got, cand.kind, cand.night)
        }
        // stale is better than none (ours too after a fallback: with no OpenFreeMap copy at all, it beats no map);
        // the theme asked for first, then the other one
        val kinds = if (session.fellBack || session.offersOwn == false) listOf(ofm, ol) else listOf(ol, ofm)
        for (n in listOf(night, !night)) for (k in kinds) read(k, n)?.let { return it }
        throw java.io.IOException("no style")
    }

    /** The copy on disk, or null when there is none (a damaged one is deleted). */
    private fun read(kind: MapStyleChoice.Kind, night: Boolean): Loaded? =
        StyleCache.read(cacheFile(kind, night))?.let { Loaded(it, kind, night) }

    /** A day-old copy whose saved version matches [version] (an unknown version keeps any copy). */
    private fun usable(kind: MapStyleChoice.Kind, night: Boolean, version: String?): Boolean {
        val f = cacheFile(kind, night)
        return fresh(f) && MapStyleChoice.cacheMatches(StyleCache.version(f), version)
    }

    /** The night copies keep the old file names, so the copies from before this version are still used. */
    private fun cacheFile(kind: MapStyleChoice.Kind, night: Boolean) = File(context.filesDir, when (kind) {
        MapStyleChoice.Kind.OCEAN_LIVE -> if (night) "nav/style-oceanlive.json" else "nav/style-oceanlive-light.json"
        MapStyleChoice.Kind.OPENFREEMAP -> if (night) "nav/style.json" else "nav/style-day.json"
    })

    private fun fresh(f: File) = f.exists() && System.currentTimeMillis() - f.lastModified() < STYLE_MAX_AGE_MS

    private fun addLayers(s: Style, palette: MapPalette, below: String?) {
        s.addImage(PUCK, puck(palette.puck).also { b -> glass?.let { b.density = arrowDensity(it) } })
        s.addSource(GeoJsonSource(ROUTE_SRC))
        s.addSource(GeoJsonSource(CAR_SRC))
        val casing = LineLayer("nav-route-casing", ROUTE_SRC).withProperties(
            // white on the dark map, near-black on the light one: the accent line stands out on any map
            PropertyFactory.lineColor(palette.routeCasing), PropertyFactory.lineWidth(ROUTE_W + 2 * ROUTE_CASING_EXTRA),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        val line = LineLayer("nav-route-line", ROUTE_SRC).withProperties(
            PropertyFactory.lineColor(palette.routeLine), PropertyFactory.lineWidth(ROUTE_W),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        // over every road, bridge and tunnel (a bridge's dark casing must never cover it), under the labels after
        // them so street names stay readable; on top when the style has no label after its roads
        if (below != null && s.getLayer(below) != null) { s.addLayerBelow(casing, below); s.addLayerBelow(line, below) }
        else { s.addLayer(casing); s.addLayer(line) }
        s.addLayer(SymbolLayer("nav-car", CAR_SRC).withProperties(
            PropertyFactory.iconImage(PUCK), PropertyFactory.iconRotate(Expression.get("b")),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
    }

    private var pending: (() -> Unit)? = null

    /** Draws [route] once per new route ([rev]); simplification runs off the main thread. */
    fun showRoute(route: NavRoute?, rev: Int) {
        val s = style
        if (s == null) { pending = { showRoute(route, rev) }; return }
        if (rev == drawnRev && route === drawnRoute) return
        drawnRev = rev; drawnRoute = route
        val src = s.getSourceAs<GeoJsonSource>(ROUTE_SRC) ?: return
        if (route == null) { src.setGeoJson(EMPTY); return }
        scope.launch {
            val gj = withContext(Dispatchers.Default) {
                StyleTrim.lineGeoJson(route.lat, route.lon, StyleTrim.simplify(route.lat, route.lon, SIMPLIFY_M))
            }
            if (drawnRev == rev && drawnRoute === route) src.setGeoJson(gj)
        }
    }

    /**
     * The map of the driver display (ui/ClusterMap.kt): the car stands in the middle of what [left] and [right] pixels at the
     * sides leave free and [low] of the height down, the map takes no touches, and it draws [fps] times a second at most, which may change while it runs.
     */
    fun forDriver(left: Double, right: Double, low: Double, fps: Int) {
        val d = Driver(left, right, low, fps)
        if (d == driver) return
        if (fps != driver?.fps) view.setMaximumFps(fps)
        driver = d
        map?.uiSettings?.setAllGesturesEnabled(false)
    }

    /**
     * Moves the car arrow, and the camera when following: heading-up, car low on the screen, zoom by speed. [overMs]: how
     * long until the next position comes, which arrow and camera take to get there.
     */
    fun showCar(lat: Double, lon: Double, bearing: Double?, speedMps: Double, follow: Boolean, overMs: Int = EASE_MS) {
        lastCar = { showCar(lat, lon, bearing, speedMps, follow, overMs) }
        val s = style ?: return
        val src = s.getSourceAs<GeoJsonSource>(CAR_SRC) ?: return
        movePuck(src, lat, lon, bearing ?: puckBearing, glide = follow, overMs)   // standing still, a fix has no bearing: the last one
        if (!follow) return
        val m = map ?: return
        val h = view.height.toDouble().takeIf { it > 0 } ?: return
        // on the driver display everything is drawn [GLASS] times as big: as much further out, the road ahead stays as long
        val zoom = when { speedMps > 25 -> 14.8; speedMps > 14 -> 15.6; else -> 16.4 } - if (glass != null) .7 else .0
        val cam = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(zoom).tilt(0.0)
            .bearing(bearing ?: m.cameraPosition.bearing)
            .padding(driver?.left ?: 0.0, h * (2 * (driver?.low ?: .7) - 1), driver?.right ?: 0.0, 0.0)   // centre pushed down: the car sits at 70 % of the height
            .build()
        // linear, like the arrow: an ease-in-out would stop between fixes and make the map pulse once a second
        m.easeCamera(CameraUpdateFactory.newCameraPosition(cam), overMs, false)
    }

    /**
     * The arrow, moved linearly from where it is to the new fix over [overMs] when [glide] (following: matches the
     * camera), else at once. A jump of more than [GLIDE_MAX_M] (a new GPS lock) is never animated.
     */
    private fun movePuck(src: GeoJsonSource, lat: Double, lon: Double, bearing: Double, glide: Boolean, overMs: Int) {
        puckAnim?.cancel(); puckAnim = null
        val fromLat = puckLat; val fromLon = puckLon; val fromB = puckBearing
        val far = fromLat.isNaN() || org.oceanlive.nova.nav.guide.NavGeo.distanceM(fromLat, fromLon, lat, lon) > GLIDE_MAX_M
        if (!glide || far) {
            puckLat = lat; puckLon = lon; puckBearing = bearing
            src.setGeoJson(StyleTrim.pointGeoJson(lat, lon, bearing)); return
        }
        puckAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = overMs.toLong()
            interpolator = android.view.animation.LinearInterpolator()
            var drawnMs = 0L
            addUpdateListener { a ->
                val t = (a.animatedValue as Float).toDouble()
                puckLat = fromLat + (lat - fromLat) * t
                puckLon = fromLon + (lon - fromLon) * t
                puckBearing = org.oceanlive.nova.nav.guide.NavGeo.lerpBearing(fromB, bearing, t)
                // the map draws 30 frames a second at most: updates in between would never be seen
                if (!arrowDue(drawnMs, a.currentPlayTime, end = t >= 1.0, driver?.fps ?: MAX_FPS)) return@addUpdateListener
                drawnMs = a.currentPlayTime
                if (style != null) src.setGeoJson(StyleTrim.pointGeoJson(puckLat, puckLon, puckBearing))
            }
            start()
        }
    }

    /** North-up view of the whole route (the preview), or the car's area when there is no route; waits for the map if need be. */
    fun overview(route: NavRoute?, lat: Double?, lon: Double?) {
        val m = map ?: run { pendingView = { overview(route, lat, lon) }; return }
        if (route != null && route.size >= 2) {
            val b = LatLngBounds.Builder()
            val step = maxOf(1, route.size / 200)
            for (i in 0 until route.size step step) b.include(LatLng(route.lat[i], route.lon[i]))
            b.include(LatLng(route.lat.last(), route.lon.last()))
            if (lat != null && lon != null) b.include(LatLng(lat, lon))
            runCatching { m.easeCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 120, 160, 120, 160), EASE_MS) }
        } else if (lat != null && lon != null) {
            m.easeCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(lat, lon)).zoom(AREA_ZOOM).bearing(0.0).tilt(0.0).build()), EASE_MS)
        }
    }

    fun onStart() = view.onStart()
    fun onResume() = view.onResume()
    fun onPause() = view.onPause()
    fun onStop() = view.onStop()

    /** Frees the GL surface, tiles and style (the screen closed). */
    fun destroy() {
        puckAnim?.cancel(); puckAnim = null
        scope.cancel()
        runCatching { view.onPause() }; runCatching { view.onStop() }; runCatching { view.onDestroy() }
        map = null; style = null
        NavMapGate.closed(context)
    }

    companion object {
        /** [onFailed]'s reason when no style could be had (no network, nothing cached): worth another try later. */
        const val NO_STYLE = "The map style couldn't be downloaded."

        /** The device has a network that reaches the internet (Android's validated check), or we can't tell. */
        fun online(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(true)

        /** Pure: whether the gliding arrow is drawn at [nowMs] (its time in the glide): at most [fps] times a second, and always at the [end]. */
        fun arrowDue(lastMs: Long, nowMs: Long, end: Boolean, fps: Int = MAX_FPS): Boolean = end || nowMs - lastMs >= 1000L / fps

        /** With a copy on disk, the newest style gets this long to arrive before the copy is shown. */
        const val SPARE_AFTER_MS = 3_000L
        /** The zoom of the car's area when there is no route. */
        const val AREA_ZOOM = 14.5
        const val MAX_FPS = 30
        /** One GPS fix a second: the camera and the arrow move for the whole second, linearly. */
        const val EASE_MS = 1000
        const val GLIDE_MAX_M = 150.0
        const val SIMPLIFY_M = 5.0
        const val STYLE_MAX_AGE_MS = 24 * 3_600_000L
        /** How often the open map checks whether the sun has set or risen. */
        const val THEME_CHECK_MS = 60_000L
        /** The route line, and how much wider its casing is on each side (dp). */
        const val ROUTE_W = 8f
        const val ROUTE_CASING_EXTRA = 3f
        /** How big a style's sizes are on the driver display, in its units: [NAME] is then 25 of its 360 lines, the route 13. */
        const val GLASS = 1.6f
        /** A street's name in a style's own size. */
        const val NAME = 15.6f
        /** The car's arrow on the driver display, in its units, and as [puck] draws it. */
        const val ARROW = 50f
        private const val ARROW_DRAWN = 63f

        /** Pure: MapLibre's pixels for one of a style's, on a display with [glass] pixels in a unit. */
        fun pixelRatio(glass: Float): Float = GLASS * glass

        /** Pure: the arrow's own density, by which MapLibre works out its size: [ARROW] units high whatever the display says of itself. */
        fun arrowDensity(glass: Float): Int = (160 * pixelRatio(glass) * ARROW_DRAWN / (ARROW * glass)).roundToInt()

        private const val ROUTE_SRC = "nav-route"
        private const val CAR_SRC = "nav-car"
        private const val PUCK = "nav-puck"
        private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

        /** The car: an arrow pointing up (north before rotation), accent fill, white edge. */
        fun puck(accent: Int): Bitmap {
            val n = 72
            val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val path = Path().apply {
                moveTo(n / 2f, 6f); lineTo(n - 12f, n - 8f); lineTo(n / 2f, n - 22f); lineTo(12f, n - 8f); close()
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; style = Paint.Style.FILL })
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 5f; strokeJoin = Paint.Join.ROUND })
            return b
        }
    }
}

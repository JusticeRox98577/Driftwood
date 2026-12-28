package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.cluster.ClusterTrip
import org.oceanlive.nova.cluster.MapPace
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavSession
import org.oceanlive.nova.nav.map.MapPalette
import org.oceanlive.nova.nav.map.MapStyleChoice
import org.oceanlive.nova.nav.map.NavMap
import org.oceanlive.nova.nav.map.NavMapGate

/*
 * The map on the driver display: Driftwood's own (nav/map/NavMap.kt), the road ahead up, with the route while Driftwood
 * guides. It is only a picture under the rest: when it can't be had, or stops, its place is the plain ground, and speed and
 * lights go on. Should it ever take Driftwood down with it, the box puts the car's own display back within half a second, as
 * for any other stop, and the map stays off from the second time on ([NavMapGate]).
 *
 * This is the only file of the driver display but the reversing camera's that holds a view of its own, and only that map's.
 */

/** The map's place in a third, and what else can stand there. */
internal enum class MapSource { LIVE, /** A drawing (the Demo, small previews, the tests). */ DRAWN, /** None to be had: for the tests. */ NONE }

/**
 * The map with the song as a card on it at [card]: the left third of the driver display, and what a rectangle of the car's
 * own display gets. It runs out into the ground at its top, its foot and towards the speed ([fadeLeft]: on both sides), so
 * nothing has a hard edge there.
 * [most]: how many times a second it may draw. No song: the map alone. No map: the song in all of [alone]. Neither: the plain ground.
 * [seen] false: something else stands over all of it for a while; the map rests and is there again at once afterwards. [lost]:
 * the trip has no position now and its own place says so, so the map only fades. [still]: a map may be made or closed now, which
 * holds this thread up for a moment: where the speed is drawn on it, in Park only.
 */
@Composable
internal fun MapAndSong(place: Area, card: Area?, alone: Area, song: NowPlaying?, source: MapSource, route: Boolean, ink: BoardInk, fadeLeft: Boolean = false, most: Int = 30,
    seen: Boolean = true, lost: Boolean = false, still: Boolean = true) {
    var there by remember(source) { mutableStateOf(source != MapSource.NONE) }
    Box(Modifier.fillMaxSize()) {
        // the car right of the card, low on the map: the road ahead is what counts
        if (source != MapSource.NONE) ClusterMap(place, null, source == MapSource.DRAWN, route, ink, taken = CAR_RIGHT, low = CAR_LOW, most = if (seen) most else MapPace.Level.REST.fps, lost = lost, still = still) { there = it }
        if (!seen) return@Box
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val g = ink.ground; val none = g.copy(alpha = 0f)
            val side = Brush.horizontalGradient(.86f to none, 1f to g)
            val up = Brush.verticalGradient(0f to g, .16f to none, .92f to none, 1f to g.copy(alpha = .8f))
            val other = Brush.horizontalGradient(0f to g, .1f to none)
            onDrawBehind { drawRect(side); if (fadeLeft) drawRect(other); drawRect(up) }
        })
        // small, and the only thing here that is: nobody has to read it on the road
        if (there) Say(credit(source == MapSource.DRAWN), ink.quiet, 18f, FontWeight.Normal, Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 8.dp))
        if (song != null && !there) {
            Box(Modifier.fillMaxSize().background(ink.ground)) {}
            At(alone.within(place)) { SongThird(song, alone, ink) }
        } else if (song != null && card != null) At(card.within(place)) { SongCard(song, card, ink, onMap = true) }
    }
}

/** Whose map it is, by the style that is on it, as Navigate names it; it stays on every one of them. */
@Composable
private fun credit(drawn: Boolean): String = if (drawn) "Demo map" else MapStyleChoice.attribution(MapStyleChoice.Session.active.collectAsState().value)

private fun Area.within(o: Area) = copy(x = x - o.x, y = y - o.y)

/** What the song's card takes of the third's width before the car's place is halved, and how far down the car stands. */
private const val CAR_RIGHT = 82f
private const val CAR_LOW = .8f

/**
 * The map in [place], with the car in the middle of what [quiet] (the ground of speed and gear) leaves free, or, without it,
 * of what is right of [taken]; [low]: how far down it stands. [drawn]: a drawing in its stead (the Demo, small previews, the
 * tests). [there] hears whether there is a map to see.
 */
@Composable
internal fun ClusterMap(place: Area, quiet: Area?, drawn: Boolean, route: Boolean, ink: BoardInk, modifier: Modifier = Modifier, taken: Float = 0f, low: Float = .7f, most: Int = 30, lost: Boolean = false, still: Boolean = true, there: (Boolean) -> Unit = {}) {
    // which side of the map the quiet ground lies on, and how much of the map it takes
    val left = if (quiet == null) taken else if (quiet.overlaps(place) && quiet.x - place.x < place.right - quiet.right) quiet.right - place.x else 0f
    val right = if (quiet != null && quiet.overlaps(place) && left == 0f) place.right - quiet.x else 0f
    Box(modifier.fillMaxSize().background(ink.ground).clipToBounds()) {
        if (drawn) MapDrawing(place, (left + place.w - right) / 2, low, route) else LiveClusterMap(left, right, low, most, ink, lost, still, there)
        if (drawn && lost) Box(Modifier.fillMaxSize().background(ink.ground.copy(alpha = FADED)))
        // [MapAndSong] writes it over its soft edge
        if (quiet != null) Text(credit(drawn), color = ink.quiet, fontFamily = Body, fontSize = 18.sp, maxLines = 1,
            modifier = Modifier.align(if (right > 0) Alignment.TopStart else Alignment.TopEnd).padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

@Composable
private fun LiveClusterMap(left: Float, right: Float, low: Float, most: Int, ink: BoardInk, lost: Boolean, still: Boolean, there: (Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val px = LocalDensity.current.density
    // null: it may run; else its place stays quiet, and it is looked at again a minute later (no network when it started)
    var off by remember { mutableStateOf(NavMapGate.blocked(context) != null) }
    // the note that a map is about to start goes to the disk before, and never on the thread that draws the speed
    var noted by remember { mutableStateOf(false) }
    // it stopped, but isn't closed before the car stands: its place is covered until then
    var failed by remember { mutableStateOf(false) }
    val may by rememberUpdatedState(still)
    if (off) {
        LaunchedEffect(Unit) { there(false); noted = false; failed = false; while (off) { delay(RETRY_MS); if (may && NavMapGate.blocked(context) == null) off = false } }
        QuietMap(ink); return
    }
    if (!noted) {
        LaunchedEffect(still) { if (still) { NavMapGate.beginAside(context); noted = true } else there(false) }
        QuietMap(ink); return
    }
    val p = LocalNovaLook.current.palette
    val tokens = remember(p) { mapTokens(p) }
    // one map for as long as the display is there: another look, by night or by day, is painted on it
    val map = remember {
        try { NavMap(context, onFailed = { failed = true }, onUserGesture = {}, tokens = tokens, glass = px, noted = true) } catch (t: Throwable) { NavMapGate.closed(context); null }
    }
    if (map == null) { LaunchedEffect(Unit) { off = true }; QuietMap(ink); return }
    LaunchedEffect(map, tokens) { map.paint(tokens) }
    LaunchedEffect(failed, still) { if (failed && still) off = true }
    DisposableEffect(lifecycle, map) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> map.onStart()
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                Lifecycle.Event.ON_STOP -> map.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)   // replays ON_START / ON_RESUME when already there
        LiveMap.start(context); LiveMap.hold(context, "cluster", true)
        onDispose { lifecycle.removeObserver(obs); LiveMap.hold(context, "cluster", false); map.destroy() }
    }
    val pace = remember { MapPace() }
    var level by remember { mutableStateOf(MapPace.Level.FULL) }
    // how late this screen's own frames come says how busy the processor is: the map gives way, not the speed
    LaunchedEffect(Unit) {
        while (true) {
            val asked = SystemClock.elapsedRealtimeNanos()
            withFrameNanos { }
            level = pace.frame((SystemClock.elapsedRealtimeNanos() - asked) / 1e6, SystemClock.elapsedRealtime())
            delay(400)
        }
    }
    LaunchedEffect(map, level, left, right, low, px) { map.forDriver(left.toDouble() * px, right.toDouble() * px, low.toDouble(), minOf(level.fps, most)) }
    AndroidView({ map.view }, Modifier.fillMaxSize())
    val ui by NavSession.ui.collectAsState()
    val here by LiveMap.location.collectAsState()
    LaunchedEffect(map, ui.routeRev, ui.route) { map.showRoute(ui.route, ui.routeRev) }
    val guiding = ui.phase == NavPhase.GUIDING || ui.phase == NavPhase.ARRIVED
    val g = ui.guidance
    LaunchedEffect(map, g, guiding) {
        if (guiding && g != null) map.showCar(g.lat, g.lon, pace.turn(g.bearing, g.speedMps, SystemClock.elapsedRealtime()), g.speedMps, follow = true)
    }
    LaunchedEffect(map, here, guiding) {
        val h = here ?: return@LaunchedEffect
        val v = if (h.hasSpeed()) h.speed.toDouble() else 0.0
        // without a trip a position comes every two seconds (nav/LiveMap.kt)
        if (!guiding || g == null) map.showCar(h.latitude, h.longitude, pace.turn(if (h.hasBearing()) h.bearing.toDouble() else null, v, SystemClock.elapsedRealtime()), v, follow = true, overMs = 2_000)
    }
    val nowhere = here == null && g == null
    LaunchedEffect(nowhere, failed) { there(!nowhere && !failed) }
    if (nowhere || failed) { QuietMap(ink); return }        // no place known: no map of somewhere else
    // the car was moving and no position has come since: where the arrow stands isn't where the car is
    var old by remember { mutableStateOf(false) }
    LaunchedEffect(here, g) { old = false; if (maxOf(g?.speedMps ?: 0.0, here?.speed?.toDouble() ?: 0.0) > 3) { delay(OLD_MS); old = true } }
    // said once on the display: by the trip where there is one, else here
    if (old || lost) Box(Modifier.fillMaxSize().background(ink.ground.copy(alpha = FADED)), contentAlignment = Alignment.Center) {
        if (!lost) Say("No position now", ink.ink, 24f, modifier = Modifier.background(ink.ground).padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

/** What the map's colours are made of: the look's, with the route in the look's own purple where it has one. */
private fun mapTokens(p: NovaPalette) = MapPalette.Tokens(background = p.deep.toArgb(), surface = p.navy.toArgb(), panel = p.panel.toArgb(), ink = p.ink.toArgb(), muted = p.muted.toArgb(), accent = p.accent.toArgb(),
    routeNight = if (Stock.on) STOCK_ROUTE_NIGHT else null, routeDay = if (Stock.on) STOCK_ROUTE_DAY else null)

/** OV Oops' purple for the way ahead at night; by day as dark as it has to be there. */
private const val STOCK_ROUTE_NIGHT = 0xFF8D91D6.toInt()
private const val STOCK_ROUTE_DAY = 0xFF5A5D8A.toInt()

/** How much of the ground lies over a map that isn't true now. */
private const val FADED = .6f
private const val RETRY_MS = 60_000L
/** As long as the trip waits before it says so. */
private const val OLD_MS = ClusterTrip.OLD_MS

/** No map: the plain ground, and nothing that asks for a look. */
@Composable
private fun QuietMap(ink: BoardInk) = Box(Modifier.fillMaxSize().background(ink.ground)) {}

/**
 * A map drawn by us, standing still, in the colours and the sizes the live one has in this look: streets, a river, a park, the
 * route and the car's arrow at [carX] units and [low] of the height. For the Demo, previews and tests; it says so itself. It is
 * no picture of the live map: what that one shows, and where its names stand, is up to MapLibre and the streets there.
 */
@Composable
private fun MapDrawing(place: Area, carX: Float, low: Float, route: Boolean) {
    val p = LocalNovaLook.current.palette
    val m = remember(p) { MapPalette.forDriver(mapTokens(p), night = !p.light) }
    val measure = rememberTextMeasurer(4)
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val u = size.width / place.w                       // a unit of the display
        val k = u * SCALE                                  // drawn 320 high for a place of 360, the car at 0, 224; as big in any other
        val x0 = carX * u
        fun path(f: Path.() -> Unit) = Path().apply(f)
        val land = Color(m.land); val minor = Color(m.roadMinor); val major = Color(m.roadMajor)
        val streets = path {
            for (i in -9..9) if (i != 0) { moveTo(i * 112f - 103, -400f); lineTo(i * 112f + 90, 700f) }
            for (y in listOf(-230f, 20f, 270f, 520f)) { moveTo(-1200f, y + 60); lineTo(1200f, y - 60) }
        }
        val river = path { moveTo(-1200f, 40f); cubicTo(-700f, 130f, -420f, 60f, -260f, 180f); cubicTo(-190f, 236f, -230f, 300f, -300f, 400f) }
        val park = path { moveTo(168f, 118f); lineTo(392f, 97f); lineTo(414f, 226f); lineTo(190f, 247f); close() }
        val avenue = path { moveTo(-38f, 700f); lineTo(0f, 224f); lineTo(10f, 100f); lineTo(46f, -400f) }
        val cross = path { moveTo(-1200f, 214f); lineTo(1200f, -22f) }
        val way = path { moveTo(0f, 224f); lineTo(9.6f, 104f); quadraticBezierTo(10.4f, 93f, 22f, 92f); lineTo(1200f, -22f) }
        val arrow = path { moveTo(0f, 196f); lineTo(21f, 246f); lineTo(0f, 234f); lineTo(-21f, 246f); close() }
        val names = listOf(Triple("Harbor Blvd", Offset(70f, 46f), -5.6f), Triple("Ocean Ave", Offset(24f, 142f), 0f))
            .map { (t, at, turn) -> Triple(measure.measure(t, TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight.SemiBold, fontSize = (NavMap.NAME * NavMap.GLASS).sp, letterSpacing = 0.sp, color = Color(m.label)), softWrap = false), at, turn) }
        val round = { w: Float -> Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round) }
        val sMinor = round(5f); val sMajor = round(10f); val sRiver = round(34f); val sRoute = round(NavMap.ROUTE_W * NavMap.GLASS / SCALE); val sCase = round((NavMap.ROUTE_W + 2 * NavMap.ROUTE_CASING_EXTRA) * NavMap.GLASS / SCALE); val sEdge = round(3.4f)
        onDrawBehind {
            drawRect(land)
            translate(x0, low * size.height - 224 * k) {
                scale(k, k, Offset.Zero) {
                    drawPath(park, Color(m.park)); drawPath(river, Color(m.water), style = sRiver)
                    drawPath(streets, minor, style = sMinor); drawPath(cross, major, style = sMajor); drawPath(avenue, major, style = sMajor)
                    if (route) { drawPath(way, Color(m.routeCasing), style = sCase); drawPath(way, Color(m.routeLine), style = sRoute) }
                    drawPath(arrow, Color(m.puck)); drawPath(arrow, if (m.puck == 0xFFFFFFFF.toInt()) Color(m.routeLine) else Color.White, style = sEdge)
                    for ((text, at, turn) in names) rotate(turn, at) { scale(1 / k, 1 / k, at) { drawText(text, topLeft = at) } }
                }
            }
        }
    })
}

/** The drawing's own units on the display. */
private const val SCALE = 360f / 320f

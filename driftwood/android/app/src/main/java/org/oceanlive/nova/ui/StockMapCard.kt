package org.oceanlive.nova.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavSession
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.nav.map.MapStyleChoice
import org.oceanlive.nova.nav.map.NavMapGate
import org.oceanlive.nova.nav.ui.NavTripMap

/** Pure: what the map card says while a trip guides. */
internal object StockTurn {
    /** Whether the card shows the navigation's own map, with the route: while a trip guides, until it is ended. */
    fun onTrip(ui: NavUi): Boolean = ui.route != null && (ui.phase == NavPhase.GUIDING || ui.phase == NavPhase.ARRIVED)

    data class Next(val turn: Turn, val distance: String?, val street: String, val offRoute: Boolean = false)

    /** The next turn, or null: no trip, or nothing known of it yet. */
    fun next(ui: NavUi, imperial: Boolean): Next? {
        if (ui.phase == NavPhase.ARRIVED) return Next(Turn.ARRIVE, null, "You have arrived")
        val g = ui.guidance ?: return null
        val r = ui.route ?: return null
        if (ui.phase != NavPhase.GUIDING) return null
        val step = r.steps.getOrNull(g.nextIdx) ?: r.steps.lastOrNull() ?: return null
        val street = listOfNotNull(step.exitNumber?.let { "Exit $it" }, step.street.ifBlank { null } ?: step.exitToward ?: step.instruction).joinToString(" · ")
        return Next(step.turn, NavFormat.distance(g.distToNextM, imperial), if (g.offRoute) "Off route" else street, g.offRoute)
    }
}

/**
 * The Stock look's map card: the live map with the car's place on it (nav/LiveMap.kt), and on a trip the navigation's own
 * map with the route and the next turn (the live map again where that one can't start: NavMapGate). A
 * tap opens the map page, or the installed navigation app where Driftwood has none. It is one and the same on Home and
 * over the other pages (only its height changes), so the map isn't made anew.
 */
@Composable
internal fun StockMapCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val c = Stock.colours
    val trip by NavSession.ui.collectAsState()
    Box(modifier) {
        val guides = StockTurn.onTrip(trip) && !LocalInspectionMode.current
        // looked at once a trip, on the first card that shows it
        var failed by remember(guides) { mutableStateOf(guides && NavMapGate.blocked(context) != null) }
        if (guides && !failed) {
            NavTripMap(trip, { failed = true }, Modifier.fillMaxSize().clipToBounds())
            MapCorners(c.ground, c.ground, CORNER)
            Text(MapStyleChoice.attribution(MapStyleChoice.Session.active.collectAsState().value), color = c.quiet, fontFamily = Body, fontSize = StockType.Small,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 24.dp, vertical = 12.dp))
        } else StockMapView(Modifier.fillMaxSize(), c.ground)
        // over the map, which takes no touches itself
        Box(Modifier.fillMaxSize().stockTap {
            if (Tab.NAVIGATE in tabs) { openTab(Tab.NAVIGATE); return@stockTap }
            // looked up on the tap: it asks Android about six apps
            val app = navApp(context)
            if (app != null) context.packageManager.getLaunchIntentForPackage(app.first)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            else toast("Install a navigation app (Organic Maps is in the Store) to navigate")
        }.semantics { contentDescription = "Map" })
        StockNextTurn(Modifier.align(Alignment.TopStart).padding(16.dp))
    }
}

/**
 * The live map with the car on it, or the drawn one until there is a position. [round]: what is round its corners;
 * [foot]: the same for the lower two, where something of the same card follows under it.
 */
@Composable
internal fun StockMapView(modifier: Modifier, round: Color, foot: Color = round) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val here by LiveMap.location.collectAsState()
    if (!preview) LaunchedEffect(Unit) { LiveMap.start(context) }
    val loc = here.takeIf { !preview }
    Box(modifier) {
        if (loc == null) StockMapArt(Modifier.fillMaxSize(), car = preview)
        else AndroidView(factory = { LiveMap.view(it) }, update = { LiveMap.show(it, loc) }, onRelease = { it.onDetach() },
            // the map draws whole tiles, past its own edges too, and Compose lets it: a plain rectangle holds them (no rounded clip)
            modifier = Modifier.fillMaxSize().clipToBounds())
        MapCorners(round, foot, CORNER)
        Text(if (loc == null && !preview) "No position yet" else "© OpenStreetMap", color = Stock.colours.quiet, fontFamily = Body, fontSize = StockType.Small, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 24.dp, vertical = 12.dp))
    }
}

/**
 * The map page while nobody is signed in: the [map] itself stays, and under it, in the same card, what is missing, the
 * button that fixes it, and what works without it. Under it, not over it: the car keeps the middle of the map. On a wide
 * page the three stand side by side, so that the map stays high. [gps]: the card that asks for the car's position, when
 * that is missing too.
 */
@Composable
internal fun StockMapSignedOut(map: @Composable (Modifier) -> Unit, gps: @Composable () -> Unit) {
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val signIn = { SettingsFocus.request("Copilot"); openTab(Tab.SETTINGS) }
    val without = listOfNotNull<@Composable () -> Unit>(
        if (Tab.CHARGE !in tabs) null else { { StockOption("Chargers", "Works without it: fast chargers near you") { StockButton("Open") { openTab(Tab.CHARGE) } } } },
        if (Tab.APPS !in tabs) null else { { StockOption("Another maps app", "Google Maps, Waze, ABRP and others") { StockButton("Open Apps") { openTab(Tab.APPS) } } } },
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 1500.dp
        val side = if (maxWidth >= 800.dp) 40.dp else 14.dp
        val most = maxHeight * .7f
        Column(Modifier.fillMaxSize()) {
            map(Modifier.weight(1f).fillMaxWidth())
            Column(Modifier.fillMaxWidth().heightIn(max = most).verticalScroll(rememberScrollState()).padding(start = side, end = side, top = if (side < 40.dp) 16.dp else 36.dp)) {
                gps()
                if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    Box(Modifier.weight(1.3f)) { StockOption("Sign in for directions", "Search and routes come with a free Ocean Live account") { StockButton("Sign in", onClick = signIn) } }
                    for (o in without) Box(Modifier.weight(1f)) { o() }
                } else {
                    StockHeading("Sign in for directions", Modifier.padding(start = 10.dp), page = true)
                    StockLine("Search and routes come with a free Ocean Live account, the one of the copilot", Modifier.padding(start = 10.dp, top = 12.dp))
                    StockButton("Sign in", Modifier.padding(top = 26.dp, bottom = 44.dp), onClick = signIn)
                    StockGrid(without)
                }
            }
        }
    }
}

/** The chargers page without a list: the map round the car, why there is none ([says]), what helps, and what works anyway. */
@Composable
internal fun StockNoChargers(says: String, busy: Boolean, noPosition: Boolean, live: Boolean, onRetry: () -> Unit) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    StockMapView(Modifier.fillMaxWidth().height(470.dp), Stock.colours.body)
    StockHeading(says, Modifier.padding(start = 10.dp, top = 36.dp))
    StockLine("Fast chargers first, nearest at the top", Modifier.padding(start = 10.dp, top = 8.dp))
    Row(Modifier.padding(top = 24.dp, bottom = 50.dp), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        StockButton(if (busy) "Looking…" else "Try again", filled = !busy) { if (!busy) onRetry() }
        // the map page has the button for the missing permission, or for switching the position on
        if (noPosition && Tab.NAVIGATE in tabs) StockButton("Open the map", filled = false) { openTab(Tab.NAVIGATE) }
    }
    StockGrid(listOfNotNull<@Composable () -> Unit>(
        if (Tab.ROUTE !in tabs) null else { { StockOption("Trip planner", "A route with its charging stops") { StockButton("Open") { openTab(Tab.ROUTE) } } } },
        if (Tab.BATTERY !in tabs) null else { { StockOption("Your charges", "When, how much, how fast and what they cost") { StockButton("Open") { openStockExtra(context, StockMore.TRIPS, Tab.CHARGE, openTab) } } } },
        if (live) null else { { StockOption("Which chargers work", "With a free key from Open Charge Map") { StockButton("Add the key") { SettingsFocus.request("Chargers"); openTab(Tab.SETTINGS) } } } },
        { StockOption("Slowest charger to plan with", "For the trip planner's stops") { StockButton("Choose") { SettingsFocus.request("Route planner"); openTab(Tab.SETTINGS) } } },
    ))
}

private val CORNER = 20.dp

/** The next turn of the trip that guides now; nothing without one. */
@Composable
internal fun StockNextTurn(modifier: Modifier) {
    val trip by NavSession.ui.collectAsState()
    StockTurn.next(trip, NavSession.imperial())?.let { NextTurn(it, modifier) }
}

/** The next turn on a black pill (white by day), in the Stock look. */
@Composable
private fun NextTurn(n: StockTurn.Next, modifier: Modifier) {
    val c = Stock.colours
    Row(modifier.height(70.dp).background(c.ground, RoundedCornerShape(35.dp)).padding(start = 16.dp, end = 28.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        TurnArrow(n.turn, if (n.offRoute) NovaColors.Warn else c.ink, 44.dp)
        if (n.distance != null) Text(n.distance, color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(StockType.Title), maxLines = 1)
        Text(n.street, Modifier.weight(1f, fill = false).widthIn(max = 520.dp), color = c.ink, fontFamily = Body, fontSize = StockType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Rounds the map's corners with four pieces of the ground drawn over them: clipping a map to a rounded shape is among
 * the slowest things on the head unit (see Modifier.glass).
 */
@Composable
private fun MapCorners(ground: Color, foot: Color, corner: Dp) = Spacer(Modifier.fillMaxSize().drawWithCache {
    val r = corner.toPx()
    val w = size.width; val h = size.height
    // each piece: the corner's square less its quarter circle
    val p = Path().apply {
        moveTo(0f, 0f); lineTo(r, 0f); arcTo(Rect(0f, 0f, 2 * r, 2 * r), -90f, -90f, false); close()
        moveTo(w, 0f); lineTo(w, r); arcTo(Rect(w - 2 * r, 0f, w, 2 * r), 0f, -90f, false); close()
    }
    val q = Path().apply {
        moveTo(w, h); lineTo(w - r, h); arcTo(Rect(w - 2 * r, h - 2 * r, w, h), 90f, -90f, false); close()
        moveTo(0f, h); lineTo(0f, h - r); arcTo(Rect(0f, h - 2 * r, 2 * r, h), 180f, -90f, false); close()
    }
    onDrawBehind { drawPath(p, ground); drawPath(q, foot) }
})

/**
 * The drawn map until there is a position: dark land and a few roads in the stock map's colours, standing still.
 * [car]: the arrow in the middle, only in previews (there it stands for the live map); without a position the card
 * shows no place at all.
 */
@Composable
private fun StockMapArt(modifier: Modifier, car: Boolean) {
    val p = LocalNovaLook.current.palette
    val day = p.light
    val road = if (day) Color(0xFFFFFFFF) else Color(0xFF3A3A3C)
    val small = if (day) Color(0xFFF7F7F9) else Color(0xFF2A2B2D)
    val land = if (day) p.mapTop else p.mapBottom
    val green = if (day) Color(0xFFCFE0CF) else p.mapTop
    Spacer(modifier.background(land).clipToBounds().drawWithCache {
        // drawn for a card 921 x 240, as wide as this one; a taller card shows more land above and below
        val k = size.width / 921f
        val dy = (size.height / k - 240f) / 2
        val park = Path().apply { moveTo(-10f, 120f); lineTo(330f, 0f); lineTo(330f + dy * 2.75f, -dy); lineTo(-10f, -dy); close() }
        val main = Path().apply { moveTo(-10f, 215f); cubicTo(200f, 204f, 320f, 154f, 420f, 154f); cubicTo(520f, 154f, 600f, 194f, 720f, 188f); cubicTo(840f, 182f, 880f, 128f, 931f, 66f) }
        val side = Path().apply {
            moveTo(640f, -dy); lineTo(640f, 0f); cubicTo(650f, 70f, 620f, 120f, 670f, 190f); lineTo(690f, 240f); lineTo(690f + dy * .4f, 240f + dy)
            moveTo(120f - dy * .25f, -dy); lineTo(180f + dy * .25f, 240f + dy)
            moveTo(860f + dy * .583f, 240f + dy); lineTo(790f, 120f)
        }
        val arrow = Path().apply { moveTo(437f, 178f); lineTo(464f, 130f); lineTo(491f, 178f); lineTo(464f, 165f); close() }
        val thin = Stroke(6.5f, cap = StrokeCap.Round); val wide = Stroke(13f, cap = StrokeCap.Round)
        val rim = Stroke(4f, join = StrokeJoin.Round)
        onDrawBehind {
            scale(k, k, Offset.Zero) {
                translate(0f, dy) {
                    drawPath(park, green)
                    drawPath(side, small, style = thin)
                    drawPath(main, road, style = wide)
                    if (car) { drawPath(arrow, Color(0xFFFF6914)); drawPath(arrow, Color.White, style = rim) }
                }
            }
        }
    })
}

/**
 * The car on the live map (nav/LiveMap.kt) in this look: an orange arrow with a white edge, pointing
 * up; the map turns it to the bearing. [dp]: pixels in one dp.
 */
internal class StockArrow(private val dp: Float) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = android.graphics.Paint.Join.ROUND; strokeWidth = 5 * dp }
    private val path = android.graphics.Path().apply { moveTo(35 * dp, 4 * dp); lineTo(65 * dp, 57 * dp); lineTo(35 * dp, 43 * dp); lineTo(5 * dp, 57 * dp); close() }

    override fun getIntrinsicWidth() = (70 * dp).toInt()
    override fun getIntrinsicHeight() = (62 * dp).toInt()

    override fun draw(canvas: android.graphics.Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.drawPath(path, paint.apply { style = android.graphics.Paint.Style.FILL; color = 0xFFFF6914.toInt() })
        canvas.drawPath(path, paint.apply { style = android.graphics.Paint.Style.STROKE; color = 0xFFFFFFFF.toInt() })
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

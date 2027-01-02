package org.oceanlive.nova.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VentMemory
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.ui.StockClimateLogic.Head
import org.oceanlive.nova.ui.StockClimateLogic.Knob
import java.util.concurrent.ConcurrentHashMap

/*
 * The pieces of the Stock look's climate page (ui/StockClimateScreen.kt), each in the page's own dp: the header's keys,
 * the air pill, the seats, the vents with their knobs and rings, the glow. States are the car's readings; one that isn't
 * known looks so (half faded, hollow dots, a question mark) and is said so.
 */

/** A place in the page's own space, from its left edge whatever way the language runs. */
internal fun Modifier.stockAt(x: Float, y: Float, w: Float, h: Float): Modifier = absoluteOffset(x.dp, y.dp).size(w.dp, h.dp)

/** Not read: half faded. */
private fun Modifier.known(on: Boolean?): Modifier = if (on == null) alpha(.5f) else this

internal fun stockState(on: Boolean?): String = when (on) { true -> "on"; false -> "off"; null -> "state not known" }

// ---- header ----

/** One of the header's keys: a word (or a picture) with a white line under it while it is on. */
@Composable
internal fun StockHeadKey(key: Head, on: Boolean?, modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    Box(modifier.press(onClick = onClick).semantics { contentDescription = "${key.label}, ${stockState(on)}" }, contentAlignment = Alignment.Center) {
        when (key) {
            Head.POWER -> StockPicture(StockPic.POWER, 80.dp, 80.dp, Modifier.known(on), on = on == true)
            // the line under it says that it is on: the picture stands on the page itself, black by day
            Head.RECIRC -> StockPicture(StockPic.RECIRC, 44.dp, 30.dp, Modifier.known(on))
            Head.FRONT, Head.REAR -> StockPicture(if (key == Head.FRONT) StockPic.STRIP_FRONT else StockPic.STRIP_REAR,
                64.dp, 64.dp, Modifier.absoluteOffset(y = (-4).dp).known(on), tint = c.ink)
            // Sora's A leans out on its left: with it the word has to stand a little further right to look as if it began where the others do
            else -> Text(key.label, Modifier.absoluteOffset(x = if (key == Head.AUTO && Display === Sora) 2.5.dp else 0.dp).known(on), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold,
                fontSize = stockHeading(StockType.Title), maxLines = 1, softWrap = false)
        }
        // the power key shows it by its colour
        if (on == true && key != Head.POWER)
            Box(Modifier.align(Alignment.TopCenter).absoluteOffset(StockClimateLogic.lineOff(key).dp, 80.5.dp).size(40.dp, 5.dp).background(c.ink, RoundedCornerShape(2.5.dp)))
    }
}

// ---- wheel and air direction ----

@Composable
internal fun StockWheelKey(on: Boolean?, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.press(onClick = onClick).semantics { contentDescription = "Steering wheel heat, ${stockState(on)}" }) {
        StockPicture(StockPic.WHEEL_HEAT, 141.dp, 70.dp, Modifier.known(on), on = on == true)
    }
}

/** The climate as it is now becomes the driver's own ([rememberSaveMyClimate]): a person and an arrow down, on the black of the air directions' pill. */
@Composable
internal fun StockSaveKey(modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    Row(modifier.press(onClick = onClick).semantics { contentDescription = SAVE_MY_CLIMATE }.background(c.ground, RoundedCornerShape(35.dp)),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Icon(NovaIcon.PERSON, c.ink, 38.dp); Icon(NovaIcon.DOWNLOAD, c.ink, 34.dp)
    }
}

private val AIR_PICS = listOf(StockPic.AIR_FLOOR, StockPic.AIR_FACE, StockPic.AIR_FACE_FLOOR, StockPic.AIR_FLOOR_WINDOW)

/**
 * The black pill with the four air directions ([StockClimateLogic.PILL]). With the front defrost on, the last tab is lit
 * and shows the defrost instead, as on the stock page. [read] false: the car hasn't said where its air goes, all four faded.
 */
@Composable
internal fun StockAirPill(lit: Int?, defrost: Boolean, read: Boolean, modifier: Modifier, onPick: (Int) -> Unit) {
    val c = Stock.colours
    Box(modifier.background(c.ground, RoundedCornerShape(35.dp))) {
        if (lit != null) Box(Modifier.stockAt(5f + 155f * lit, 5f, 145f, 60f).background(c.on, RoundedCornerShape(30.dp)))
        Row(Modifier.fillMaxSize()) {
            for (i in AIR_PICS.indices) {
                val front = defrost && i == AIR_PICS.lastIndex
                Box(Modifier.size(155.dp, 70.dp).stockTap(role = Role.Tab) { onPick(i) }.semantics {
                    contentDescription = if (front) "Windshield defrost" else "Air: ${ClimateControl.airflowLabel(StockClimateLogic.PILL[i])}"
                    selected = i == lit
                }, contentAlignment = Alignment.Center) {
                    if (front) StockPicture(StockPic.DEFROST, 60.dp, 48.dp, on = true)
                    else StockPicture(AIR_PICS[i], 40.dp, 33.dp, Modifier.known(if (read) true else null), on = i == lit)
                }
            }
        }
    }
}

// ---- seats and the rear lock ----

private val SEATS_LEFT = listOf(StockPic.SEAT_LEFT_0, StockPic.SEAT_LEFT_1, StockPic.SEAT_LEFT_2, StockPic.SEAT_LEFT_3)
private val SEATS_RIGHT = listOf(StockPic.SEAT_RIGHT_0, StockPic.SEAT_RIGHT_1, StockPic.SEAT_RIGHT_2, StockPic.SEAT_RIGHT_3)

/**
 * What a seat's key shows and steps from. The car's reading follows a press within two seconds: until then the level just
 * sent counts ([StockClimateLogic.HOLD_MS] at most), so that quick taps go on from each other: 3, 2, 1, off.
 */
internal class StockSeatHold {
    var sent: Int? by mutableStateOf(null)
        private set

    fun shown(read: Int?): Int? = sent ?: read

    /** A tap: the level to send now ([next] of what is shown), or null: nothing to go on from. */
    fun tap(read: Int?, next: (Int?) -> Int?): Int? = next(shown(read))?.also { sent = it }

    /** The car's reading has changed: once it is the level sent, the car alone counts again. */
    fun follow(read: Int?) { if (read != null && read == sent) sent = null }

    /** [level] didn't go through, or its time is up; a newer one stays. */
    fun drop(level: Int) { if (sent == level) sent = null }
}

/** A seat's heat key: the picture of the seat on its [left] or right side with three dots; faded with hollow dots: not read. */
@Composable
internal fun StockSeatKey(left: Boolean, label: String, level: Int?, modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    val said = when (level) { null -> "state not known"; 0 -> "off"; else -> "level $level" }
    Box(modifier.press(onClick = onClick).semantics { contentDescription = "$label seat heat, $said" }, contentAlignment = Alignment.Center) {
        StockPicture((if (left) SEATS_LEFT else SEATS_RIGHT)[(level ?: 0).coerceIn(0, 3)], 100.dp, 100.dp,
            if (level != null) Modifier else Modifier.known(null).drawWithContent {
                drawContent()
                // the picture's three dots, opened up
                for (k in -1..1) drawCircle(c.control, 3.4.dp.toPx(), Offset(size.width / 2 + k * 15.dp.toPx(), 80.dp.toPx()))
            })
    }
}

/** The rear passengers' climate panel: periwinkle with a shut lock while it is locked. */
@Composable
internal fun StockRearLock(locked: Boolean?, modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    val on = locked == true
    Column(modifier.press(onClick = onClick).background(if (on) c.on else c.control, RoundedCornerShape(28.dp))
        .semantics { contentDescription = "Rear climate panel, ${when (locked) { true -> "locked"; false -> "unlocked"; null -> "state not known" }}" },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(20.dp))
        StockPicture(if (on) StockPic.REAR_LOCK else StockPic.REAR_UNLOCK, 30.dp, 30.dp, Modifier.known(locked), on = on)
        Spacer(Modifier.height(4.dp))
        StockWord("Rear", if (on) c.onKey else c.ink)
    }
}

// ---- the glow ----

/**
 * The glow's clock, in ms since it started to move; -1 at rest. About 15 pictures a second, and only while [run] (the
 * fan runs, Motion effects on), the page is in front and the screen is lit. Read while drawing only.
 */
@Composable
internal fun rememberGlowClock(run: Boolean): State<Long> {
    val context = LocalContext.current
    val ms = remember { mutableLongStateOf(-1L) }
    if (run) WhileShown {
        val power = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        val from = android.os.SystemClock.elapsedRealtime()
        var n = 0
        while (true) {
            // asked every two seconds: the floating window has no "stopped" when the screen goes off
            if (n++ % 30 == 0) while (power?.isInteractive == false) delay(1_000)
            ms.longValue = android.os.SystemClock.elapsedRealtime() - from
            delay(66)
        }
    } else SideEffect { ms.longValue = -1L }
    return ms
}

/** A soft cloud of air on the climate page: its picture, and that one's place on the page in dp, y from the top of the header ([stockPlace] has its size). */
internal enum class AirCloud(val pic: StockPic, val x: Float, val y: Float) {
    /** Over the dash. */
    WINDOW(StockPic.GLOW_WINDOW, -10.5f, 74f),
    FEET_LEFT(StockPic.GLOW_LEFT, 10f, 374f),
    FEET_RIGHT(StockPic.GLOW_RIGHT, 626f, 374f),
}

/**
 * [cloud] in [tint]: the car's own picture of it when it can be read there (its fullest still), else a plain soft light in
 * the same place (ui/StockDrawings.kt). Only its strength changes while it breathes: neither is drawn again for that.
 */
@Composable
internal fun StockCloud(cloud: AirCloud, tint: Color, clock: State<Long>) {
    val place = stockPlace(cloud.pic)
    if (rememberCarsOwn(cloud.pic, place.w, place.h) == null) return            // being read: nothing for that moment
    StockPicture(cloud.pic, place.w.dp, place.h.dp, Modifier.absoluteOffset(cloud.x.dp, (cloud.y - StockClimateLogic.HEADER).dp).graphicsLayer {
        alpha = StockClimateLogic.breath(clock.value)
        compositingStrategy = CompositingStrategy.ModulateAlpha          // one picture: no extra buffer for the fade
    }, tint = tint)
}

/** Whether there is a picture of the dashboard for the page to stand on: the car's, or this build's own (ui/BackupDrawings.kt). While it is being read there is. */
@Composable
internal fun rememberCabinPicture(): Boolean = BackupDrawings.own != null || stockPlace(StockPic.DASH).let { rememberCarsOwn(StockPic.DASH, it.w, it.h) } != false

// ---- vents ----

/** Each vent's place while Driftwood runs, so that it is still there when the page is opened again. */
private val ventPlaces = ConcurrentHashMap<StockClimate.Vent, StockClimateLogic.VentPlace>()
/** The one of [v]; a preview or a test has its own. */
@Composable
internal fun rememberVentPlace(v: StockClimate.Vent): StockClimateLogic.VentPlace {
    val isolated = StockClimate.previewing || VhalBridge.demo()
    return remember(v, isolated) { if (isolated) StockClimateLogic.VentPlace() else ventPlaces.getOrPut(v) { StockClimateLogic.VentPlace() } }
}

@Composable
internal fun rememberVentDisplay(v: StockClimate.Vent, at: StockClimate.VentAt?, place: StockClimateLogic.VentPlace,
                                changed: Int): StockClimateLogic.VentDisplay {
    val entry = if (StockClimate.previewing || VhalBridge.demo()) VentMemory.Entry()
        else StockClimate.ventMemory.state(v).collectAsState().value
    var settled by remember(place) { mutableIntStateOf(0) }
    LaunchedEffect(place, changed, entry.sentAt) {
        delay(StockClimateLogic.SETTLE_MS)
        settled++
    }
    return remember(place, at, changed, entry, settled) { place.display(at, entry, StockClimate.clock()) }
}

/** Sends all four vents to [k] at once (behind "More"); a refusal is told by [note]. */
internal fun stockVents(k: Knob, note: (String) -> Unit) {
    for (v in StockClimate.Vent.entries) sendVent(v, k, ventPlaces.getOrPut(v) { StockClimateLogic.VentPlace() }, note) {}
}

/** Sends [v] to [k], which [place] shows from now on; [back]: the car didn't take it, and [place] is as it was before. */
internal fun sendVent(v: StockClimate.Vent, k: Knob, place: StockClimateLogic.VentPlace, note: (String) -> Unit, back: () -> Unit) {
    place.sent(k, StockClimate.clock())
    val done = { r: VhalBridge.Result -> if (r is VhalBridge.Result.Err) { place.refused(k); back(); note("${v.label}: ${r.message}") } }
    when (k) {
        is Knob.At -> StockClimate.vent(v, k.x, k.y, done)
        Knob.Closed -> StockClimate.closeVent(v, done)
        Knob.Unknown -> {}
    }
}

/**
 * One of the four electric vents: a knob that is dragged to where the air should go, inside its field over the dash.
 * Nothing is sent while it moves; when the finger lifts, its place goes to the car once. A tap closes the vent or opens
 * it again. The knob stands where the finger left it unless the car says something else for good
 * ([StockClimateLogic.VentPlace]); the rings run from the vent to the knob while air comes out ([rings]).
 */
@Composable
internal fun StockVentKnob(
    v: StockClimate.Vent, at: StockClimate.VentAt?, ring: Color, rings: Boolean, clock: State<Long>, modifier: Modifier, note: (String) -> Unit,
) {
    val c = Stock.colours
    val scope = rememberCoroutineScope()
    val tell by rememberUpdatedState(note)
    val density = LocalDensity.current
    val screen = LocalContext.current.resources.displayMetrics.density
    val line = remember(density) { Stroke(with(density) { 2.dp.toPx() }) }          // one for all rings: they are drawn 15 times a second
    val travel = remember(density) { with(density) { Offset(StockClimateLogic.TRAVEL_X.dp.toPx(), StockClimateLogic.TRAVEL_Y.dp.toPx()) } }
    val stands = rememberVentPlace(v)
    // looked at again at every reading, after every press, and once the car has had its time to follow
    var pressed by remember(v) { mutableIntStateOf(0) }
    val display = rememberVentDisplay(v, at, stands, pressed)
    val knob = display.knob
    val now by rememberUpdatedState(knob)

    val target = if (knob is Knob.At) Offset(StockClimateLogic.place(knob.x, travel.x), StockClimateLogic.place(knob.y, travel.y)) else Offset.Zero
    var grabbed by remember(v) { mutableStateOf(false) }
    val finger = remember(v) { mutableStateOf(Offset.Zero) }
    val rest = remember(v) { Animatable(target, Offset.VectorConverter) }
    LaunchedEffect(target, grabbed) { if (!grabbed && rest.value != target) rest.animateTo(target, tween(200)) }
    fun place(): Offset = if (grabbed) finger.value else rest.value

    fun go(k: Knob) {
        sendVent(v, k, stands, { tell(it) }) { pressed++ }
        pressed++
    }

    Box(modifier
        .pointerInput(v, travel) {
            // never less than 48 dp of the screen's own across, however small the page is drawn
            val reach = maxOf((StockClimateLogic.KNOB / 2 + 8).dp.toPx(), 24 * screen)
            val slop = StockClimateLogic.TAP_DP.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                val from = rest.value
                // only the knob itself takes the touch; beside it the page scrolls as usual
                if ((down.position - Offset(size.width / 2f, size.height / 2f) - from).getDistance() > reach) return@awaitEachGesture
                down.consume()
                val touch = StockClimateLogic.Touch(from.x, from.y, travel.x, travel.y, slop)
                finger.value = from
                grabbed = true
                val lifted = drag(down.id) { p ->
                    val d = p.position - down.position
                    touch.move(d.x, d.y)
                    finger.value = Offset(touch.x, touch.y)
                    p.consume()
                }
                // the only place a touch sends anything; taken away before the finger lifted: nothing is sent
                if (lifted) go(touch.lifted(now, stands.lastOpen))
                val end = Offset(touch.x, touch.y)
                if (lifted && touch.dragged) scope.launch { rest.snapTo(end); grabbed = false } else grabbed = false
            }
        }
        .semantics(mergeDescendants = true) {
            contentDescription = "${v.label}, drag to point it"
            stateDescription = display.description
            role = Role.Button
            onClick(if (knob == Knob.Closed) "Open" else "Close") { go(StockClimateLogic.tapped(now, stands.lastOpen)); true }
            customActions = listOf(
                CustomAccessibilityAction("Point up") { go(StockClimateLogic.nudge(now, 0, -1)); true },
                CustomAccessibilityAction("Point down") { go(StockClimateLogic.nudge(now, 0, 1)); true },
                CustomAccessibilityAction("Point left") { go(StockClimateLogic.nudge(now, -1, 0)); true },
                CustomAccessibilityAction("Point right") { go(StockClimateLogic.nudge(now, 1, 0)); true },
            )
        }, contentAlignment = Alignment.Center) {
        // a layer of its own: a step of the rings draws these few circles again, not the page
        if (rings && knob is Knob.At) Spacer(Modifier.fillMaxSize().graphicsLayer().drawBehind { drawVentRings(ring, c.ink, place(), clock.value, line) })
        Box(Modifier.size(StockClimateLogic.KNOB.dp).graphicsLayer { val o = place(); translationX = o.x; translationY = o.y }, contentAlignment = Alignment.Center) {
            if (knob == Knob.Unknown && !grabbed) UnknownKnob(c)
            else StockPicture(StockPic.KNOB, StockClimateLogic.KNOB.dp, StockClimateLogic.KNOB.dp, on = knob != Knob.Closed || grabbed)
            if (display.remembered && !grabbed) Spacer(Modifier.fillMaxSize().drawBehind {
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                drawCircle(c.ink, size.minDimension / 2 - 6.dp.toPx(), alpha = .8f, style = Stroke(2.dp.toPx(), pathEffect = dash))
            })
            if (grabbed) Spacer(Modifier.fillMaxSize().drawBehind { drawCircle(c.ink, alpha = .09f) })
        }
    }
}

/** A vent the car didn't tell about: a faded disc with a question mark. It can still be dragged. */
@Composable
private fun UnknownKnob(c: StockColours) {
    Spacer(Modifier.fillMaxSize().drawBehind {
        drawCircle(c.control, alpha = .75f)
        drawCircle(c.knobRing, size.minDimension / 2 - 1.dp.toPx(), alpha = .45f, style = Stroke(2.dp.toPx()))
    })
    StockWord("?", c.ink, StockType.Section)
}

private fun DrawScope.drawVentRings(colour: Color, ink: Color, knob: Offset, ms: Long, line: Stroke) {
    val middle = Offset(size.width / 2, size.height / 2)
    // the vent itself: a small ring that stays
    drawVentRing(colour, ink, middle - Offset(0f, 4.dp.toPx()), 16f, 1f, line)
    if (ms < 0) for (t in StockClimateLogic.RINGS_AT_REST) drawVentRing(colour, ink, middle + knob * t, StockClimateLogic.ringRadius(t), 1f, line)
    else for (i in 0..2) {
        val t = StockClimateLogic.ringAt(i, ms)
        drawVentRing(colour, ink, middle + knob * t, StockClimateLogic.ringRadius(t), StockClimateLogic.ringAlpha(t), line)
    }
}

private fun DrawScope.drawVentRing(colour: Color, ink: Color, at: Offset, radius: Float, strength: Float, line: Stroke) {
    if (strength <= 0f) return
    val r = radius.dp.toPx()
    drawCircle(ink, r, at, alpha = .07f * strength)
    drawCircle(colour, r, at, alpha = strength, style = line)
}

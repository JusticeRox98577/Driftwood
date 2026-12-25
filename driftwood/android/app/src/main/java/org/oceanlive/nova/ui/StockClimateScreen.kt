package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.ui.StockClimateLogic.Foot
import org.oceanlive.nova.ui.StockClimateLogic.Head
import org.oceanlive.nova.voice.VoiceNav

/** The climate page's views: the stock page, what Driftwood adds to it, and the drivers' saved climates. */
internal enum class StockClimateView { PAGE, MORE, DRIVERS }

/**
 * The climate page of the Stock look: laid out as the page of the car's own launcher, with its glow, its seats and the
 * four electric vents. What Driftwood adds is behind the footer's "More" (ui/StockClimateMore.kt).
 *
 * Every state is the car's reading (icc/StockClimate.kt), so it is right after a press on the car's own buttons too; only
 * the seats show the level last sent first, until their reading was checked (StockClimateLogic.seat, rearSeat). The controls go out through ClimateActions and StockClimate only; one this car hasn't got is left out and its gap
 * closed, and a press that changed nothing says so. Without the vehicle-data bridge the page says so and shows no controls.
 */
@Composable
fun StockClimateScreen(bridge: Boolean?) {
    // Settings, Profile, "My climate" asked for the drivers' saved ones: this visit only, also when the car answers late
    val drivers = remember { StockClimateAsk.take() }
    if (bridge != true && !StockClimate.previewing) { StockClimateMessage(bridge); return }
    val r = rememberStockClimate()
    // MAX A/C and the two programs let go of the climate they remember once the owner changes it, as on the other climate screens
    LaunchedEffect(r) {
        ClimateActions.observe(ClimatePages.Readings(driverT = r.driverC, passengerT = r.passengerC, fan = r.fan, airflow = r.airflow, power = r.power,
            toggles = mapOf(Control.AC to r.ac, Control.RECIRC to r.recirc, Control.AUTO to r.auto, Control.FRONT_DEFROST to r.frontDefrost,
                Control.REAR_DEFROST to r.rearDefrost, Control.WHEEL_HEAT to r.wheel)))
    }
    var view by rememberSaveable { mutableStateOf(if (drivers) StockClimateView.DRIVERS else StockClimateView.PAGE) }
    StockClimateViews(r, view) { view = it }
}

@Composable
internal fun StockClimateViews(r: StockClimate.Readings, view: StockClimateView, onView: (StockClimateView) -> Unit) {
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(msg) { if (msg.isNotEmpty()) { delay(4_000); msg = "" } }
    val note: (String) -> Unit = remember { { msg = it } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // the page's own header shrinks with it; the others' is a low one on a low card (ui/StockMore.kt)
        val header = if (view == StockClimateView.PAGE) StockClimateLogic.fit(maxWidth.value, maxHeight.value).let { it.header * it.scale }
            else if (maxHeight >= 560.dp) 120f else 68f
        when (view) {
            StockClimateView.PAGE -> StockClimatePage(r, note) { onView(StockClimateView.MORE) }
            StockClimateView.MORE -> StockClimateMore(r, note, onBack = { onView(StockClimateView.PAGE) }) { onView(StockClimateView.DRIVERS) }
            StockClimateView.DRIVERS -> StockClimateDrivers { onView(StockClimateView.MORE) }
        }
        if (msg.isNotEmpty()) Note(msg, Modifier.align(Alignment.TopCenter).padding(top = (header + 4).dp))
    }
}

/** What a press came to when it didn't go through: a line under the header (two on a narrow page), for four seconds. */
@Composable
private fun Note(text: String, modifier: Modifier) {
    val c = Stock.colours
    Text(text, modifier.widthIn(max = 1000.dp).background(c.ground, RoundedCornerShape(18.dp)).padding(horizontal = 20.dp, vertical = 5.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, color = c.ink, fontFamily = Body, fontSize = StockType.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** What the page has once the car answers, for the page without the car's picture of its dashboard. */
private val CLIMATE_TO_COME = listOf(
    "Temperature" to "Yours and the passenger's, on the lower screen too",
    "Fan, A/C and AUTO" to "And fresh air or the cabin's own",
    "Air" to "To the face, the feet or the windshield; drag a vent's fan to point it",
    "Defrost" to "Front and rear, each with a key of its own",
    "Seats and wheel" to "Seat heat in three levels, and a warm steering wheel",
    "Warm me up, Clear the windows" to "Ten minutes each, then your climate comes back",
    "Your own climate" to "Saved for each driver, back with one tap",
    "Dog mode" to "In Park, while a pet waits in the car",
    "By voice" to "Set it to 70, defrost the front, warm up my seat",
)

/**
 * The page while the car can't be asked: its dashboard and seats stand there without a control on them, over them why (where
 * no picture of them can be had, under it what the page will have), and in the footer what helps. Scaled like the page itself.
 */
@Composable
internal fun StockClimateMessage(bridge: Boolean?) {
    val c = Stock.colours
    val context = LocalContext.current
    val toast = LocalToast.current
    val openTab = LocalOpenTab.current
    val rhd by DriveSide.flow(context).collectAsState()
    // Fisker's own climate page, where its launcher is still there
    val fisker by produceState(false) { value = withContext(Dispatchers.IO) { runCatching { BackButtonService.fiskerOpenable(context) }.getOrDefault(false) } }
    val cabin = rememberCabinPicture()
    val title = if (bridge == null) "Looking for the car's climate" else "The car's climate can't be reached"
    val line = if (bridge == null) "One moment" else "It needs the vehicle-data bridge, which isn't answering yet"
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val outer = LocalDensity.current
        val scale = StockClimateLogic.scale(maxWidth.value, maxHeight.value)
        val corner = (20f / scale).dp
        CompositionLocalProvider(LocalDensity provides Density(outer.density * scale, outer.fontScale)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(StockClimateLogic.HEADER.dp).background(c.card, RoundedCornerShape(topStart = corner, topEnd = corner)), contentAlignment = Alignment.Center) {
                    StockHeading("Climate")
                }
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                    if (!cabin) Column(Modifier.width(StockClimateLogic.W.dp).padding(start = 30.dp, end = 30.dp, top = 24.dp)) { StockToCome(title, line, CLIMATE_TO_COME, StockPic.CLIMATE) }
                    else Box(Modifier.size(StockClimateLogic.W.dp, StockClimateLogic.BODY.dp)) {
                        // where the page has them (Cabin)
                        StockPicture(StockPic.SEATS, 1151.dp, 388.dp, Modifier.stockAt(0f, 478f, 1151f, 388f), mirror = rhd == true)
                        StockPicture(StockPic.DASH, 1045.dp, 336.dp, Modifier.stockAt(53f, 186f, 1045f, 336f), mirror = rhd == true)
                        Column(Modifier.fillMaxWidth().padding(top = 52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            StockHeading(title)
                            StockLine(line, Modifier.padding(top = 10.dp))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(StockClimateLogic.FOOTER.dp).background(c.footer, RoundedCornerShape(bottomStart = corner, bottomEnd = corner)),
                    horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    StockButton("What it is, in Help") { VoiceNav.open(Tab.SETTINGS, "help"); openTab(Tab.SETTINGS) }
                    if (fisker) StockButton("Open Fisker's climate") {
                        if (!BackButtonService.openFiskerClimate() && !openFiskerApp(context)) toast("Fisker's app didn't open")
                    }
                }
            }
        }
    }
}

/**
 * The stock page. Everything inside is written in the page's own dp: the density under it is scaled as a whole
 * ([StockClimateLogic.fit]), so pictures, words and touches all shrink together on a smaller card; on a low one the dash
 * and the seats shrink more than the keys round them, so that all of it is in view.
 */
@Composable
private fun StockClimatePage(r: StockClimate.Readings, note: (String) -> Unit, onMore: () -> Unit) {
    val c = Stock.colours
    val rhd by DriveSide.flow(LocalContext.current).collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fit = remember(maxWidth, maxHeight) { StockClimateLogic.fit(maxWidth.value, maxHeight.value) }
        val scale = fit.scale
        val outer = LocalDensity.current
        val inner = remember(outer, scale) { Density(outer.density * scale, outer.fontScale) }
        val stage = remember(outer, fit) { Density(outer.density * fit.stage, outer.fontScale) }
        // a low card has no room for the line about what is new: it is said once, when the car has told what it has
        val offers by StockClimate.offers.collectAsState()
        val context = LocalContext.current
        val answered = r.power != null || r.fan != null
        LaunchedEffect(fit.low, answered, offers) {
            if (!answered) return@LaunchedEffect
            if (fit.low) delay(NEWS_AFTER_MS)
            StockClimateNews.take(context, offers)?.let { if (fit.low) note(it) }
        }
        CompositionLocalProvider(LocalDensity provides inner) {
            // the card's own corners stay as round as every other card's
            val corner = (20f / scale).dp
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(fit.header.dp).background(c.card, RoundedCornerShape(topStart = corner, topEnd = corner)),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.requiredSize(StockClimateLogic.W.dp, StockClimateLogic.HEADER.dp)) { Header(r, note) }
                }
                val scroll = rememberScrollState()
                // nothing painted behind it: the card it lies on has the body's colour
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    // a plain rectangle, not a rounded one: the seats run on under the footer
                    if (!fit.low) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(StockClimateLogic.W.dp, StockClimateLogic.BODY.dp).clipToBounds()) {
                            Cabin(r, rhd == true, fit.stage, note)
                            Pills(r, rhd == true, note)
                        }
                    }
                    else Box(Modifier.fillMaxSize().clipToBounds().then(if (fit.scrolls) Modifier.verticalScroll(scroll) else Modifier), contentAlignment = Alignment.TopCenter) {
                        // the dash and seats, their upper part under the pills' line, where only the windshield's glow is
                        CompositionLocalProvider(LocalDensity provides stage) {
                            val pills = StockClimateLogic.PILLS_LOW * fit.scale / fit.stage
                            Box(Modifier.requiredWidth(StockClimateLogic.W.dp).height((pills + StockClimateLogic.STAGE_H).dp)) {
                                Box(Modifier.absoluteOffset(y = (pills - StockClimateLogic.STAGE_TOP).dp).wrapContentHeight(Alignment.Top, unbounded = true)
                                    .size(StockClimateLogic.W.dp, StockClimateLogic.BODY.dp)) {
                                    Cabin(r, rhd == true, fit.stage, note)
                                }
                            }
                        }
                        Box(Modifier.absoluteOffset(y = (-30).dp).requiredSize(StockClimateLogic.W.dp, 140.dp)) { Pills(r, rhd == true, note) }
                    }
                    // there is more of the page below
                    if (fit.scrolls) Box(Modifier.align(Alignment.CenterEnd).size(12.dp, 240.dp).graphicsLayer().drawBehind {
                        val h = size.height * .4f
                        val at = if (scroll.maxValue > 0) scroll.value.toFloat() / scroll.maxValue else 0f
                        drawRoundRect(c.secondary, Offset(0f, (size.height - h) * at), Size(5.dp.toPx(), h), CornerRadius(3.dp.toPx()))
                    })
                }
                Box(Modifier.fillMaxWidth().height(fit.footer.dp).background(c.footer, RoundedCornerShape(bottomStart = corner, bottomEnd = corner)),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.requiredSize(StockClimateLogic.W.dp, StockClimateLogic.FOOTER.dp)) { Footer(r, note, news = !fit.low, onMore) }
                }
            }
        }
    }
}

/** A press on one of Driftwood's confirmed climate controls; [note] hears about it only when it failed. */
internal fun stockPress(c: Control, value: Int, label: String, note: (String) -> Unit) = ClimateActions.send(c, value) { r ->
    stockFailed(label, note)(r)
    StockClimate.soon()
}

internal fun stockFailed(label: String, note: (String) -> Unit): (VhalBridge.Result) -> Unit = { r -> if (r is VhalBridge.Result.Err) note("$label: ${r.message}") }

@Composable
private fun Header(r: StockClimate.Readings, note: (String) -> Unit) {
    val offers by StockClimate.offers.collectAsState()
    for ((key, x) in remember(offers) { StockClimateLogic.header(offers) }) {
        StockHeadKey(key, stockHeadOn(key, r), Modifier.stockAt(x - 90.5f, 0f, 181f, StockClimateLogic.HEADER)) { stockHeadPress(key, r, note) }
    }
}

/** What a header key, here and on Home, shows; null: not known. */
internal fun stockHeadOn(key: Head, r: StockClimate.Readings): Boolean? = when (key) {
    Head.POWER -> StockClimate.runs(r.power, r.fan, r.ac)
    Head.SYNC -> r.sync
    Head.AC -> r.ac
    Head.AUTO -> r.auto
    Head.RECIRC -> r.recirc
}

/**
 * What a tap on a header key sends: power and SYNC as the other state than the one shown, and nothing while that isn't
 * known; the others as the toggle the car knows. Returns whether something went on its way.
 */
internal fun stockHeadPress(key: Head, r: StockClimate.Readings, note: (String) -> Unit): Boolean {
    val on = stockHeadOn(key, r)
    if (on == null && (key == Head.POWER || key == Head.SYNC)) { note("${key.label}: ${StockClimate.NOT_READ}"); StockClimate.soon(); return false }
    when (key) {
        Head.POWER -> StockClimate.power(on != true, stockFailed(key.label, note))
        Head.SYNC -> StockClimate.sync(on != true, stockFailed(key.label, note))
        Head.AC -> stockPress(Control.AC, 1, key.label, note)
        Head.AUTO -> stockPress(Control.AUTO, 1, key.label, note)
        Head.RECIRC -> stockPress(Control.RECIRC, 1, key.label, note)
    }
    return true
}

/** The line over the dash: the wheel's heat and the air directions. */
@Composable
private fun Pills(r: StockClimate.Readings, rhd: Boolean, note: (String) -> Unit) {
    // the wheel's key is on the driver's side
    StockWheelKey(r.wheel, Modifier.stockAt(if (rhd) 834f else 176f, 40f, 141f, 70f)) { stockPress(Control.WHEEL_HEAT, 1, "Wheel heat", note) }
    val defrost = r.frontDefrost == true
    StockAirPill(StockClimateLogic.pill(r.airflow, r.frontDefrost), defrost, defrost || r.airflow != null, Modifier.stockAt(if (rhd) 174f else 357f, 40f, 620f, 70f)) { i ->
        // the defrost ends first, as on the stock page; on its own tab that is all
        StockClimate.airflow(StockClimateLogic.PILL[i].takeIf { !defrost || i != StockClimateLogic.PILL.lastIndex }, stockFailed("Airflow", note))
    }
}

/** The middle of the page, from the back to the front: the seats, the glow, the dash, the vents, the seat keys. [stage]: its scale. */
@Composable
private fun Cabin(r: StockClimate.Readings, rhd: Boolean, stage: Float, note: (String) -> Unit) {
    val day = Themes.current.palette.light
    val off = StockClimate.off(r.power, r.fan, r.ac)
    val air = StockClimateLogic.glow(off, r.fan, r.airflow, r.frontDefrost)
    val clock = rememberGlowClock(StockClimateLogic.moves(LocalMotion.current, air, r.fan))
    // each side of the car has its own temperature; the vents and clouds are named by where they are, the seats by who sits there
    val leftC = if (rhd) r.passengerC else r.driverC
    val rightC = if (rhd) r.driverC else r.passengerC
    fun cloud(celsius: Double?) = if (celsius == null) Stock.glowUnknown(day) else Stock.glow(celsius, day)
    fun ring(celsius: Double?) = if (celsius == null) Stock.ringUnknown else Stock.ring(celsius)

    StockPicture(StockPic.SEATS, 1151.dp, 388.dp, Modifier.stockAt(0f, 478f, 1151f, 388f), mirror = rhd)
    if (air.window) StockCloud(AirCloud.WINDOW, cloud(StockClimateLogic.windowTemp(leftC, rightC)), clock)
    if (air.feet) {
        StockCloud(AirCloud.FEET_LEFT, cloud(leftC), clock)
        StockCloud(AirCloud.FEET_RIGHT, cloud(rightC), clock)
    }
    StockPicture(StockPic.DASH, 1045.dp, 336.dp, Modifier.stockAt(53f, 186f, 1045f, 336f), mirror = rhd)

    if (StockClimateLogic.knobs(off, r.airflow, r.frontDefrost)) for (v in StockClimate.Vent.entries) {
        val left = v == StockClimate.Vent.LEFT || v == StockClimate.Vent.MID_LEFT
        StockVentKnob(v, r.vents[v], ring(if (left) leftC else rightC), air.vents, clock,
            Modifier.stockAt(StockClimateLogic.VENT_X.getValue(v) - StockClimateLogic.FIELD_W / 2, 170f, StockClimateLogic.FIELD_W, StockClimateLogic.FIELD_H), note)
    }

    // from the level last sent, as on Driftwood's other climate screens, else the car's reading, else as off: a tap starts at 3
    val sent by ClimateActions.seats.collectAsState()
    for (left in listOf(true, false)) {
        val driver = left != rhd
        val level = StockClimateLogic.seat(r, driver, sent)
        val t = StockClimateLogic.touch(100f, stage)
        SeatHeat(left, if (driver) "Driver" else "Passenger", level, Modifier.stockAt((if (left) 289f else 861f) - t / 2, 666f - t / 2, t, t), note,
            next = ClimatePages::seatNext) { l, done -> StockClimate.frontSeat(driver, l, done) }
    }
}

/** A seat's key with the level [read] from the car, or for a moment the one just sent ([StockSeatHold]); [send] hears the next one. */
@Composable
private fun SeatHeat(left: Boolean, who: String, read: Int?, modifier: Modifier, note: (String) -> Unit, next: (Int?) -> Int?,
                     send: (Int, (VhalBridge.Result) -> Unit) -> Unit) {
    val hold = remember { StockSeatHold() }
    LaunchedEffect(read) { hold.follow(read) }
    val held = hold.sent
    if (held != null) LaunchedEffect(held) { delay(StockClimateLogic.HOLD_MS); hold.drop(held) }
    StockSeatKey(left, who, hold.shown(read), modifier) {
        val level = hold.tap(read, next)
        if (level == null) note("$who seat heat isn't read yet")
        else send(level) { r -> if (r is VhalBridge.Result.Err) hold.drop(level); stockFailed("$who seat heat", note)(r) }
    }
}

@Composable
private fun Footer(r: StockClimate.Readings, note: (String) -> Unit, news: Boolean, onMore: () -> Unit) {
    // a car without rear seat heat or without the rear panel says so by its readings: no keys for them
    val has by StockClimate.offers.collectAsState()
    val sent by StockClimate.rearSeats.collectAsState()
    if (news) StockClimateLogic.news(has)?.let { StockLine(it, Modifier.fillMaxWidth().absoluteOffset(y = NEWS_Y.dp), NovaColors.Muted, TextAlign.Center, small = true) }
    for ((key, x) in StockClimateLogic.footer(has.rearLeft, has.rearLock, has.rearRight)) when (key) {
        Foot.REAR_LEFT, Foot.REAR_RIGHT -> {
            val left = key == Foot.REAR_LEFT
            val level = StockClimateLogic.rearSeat(r, left, sent)
            val label = if (left) "Rear left" else "Rear right"
            SeatHeat(left, label, level, Modifier.stockAt(x - 50f, 32f, 100f, 100f), note, StockClimateLogic::seatNext) { l, done -> StockClimate.rearSeat(left, l, done) }
        }
        Foot.LOCK -> StockRearLock(r.rearLocked, Modifier.stockAt(x - 50f, 30f, 100f, 100f)) {
            StockClimate.rearLock(r.rearLocked?.not(), stockFailed("Rear panel lock", note))
        }
        Foot.MORE -> StockMoreKey(Modifier.absoluteOffset((x - 50f).dp, 30.dp), onMore)
    }
}

/** The line about what is new, under the footer's keys. */
private const val NEWS_Y = 134f
/** The rear seats and the rear panel are read a moment after the rest. */
private const val NEWS_AFTER_MS = 2_500L

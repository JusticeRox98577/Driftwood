package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ClimateActions
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VhalBridge

/**
 * How Home's climate card lies in its height (pure, for the tests), in dp at the card's own size on the car, 485 x 717:
 * the temperatures over the front seats, the seats under them, a key in each. A smaller card shows all of it smaller, and
 * one too small for that the front seats alone; a higher one has the rest of its height over, between and under them.
 */
internal object StockHomeClimate {
    private const val W = 485f
    /** The picture's own size, with the seats' middles left and right of its middle, and how far down they are. */
    const val SEATS_W = 532f
    const val SEATS_H = 577f
    private const val FRONT_X = 124.5f
    private const val FRONT_Y = 85f
    private const val REAR_X = 119f
    private const val REAR_Y = 393f
    /** The front seats alone end here. */
    private const val FRONT_END = 285f
    /** The picture on the card. */
    private const val PICTURE = .88f
    const val TEMPS = 80f
    const val KEY = 92f
    /** The least room over, between and under the two. */
    private const val AIR = 24f
    /** Below this all four keys get too small for a finger. */
    private const val SMALL = .72f
    /** A wider and higher card (the turned screen's) shows all of it a little larger. */
    private const val SCALE_MOST = 1.3f

    /** [scale] of everything; then in the scaled dp: [gap] over the temperatures, between and under, [seats] the height of what is seen of the picture. */
    data class Lay(val scale: Float, val gap: Float, val rear: Boolean, val seats: Float) {
        val pictureW: Float get() = SEATS_W * PICTURE
        val pictureH: Float get() = SEATS_H * PICTURE
        /** The middle of a seat's key from the picture's middle and top. */
        fun x(rear: Boolean): Float = (if (rear) REAR_X else FRONT_X) * PICTURE
        fun y(rear: Boolean): Float = (if (rear) REAR_Y else FRONT_Y) * PICTURE
    }

    fun of(w: Float, h: Float): Lay {
        fun high(rear: Boolean) = (if (rear) SEATS_H else FRONT_END) * PICTURE
        fun fits(rear: Boolean) = minOf(SCALE_MOST, w / W, h / (TEMPS + high(rear) + 3 * AIR)).coerceAtLeast(.3f)
        val all = fits(true); val front = fits(false)
        val rear = all >= SMALL || front <= all
        val scale = if (rear) all else front
        return Lay(scale, ((h / scale - TEMPS - high(rear)) / 3).coerceAtLeast(0f), rear, high(rear))
    }
}

/**
 * Home's climate card of the Stock look, after the stock home page: both set temperatures, and under them the cabin from
 * above with each seat's heat in it. Lit while the climate runs. A tap beside the seats opens the climate page ([onOpen]).
 * Every state is the car's reading; a rear seat without heat has no key.
 */
@Composable
fun StockHomeClimateCard(modifier: Modifier = Modifier, bridge: Boolean? = rememberClimateBridge(), onOpen: () -> Unit) {
    val c = Stock.colours
    val r = rememberStockClimate()
    val rhd = DriveSide.flow(LocalContext.current).collectAsState().value == true
    // a press that didn't go through: said at the top of the screen, the card has no room for words
    val toast = LocalToast.current
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(msg) { if (msg.isNotEmpty()) { toast(msg); msg = "" } }
    val note: (String) -> Unit = remember { { msg = it } }
    val context = LocalContext.current
    val runs = StockClimate.runs(r.power, r.fan, r.ac)
    val lit = runs == true && bridge != false

    BoxWithConstraints(modifier.background(if (lit) c.on else c.card, RoundedCornerShape(20.dp)).stockTap(label = "Open climate", onClick = onOpen)
        .semantics { contentDescription = "Climate, ${stockState(runs)}" }) {
        val offers by StockClimate.offers.collectAsState()
        val lay = StockHomeClimate.of(maxWidth.value, maxHeight.value)
        val outer = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides remember(outer, lay.scale) { Density(outer.density * lay.scale, outer.fontScale) }) {
            // nothing to show and nothing to press: what is missing, and the page that says what it needs
            if (bridge == false) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StockBlank(StockPic.CLIMATE, "Climate", "The car's climate isn't answering yet", button = "Why", onClick = onOpen)
            }
            else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(lay.gap.dp))
                Temperatures(r, rhd, lay.x(rear = false), if (lit) c.onKey else c.ink)
                Spacer(Modifier.height(lay.gap.dp))
                Box(Modifier.requiredSize(lay.pictureW.dp, lay.seats.dp)) {
                    Box(Modifier.fillMaxSize().clipToBounds()) {
                        StockPicture(StockPic.HOME_SEATS, lay.pictureW.dp, lay.pictureH.dp, Modifier.wrapContentHeight(Alignment.Top, unbounded = true))
                    }
                    fun at(left: Boolean, rear: Boolean) = Modifier.absoluteOffset(((lay.pictureW - StockHomeClimate.KEY) / 2 + (if (left) -1 else 1) * lay.x(rear)).dp,
                        (lay.y(rear) - StockHomeClimate.KEY / 2).dp).size(StockHomeClimate.KEY.dp)
                    val front by ClimateActions.seats.collectAsState()
                    val back by StockClimate.rearSeats.collectAsState()
                    for (left in listOf(true, false)) {
                        val driver = left != rhd
                        SeatHeat(left, if (driver) "Driver" else "Passenger", StockClimateLogic.seat(r, driver, front), at(left, rear = false), note,
                            next = ClimatePages::seatNext) { l, done -> StockClimate.frontSeat(driver, l, done) }
                        if (lay.rear && (if (left) offers.rearLeft else offers.rearRight))
                            SeatHeat(left, if (left) "Rear left" else "Rear right", StockClimateLogic.rearSeat(r, left, back), at(left, rear = true), note,
                                StockClimateLogic::seatNext) { l, done ->
                                StockClimate.rearSeat(left, l, done)
                                StockClimateNews.take(context, StockClimateNews.seats(StockClimate.offers.value))?.let(toast)
                            }
                    }
                }
            }
        }
    }
}

/** Both sides' set temperatures, each over its front seat, [x] from the middle. */
@Composable
private fun Temperatures(r: StockClimate.Readings, rhd: Boolean, x: Float, ink: Color) {
    val f = cabinFahrenheit()
    Row(Modifier.requiredSize((4 * x).dp, StockHomeClimate.TEMPS.dp), verticalAlignment = Alignment.CenterVertically) {
        for (left in listOf(true, false)) {
            val driver = left != rhd
            Temperature(if (driver) "Driver" else "Passenger", if (driver) r.driverC else r.passengerC, f, ink, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Temperature(who: String, celsius: Double?, fahrenheit: Boolean, ink: Color, modifier: Modifier) {
    val text = ClimateControl.tempDisplay(celsius, fahrenheit)
    Text(text, modifier.then(if (celsius == null) Modifier.alpha(.5f) else Modifier).semantics { contentDescription = if (celsius == null) "$who temperature not known" else "$who $text" },
        color = ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 64.sp, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
}

/** Whether the car's climate can be reached: asked off the main thread until it answers, as the climate page does. */
@Composable
private fun rememberClimateBridge(): Boolean? {
    if (StockClimate.previewing) return true
    var there by remember { mutableStateOf(VhalBridge.availableCached()) }
    WhileShown {
        while (true) {
            there = withContext(Dispatchers.IO) { VhalBridge.available() }
            if (there == true) break
            delay(bridgeWait(3_000))
        }
    }
    return there
}

package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.ui.StockClimateLogic.Head

/**
 * How Home's climate card shares out its height (pure, for the tests), in dp at the card's own size on the car, 485 x 717:
 * the power key, the temperatures, the two rows of keys and the room between them. A card up to that size is the stock
 * one, a lower one all of it smaller; in a taller one the room between stops at [MOST] and the keys take what is left, as
 * they do where this build has no power key, whose place closes.
 */
internal object StockHomeClimate {
    private const val W = 485f
    private const val H = 560f
    private const val KEY = 125f
    private const val POWER = 110f
    private const val TEMPS = 130f
    /** Under the keys, and between their two rows. */
    const val FOOT = 25f
    const val BETWEEN = 20f
    /** The most room over, under and between the power key and the temperatures. */
    const val MOST = 88f
    /** A key this high still looks like a key. */
    private const val KEY_MOST = 260f
    /** A wider and higher card (the turned screen's) shows all of it a little larger. */
    private const val SCALE_MOST = 1.3f

    /** [scale] of everything; then in the scaled dp: [top] over the first thing, [mid] under the power key, [low] under the temperatures, [key] each row's height. */
    data class Lay(val scale: Float, val top: Float, val mid: Float, val low: Float, val key: Float)

    fun of(w: Float, h: Float, power: Boolean): Lay {
        val scale = minOf(SCALE_MOST, w / W, h / H).coerceAtLeast(.3f)
        val rest = h / scale - TEMPS - FOOT - BETWEEN - 2 * KEY - if (power) POWER else 0f
        // the stock card's own shares: .9 over the power key, .84 under it, .3 under the numbers
        val shares = if (power) floatArrayOf(.9f, .84f, .3f) else floatArrayOf(.55f, 0f, .45f)
        val all = shares.sum()
        val gaps = shares.map { (rest * it / all).coerceIn(0f, MOST) }
        val key = (KEY + (rest - gaps.sum()) / 2).coerceIn(KEY, KEY_MOST)
        // what even the largest keys leave goes over and under everything
        val over = ((h / scale - TEMPS - FOOT - BETWEEN - 2 * key - (if (power) POWER else 0f) - gaps.sum()) / 2).coerceAtLeast(0f)
        return Lay(scale, gaps[0] + over, gaps[1], gaps[2] + over, key)
    }
}

/**
 * Home's climate card of the Stock look, after the stock home page: the power key, both set temperatures over their glow
 * (one in the middle while SYNC is on), and AUTO, SYNC, recirculation and A/C at the foot. A tap beside the keys opens
 * the climate page ([onOpen]). Every state is the car's reading; a key this car hasn't got leaves no gap.
 */
@Composable
fun StockHomeClimateCard(modifier: Modifier = Modifier, bridge: Boolean? = rememberClimateBridge(), onOpen: () -> Unit) {
    val c = Stock.colours
    val r = rememberStockClimate()
    val rhd by DriveSide.flow(LocalContext.current).collectAsState()
    // a press that didn't go through: said at the top of the screen, the card has no room for words
    val toast = LocalToast.current
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(msg) { if (msg.isNotEmpty()) { toast(msg); msg = "" } }
    val note: (String) -> Unit = remember { { msg = it } }
    val context = LocalContext.current
    fun tap(k: Head) {
        if (stockHeadPress(k, r, note) && (k == Head.POWER || k == Head.SYNC)) StockClimateNews.take(context, StockClimateNews.keys(StockClimate.offers.value))?.let(toast)
    }

    BoxWithConstraints(modifier.background(c.card, RoundedCornerShape(20.dp)).stockTap(label = "Open climate", onClick = onOpen)
        .semantics { contentDescription = "Climate" }) {
        val offers by StockClimate.offers.collectAsState()
        val power = offers.power
        val runs = stockHeadOn(Head.POWER, r)
        val lay = StockHomeClimate.of(maxWidth.value, maxHeight.value, power)
        val scale = lay.scale
        val outer = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides remember(outer, scale) { Density(outer.density * scale, outer.fontScale) }) {
            // nothing to show and nothing to press: what is missing, and the page that says what it needs
            if (bridge == false) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StockBlank(StockPic.CLIMATE, "Climate", "The car's climate isn't answering yet", button = "Why", onClick = onOpen)
            }
            else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(lay.top.dp))
                if (power) Box(Modifier.press { tap(Head.POWER) }
                    .semantics { contentDescription = "Climate, ${stockState(runs)}" }) {
                    StockPicture(StockPic.POWER, 110.dp, 110.dp, if (runs == null) Modifier.alpha(.5f) else Modifier, on = runs == true)
                }
                Spacer(Modifier.height(lay.mid.dp))
                Temperatures(r, rhd == true)
                Spacer(Modifier.height(lay.low.dp))
                Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = StockHomeClimate.FOOT.dp), verticalArrangement = Arrangement.spacedBy(StockHomeClimate.BETWEEN.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(19.dp)) {
                        for (k in listOf(Head.AUTO, Head.SYNC, Head.RECIRC)) if (k != Head.SYNC || offers.sync)
                            HomeKey(k, stockHeadOn(k, r), Modifier.weight(1f).height(lay.key.dp)) { tap(k) }
                    }
                    HomeKey(Head.AC, r.ac, Modifier.fillMaxWidth().height(lay.key.dp)) { tap(Head.AC) }
                }
            }
        }
    }
}

/** One of the card's keys: periwinkle while it is on, grey while off, half faded while not known. */
@Composable
private fun HomeKey(key: Head, on: Boolean?, modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    // by day the card and the usual key are the same grey: a step darker, as the page's body
    val off = if (c === Stock.Night) c.control else c.body
    Box(modifier.press(onClick = onClick).background(if (on == true) c.homeOn else off, RoundedCornerShape(20.dp))
        .semantics { contentDescription = "${key.label}, ${stockState(on)}" }, contentAlignment = Alignment.Center) {
        val faded = if (on == null) Modifier.alpha(.5f) else Modifier
        // by day the picture is black; on a lit key everything is white
        if (key == Head.RECIRC) StockPicture(StockPic.RECIRC, 44.dp, 30.dp, faded, on = on == true, white = on == true)
        else Text(key.label, faded, color = if (on == true) c.onKey else c.ink, fontFamily = Display, fontWeight = FontWeight.Bold,
            fontSize = stockHeading(StockType.Title), maxLines = 1, softWrap = false)
    }
}

/** Both sides' set temperatures, each over a glow in its colour; one for both while the car reads them as linked. */
@Composable
private fun Temperatures(r: StockClimate.Readings, rhd: Boolean) {
    val f = cabinFahrenheit()
    val lit = !StockClimate.off(r.power, r.fan, r.ac) && r.fan != 0
    val leftC = if (rhd) r.passengerC else r.driverC
    val rightC = if (rhd) r.driverC else r.passengerC
    // the glows reach over the numbers' line, but not over the card's sides
    Box(Modifier.fillMaxWidth().height(130.dp).drawWithContent { clipRect(top = -size.height, bottom = 2 * size.height) { this@drawWithContent.drawContent() } }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val half = maxWidth / 2
            if (lit) {
                if (leftC != null) Glow(StockPic.HOME_GLOW_LEFT, leftC, half, Modifier.align(Alignment.CenterStart))
                if (rightC != null) Glow(StockPic.HOME_GLOW_RIGHT, rightC, half, Modifier.align(Alignment.CenterEnd))
            }
        }
        if (r.sync == true) Temperature("Both sides", r.driverC ?: r.passengerC, f, Modifier.fillMaxWidth().align(Alignment.Center))
        else Row(Modifier.fillMaxWidth().align(Alignment.Center)) {
            Temperature(if (rhd) "Passenger" else "Driver", leftC, f, Modifier.weight(1f))
            Temperature(if (rhd) "Driver" else "Passenger", rightC, f, Modifier.weight(1f))
        }
    }
}

/** Twice as high as the line of numbers it glows behind. */
@Composable
private fun Glow(pic: StockPic, celsius: Double, width: Dp, modifier: Modifier) =
    Box(modifier.size(width, 130.dp), contentAlignment = Alignment.Center) {
        StockPicture(pic, width, 260.dp, Modifier.requiredSize(width, 260.dp), tint = Stock.glow(celsius, Themes.current.palette.light))
    }

@Composable
private fun Temperature(who: String, celsius: Double?, fahrenheit: Boolean, modifier: Modifier) {
    val text = ClimateControl.tempDisplay(celsius, fahrenheit)
    Text(text, modifier.then(if (celsius == null) Modifier.alpha(.5f) else Modifier).semantics { contentDescription = if (celsius == null) "$who temperature not known" else "$who $text" },
        color = Stock.colours.ink, fontFamily = Body, fontWeight = FontWeight.Normal,
        // "21.5°" is a third longer than the "70°" the stock size is made for
        fontSize = if (text.length > 4) 70.sp else StockType.Temp, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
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

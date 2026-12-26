package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.voice.VoiceNav

/**
 * The Stock look keeps every page as plain as the stock one; what Driftwood adds sits behind one square key at the
 * page's foot, "More": the first tap. An extra there works right away or opens its own page: the second. Nothing is a
 * third tap away.
 */
data class StockExtra(
    val title: String,
    /** One short plain line. */
    val line: String,
    /** The page it opens. */
    val tab: Tab,
    /** A part of that page (Battery's History and Details; [StockMore.ALL]: the whole page Driftwood has for it); null: the page. */
    val page: String? = null,
    val button: String = "Open",
)

/** Pure: what is behind each page's "More" (StockLookTest). Climate has its own (ui/StockClimateScreen.kt). */
object StockMore {
    /** Car's "Cameras" opens a camera over everything, not a page ([StockCameraKeys]). */
    const val CAMERAS = "cameras"
    /** Car's whole page, as the other looks show it. */
    const val ALL = "all"
    /** Car's health page (ui/CarHealthPage.kt). */
    const val HEALTH = "health"
    /** Home's "Files from your phone": its own screen (ui/SendToCarActivity.kt). */
    const val SEND = "send"
    /** The "More" of Home and of Media, asked for from elsewhere (Home and Work, the sleep timer: ui/SettingsIndex.kt). */
    const val MORE = "more"

    /** Apps' "Arrange": in Park only, a page of its own (ui/AppsArrange.kt). */
    val ARRANGE = StockExtra("Your apps first", "Star the ones you use, hide the rest", Tab.APPS, "arrange", "Arrange")

    /** Battery's cheap hours (ui/OffPeakPage.kt). */
    val OFF_PEAK = StockExtra("Charge in the cheap hours", "Lets the car wait for your night rate", Tab.BATTERY, "cheap", "Set up")
    /** The car's sound, behind Media's "More" (ui/SoundPage.kt), where it can be set. */
    val SOUND = StockExtra("Sound", "Equalizer, and where it plays", Tab.MEDIA, "sound", "Adjust")
    /** Parts that the page's card draws itself; the others are Battery's and Car's own pages, which take the request. */
    private val OWN = setOf(ARRANGE, OFF_PEAK, SOUND)
    fun own(e: StockExtra): Boolean = e in OWN

    private val CHARGERS = StockExtra("Chargers", "Fast chargers near you", Tab.CHARGE)
    private val PLANNER = StockExtra("Trip planner", "A route with its charging stops", Tab.ROUTE)
    val ENERGY = StockExtra("Energy", "Range, battery and driving history", Tab.BATTERY, "energy")
    val TRIPS = StockExtra("Trips", "Where you drove, and what it used", Tab.BATTERY, "trips")
    private val ROAD = StockExtra("Road view", "The lanes and cars around you", Tab.ROAD)
    private val CAMERAS_PAGE = StockExtra("Cameras", camerasLine(false), Tab.CAR, CAMERAS)
    val HEALTH_PAGE = StockExtra("Car health", "Broken lights, brake pads and the next service", Tab.CAR, HEALTH)
    val DASH = StockExtra("Battery dashboard", "Every reading of the battery", Tab.BATTERY, "dash")
    val V12 = StockExtra("12 V battery", "The small battery that wakes the car", Tab.BATTERY, "details")

    private val table: Map<Tab, List<StockExtra>> = mapOf(
        Tab.HOME to listOf(TRIPS, CHARGERS, PLANNER, ROAD, CAMERAS_PAGE, StockExtra("Files from your phone", "Sends a file to this screen", Tab.HOME, SEND),
            StockExtra("Help", "Every page and setting explained", Tab.SETTINGS, "help")),
        Tab.MEDIA to listOf(StockExtra("Watch", "Video while you are parked", Tab.WATCH)),
        Tab.BATTERY to listOf(CHARGERS, PLANNER, V12, TRIPS, DASH, ENERGY),
        Tab.APPS to listOf(ARRANGE, StockExtra("Store", "Apps for your car", Tab.STORE)),
        Tab.CAR to listOf(HEALTH_PAGE, StockExtra("Status", "How your car is doing", Tab.STATUS), CAMERAS_PAGE,
            StockExtra("Car data", "Everything the car reports", Tab.CAR, ALL), ROAD),
    )

    /**
     * The pages that show their extras themselves: with a few plain things alone their card would stay half empty, and all
     * of it fits there. They have no "More", but Media's, which has the songs played last (ui/PlayedPage.kt).
     */
    val OPEN = setOf(Tab.BATTERY, Tab.CAR, Tab.MEDIA, Tab.APPS)

    /** The extras behind "More" on [first]'s page, of the pages offered here ([tabs]). None: the page has no key. */
    fun of(first: Tab, tabs: Collection<Tab>): List<StockExtra> = table[first].orEmpty().filter { it.tab in tabs }

    /**
     * The page whose "More" leads to [tab] and that its back arrow returns to; null for a page of its own, and when
     * that page isn't offered here (the owner hid it: then [tab] is a page of its own).
     */
    fun behind(tab: Tab, tabs: Collection<Tab>): Tab? = when (tab) {
        Tab.WATCH -> Tab.MEDIA
        Tab.STORE -> Tab.APPS
        Tab.CHARGE, Tab.ROUTE -> Tab.BATTERY
        Tab.STATUS -> Tab.CAR
        Tab.ROAD -> Tab.HOME
        else -> null
    }?.takeIf { it in tabs }

    /**
     * The pages that are one long list with room of their own after its last line: they run on to the foot of the card, as
     * the car's own pages do, and aren't cut off a little above it. [page]: a part of [tab].
     */
    fun runsOn(tab: Tab, page: String?): Boolean =
        tab in setOf(Tab.WATCH, Tab.STORE, Tab.CHARGE, Tab.ROUTE, Tab.STATUS) || tab == Tab.BATTERY && page != null || page == HEALTH

    /** The name over a page that is behind "More". */
    fun title(tab: Tab): String = table.values.flatten().firstOrNull { it.tab == tab && it.page == null }?.title ?: tab.label
}

/** The square "More" key, in the stock shape (like the climate page's "Rear" beside it): three dots over the word. */
@Composable
fun StockMoreKey(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    Column(modifier.press(onClick = onClick).size(100.dp).background(c.control, RoundedCornerShape(25.dp))
        .drawBehind {
            val r = 5.5.dp.toPx(); val gap = 20.dp.toPx()
            for (k in -1..1) drawCircle(c.ink, r, Offset(size.width / 2 + k * gap, 32.dp.toPx()))
        }.semantics { contentDescription = "More" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(54.dp))
        StockWord("More", c.ink)
    }
}

/** The stock header over a page that has a way back: a white chevron and the page's name, on the card's colour. [end]: a key at its right. */
@Composable
fun StockBackHeader(title: String, modifier: Modifier = Modifier, tall: Boolean = true, end: (@Composable () -> Unit)? = null, onBack: () -> Unit) {
    val c = Stock.colours
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
    Row(modifier.fillMaxWidth().height(if (tall) 120.dp else 68.dp).background(c.card, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.press(onClick = onBack).size(110.dp, if (tall) 120.dp else 68.dp).semantics { contentDescription = "Back" }.drawBehind {
            val x = 86.dp.toPx(); val y = size.height / 2; val h = 16.dp.toPx()
            val p = Path().apply { moveTo(x, y - h); lineTo(x - h, y); lineTo(x, y + h) }
            drawPath(p, c.ink, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        })
        Text(title, Modifier.padding(start = 10.dp).weight(1f).semantics { heading() }, color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold,
            fontSize = stockHeading(StockType.Section), maxLines = 1, overflow = TextOverflow.Ellipsis)
        end?.invoke()
    }
}

/**
 * A page under "More": its name with the back arrow, and [options] (each a [StockOption]) two abreast where there is
 * room and enough of them; what room is left goes between them, down to the foot. Scrolls when they don't fit. [first]:
 * an option over them that has the whole width.
 */
@Composable
fun StockMorePage(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, first: (@Composable () -> Unit)? = null, options: List<@Composable () -> Unit>) {
    val c = Stock.colours
    BoxWithConstraints(modifier.fillMaxSize().background(c.body, RoundedCornerShape(20.dp))) {
        val wide = maxWidth >= 900.dp
        // five or fewer stand one under the other: two abreast they would leave the card half empty
        val two = wide && options.size > 5
        val side = if (wide) 60.dp else 24.dp
        val tall = maxHeight >= 560.dp
        val room = maxHeight - (if (tall) 120.dp else 68.dp)
        Column(Modifier.fillMaxSize()) {
            StockBackHeader(title, tall = tall, onBack = onBack)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room).padding(start = side, end = side, top = if (tall) 46.dp else 20.dp),
                verticalArrangement = Arrangement.SpaceBetween) {
                first?.invoke()
                for (row in options.chunked(if (two) 2 else 1)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
                    for (o in row) Box(Modifier.weight(1f)) { o() }
                }
            }
        }
    }
}

/**
 * The page of [tab] inside the Stock frame's card ([modifier]: the bare card, its corners round): [page] as it is, or for
 * Battery, Car, Media and Apps one as plain as the stock ones, with what Driftwood adds under it ([StockMore.OPEN]); any
 * other page's extras are behind "More"; a page that is itself behind another one's "More" gets the back arrow. Home, Climate and Settings
 * bring their own layout and are passed through; the others stand [inset] inside the card (none: [page] sees to it).
 */
@Composable
fun StockPage(tab: Tab, tabs: List<Tab>, modifier: Modifier = Modifier, inset: Dp = 0.dp, onPick: (Tab) -> Unit, page: @Composable (Modifier) -> Unit) {
    if (tab == Tab.HOME || tab == Tab.CLIMATE || tab == Tab.SETTINGS) { page(modifier); return }
    val behind = StockMore.behind(tab, tabs)
    if (behind != null) { StockUnder(StockMore.title(tab), modifier, inset, StockMore.runsOn(tab, null), onBack = { onPick(behind) }, page); return }
    val extras = StockMore.of(tab, tabs)
    // null: the first view; MORE: the extras; else the part of this page that is open
    val given = LocalStockFrame.current?.part
    var view by rememberSaveable(tab.name) { mutableStateOf(given) }
    // "show my trips", or an extra on another page: straight to that part (the page takes the request itself)
    val asked by VoiceNav.pending.collectAsState()
    LaunchedEffect(asked) { asked?.takeIf { it.tab == tab && it.page != null && VoiceNav.fresh(it) }?.let { view = it.page; if (it.page == StockMore.HEALTH || it.page == StockMore.MORE || it.page == StockMore.ARRANGE.page) VoiceNav.pendingTaken(it.id) } }
    val context = LocalContext.current
    // a part of this very page opens here; another page takes over, and this one is plain again when it comes back
    val open = { e: StockExtra ->
        view = if (e.tab == tab) e.page else null
        openStockExtra(context, e, tab, onPick)
    }
    when (val v = view) {
        null -> Column(modifier.fillMaxSize()) {
            val room = Modifier.weight(1f).fillMaxWidth()
            when (tab) {
                Tab.BATTERY -> StockChargingPage(room, extras, open)
                Tab.CAR -> StockCarPage(room, extras, open)
                Tab.MEDIA -> StockMediaPage(room, extras, open) { view = StockMore.MORE }
                Tab.APPS -> StockAppsPage(room, extras, open)
                else -> page(room.padding(start = inset, top = inset, end = inset, bottom = if (StockMore.runsOn(tab, null)) 0.dp else inset))
            }
            if (extras.isNotEmpty() && tab !in StockMore.OPEN) Box(Modifier.fillMaxWidth().padding(start = 30.dp, end = 30.dp, bottom = 20.dp), contentAlignment = Alignment.CenterEnd) {
                StockMoreKey { view = StockMore.MORE }
            }
        }
        StockMore.HEALTH -> StockUnder(StockMore.HEALTH_PAGE.title, modifier, inset, true, onBack = { view = null }) { CarHealthPage(it) }
        StockMore.MORE -> if (tab == Tab.MEDIA) StockMediaMore(modifier, if (soundOffered()) ({ view = StockMore.SOUND.page }) else null) { view = null } else StockExtrasPage(extras, onBack = { view = null }, modifier, onOpen = open)
        // the 12 V page brings its own room round its words, as every page of options does
        StockMore.ARRANGE.page -> StockUnder("Arrange your apps", modifier, 0.dp, runsOn = true, onBack = { view = null }) { m -> ArrangeApps(m) { view = null } }
        StockMore.OFF_PEAK.page -> StockUnder(StockMore.OFF_PEAK.title, modifier, 0.dp, runsOn = true, onBack = { view = null }) { m -> StockOffPeakPage(m) }
        StockMore.SOUND.page -> StockUnder(StockMore.SOUND.title, modifier, 0.dp, runsOn = true, onBack = { view = StockMore.MORE }) { m -> StockSettingsPart(m) { SoundSettings() } }
        else -> StockUnder(extras.firstOrNull { it.tab == tab && it.page == v }?.title ?: tab.label, modifier, if (v == StockMore.V12.page) 0.dp else inset, StockMore.runsOn(tab, v), onBack = { view = if (tab in StockMore.OPEN) null else StockMore.MORE }, page)
    }
}

/** Settings that stand on a page of their own, away from Settings: under one another, down to the card's edge. */
@Composable
internal fun StockSettingsPart(modifier: Modifier, content: @Composable () -> Unit) = BoxWithConstraints(modifier) {
    val side = if (maxWidth >= 800.dp) 50.dp else 20.dp
    val scroll = rememberScrollState()
    // a page that is all there takes no swipe: that is left to what stands on it (a slider, ui/SoundControls.kt)
    Column(Modifier.fillMaxSize().verticalScroll(scroll, enabled = scroll.maxValue > 0).padding(start = side, end = side, top = 10.dp, bottom = 40.dp)) { content() }
}

/** A page with the back arrow over it. [runsOn]: it is a list that scrolls down to the card's very edge ([StockMore.runsOn]). */
@Composable
private fun StockUnder(title: String, modifier: Modifier, inset: Dp, runsOn: Boolean, onBack: () -> Unit, page: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tall = maxHeight >= 560.dp
        Column(Modifier.fillMaxSize()) {
            StockBackHeader(title, tall = tall, onBack = onBack)
            page(Modifier.weight(1f).fillMaxWidth().padding(start = inset, top = inset, end = inset, bottom = if (runsOn) 0.dp else inset))
        }
    }
}

/** The page behind "More": [extras] with an "Open" button each, [first] over them and [also] after them. */
@Composable
fun StockExtrasPage(extras: List<StockExtra>, onBack: () -> Unit, modifier: Modifier = Modifier, first: (@Composable () -> Unit)? = null,
                    also: List<@Composable () -> Unit> = emptyList(), onOpen: (StockExtra) -> Unit) {
    val cameras = camerasOffered(extras.any { it.page == StockMore.CAMERAS })
    val shown = extras.filter { it.page != StockMore.CAMERAS || cameras }
    StockMorePage("More", onBack, modifier, first, stockExtraOptions(shown, onOpen) + also)
}

/** Opens [e] from the "More" of [from]'s page: a part of a page (as a voice command asks for it), or a page. */
fun openStockExtra(context: android.content.Context, e: StockExtra, from: Tab, onPick: (Tab) -> Unit) {
    if (e.page == StockMore.SEND) { SendToCarActivity.open(context); return }
    if (e.page != null && e.page != StockMore.ALL && !StockMore.own(e)) VoiceNav.open(e.tab, e.page)
    if (e.tab != from) onPick(e.tab)
}


/** The cameras' two keys: a tap on a side asks for it at once. */
@Composable
internal fun StockCameraKeys() {
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        for (v in LiveCamera.View.entries) StockButton(v.label, Modifier.semantics { contentDescription = "${v.label} camera" }) { LiveCamera.open(context, v) }
    }
}

/** A plain reading as the stock pages set it: its name quiet, its value big under it. */
@Composable
internal fun StockFact(name: String, value: String, modifier: Modifier = Modifier) {
    val c = Stock.colours
    Column(modifier.padding(bottom = 34.dp)) {
        StockLine(name, color = if (c === Stock.Night) NovaColors.Muted else c.quiet)
        StockHeading(value, Modifier.padding(top = 4.dp))
    }
}

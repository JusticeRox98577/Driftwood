package org.oceanlive.nova.ui

import androidx.compose.ui.platform.LocalInspectionMode
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.PositionAxis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.nav.map.MapTheme

/**
 * The Stock look's settings page, as the car's own: nine plain names on the left in its words and order, and beside them
 * the options of the open one, each with its name big, one short line and its control (a black pill with bubbles). The
 * sections are Driftwood's own, untouched: each [Group] finds its name here and stands under it. Which section stands
 * where is this table; StockSettingsTest fails when a section isn't in it.
 */
enum class StockName(val label: String, val icon: NovaIcon, vararg val groups: String) {
    GENERAL("General", NovaIcon.TUNE, "Driving side", "Steering wheel", "Start with the car", "Quick settings", "Car buttons", "Close background apps", "Motion effects"),
    DRIVING("Driving", NovaIcon.WHEEL, "Driver warnings", "Regenerative braking", "Driftwood while driving", "Turn signal camera", "Map", "Route planner", "Road view", "Trips", "Chargers", "Charging", "Tires"),
    AUDIO("Audio", NovaIcon.MUSIC, "Media", "Sound"),
    CONNECTIVITY("Connectivity", NovaIcon.WIFI, "Wi-Fi", "Car's internet", "Phone", "Copilot", "ABRP live data", "Driftwood link", "Show on the car's screen"),
    DISPLAY("Display", NovaIcon.LOOK, "Theme", "Language", "Appearance", "Roof", "Screen", "Screen sleep time", "Driver display", "Dock tabs", "Dock shortcuts", "Dock position"),
    PROFILE("Profile", NovaIcon.PERSON, "Profiles"),
    VOICE("Voice Assistant", NovaIcon.VOICE, "Voice"),
    SOFTWARE("Software", NovaIcon.UPDATE, "Updates", "About", "Help", "Fisker's launcher", "This Driftwood"),
    VEHICLE("Vehicle and Service", NovaIcon.CAR_SIGNAL, "12 V battery", "Car health", "Tell me what's open", "Car data", "Automatic heated seats", "Camping mode", "Fault code descriptions", "Dashcam (test)",
        "Developer tools", "Demo", "Fisker's own settings");

    companion object {
        /** Pure: the name a section stands under (one nobody listed yet: the last, so it is never lost). */
        fun of(group: String): StockName = entries.firstOrNull { n -> n.groups.any { it.equals(group, ignoreCase = true) } } ?: VEHICLE

        /** Pure: the names with at least one of the [shown] sections; all of them until the sections have said they are there. */
        fun listed(shown: Collection<String>): List<StockName> = if (shown.isEmpty()) entries else entries.filter { n -> shown.any { of(it) == n } }

        /** Pure: a section's place under its name (one not in the table: last). */
        fun place(group: String): Int = of(group).groups.indexOfFirst { it.equals(group, ignoreCase = true) }.let { if (it < 0) 99 else it }
    }
}

/** Where a few longer texts send people in Settings, and where that is on Stock, whose Settings has other names ([inThisLook]). */
internal val STOCK_PLACES: List<Pair<String, String>> = listOf(
    "Settings, About, \"Show the tour again\"" to "Settings, Software, \"Take the tour again\"",
    "Settings, Updates" to "Settings, Software",
    "Settings, Voice" to "Settings, Voice Assistant",
    "Settings, Quick settings" to "Settings, General, More, Quick settings",
    "Settings, Trips" to "Settings, Driving, More, Trips",
)

/** Pure but for its default: [text] (the tour's, the trip sharing card's) with the places in it as this look has them. */
internal fun inThisLook(text: String, stock: Boolean = Stock.on, list: Boolean = StockSettingsLayout.isList): String =
    // the one list has no "More"
    if (stock) STOCK_PLACES.fold(text) { t, (usual, there) -> t.replace(usual, if (list) there.replace(", More, ", ", ") else there) } else text

/**
 * What the page shows: the open name with its first view (the options people look for) or, behind "More", its sections;
 * the sections there are here (each signs in: the platform, the hardware and the
 * tabs decide), and how many of the open name's sections are built. They come one after the other, a frame or two
 * apart: a name has up to nine, and building them all in the tap's own frame would hold up the screen on the car.
 * [built] and [down] (how far it is scrolled) are given only by the picture tests: that many at once, and a part further down;
 * so are [list] (the one list or not, whatever the driver chose) and [at] (the row it stands on). [place]: takes a
 * section of the open name, by which another look chosen there opens the same page (ui/SettingsStart.kt).
 */
class StockSettingsState(open: StockName = StockName.GENERAL, built: Int = 1, down: Int = 0, more: Boolean = false, internal val list: Boolean? = null, internal val at: Int? = null,
                         private val place: MutableState<String?>? = null) {
    private var name by mutableStateOf(open)
    var open: StockName
        get() = name
        set(n) { name = n; place?.value = n.groups.first() }
    /** "More" of the open name: its sections whole, in place of its first view (ui/StockFirst.kt). */
    var more: Boolean by mutableStateOf(more)
    /** The section a link asked for: it is drawn whole. The others leave out what a first view has ([OnFirst]). */
    internal var whole: String? by mutableStateOf(null)
    /** The options of all first views on this device (the page sets them, as its sections sign in). */
    internal var firsts: Set<StockFirst> by mutableStateOf(emptySet())

    /** A name, from its first view on, or behind its "More" ([more]). */
    internal fun show(name: StockName, more: Boolean = false) { built = if (stagger) 1 else ALL; open = name; this.more = more; whole = null }
    /** Whether [section] leaves out what the option [o] already is. */
    internal fun leaves(o: StockFirst, section: String?): Boolean = o in firsts && !(whole != null && whole.equals(section, ignoreCase = true) && !asList)

    /** All in one list (ui/StockSettingsList.kt): what each section there is has to say, handed in by [StockGroup] and drawn when it comes into view. */
    internal var asList: Boolean = false
    internal val sections = androidx.compose.runtime.mutableStateMapOf<String, @Composable ColumnScope.() -> Unit>()
    /** The list stands at [name] now: Settings comes back to it. */
    internal fun seen(name: StockName) { if (open != name) open = name; lastOpen = name }

    val titles = mutableStateListOf<String>()
    internal var built: Int by mutableIntStateOf(built)
    internal val stagger = built == 1
    internal val scroll = ScrollState(down)
    /** How far down the other of Driftwood's two screens stood, which this one goes on from ([SettingsKept]). */
    internal var resume: Int? = null
    /** The same for the one list: its row, [resume] being how far into that. */
    internal var resumeRow: Int? = null

    companion object { const val ALL = 99 }
}

/** Set around Stock's settings page: [Group] then draws its section there instead of in a folding card. */
val LocalStockSettings = compositionLocalOf<StockSettingsState?> { null }

/** The section the options being drawn belong to: an option of the same name doesn't repeat it. */
internal val LocalStockGroup = compositionLocalOf<String?> { null }

/**
 * The part of a section that Stock's first view already has as its option [o]: behind "More" it isn't there a second
 * time, except when a link opened this very section. Everywhere else, and in every other look, it is just [content].
 * [so] false: the option only leads here for now (nothing set up yet), so the part stays.
 */
@Composable
internal fun OnFirst(o: StockFirst, so: Boolean = true, content: @Composable () -> Unit) {
    if (!so || !leftOut(o)) content()
}

/** Whether [OnFirst] leaves [o]'s part out here. */
@Composable
internal fun leftOut(o: StockFirst): Boolean = Stock.on && LocalStockSettings.current?.leaves(o, LocalStockGroup.current) == true

/**
 * Settings on Stock: the names, and [sections] (all of Driftwood's [Group]s; only the open name's are drawn). [search]: its
 * field stands at the page's top, and open it takes the page's place beside the names (ui/StockFound.kt); [here], [toDev]:
 * as [SettingsPage] has them.
 */
@Composable
internal fun StockSettingsFrame(search: SettingsSearchState = rememberSettingsSearch(), here: (() -> SettingsHere)? = null, toDev: (Boolean) -> Unit = {},
                                place: MutableState<String?>? = null, sections: @Composable () -> Unit) {
    val given = LocalStockSettings.current
    val st = given ?: rememberStockSettings(place)
    val c = Stock.colours
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val tabs = LocalTabs.current
    val chosen by StockSettingsLayout.flow(LocalContext.current).collectAsState()
    st.asList = st.list ?: chosen
    val find: @Composable (Boolean) -> Unit = { wide -> if (search.open && here != null) StockFindPage(search, { here().copy(list = st.asList) }, toDev, wide, beside = wide) }
    val look = { search.show() }.takeIf { here != null }
    if (st.asList) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 900.dp
            StockSettingsList(st, wide, maxHeight.value, look, search, if (wide) find else null, sections)
            if (!wide) find(false)
        }
        return
    }
    val sound = soundOffered()
    val hardware = LocalHardware.current
    val platformTabs = DockTabs.platformTabs(hardware, LocalPlatform.current)
    // before the sections have signed in there is nothing to leave out yet, but what isn't on this car or in this build
    fun shown(name: StockName) = StockFirst.of(name, icc, tabs) { g -> st.titles.isEmpty() && (sound || g != "Sound") && SettingsSections.shown(g, hardware, icc, platformTabs, cluster = true) || st.titles.any { it.equals(g, ignoreCase = true) } }
    val firsts = StockName.entries.flatMap { shown(it) }.toSet()
    remember(st) { st.firsts = firsts }                 // for the very first frame
    SideEffect { if (st.firsts != firsts) st.firsts = firsts }
    // where each option of the first view starts, for a link to it (SettingsFocus); it stops with a little air over it
    val air = with(LocalDensity.current) { 20.dp.roundToPx() }
    val tops = remember { HashMap<StockFirst, Int>() }
    val focus by SettingsFocus.flow.collectAsState()
    LaunchedEffect(focus) {
        val f = focus ?: return@LaunchedEffect
        // it is on a first view: an option the search found, or a section that is all there
        val o = StockFirst.meant(f)
        if (!SettingsFocus.isFor(f, f.group) || f.dev || o == null) return@LaunchedEffect
        st.show(o.under)
        delay(150)
        runCatching { st.scroll.animateScrollTo(((tops[o] ?: 0) - air).coerceAtLeast(0)) }
        SettingsFound.comes(f.group); SettingsFound.rowMissing(f.group, o.title)
        SettingsFocus.done(f)
    }
    val screen = rememberScreenId()
    LaunchedEffect(st, screen) {
        androidx.compose.runtime.snapshotFlow { st.more to st.scroll.value }.collect { (more, down) ->
            // (not while it is still on its way back down)
            if (st.resume == null) SettingsKept.note(screen) { copy(more = more, down = down) }
        }
    }
    // the car's Back key leaves "More" first
    if (st.more && androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current != null) androidx.activity.compose.BackHandler { st.more = false }
    LaunchedEffect(st.open, st.more) {
        if (!st.stagger) return@LaunchedEffect
        val back = st.resume
        st.resume = null
        if (back == null) st.scroll.scrollTo(0)
        if (st.more) for (n in 1..st.open.groups.size + 1) { st.built = n; withFrameNanos { }; withFrameNanos { } }
        else if (back != null) { withFrameNanos { }; withFrameNanos { } }
        if (back != null) st.scroll.scrollTo(back)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        val high = maxHeight
        val hasMore = !st.more && StockFirst.more(st.open, st.titles.ifEmpty { st.open.groups.asList() })
        Row(Modifier.fillMaxSize()) {
            StockNamesColumn(StockName.listed(st.titles), st.open, wide && StockNames.fit(high.value), high.value, more = { search.close(); st.show(st.open, more = true) }.takeIf { hasMore }) { search.close(); st.show(it) }
            Box(Modifier.weight(1f).fillMaxHeight().background(c.card, RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))) {
                AsRead { StockFindCard(look, wide) {
                    CompositionLocalProvider(LocalStockSettings provides st, LocalStockNarrow provides !wide, LocalSignRoom provides wide) {
                    // the words stand 57 dp in, their signs left of them (ui/SettingSigns.kt), and the pills end where the search's field does
                    Column(Modifier.fillMaxSize().verticalScroll(st.scroll).padding(start = if (wide) STOCK_START else 14.dp, end = if (wide) STOCK_END else 14.dp, top = if (look == null) 34.dp else if (wide) TOP else 8.dp, bottom = 40.dp)) {
                        if (st.more) StockMoreTitle(st.open) { st.more = false }
                        else {
                            StockNameHeading(st.open, Modifier.padding(bottom = if (wide) 22.dp else 14.dp))
                            StockFirstView(shown(st.open), more = { SettingsFocus.request(it) }) { o, y -> tops[o] = y }
                        }
                        // always there, so that each section can say it is (StockGroup); drawn only behind "More"
                        SectionStack(Modifier.fillMaxWidth()) { sections() }
                    }
                    }
                    StockScrollMark(st.scroll)
                } }
                if (wide) find(true)
            }
        }
        // no room beside the names on a small screen
        if (!wide) find(false)
    }
}

/** The names at the left, as wide as the longest of them, the [open] one lit; [more]: the key to what the first view leaves out (null: there is none). */
@Composable
internal fun StockNamesColumn(listed: List<StockName>, open: StockName, wide: Boolean, high: Float, more: (() -> Unit)? = null, onPick: (StockName) -> Unit) {
    val c = Stock.colours
    val side = if (wide) 20.dp else 6.dp
    // a row: its picture and its name
    val pad = if (wide) 12.dp else 6.dp; val pic = if (wide) 30.dp else 22.dp; val gap = if (wide) 14.dp else 8.dp
    Column(Modifier.width(IntrinsicSize.Max).fillMaxHeight().background(c.body, RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))) {
        val density = LocalDensity.current
        // a low screen shows a part of the names: the open one is always in it
        val at = if (wide) 0 else with(density) { StockNames.scroll(listed.indexOf(open), high).dp.roundToPx() }
        val names = remember { ScrollState(at) }
        LaunchedEffect(open) { if (!wide) names.animateScrollTo(at) }
        Column(Modifier.weight(1f).verticalScroll(names).padding(start = side, end = side, top = if (wide) 40.dp else StockNames.EDGE.dp, bottom = if (wide) 14.dp else StockNames.EDGE.dp),
            verticalArrangement = Arrangement.spacedBy(if (wide) 10.dp else StockNames.GAP.dp)) {
            AsRead { for (n in listed) {
                val on = n == open
                Row(Modifier.fillMaxWidth().stockTap(role = Role.Tab) { onPick(n) }.semantics { selected = on }
                    .then(if (on) Modifier.background(c.card, RoundedCornerShape(10.dp)) else Modifier).then(if (wide) Modifier.heightIn(min = 60.dp).padding(horizontal = pad, vertical = 6.dp) else Modifier.height(StockNames.ROW.dp).padding(horizontal = pad)),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Icon(n.icon, c.ink, pic)
                    Text(n.label, color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
                        fontSize = stockHeading(if (wide) StockType.Body else StockType.Small))
                }
            }
            // no room for the square key there: the last row of the list
            if (!wide && more != null) Row(Modifier.fillMaxWidth().stockTap(onClick = more).height(StockNames.ROW.dp).padding(horizontal = pad),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
                Spacer(Modifier.size(pic, 8.dp).drawBehind { for (k in 0..2) drawCircle(c.ink, 2.5.dp.toPx(), Offset((3 + 8 * k).dp.toPx(), size.height / 2)) })
                Text("More", color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(StockType.Small))
            } }
        }
        // what the first view leaves out; the square key of every other page (ui/StockMore.kt)
        if (wide && more != null) Box(Modifier.fillMaxWidth().padding(bottom = 34.dp), contentAlignment = Alignment.Center) { StockMoreKey(onClick = more) }
    }
}

/** Pure: the column of names on a small screen, in dp (StockSettingsTest). */
internal object StockNames {
    const val ROW = 48f
    const val GAP = 4f
    const val EDGE = 8f

    /** Whether the names have room at their full size in [height]; else they are those of a small screen. */
    fun fit(height: Float): Boolean = height >= 860f

    /** How far the column is scrolled in [height], so that the row [at] stands in its middle where it can. */
    fun scroll(at: Int, height: Float): Float = (EDGE + at.coerceAtLeast(0) * (ROW + GAP) + ROW / 2 - height / 2).coerceAtLeast(0f)
}

/** The open name over its page, its picture before it: larger than the names of the options under it. */
@Composable
internal fun StockNameHeading(name: StockName, modifier: Modifier = Modifier) {
    val small = LocalStockNarrow.current; val list = LocalStockCompact.current
    Row(modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 14.dp else 20.dp)) {
        Icon(name.icon, Stock.colours.on, if (small) 36.dp else if (list) 42.dp else 54.dp)
        Text(name.label, Modifier.semantics { heading() }, color = Stock.colours.ink, fontFamily = Display, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
            fontSize = stockHeading(if (small) StockType.PageSmall else if (list) StockType.Page else StockType.PageTitle))
    }
}

/** "More" over a name's sections: a white chevron back to its first view, as the car's own second pages have it. */
@Composable
private fun StockMoreTitle(name: StockName, onBack: () -> Unit) {
    val c = Stock.colours
    Row(Modifier.stockTap(label = "Back", onClick = onBack).heightIn(min = 60.dp).padding(end = 30.dp, bottom = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.padding(start = 10.dp, end = 22.dp).size(18.dp, 34.dp).asRead()) {
            val p = androidx.compose.ui.graphics.Path().apply { moveTo(size.width - 2.dp.toPx(), 2.dp.toPx()); lineTo(2.dp.toPx(), size.height / 2); lineTo(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()) }
            drawPath(p, c.ink, style = androidx.compose.ui.graphics.drawscope.Stroke(4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        Icon(name.icon, c.on, if (LocalStockNarrow.current) 34.dp else 42.dp)
        StockHeading("More, ${name.label}", Modifier.padding(start = 16.dp).semantics { heading() }, page = true)
    }
}

/** The open name lives as long as the page, and longer in [place]; asked for a section ([SettingsFocus]), it opens on that one's at once. */
@Composable
private fun rememberStockSettings(place: MutableState<String?>?): StockSettingsState { val screen = rememberScreenId(); return remember {
    val asked = SettingsFocus.flow.value?.takeIf { SettingsFocus.isFor(it, it.group) && !it.dev }
    val first = asked?.let { StockFirst.meant(it) }
    val kept = if (asked == null) SettingsKept.from(screen) else null
    val section = asked?.let { it.outer ?: it.group }
    StockSettingsState(first?.under ?: (section ?: place?.value.takeIf { kept == null })?.let { StockName.of(it) } ?: lastOpen, more = if (asked != null) first == null else kept?.more == true, place = place)
        .also { s -> s.resume = kept?.down; s.resumeRow = kept?.row?.takeIf { it >= 0 } }
        .also { it.open = it.open }          // so that [place] has it
        .also { lastOpen = it.open; it.whole = section?.takeIf { first == null && !SettingsFound.waits(asked.group) } }
} }

/** The name open last: the one list (also in the floating Driftwood, made again and again) comes back to it. */
private var lastOpen: StockName = StockName.GENERAL

/** The sections one under the other in the table's order, whatever order SettingsScreen builds them in. */
@Composable
private fun SectionStack(modifier: Modifier, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val placed = measurables.map { ((it.layoutId as? Int) ?: 98) to it.measure(loose) }.sortedBy { it.first }.map { it.second }
    layout(constraints.maxWidth, placed.sumOf { it.height }.coerceAtLeast(constraints.minHeight)) {
        var y = 0
        for (p in placed) { p.place(0, y); y += p.height }
    }
}

/**
 * How far down a long page is: a thin bar at the edge of its box, only while the page doesn't fit. A layer of its own
 * that reads the scroll while drawing: a scrolled frame redraws this bar and nothing else.
 */
@Composable
fun BoxScope.StockScrollMark(state: ScrollState) {
    val colour = Stock.colours.secondary
    Box(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).width(4.dp).fillMaxHeight().padding(vertical = 24.dp).graphicsLayer().drawBehind {
        val max = state.maxValue
        if (max > 0 && max != Int.MAX_VALUE) {
            val h = (size.height * size.height / (size.height + max)).coerceAtLeast(40.dp.toPx())
            drawRoundRect(colour, Offset(0f, (size.height - h) * state.value / max), Size(size.width, h), CornerRadius(size.width / 2))
        }
    })
}

/**
 * One section of Settings on the Stock page: its name as a heading and its options under it, drawn only while its name
 * on the left is open. A section inside another one is a smaller heading; nothing folds.
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun StockGroup(st: StockSettingsState, title: String, content: @Composable ColumnScope.() -> Unit) {
    val focus by SettingsFocus.flow.collectAsState()
    if (LocalStockGroup.current != null) {
        // the search found it: the section around it is open already
        val bring = remember { BringIntoViewRequester() }
        LaunchedEffect(focus) {
            val f = focus?.takeIf { SettingsFocus.isFor(it, title) } ?: return@LaunchedEffect
            delay(600)
            if (!SettingsFound.shownIn(title)) { runCatching { bring.bringIntoView() }; SettingsFound.comes(title); SettingsFound.rowMissing(title) }
            SettingsFocus.done(f)
        }
        Column(Modifier.fillMaxWidth().padding(top = if (LocalStockCompact.current) 26.dp else 40.dp).bringIntoViewRequester(bring)) {
            StockHeading(title, Modifier.fillMaxWidth().padding(start = 10.dp).foundMark(title, null).settingSign(title).semantics { heading() })
            CompositionLocalProvider(LocalStockGroup provides title, LocalSettingsSection provides title) { content() }
        }
        return
    }
    val name = StockName.of(title)
    val at = StockName.place(title)
    DisposableEffect(title) {
        if (title !in st.titles) st.titles.add(title)
        onDispose { st.titles.remove(title) }
    }
    // in the one list only handed in: the list draws it, once it comes into view
    if (st.asList) {
        remember(content) { st.sections[title] = content }
        DisposableEffect(content) { onDispose { if (st.sections[title] === content) st.sections.remove(title) } }
        return
    }
    val top = remember { mutableIntStateOf(0) }
    val head = with(LocalDensity.current) { HEAD.roundToPx() }
    LaunchedEffect(focus) {
        val f = focus ?: return@LaunchedEffect
        // it is on the first view: the page itself scrolls there (StockSettingsFrame)
        val inside = SettingsFocus.isInside(f, title)
        if (f.dev || !SettingsFocus.isFor(f, title) && !inside || StockFirst.meant(f) != null) return@LaunchedEffect
        st.open = name; st.more = true
        // whole; but a row the search found is looked for where it stands behind "More"
        st.whole = title.takeIf { !SettingsFound.waits(title) }
        // once it and the sections above it are built, so that it ends up at the top
        withTimeoutOrNull(2_500) { while (at != 99 && at >= st.built) delay(50) }
        delay(150)
        // a row that was found scrolls to itself (settingsRow)
        if (!SettingsFound.shownIn(title)) runCatching { st.scroll.animateScrollTo(top.intValue + head) }
        if (inside) return@LaunchedEffect          // the section in it takes over
        SettingsFound.comes(title); SettingsFound.rowMissing(title)
        SettingsFocus.done(f)
    }
    if (st.open == name) LaunchedEffect(Unit) { lastOpen = name }
    if (!st.more || st.open != name || StockFirst.covers(title) || (at != 99 && at >= st.built)) return
    Column(Modifier.layoutId(at).onPlaced { top.intValue = it.positionInParent().y.toInt() }.fillMaxWidth().padding(bottom = 80.dp)) {
        StockHeading(title, Modifier.fillMaxWidth().padding(start = 10.dp).foundMark(title, null).settingSign(title).semantics { heading() }, page = true)
        CompositionLocalProvider(LocalStockGroup provides title, LocalSettingsSection provides title) { content() }
    }
}

/** The sides of a settings page: [StockSettingAs] stands 10 dp further in. */
internal val STOCK_START = 47.dp
internal val STOCK_END = 24.dp
/** The room over a page's first heading, under the search's field. */
private val TOP = 22.dp
/** What stands over the sections ("More, General" and its room), less a little air: a section asked for stops at the page's top. */
private val HEAD = TOP + 94.dp - 20.dp

/** The card beside the names: the search's field across its top ([look] null: none) and the page under it. */
@Composable
internal fun StockFindCard(look: (() -> Unit)?, wide: Boolean, page: @Composable BoxScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    if (look != null) SettingsSearchField(Modifier.padding(start = if (wide) 30.dp else 12.dp, end = if (wide) 24.dp else 12.dp, top = if (wide) 20.dp else 8.dp, bottom = 8.dp), !wide, look)
    Box(Modifier.weight(1f).fillMaxWidth(), content = page)
}

/** One option of a section: [StockSettingAs]. */
@Composable
internal fun StockSetting(title: String, line: String?, control: (@Composable () -> Unit)?) = StockSettingAs(title, title, line, control = control)

/** Options whose name and control say it all: one line on the page, in every look. What they do is still written beside them, for the search's results. */
internal val PLAIN_NAMES = setOf(
    "Font", "Galaxy theme", "Language", "Appearance", "Roof", "Settings layout", "Screen orientation", "Directions", "Directions on the driver display",
    "Driving side", "Units", "Motion effects", "Brightness", "Ambient lighting", "Speak replies", "Microphone", "What you can say", "Files from your phone",
    "Help", "Take the tour again", "Keep apps that are playing or navigating", "Pause music while you talk", "Pause music while listening",
    "Battery at arrival", "Battery at charging stops", "Traffic-light warning", "Blind-spot warning",
)

/**
 * One option of Settings: its name (left out when it is the section's own, but in the one list it is the heading of a
 * section that begins with it, [StockList.ONE]) and a short line, with its control in the same row where that fits ([Beside]).
 * [found]: the name the settings search knows it by; [page]: on a first view, with the big name; [under]: what it says or
 * opens under both, for all of the row's width.
 */
@Composable
internal fun StockSettingAs(found: String, title: String, line: String?, page: Boolean = false, under: (@Composable () -> Unit)? = null, live: Boolean = false, control: (@Composable () -> Unit)?) {
    @Suppress("NAME_SHADOWING") val line = line.takeUnless { control != null && title in PLAIN_NAMES }
    val section = LocalStockGroup.current
    val own = section.equals(title, ignoreCase = true)
    val compact = LocalStockCompact.current
    val heads = compact && own && section in StockList.ONE
    // a name alone has its status or its choice right under it: the search's light stays off that
    Column(Modifier.fillMaxWidth().padding(top = if (compact) 14.dp else if (page) 0.dp else if (own) 12.dp else 36.dp, bottom = if (page && !compact) 44.dp else 0.dp)
        .then(if (heads) Modifier.foundMark(LocalSettingsSection.current, null) else Modifier.settingsRow(found, close = compact || control == null))) {
        if (own && !heads && line.isNullOrBlank()) control?.let { AsDriven(it) }
        else Beside(Modifier, alone = line.isNullOrBlank(), {
            Column(Modifier.padding(start = 10.dp).heightIn(min = if (compact && control != null) 60.dp else 0.dp), verticalArrangement = Arrangement.Center) {
                if (heads) StockHeading(section!!, Modifier.settingSign(section).semantics { heading() })
                else if (!own && compact) Text(title, Modifier.settingSign(found), color = Stock.colours.ink, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = StockType.Body, lineHeight = 28.sp)
                else if (!own) StockHeading(title, Modifier.settingSign(found), page = page)
                if (!line.isNullOrBlank()) StockLine(liveNumbers(line, live), Modifier.padding(top = if (compact || own) 0.dp else 8.dp), if (compact) NovaColors.Muted else Stock.colours.ink, small = compact)
            }
        }, control)
        under?.invoke()
    }
}

/**
 * A note cut to one short plain line for the Stock page: its first sentence, without what stands in brackets; a long one
 * ends at its last comma or colon. The whole note is in Help. In English, as everywhere in the code; in another language
 * [Lang] shows the first sentence of the whole note's translation, which it is told here.
 */
internal fun stockLine(note: String, most: Int = 100): String {
    val first = FirstSentence.whole(note)
    if (first.length <= most) return FirstSentence.of(note).also { Lang.cut(it, note) }
    val cut = Regex("""[,;:]\s""").findAll(first).map { it.range.first }.filter { it in 24..most }.lastOrNull()
        ?: first.lastIndexOf(' ', most).takeIf { it > 0 } ?: most
    return first.substring(0, cut).trimEnd(',', ';', ':', ' ').also { Lang.cut(it, note) }
}

/** Pure: the first sentence of a text in any of Driftwood's languages, without what stands in brackets and without its full stop. */
internal object FirstSentence {
    private val BRACKETS = Regex("""\s*\([^()]*\)|（[^（）]*）""")
    private val SPACES = Regex("""\s+""")
    /** These end a sentence with nothing after them; before a closing quote the sentence goes on. */
    private const val ENDS = "。！？؟"
    private const val CLOSES = "」』”"
    private const val OPENS = "\"“„«「『¿¡"
    /** What a dot after it only shortens: "z. B.", "u. a.", "p. ex.", "ca.", "т. е.", and "EE. UU.". */
    private val SHORT = setOf("z", "u", "p", "т", "ca", "bzw", "ggü", "pr", "ift", "np", "ex", "ej", "ör", "örn", "напр", "EE")
    private val SHORTS = Regex("""\p{L}{1,3}(\.\p{L}{1,3})+""")      // "e.g.", "f.eks."

    fun of(text: String): String = whole(text).trimEnd('.', '。', ' ')

    /** With its full stop. */
    fun whole(text: String): String {
        val s = text.replace(BRACKETS, "").replace(SPACES, " ").trim()
        val plain = s.replace('\u00A0', ' ').replace('\u202F', ' ')
        return s.substring(0, s.indices.firstOrNull { ends(plain, it) }?.plus(1) ?: s.length)
    }

    private fun ends(s: String, at: Int): Boolean {
        val c = s[at]
        val next = s.getOrNull(at + 1) ?: return true
        if (c in ENDS) return next !in CLOSES
        if (c !in ".!?" || next != ' ') return false
        // letters without capitals (Arabic, Korean) start a sentence as well
        if (s[at + 2].let { !it.isUpperCase() && it !in OPENS && !caseless(it) } && !caseless(s[at - 1])) return false
        if (c != '.') return true
        val words = s.substring(0, at).split(' ')
        val word = words.last().trimStart(*OPENS.toCharArray())
        return word !in SHORT && !(SHORTS.matches(word) && word !in listOf("a.m", "p.m")) &&
            !(word.length == 1 && words.getOrNull(words.size - 2).orEmpty().trimStart(*OPENS.toCharArray()) in listOf("z.", "u.", "т."))
    }

    private fun caseless(c: Char) = c.isLetter() && !c.isUpperCase() && !c.isLowerCase()
}

/** A button that opens a long text whole ([label]: "What is sent"): what must be readable before a choice is made. */
@Composable
internal fun StockReadAll(label: String, text: String, top: androidx.compose.ui.unit.Dp = 20.dp, onOpen: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    StockButton(label, Modifier.padding(top = top)) { open = !open; if (open) onOpen() }
    if (open) LongTextDialog(text) { open = false }
}

/**
 * The foot of "Vehicle and Service": Fisker's own car settings (lights, doors and the rest), which Driftwood
 * doesn't change or imitate. One button to its screen, the way the dock and the floating buttons open it; no section
 * where its launcher isn't on the car.
 */
@Composable
internal fun FiskerSettingsLink() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val there by produceState(false) { value = withContext(Dispatchers.IO) { runCatching { BackButtonService.fiskerOpenable(context) }.getOrDefault(false) } }
    if (there) Group("Fisker's own settings") {
        StockSetting("Fisker's own settings", "Lights, doors and more, on Fisker's screen") {
            StockButton("Open Fisker's settings") { if (!BackButtonService.showFisker() && !openFiskerApp(context)) toast("Fisker's app didn't open") }
        }
    }
}

/** One of many on a list (a page, a warning light, an app): its name at the left, its control at the right. [air]: over it. */
@Composable
internal fun StockListRow(name: String, sub: String? = null, icon: (@Composable () -> Unit)? = null, air: Dp = 16.dp, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, top = if (LocalStockCompact.current) air.coerceAtMost(12.dp) else air).settingsRow(name, close = true), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        icon?.invoke()
        Column(Modifier.weight(1f)) {
            StockLine(name)
            if (sub != null) StockLine(sub, color = NovaColors.Muted)
        }
        AsDriven(control)
    }
}

/** The same option on the first view ([page]: its big name, the wide gap after it) and among a section's. */
@Composable
private fun StockOptionOr(page: Boolean, title: String, line: String?, control: @Composable () -> Unit) =
    StockSettingAs(title, title, line, page, control = control)

/** Day or night: by the sun, or always one of them. The same choice as the map's colours (nav/map/MapTheme.kt): screen and map turn together. */
@Composable
internal fun StockDayNight(page: Boolean = false) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { MapTheme.load(context) } }
    val mode by MapTheme.mode.collectAsState()
    StockOptionOr(page, "Appearance", "Follows the sun, or stays how you like it") {
        StockChoices(MapTheme.Mode.entries.map { it.label }, setOf(mode.ordinal), icons = DAY_SIGNS) { MapTheme.set(context, MapTheme.Mode.entries[it]) }
    }
}

/** Under the drivers: what each of them has for themselves, as it is for the one who drives now. */
@Composable
internal fun StockDriverKeeps() {
    val context = LocalContext.current
    val day by MapTheme.mode.collectAsState()
    val units = org.oceanlive.nova.cluster.ClusterConfig.settings.collectAsState().value.units
    val from by org.oceanlive.nova.media.BluetoothAudio.source.collectAsState()
    val hidden by DockTabs.flow(context).collectAsState()
    // what the driver saved of the car itself: the climate, and where the steering wheel stood
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) { withContext(Dispatchers.IO) { CarProfiles.load(context) } }
    val who = org.oceanlive.nova.profile.Profiles.state.collectAsState().value
    if (who.active == org.oceanlive.nova.profile.Profile.GUEST) return            // nothing is kept for a guest
    val own = who.current?.climate
    val kept = CarProfiles.profiles.collectAsState().value.firstOrNull { it.id == own }
    StockSetting("What each driver keeps", "As it is for the one who drives now", null)
    for ((name, value) in listOf("Theme" to Themes.chosenTitle, "Appearance" to day.label, "Units" to if (units == org.oceanlive.nova.cluster.Units.MI) "Miles" else "Kilometers",
        "Music from" to if (from == org.oceanlive.nova.media.BluetoothAudio.Source.BLUETOOTH) "Bluetooth" else "Apps", "Hidden pages" to if (hidden.isEmpty()) "None" else "${hidden.size}",
        "Apps shown first" to AppsArranged.flow(context).collectAsState().value.first.size.let { if (it == 0) "None" else "$it" },
        "Own climate" to if (kept?.climate?.isEmpty == false) "Saved" else "Not yet",
        "Steering wheel" to if (kept?.mirrorAndWheel?.keys?.containsAll(setOf(PositionAxis.TILT, PositionAxis.REACH)) == true) "Saved" else "Not yet")) StockListRow(name, air = 28.dp) { StockLine(value) }
    StockSetting("Places and the trip planner's choices", "Saved for each driver too", null)
}

/** The Stock look small: its menu with the lit key, the map, the page and the media bar. */
@Composable
internal fun StockMiniature(look: NovaLook, modifier: Modifier) {
    val c = Stock.colours(look)
    Canvas(modifier) {
        val w = size.width; val h = size.height
        fun box(x: Float, y: Float, bw: Float, bh: Float, colour: Color, r: Float = .02f) = drawRoundRect(colour, Offset(x * w, y * h), Size(bw * w, bh * h), CornerRadius(r * w))
        drawRect(c.ground)
        // the menu down the left edge, one key lit
        for (i in 0..6) if (i != 5) drawCircle(c.ink, .013f * w, Offset(.075f * w, (.13f + .125f * i) * h))
        box(.035f, .66f, .08f, .19f, c.key)
        drawCircle(c.onKey, .015f * w, Offset(.075f * w, .755f * h))
        // the map with its orange marker, the page, the media bar
        box(.15f, .06f, .82f, .2f, c.card)
        drawLine(c.faint, Offset(.17f * w, .2f * h), Offset(.95f * w, .11f * h), .01f * w)
        drawCircle(c.heat, .014f * w, Offset(.55f * w, .155f * h))
        box(.15f, .3f, .82f, .48f, c.body)
        box(.15f, .3f, .82f, .1f, c.card)
        box(.2f, .47f, .3f, .035f, c.ink, .01f)
        box(.2f, .56f, .42f, .1f, c.ground, .03f)
        box(.21f, .575f, .13f, .07f, c.on, .02f)
        box(.15f, .82f, .82f, .12f, c.card)
        box(.2f, .86f, .3f, .035f, c.quiet, .01f)
    }
}

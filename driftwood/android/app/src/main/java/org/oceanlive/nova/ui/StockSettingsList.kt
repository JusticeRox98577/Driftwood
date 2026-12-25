package org.oceanlive.nova.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/*
 * Settings as one long list, the other way OV Oops can lay them out (Settings, Display, "Settings page"): every section under its
 * name on one page to scroll, small, each control in one row beside its name. The names on the left stay as the way to jump.
 *
 * Only what is on screen is built, and with it its readings: each section hands in what it has to say
 * ([StockGroup]) and is drawn when it comes into view.
 */

/** Which of the two the driver wants: the nine pages, or one list. */
object StockSettingsLayout {
    private const val KEY = "stockSettingsList"
    private var flow: MutableStateFlow<Boolean>? = null
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    @Synchronized fun flow(c: Context): StateFlow<Boolean> = flow ?: MutableStateFlow(runCatching { prefs(c).getBoolean(KEY, false) }.getOrDefault(false)).also { flow = it }
    /** For what isn't on a page: whether it is the one list, as far as Settings was opened yet. */
    val isList: Boolean get() = flow?.value == true
    fun set(c: Context, list: Boolean) {
        prefs(c).edit().putBoolean(KEY, list).apply()
        (flow(c) as MutableStateFlow<Boolean>).value = list
    }
}

/** Pure: what stands in the list, from the top down (StockSettingsTest). */
internal object StockList {
    sealed interface Row { val name: StockName; val key: String }
    /** One of the nine names, as a heading. */
    data class Name(override val name: StockName) : Row { override val key get() = "name ${name.name}" }
    /** An option no section has ([StockFirst.TOP], [StockFirst.END]). */
    data class Option(override val name: StockName, val option: StockFirst) : Row { override val key get() = "option ${option.name}" }
    /** A section, whole. */
    data class Section(override val name: StockName, val title: String) : Row { override val key get() = "section $title" }

    /** [sections]: the ones there are on this device; [options]: the first views' options there are. */
    fun rows(sections: Collection<String>, options: Collection<StockFirst>): List<Row> = buildList {
        for (n in StockName.entries) {
            val here = sections.filter { StockName.of(it) == n }.sortedBy { StockName.place(it) }
            val top = options.filter { it.under == n && it in StockFirst.TOP }
            val end = options.filter { it.under == n && it in StockFirst.END }
            if (here.isEmpty() && top.isEmpty() && end.isEmpty()) continue
            add(Name(n))
            top.mapTo(this) { Option(n, it) }
            here.mapTo(this) { Section(n, it) }
            end.mapTo(this) { Option(n, it) }
        }
    }

    /** Sections that begin with the option they are named after: that one's row has the section's name, and the control beside it. */
    val ONE = setOf("Driving side", "Map", "Theme", "Day or night", "Screen sleep time", "Motion effects", "12 V battery", "Car health", "Tell me what's open", "Car data", "Automatic heated seats", "Close apps in the background", "Demo", "Help")

    fun at(rows: List<Row>, name: StockName): Int = rows.indexOfFirst { it is Name && it.name == name }.coerceAtLeast(0)

    /** Where a link to [section] leads: to the section, or, when it is the first of its name, to that name's heading. -1: it isn't there. */
    fun at(rows: List<Row>, section: String): Int {
        val i = rows.indexOfFirst { it is Section && it.title.equals(section, ignoreCase = true) }
        return if (i > 0 && rows.subList(0, i).none { it is Section && it.name == rows[i].name }) at(rows, rows[i].name) else i
    }
}

/**
 * The list and, beside it, the names: the lit one is where the list stands, a tap jumps to it. [look]: the key of [search] at
 * its top right (null: no search here), [find]: the open search in the list's place.
 */
@Composable
internal fun StockSettingsList(st: StockSettingsState, wide: Boolean, high: Float, look: (() -> Unit)? = null, search: SettingsSearchState? = null, find: (@Composable (Boolean) -> Unit)? = null, sections: @Composable () -> Unit) {
    // composed first: here each section only hands in what it has, so that the list below knows them from its first frame on
    Box(Modifier.size(0.dp)) { CompositionLocalProvider(LocalStockSettings provides st) { sections() } }
    ListPage(st, wide, high, look, search, find)
}

@Composable
private fun ListPage(st: StockSettingsState, wide: Boolean, high: Float, look: (() -> Unit)?, search: SettingsSearchState?, find: (@Composable (Boolean) -> Unit)?) {
    val c = Stock.colours
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val tabs = LocalTabs.current
    val titles = st.sections.keys.toSet()
    val options = remember(icc, tabs, titles) { StockName.entries.flatMap { n -> StockFirst.of(n, icc, tabs) { g -> titles.any { it.equals(g, ignoreCase = true) } } } }
    val rows = remember(titles, options) { StockList.rows(titles, options) }
    // the parts of a section that an option of the list's own already is
    st.firsts = remember(options) { (StockFirst.TOP + StockFirst.END).filter { it in options }.toSet() }
    val start = remember { st.at ?: st.whole?.let { StockList.at(rows, it) }?.takeIf { it >= 0 } ?: StockList.at(rows, st.open) }
    // room for the strip with the search's key: what the list jumps to stops under it, with little air over its heading
    val strip = if (look == null) 0.dp else if (wide) StockFindStrip else StockFindStripSmall
    val density = LocalDensity.current
    fun over(i: Int): Int = if (look == null || i <= 0) 0 else with(density) { (if (rows.getOrNull(i) is StockList.Name) 54.dp else 14.dp).roundToPx() }
    val list = rememberLazyListState(start, over(start))
    val here = remember(rows) { derivedStateOf { rows.getOrNull(list.firstVisibleItemIndex)?.name ?: st.open } }
    val scope = rememberCoroutineScope()
    val focus by SettingsFocus.flow.collectAsState()
    LaunchedEffect(focus, rows) {
        val f = focus ?: return@LaunchedEffect
        if (!SettingsFocus.isFor(f, f.group) || f.dev) return@LaunchedEffect
        val o = StockFirst.meant(f)?.takeIf { f.option != null }
        val i = if (o != null) rows.indexOfFirst { it is StockList.Option && it.option == o } else StockList.at(rows, f.outer ?: f.group)
        if (i < 0) return@LaunchedEffect
        list.scrollToItem(i, over(i))
        // a section inside another one goes on by itself (StockGroup)
        if (f.outer != null) return@LaunchedEffect
        // a row the search found scrolls to itself (settingsRow); one that isn't there lights up its section
        SettingsFound.comes(f.group); SettingsFound.rowMissing(f.group)
        SettingsFocus.done(f)
    }
    LaunchedEffect(here) { snapshotFlow { here.value }.collect { st.seen(it) } }
    Row(Modifier.fillMaxSize()) {
        Names(remember(rows) { StockName.entries.filter { n -> rows.any { it.name == n } } }, { here.value }, wide, high) { n -> search?.close(); scope.launch { StockList.at(rows, n).let { list.scrollToItem(it, over(it)) } } }
        Box(Modifier.weight(1f).fillMaxHeight().background(c.card, RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))) {
            CompositionLocalProvider(LocalStockSettings provides st, LocalStockNarrow provides !wide, LocalStockCompact provides true) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = if (wide) 40.dp else 14.dp, end = if (wide) 31.dp else 14.dp, top = strip, bottom = 40.dp)) {
                    itemsIndexed(rows, key = { _, r -> r.key }, contentType = { _, r -> if (r is StockList.Section) r.title else r::class }) { i, r ->
                        // a layer of its own: a scrolled frame moves it and draws none of its words again
                        // (the very first heading stands beside the search's key, in the strip that is free at the list's top)
                        Column(Modifier.graphicsLayer().fillMaxWidth().then(if (i == 0 && wide) Modifier.raised(strip - 6.dp) else Modifier)) { ListRow(r, first = i == 0, st.sections) }
                    }
                }
                if (look != null) { val px = with(LocalDensity.current) { StockFindFade.toPx() }; StockFindOver({ list.goneUnder(px) }, list, look) }
            }
            ListMark(list, rows.size)
            find?.invoke(true)
        }
    }
}

/** Drawn [by] higher than it stands, and that much less high (a hair is left: a list has no rows without any height). */
private fun Modifier.raised(by: Dp): Modifier = layout { m, k ->
    val p = m.measure(k); val up = by.roundToPx().coerceIn(0, (p.height - 1).coerceAtLeast(0))
    layout(p.width, p.height - up) { p.place(0, -up) }
}

/** On its own, so that a scroll into another name redraws these and not the list. */
@Composable
private fun Names(names: List<StockName>, here: () -> StockName, wide: Boolean, high: Float, onPick: (StockName) -> Unit) = StockNamesColumn(names, here(), wide, high, onPick = onPick)

@Composable
private fun ListRow(r: StockList.Row, first: Boolean, sections: Map<String, @Composable ColumnScope.() -> Unit>) {
    when (r) {
        is StockList.Name -> Text(r.name.label, Modifier.padding(start = 10.dp, top = if (first) 24.dp else 64.dp, bottom = 8.dp).semantics { heading() }, color = Stock.colours.ink,
            fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(if (LocalStockNarrow.current) StockType.Section else StockType.Page), lineHeight = 48.sp)
        is StockList.Option -> StockFirstView(listOf(r.option), more = { SettingsFocus.request(it) })
        is StockList.Section -> Column(Modifier.fillMaxWidth().padding(top = if (r.title in StockList.ONE) 26.dp else 34.dp)) {
            if (r.title !in StockList.ONE) StockHeading(r.title, Modifier.fillMaxWidth().padding(start = 10.dp, bottom = 2.dp).foundMark(r.title, null).semantics { heading() })
            CompositionLocalProvider(LocalStockGroup provides r.title, LocalSettingsSection provides r.title) { sections[r.title]?.invoke(this) }
        }
    }
}

/** How far down the list stands, by its rows: they are too different in height for more than that. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ListMark(list: LazyListState, rows: Int) {
    val colour = Stock.colours.secondary
    Box(Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).width(4.dp).fillMaxHeight().padding(vertical = 24.dp).graphicsLayer().drawBehind {
        val shown = list.layoutInfo.visibleItemsInfo
        val top = shown.firstOrNull() ?: return@drawBehind
        if (!list.canScrollForward && !list.canScrollBackward) return@drawBehind
        val h = 90.dp.toPx()
        val at = if (!list.canScrollForward) 1f else ((top.index + (-top.offset).coerceAtLeast(0) / top.size.coerceAtLeast(1).toFloat()) / rows.coerceAtLeast(1)).coerceIn(0f, 1f)
        drawRoundRect(colour, Offset(0f, (size.height - h) * at), Size(size.width, h), CornerRadius(size.width / 2))
    })
}

/** Set round the one list: names, lines and controls are smaller there, and stand in one row ([StockBeside]). */
internal val LocalStockCompact = androidx.compose.runtime.staticCompositionLocalOf { false }

/** One option of the one list: its name and a short line, and its control in the same row. In a section named after it ([StockList.ONE]) its name is that heading. */
@Composable
internal fun StockCompactSetting(title: String, line: String?, control: (@Composable () -> Unit)?, found: String = title) {
    val section = LocalStockGroup.current
    val own = section.equals(title, ignoreCase = true)
    StockBeside(Modifier.fillMaxWidth().padding(top = 14.dp).then(if (own && section in StockList.ONE) Modifier.foundMark(LocalSettingsSection.current, null) else Modifier.settingsRow(found)), {
        Column(Modifier.padding(start = 10.dp).heightIn(min = if (control == null) 0.dp else 60.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            if (own && section in StockList.ONE) StockHeading(section!!, Modifier.semantics { heading() })
            else if (!own) Text(title, color = Stock.colours.ink, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = StockType.Body, lineHeight = 28.sp)
            if (!line.isNullOrBlank()) StockLine(line, color = NovaColors.Muted, small = true)
        }
    }, control)
}

/** Pure: how wide a control may be in a row of [width] dp, so that its name keeps its room; and the least a name gets. */
internal object StockRowShares {
    const val GAP = 20f
    fun words(width: Float): Float = if (width >= 460f) 200f else width
    fun control(width: Float): Float = if (width >= 460f) width - words(width) - GAP else width
}

/** [words] at the left and [control] at the right of one row; a control that leaves them no room stands under them. */
@Composable
internal fun StockBeside(modifier: Modifier, words: @Composable () -> Unit, control: (@Composable () -> Unit)?) = Layout({ Box { words() }; if (control != null) Box { control() } }, modifier) { m, k ->
    val w = k.maxWidth
    val keys = m.getOrNull(1)?.measure(Constraints(maxWidth = StockRowShares.control(w.toDp().value).dp.roundToPx().coerceIn(0, w)))
    val gap = StockRowShares.GAP.dp.roundToPx()
    val beside = keys != null && w - keys.width - gap >= StockRowShares.words(w.toDp().value).dp.roundToPx() - 1
    val said = m[0].measure(Constraints(maxWidth = if (beside) w - keys!!.width - gap else w))
    val h = if (beside) maxOf(said.height, keys!!.height) else said.height + (keys?.let { it.height + gap / 2 } ?: 0)
    layout(w, h) {
        said.place(0, if (beside) (h - said.height) / 2 else 0)
        keys?.place(if (beside) w - keys.width else 0, if (beside) (h - keys.height) / 2 else said.height + gap / 2)
    }
}

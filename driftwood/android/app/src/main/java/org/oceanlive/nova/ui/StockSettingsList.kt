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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/*
 * Settings as one long list, the other way OV Oops can lay them out (Settings, Display, "Settings layout"): every section under its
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
    val ONE = setOf("Driving side", "Theme", "Language", "Appearance", "Roof", "Screen sleep time", "Motion effects", "12 V battery", "Car health", "Tell me what's open", "Car data", "Automatic heated seats", "Close background apps", "Demo", "Help")

    fun at(rows: List<Row>, name: StockName): Int = rows.indexOfFirst { it is Name && it.name == name }.coerceAtLeast(0)

    /** Where a link to [section] leads: to the section, or, when it is the first of its name, to that name's heading. -1: it isn't there. */
    fun at(rows: List<Row>, section: String): Int {
        val i = rows.indexOfFirst { it is Section && it.title.equals(section, ignoreCase = true) }
        return if (i > 0 && rows.subList(0, i).none { it is Section && it.name == rows[i].name }) at(rows, rows[i].name) else i
    }
}

/**
 * The list and, beside it, the names: the lit one is where the list stands, a tap jumps to it. [look]: opens the [search], whose
 * field is over the list (null: no search here), [find]: the open search in the list's place.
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
    // what the list jumps to stops with little air over its heading
    val density = LocalDensity.current
    fun over(i: Int): Int = if (look == null || i <= 0) 0 else with(density) { (if (rows.getOrNull(i) is StockList.Name) 54.dp else 14.dp).roundToPx() }
    val list = remember { st.resumeRow.let { r -> androidx.compose.foundation.lazy.LazyListState(r ?: start, if (r != null) st.resume ?: 0 else over(start)) } }
    val screen = rememberScreenId()
    LaunchedEffect(list, screen) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (i, into) -> SettingsKept.note(screen) { copy(row = i, down = into) } }
    }
    val here = remember(rows) { derivedStateOf { rows.getOrNull(list.firstVisibleItemIndex)?.name ?: st.open } }
    val scope = rememberCoroutineScope()
    val focus by SettingsFocus.flow.collectAsState()
    LaunchedEffect(focus, rows) {
        val f = focus ?: return@LaunchedEffect
        if (!SettingsFocus.isFor(f, f.group) || f.dev) return@LaunchedEffect
        val o = StockFirst.meant(f)?.takeIf { f.option != null }
        // an option that has no row of its own here stands in its section
        val i = (if (o != null) rows.indexOfFirst { it is StockList.Option && it.option == o } else -1).takeIf { it >= 0 } ?: StockList.at(rows, f.outer ?: f.group)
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
            AsRead { StockFindCard(look, wide) {
                CompositionLocalProvider(LocalStockSettings provides st, LocalStockNarrow provides !wide, LocalStockCompact provides true, LocalSignRoom provides wide) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = if (wide) STOCK_START else 14.dp, end = if (wide) STOCK_END else 14.dp, bottom = 40.dp)) {
                    itemsIndexed(rows, key = { _, r -> r.key }, contentType = { _, r -> if (r is StockList.Section) r.title else r::class }) { i, r ->
                        // a layer of its own: a scrolled frame moves it and draws none of its words again
                        Column(Modifier.graphicsLayer().fillMaxWidth()) { ListRow(r, first = i == 0, st.sections) }
                    }
                }
                }
                ListMark(list, rows.size)
            } }
            find?.invoke(true)
        }
    }
}

/** On its own, so that a scroll into another name redraws these and not the list. */
@Composable
private fun Names(names: List<StockName>, here: () -> StockName, wide: Boolean, high: Float, onPick: (StockName) -> Unit) = StockNamesColumn(names, here(), wide && StockNames.fit(high), high, onPick = onPick)

@Composable
private fun ListRow(r: StockList.Row, first: Boolean, sections: Map<String, @Composable ColumnScope.() -> Unit>) {
    when (r) {
        is StockList.Name -> StockNameHeading(r.name, Modifier.padding(top = if (first) 24.dp else 64.dp, bottom = 8.dp))
        is StockList.Option -> StockFirstView(listOf(r.option), more = { SettingsFocus.request(it) })
        is StockList.Section -> Column(Modifier.fillMaxWidth().padding(top = if (r.title in StockList.ONE) 26.dp else 34.dp)) {
            if (r.title !in StockList.ONE) StockHeading(r.title, Modifier.fillMaxWidth().padding(start = 10.dp, bottom = 2.dp).foundMark(r.title, null).settingSign(r.title).semantics { heading() })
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

/** Set round the one list: names, lines and controls are smaller there. */
internal val LocalStockCompact = androidx.compose.runtime.staticCompositionLocalOf { false }

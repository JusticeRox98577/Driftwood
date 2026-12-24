package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.HistoryProvider

/** Pure: finds sections and rows of Settings ([SettingsIndex]) by what is typed. */
object SettingsSearch {
    private val WIFI = Regex("\\bwi fi\\b", RegexOption.IGNORE_CASE)
    private val MARKS = Regex("\\p{Mn}+")

    /** Pure: [s] without accents, so "cámara" and "camara" are the same word. */
    fun fold(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(MARKS, "")

    /** Pure: the words of [s] to match on, as the guide's search has them ("Wi-Fi": wi, fi and wifi). */
    fun tokens(s: String): Set<String> = HelpContent.tokens(fold(s))

    /**
     * Pure: what [here] offers that matches every word of [query], best first: a word in the title counts most, then
     * its section or its other words, then the text under it. A row is only found by something of its own, not by its
     * section's name alone (that finds the section).
     */
    fun find(query: String, here: SettingsHere, entries: List<SettingsEntry> = SettingsIndex.entries, limit: Int = 40): List<SettingsEntry> {
        // "co-pilot" and "Wi-Fi" are one word here; as two words only when that finds nothing ("wi" alone is also "with")
        val q = fold(query).replace(WIFI, "wifi")
        val offered = entries.filter { it.offered(here) }
        for (words in listOf(asked(q.replace("-", "")), asked(q)).distinct()) {
            if (words.none { it.length >= 2 }) continue
            val hits = offered.mapNotNull { e -> score(e, words).takeIf { it > 0 }?.let { e to it } }
            if (hits.isNotEmpty()) return hits.sortedByDescending { it.second }.map { it.first }.take(limit)
        }
        return emptyList()
    }

    private fun asked(q: String): List<String> {
        val all = HelpContent.normalize(q).split(' ').filter { it.isNotEmpty() }
        return all.filter { it !in HelpContent.STOP }.ifEmpty { all }
    }

    private fun score(e: SettingsEntry, words: List<String>): Int {
        var sum = 0
        var own = false
        for (w in words) {
            val s = when {
                HelpContent.matches(w, e.titleTokens) -> 6
                HelpContent.matches(w, e.wordTokens) -> 3
                HelpContent.matches(w, e.aboutTokens) -> 1
                HelpContent.matches(w, e.placeTokens) -> { sum += 2; continue }
                else -> return 0
            }
            own = true
            sum += s
        }
        if (!own) return 0
        // the title's own first word, then a whole section, before the rest
        if (HelpContent.normalize(fold(e.title)).startsWith(words.joinToString(" "))) sum += 3
        return sum * 2 + if (e.row == null) 1 else 0
    }
}

/** The row or section a search result opened, until it has scrolled into view and its highlight has faded. */
object SettingsFound {
    class Target(val section: SettingsSection, val row: String?, val at: Long) { var taken = false }

    internal var target: Target? by mutableStateOf(null)
        private set

    /** Opens [e] in Settings: its page and its section open (SettingsFocus), then the row scrolls into view. */
    fun open(e: SettingsEntry, now: Long = System.currentTimeMillis()) {
        target = Target(e.section, e.row, now)
        SettingsFocus.request(e.section, now = now)
    }

    /** Pure: [t] is this row ([row] null: the section's own title) and was asked for just now, not minutes ago. */
    internal fun isFor(t: Target?, section: SettingsSection?, row: String?, now: Long = System.currentTimeMillis()): Boolean =
        t != null && section != null && t.section == section && t.row == row && now - t.at in 0..SettingsFocus.FRESH_MS

    /** The row asked for in [section] is drawn and scrolls to itself. */
    internal fun shownIn(section: SettingsSection): Boolean = target?.let { it.section == section && it.row != null && it.taken } == true

    /** The row asked for in [section] isn't on the page now (it needs an adapter connected, say): the section lights up instead. */
    internal fun rowMissing(section: SettingsSection) {
        val t = target ?: return
        if (t.section == section && t.row != null && !t.taken) target = Target(section, null, t.at)
    }

    internal fun done(t: Target) { if (target === t) target = null }
}

/** The settings section around a row (ui/Components.kt Group); null outside Settings, where nothing is searched. */
val LocalSettingsSection = staticCompositionLocalOf<SettingsSection?> { null }

/** Makes this row findable by the settings search as [title] (SettingsIndex has its line). */
@Composable
fun Modifier.settingsRow(title: String): Modifier = foundMark(LocalSettingsSection.current, title)

/** A settings row's title: a Text the settings search can find, scroll to and light up. */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, fontSize: TextUnit = TextUnit.Unspecified,
             fontWeight: FontWeight? = null, fontFamily: FontFamily? = null) =
    Text(text, modifier.settingsRow(text), color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily)

/** Scrolls to this and lights it up for a moment when the search opened it. Costs one state read while it didn't. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.foundMark(section: SettingsSection?, row: String?): Modifier {
    if (section == null) return this
    val t = SettingsFound.target
    if (t == null || t.section != section || t.row != row) return this
    val bring = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    val density = LocalDensity.current
    LaunchedEffect(t) {
        if (!SettingsFound.isFor(t, section, row)) { SettingsFound.done(t); return@LaunchedEffect }
        t.taken = true
        if (row != null) {
            delay(460)                                  // the section opens first (Group)
            // with what goes with it: the text and the buttons under the title
            val r = with(density) { Rect(0f, -48.dp.toPx(), 1f, 150.dp.toPx()) }
            runCatching { bring.bringIntoView(r) }
        } else delay(460)
        light.animateTo(1f, tween(160))
        delay(1400)
        light.animateTo(0f, tween(500))
        SettingsFound.done(t)
    }
    val c = LocalContentColor.current.takeIf { it != Color.Unspecified } ?: NovaColors.Ink
    return bringIntoViewRequester(bring).drawBehind {
        val a = light.value
        if (a <= 0f) return@drawBehind
        val x = 10.dp.toPx(); val y = 5.dp.toPx()
        val at = Offset(-x, -y); val full = Size(size.width + 2 * x, size.height + 2 * y); val round = CornerRadius(12.dp.toPx())
        drawRoundRect(c.copy(alpha = .10f * a), at, full, round)
        drawRoundRect(c.copy(alpha = .75f * a), at, full, round, style = Stroke(2.dp.toPx()))
    }
}

/** Whether the search is open and what is typed; kept when the floating Driftwood is made again after a hide. */
@Stable
class SettingsSearchState internal constructor(private val shown: MutableState<Boolean>, private val typed: MutableState<String>) {
    val open: Boolean get() = shown.value
    var query: String
        get() = typed.value
        set(v) { typed.value = v.take(80) }

    /** Opened by a tap just now: the field takes the focus and the keyboard comes up, once. */
    internal var fresh = false

    fun show() { typed.value = ""; fresh = true; shown.value = true }
    fun close() { shown.value = false; typed.value = "" }
}

@Composable
fun rememberSettingsSearch(): SettingsSearchState {
    val shown = rememberSaveable { mutableStateOf(false) }
    val typed = rememberSaveable { mutableStateOf("") }
    return remember { SettingsSearchState(shown, typed) }
}

/**
 * A page of settings: [page], or the start page (null). Its title at the top left, after a Back to the start page, the
 * search at the top right, and [content], which scrolls and is told how much of it is seen at once. The open search
 * takes the page's place, with the same field and results on every page; closed, the page comes back as it was. So
 * does each page when it is opened again: where it was scrolled to, and its open sections.
 */
@Composable
fun SettingsPage(page: SettingsCategory?, search: SettingsSearchState, here: () -> SettingsHere, onBack: () -> Unit, content: @Composable ColumnScope.(Dp) -> Unit) {
    val kept = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize().glass().padding(horizontal = 28.dp)) {
        if (search.open) {
            SearchPane(search, here())
            return@Column
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (page != null) OutlinedButton(onClick = onBack, contentPadding = PaddingValues(start = 14.dp, end = 22.dp),
                modifier = Modifier.height(64.dp).semantics { contentDescription = "Back to settings" }) {
                Icon(NovaIcon.CHEVRON_LEFT, NovaColors.Cyan, 26.dp)
                Text("Settings", fontSize = 20.sp, modifier = Modifier.padding(start = 6.dp))
            }
            Text(page?.title ?: "Settings", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = if (page == null) NovaType.Lead else 26.sp,
                color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = if (page != null) 18.dp else 4.dp).semantics { heading() })
            SearchButton(NovaIcon.SEARCH, "Search settings") { search.show() }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val seen = maxHeight
            kept.SaveableStateProvider(page?.id ?: "start") {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) { content(seen) }
            }
        }
    }
}

@Composable
private fun SearchButton(icon: NovaIcon, label: String, onClick: () -> Unit) =
    Box(Modifier.size(52.dp).press(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Icon(icon, NovaColors.Cyan, 26.dp)
    }

/** The open search: the field with Clear and Close, and the results as you type. Typing waits for Park, like Help's search. [first]: results to start with (previews). */
@Composable
internal fun ColumnScope.SearchPane(search: SettingsSearchState, now: SettingsHere, first: List<SettingsEntry>? = null) {
    val context = LocalContext.current
    val parked by rememberParked()
    // leaving Park: what was typed goes, with its results
    LaunchedEffect(parked) { if (!parked) search.query = "" }
    // Back closes the search first (no dispatcher in a preview)
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { search.close() }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (search.fresh && parked) runCatching { field.requestFocus(); keyboard?.show() }
        search.fresh = false
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (parked) OutlinedTextField(
            value = search.query, onValueChange = { search.query = it }, singleLine = true,
            textStyle = TextStyle(fontSize = 20.sp, color = NovaColors.Ink, fontFamily = Body),
            placeholder = { Text("Search settings", fontSize = 20.sp, color = NovaColors.Muted) },
            trailingIcon = if (search.query.isEmpty()) null else ({
                Box(Modifier.size(48.dp).press { search.query = ""; field.requestFocus() }.semantics { contentDescription = "Clear" },
                    contentAlignment = Alignment.Center) { Text("✕", fontSize = 20.sp, color = NovaColors.Muted) }
            }),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            modifier = Modifier.weight(1f).focusRequester(field),
        ) else Text("Search works in Park.", color = NovaColors.Muted, fontSize = 20.sp, modifier = Modifier.weight(1f).padding(start = 4.dp))
        OutlinedButton(onClick = { search.close() }) { Text("Close", fontSize = 18.sp) }
    }
    val q = if (parked) search.query.trim() else ""
    // off the main thread, once typing pauses for a moment (null: not searched yet; the last results stay meanwhile)
    val hits by produceState(first, q, now) {
        if (q.length < 2) { value = null; return@produceState }
        delay(120)
        value = withContext(Dispatchers.Default) {
            SettingsSearch.find(q, now.copy(coastPlay = runCatching { HistoryProvider.coastPlayHere(context.packageManager) == true }.getOrDefault(false)))
        }
    }
    SearchResults(q, hits, Modifier.weight(1f)) { e -> keyboard?.hide(); search.close(); SettingsFound.open(e) }
}

/** The results: the title, where it is, and the start of its text. */
@Composable
internal fun SearchResults(query: String, hits: List<SettingsEntry>?, modifier: Modifier = Modifier, onPick: (SettingsEntry) -> Unit) {
    LazyColumn(modifier.fillMaxWidth()) {
        if (query.isNotEmpty() && hits?.isEmpty() == true) item(key = "none") {
            Text("Nothing found for \"$query\". Try a shorter word.", color = NovaColors.Muted, fontSize = 20.sp, modifier = Modifier.padding(top = 12.dp))
        }
        if (query.isNotEmpty()) items(hits.orEmpty()) { e ->
            Column(Modifier.fillMaxWidth().padding(top = 10.dp).glass(rounded(22.dp), CardFill).press { onPick(e) }
                .padding(horizontal = 20.dp, vertical = 14.dp)) {
                Text(e.place, color = NovaColors.Cyan, fontSize = NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(e.title, color = NovaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                if (e.about.isNotEmpty()) Text(e.about, color = NovaColors.Muted, fontSize = NovaType.Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        item(key = "end") { Spacer(Modifier.height(24.dp)) }
    }
}

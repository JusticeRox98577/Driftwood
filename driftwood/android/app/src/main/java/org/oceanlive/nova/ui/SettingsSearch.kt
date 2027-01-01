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
import org.oceanlive.nova.ui.kit.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.HistoryProvider
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.voice.VoiceNav

/** Pure: finds sections and rows of Settings ([SettingsIndex]) by what is typed. */
object SettingsSearch {
    private val WIFI = Regex("\\bwi fi\\b", RegexOption.IGNORE_CASE)
    private val AC = Regex("\\ba ?/ ?c\\b", RegexOption.IGNORE_CASE)
    private val A_C = Regex("\\ba[ .]c\\b", RegexOption.IGNORE_CASE)
    // "script=Latin", not "IsLatin": Android 8.1 refuses that one, and the search crashed at the second letter
    private val LATIN_MARKS = Regex("(?<=\\p{script=Latin})\\p{Mn}+")

    /** Pure: [s] without Latin accents, so "cámara" and "camara" are the same word, and with "A/C" as the one word "ac". Cyrillic letters such as й and ї keep their marks. */
    fun fold(s: String): String = java.text.Normalizer.normalize(
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(LATIN_MARKS, ""),
        java.text.Normalizer.Form.NFC,
    ).replace(AC, "ac")

    /** Pure: the words of [s] to match on, as the guide's search has them ("Wi-Fi": wi, fi and wifi). */
    fun tokens(s: String): Set<String> = HelpContent.tokens(fold(s))

    /**
     * Pure: what [here] offers that matches every word of [query], best first: a word in the title counts most, then
     * its section or its other words, then what it stands for in OV Oops, then the text under it; a whole word before the
     * beginning of a longer one. A row is only found by something of its own, not by its section's name alone (that finds
     * the section).
     */
    fun find(query: String, here: SettingsHere, offered: List<SettingsEntry> = SettingsIndex.of(here), limit: Int = 40): List<SettingsEntry> {
        // "co-pilot" and "Wi-Fi" are one word here; as two words only when that finds nothing ("wi" alone is also "with")
        val q = fold(query).replace(WIFI, "wifi").replace(A_C, "ac")
        for (words in listOf(asked(q.replace("-", "")), asked(q)).distinct()) {
            if (words.none { it.length >= 2 }) continue
            // two letters that are a word somewhere mean that word ("ac"), and not all the longer ones they begin ("access", "account")
            val whole = words.filterTo(HashSet()) { w -> w.length < 3 && offered.any { e -> w in e.titleTokens || w in e.wordTokens || w in e.alsoTokens } }
            val hits = offered.mapNotNull { e -> score(e, words, whole).takeIf { it > 0 }?.let { e to it } }
            if (hits.isNotEmpty()) return hits.sortedByDescending { it.second }.map { it.first }.take(limit)
        }
        return emptyList()
    }

    private fun asked(q: String): List<String> {
        val all = HelpContent.normalize(q).split(' ').filter { it.isNotEmpty() }
        return all.filter { it !in HelpContent.STOP }.ifEmpty { all }
    }

    /** [whole]: the words that count only as they are. */
    private fun score(e: SettingsEntry, words: List<String>, whole: Set<String>): Int {
        var sum = 0
        var own = false
        for (w in words) {
            val only = w in whole
            val s = maxOf(worth(w, e.titleTokens, 12, only), worth(w, e.wordTokens, 6, only), worth(w, e.alsoTokens, 4, only), worth(w, e.aboutTokens, 2, only))
            if (s == 0 && worth(w, e.placeTokens, 4, only) == 0) return 0
            if (s > 0) own = true
            sum += if (s > 0) s else 4
        }
        if (!own) return 0
        // the title's own first words before the rest, and first of all the title that is just that
        val title = HelpContent.normalize(fold(e.title))
        val asked = words.joinToString(" ")
        if (title == asked) sum += 8 else if (title.startsWith("$asked ")) sum += 7 else if (title.startsWith(asked)) sum += 6
        // then a whole section, or an option of OV Oops' first view, before what stands in one
        return sum + if (e.row == null || e.first?.title == e.row) 1 else 0
    }

    /** Pure: what [w] counts in [tokens], a place worth [most]: whole a little more, and the beginning of a longer word not at all when [only] the word itself is meant. */
    private fun worth(w: String, tokens: Set<String>, most: Int, only: Boolean): Int = when {
        w in tokens || w + "s" in tokens || w.length > 3 && w.endsWith("s") && w.dropLast(1) in tokens -> most + 1
        !only && HelpContent.matches(w, tokens) -> most
        else -> 0
    }
}

/** The row or section a search result opened, until it has scrolled into view and its highlight has faded. */
object SettingsFound {
    /** [option]: it stands on OV Oops' first view, as this option or in it. Without one the same name behind "More" is meant ("Natural voice" is in both). */
    class Target internal constructor(val section: String, val row: String?, val at: Long, internal val option: StockFirst? = null) { var taken = false }

    internal var target: Target? by mutableStateOf(null)
        private set

    /** Opens [e] in Settings: its section opens, or OV Oops' first view with it (SettingsFocus), then the row scrolls into view. */
    fun open(e: SettingsEntry, now: Long = System.currentTimeMillis()) {
        target = Target(e.section, e.row, now, e.first)
        SettingsFocus.request(e.section, now = now, outer = e.outer, dev = e.dev, option = e.first?.name)
    }

    /** Pure: [t] means this row ([row] null: the section's own title), which stands in the first view's [option] or on none. */
    internal fun means(t: Target?, section: String?, row: String?, option: StockFirst? = null): Boolean =
        t != null && section != null && t.section == section && t.row == row && t.option == option

    /** Pure: the same, and it was asked for just now, not minutes ago. */
    internal fun isFor(t: Target?, section: String?, row: String?, now: Long = System.currentTimeMillis(), option: StockFirst? = null): Boolean =
        means(t, section, row, option) && now - t!!.at in 0..SettingsFocus.FRESH_MS

    /** The row asked for in [section] is drawn and scrolls to itself. */
    internal fun shownIn(section: String): Boolean = target?.let { it.section == section && it.row != null && it.taken } == true

    /** A row of [section] was asked for and hasn't been drawn yet. */
    internal fun waits(section: String): Boolean = target?.let { it.section == section && it.row != null && !it.taken } == true

    /** Just this [row] of [section] was asked for: what it stands in opens for it. */
    internal fun waits(section: String, row: String): Boolean = waits(section) && target?.row == row

    /** Gives that row a moment: what is read first, from a file or the car, is there a little later. */
    internal suspend fun comes(section: String) { withTimeoutOrNull(1_500) { while (waits(section)) delay(50) } }

    /** The row asked for in [section] isn't on the page now (it needs an adapter connected, say): the section lights up instead, or [instead], the option it is in. */
    internal fun rowMissing(section: String, instead: String? = null) {
        val t = target ?: return
        if (t.section == section && t.row != null && !t.taken && t.row != instead) target = Target(section, instead, t.at, t.option)
    }

    internal fun done(t: Target) { if (target === t) target = null }
}

/** The settings section around a row (ui/Components.kt Group, OV Oops' ui/StockSettings.kt); null outside Settings, where nothing is searched. */
val LocalSettingsSection = staticCompositionLocalOf<String?> { null }

/** The option of OV Oops' first view around a row (ui/StockFirst.kt); null behind "More", in the one list's sections and in every other look. */
internal val LocalStockOption = staticCompositionLocalOf<StockFirst?> { null }

/** Makes this row findable by the settings search as [title] (SettingsIndex has its line). */
@Composable
fun Modifier.settingsRow(title: String, close: Boolean = LocalStockCompact.current): Modifier = foundMark(LocalSettingsSection.current, title, close)

/** A settings row's title: a Text the settings search can find, scroll to and light up. */
@Composable
fun RowTitle(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, fontSize: TextUnit = TextUnit.Unspecified,
             fontWeight: FontWeight? = null, fontFamily: FontFamily? = null) =
    Text(text, modifier.settingsRow(text).rowSign(text, if (color == NovaColors.Muted) color else NovaColors.Ink), color = color, fontSize = fontSize, fontWeight = fontWeight, fontFamily = fontFamily)

/**
 * Scrolls to this and lights it up for a moment when the search opened it. Costs one state read while it didn't. [close]:
 * what stands over or under it in OV Oops is near (the line under a section's name, the one list's rows), so the frame is too.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.foundMark(section: String?, row: String?, close: Boolean = row == null || LocalStockCompact.current): Modifier {
    if (section == null) return this
    val t = SettingsFound.target
    val option = LocalStockOption.current
    if (t == null || !SettingsFound.means(t, section, row, option)) return this
    val bring = remember { BringIntoViewRequester() }
    val preview = LocalInspectionMode.current
    val light = remember { Animatable(if (preview) 1f else 0f) }        // a picture test shows it lit
    val density = LocalDensity.current
    val stock = Stock.on
    val narrow = LocalStockNarrow.current
    val sign = LocalSignRoom.current
    LaunchedEffect(t) {
        if (!SettingsFound.isFor(t, section, row, option = option)) { SettingsFound.done(t); return@LaunchedEffect }
        t.taken = true
        if (row != null) {
            delay(460)                                  // the section opens first (Group)
            // with what goes with it: the text and the buttons under the title
            // (in OV Oops the control under a line of words too)
            val r = with(density) { if (stock) Rect(0f, -20.dp.toPx(), 1f, (if (narrow) 200.dp else 340.dp).toPx()) else Rect(0f, -48.dp.toPx(), 1f, 150.dp.toPx()) }
            runCatching { bring.bringIntoView(r) }
        } else delay(460)
        light.animateTo(1f, tween(160))
        delay(1400)
        light.animateTo(0f, tween(500))
        SettingsFound.done(t)
    }
    // OV Oops lights it in the colour of what is on there, with the round corners of its cards
    val c = if (stock) Stock.colours.on else LocalContentColor.current.takeIf { it != Color.Unspecified } ?: NovaColors.Ink
    return bringIntoViewRequester(bring).drawBehind {
        val a = light.value
        if (a <= 0f) return@drawBehind
        val x = (if (stock) 12.dp else 10.dp).toPx(); val y = (if (!stock) 5.dp else if (close) 6.dp else 14.dp).toPx()
        // round the sign in the margin too
        val left = x + if (sign) (if (stock) 28.dp else SIGN + SIGN_AIR - 4.dp).toPx() else 0f
        val at = Offset(-left, -y); val full = Size(size.width + left + x, size.height + 2 * y); val round = CornerRadius((if (stock) 20.dp else 12.dp).toPx())
        drawRoundRect(c.copy(alpha = (if (stock) .22f else .10f) * a), at, full, round)
        drawRoundRect(c.copy(alpha = (if (stock) 1f else .75f) * a), at, full, round, style = Stroke((if (stock) 3.dp else 2.dp).toPx()))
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

/** The picture tests' own, open or not, in place of Settings' ([rememberSettingsSearch]). */
internal val LocalSettingsSearch = staticCompositionLocalOf<SettingsSearchState?> { null }

@Composable
fun rememberSettingsSearch(): SettingsSearchState {
    LocalSettingsSearch.current?.let { return it }
    val shown = rememberSaveable { mutableStateOf(false) }
    val typed = rememberSaveable { mutableStateOf("") }
    return remember { SettingsSearchState(shown, typed) }
}

/**
 * A page of settings: the search's field, its [title] with its picture [icon] (and [onBack]), and the sections, which
 * scroll. The open search takes the page's place, with the same field and results on every page; closed, the sections
 * come back as they were. [toDev]: turns to the page a result is on (Developer tools or the regular settings). OV Oops has
 * the car's own header over a page like this, and its nine names a frame of their own (ui/StockSettings.kt).
 */
@Composable
fun SettingsPage(title: String, search: SettingsSearchState, here: () -> SettingsHere, toDev: (Boolean) -> Unit, onBack: (() -> Unit)? = null, icon: NovaIcon? = null, content: @Composable ColumnScope.() -> Unit) = AsRead { PageOf(title, search, here, toDev, onBack, icon, content) }

@Composable
private fun PageOf(title: String, search: SettingsSearchState, here: () -> SettingsHere, toDev: (Boolean) -> Unit, onBack: (() -> Unit)?, icon: NovaIcon?, content: @Composable ColumnScope.() -> Unit) {
    val kept = rememberSaveableStateHolder()
    if (Stock.on) {
        StockToolsPage(title, search, here, toDev, onBack = onBack ?: {}) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 28.dp, end = 28.dp, bottom = 8.dp)) { content() }
        }
        return
    }
    if (onBack != null && LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
    Column(Modifier.fillMaxSize().glass().padding(horizontal = 28.dp)) {
        if (search.open) {
            SearchPane(search, here(), toDev = toDev)
            return@Column
        }
        BoxWithConstraints { val small = maxWidth < 900.dp; Column {
            SettingsSearchField(Modifier.padding(top = if (small) 12.dp else 18.dp), small) { search.show() }
            Row(Modifier.fillMaxWidth().padding(top = if (small) 6.dp else 12.dp, bottom = if (small) 2.dp else 6.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) Box(Modifier.padding(end = if (small) 10.dp else 18.dp).size(56.dp).press(onClick = onBack).edge(1.dp, NovaColors.Edge, rounded(18.dp)).semantics { contentDescription = "Back to settings" },
                    contentAlignment = Alignment.Center) { Icon(NovaIcon.CHEVRON_LEFT, NovaColors.Cyan, 28.dp, Modifier.asRead()) }
                if (icon != null) Icon(icon, NovaColors.Cyan, if (small) 32.dp else 44.dp)
                Text(title, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = if (small) 27.sp else 38.sp, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = if (icon != null) (if (small) 12.dp else 18.dp) else 4.dp).semantics { heading() })
            }
        } }
        kept.SaveableStateProvider(title) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) { content() }
        }
    }
}

/** The open search: the field with Clear and Close, and the results as you type. In any gear. [first]: results to start with (previews). */
@Composable
internal fun ColumnScope.SearchPane(search: SettingsSearchState, now: SettingsHere, first: List<SettingsEntry>? = null, toDev: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val stock = Stock.on
    // Back closes the search first (no dispatcher in a preview)
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { search.close() }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (search.fresh) runCatching { field.requestFocus(); keyboard?.show() }
        search.fresh = false
    }
    if (stock) Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp).heightIn(min = 70.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        StockSearch(search.query, { search.query = it }, "Search settings", Modifier.weight(1f).focusRequester(field), onClear = { search.query = ""; field.requestFocus() }) { keyboard?.hide() }
        StockButton("Close", filled = false) { search.close() }
    } else Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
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
        )
        OutlinedButton(onClick = { search.close() }) { Text("Close", fontSize = 18.sp) }
    }
    val q = search.query.trim()
    // what only the system can say is asked once, as the search opens
    val asked by produceState(now) { value = withContext(Dispatchers.IO) { now.looked(context) } }
    val here = now.copy(coastPlay = asked.coastPlay, cameras = asked.cameras, fisker = asked.fisker)
    // off the main thread, once typing pauses for a moment (null: not searched yet; the last results stay meanwhile)
    // (a picture test has them at once)
    val drawn = if (first == null && LocalInspectionMode.current && q.length >= 2) remember(q, here) { SettingsSearch.find(q, here) } else first
    val hits by produceState(drawn, q, here) {
        if (q.length < 2) { value = null; return@produceState }
        delay(120)
        value = withContext(Dispatchers.Default) { SettingsSearch.find(q, here) }
    }
    val pick = { e: SettingsEntry ->
        keyboard?.hide(); search.close()
        val other = e.page
        if (other == null) { toDev(e.dev); SettingsFound.open(e) }
        else { if (other.part != null) VoiceNav.open(other.tab, other.part); openTab(other.tab) }
    }
    if (stock) StockFoundList(q, hits, Modifier.weight(1f), pick) else SearchResults(q, hits, Modifier.weight(1f), pick)
}

/** With what only the system can say: whether CoastPlay is here, a bridge for the cameras, and Fisker's own launcher. Off the main thread. */
private fun SettingsHere.looked(context: android.content.Context): SettingsHere {
    fun ask(what: () -> Boolean): Boolean = runCatching(what).getOrDefault(false)
    return copy(coastPlay = ask { HistoryProvider.coastPlayHere(context.packageManager) == true }, cameras = icc && ask { LiveCamera.offered(context) },
        fisker = icc && oops && ask { BackButtonService.fiskerOpenable(context) })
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

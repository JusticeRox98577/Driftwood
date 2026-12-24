package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

/** Text sizes for the car: read at arm's length, at a glance. */
private val TitleSize = 28.sp
private val EntrySize = 24.sp
private val BodySize = 20.sp

/**
 * Settings, Help: the Nova guide inside Nova (ui/HelpContent.kt). A list of sections; a section shows its topics in
 * big text, with buttons that open the matching setting or tab ([onTarget]). A search box finds any topic, but typing
 * waits for Park like everywhere else in Nova: while driving only the section list shows (no keyboard, no results).
 * Opened from Settings (Help) and by saying "help" or "open help".
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun HelpScreen(onBack: () -> Unit, available: (HelpTarget) -> Boolean = { true }, onTarget: (HelpTarget) -> Unit) {
    val context = LocalContext.current
    val doc by produceState<HelpDoc?>(null) { value = withContext(Dispatchers.IO) { HelpContent.load(context) } }
    // only Park/not Park, so a speed update doesn't redraw the whole guide
    val parked by remember { Hub.state.map { Driving.parked(it.vehicle) }.distinctUntilChanged() }
        .collectAsState(Driving.parked(Hub.state.value.vehicle))
    // saveable: the floating Nova, made again after a hide, comes back on the same page
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(-1) }        // the section shown, -1 = the list
    var jump by rememberSaveable { mutableStateOf(-1) }        // the topic to scroll to in it (from a search hit)
    // leaving Park: the search goes (typing and its results wait for Park)
    LaunchedEffect(parked) { if (!parked) query = "" }

    val d = doc
    val list = rememberLazyListState()
    LaunchedEffect(open, jump) { if (open >= 0) list.scrollToItem(if (jump >= 0) jump + 1 else 0) else list.scrollToItem(0) }

    // Back in a topic: the list of topics, as the button at the top (from the list, Settings takes it)
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler(enabled = open >= 0) { open = -1; jump = -1 }
    Column(Modifier.fillMaxSize().glass().padding(horizontal = 28.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { if (open >= 0) { open = -1; jump = -1 } else onBack() }) {
                Text(when {
                    open < 0 -> "‹  Back to settings"
                    parked && query.isNotBlank() -> "‹  Back to results"     // opened from a search hit
                    else -> "‹  All topics"
                }, fontSize = 18.sp)
            }
            Spacer(Modifier.weight(1f))
            Text("Help", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = TitleSize, color = NovaColors.Ink)
        }
        if (d == null) {
            Text("Opening the guide…", color = NovaColors.Muted, fontSize = BodySize, modifier = Modifier.padding(top = 24.dp))
            return@Column
        }
        if (d.sections.isEmpty()) {
            Text("The guide couldn't be read. It's also at oceanlive.org/nova-guide.", color = NovaColors.Warn, fontSize = BodySize,
                modifier = Modifier.padding(top = 24.dp))
            return@Column
        }
        if (open < 0) {
            if (parked) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(80) }, singleLine = true,
                    textStyle = TextStyle(fontSize = BodySize, color = NovaColors.Ink),
                    label = { Text("Search the guide (\"mic\", \"charging stops\", \"profiles\")", fontSize = NovaType.Body) },
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                )
            } else {
                Text("Search works in Park. Pick a topic below.", color = NovaColors.Muted, fontSize = 18.sp,
                    modifier = Modifier.padding(top = 14.dp))
            }
        }
        val q = if (parked && open < 0) query.trim() else ""
        // off the main thread, once typing pauses for a moment (null: not searched yet; the last results stay meanwhile)
        val hits by produceState<List<HelpHit>?>(null, d, q) {
            if (q.isEmpty()) { value = null; return@produceState }
            delay(150)
            value = withContext(Dispatchers.Default) { HelpContent.search(d, q) }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp), state = list) {
            when {
                open >= 0 && open < d.sections.size -> {
                    val s = d.sections[open]
                    item(key = "title") {
                        Text(s.title, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = TitleSize,
                            color = NovaColors.Ink, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                    }
                    itemsIndexed(s.entries, key = { _, e -> "e:" + e.id }) { _, e -> EntryCard(e, available, onTarget) }
                    item(key = "end") { Spacer(Modifier.height(24.dp)) }
                }
                q.isNotEmpty() -> {
                    if (hits?.isEmpty() == true) item(key = "none") {
                        Text("Nothing found for \"$q\". Try a shorter word, or pick a topic.", color = NovaColors.Muted,
                            fontSize = BodySize, modifier = Modifier.padding(top = 8.dp))
                    }
                    itemsIndexed(hits.orEmpty(), key = { _, h -> "h:${h.section}:${h.entry}" }) { _, h ->
                        Column(Modifier.fillMaxWidth().padding(top = 10.dp).glass(rounded(22.dp), CardFill)
                            .press { open = h.section; jump = h.entry }.padding(horizontal = 20.dp, vertical = 16.dp)) {
                            Text(h.sectionTitle, color = NovaColors.Cyan, fontSize = NovaType.Body)
                            Text(h.title, color = NovaColors.Ink, fontSize = EntrySize, fontWeight = FontWeight.SemiBold)
                            Text(h.snippet, color = NovaColors.Muted, fontSize = 18.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
                else -> itemsIndexed(d.sections, key = { _, s -> "s:" + s.id }) { i, s ->
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp).glass(rounded(22.dp), CardFill)
                        .press { open = i; jump = -1 }.padding(horizontal = 22.dp, vertical = 20.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, color = NovaColors.Ink, fontSize = EntrySize, fontWeight = FontWeight.SemiBold)
                            Text(s.entries.take(3).joinToString(" · ") { it.title }, color = NovaColors.Muted, fontSize = NovaType.Secondary,
                                maxLines = 1, softWrap = false)
                        }
                        Text("›", color = NovaColors.Cyan, fontSize = 30.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

/** One topic: its title, its lines in big text (bullets and steps hang), and its buttons. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun EntryCard(e: HelpEntry, available: (HelpTarget) -> Boolean, onTarget: (HelpTarget) -> Unit) {
    val tabs = LocalTabs.current
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).glass(rounded(22.dp), CardFill).padding(horizontal = 22.dp, vertical = 18.dp)) {
        Text(e.title, color = NovaColors.Ink, fontSize = EntrySize, fontWeight = FontWeight.SemiBold)
        for (line in e.lines) {
            val mark = HelpText.marker(line)
            if (mark == null) {
                Text(line, color = NovaColors.Ink, fontSize = BodySize, lineHeight = 28.sp, modifier = Modifier.padding(top = 8.dp))
            } else {
                Row(Modifier.padding(top = 6.dp)) {
                    Text(mark.first, color = NovaColors.Cyan, fontSize = BodySize, lineHeight = 28.sp,
                        modifier = Modifier.padding(end = 10.dp))
                    Text(mark.second, color = NovaColors.Ink, fontSize = BodySize, lineHeight = 28.sp, modifier = Modifier.weight(1f))
                }
            }
        }
        // buttons for tabs the owner hid (Settings, Dock tabs), or tabs and settings this Nova doesn't have, are left out
        val shown = e.actions.mapNotNull { a ->
            val t = HelpContent.target(a.id) ?: return@mapNotNull null
            if (!available(t) || (t is HelpTarget.OpenTab && tabs.none { it.name == t.tab })) null else a to t
        }
        if (shown.isNotEmpty()) FlowRow(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEachIndexed { i, (a, t) ->
                if (i == 0) Button(onClick = { onTarget(t) }) { Text(a.label, fontSize = 18.sp) }
                else OutlinedButton(onClick = { onTarget(t) }) { Text(a.label, fontSize = 18.sp) }
            }
        }
    }
}

/** Pure: how a guide line is drawn. */
object HelpText {
    private val STEP = Regex("^(\\d{1,2})\\.\\s+(.*)$")

    /** Pure: a bullet ("• x") or step ("2. x") line as (mark, text), so the text can hang; null for a paragraph. */
    fun marker(line: String): Pair<String, String>? {
        if (line.startsWith("• ")) return "•" to line.removePrefix("• ").trim()
        STEP.find(line)?.let { return "${it.groupValues[1]}." to it.groupValues[2].trim() }
        return null
    }
}

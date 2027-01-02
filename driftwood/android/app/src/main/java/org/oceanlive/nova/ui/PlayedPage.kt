package org.oceanlive.nova.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.media.PlayAgain
import org.oceanlive.nova.media.Played
import org.oceanlive.nova.media.PlayedStore
import org.oceanlive.nova.media.SleepTimer

/*
 * What Media has behind "More": the sleep timer, the car's sound where it can be set, and the songs and stations played last with
 * the driver's favorites (media/Played.kt). OV Oops has it in its own card, the other looks as a page of Media.
 */

/** The timer's line, said again every half minute while it runs down on screen. */
@Composable
internal fun sleepLine(s: SleepTimer.State): String {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    if (s.choice.minutes > 0 && !LocalInspectionMode.current) WhileShown(s) { while (true) { now = SystemClock.elapsedRealtime(); delay(30_000) } }
    return SleepTimer.line(s, now)
}

/** A tap on one of the timer's choices; what can't be is said. */
@Composable
private fun sleepTap(): (Int) -> Unit {
    val context = LocalContext.current
    val toast = LocalToast.current
    return { i -> SleepTimer.choose(context, SleepTimer.Choice.entries[i])?.let(toast) }
}

/** The songs of one of the two lists, and which of them plays now. */
@Composable
private fun rememberSongs(stars: Boolean): List<Played.Song> {
    val s by PlayedStore.flow.collectAsState()
    return remember(s, stars) { if (stars) s.stars else s.last }
}

@Composable
private fun OpenList() {
    val context = LocalContext.current
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) { PlayedStore.open(context) }
}

/** OV Oops: behind "More" on Media's page. [onSound]: opens the car's sound; null: it can't be set here. */
@Composable
internal fun StockMediaMore(modifier: Modifier = Modifier, onSound: (() -> Unit)? = null, listStars: Boolean? = null, onBack: () -> Unit) {
    OpenList()
    val context = LocalContext.current
    val allowed by Media.allowed.collectAsState()
    val sleep by SleepTimer.flow.collectAsState()
    val n by Media.now.collectAsState()
    var stars by rememberKept(Tab.MEDIA, "Played.stars", listStars) { listStars ?: false }
    val songs = rememberSongs(stars)
    val coast = Played.coast(n?.packageName)     // its songs aren't kept: no list beside them
    val pick = sleepTap()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 800.dp
        val tall = maxHeight >= 560.dp
        val side = if (wide) 50.dp else 20.dp
        Column(Modifier.fillMaxSize()) {
            StockBackHeader(if (listStars == null) "More" else if (stars) "Favorites" else "Last played", tall = tall, onBack = onBack)
            val space = if (songs.isEmpty() && wide && this@BoxWithConstraints.maxHeight >= 1200.dp) 70.dp else 0.dp
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(space),
                contentPadding = PaddingValues(start = side, end = side, top = if (tall) 40.dp else 20.dp, bottom = 30.dp)) {
                if (listStars == null) item("sleep") {
                    StockOption("Sleep timer", sleepLine(sleep)) {
                        val names = SleepTimer.Choice.entries.map { it.label }
                        if (wide) StockSegments(names, sleep.choice.ordinal, Modifier.fillMaxWidth(), onPick = pick) else StockChoices(names, setOf(sleep.choice.ordinal), onPick = pick)
                    }
                }
                if (onSound != null) item("sound") {
                    Row(Modifier.fillMaxWidth().padding(bottom = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(start = 10.dp)) { StockHeading("Sound"); StockLine("Equalizer, and where it plays", Modifier.padding(top = 8.dp)) }
                        StockButton("Adjust", onClick = onSound)
                    }
                }
                val list = listStars != null || !coast
                if (listStars == null && list) item("which") {
                    StockHeading("Songs and stations", Modifier.padding(start = 10.dp).semantics { heading() })
                    StockSegments(listOf("Last played", "Favorites"), if (stars) 1 else 0, Modifier.padding(top = 18.dp, bottom = 18.dp), minTab = 200.dp) { stars = it == 1 }
                }
                if (!list) Unit else if (songs.isEmpty()) item("none") {
                    if (!allowed) StockToCome("Driftwood can't see the music yet", "With Android's notification access it shows what plays", TO_COME, StockPic.MUSIC, "Allow") { Media.askForAccess(context) }
                    else StockToCome(if (stars) "No favorites yet" else "Nothing played yet", if (stars) "Tap the star beside a song or a station" else "Start a music app, and what you hear is kept here", TO_COME, StockPic.MUSIC)
                } else songs(songs, n)
                if (list && !stars && songs.any { !it.starred }) item("clear") { Clear { t, tap -> StockButton(t, Modifier.padding(top = 30.dp), filled = false, onClick = tap) } }
            }
        }
    }
}

/** What will stand on the page, said while the list is empty. */
private val TO_COME = listOf("The last songs and stations" to "The newest first", "A star" to "Keeps one as a favorite", "A tap" to "Plays it again, if its app can")

@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.songs(songs: List<Played.Song>, n: NowPlaying?) =
    items(songs, key = { it.key }, contentType = { "song" }) { s -> SongRow(s, PlayAgain.plays(n, s), Modifier.animateItem()) }

/** One song: its name and artist, a star, and a key that plays it again where its app takes that. */
@Composable
private fun SongRow(s: Played.Song, on: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val stock = Stock.on
    val ink = if (stock) Stock.colours.ink else NovaColors.Ink
    val again = !Played.phone(s.pkg)
    fun play() = PlayAgain.play(context, s, toast)
    Row(modifier.fillMaxWidth().heightIn(min = 84.dp).padding(start = if (stock) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).then(if (again && !on) Modifier.press(onClick = ::play) else Modifier)) {
            androidx.compose.material3.Text(s.title, color = ink, fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = if (stock) StockType.Body else NovaType.Lead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (on) "Playing now" else Played.line(s), color = if (on && !stock) NovaColors.Cyan else NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ListKey(if (s.starred) NovaIcon.STAR_ON else NovaIcon.STAR, "${s.title} is a favorite", s.starred) {
            if (!PlayedStore.star(context, s)) toast("${Played.MOST_STARS} at most. Take a star away first")
        }
        if (again && !on) ListKey(NovaIcon.PLAY, "Play ${s.title}", false, Role.Button, ::play) else Box(Modifier.size(70.dp, 60.dp))
    }
}

/** Forgets the list; the favorites stay. The first tap asks. */
@Composable
private fun Clear(button: @Composable (String, () -> Unit) -> Unit) {
    val context = LocalContext.current
    var sure by remember { mutableStateOf(false) }
    LaunchedEffect(sure) { if (sure) { delay(5_000); sure = false } }
    button(if (sure) "Tap again to clear it" else "Clear the list") { if (sure) PlayedStore.forget(context); sure = !sure }
}

/** The other looks: a page of Media, with the way back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayedPage(onBack: () -> Unit) {
    OpenList()
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
    val context = LocalContext.current
    val allowed by Media.allowed.collectAsState()
    val sleep by SleepTimer.flow.collectAsState()
    val n by Media.now.collectAsState()
    var stars by rememberKept(Tab.MEDIA, "Played.stars") { false }
    val songs = rememberSongs(stars)
    val coast = Played.coast(n?.packageName)     // its songs aren't kept: no list beside them
    val pick = sleepTap()
    LazyColumn(Modifier.fillMaxSize().glass(), contentPadding = PaddingValues(horizontal = 26.dp, vertical = 22.dp)) {
        item("sleep") {
            ChoiceChip("‹  Back", on = false, onClick = onBack)
            Text("Sleep timer", Modifier.padding(top = 20.dp).semantics { heading() }, color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead)
            Text(sleepLine(sleep), Modifier.padding(top = 2.dp, bottom = 12.dp), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (c in SleepTimer.Choice.entries) ChoiceChip(c.label, c == sleep.choice, role = Role.RadioButton) { pick(c.ordinal) }
            }
        }
        if (!coast) item("which") {
            Text("Songs and stations", Modifier.padding(top = 30.dp).semantics { heading() }, color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead)
            Row(Modifier.padding(top = 12.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceChip("Last played", !stars, role = Role.Tab) { stars = false }
                ChoiceChip("Favorites", stars, role = Role.Tab) { stars = true }
            }
        }
        if (coast) Unit else if (songs.isEmpty()) item("none") {
            Text(when { !allowed -> "Driftwood can't see the music yet. Allow Android's notification access, and what plays is kept here."
                stars -> "No favorites yet. Tap the star beside a song or a station."
                else -> "Nothing played yet. Start a music app, and what you hear is kept here." }, Modifier.padding(vertical = 20.dp), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Body)
            if (!allowed) BigButton("Allow", filled = true, height = 56.dp) { Media.askForAccess(context) }
        } else songs(songs, n)
        if (!coast && !stars && songs.any { !it.starred }) item("clear") { Clear { t, tap -> ChoiceChip(t, on = false, Modifier.padding(top = 20.dp), onClick = tap) } }
    }
}

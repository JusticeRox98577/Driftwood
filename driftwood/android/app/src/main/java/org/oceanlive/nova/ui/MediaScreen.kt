package org.oceanlive.nova.ui

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import kotlin.random.Random

/** Album art, or (no art) a slowly turning colour swirl in the Ocean Live palette. */
@Composable
fun Artwork(n: NowPlaying?, size: Dp, corner: Dp, modifier: Modifier = Modifier) {
    val shape = rounded(corner)   // scaled with the look, like the card around it
    val art = n?.art
    if (art != null) {
        Crossfade(art, label = "art") { bmp ->
            Image(bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.size(size).clip(shape))
        }
        return
    }
    val motion = LocalMotion.current
    // read while drawing only: a frame of the swirl redraws this canvas, not the card around it
    val turn: androidx.compose.runtime.State<Float> = if (motion) {
        rememberInfiniteTransition(label = "swirl").animateFloat(0f, 360f, infiniteRepeatable(tween(16000, easing = LinearEasing)), label = "swirl")
    } else remember { androidx.compose.runtime.mutableFloatStateOf(210f) }
    Canvas(modifier.size(size).clip(shape)) {
        rotate(turn.value) {
            drawCircle(
                Brush.sweepGradient(listOf(NovaColors.Cyan, Color(0xFF2A5FB0), Color(0xFF7A4FD8), NovaColors.Bad, NovaColors.Warn, NovaColors.Cyan),
                    center = Offset(this.size.width * .6f, this.size.height * .4f)),
                radius = this.size.maxDimension,
            )
        }
        drawRect(Brush.radialGradient(listOf(Color(0x73FFFFFF), Color.Transparent), center = Offset(this.size.width * .3f, this.size.height * .25f), radius = this.size.width * .55f))
    }
}

/** Little bouncing bars while something plays. */
@Composable
fun Equalizer(playing: Boolean, bars: Int = 4, height: Dp = 18.dp, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current && playing
    // No animation clock at all unless the bars move (Motion effects on and something playing).
    val tr = if (motion) rememberInfiniteTransition(label = "eq") else null
    val seeds = remember(bars) { List(bars) { Random(it * 31 + 7).nextInt(450, 1100) } }
    val barShape = if (LocalNovaLook.current.squareControls) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(3.dp)
    Row(modifier.height(height), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        for (i in 0 until bars) {
            // a full-height bar scaled from its foot, the height read while drawing: no recomposition or layout per frame
            val h: androidx.compose.runtime.State<Float> = if (tr != null) tr.animateFloat(.2f, 1f, infiniteRepeatable(tween(seeds[i]), RepeatMode.Reverse), label = "bar$i")
                else remember(i) { androidx.compose.runtime.mutableFloatStateOf(listOf(.5f, .9f, .35f, .7f)[i % 4]) }
            Box((if (bars > 8) Modifier.weight(1f) else Modifier.width(4.dp)).fillMaxHeight()
                .graphicsLayer { scaleY = h.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 1f) }
                .background(Brush.verticalGradient(listOf(NovaColors.Cyan, NovaColors.Cyan.copy(alpha = .35f))), barShape))
        }
    }
}

@Composable
internal fun rememberPosition(n: NowPlaying?, everyMs: Long = 1000): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    // Always ticks (once a second) while playing: the song position isn't decoration, so Motion effects don't stop it.
    if (n?.playing == true) LaunchedEffect(n) { while (true) { now = SystemClock.elapsedRealtime(); delay(everyMs) } }
    return n?.positionNow(now) ?: 0
}

internal fun songTime(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
fun ProgressLine(n: NowPlaying?) {
    val pos = rememberPosition(n)
    val f = if (n != null && n.durationMs > 0) pos.toFloat() / n.durationMs else 0f
    // square ends on the square fun looks (Terminal, Arcade, Carbon), round elsewhere
    val square = LocalNovaLook.current.squareControls
    val ends = if (square) androidx.compose.ui.graphics.RectangleShape else CircleShape
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().height(5.dp).background(NovaColors.haze(0x1A), ends)) {
            Box(Modifier.fillMaxWidth(f).fillMaxHeight()
                .drawBehind { drawRoundRect(NovaColors.Cyan.copy(alpha = .35f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(if (square) 0f else size.height), topLeft = Offset(0f, -3f), size = size.copy(height = size.height + 6f)) }
                .background(Brush.horizontalGradient(listOf(NovaColors.Cyan, Color.White)), ends))
        }
        if (n != null && n.durationMs > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(liveNumbers(songTime(pos)), fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Dim)
            Text(liveNumbers(songTime(n.durationMs)), fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Dim)
        }
    }
}

@Composable
fun RoundButton(icon: NovaIcon, label: String, size: Dp = 48.dp, big: Boolean = false, onClick: () -> Unit) {
    // a circle, or the look's own square on the square fun looks (Terminal, Arcade, Carbon)
    val square = LocalNovaLook.current.squareControls
    val shape = if (square) PillShape else CircleShape
    Box(
        Modifier.size(size).press(onClick = onClick)
            .then(if (big) Modifier.drawBehind {
                if (square) halo(shape, NovaColors.haze(0x26), this.size.width * .1f)
                else drawCircle(NovaColors.haze(0x26), radius = this.size.width * .6f)
            }.background(NovaColors.Ink, shape)
                else Modifier.glass(shape, NovaColors.haze(0x0D)))
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, if (big) NovaColors.Deep else NovaColors.Ink, size * .4f) }
}

fun Modifier.semanticsLabel(label: String) = this.semantics { contentDescription = label }

@Composable
fun MediaButtons(n: NowPlaying?, big: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(if (big) 22.dp else 18.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(NovaIcon.PREV, "Previous", if (big) 56.dp else 48.dp) { Media.previous() }
        RoundButton(if (n?.playing == true) NovaIcon.PAUSE else NovaIcon.PLAY, if (n?.playing == true) "Pause" else "Play",
            if (big) 76.dp else 62.dp, big = true) { Media.playPause() }
        RoundButton(NovaIcon.NEXT, "Next", if (big) 56.dp else 48.dp) { Media.next() }
    }
}

/** Home screen card: what's playing, with controls. */
@Composable
fun MediaCard(modifier: Modifier = Modifier) {
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val context = LocalContext.current
    BoxWithConstraints(modifier) {
        // Short cards (ultra-wide or 480-600 dp tall screens, e.g. an AI box inside CarPlay): one row with play/pause.
        if (maxHeight < 270.dp) CompactMediaCard(n, allowed, art = maxWidth >= 320.dp, Modifier.fillMaxSize())
        else FullMediaCard(n, allowed, Modifier.fillMaxSize())
    }
}

@Composable
private fun CompactMediaCard(n: NowPlaying?, allowed: Boolean, art: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    Row(modifier.glass().press(role = androidx.compose.ui.semantics.Role.Button) { Media.open(context) }.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (art) Artwork(n, 64.dp, 18.dp)
        Column(Modifier.weight(1f)) {
            Label("Now playing")
            androidx.compose.material3.Text(n?.title?.ifEmpty { null } ?: Lang.t(if (allowed) "Nothing playing" else "Music"), fontFamily = Display, fontWeight = FontWeight.SemiBold,
                fontSize = NovaType.Lead, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            androidx.compose.material3.Text(
                when {
                    n != null -> listOf(n.app, n.artist).filter { it.isNotEmpty() }.joinToString(" · ")
                    allowed -> Lang.t("Start a music app")
                    else -> Lang.t("Allow notification access to see what's playing")
                },
                fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (allowed) RoundButton(if (n?.playing == true) NovaIcon.PAUSE else NovaIcon.PLAY, if (n?.playing == true) "Pause" else "Play", 52.dp, big = true) { Media.playPause() }
        else Text("Allow", fontFamily = Body, fontWeight = FontWeight.SemiBold, color = NovaColors.OnCyan,
            modifier = Modifier.press { Media.askForAccess(context) }.heightIn(min = ChipHeight).background(NovaColors.Cyan, PillShape).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 18.dp, vertical = 10.dp))
    }
}

@Composable
private fun FullMediaCard(n: NowPlaying?, allowed: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    BoxWithConstraints(modifier.glass().press(role = androidx.compose.ui.semantics.Role.Button) { Media.open(context) }.padding(20.dp)) {
        // The cover takes the room the card has, like the Media screen; the words, the bar and the buttons go under it.
        val below = if (n != null) 210.dp else 170.dp
        val art = minOf(maxWidth, maxHeight - below).coerceAtLeast(84.dp)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label("Now playing")
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Artwork(n, art, 28.dp) }
            Column {
                androidx.compose.material3.Text(n?.title?.ifEmpty { null } ?: Lang.t(if (allowed) "Nothing playing" else "Music"), fontFamily = Display, fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp, color = NovaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                androidx.compose.material3.Text(
                    when {
                        n != null -> listOf(n.app, n.artist).filter { it.isNotEmpty() }.joinToString(" · ")
                        allowed -> Lang.t("Start Spotify or any music app")
                        else -> Lang.t("Allow notification access to see what's playing")
                    },
                    fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (n != null) ProgressLine(n)
            Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (allowed) MediaButtons(n)
                else Text("Allow", fontFamily = Body, fontWeight = FontWeight.SemiBold, color = NovaColors.OnCyan,
                    modifier = Modifier.press { Media.askForAccess(context) }.heightIn(min = ChipHeight).background(NovaColors.Cyan, PillShape).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 26.dp, vertical = 12.dp))
            }
        }
    }
}

/**
 * Media (design canvas RMedia.dc.html): the big artwork (or the song's words in Karaoke), the song, the brand's wave for
 * the progress and big controls on the left; where the music comes from, the music apps and Watch (Park only) on the
 * right. Turned to portrait, all in one column.
 */
@Composable
fun MediaScreen() {
    // the songs played last and the sleep timer (ui/PlayedPage.kt)
    var more by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // asked for from elsewhere (the settings search); OV Oops has a "More" of its own for them (ui/StockMore.kt)
    val asked by org.oceanlive.nova.voice.VoiceNav.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.takeIf { !Stock.on && it.tab == Tab.MEDIA && it.page == StockMore.MORE && org.oceanlive.nova.voice.VoiceNav.fresh(it) }?.let { more = true; org.oceanlive.nova.voice.VoiceNav.pendingTaken(it.id) }
    }
    if (more) { PlayedPage { more = false }; return }
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val context = LocalContext.current
    val karaoke by Karaoke.flow(context).collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val landscape = maxWidth > maxHeight
        val short = maxHeight < 500.dp
        val player: @Composable (Dp) -> Unit = { art ->
            Column(verticalArrangement = Arrangement.spacedBy(if (maxHeight < 500.dp) 10.dp else 16.dp)) {
                if (karaoke) LyricsPanel(n, Modifier.width(art).height(art)) else Artwork(n, art, 36.dp)
                Column(Modifier.width(art)) {
                    androidx.compose.material3.Text(n?.title?.ifEmpty { null } ?: Lang.t("Nothing playing"), fontFamily = Display, fontWeight = FontWeight.Bold,
                        fontSize = if (art < 320.dp) 26.sp else 34.sp, lineHeight = if (art < 320.dp) 30.sp else 38.sp, color = NovaColors.Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    androidx.compose.material3.Text(
                        when {
                            n != null -> listOf(n?.artist.orEmpty(), n?.app.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
                            allowed -> Lang.t("Start Spotify or any music app")
                            else -> Lang.t("Allow notification access to see what's playing")
                        },
                        fontFamily = Body, fontSize = 20.sp, color = NovaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                SongWave(n, Modifier.width(art))
                if (allowed) BigMediaButtons(n, Modifier.width(art), compact = short)
                else Text("Allow access", fontFamily = Body, fontWeight = FontWeight.SemiBold, color = NovaColors.OnCyan,
                    modifier = Modifier.press { Media.askForAccess(context) }.heightIn(min = ChipHeight).background(NovaColors.Cyan, PillShape).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = 26.dp, vertical = 14.dp))
            }
        }
        val choices: @Composable () -> Unit = {
            SourcePicker()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                KaraokeButton(karaoke) { Karaoke.set(context, !karaoke) }
                val sleep by org.oceanlive.nova.media.SleepTimer.flow.collectAsState()
                ChoiceChip("Last played", on = false) { more = true }
                ChoiceChip("Sleep timer", on = sleep.choice != org.oceanlive.nova.media.SleepTimer.Choice.OFF) { more = true }
            }
            MusicApps(context)
        }
        val side: @Composable (Modifier) -> Unit = { m ->
            if (landscape) Column(m, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                // the choices scroll (the Bluetooth list can be long); Watch stays at the foot
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) { choices() }
                WatchCard()
            } else Column(m, verticalArrangement = Arrangement.spacedBy(16.dp)) { choices(); WatchCard() }
        }
        if (landscape) {
            // under the art: title 38, artist 28, wave and times 50, the play button 96 with its halo (10 more) and four
            // 16 dp gaps, about 290 dp; on a short screen 30 + 28 + 50 + 80 + 8 + 4 x 10, about 236 dp
            val art = minOf(maxWidth * .42f, maxHeight - if (maxHeight < 500.dp) 240.dp else 300.dp).coerceAtLeast(140.dp)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                player(art)
                side(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
          val portraitArt = minOf(maxWidth, maxHeight * .5f)
          Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            player(portraitArt)
            side(Modifier.fillMaxWidth())
          }
        }
    }
}

/** The progress as the brand's wave, with the times under it. */
@Composable
private fun SongWave(n: NowPlaying?, modifier: Modifier) {
    val pos = rememberPosition(n)
    val f = if (n != null && n.durationMs > 0) (pos.toFloat() / n.durationMs).coerceIn(0f, 1f) else 0f
    val look = LocalNovaLook.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WaveProgress(f, if (look.scenery) (if (look.palette.light) LAGOON else SEA_FOAM) else NovaColors.Cyan, NovaColors.haze(0x26),
            Modifier.fillMaxWidth().height(26.dp), stroke = 6.dp, thumb = NovaColors.Ink,
            label = if (n != null && n.durationMs > 0) "${songTime(pos)} of ${songTime(n.durationMs)}" else "No song")
        if (n != null && n.durationMs > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(liveNumbers(songTime(pos)), fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Muted)
            Text(liveNumbers(songTime(n.durationMs)), fontFamily = Body, fontSize = NovaType.Label, color = NovaColors.Muted)
        }
    }
}

/** The design's big controls: previous and next at 68 dp, play / pause at 96 dp ([compact], a short screen: 60 and 80). */
@Composable
private fun BigMediaButtons(n: NowPlaying?, modifier: Modifier, compact: Boolean = false) {
    val small = if (compact) 60.dp else 68.dp
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        RoundButton(NovaIcon.PREV, "Previous", small) { Media.previous() }
        RoundButton(if (n?.playing == true) NovaIcon.PAUSE else NovaIcon.PLAY, if (n?.playing == true) "Pause" else "Play", if (compact) 80.dp else 96.dp, big = true) { Media.playPause() }
        RoundButton(NovaIcon.NEXT, "Next", small) { Media.next() }
    }
}

/** Watch, inside Media: opens the Watch page in Park; while driving it says so and stays shut (video in Park only). */
@Composable
private fun WatchCard() {
    val tabs = LocalTabs.current
    if (Tab.WATCH !in tabs) return
    val openTab = LocalOpenTab.current
    val s by org.oceanlive.nova.Hub.state.collectAsState()
    val parked = org.oceanlive.nova.car.Driving.parked(s.vehicle)
    Row(Modifier.fillMaxWidth().glass(rounded(26.dp)).padding(horizontal = 22.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Watch", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = NovaColors.Ink)
            Text(if (parked) "Video and TV apps, while you're parked." else "Video opens when you're in Park.", fontFamily = Body,
                fontSize = NovaType.Secondary, color = NovaColors.Muted)
        }
        if (parked) BigButton("Open Watch", filled = true, height = 56.dp) { openTab(Tab.WATCH) }
        else Box(Modifier.heightIn(min = 56.dp).background(NovaColors.haze(0x1A), PillShape).padding(horizontal = 22.dp)
            .semantics { contentDescription = "Watch: in Park only" }, contentAlignment = Alignment.Center) {
            Text("In Park only", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = NovaColors.Muted)
        }
    }
}

/** Where the music comes from: the phone apps on this screen, or the phone over Bluetooth. */
@Composable
private fun SourcePicker() {
    val context = LocalContext.current
    val source by org.oceanlive.nova.media.BluetoothAudio.source.collectAsState()
    val status by org.oceanlive.nova.media.BluetoothAudio.status.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((s, label) in listOf(org.oceanlive.nova.media.BluetoothAudio.Source.APPS to "Apps",
                    org.oceanlive.nova.media.BluetoothAudio.Source.BLUETOOTH to "Bluetooth")) {
                ChoiceChip(label, on = source == s) { org.oceanlive.nova.media.BluetoothAudio.select(context, s) }
            }
        }
        if (source == org.oceanlive.nova.media.BluetoothAudio.Source.BLUETOOTH) {
            if (status.isNotEmpty()) Text(status, fontFamily = Body, fontSize = NovaType.Secondary, color = NovaColors.Muted)
            BluetoothPanel(Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
}

/** The installed music apps as last found. */
@Volatile private var musicApps: List<Pair<String, String>> = emptyList()

/** The music apps installed here, asked off the main thread (the last answer meanwhile): package and name. */
@Composable
internal fun rememberMusicApps(): List<Pair<String, String>> {
    val context = LocalContext.current
    val apps by androidx.compose.runtime.produceState(musicApps) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { listOf("com.spotify.music" to "Spotify", "com.apple.android.music" to "Apple Music", "com.amazon.mp3" to "Amazon Music",
            "com.google.android.apps.youtube.music" to "YouTube Music", "com.pandora.android" to "Pandora",
            "au.com.shiftyjelly.pocketcasts" to "Pocket Casts", "tunein.player" to "TuneIn")
            .filter { (pkg, _) -> runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull() != null } }
        musicApps = value
    }
    return apps
}

/** Chips for the music apps that are installed. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MusicApps(context: Context) {
    val toast = LocalToast.current
    val apps = rememberMusicApps()
    if (apps.isEmpty()) return
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((pkg, name) in apps) ChoiceChip(name, on = false) {
            OpenApp.launch(context, pkg, name)?.let { toast(it) }
        }
    }
}

/** Karaoke mode: the song's words in time with the music, in place of the cover. Remembered across restarts. */
object Karaoke {
    private var flow: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null
    fun flow(c: Context): kotlinx.coroutines.flow.StateFlow<Boolean> = flow ?: kotlinx.coroutines.flow.MutableStateFlow(
        c.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("karaoke", false)).also { flow = it }
    fun set(c: Context, on: Boolean) {
        c.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("karaoke", on).apply()
        (flow(c) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
    }
}

@Composable
private fun KaraokeButton(on: Boolean, onClick: () -> Unit) {
    ChoiceChip("Karaoke", on, Modifier.semanticsLabel(if (on) "Karaoke on" else "Karaoke off"), role = androidx.compose.ui.semantics.Role.Switch) { onClick() }
}

/** The words of the song: the line being sung big and bright, the ones around it dimmer, scrolling along. */
@Composable
internal fun LyricsPanel(n: NowPlaying?, modifier: Modifier) {
    // (a station of the car's radio has a name, but that is no song)
    val song = n?.takeIf { it.packageName != org.oceanlive.nova.media.CarRadio.PACKAGE }
    val artist = song?.artist.orEmpty(); val title = song?.title.orEmpty(); val length = n?.durationMs ?: 0
    // (again when the length arrives after the title: it is what tells two versions of a song apart)
    val lyrics by androidx.compose.runtime.produceState<org.oceanlive.nova.media.Lyrics.Result?>(null, artist, title, length / 1000) {
        value = null
        var tries = 0
        while (title.isNotBlank()) {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.oceanlive.nova.media.Lyrics.get(artist, title, "", length) }
            value = r
            // no answer (a dead spot, the hotspot just starting): asked again a few times, then every 30 s
            if (r != org.oceanlive.nova.media.Lyrics.Result.Failed) break
            delay(org.oceanlive.nova.media.Lyrics.retryMs(tries++))
        }
    }
    Box(modifier.glass(rounded(44.dp)).padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
        when (val l = lyrics) {
            null -> Text(if (title.isBlank()) "Play a song to sing along" else "Finding the words…", fontSize = 22.sp, color = NovaColors.Muted)
            org.oceanlive.nova.media.Lyrics.Result.Failed -> Text("Couldn't get the words. Trying again…", fontSize = 22.sp, color = NovaColors.Muted)
            is org.oceanlive.nova.media.Lyrics.Result.Timed -> TimedLyrics(n, l.lines)
            is org.oceanlive.nova.media.Lyrics.Result.Plain -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 28.dp)) {
                Text("These words aren't timed, so scroll along.", fontSize = NovaType.Secondary, color = NovaColors.Dim, modifier = Modifier.padding(bottom = 14.dp))
                Text(l.text, fontSize = 24.sp, lineHeight = 34.sp, color = NovaColors.Ink)
            }
            org.oceanlive.nova.media.Lyrics.Result.Instrumental -> Text("Instrumental: no words to sing.", fontSize = 22.sp, color = NovaColors.Muted)
            org.oceanlive.nova.media.Lyrics.Result.None -> Text("No words found for this song.", fontSize = 22.sp, color = NovaColors.Muted)
        }
    }
}

@Composable
private fun TimedLyrics(n: NowPlaying?, lines: List<org.oceanlive.nova.media.Lyrics.Line>) {
    // A quicker tick than the bar's, so each line lights up on the beat.
    val pos = rememberPosition(n, everyMs = 200)
    val current = org.oceanlive.nova.media.Lyrics.lineAt(lines, pos + 150)
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val lift = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.roundToPx() }
        LaunchedEffect(current) {
            // Keep the sung line in the middle (the top padding is half the panel, so item 0 offset 0 is the middle).
            list.animateScrollToItem(current.coerceAtLeast(0), lift)
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), state = list, userScrollEnabled = true,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = maxHeight / 2)) {
            items(lines.size) { i ->
                val now = i == current
                val color by androidx.compose.animation.animateColorAsState(
                    when { now -> NovaColors.Cyan; i < current -> NovaColors.Dim; else -> NovaColors.Muted }, tween(250), label = "lyric")
                Text(lines[i].text.ifEmpty { "♪" }, fontFamily = Display, fontWeight = if (now) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = if (now) 34.sp else 26.sp, lineHeight = if (now) 40.sp else 32.sp, color = color,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
        }
    }
}

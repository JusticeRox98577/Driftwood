package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import org.oceanlive.nova.media.Played
import org.oceanlive.nova.media.SleepTimer
import kotlin.math.roundToInt

internal enum class PlayerMenu { SOURCE, RECENT, FAVORITES }

@Composable
internal fun StockMediaPage(modifier: Modifier = Modifier, extras: List<StockExtra> = emptyList(),
                           onExtra: (StockExtra) -> Unit = {}, onMore: () -> Unit = {}) {
    val context = LocalContext.current
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val karaoke by Karaoke.flow(context).collectAsState()
    var menu by rememberSaveable { mutableStateOf<PlayerMenu?>(null) }
    val toast = LocalToast.current
    val watch = extras.firstOrNull { it.tab == Tab.WATCH }
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    if (menu != null && LocalOnBackPressedDispatcherOwner.current != null) BackHandler { menu = null }
    val lists = !Played.coast(n?.packageName)         // the phone's songs can't be played from a list
    val listed = menu == PlayerMenu.RECENT || menu == PlayerMenu.FAVORITES
    LaunchedEffect(lists, listed) { if (!lists && listed) menu = null }
    if (lists && listed) {
        StockMediaMore(modifier, listStars = menu == PlayerMenu.FAVORITES) { menu = null }
        return
    }
    BoxWithConstraints(modifier) {
        val compact = maxHeight < 730.dp || maxWidth < 830.dp
        val side = if (compact) 18.dp else 42.dp
        val gap = if (compact) 8.dp else 14.dp
        // Centre the 900 × 790 design in the space left below the map. On short
        // screens spend the spare margins before reducing the controls.
        val spare = ((maxHeight - 980.dp) / 2).coerceIn(0.dp, 144.dp)
        val sleep by SleepTimer.flow.collectAsState()
        val timerOn = sleep.choice != SleepTimer.Choice.OFF
        val tall = !compact && !karaoke && maxHeight > 1100.dp
        val pad = side * .75f + spare
        Column(Modifier.fillMaxSize().padding(start = side, end = side,
            top = if (tall) pad.coerceAtMost(132.dp) else pad, bottom = pad)) {
            if (tall) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StockHeading(when {
                        n?.playing == true -> "Now playing"
                        n?.title?.isNotBlank() == true -> "Paused"
                        else -> "Music"
                    }, Modifier.weight(1f))
                    if (timerOn) StockLine(sleepLine(sleep), color = Stock.colours.on)
                }
            }
            if (karaoke) {
                LyricsPanel(n, Modifier.fillMaxWidth().weight(1f), featured = !compact)
                Spacer(Modifier.height(gap))
            }
            val row = if (karaoke) Modifier.height(if (compact) 84.dp else 152.dp) else Modifier.weight(1f)
            PlayerRow(n, allowed, karaoke, compact, row.fillMaxWidth())
            PlayerTimeline(n, compact)
            if (timerOn && !tall) StockLine(sleepLine(sleep), small = compact)
            Spacer(Modifier.height(if (compact) gap else 42.dp))
            val count = 3 + (if (watch != null) 1 else 0) + (if (lists) 2 else 0)
            val button = ((this@BoxWithConstraints.maxWidth - side * 2 - gap * (count - 1)) / count).coerceAtLeast(116.dp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(gap)) {
                val m = Modifier.width(button).height(if (compact) 80.dp else 132.dp)
                MusicAction("Source", null, m) { menu = PlayerMenu.SOURCE }
                if (lists) MusicAction("Last played", null, m) { menu = PlayerMenu.RECENT }
                if (lists) MusicAction("Favorites", NovaIcon.STAR, m) { menu = PlayerMenu.FAVORITES }
                MusicAction("Karaoke", NovaIcon.MIC, m, karaoke) { Karaoke.set(context, !karaoke) }
                if (watch != null) MusicAction(watch.title, NovaIcon.TV, m.alpha(if (parked) 1f else .5f)) {
                    if (parked) onExtra(watch) else toast("Video opens when you are in Park")
                }
                MusicAction("More", null, m, onClick = onMore)
            }
        }
        if (menu == PlayerMenu.SOURCE) StockSources(n) { menu = null }
    }
}

@Composable
private fun PlayerRow(n: NowPlaying?, allowed: Boolean, karaoke: Boolean, compact: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val c = Stock.colours
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val gap = if (compact) 12.dp else 38.dp
        val art = minOf(maxHeight * .88f, maxWidth * if (karaoke) .14f else .45f, if (karaoke) 138.dp else 470.dp)
        val button = if (compact) 64.dp else if (karaoke) 96.dp else 132.dp
        val title = stockHeading(when { compact -> StockType.Title; karaoke -> 36.sp; else -> 52.sp })
        @Composable fun words(m: Modifier) {
            Column(m, verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
                androidx.compose.material3.Text(StockSong.shown(n, StockSong.title(n, allowed)), color = c.ink,
                    fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = title, lineHeight = title * 1.2f,
                    maxLines = if (compact || karaoke) 1 else 2, overflow = TextOverflow.Ellipsis)
                val line = StockSong.line(n, allowed)
                if (line.isNotBlank()) androidx.compose.material3.Text(StockSong.shown(n, line), color = c.quiet,
                    fontFamily = Body, fontSize = if (compact) StockType.Small else 32.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact && !karaoke) n?.app?.takeIf { it.isNotBlank() }?.let { StockLine(it, color = c.on) }
            }
        }
        @Composable fun transport(m: Modifier) {
            if (!allowed) { StockButton("Allow", slim = true) { Media.askForAccess(context) }; return }
            Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                @Composable fun key(symbol: NovaIcon, name: String, main: Boolean = false, tap: () -> Unit) {
                    Box(Modifier.size(button).then(if (main) Modifier.background(c.on, CircleShape) else Modifier)
                        .stockTap(onClick = tap).semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                        Icon(symbol, if (main) c.onKey else c.ink, button * .52f)
                    }
                }
                key(NovaIcon.PREV, "Previous") { Media.previous() }
                if (n?.playing == true) key(NovaIcon.PAUSE, "Pause", true) { Media.playPause() }
                else key(NovaIcon.PLAY, "Play", true) { Media.playPause() }
                key(NovaIcon.NEXT, "Next") { Media.next() }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
            if (art >= 56.dp && this@BoxWithConstraints.maxWidth > 500.dp) {
                val corner = art * .07f
                Box(if (n?.art == null) Modifier.border(1.dp, c.quiet.copy(alpha = .45f), RoundedCornerShape(corner)) else Modifier) {
                    StockCover(n, art, corner)
                }
            }
            if (karaoke) {
                words(Modifier.weight(1f))
                transport(Modifier.width(button * 3.4f))
            } else Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                words(Modifier.fillMaxWidth())
                transport(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PlayerTimeline(n: NowPlaying?, compact: Boolean) {
    val c = Stock.colours
    val f = songFraction(n)
    val latest by rememberUpdatedState(n)
    val seekable = n != null && n.durationMs > 0
    Column(Modifier.fillMaxWidth().height(if (compact) 68.dp else 102.dp)) {
        Canvas(Modifier.fillMaxWidth().height(if (compact) 38.dp else 54.dp)
            .semantics { contentDescription = if (seekable) "Song progress ${(100 * f()).roundToInt()} percent" else "No song progress" }
            // another song under the finger: that tap is over
            .pointerInput(seekable, n?.packageName, n?.title, n?.durationMs) {
                if (seekable) detectTapGestures { pos -> latest?.let { Media.seekFraction(it, pos.x / size.width.coerceAtLeast(1)) } }
            }) {
            val a = Offset(0f, center.y)
            val b = Offset(size.width * f(), center.y)
            val stroke = if (compact) 6.dp.toPx() else 9.dp.toPx()
            drawLine(c.track, a, Offset(size.width, center.y), stroke, StrokeCap.Round)
            if (seekable) {
                drawLine(c.on, a, b, stroke, StrokeCap.Round)
                drawCircle(c.on, stroke * 1.25f, b)
            }
        }
        StockSongTimes(n)
    }
}

@Composable
private fun MusicAction(label: String, icon: NovaIcon?, modifier: Modifier, on: Boolean = false, onClick: () -> Unit) {
    val c = Stock.colours
    val ink = if (on) c.onKey else c.ink
    BoxWithConstraints(modifier.background(Stock.chip(on), RoundedCornerShape(22.dp)).stockTap(onClick = onClick)
        .semantics { selected = on }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val size = if (this@BoxWithConstraints.maxHeight < 100.dp) 34.dp else 52.dp
            if (icon != null) Icon(icon, ink, size) else MusicGlyph(label, ink, size)
            StockWord(label, ink, if (this@BoxWithConstraints.maxWidth < 148.dp) StockType.Small else StockType.Title)
        }
    }
}

@Composable
internal fun MusicGlyph(label: String, ink: Color, side: Dp) {
    Canvas(Modifier.size(side)) {
        val u = size.width / 24
        fun line(x: Float, y: Float, xx: Float, yy: Float) =
            drawLine(ink, Offset(x*u,y*u), Offset(xx*u,yy*u), 2*u, StrokeCap.Round)
        when (label) {
            "Last played" -> for (y in listOf(5f,12f,19f)) {
                drawCircle(ink, 1.5f*u, Offset(3*u,y*u))
                line(8f,y,22f,y)
            }
            "Source", "CoastPlay" -> listOf(4,8,11,6,3).forEachIndexed { i,h ->
                line(4f+i*4,12f-h,4f+i*4,12f+h)
            }
            "Radio" -> {
                drawRoundRect(ink, Offset(2*u,7*u), androidx.compose.ui.geometry.Size(20*u,14*u),
                    androidx.compose.ui.geometry.CornerRadius(2*u), style = androidx.compose.ui.graphics.drawscope.Stroke(2*u))
                line(3f,7f,20f,2f)
                drawCircle(ink, 3*u, Offset(8*u,14*u))
                line(15f,12f,19f,12f)
                line(15f,16f,19f,16f)
            }
            "Podcasts" -> {
                drawCircle(ink, 2.5f*u, Offset(12*u,10*u))
                line(12f,15f,12f,22f)
                for (r in listOf(6f,10f)) drawArc(ink, 130f, 280f, false, Offset((12-r)*u,(11-r)*u),
                    androidx.compose.ui.geometry.Size(2*r*u,2*r*u), style = androidx.compose.ui.graphics.drawscope.Stroke(1.65f*u))
            }
            else -> for (x in listOf(4,12,20)) drawCircle(ink, 2*u, Offset(x*u,12*u))
        }
    }
}

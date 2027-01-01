package org.oceanlive.nova.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.media.NowPlaying
import kotlin.math.roundToInt

/** Pure: the two lines of the Stock look's media bar and Home card. */
internal object StockSong {
    /** [words] as they are drawn: a song's own stay as they are, Driftwood's are in its language. */
    fun shown(n: NowPlaying?, words: String): String = if (n == null) Lang.t(words) else words

    fun title(n: NowPlaying?, allowed: Boolean): String = when {
        n != null -> n.title.ifBlank { null } ?: if (n.app.isBlank()) "Music" else if (n.playing) "Playing from ${n.app}" else n.app
        allowed -> "Nothing is playing"
        else -> "Music"
    }

    fun line(n: NowPlaying?, allowed: Boolean): String = when {
        n != null -> n.artist
        allowed -> "Start Spotify or any music app"
        else -> "Allow notification access to see what's playing"
    }
}

/**
 * The Stock look's media bar: the song's progress as the line at its very top, previous / pause / next, the cover, the
 * song, and the app it comes from in the corner. A tap beside the keys opens Media.
 */
@Composable
internal fun StockMediaBar(modifier: Modifier = Modifier) {
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val opens = Tab.MEDIA in LocalTabs.current
    val c = Stock.colours
    BoxWithConstraints(modifier.background(c.card, CARD).then(if (opens) Modifier.stockTap(label = "Open Media") { openTab(Tab.MEDIA) } else Modifier)) {
        val low = maxHeight < 150.dp
        // the bar's places (1151 dp wide); a narrower one (beside the menu on a turned screen) pulls them together
        val tight = low || maxWidth < 1000.dp
        val k = (maxWidth / 1151.dp).coerceAtMost(1f)
        val key = if (low) 56.dp else if (tight) 72.dp else 104.dp
        val art = if (low) 64.dp else if (tight) 72.dp else 88.dp
        StockSongLine(n)
        // nothing plays: the keys and the cover are faint and the words alone and quiet, as on the car's own bar
        val idle = n == null && allowed
        val faint = if (idle) Modifier.alpha(IDLE) else Modifier
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (allowed) {
                // three keys, their middles 120 dp apart from 83 dp on, and the cover from 431
                Row(faint.padding(start = if (tight) 8.dp else 83.dp * k - key / 2),
                    horizontalArrangement = Arrangement.spacedBy(if (tight) 0.dp else 120.dp * k - key)) { StockSongKeys(n, key, key) }
                Spacer(Modifier.width(if (tight) 12.dp else 108.dp * k - key / 2))
                Box(faint) { StockCover(n, art, 8.dp) }
            } else Spacer(Modifier.width(if (tight) 20.dp else 60.dp))
            Column(Modifier.padding(start = if (allowed) (if (tight) 14.dp else 20.dp) else 0.dp, end = 16.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                androidx.compose.material3.Text(StockSong.shown(n, StockSong.title(n, allowed)), color = if (!idle) c.ink else if (!c.day) IDLE_WORDS else c.quiet, fontFamily = Body, fontWeight = if (idle) FontWeight.Normal else FontWeight.Medium,
                    fontSize = if (tight) StockType.Body else if (idle) StockType.Idle else StockType.Title,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = if (idle) "" else StockSong.line(n, allowed)
                if (line.isNotBlank()) androidx.compose.material3.Text(StockSong.shown(n, line), color = NovaColors.Muted, fontFamily = Body, fontSize = if (tight) StockType.Small else StockType.Body,
                    maxLines = if (allowed) 1 else 2, overflow = TextOverflow.Ellipsis)
            }
            // on a low bar the corner's tab reaches down to the words
            if (low && n != null) Spacer(Modifier.width(50.dp))
            if (!allowed) StockButton("Allow", Modifier.padding(end = 24.dp)) { Media.askForAccess(context) }
        }
        n?.let { SourceTab(it.packageName, Modifier.align(Alignment.TopEnd)) }
    }
}

/** Home's media card: the cover, the song, its progress and the keys, one under the other. */
@Composable
internal fun StockMediaCard(modifier: Modifier = Modifier) {
    val n by Media.now.collectAsState()
    val allowed by Media.allowed.collectAsState()
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val opens = Tab.MEDIA in LocalTabs.current
    val c = Stock.colours
    BoxWithConstraints(modifier.background(c.card, CARD).then(if (opens) Modifier.stockTap(label = "Open Media") { openTab(Tab.MEDIA) } else Modifier),
        contentAlignment = Alignment.Center) {
        // under the cover: the two lines, the progress, the keys and the space between them, about 330 dp
        val art = (maxHeight - 384.dp).coerceAtMost(minOf(maxWidth - 80.dp, 420.dp))
        if (art < 110.dp) { StackedSong(n, allowed, maxHeight); return@BoxWithConstraints }
        val side = if (maxWidth < 480.dp) 20.dp else 40.dp
        val between = ((maxWidth - side * 2 - 256.dp) / 2).coerceIn(0.dp, 44.dp)        // beside the three keys' own 256
        Column(Modifier.fillMaxWidth().padding(horizontal = side), horizontalAlignment = Alignment.CenterHorizontally) {
            StockCover(n, art, 12.dp)
            SongWords(n, allowed, StockType.Section, TextAlign.Center, Modifier.fillMaxWidth().padding(top = 26.dp))
            if (allowed) {
                Box(Modifier.padding(top = 26.dp).fillMaxWidth().height(5.dp)) { StockSongLine(n, 2.5.dp) }
                Row(Modifier.padding(top = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(between)) { StockSongKeys(n, 80.dp, 96.dp) }
            } else StockButton("Allow", Modifier.padding(top = 30.dp)) { Media.askForAccess(context) }
        }
        n?.let { SourceTab(it.packageName, Modifier.align(Alignment.TopEnd)) }
    }
}

/** The media card where there is no height for a cover over the words (small screens). */
@Composable
private fun StackedSong(n: NowPlaying?, allowed: Boolean, height: Dp) {
    val context = LocalContext.current
    val slim = height < 150.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(if (slim) 4.dp else 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!slim) StockCover(n, 64.dp, 6.dp)
            SongWords(n, allowed, StockType.Body, TextAlign.Start, Modifier.weight(1f))
        }
        if (allowed) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { StockSongKeys(n, 56.dp, 56.dp) }
        else StockButton("Allow") { Media.askForAccess(context) }
    }
}

private val CARD = RoundedCornerShape(20.dp)
/** The bar's keys and cover while nothing plays, and its words at night. */
private const val IDLE = .4f
private val IDLE_WORDS = Color(0xFFABAFB3)

@Composable
private fun SongWords(n: NowPlaying?, allowed: Boolean, size: androidx.compose.ui.unit.TextUnit, align: TextAlign, modifier: Modifier) {
    val c = Stock.colours
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        androidx.compose.material3.Text(StockSong.shown(n, StockSong.title(n, allowed)), Modifier.fillMaxWidth(), color = c.ink, fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = stockHeading(size),
            textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val line = StockSong.line(n, allowed)
        if (line.isNotBlank()) androidx.compose.material3.Text(StockSong.shown(n, line), Modifier.fillMaxWidth(), color = NovaColors.Muted, fontFamily = Body, fontSize = if (size.value < 25f) StockType.Small else StockType.Body,
            textAlign = align, maxLines = if (allowed) 1 else 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Previous, play or pause, next. [side]: the outer two fields; [middle]: the middle one. */
@Composable
internal fun StockSongKeys(n: NowPlaying?, side: Dp, middle: Dp) {
    val playing = n?.playing == true
    SongKey(StockPic.PREV, "Previous", side) { Media.previous() }
    SongKey(if (playing) StockPic.PAUSE else StockPic.PLAY, if (playing) "Pause" else "Play", middle) { Media.playPause() }
    SongKey(StockPic.NEXT, "Next", side) { Media.next() }
}

@Composable
private fun SongKey(pic: StockPic, label: String, field: Dp, onClick: () -> Unit) =
    Box(Modifier.size(field).press(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) { StockPicture(pic, 48.dp, 48.dp) }

/** The song's cover, or the stock's grey box with a note; for a station of the car's radio, with a radio. */
@Composable
internal fun StockCover(n: NowPlaying?, size: Dp, corner: Dp) {
    val art = n?.art
    if (n?.radio == true) { val c = Stock.colours; androidx.compose.foundation.Canvas(Modifier.size(size)) { radioTile(c) }; return }
    if (art == null) { StockPicture(StockPic.ART_EMPTY, size, size); return }
    // the cover at the size it is drawn at: players hand out pictures of up to a megapixel. Made off the main thread; the
    // last song's stays until it is there
    val px = with(LocalDensity.current) { size.toPx().roundToInt() }
    val preview = LocalInspectionMode.current
    val small by produceState(remember { if (preview || !large(art, px)) made(art, px) else null }, art, px) {
        value = withContext(Dispatchers.Default) { made(art, px) }
    }
    val image = small
    if (image == null) { StockPicture(StockPic.ART_EMPTY, size, size); return }
    Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(RoundedCornerShape(corner)))
}

/** Pure: whether a cover is worth drawing smaller first. */
private fun large(art: Bitmap, px: Int): Boolean = minOf(art.width, art.height) > px * 3 / 2

private fun made(art: Bitmap, px: Int): ImageBitmap? = runCatching { cover(art, px) }.getOrNull()

private fun cover(art: Bitmap, px: Int): ImageBitmap {
    if (!large(art, px)) return art.asImageBitmap()
    val k = px.toFloat() / minOf(art.width, art.height)
    return Bitmap.createScaledBitmap(art, (art.width * k).roundToInt().coerceAtLeast(1), (art.height * k).roundToInt().coerceAtLeast(1), true).asImageBitmap()
}

/**
 * How far the song is, as a line; without [round] the 5 dp line at the top of the bar, cut to the card's corners. On
 * its own, so its small steps redraw nothing else.
 */
@Composable
internal fun StockSongLine(n: NowPlaying?, round: Dp? = null) {
    val at = songFraction(n)
    val c = Stock.colours
    Spacer(Modifier.fillMaxWidth().height(5.dp).semantics { contentDescription = if (n != null && n.durationMs > 0) "Song progress ${(at() * 100).roundToInt()} percent" else "No song" }
        .drawBehind {
            val f = at()
            if (round != null) {
                val r = CornerRadius(round.toPx())
                drawRoundRect(c.track, cornerRadius = r)
                if (f > 0f) drawRoundRect(c.on, size = Size(size.width * f, size.height), cornerRadius = r)
            } else clipRect {
                // the top slice of the card's own shape
                val card = Size(size.width, 80.dp.toPx()); val r = CornerRadius(20.dp.toPx())
                drawRoundRect(c.track, size = card, cornerRadius = r)
                if (f > 0f) clipRect(right = size.width * f) { drawRoundRect(c.on, Offset.Zero, card, r) }
            }
        })
}

/** How long the song has played and how long it is, under its line; nothing while the app doesn't say. */
@Composable
internal fun StockSongTimes(n: NowPlaying?, modifier: Modifier = Modifier) {
    if (n == null || n.durationMs <= 0) return
    val at = rememberPosition(n)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (t in listOf(at, n.durationMs)) Text(liveNumbers(songTime(t)), color = NovaColors.Muted, fontFamily = Body, fontSize = StockType.Small)
    }
}

/** The app the song comes from, in the bar's top corner: nothing when Android has no picture for it (a phone over Bluetooth). */
@Composable
private fun SourceTab(pkg: String, modifier: Modifier) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { 32.dp.toPx().roundToInt() }
    val icon by produceState<ImageBitmap?>(null, pkg, px) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val d = context.packageManager.getApplicationIcon(pkg)
                Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, px, px); d.draw(Canvas(it)) }.asImageBitmap()
            }.getOrNull()
        }
    }
    val i = icon ?: return
    val here = rememberHere()
    val toast = LocalToast.current
    // a tap opens that app: CoastPlay the way its key in the menu does, any other as its tile in Apps does
    val name = remember(pkg) { runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault("") }
    val opens = remember(pkg) { pkg in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES || pkg != context.packageName && context.packageManager.getLaunchIntentForPackage(pkg) != null }
    val open = {
        if (pkg in org.oceanlive.nova.icc.CoastPlaySwap.PACKAGES) CoastPlayKey.tap(context, pkg, here)
        else OpenApp.launch(context, pkg, name)?.let(toast)
        Unit
    }
    Box(modifier.then(if (opens) Modifier.stockTap(label = "Open $name", onClick = open) else Modifier).size(47.dp, 52.dp).background(Stock.colours.body, RoundedCornerShape(topEnd = 20.dp, bottomStart = 10.dp)), contentAlignment = Alignment.Center) {
        Image(i, contentDescription = null, Modifier.size(32.dp))
    }
}

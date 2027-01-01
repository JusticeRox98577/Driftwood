package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.media.NowPlaying
import kotlin.math.roundToInt

/*
 * The playing song on the driver display: its cover (a still picture), title, artist and how far it is. Nothing here moves
 * but the line, one step a second; nothing can be tapped. Without a song its place is quiet.
 */

/** "Title · Artist", or null while nothing plays. */
internal fun songLine(n: NowPlaying?): String? = n?.takeIf { it.playing && it.title.isNotBlank() }?.let { listOf(it.title, it.artist).filter { s -> s.isNotBlank() }.joinToString(" · ") }

/** The Music layout's card, and the song in a rectangle of the car's own display. [w] x [h]: its size in units. */
@Composable
internal fun ClusterSong(n: NowPlaying?, w: Float, h: Float, ink: BoardInk, modifier: Modifier = Modifier) {
    val song = n?.takeIf { it.title.isNotBlank() }
    Box(modifier.fillMaxSize().background(ink.card, RoundedCornerShape(ink.corner))) {
        if (song == null) { Text("No song now", Modifier.align(Alignment.Center), color = ink.quiet, fontFamily = LookBody, fontSize = 22.sp, maxLines = 1); return@Box }
        val pad = if (h < 130) 12f else 24f
        // low places keep the words and drop the times; narrow ones keep the words and drop the cover
        val cover = minOf(h - 2 * pad, w * .42f, 300f).let { if (w - it - 3 * pad < 190) 0f else it }
        val low = h < 170
        Row(Modifier.fillMaxSize().padding(pad.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(pad.dp)) {
            if (cover > 0f) SongCover(song, cover.dp, if (low) 8.dp else 14.dp)
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                val big = !low && w >= 420
                androidx.compose.material3.Text(song.title, color = ink.ink, fontFamily = LookDisplay, fontWeight = FontWeight.Bold, fontSize = if (h < 100) 22.sp else if (big) 38.sp else 26.sp,
                    lineHeight = if (big) 46.sp else 32.sp, maxLines = if (h > 230 || !low && !big) 2 else 1, overflow = TextOverflow.Ellipsis)
                val by = artist(song)
                if (by.isNotBlank()) androidx.compose.material3.Text(by, color = ink.ink, fontFamily = LookBody, fontSize = if (h < 100) 18.sp else if (big) 26.sp else 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (song.durationMs > 0) {
                    Spacer(Modifier.height(if (low) 8.dp else 22.dp))
                    SongProgress(song, ink)
                    if (!low) SongTimes(song, ink)
                }
            }
        }
    }
}

/**
 * The song as a card: a small cover, title, artist and how far it is. [place]: 108 high, 300 wide on the map. [onMap]: it stands
 * on the map, from whose land its own ground is hardly different, so it has an edge there.
 */
@Composable
internal fun SongCard(song: NowPlaying, place: Area, ink: BoardInk, onMap: Boolean = false) {
    // a short name stands big on one line with the artist under it; a long one takes both lines, no higher than the cover
    val measure = rememberTextMeasurer(4)
    val density = LocalDensity.current
    val style = TextStyle(fontFamily = NunitoSans, fontWeight = FontWeight.Bold, fontSize = 27.sp, letterSpacing = 0.sp)
    val room = place.w - 84 - 12 - 14 - 14
    val short = remember(song.title, room, density) { place.w > 400 || measure.measure(song.title, style, softWrap = false, maxLines = 1).size.width <= room * density.density }
    val shape = RoundedCornerShape(22.dp)
    Row(Modifier.fillMaxSize().background(if (onMap && ink.light) ink.ground else ink.card, shape).then(if (onMap) Modifier.border(2.dp, ink.track, shape) else Modifier).padding(start = 12.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        SongCover(song, 84.dp, 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            if (short) Own(song.title, ink.ink, 27f, FontWeight.Bold, line = 34f) else Own(song.title, ink.ink, 24f, FontWeight.Bold, lines = 2, line = 28f)
            val by = artist(song)
            if (short && by.isNotBlank()) Own(by, ink.quiet, 24f, line = 30f)
            if (song.durationMs > 0) { Spacer(Modifier.height(if (short) 8.dp else 10.dp)); SongProgress(song, ink, 5.dp) }
        }
    }
}

/** The song in a whole third: a big cover, and title, artist and progress beside it. [ground]: what stands behind it. */
@Composable
internal fun SongThird(song: NowPlaying, place: Area, ink: BoardInk, ground: Color = ink.card) {
    val pad = 28f
    val cover = minOf(place.h - 2 * pad, place.w * .42f)
    Row(Modifier.fillMaxSize().background(ground, RoundedCornerShape(26.dp)).padding(pad.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        SongCover(song, cover.dp, 18.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Own(song.title, ink.ink, 34f, FontWeight.Bold, lines = 3, line = 41f)
            val by = artist(song)
            if (by.isNotBlank()) Own(by, ink.quiet, 26f, modifier = Modifier.padding(top = 4.dp), line = 33f)
            if (song.durationMs > 0) { Spacer(Modifier.height(20.dp)); SongProgress(song, ink); SongTimes(song, ink, flat = true) }
        }
    }
}

/** The artist; paused, that goes first. */
private fun artist(n: NowPlaying): String = if (n.playing) n.artist else listOf("Paused", n.artist).filter { it.isNotBlank() }.joinToString(" · ")

@Composable
private fun SongProgress(n: NowPlaying, ink: BoardInk, height: Dp = 6.dp) {
    val at = songFraction(n)
    Spacer(Modifier.fillMaxWidth().height(height).semantics { contentDescription = "Song progress ${(at() * 100).roundToInt()} percent" }.drawBehind {
        val f = at()
        val r = CornerRadius(size.height / 2)
        drawRoundRect(ink.track, cornerRadius = r)
        if (f > 0f) drawRoundRect(ink.on, size = Size(maxOf(size.height, size.width * f), size.height), cornerRadius = r)
    })
}

@Composable
private fun SongTimes(n: NowPlaying, ink: BoardInk, flat: Boolean = false) {
    val at = rememberPosition(n)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        for (t in listOf(at, n.durationMs)) if (flat) Say(songTime(t), ink.quiet, 24f, line = 30f) else Text(songTime(t), color = ink.quiet, fontFamily = LookBody, fontSize = 20.sp)
    }
}

/** The song's own cover. Without one: the centre screen's quiet tile in OV Oops, else a small note drawn by us, or a radio for a station of the car's. */
@Composable
private fun SongCover(n: NowPlaying, size: Dp, corner: Dp) {
    if (n.art != null || Stock.on) { StockCover(n, size, corner); return }
    val c = LocalBoardInk.current
    Box(Modifier.size(size).background(c.track, RoundedCornerShape(corner)).drawBehind {
        if (n.radio) { radio(c.quiet, .56f); return@drawBehind }
        // as thin and as quiet as the rest of the card: the title is what is to be read
        val u = this.size.minDimension * .6f / 24f; val o = this.size.minDimension * .2f; val w = u
        fun at(x: Float, y: Float) = Offset(o + x * u, o + y * u)
        drawLine(c.quiet, at(10f, 16.4f), at(10f, 7.4f), w, StrokeCap.Round)
        drawLine(c.quiet, at(16f, 15f), at(16f, 6f), w, StrokeCap.Round)
        drawLine(c.quiet, at(10f, 7.4f), at(16f, 6f), 2 * w, StrokeCap.Round)
        for (p in listOf(at(8.2f, 16.6f), at(14.2f, 15.2f))) drawCircle(c.quiet, 1.8f * u, p, style = Stroke(w))
    }) {}
}

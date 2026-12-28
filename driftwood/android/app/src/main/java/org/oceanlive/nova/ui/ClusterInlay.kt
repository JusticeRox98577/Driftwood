package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.cluster.Area
import org.oceanlive.nova.cluster.ClusterCharge
import org.oceanlive.nova.cluster.ClusterPlaces
import org.oceanlive.nova.cluster.ClusterView
import org.oceanlive.nova.cluster.InlayPart
import org.oceanlive.nova.cluster.InlayPlaces
import org.oceanlive.nova.cluster.Matter
import org.oceanlive.nova.link.Gear

/** What Driftwood shows there unless asked for more: the car draws its own next turn, and there are never two arrows. */
val INLAY_PARTS: Set<InlayPart> = InlayPart.entries.toSet() - InlayPart.TURN

/**
 * Driftwood's map, song and one line inside the car's own driver display: the car goes on drawing speed, gear, warnings and
 * everything else there, and Driftwood fills only [place], a rectangle in pixels it is given. There is no speed, no gear and
 * no light of ours in it, and nothing is drawn outside it. How the rectangle comes about, and what is allowed there, is the
 * caller's business (docs/driver-display.md, "A part of the car's own display").
 *
 * [displayHeightPx]: the whole display's height: words are as big as on Driftwood's own driver display. [wants]: the parts
 * that may show; which of them do depends on the room and on what there is to show. [freeTop]: pixels at the rectangle's top
 * that stay the plain ground, for a card of the car's own. While the car charges in Park, the charge has the map's place.
 */
@Composable
internal fun ClusterInlay(view: ClusterView, x: ClusterExtras, place: InlayRect, displayHeightPx: Int, wants: Set<InlayPart> = INLAY_PARTS, freeTop: Int = 0) {
    val look = LocalNovaLook.current
    val ink = remember(look) { BoardInk.of(look) }
    val unit = displayHeightPx / ClusterPlaces.FLAT_H
    val song = x.song?.takeIf { it.title.isNotBlank() }
    val charge = x.charge?.takeIf { view.charging && view.gear == Gear.P }
    val trip = x.trip?.takeIf { charge == null }
    // a place that doesn't begin at the display's edge has a middle, not a left edge
    val centred = place.x > 0
    val parts = remember(place, unit, wants, trip != null, song != null, charge != null, freeTop) {
        InlayPlaces.of(place.width.toFloat(), place.height.toFloat(), unit, wants, guiding = trip != null, song = song != null, charging = charge != null, free = freeTop.toFloat(), centred = centred)
    }
    CompositionLocalProvider(LocalDensity provides Density(unit, 1f), LocalBoardInk provides ink) {
        Box(Modifier.fillMaxSize()) {
            At(Area(place.x / unit, place.y / unit, place.width / unit, place.height / unit), Modifier.background(ink.ground)) {
                Box(Modifier.fillMaxSize()) {
                    val map = parts[InlayPart.MAP]; val card = parts[InlayPart.SONG]
                    if (map != null) At(map) {
                        // the song on the map, or, with no map to be had, in its stead: as wide as in Driftwood's own display
                        val on = card?.takeIf { map.holds(it) }
                        val wide = minOf(map.w - 48, 592f)
                        val alone = Area(map.x + if (centred) (map.w - wide) / 2 else 24f, map.y + 20, wide, map.h - 40)
                        MapAndSong(map, on, alone, song.takeIf { on != null }, x.map(), x.trip != null, ink, fadeLeft = centred, most = MAP_FPS, lost = x.trip?.lost == true)
                    }
                    if (card != null && song != null && map?.holds(card) != true) At(card) { if (card.h > 200 && card.w >= 480) SongThird(song, card, ink) else SongCard(song, card, ink) }
                    parts[InlayPart.TURN]?.let { a -> trip?.let { At(a) { TurnCard(it, ink, flat = true) } } }
                    parts[InlayPart.CHARGE]?.let { a -> charge?.let { At(a) { ChargeInlay(view, it, a, ink) } } }
                    parts[InlayPart.LINE]?.let { a ->
                        val m = Matter.of(view, trip.takeIf { InlayPart.TURN in wants }, songLine(song))
                        if (m != Matter.Nothing) At(a, Modifier.background(ink.card, RoundedCornerShape(ink.corner)).padding(horizontal = 16.dp)) { MatterLine(m, ink, 28f, NunitoSans) }
                    }
                }
            }
        }
    }
}

/** The map there draws half as often: the car's screen computer also runs the centre screen. */
private const val MAP_FPS = 15

/** The charge in a rectangle: percent, power, the bar with the limit on it, and under them what else is known. */
@Composable
private fun ChargeInlay(view: ClusterView, c: ClusterCharge, a: Area, ink: BoardInk) {
    val facts = chargeFacts(view, c).takeIf { a.h >= 190 }.orEmpty()
    // as big as the height allows, in three steps
    val tall = a.h >= 300
    val big = if (tall) 110f else if (a.h >= 200) 88f else 64f
    // the last words have some air of their own under them: as much goes over the first
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(top = if (facts.isEmpty()) 0.dp else 14.dp), verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.alignByBaseline(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Say(percent(view) + "%", ink.ink, big, FontWeight.Bold, Modifier.alignByBaseline().figuresOnly(big))
                c.limitPct?.takeIf { it < 100 }?.let { Say("to $it%", ink.quiet, 28f, modifier = Modifier.alignByBaseline().figuresOnly(28f)) }
            }
            Say(c.kw?.let { kilowatts(it) } ?: "Charging", ink.ink, 44f, FontWeight.Bold, Modifier.alignByBaseline().figuresOnly(44f))
        }
        Spacer(Modifier.height((if (tall) 24 else 16).dp))
        ChargeLine(view, ink, (if (tall) 20 else 16).dp, c.limitPct)
        if (facts.isNotEmpty()) { Spacer(Modifier.height((if (tall) 24 else 14).dp)); Facts(facts, ink, line = false) }
    }
}

/** As high as figures of [size] are, without the air a font keeps over and under them. */
private fun Modifier.figuresOnly(size: Float) = layout { text, limits ->
    val it = text.measure(limits.copy(minHeight = 0, maxHeight = Constraints.Infinity)); val high = (size * .71f).dp.roundToPx()
    layout(it.width, high, mapOf(FirstBaseline to high)) { it.place(0, high - it[FirstBaseline]) }
}

/** Where on the driver display, in its pixels. */
data class InlayRect(val x: Int, val y: Int, val width: Int, val height: Int)

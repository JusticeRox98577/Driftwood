package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.voice.VoiceNav

/**
 * The top of the Stock look: the car from above in the middle of the screen, the arcs of what its parking sensors see
 * round it (ui/StockSensors.kt), and the two side cameras' keys on a car with a
 * bridge (icc/LiveCamera.kt). Open doors and the trunk stand open in the picture (ui/CarTop.kt), open windows are lit and
 * a low tire is amber at its wheel (ui/OpenCar.kt).
 *
 * The car ([StockPic.CAR_TOP], res/drawable-nodpi/car_top.webp, car_front, car_rear and their _paint) is rendered from
 * straight above from Fisker Ocean 3D by CoastPlay (github.com/cariacou/fisker-ocean-3d), these pictures CC BY 4.0, adapted from
 * fisker-ocean-3d-model by jdebardi and contributors, based on "Fisker Ocean (low-poly)" by LagzDesign, both CC BY 4.0.
 * Changed: rendered to pictures, without its badges and names; the solar roof's lines and the front lamps are drawn by us.
 * driftwood/tools/stock-car makes them again. ui/CarPaint.kt gives the car its paint.
 */
@Composable
internal fun StockCarArea(modifier: Modifier = Modifier, cameras: Boolean = camerasOffered(LocalPlatform.current == org.oceanlive.nova.Platform.ICC && !LocalHardware.current)) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val tabs = LocalTabs.current
    val opens = DockTabs.firstShown(tabs, Tab.CAR, Tab.BATTERY)
    BoxWithConstraints(modifier) {
        // one of the page's pixels (the car: 110 x 246 of them); smaller where the arcs would not fit
        val px = PX * minOf(1f, maxHeight / ROOM_H, maxWidth / ROOM_W)
        val w = px * StockSensors.CAR_W; val h = px * StockSensors.CAR_H
        val left = (maxWidth - w) / 2; val top = (maxHeight - h) / 2
        CarPicture(w, h, Modifier.absoluteOffset(left, top).then(if (opens == null) Modifier else Modifier.stockTap { openTab(opens) }),
            when (opens) { Tab.CAR -> ". Opens doors, windows, tires and locks"; null -> ""; else -> ". Opens Battery" })
        SensorArcs(px, top)
        if (cameras) {
            @Composable fun camera(view: LiveCamera.View, x: Float, y: Float, turn: Float) {
                // the picture's own pixels, from the car's front edge
                CameraKey(view, turn, Modifier.absoluteOffset(maxWidth / 2 + px * x - 30.dp, top + px * y - 30.dp)) {
                    LiveCamera.open(context, view)
                }
            }
            camera(LiveCamera.View.LEFT, -123.5f, 234f, 45f)
            camera(LiveCamera.View.RIGHT, 123.5f, 234f, -45f)
        }
    }
}

/** The car itself, on its own: a new reading of a door or a tire redraws it and nothing round it. [opens]: what a tap does, in words. */
@Composable
private fun CarPicture(w: Dp, h: Dp, modifier: Modifier, opens: String) {
    val shown = rememberOpen()
    Box(modifier.semantics { contentDescription = "Your car" + shown?.spoken.orEmpty() + opens }) {
        CarFromAbove(shown, w, h)
    }
}

/** One pixel of the stock screen (1080 across the car's 1350 dp). */
private val PX = 1.25.dp
/** The room the car takes with all its arcs. */
private val ROOM_H = 430.dp
private val ROOM_W = 250.dp
/** How far in front of the car its farthest arc is, in the page's pixels. */
private const val ARCS = 38f

/** The arcs, on their own: a new reading (two or three a second, only while manoeuvring) redraws them and nothing else. */
@Composable
private fun SensorArcs(px: Dp, top: Dp) {
    val zones = rememberParkSensors()
    if (zones.isEmpty()) return
    val lit = remember(zones) { StockSensors.lit(zones) }
    // over the farthest arc, where there is room for a line
    if (org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.ParkSensors.CONFIRMED) && top >= px * ARCS + 30.dp)
        Box(Modifier.fillMaxWidth().absoluteOffset(y = top - px * ARCS - 28.dp), contentAlignment = Alignment.Center) { StockWord("Unconfirmed. Go by the car's own chimes", Stock.colours.quiet, StockType.Small) }
    Spacer(Modifier.fillMaxSize().drawBehind { with(StockSensors) { drawSensors(lit, Offset(size.width / 2, top.toPx()), px.toPx()) } })
}

/** A camera's key. */
@Composable
private fun CameraKey(view: LiveCamera.View, turn: Float, modifier: Modifier, onClick: () -> Unit) {
    val c = Stock.colours
    Box(modifier.size(60.dp).press(onClick = onClick).semantics { contentDescription = "${view.label} camera" }, contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(50.dp).drawBehind { cameraSign(turn, c.ink) })
    }
}

/** So long a line leaves room for the 12 V card beside it on a small screen too: "Front right tire: check it". */
private const val SHORT_LINE = 26

/**
 * Home's notes, over the foot of the car's area, and only when they have something to say: the one line with what matters
 * now (ui/HomeNow.kt), the 12 V guard's card, and the copilot's answer. [aside]: how far the
 * car's middle is from the notes': the one line stands right under the car.
 */
@Composable
internal fun StockNotes(modifier: Modifier = Modifier, aside: Dp = 0.dp) {
    val openTab = LocalOpenTab.current
    val line = rememberHomeNow()
    // Battery's first page has no 12 V on it in this look: straight to the part that has
    val v12: @Composable (Modifier) -> Unit = { m -> CompositionLocalProvider(LocalOpenTab provides { t: Tab -> if (t == Tab.BATTERY) VoiceNav.open(t, "details"); openTab(t) }) { Battery12VCompact(m) } }
    val low = says12V() && line?.about?.hides12 != true
    BoxWithConstraints(modifier) {
        val wide = maxWidth >= 1000.dp || maxWidth >= 640.dp && (line?.text?.length ?: 0) <= SHORT_LINE
        val most = maxWidth * .6f
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // both beside each other where there is room: one under the other they would lie over the wheel that is meant
            if (line != null && low && wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                HomeNowLine(line, Modifier.widthIn(max = most), fill = false); v12(Modifier.weight(1f))
            } else { HomeNowLine(line, Modifier.absoluteOffset(x = aside)); if (low) v12(Modifier) }
            CopilotCard()
        }
    }
}

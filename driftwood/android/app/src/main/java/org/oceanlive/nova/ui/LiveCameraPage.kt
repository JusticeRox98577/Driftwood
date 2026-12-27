package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CameraPlace
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.DrivingCameras
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.View
import org.oceanlive.nova.icc.LiveSession

/**
 * The Cameras page: a dark page with a black place exactly where the car draws its own camera picture, over all of
 * Driftwood while it is open, in the app and in its floating window while driving (icc/LiveCamera.kt has the rules and
 * does the work). A camera for manoeuvring: any gear but reverse, at parking speed; on the owner's car while driving too, if
 * the driver turned that on in Park (icc/DrivingCameras.kt). In reverse it closes itself, without a
 * word on the screen, for the car's own rear camera. Another tab, Home and Back close it too.
 */
@Composable
fun LiveCameraHost() {
    if (LocalInspectionMode.current) return
    val open by LiveCamera.open.collectAsState()
    if (!open) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val me = Any()
        val watch = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) LiveCamera.page.on(me) else if (e == Lifecycle.Event.ON_STOP) LiveCamera.page.off(me)
        }
        lifecycle.addObserver(watch)                            // (says ON_START at once when it is started already)
        onDispose { lifecycle.removeObserver(watch); LiveCamera.page.off(me) }
    }
    // the screen stays on under the car's picture
    val window = LocalView.current
    DisposableEffect(window) { val was = window.keepScreenOn; window.keepScreenOn = true; onDispose { window.keepScreenOn = was } }
    // also when no view is open any more and only a message is left: nothing of Driftwood's over the car's rear camera
    val reversing = Driving.reversing(Hub.state.collectAsState().value.vehicle)
    LaunchedEffect(reversing) { if (reversing) LiveCamera.leave() }
    val tab by OpenTab.flow.collectAsState()
    val openedOn = remember { tab }
    LaunchedEffect(tab) { if (tab != openedOn) LiveCamera.leave() }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { LiveCamera.leave() }
    val st by LiveCamera.state.collectAsState()
    LiveCameraHere(st)
}

/** The page with what it takes from the car's own settings: the driving side, and how far up the owner lifted the dock. */
@Composable
internal fun LiveCameraHere(st: LiveCamera.State) {
    val context = LocalContext.current
    val rhd by DriveSide.flow(context).collectAsState()
    val lift by DockLift.flow(context).collectAsState()
    val driving by DrivingCameras.on.collectAsState()
    LiveCameraScreen(st, rhd == true, lift,
        compact = LocalPanelWindow.current != null && !st.signal && !st.leftOver && !driving,
        onView = { LiveCamera.show(context, it) }, onClose = { LiveCamera.close() }, driving = driving)
}

/** Always dark, whatever look Driftwood wears: the picture is what there is to see. [Place] is black, so that its edges show round no picture. */
private object CamColors {
    val Back = Color(0xFF10151B)
    val Place = Color(0xFF000000)
    val Tile = Color(0xFF262F3A)
    /** The chosen side: in the OV Oops look its own colour for what is on (as at night: the page is dark by day too). */
    val On get() = if (Stock.on) Stock.colours(false).key else Color(0xFF7FD3C4)
    val OnInk get() = if (Stock.on) Stock.colours(false).onKey else Color(0xFF04211C)
    val Ink = Color(0xFFF1F5F8)
    val Soft = Color(0xFFB4C0CC)
    val Warn = Color(0xFFFFB347)
}

/** Bigger than elsewhere, and the same in every look: this page is read at a glance. */
private object CamType {
    val Name = 40.sp
    val Key = 42.sp
    val Words = 32.sp
    val Small = 26.sp
}

/** Pure: what stands in the place while the car draws no picture there; null: nothing, the picture is up. */
internal fun cameraWords(st: LiveCamera.State): String? = when (st.phase) {
    Phase.OPENING -> st.note ?: "Opening the ${st.view?.label?.lowercase() ?: "side"} camera…"
    Phase.ASKED -> "Waiting for the car's picture…"
    Phase.MISSING -> "The car isn't sending this camera"
    Phase.SHOWN, Phase.CLOSING -> null
    Phase.OFF -> st.note ?: "Tap a camera"
}

/** Pure: the name over the picture: a side's only once the car says that it is this side's picture, or that there is none. */
internal fun cameraTitle(st: LiveCamera.State): String = when {
    st.view == null || st.doubt -> "Cameras"
    st.phase == Phase.OPENING || st.phase == Phase.ASKED -> "Opening ${st.view.label.lowercase()}…"
    st.phase == Phase.SHOWN || st.phase == Phase.MISSING -> "${st.view.label} camera"
    else -> "Cameras"
}

/**
 * [lift]: the bottom of the Ocean's screen is behind the climate strip's housing, and the owner's own lift for the dock keeps
 * clear of it. [corner]: where this page begins on the screen; null: it finds out. [driving]: it opens at speed too, so the
 * mirrors come first in its words.
 */
@Composable
fun LiveCameraScreen(st: LiveCamera.State, rhd: Boolean, lift: Int = DockLift.DEFAULT, corner: IntOffset? = null, onView: (View) -> Unit, onClose: () -> Unit, driving: Boolean = false, compact: Boolean = false) {
    var found by remember { mutableStateOf(IntOffset.Zero) }
    val rail = compact && !driving && !st.signal && !st.leftOver
    Layout(content = {
        if (compact) {
            Box(Modifier.fillMaxWidth().background(CamColors.Back, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .padding(horizontal = 22.dp, vertical = 12.dp)) { CamTop(st, onClose) }
        } else CamTop(st, onClose)
        Box(Modifier.background(CamColors.Place), contentAlignment = Alignment.Center) { CamPlace(st, onView) }
        if (compact) {
            Box(Modifier.fillMaxWidth().background(CamColors.Back, RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp))
                .padding(18.dp)) { CamBelow(st, driving, onView, compact = true, sideKeys = rail) }
        } else CamBelow(st, driving, onView)
        CamTurned(onClose)
        if (rail) Column(Modifier.fillMaxSize().background(CamColors.Back).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (v in View.entries) CamButton(v.label, "${v.label} camera",
                lit = st.view == v && st.phase != Phase.OFF,
                modifier = Modifier.fillMaxWidth().weight(1f), side = true) { onView(v) }
        }
    }, Modifier.fillMaxSize().background(if (compact) Color.Black.copy(alpha = .34f) else CamColors.Back)
        .pointerInput(Unit) { }                                 // takes the touches: nothing under it is tapped
        .onGloballyPositioned { if (corner == null) found = it.positionOnScreen().round() }) { parts, c ->
        val w = c.maxWidth; val h = c.maxHeight
        if (!CameraPlace.upright(w, h)) {
            val turned = parts[3].measure(Constraints(maxWidth = w, maxHeight = h))
            return@Layout layout(w, h) { turned.place((w - turned.width) / 2, (h - turned.height) / 2) }
        }
        fun spot(at: IntOffset) = CameraPlace.from(at.x, at.y, rhd)
        val spot = spot(corner ?: found)
        val gap = if (compact) 0 else 20.dp.roundToPx()
        // The ICC draws the video itself. Extend only our backing and controls to the edges.
        val panelWidth = if (compact) w else CameraPlace.WIDTH
        fun room(height: Int) = Constraints(panelWidth, panelWidth, 0, height.coerceAtLeast(0))
        val top = parts[0].measure(room(spot.top - gap))
        val place = parts[1].measure(Constraints.fixed(if (rail) CameraPlace.WIDTH else panelWidth, CameraPlace.HEIGHT))
        val side = if (rail) parts[4].measure(Constraints.fixed(
            (if (rhd) w - spot.right else spot.left).coerceAtLeast(0), CameraPlace.HEIGHT)) else null
        val below = parts[2].measure(room(h - spot.bottom - gap - (lift + 12).dp.roundToPx()))
        layout(w, h) {
            // asked again here: right in the very first frame too
            val exact = spot(corner ?: coordinates?.positionOnScreen()?.round() ?: found)
            val left = if (compact) 0 else exact.left
            top.place(left, exact.top - gap - top.height)
            place.place(if (rail) exact.left else left, exact.top)
            side?.place(if (rhd) exact.right else 0, exact.top)
            below.place(left, exact.bottom + gap)
        }
    }
}

/** The camera's name and Close, right over the picture. */
@Composable
private fun CamTop(st: LiveCamera.State, onClose: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(cameraTitle(st), Modifier.weight(1f),
        fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = CamType.Name, color = CamColors.Ink, maxLines = 1)
    CamButton("Close", "Close the cameras", lit = false, Modifier.padding(start = 12.dp).widthIn(min = 200.dp), onClick = onClose)
}

/** In the picture's place, where nothing has to be read or tapped while the car may draw there. */
@Composable
private fun CamPlace(st: LiveCamera.State, onView: (View) -> Unit) {
    val words = cameraWords(st) ?: return
    Column(Modifier.padding(horizontal = 110.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(36.dp)) {
        Text(words, fontFamily = Body, fontSize = CamType.Words, lineHeight = CamType.Name, textAlign = TextAlign.Center,
            color = if (st.phase == Phase.OPENING || st.phase == Phase.ASKED) CamColors.Soft else CamColors.Ink)
        if (st.phase == Phase.MISSING && st.view != null)
            CamButton("Try again", "Try the ${st.view.label.lowercase()} camera again", lit = false, Modifier.widthIn(min = 260.dp)) { onView(st.view) }
    }
}

internal const val MIRRORS_FIRST = "Mirrors and a look over your shoulder first. Not a blind-spot camera: cars further away can look different here or be missing."

/** What the page always says at parking speed, and until a car was seen with it, that too. */
internal fun parkingAid(guess: Boolean = org.oceanlive.nova.OwnerPreview.tellsGuess(LiveCamera.CONFIRMED)): String =
    "A parking aid, not a blind-spot camera. Look around the car yourself too." + if (guess) "\nNot confirmed in a car yet. Try it in Park first." else ""

/** Left and Right, big, and what there is to know about the picture. */
@Composable
private fun CamBelow(st: LiveCamera.State, driving: Boolean, onView: (View) -> Unit, compact: Boolean = false, sideKeys: Boolean = false) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
    if (!sideKeys) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        for (v in View.entries) CamButton(v.label, "${v.label} camera", lit = st.view == v && st.phase != Phase.OFF, Modifier.weight(1f), tall = !compact) { onView(v) }
    }
    val warning = st.note.takeIf { st.phase == Phase.SHOWN || st.phase == Phase.CLOSING }
    if (warning != null) Text(warning, Modifier.fillMaxWidth(), fontFamily = Body, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
        fontSize = CamType.Words, lineHeight = CamType.Name, color = CamColors.Warn)
    Text((if (st.signal) "Closes by itself after the turn signal.\n" else "") + if (driving) MIRRORS_FIRST else parkingAid(),
        Modifier.fillMaxWidth(), fontFamily = Body, textAlign = TextAlign.Center, fontSize = CamType.Small, lineHeight = CamType.Words, color = CamColors.Soft)
}

/** The screen is turned: nobody has seen where the picture is then, so there are no cameras. */
@Composable
private fun CamTurned(onClose: () -> Unit) = Column(Modifier.padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(30.dp)) {
    Text(LiveSession.TURNED, fontFamily = Body, fontSize = CamType.Words, lineHeight = CamType.Name, color = CamColors.Ink, textAlign = TextAlign.Center)
    CamButton("Close", "Close the cameras", lit = false, Modifier.widthIn(min = 260.dp), onClick = onClose)
}

@Composable
private fun CamButton(text: String, spoken: String, lit: Boolean, modifier: Modifier, tall: Boolean = false, side: Boolean = false, onClick: () -> Unit) {
    Box(modifier.press(onClick = onClick).then(if (tall) Modifier.height(190.dp) else Modifier.heightIn(min = 88.dp)).background(if (lit) CamColors.On else CamColors.Tile, rounded(24.dp))
        .semantics { contentDescription = spoken; selected = lit }.padding(horizontal = if (side) 4.dp else 24.dp), contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = if (tall) CamType.Key else CamType.Words,
            color = if (lit) CamColors.OnInk else CamColors.Ink, maxLines = 1)
    }
}

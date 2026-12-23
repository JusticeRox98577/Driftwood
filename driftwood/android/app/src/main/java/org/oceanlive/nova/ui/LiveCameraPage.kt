package org.oceanlive.nova.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.View

/**
 * The Cameras page: the car's camera picture with a button for each view, over all of Driftwood while it is open, in
 * the app and in its floating window while driving (icc/LiveCamera.kt has the rules and does the work). It is a camera
 * for manoeuvring, not a video: any gear but reverse, at parking speed. In reverse it closes itself, without a word on
 * the screen, for the car's own rear camera. Another tab, Home and Back close it too.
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
    // also when no camera runs any more and only a message is left: nothing of Driftwood's over the car's rear camera
    val reversing = Driving.reversing(Hub.state.collectAsState().value.vehicle)
    LaunchedEffect(reversing) { if (reversing) LiveCamera.leave() }
    val tab by OpenTab.flow.collectAsState()
    val openedOn = remember { tab }
    LaunchedEffect(tab) { if (tab != openedOn) LiveCamera.leave() }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { LiveCamera.leave() }
    val st by LiveCamera.state.collectAsState()
    LiveCameraScreen(st, onView = { LiveCamera.show(context, it) }, onClose = { LiveCamera.leave() }, onTest = { LiveCamera.test(context) })
}

/** Always dark, whatever look Driftwood wears: the picture is what there is to see. */
private object CamColors {
    val Back = Color(0xFF000000)
    val Tile = Color(0xFF1B222B)
    val On = Color(0xFF7FD3C4)
    val OnInk = Color(0xFF04211C)
    val Ink = Color(0xFFF1F5F8)
    val Soft = Color(0xFFB4C0CC)
    val Warn = Color(0xFFFFB347)
}

/** The car's camera picture is 920 x 512 until a picture says otherwise. */
private const val CAR_RATIO = 920f / 512f

@Composable
fun LiveCameraScreen(st: LiveCamera.State, onView: (View) -> Unit, onClose: () -> Unit, onTest: () -> Unit) {
    // the bottom of the Ocean's screen is behind the climate strip's housing: the owner's own lift for the dock keeps clear of it
    val lift = if (LocalInspectionMode.current) 0 else DockLift.flow(LocalContext.current).collectAsState().value
    var ratio by remember { mutableFloatStateOf(CAR_RATIO) }
    if (st.width > 0 && st.height > 0) ratio = st.width.toFloat() / st.height
    val message = when (st.phase) {
        Phase.STARTING -> st.note ?: "Opening the ${st.view?.label?.lowercase()} view…"
        Phase.WAITING -> st.note ?: "Waiting for the picture…"
        Phase.TESTING -> st.note ?: "Testing. This can take half a minute…"
        Phase.LIVE -> null
        Phase.OFF -> st.note ?: st.report ?: "Tap a camera"
    }
    // what a driver has to know about the picture that is on the screen now
    val warning = st.note.takeIf { st.phase == Phase.LIVE }
    Column(Modifier.fillMaxSize().background(CamColors.Back)
        .pointerInput(Unit) { }                                 // takes the touches: nothing under it is tapped
        .safeDrawingPadding().padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = maxOf(24, lift + 12).dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (st.phase == Phase.LIVE && st.view != null && !st.doubt) "${st.view.label} camera" else "Cameras", Modifier.weight(1f),
                fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead, color = CamColors.Ink)
            CamButton("Close", "Close the cameras", lit = false, Modifier.padding(start = 12.dp), onClick = onClose)
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().aspectRatio(ratio), contentAlignment = Alignment.Center) {
                if (!LocalInspectionMode.current) AndroidView(::PictureView, Modifier.fillMaxSize())
                if (message != null) Text(message, Modifier.padding(24.dp), fontFamily = Body, fontWeight = FontWeight.SemiBold,
                    fontSize = NovaType.Body, color = CamColors.Ink, textAlign = TextAlign.Center)
            }
        }
        Text(warning ?: "Look around the car yourself too. Works at parking speed.",
            Modifier.fillMaxWidth().heightIn(min = 40.dp), fontFamily = Body, textAlign = TextAlign.Center,
            fontWeight = if (warning != null) FontWeight.Bold else FontWeight.Normal,
            fontSize = if (warning != null) NovaType.Body else NovaType.Secondary, color = if (warning != null) CamColors.Warn else CamColors.Soft)
        // nothing on the screen: what the car and the bridge answer, step by step (Park only)
        if (st.phase == Phase.OFF || (st.phase == Phase.WAITING && st.note != null))
            CamButton("Camera test", "Test the cameras, in Park", lit = false, Modifier.fillMaxWidth(), onClick = onTest)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (v in View.entries) CamButton(v.label, "${v.label} camera", lit = st.view == v && st.phase != Phase.OFF,
                Modifier.weight(1f), tall = true) { onView(v) }
        }
    }
}

@Composable
private fun CamButton(text: String, spoken: String, lit: Boolean, modifier: Modifier, tall: Boolean = false, onClick: () -> Unit) {
    Box(modifier.height(if (tall) 88.dp else 64.dp).press(onClick = onClick).background(if (lit) CamColors.On else CamColors.Tile, rounded(20.dp))
        .semantics { contentDescription = spoken; selected = lit }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body,
            color = if (lit) CamColors.OnInk else CamColors.Ink, maxLines = 1)
    }
}

/**
 * The picture, drawn from the camera's own thread straight onto a surface: no work for the screen's thread, and the
 * surface has the picture's own size, so the display hardware does the enlarging.
 */
private class PictureView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, LiveCamera.Screen {
    private val lock = Any()
    private var ready = false
    private var sizeW = 0; private var sizeH = 0
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val all = Rect()

    init {
        setZOrderMediaOverlay(true)                             // over the map's own surface, when Navigate is the tab below
        keepScreenOn = true
        holder.addCallback(this)
    }

    override fun surfaceCreated(h: SurfaceHolder) { synchronized(lock) { ready = true }; LiveCamera.screen = this; clear() }
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hh: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) {
        if (LiveCamera.screen === this) LiveCamera.screen = null
        synchronized(lock) { ready = false }                   // waits for a picture being drawn
    }

    override fun draw(picture: Bitmap) {
        if (picture.width != sizeW || picture.height != sizeH) {
            sizeW = picture.width; sizeH = picture.height
            val w = sizeW; val h = sizeH
            post { holder.setFixedSize(w, h) }
        }
        onSurface { c -> all.set(0, 0, c.width, c.height); c.drawBitmap(picture, null, all, paint) }
    }

    override fun clear() = onSurface { it.drawColor(android.graphics.Color.BLACK) }

    private fun onSurface(paintIt: (android.graphics.Canvas) -> Unit) = synchronized(lock) {
        if (!ready) return@synchronized
        val c = runCatching { holder.lockCanvas() }.getOrNull() ?: return@synchronized
        try { paintIt(c) } finally { runCatching { holder.unlockCanvasAndPost(c) } }
    }
}

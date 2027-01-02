package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.CarKeys
import java.util.Date
import kotlin.math.roundToInt

/*
 * Quick settings: the swipe down from the top edge, like Android's own shade (the Ocean's ICC has no SystemUI, so no
 * status bar and no shade). Inside Driftwood a thin band along the top of the screen watches for the swipe
 * ([quickSwipe]); over other apps on the ICC the buttons service's thin strip does (icc/QuickStrip.kt). Both open the
 * same sheet: the clock and the car at the top, big tiles, brightness and media volume, the latest notifications.
 * Comfort controls only: usable while driving, no typing, nothing that plays video. The pure parts are in
 * QuickSettingsLogic.kt.
 */

/** The sheet over this page of Driftwood, for a sign that opens it. */
internal val LocalQuickSheet = staticCompositionLocalOf<QsController?> { null }

/** Whether the sheet is open, or following a finger. One per screen (the app, the drive overlay, the ICC's strip). */
class QsController(private val onClosed: () -> Unit = {}) {
    /** While a finger drags the sheet: how much of it shows, in dp from its top (null: it settles at [open]). */
    var followDp by mutableStateOf<Float?>(null)
        private set
    var open by mutableStateOf(false)
        private set
    /** The sheet's height in dp, once laid out. */
    internal var sheetDp by mutableFloatStateOf(0f)

    /** On screen at all (open, opening, closing or dragged). */
    val visible: Boolean get() = open || followDp != null || shown > 0f
    /** How much shows (0..1), as last drawn. */
    internal var shown = 0f

    fun follow(dp: Float) { followDp = dp.coerceAtLeast(0f) }
    /** The finger let go: settle open or closed. */
    fun release(open: Boolean) { this.open = open; followDp = null }
    fun openNow() = release(true)
    /** Bluetooth's phones in place of the tiles, until the sheet closes. */
    internal var phones by mutableStateOf(false)
    /** Opens with them. */
    internal fun openPhones() { phones = true; openNow() }
    fun close() = release(false)

    /** The close animation ended. */
    internal fun closed() { if (!open && followDp == null) onClosed() }
}

/**
 * The top band of the screen watches for a downward swipe ([QsGesture]) without taking taps from what's under it: it
 * looks at every touch first ([PointerEventPass.Initial]) and only claims one once it is clearly a pull down from the
 * very top. [enabled]: Settings, Quick settings. Where Android has a status bar (AI boxes, phones; Driftwood draws edge
 * to edge) the band starts just under it: touches on the bar itself are the system's.
 */
fun Modifier.quickSwipe(c: QsController, enabled: Boolean): Modifier = if (!enabled) this else composed {
    val topPx = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    pointerInput(c, topPx) { awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (c.visible) return@awaitEachGesture
        val g = QsGesture()
        if (!g.down((down.position.y - topPx) / density, down.uptimeMillis)) return@awaitEachGesture
        while (true) {
            val ev = awaitPointerEvent(PointerEventPass.Initial)
            val ch = ev.changes.firstOrNull { it.id == down.id }
            if (ch == null) { if (g.cancel() == QsGesture.Release.FALL_BACK) c.close(); break }
            if (!ch.pressed) {
                when (g.up(ch.uptimeMillis)) {
                    QsGesture.Release.OPEN -> { ch.consume(); c.release(true) }
                    QsGesture.Release.FALL_BACK -> { ch.consume(); c.release(false) }
                    QsGesture.Release.PASS -> {}
                }
                break
            }
            val d = ch.position - down.position
            when (g.move(d.x / density, d.y / density, ch.uptimeMillis)) {
                QsGesture.Phase.DRAGGING -> { ch.consume(); c.follow(g.pullDp) }
                QsGesture.Phase.PASS -> break
                else -> {}
            }
        }
    } }
}

/** The sheet's widest: tiles four across and the two sliders side by side on the ICC's 1280 dp. */
val QS_MAX_WIDTH = 1120.dp

/**
 * A small faint pill at the top middle, where the pull starts (the ICC has no status bar to hint at it). Inside
 * Driftwood; the strip over other apps draws its own (icc/QuickStrip.kt).
 */
@Composable
fun QsGrabber(modifier: Modifier = Modifier) {
    val p = LocalNovaLook.current.palette
    // Stock: the car's own mark, in its grey
    val stock = Stock.on
    Box(modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = if (stock) 5.5.dp else 6.dp).size(40.dp, if (stock) 5.dp else 4.dp)
        .background(if (stock) Color(0xFF8C8C8C) else p.ink.copy(alpha = .22f), PillShape))
}

/**
 * The sheet's inner scrolling hands what it doesn't use to the sheet: a drag up once the list is at its end pulls the
 * sheet up with the finger, and on release it closes on a quarter of its height or a flick up ([QsGesture.closes]).
 */
private class QsSheetScroll(private val c: QsController, private val density: Float) : NestedScrollConnection {
    /** How far up (px) leftover scrolling has pulled the sheet. */
    private var up = 0f
    private fun follow() = c.follow((c.sheetDp - up / density).coerceAtLeast(0f))

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        // back down first, before the list scrolls
        if (up > 0f && available.y > 0f) { val take = minOf(available.y, up); up -= take; follow(); return Offset(0f, take) }
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y < 0f) { up -= available.y; follow(); return Offset(0f, available.y) }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (up <= 0f) return Velocity.Zero
        val upDp = up / density; up = 0f
        c.release(!QsGesture.closes(upDp, c.sheetDp, -available.y / density / 1000f))
        return available
    }
}

/** Android's "Remove animations" (animator duration scale 0): the sheet then appears and goes without sliding. */
@Composable
private fun reducedMotion(): Boolean {
    val context = LocalContext.current
    if (LocalInspectionMode.current) return true
    return remember {
        runCatching { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
            .getOrDefault(1f) == 0f
    }
}

/**
 * The sheet over the screen, when [c] shows it: a scrim (a tap closes), the sheet sliding down from the top (dragged up,
 * it closes; Back closes it too). [content]: the sheet's inside.
 */
@Composable
fun QuickSheetFrame(c: QsController, content: @Composable () -> Unit) {
    val reduced = reducedMotion()
    val anim = remember { Animatable(if (c.open) 1f else 0f) }
    val following = c.followDp != null
    val f = c.followDp?.let { QsGesture.fraction(it, c.sheetDp.takeIf { h -> h > 0f } ?: 520f) } ?: anim.value
    LaunchedEffect(c.followDp) { c.followDp?.let { anim.snapTo(QsGesture.fraction(it, c.sheetDp.takeIf { h -> h > 0f } ?: 520f)) } }
    LaunchedEffect(c.open, following) {
        if (following) return@LaunchedEffect
        val t = if (c.open) 1f else 0f
        if (reduced) anim.snapTo(t) else anim.animateTo(t, tween(if (c.open) 240 else 180))
        if (!c.open) c.closed()
    }
    c.shown = f
    if (f <= 0f && !c.open && !following) return
    // Keep the task and its dimensions through the entire drag and exit animation.
    val panel = LocalPanelWindow.current
    androidx.compose.runtime.DisposableEffect(panel) {
        panel?.sheetVisible = true
        onDispose { panel?.sheetVisible = false }
    }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler(enabled = c.open || following) { c.close() }
    val density = LocalDensity.current.density
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // the scrim: everything else dims a little; a tap outside the sheet, or a swipe up on it, closes it
        var scrimUp by remember { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .38f * f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { c.close() }
            .pointerInput(c) {
                detectVerticalDragGestures(onDragStart = { scrimUp = 0f },
                    onDragEnd = { if (scrimUp / density > QsGesture.SLOP_DP * 2) c.close() }) { _, dy -> scrimUp -= dy }
            }
            .semantics { contentDescription = "Close quick settings" })
        var dragStart by remember { mutableFloatStateOf(0f) }
        var dragged by remember { mutableFloatStateOf(0f) }
        val tracker = remember { VelocityTracker() }
        val scroll = remember(c, density) { QsSheetScroll(c, density) }
        Box(
            // never taller than the screen, so the handle and the wave stay in sight (the middle scrolls)
            Modifier.align(Alignment.TopCenter).widthIn(max = QS_MAX_WIDTH).fillMaxWidth().heightIn(max = maxHeight - 24.dp)
                .onSizeChanged { c.sheetDp = it.height / density }
                .offset { IntOffset(0, (-(1f - f) * c.sheetDp * density).roundToInt()) }
                .nestedScroll(scroll)
                .pointerInput(c) {
                    detectVerticalDragGestures(
                        onDragStart = { dragStart = c.sheetDp * f; dragged = 0f; tracker.resetTracking() },
                        onDragEnd = {
                            val up = -dragged / density
                            // px/s down -> dp/ms up
                            val speed = -tracker.calculateVelocity().y / density / 1000f
                            c.release(!QsGesture.closes(up, c.sheetDp, speed))
                        },
                        onDragCancel = { c.release(true) },
                    ) { change, dy ->
                        change.consume()
                        dragged += dy
                        // the drag so far rather than the finger's place on the sheet, which moves with it
                        tracker.addPosition(change.uptimeMillis, Offset(0f, dragged))
                        c.follow((dragStart + dragged / density).coerceAtMost(c.sheetDp))
                    }
                },
        ) { content() }
    }
}

/** What the sheet shows, read live ([rememberQuickSnapshot]) or fixed for the screenshot tests. */
data class QsSnapshot(
    val now: Date,
    val outsideC: Double? = null,
    val fahrenheit: Boolean = false,
    val socPct: Double? = null,
    val v12mV: Int? = null,
    val inputs: QsInputs = QsInputs(),
    /** 0..1, or null when it can't be read. */
    val brightness: Float? = null,
    val canBrightness: Boolean = false,
    val volume: Float? = null,
    /** The volume's last step: it is shown as the climate bar shows it, 0 to 40. */
    val volumeMax: Int = org.oceanlive.nova.icc.AmpVolume.MAX,
    /** It is the phone call's. */
    val volumeOfCall: Boolean = false,
    val notes: List<QsNote> = emptyList(),
    /** Known to be driving: notifications show app and title only. */
    val driving: Boolean = false,
    /** The tile waiting for its second tap to turn off ([QsConfirm]). */
    val armed: QsTileId? = null,
    /** Android's automatic brightness is on now: the slider says "Auto" until it moves. */
    val brightnessAuto: Boolean = false,
    /** The sheet turned automatic brightness off: the slider offers "Auto" to give it back. */
    val canAutoBrightness: Boolean = false,
    /** Driftwood's own "Automatic brightness" (icc/ScreenLight.kt) is on or off; null: not for this car. */
    val autoLight: Boolean? = null,
)

/** What the sheet's controls do. */
class QsActions(
    val tile: (QsTileId) -> Unit = {},
    val longTile: (QsTileId) -> Unit = {},
    val brightness: (Float) -> Unit = {},
    val volume: (Float) -> Unit = {},
    val openNote: (String) -> Unit = {},
    val dismissNote: (String) -> Unit = {},
    /** Android's automatic brightness back on. */
    val brightnessAuto: () -> Unit = {},
    /** "Automatic brightness" on or off. */
    val autoLight: (Boolean) -> Unit = {},
)

/** The sheet's colours: Shell by day, the deep sea at night (Driftwood); every other look its own ground and cards. */
private class QsColours(val ground: Color, val card: Color, val on: Color, val onText: Color, val ink: Color, val muted: Color, val edge: Color,
                        val wave: List<Color>)

@Composable
private fun qsColours(): QsColours {
    val p = LocalNovaLook.current.palette
    val night = !p.light
    return QsColours(
        ground = p.deep.copy(alpha = 1f), card = p.glass.over(p.deep), on = p.primary, onText = p.onPrimary,
        ink = p.ink, muted = p.muted, edge = p.edge,
        // no wave on Stock: the car's own launcher has none
        wave = if (LocalNovaLook.current.stock) emptyList() else if (night) listOf(Color(0xFF145068), Color(0xFF0F4257)) else listOf(SEA_FOAM.copy(alpha = .55f), LAGOON.copy(alpha = .35f)),
    )
}

/**
 * The sheet itself: the clock, date, outside temperature, battery and 12 V at the top; the tiles; brightness and media
 * volume; the latest notifications; a small wave along its rounded bottom edge. [detail]: Bluetooth's phones in place of
 * the tiles (a long press on its tile). [hint]: a short line under it all ("Opens in Park").
 */
@Composable
fun QuickSheet(s: QsSnapshot, act: QsActions, modifier: Modifier = Modifier, detail: (@Composable () -> Unit)? = null, hint: String? = null) {
    val col = qsColours()
    val look = LocalNovaLook.current
    val corner = look.corner(30.dp)
    val shape: Shape = androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = corner, bottomEnd = corner)
    // where Android has a status bar (not the ICC), the clock starts under it
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape).background(col.ground)
        .drawBehind {
            // the wave edge: two soft bands along the bottom, under the handle
            val h = size.height; val w = size.width; val band = 22.dp.toPx()
            for ((i, c) in col.wave.withIndex()) {
                val y = h - band + i * 8.dp.toPx()
                val p = smoothWave(0f, w, y, 4.dp.toPx(), w / 160.dp.toPx(), .3f * i)
                p.lineTo(w * 2, h); p.lineTo(-w, h); p.close()
                drawPath(p, c)
            }
        }
        .semantics { contentDescription = "Quick settings" }) {
        // the room tiles and sliders really get: the sheet less its side padding
        val room = maxWidth.value - 56f
        val cols = QsTiles.columns(room)
        val side = QsTiles.slidersSideBySide(room)
        val tiles = QsTiles.build(s.inputs, s.armed)
        val sliders = listOfNotNull(s.brightness, s.volume).size
        // as many notifications as fit under the rest (the middle scrolls; fewer on short screens)
        val notesMax = if (maxHeight == Dp.Infinity) QsNotes.MAX else {
            val rows = (tiles.size + cols - 1) / cols
            val slidersDp = when { sliders == 0 -> 0f; side || sliders == 1 -> 92f; else -> 184f }
            val used = 20f + statusTop.value + 76f + 16f + rows * 100f + slidersDp + 16f + 34f + 34f
            QsNotes.fit(maxHeight.value - used)
        }
        Column(Modifier.fillMaxWidth().padding(top = 20.dp + statusTop, bottom = 34.dp)) {
            // the clock and the car stay put; the middle scrolls when the screen is short
            QsHeader(s, col, Modifier.padding(horizontal = 28.dp))
            Spacer(Modifier.height(16.dp))
            val scroll = rememberScrollState()
            Box(Modifier.weight(1f, fill = false)) {
            Column(Modifier.verticalScroll(scroll).padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (detail != null) detail() else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for (row in tiles.chunked(cols)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (t in row) QsTileView(t, s.inputs.look, col, Modifier.weight(1f), act)
                            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    @Composable fun brightness(m: Modifier) = s.brightness?.let { b ->
                        QsSlider(NovaIcon.SUN, "Brightness", b, s.canBrightness, act.brightness, col, m,
                            hint = if (s.canBrightness) null else if (s.autoLight != null) "Open Automatic brightness in Settings."
                                else "Driftwood can't change brightness on this screen yet.",
                            valueText = if (s.brightnessAuto && s.autoLight == null) "Auto" else null,
                            extra = if (s.autoLight != null && s.canBrightness) ({ QsSmallButton("Auto", col, on = s.autoLight, spoken = "Automatic brightness") { act.autoLight(!s.autoLight) } })
                                else if (s.canAutoBrightness && s.canBrightness) ({ QsSmallButton("Auto", col, onClick = act.brightnessAuto) }) else null)
                    }
                    @Composable fun volume(m: Modifier) = s.volume?.let { v -> QsSlider(NovaIcon.VOLUME, if (s.volumeOfCall) "Call volume" else "Media volume", v, true, act.volume, col, m, steps = s.volumeMax) }
                    if (side && sliders == 2) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        brightness(Modifier.weight(1f)); volume(Modifier.weight(1f))
                    } else { brightness(Modifier.fillMaxWidth()); volume(Modifier.fillMaxWidth()) }
                    val notes = QsNotes.visible(s.notes, notesMax)
                    if (notes.isNotEmpty()) {
                        Text("Notifications", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Label, color = col.muted,
                            modifier = Modifier.semantics { heading() })
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (n in notes) androidx.compose.runtime.key(n.key) { QsNoteView(n, s, col, act) }
                        }
                    }
                }
            }
            // more below: the bottom of the scrolling part fades into the sheet
            if (scroll.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(28.dp)
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(col.ground.copy(alpha = 0f), col.ground))))
            }
            if (hint != null) Text(hint, fontFamily = Body, fontSize = NovaType.Secondary, color = col.ink,
                modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 12.dp))
        }
        // the handle: drag the sheet up to close it
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).size(64.dp, 6.dp).background(col.ink.copy(alpha = .35f), PillShape))
    }
}

@Composable
private fun QsHeader(s: QsSnapshot, col: QsColours, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f)) {
            Text(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(s.now), fontFamily = Display, fontWeight = FontWeight.Bold,
                fontSize = 40.sp, lineHeight = 44.sp, color = col.ink, maxLines = 1)
            Text(java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.getDefault()).format(s.now), fontFamily = Body, fontSize = NovaType.Body,
                color = col.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        s.outsideC?.let { c ->
            QsChip(if (s.fahrenheit) "${(c * 9 / 5 + 32).roundToInt()}°F" else "${c.roundToInt()}°C", "outside", col)
        }
        s.socPct?.let { QsChip("${it.roundToInt()} %", "charge", col) }
        QsChip(volts(s.v12mV), "12 V battery", col)
    }
}

@Composable
private fun QsChip(value: String, label: String, col: QsColours) {
    Column(Modifier.background(col.card, rounded(18.dp)).padding(horizontal = 16.dp, vertical = 8.dp)
        .semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Lead, color = col.ink, maxLines = 1)
        Text(label, fontFamily = Body, fontSize = NovaType.Label, color = col.muted, maxLines = 1)
    }
}

/** Each tile's icon; "Appearance" shows its mode (sun, moon, or half shaded for Auto), never the brightness sun alone. */
private fun iconOf(id: QsTileId, look: QsLook): NovaIcon = when (id) {
    QsTileId.WIFI -> NovaIcon.WIFI
    QsTileId.BLUETOOTH -> NovaIcon.BLUETOOTH
    QsTileId.DND -> NovaIcon.MOON
    QsTileId.LOOK -> when (look) { QsLook.DAY -> NovaIcon.SUN; QsLook.NIGHT -> NovaIcon.MOON; QsLook.AUTO -> NovaIcon.DAY_NIGHT }
    QsTileId.CAR_DATA -> NovaIcon.PULSE
    QsTileId.DRIVER_DISPLAY -> NovaIcon.SCREEN
    QsTileId.CLIMATE_BAR -> NovaIcon.CLIMATE
    QsTileId.SETTINGS -> NovaIcon.TUNE
    QsTileId.HOME -> NovaIcon.HOME
    QsTileId.SEND_TO_CAR -> NovaIcon.APPS
    QsTileId.STOP_CHARGING -> NovaIcon.PLUG
    QsTileId.RESTART_SCREEN -> NovaIcon.RESTART
    QsTileId.POWER_OFF_SCREEN -> NovaIcon.POWER
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QsTileView(t: QsTile, look: QsLook, col: QsColours, modifier: Modifier, act: QsActions) {
    val lit = t.on == true
    val fg = if (lit) col.onText else col.ink
    val shape = rounded(LocalNovaLook.current.corner(24.dp))
    Row(
        modifier.heightIn(min = 88.dp).clip(shape).background(if (lit) col.on else col.card, shape)
            .then(if (!lit) Modifier.edge(1.dp, col.edge, shape) else Modifier)
            .combinedClickable(onLongClick = if (t.more) ({ act.longTile(t.id) }) else null, onClick = { act.tile(t.id) })
            .semantics(mergeDescendants = true) {
                contentDescription = t.spoken
                role = if (t.on != null) Role.Switch else Role.Button
                if (t.on != null) stateDescription = if (lit) "On" else "Off"
            }
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(44.dp).background(if (lit) col.onText.copy(alpha = .16f) else col.ink.copy(alpha = .07f), PillShape), contentAlignment = Alignment.Center) {
            Icon(iconOf(t.id, look), fg, 26.dp)
        }
        Column(Modifier.weight(1f)) {
            // two lines rather than an ellipsis if a long name or state ever meets a narrow tile
            // Stock's running words are larger than a tile's name has room for
            Text(t.label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = if (Stock.on) StockType.Small else NovaType.Body, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(t.state, fontFamily = Body, fontSize = NovaType.Secondary, color = if (lit) fg else col.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A slider card in Driftwood's shapes: a round thumb you can see and aim at from the driver's seat, a thick rounded
 * track with no stop dot. Disabled, the whole card dims and says "Locked" rather than a value.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QsSlider(icon: NovaIcon, label: String, value: Float, enabled: Boolean, onChange: (Float) -> Unit, col: QsColours, modifier: Modifier,
                     hint: String? = null, valueText: String? = null, steps: Int? = null, extra: (@Composable () -> Unit)? = null) {
    // follows the finger: a reading that comes in during a drag doesn't move it, and once let go it stays where it was
    // left until the setting reads back the same (or it didn't take)
    var local by remember { mutableStateOf<Float?>(null) }
    var held by remember { mutableStateOf(false) }
    val now by androidx.compose.runtime.rememberUpdatedState(value)
    LaunchedEffect(held, local) {
        if (held || local == null) return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(2_500) {
            androidx.compose.runtime.snapshotFlow { now }.first { r -> local?.let { kotlin.math.abs(it - r) < .02f } ?: true }
        }
        local = null
    }
    val v = local ?: value
    Column(modifier.background(col.card, rounded(LocalNovaLook.current.corner(24.dp))).padding(horizontal = 18.dp, vertical = 10.dp)) {
        Row(Modifier.alpha(if (enabled) 1f else .6f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, if (enabled) col.ink else col.muted, 26.dp)
            Text(label, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = if (enabled) col.ink else col.muted,
                modifier = Modifier.widthIn(max = 150.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Slider(v, onValueChange = { f ->
                held = true
                // in steps: it stands where the level is, and only another level is sent
                val at = if (steps == null) f else QsTiles.level(QsTiles.toStep(f, steps), steps)
                if (at != local || steps == null) { local = at; onChange(at) }
            }, onValueChangeFinished = { held = false }, enabled = enabled, modifier = Modifier.weight(1f).height(56.dp),
                thumb = { Box(Modifier.size(30.dp).background(if (enabled) col.on else col.muted, CircleShape)) },
                track = { st -> QsTrack(st.value.coerceIn(0f, 1f), enabled, col) })
            Text(when { !enabled -> "Locked"; valueText != null && local == null -> valueText; steps != null -> "${QsTiles.toLevel(v, steps)}"; else -> QsTiles.percent(v) },
                fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary, color = col.muted,
                modifier = Modifier.width(64.dp), maxLines = 1)
            extra?.invoke()
        }
        if (hint != null) Text(hint, fontFamily = Body, fontSize = NovaType.Secondary, color = col.ink, modifier = Modifier.padding(bottom = 4.dp))
    }
}

/** The slider's track: 10 dp, round ends, the part up to the thumb in the sheet's "on" colour. */
@Composable
private fun QsTrack(fraction: Float, enabled: Boolean, col: QsColours) {
    Box(Modifier.fillMaxWidth().height(10.dp).clip(PillShape).background(col.ink.copy(alpha = if (enabled) .14f else .1f))) {
        Box(Modifier.fillMaxWidth(fraction).height(10.dp).background(if (enabled) col.on else col.muted.copy(alpha = .5f), PillShape))
    }
}

/** A small round button inside a card ("Auto" by the brightness slider), still 48 dp tall. [on]: it is a switch, lit while on. */
@Composable
private fun QsSmallButton(text: String, col: QsColours, on: Boolean? = null, spoken: String = text, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clip(PillShape).background(if (on == true) col.on else col.ink.copy(alpha = .08f)).clickable(onClick = onClick)
        .semantics { if (on != null) { role = Role.Switch; contentDescription = spoken; stateDescription = if (on) "On" else "Off" } else role = Role.Button }
        .padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(text, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Secondary, color = if (on == true) col.onText else col.ink, maxLines = 1)
    }
}

/** One notification: a tap opens it, a swipe either way dismisses it. */
@Composable
private fun QsNoteView(n: QsNote, s: QsSnapshot, col: QsColours, act: QsActions) {
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    val drag = rememberDraggableState { d -> scope.launch { x.snapTo(x.value + d) } }
    val line = QsNotes.line(n, s.driving)
    Row(
        Modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .offset { IntOffset(x.value.roundToInt(), 0) }
            .background(col.card.copy(alpha = (1f - kotlin.math.abs(x.value) / width).coerceIn(.2f, 1f)), rounded(20.dp))
            .draggable(drag, Orientation.Horizontal, onDragStopped = {
                if (kotlin.math.abs(x.value) > width * .35f) {
                    x.animateTo(if (x.value > 0) width else -width, tween(120)); act.dismissNote(n.key)
                } else x.animateTo(0f, tween(160))
            })
            .clickable { act.openNote(n.key) }
            .semantics(mergeDescendants = true) { contentDescription = "${n.app}: ${n.title}. Swipe to dismiss" }
            .heightIn(min = 64.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text("${n.app} · ${QsNotes.age(n.postedAt, s.now.time)}", fontFamily = Body, fontSize = NovaType.Label, color = col.muted, maxLines = 1)
            androidx.compose.material3.Text(n.title.ifBlank { n.text }, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = col.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null && n.title.isNotBlank()) androidx.compose.material3.Text(line, fontFamily = Body, fontSize = NovaType.Secondary, color = col.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The sheet's contents, read live while it shows: system switches every second, the car as it changes. */
@Composable
fun rememberQuickSnapshot(): QsSnapshot {
    val context = LocalContext.current
    val fixed = LocalNow.current
    val signals = rememberCarSignals()      // with the car's live battery %, range and outside temperature (LiveCar.kt)
    val state by Hub.state.collectAsState()
    // the clock's own tick, each minute: nothing else here has to change for the time to go on
    val clock by androidx.compose.runtime.produceState(Date()) {
        while (true) { value = Date(); delay(60_050 - System.currentTimeMillis() % 60_000) }
    }
    val notes by QuickNotes.notes.collectAsState()
    val source by org.oceanlive.nova.CarSource.current.collectAsState()
    val look by org.oceanlive.nova.nav.map.MapTheme.mode.collectAsState()
    val f = cabinFahrenheit()
    var sys by remember { mutableStateOf<Sys?>(null) }
    // the climate display's bar (icc/ClimateBar.kt): the choice and Fisker's launcher as last read, safe start
    val barChoice by org.oceanlive.nova.icc.ClimateOverlay.choice(context).collectAsState()
    val fiskerLauncher by org.oceanlive.nova.icc.ClimateOverlay.launcher.collectAsState()
    val safeStart by org.oceanlive.nova.SafeStart.pausedFlow.collectAsState()
    val autoLight by org.oceanlive.nova.icc.ScreenLightRunner.shown.collectAsState()
    // the car's charging, for the "Stop charging" tile (ICC only; icc/ChargeStartStop.kt)
    val iccHere = remember { runCatching { org.oceanlive.nova.Platform.isIcc(context) }.getOrDefault(false) }
    val charge = rememberChargeStartStop(pause = !iccHere)
    LaunchedEffect(Unit) {
        org.oceanlive.nova.nav.map.MapTheme.load(context)
        org.oceanlive.nova.media.BtDevices.start(context)
    }
    WhileShown { while (true) { sys = withContext(Dispatchers.IO) { Sys.read(context) }; delay(1000) } }
    val sy = sys
    val hardware = LocalHardware.current
    return QsSnapshot(
        now = fixed ?: clock,
        outsideC = signals[CarKeys.OUTSIDE_C], fahrenheit = f, socPct = signals[CarKeys.SOC], v12mV = state.status?.v12mV,
        inputs = QsInputs(
            wifiOn = sy?.wifiOn, hotspot = sy?.hotspot == true, wifiNetwork = sy?.wifiNet, throughCar = sy?.throughCar == true, bluetoothOn = sy?.btOn, bluetoothDevice = QuickControls.bluetoothDevice(),
            dndOn = sy?.dnd, look = QuickControls.lookOf(look),
            carData = if (hardware && source == org.oceanlive.nova.Source.NOVA) null else when (source) {
                org.oceanlive.nova.Source.HEAD_UNIT -> "Car's own"; org.oceanlive.nova.Source.OBD -> "OBD"
                org.oceanlive.nova.Source.HEAD_UNIT_OBD -> "Both"; org.oceanlive.nova.Source.DEMO -> "Demo car"
                org.oceanlive.nova.Source.NOVA -> "Driftwood hardware"
            },
            driverDisplay = sy?.driverDisplay,
            sendToCar = true,
            stopCharging = charge?.takeIf { it.stopTile }?.let { org.oceanlive.nova.icc.ChargeStartStop.stateText(it.state) },
            restartScreen = org.oceanlive.nova.icc.ScreenPower.Action.RESTART.idle.takeIf { sy?.restart == true },
            powerOffScreen = org.oceanlive.nova.icc.ScreenPower.Action.POWER_OFF.idle.takeIf { sy?.powerOff == true },
            // only where there is a climate display (the ICC's display 1)
            climateBar = if (sy?.climateDisplay != true) null
                else org.oceanlive.nova.icc.ClimateBar.decide(org.oceanlive.nova.icc.ClimateBar.effective(
                    barChoice.takeIf { context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).contains(org.oceanlive.nova.icc.ClimateBar.PREF) },
                    fiskerLauncher, org.oceanlive.nova.icc.VhalBridge.availableCached()), fiskerLauncher, sy.climateStrip, safeStart),
        ),
        brightness = sy?.brightness, canBrightness = sy?.canBrightness == true, volume = sy?.volume, volumeMax = sy?.volumeMax ?: org.oceanlive.nova.icc.AmpVolume.MAX, volumeOfCall = sy?.volumeOfCall == true,
        brightnessAuto = sy?.brightnessAuto == true, canAutoBrightness = sy?.canAutoBrightness == true,
        autoLight = autoLight.on.takeIf { autoLight.here && (autoLight.seen || !autoLight.allowed) },
        notes = notes.takeIf { QuickNotes.enabled }.orEmpty(),
        driving = org.oceanlive.nova.car.Driving.knownDriving(state.vehicle),
    )
}

/** The system's side, read off the main thread. */
private data class Sys(val wifiOn: Boolean?, val wifiNet: String?, val throughCar: Boolean, val btOn: Boolean?, val dnd: Boolean?, val brightness: Float?,
                       val canBrightness: Boolean, val volume: Float?, val driverDisplay: Boolean?,
                       val brightnessAuto: Boolean = false, val canAutoBrightness: Boolean = false,
                       val climateDisplay: Boolean = false, val climateStrip: Boolean = false, val hotspot: Boolean = false,
                       val restart: Boolean = false, val powerOff: Boolean = false, val volumeMax: Int = org.oceanlive.nova.icc.AmpVolume.MAX, val volumeOfCall: Boolean = false) {
    companion object {
        fun read(c: android.content.Context): Sys {
            val icc = runCatching { org.oceanlive.nova.Platform.isIcc(c) }.getOrDefault(false)
            val call = org.oceanlive.nova.icc.AmpVolume.inCall(c)      // once, for the level, its range and its name
            return Sys(
                QuickControls.wifiOn(c), QuickControls.wifiNetwork(c), QuickControls.throughCar(c), QuickControls.bluetoothOn(), QuickControls.dndOn(c),
                QuickControls.brightness(c), QuickControls.canSetBrightness(c), QuickControls.volume(c, call), QuickControls.driverDisplay(c),
                QuickControls.brightnessAuto(c) == true, QuickControls.canRestoreAutoBrightness(c),
                climateDisplay = icc && org.oceanlive.nova.icc.ClimateOverlay.hasDisplay(c),
                climateStrip = icc && org.oceanlive.nova.icc.ClimateOverlay.enabled(c),
                hotspot = org.oceanlive.nova.icc.Wifi.hotspotOn(c),
                restart = org.oceanlive.nova.icc.ScreenPower.offeredNow(org.oceanlive.nova.icc.ScreenPower.Action.RESTART, icc),
                powerOff = org.oceanlive.nova.icc.ScreenPower.offeredNow(org.oceanlive.nova.icc.ScreenPower.Action.POWER_OFF, icc),
                volumeMax = QuickControls.volumeMax(c, call), volumeOfCall = call,
            )
        }
    }
}

/**
 * The live sheet: [c] opens and closes it, [openTab] opens a page of Driftwood (and closes the sheet). Used inside the
 * app and over other apps (icc/QuickStrip.kt) alike.
 */
@Composable
fun QuickSettingsLive(c: QsController, openTab: (Tab) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // the climate bar's two choices (a long press on its tile, or a tap while Fisker's bar isn't available)
    var barDetail by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    // Wi-Fi and Bluetooth off, and restarting the screen, take a second tap (QsConfirm)
    val confirm = remember { QsConfirm() }
    var armed by remember { mutableStateOf<QsTileId?>(null) }
    // a "Stop charging" press is being sent and checked (one at a time)
    var stopping by remember { mutableStateOf(false) }
    // its progress and result, kept apart from [hint]: other hints pass after 4 s, but this stays up for the whole
    // press (up to ~17 s) and its result for OUTCOME_SHOW_MS
    var chargeNote by remember { mutableStateOf<String?>(null) }
    // "Restart screen" (or "Power off screen") is on its way, and how it went when the screen stayed on; like a charge press
    var powering by remember { mutableStateOf<org.oceanlive.nova.icc.ScreenPower.Action?>(null) }
    var powerNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(c.open) {
        if (!c.open) { c.phones = false; barDetail = false; hint = null; confirm.reset(); armed = null; if (!stopping) chargeNote = null; if (powering == null) powerNote = null }
        // Fisker's launcher read afresh each time the sheet opens (off the main thread; it can change in Settings, or
        // an early read at boot may have failed), so the "Climate bar" tile never goes by a stale state
        else if (org.oceanlive.nova.Platform.isIcc(context)) org.oceanlive.nova.icc.ClimateOverlay.refreshLauncher(context)
    }
    LaunchedEffect(hint) { if (hint != null) { delay(QsConfirm.WINDOW_MS); hint = null } }
    LaunchedEffect(chargeNote, stopping) {
        if (chargeNote != null && !stopping) { delay(org.oceanlive.nova.icc.ChargeStartStop.OUTCOME_SHOW_MS); chargeNote = null }
    }
    LaunchedEffect(powerNote, powering) {
        if (powerNote != null && powering == null) { delay(org.oceanlive.nova.icc.ChargeStartStop.OUTCOME_SHOW_MS); powerNote = null }
    }
    LaunchedEffect(armed) {
        if (armed != null) { delay(QsConfirm.WINDOW_MS + 50); if (confirm.expire(android.os.SystemClock.uptimeMillis())) armed = null }
    }
    QuickSheetFrame(c) {
        val s = rememberQuickSnapshot().let { q ->
            // while a press runs, the tile itself says so (it stays tappable, but a tap is ignored)
            if (stopping && q.inputs.stopCharging != null)
                q.copy(armed = armed, inputs = q.inputs.copy(stopCharging = org.oceanlive.nova.icc.ChargeStartStop.STOPPING_TILE))
            else q.copy(armed = armed)
        }.let { q ->
            when (val a = powering) {
                null -> q
                org.oceanlive.nova.icc.ScreenPower.Action.RESTART -> q.copy(inputs = q.inputs.copy(restartScreen = q.inputs.restartScreen?.let { a.working }))
                org.oceanlive.nova.icc.ScreenPower.Action.POWER_OFF -> q.copy(inputs = q.inputs.copy(powerOffScreen = q.inputs.powerOffScreen?.let { a.working }))
            }
        }
        val icc = org.oceanlive.nova.Platform.isIcc(context)
        fun go(tab: Tab, focus: String? = null) {
            if (focus != null) SettingsFocus.request(focus)
            c.close(); openTab(tab)
        }
        val act = QsActions(
            tile = tile@{ id ->
                // the screen is on its way down: the tile says so, and a tap on it does nothing
                if (powering != null && id in QsConfirm.ALWAYS) return@tile
                // turning Wi-Fi or Bluetooth off asks for a second tap: calls, phone audio and the hotspot's internet ride on them;
                // so does turning Wi-Fi on while the car's hotspot is, which ends that
                val on = when (id) { QsTileId.WIFI -> s.inputs.wifiOn; QsTileId.BLUETOOTH -> s.inputs.bluetoothOn; else -> null } == true
                val go = confirm.tap(id, on, android.os.SystemClock.uptimeMillis(), cuts = id == QsTileId.WIFI && s.inputs.hotspot)
                armed = confirm.armed
                if (go == QsConfirm.Do.ASK) hint = QsConfirm.hint(id, on)
                else if (id in QsConfirm.GUARDED && hint != null) hint = null
                if (go == QsConfirm.Do.SWITCH) when (id) {
                    QsTileId.WIFI -> s.inputs.wifiOn?.let { on -> scope.launch(Dispatchers.IO) { QuickControls.setWifi(context, !on) } }
                    QsTileId.BLUETOOTH -> s.inputs.bluetoothOn?.let { on -> if (!QuickControls.setBluetooth(!on)) hint = "Bluetooth didn't switch. Try the car's own settings." }
                    // one tap swaps the bars; otherwise it says why (icc/ClimateBar.kt)
                    QsTileId.CLIMATE_BAR -> s.inputs.climateBar?.let { d ->
                        when (org.oceanlive.nova.icc.ClimateBar.tap(d)) {
                            org.oceanlive.nova.icc.ClimateBar.Tap.SWAP -> QsTileActions.run(context, id, s.inputs) { t, focus -> go(t, focus) }
                            org.oceanlive.nova.icc.ClimateBar.Tap.OPEN_SETTINGS -> go(Tab.SETTINGS, org.oceanlive.nova.icc.ClimateBar.SETTINGS_GROUP)
                            org.oceanlive.nova.icc.ClimateBar.Tap.SHOW_CHOICES -> barDetail = true
                            org.oceanlive.nova.icc.ClimateBar.Tap.PAUSED -> hint = org.oceanlive.nova.icc.ClimateBar.SAFE_START_NOTE
                        }
                    }
                    // its own screen: the sheet closes first
                    QsTileId.SEND_TO_CAR -> { c.close(); SendToCarActivity.open(context) }
                    // sent once (no confirmation: stopping is the safe way), then the car is watched for up to 15 s
                    QsTileId.STOP_CHARGING -> if (!stopping) {
                        stopping = true
                        chargeNote = org.oceanlive.nova.icc.ChargeStartStop.STOPPING_NOTE
                        scope.launch {
                            val a = org.oceanlive.nova.icc.ChargeStartStop.Action.STOP
                            try {
                                val o = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.ChargeStartStopRunner.engine.press(a) }
                                chargeNote = org.oceanlive.nova.icc.ChargeStartStop.outcomeText(a, o)
                            } finally { stopping = false }
                        }
                    }
                    // sent once; the gear is asked again right before (icc/ScreenPower.kt)
                    QsTileId.RESTART_SCREEN, QsTileId.POWER_OFF_SCREEN -> if (powering == null) {
                        val a = if (id == QsTileId.RESTART_SCREEN) org.oceanlive.nova.icc.ScreenPower.Action.RESTART else org.oceanlive.nova.icc.ScreenPower.Action.POWER_OFF
                        powering = a
                        powerNote = a.working
                        scope.launch {
                            try { powerNote = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.ScreenPower.send(a) } } finally { powering = null }
                        }
                    }
                    // the rest are shared with the dock strip's shortcuts (ui/DockStrip.kt)
                    else -> QsTileActions.run(context, id, s.inputs) { t, focus -> go(t, focus) }
                }
            },
            longTile = { id ->
                when (id) {
                    // Wi-Fi's networks need a password typed: in Driftwood's Settings, not in this sheet
                    QsTileId.WIFI -> if (icc) go(Tab.SETTINGS, "Wi-Fi") else runCatching {
                        c.close()
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    QsTileId.BLUETOOTH -> c.phones = true
                    QsTileId.CLIMATE_BAR -> barDetail = true
                    else -> {}
                }
            },
            brightness = { f -> QuickControls.slideBrightness(context, f) { main.post { hint = "Driftwood can't change brightness on this screen yet." } } },
            brightnessAuto = { scope.launch(Dispatchers.IO) { QuickControls.restoreAutoBrightness(context) } },
            autoLight = { on -> scope.launch(Dispatchers.IO) { org.oceanlive.nova.icc.ScreenLightRunner.setOn(context, on) } },
            volume = { f -> QuickControls.slideVolume(context, f, ofCall = s.volumeOfCall) },
            openNote = { key ->
                val pkg = QuickNotes.packageOf(key)
                // a video app's or a game's notification opens that app: the same rule as its icon (car/Driving.kt)
                if (pkg != null && !org.oceanlive.nova.car.Driving.mayOpen(pkg, Hub.state.value.vehicle)) hint = "${org.oceanlive.nova.car.Driving.PARK_ONLY}."
                else { if (QuickNotes.open(key)) c.close() else hint = "This notification has nothing to open." }
            },
            dismissNote = { key -> QuickNotes.dismiss(key) },
        )
        val bar = s.inputs.climateBar
        QuickSheet(s, act, detail = when {
            c.phones -> ({
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChoiceChip("‹  Back to quick settings", on = false) { c.phones = false }
                    BluetoothPanel(Modifier.fillMaxWidth())
                }
            })
            barDetail && bar != null -> ({
                ClimateBarChoices(bar, onBack = { barDetail = false }) { ch ->
                    org.oceanlive.nova.icc.ClimateOverlay.setChoice(context, ch)
                }
            })
            else -> null
        }, hint = hint ?: powerNote ?: chargeNote)
    }
}

/**
 * The climate bar's two choices, each a big row: Driftwood's own bar and Fisker's. Fisker's is dimmed and can't be
 * picked while its launcher is hidden or not there, with [ClimateBar.FISKER_UNAVAILABLE] under it; in a safe start or
 * with Driftwood's strip off neither can be picked (icc/ClimateBar.kt).
 */
@Composable
private fun ClimateBarChoices(d: org.oceanlive.nova.icc.ClimateBar.Decision, onBack: () -> Unit,
                              onPick: (org.oceanlive.nova.icc.ClimateBar.Choice) -> Unit) {
    val col = qsColours()
    val shape = rounded(LocalNovaLook.current.corner(24.dp))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceChip("‹  Back to quick settings", on = false, onClick = onBack)
        Text("Climate bar", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = col.ink,
            modifier = Modifier.semantics { heading() })
        for (ch in org.oceanlive.nova.icc.ClimateBar.Choice.entries) {
            val fisker = ch == org.oceanlive.nova.icc.ClimateBar.Choice.FISKER
            val enabled = d.canChange && (!fisker || d.fiskerSelectable)
            val lit = when (d.shown) {
                org.oceanlive.nova.icc.ClimateBar.Shown.FISKER -> fisker
                org.oceanlive.nova.icc.ClimateBar.Shown.DRIFTWOOD -> !fisker
                org.oceanlive.nova.icc.ClimateBar.Shown.OFF -> false
            }
            val sub = when {
                fisker && d.note != null -> d.note
                fisker -> "Fisker's own climate strip"
                else -> "Driftwood's own strip on the climate display"
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).clip(shape).background(if (lit) col.on else col.card, shape)
                .then(if (!lit) Modifier.edge(1.dp, col.edge, shape) else Modifier)
                .alpha(if (enabled || lit) 1f else .5f)
                .then(if (enabled) Modifier.clickable { onPick(ch) } else Modifier)
                .semantics(mergeDescendants = true) {
                    contentDescription = "${ch.label} climate bar, $sub"
                    role = Role.RadioButton
                    stateDescription = if (lit) "Selected" else if (enabled) "Not selected" else "Unavailable"
                }
                .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val fg = if (lit) col.onText else col.ink
                Column(Modifier.weight(1f)) {
                    Text("${ch.label} bar", fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = NovaType.Body, color = fg, maxLines = 1)
                    Text(sub, fontFamily = Body, fontSize = NovaType.Secondary, color = if (lit) fg else col.muted, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
        when {
            d.shown == org.oceanlive.nova.icc.ClimateBar.Shown.OFF -> Text("Driftwood's climate strip is off (Settings, " +
                "${org.oceanlive.nova.icc.ClimateBar.SETTINGS_GROUP}).", fontFamily = Body, fontSize = NovaType.Secondary, color = col.ink)
            d.safeStart -> Text(org.oceanlive.nova.icc.ClimateBar.SAFE_START_NOTE + ".", fontFamily = Body, fontSize = NovaType.Secondary, color = col.ink)
        }
    }
}

/**
 * What a tile does, for the tiles that switch or open something at once: shared by the sheet and the dock strip's
 * shortcuts (ui/DockStrip.kt), so both do exactly the same. Wi-Fi and Bluetooth stay in the sheet (turning them off
 * takes a second tap there, [QsConfirm]). [i]: the current states; [go] opens a page of Driftwood (with a Settings
 * group to show). False when the tile can't act now (Do not disturb without access, no driver display).
 */
object QsTileActions {
    fun run(context: android.content.Context, id: QsTileId, i: QsInputs, go: (Tab, String?) -> Unit): Boolean = when (id) {
        QsTileId.DND -> i.dndOn?.let { QuickControls.setDnd(context, !it); true } ?: false
        QsTileId.LOOK -> { QuickControls.setLook(context, i.look.next()); true }
        QsTileId.DRIVER_DISPLAY -> i.driverDisplay?.let { QuickControls.setDriverDisplay(context, !it); true } ?: false
        // swaps Driftwood's climate bar and Fisker's when both can show (icc/ClimateBar.kt); false otherwise
        QsTileId.CLIMATE_BAR -> i.climateBar?.takeIf { org.oceanlive.nova.icc.ClimateBar.tap(it) == org.oceanlive.nova.icc.ClimateBar.Tap.SWAP }
            ?.let { org.oceanlive.nova.icc.ClimateOverlay.setChoice(context, org.oceanlive.nova.icc.ClimateBar.swapped(it)); true } ?: false
        QsTileId.CAR_DATA -> { go(Tab.SETTINGS, "Car data"); true }
        QsTileId.SETTINGS -> { go(Tab.SETTINGS, null); true }
        QsTileId.HOME -> { go(Tab.HOME, null); true }
        QsTileId.SEND_TO_CAR -> { SendToCarActivity.open(context); true }
        // pressed in the sheet itself (it watches the car for up to 15 s and says how it went)
        QsTileId.WIFI, QsTileId.BLUETOOTH, QsTileId.STOP_CHARGING, QsTileId.RESTART_SCREEN, QsTileId.POWER_OFF_SCREEN -> false
    }
}

/**
 * Inside Driftwood (the app and the drive overlay): the swipe-down band over [content] and the sheet above it. Off when
 * Settings, Quick settings, "Swipe down for quick settings" is off.
 */
@Composable
fun QuickSettingsHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val swipe by QuickSettingsPrefs.swipe(context).collectAsState()
    val openTab = LocalOpenTab.current
    val c = remember { QsController() }
    LaunchedEffect(Unit) { QuickNotes.load(context) }
    val moving by org.oceanlive.nova.icc.SteeringAdjustRunner.recallProgress.collectAsState()
    // CoastPlay fills the screen: it gets every touch, so a pull would do nothing, and its little tab would only promise one
    val root = androidx.compose.ui.platform.LocalView.current.rootView
    val full = LocalPanelWindow.current?.exposedSlot?.let { it.height() > root.height * .8f } == true
    val on = swipe && !full
    Box(modifier.quickSwipe(c, on && moving == null)) {
        CompositionLocalProvider(LocalQuickSheet provides c) { content() }
        // where to pull: a small faint pill at the top middle (in every screenshot of Driftwood too)
        if (on && !c.open && c.followDp == null) QsGrabber(Modifier.align(Alignment.TopCenter))
        if (moving == null && (on || c.open || c.followDp != null)) QuickSettingsLive(c, openTab)
    }
}

/**
 * For the screenshot tests: the sheet open, at rest, over [content], through the same frame as on the car (its width
 * and height limits). [detail]: Bluetooth's phones in place of the tiles; [hint]: the line under it all.
 */
@Composable
internal fun QuickSheetPreview(s: QsSnapshot, detail: (@Composable () -> Unit)? = null, hint: String? = null, content: @Composable () -> Unit = {}) {
    val c = remember { QsController().also { it.openNow() } }
    Box(Modifier.fillMaxSize()) {
        content()
        QuickSheetFrame(c) { QuickSheet(s, QsActions(), detail = detail, hint = hint) }
    }
}

/** Settings, Quick settings: the swipe itself, over other apps (the ICC), and the notifications on the sheet. */
@Composable
fun QuickSettingsSettings(icc: Boolean) {
    val context = LocalContext.current
    val swipe by QuickSettingsPrefs.swipe(context).collectAsState()
    val over by QuickSettingsPrefs.overApps(context).collectAsState()
    var notes by remember { mutableStateOf(QuickSettingsPrefs.notes(context)) }
    val mediaAccess by org.oceanlive.nova.media.Media.allowed.collectAsState()
    val navAccess by org.oceanlive.nova.nav.NavNotifications.access.collectAsState()
    @Composable fun row(title: String, help: String, on: Boolean, enabled: Boolean = true, line: String? = null, set: (Boolean) -> Unit) {
        if (Stock.on) { SettingSwitch(title, help, on, set, line = line, enabled = enabled); return }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                RowTitle(title, fontSize = 20.sp, color = if (enabled) NovaColors.Ink else NovaColors.Muted)
                Text(help, color = NovaColors.Muted, fontSize = NovaType.Secondary)
            }
            NovaSwitch(checked = on, onCheckedChange = set, enabled = enabled)
        }
    }
    OnFirst(StockFirst.QUICK) { row("Swipe down for quick settings", "Pull down from the very top of the screen for Wi-Fi, Bluetooth, brightness, volume, " +
        "appearance and more. Big buttons, fine while driving." +
        (if (icc) " Its Climate bar tile swaps the climate display between Driftwood's bar and Fisker's own (while Fisker's " +
            "launcher is there; hold it for both choices)." else ""), swipe, line = "Pull down from the top edge of the screen") { QuickSettingsPrefs.setSwipe(context, it) } }
    if (icc) row("Over other apps", "The same swipe over maps, music and other apps, through Driftwood's buttons service " +
        "(Accessibility). Pull from the middle of the top edge. Taps there still reach the app, a moment late. " +
        "Not over CoastPlay: CarPlay and Android Auto keep every touch.", over, enabled = swipe, line = "The same swipe over maps, music and other apps") {
        QuickSettingsPrefs.setOverApps(context, it) }
    if (icc) AutoBrightnessSetting()
    if (mediaAccess || navAccess == org.oceanlive.nova.nav.NavAccess.GRANTED)
        row("Show notifications", "The latest notifications under the buttons, with the notification access Driftwood " +
            "already has. Kept on this screen only, never saved or sent.", notes, enabled = swipe, line = "The latest ones under the buttons, never saved or sent") { notes = it; QuickSettingsPrefs.setNotes(context, it) }
}

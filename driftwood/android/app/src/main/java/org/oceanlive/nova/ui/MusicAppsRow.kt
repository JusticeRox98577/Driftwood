package org.oceanlive.nova.ui

import android.content.ComponentName
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving

/*
 * Media's music apps, in every look: the driver's own row of tiles (ui/MusicRow.kt), as Apps has them. In Park, holding one arranges
 * them on the spot: they are dragged into place, an X takes one off the row (never off the car), and "+" adds any other app.
 */

/** What is being done to the row: nothing, arranged ([on]), or an app picked for it ([adding]), which arranges it too. */
@Stable
internal class MusicEdit(on: Boolean = false, adding: Boolean = false) {
    var on by mutableStateOf(on)
    var adding by mutableStateOf(adding)
    fun end() { on = false; adding = false }
}

/** Of the page the row stands on ([MusicAppsPage]); also given by the picture tests. */
internal val LocalMusicEdit = staticCompositionLocalOf<MusicEdit?> { null }

private val AppsList.Entry.pkg: String get() = info.activityInfo.packageName

/** The apps on this screen (one entry for each, A to Z), and which of them offer music. */
internal class MusicSeen(all: List<AppsList.Entry>, val music: Set<String>) {
    val apps = all.distinctBy { it.pkg }.associateBy { it.pkg }
    val installed = apps.keys.toList()
}

/** Read off the main thread; what was found the last time stands there meanwhile. Null: not read yet. */
@Composable
internal fun rememberMusicSeen(): MusicSeen? {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val seen by produceState(remember { AppsList.last?.let { a -> MusicFound.last?.let { MusicSeen(a, it) } } }) {
        if (!preview) value = withContext(Dispatchers.IO) { MusicSeen(AppsList.load(context.packageManager, context.packageName, context), MusicFound.load(context.packageManager)) }
    }
    return seen
}

/** Media's page, or the apps to pick one from in its place: the page is as it was when it comes back. */
@Composable
internal fun MusicAppsPage(modifier: Modifier = Modifier, page: @Composable (Modifier) -> Unit) {
    val edit = LocalMusicEdit.current ?: remember { MusicEdit() }
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    LaunchedEffect(parked) { if (!parked) edit.end() }
    val kept = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalMusicEdit provides edit) {
        if (edit.adding && parked) AddMusicApp(modifier) { edit.adding = false }
        else kept.SaveableStateProvider("page") { page(modifier) }
    }
}

/** The row itself, under its name. */
@Composable
internal fun MusicAppsRow(modifier: Modifier = Modifier, onOpen: ((AppsList.Entry) -> Unit)? = null) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val edit = LocalMusicEdit.current ?: remember { MusicEdit() }
    val vehicle = Hub.state.collectAsState().value.vehicle
    val parked = Driving.parked(vehicle)
    val editing = edit.on && parked
    if (editing && LocalOnBackPressedDispatcherOwner.current != null) BackHandler { edit.end() }
    val seen = rememberMusicSeen()
    val own by MusicRowKept.flow(context).collectAsState()
    val row = remember(seen, own) { seen?.let { MusicRow.row(it.installed, it.music, own) }.orEmpty() }
    val stock = Stock.on
    Column(modifier.fillMaxWidth()) {
        // as high with "Done" as without: the tiles stay under the finger that holds one
        Row(Modifier.fillMaxWidth().height(if (stock) 70.dp else ChipHeight), verticalAlignment = Alignment.CenterVertically) {
            if (stock) StockHeading("Music apps", Modifier.weight(1f).padding(start = 10.dp))
            else Text("Music apps", Modifier.weight(1f).semantics { heading() }, color = NovaColors.Ink, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            if (editing) { if (stock) StockButton("Done") { edit.end() } else ChoiceChip("Done", on = true) { edit.end() } }
        }
        // the first look at the apps takes a moment: a line's room is there already
        if (seen == null) Spacer(Modifier.height(180.dp))
        else MusicTiles(row, editing, add = parked && seen.installed.size > row.size, onAdd = { edit.on = true; edit.adding = true },
            onHold = { if (parked) edit.on = true }, onRow = { MusicRowKept.save(context, it) }) { pkg, i, icon ->
            val e = seen.apps.getValue(pkg)
            MusicTile(e, i, seen.installed.indexOf(pkg), icon, Driving.mayOpen(pkg, vehicle), onHold = { if (parked) edit.on = true }) {
                if (!editing) {
                    if (onOpen != null) onOpen(e)
                    else OpenApp.launch(context, pkg, e.label, ComponentName(pkg, e.info.activityInfo.name))?.let(toast)
                }
            }
        }
    }
}

/** An app's tile as Apps draws it in this look. [tint]: whose color it has, the same wherever it is dragged. */
@Composable
private fun MusicTile(e: AppsList.Entry, index: Int, tint: Int, icon: Dp, may: Boolean, onHold: () -> Unit, onTap: () -> Unit) {
    if (Stock.on) StockAppTile(e, icon, may, Modifier.fillMaxWidth(), holds = "Arrange", ground = Stock.chip(false), onHold = { onHold() }, onOpen = onTap)
    else AppTile(e.label, AppsList.icon(LocalContext.current.packageManager, e.info), NovaColors.Tiles.let { it[tint % it.size] }, may, index, Modifier.fillMaxWidth(), holds = "Arrange", onHold = onHold, onOpen = onTap)
}

/** Room over a tile for its X. */
private val TILE_TOP = 14.dp

@Composable
private fun NoMusicApps(modifier: Modifier) =
    if (Stock.on) StockLine("No music apps yet", modifier) else Text("No music apps yet", modifier, color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Body)

/**
 * [row]'s tiles in lines. While [editing] each has its X and is dragged into place; the others make room at once. Dropped, the
 * new row goes to [onRow].
 */
@Composable
private fun MusicTiles(row: List<String>, editing: Boolean, add: Boolean, onAdd: () -> Unit, onHold: () -> Unit, onRow: (List<String>) -> Unit, tile: @Composable (pkg: String, index: Int, icon: Dp) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val stock = Stock.on
    if (row.isEmpty() && !add) { NoMusicApps(Modifier.padding(start = if (stock) 10.dp else 0.dp, bottom = 20.dp)); return@BoxWithConstraints }
    val across = (maxWidth / if (stock) 165.dp else 140.dp).toInt().coerceIn(2, 8)
    val wide = maxWidth / across
    val icon = if (stock) (wide * .62f).coerceAtMost(110.dp) else 96.dp
    val high = TILE_TOP + icon + if (stock) 66.dp else 62.dp
    val w = with(LocalDensity.current) { wide.toPx() }; val h = with(LocalDensity.current) { high.toPx() }
    fun spot(i: Int) = Offset(i % across * w, (i / across) * h)

    val scope = rememberCoroutineScope()
    val slides = LocalMotion.current && editing
    // they wiggle while they are arranged: one clock for all of them, and none at all otherwise. Read while drawing only: a frame of it turns
    // the layers and builds nothing anew
    val wiggle = if (slides) rememberInfiniteTransition(label = "wiggle").animateFloat(-1.6f, 1.6f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "wiggle") else null
    /** The tile under the finger, where it is, and the row as it would be if it were dropped now. */
    var held by remember { mutableStateOf<String?>(null) }
    var heldAt by remember { mutableStateOf(Offset.Zero) }
    var dragged by remember { mutableStateOf<List<String>?>(null) }
    val shown = dragged ?: row
    val now by rememberUpdatedState(editing); val rowNow by rememberUpdatedState(row); val save by rememberUpdatedState(onRow)

    Box(Modifier.fillMaxWidth().height(high * ((shown.size + (if (add) 1 else 0) + across - 1) / across))) {
        // always in the same order here, whatever their places: a tile that moves keeps the finger that moves it
        for (pkg in shown.sorted()) key(pkg) {
            val place = shown.indexOf(pkg)
            val spot = spot(place)
            val mine = held == pkg
            val at = remember(w, h) { Animatable(spot, Offset.VectorConverter) }
            LaunchedEffect(at, spot, mine, slides) { if (!mine) { if (slides) at.animateTo(spot, tween(180)) else at.snapTo(spot) } }
            Box(Modifier.zIndex(if (mine) 1f else 0f).absoluteOffset { (if (held == pkg) heldAt else if (slides) at.value else spot).round() }.size(wide, high)
                .pointerInput(pkg, w, h, across) {
                    awaitEachGesture {
                        // seen before the tile and the page: the finger that held it may go on and drag it
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var way = Offset.Zero
                        var drags = false
                        try {
                            while (true) {
                                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (!now) { if (drags) break else continue }
                                val step = c.positionChange()
                                way += step
                                if (!drags && held == null && way.getDistance() > viewConfiguration.touchSlop) {
                                    drags = true; dragged = rowNow; heldAt = spot(rowNow.indexOf(pkg)); held = pkg
                                }
                                if (drags) {
                                    c.consume()
                                    heldAt += step
                                    dragged?.let { d -> dragged = MusicRow.move(d, pkg, MusicRow.place(heldAt.x + w / 2, heldAt.y + h / 2, w, h, across, d.size)) }
                                }
                            }
                        } finally {
                            if (drags) {
                                dragged?.let { if (it != rowNow) save(it) }
                                dragged = null
                                scope.launch { at.snapTo(heldAt); held = null }
                            }
                        }
                    }
                }.scale(if (mine) 1.08f else 1f), contentAlignment = Alignment.TopCenter) {
                // round the picture's middle, a tile and its neighbours against each other; the one that is dragged keeps still
                val tilt = if (mine || wiggle == null) null else { { wiggle.value * if ((place % across + place / across) % 2 == 0) 1f else -1f } }
                Box(Modifier.padding(top = TILE_TOP).then(if (tilt == null) Modifier else Modifier.graphicsLayer {
                    transformOrigin = TransformOrigin(.5f, (icon / 2).toPx() / size.height); rotationZ = tilt()
                })) { tile(pkg, place, icon) }
                // its middle on the picture's corner; the X is seen to turn with the tile, the place to touch it stays
                if (editing) Box(Modifier.absoluteOffset(x = icon / 2 - 4.dp, y = TILE_TOP - 16.dp).press { if (held == null) onRow(row - pkg) }
                    .size(48.dp).semanticsLabel("Remove"), contentAlignment = Alignment.Center) {
                    Box(Modifier.then(if (tilt == null) Modifier else Modifier.graphicsLayer {
                        transformOrigin = TransformOrigin(.5f - (icon / 2 - 4.dp) / 34.dp, .5f + (icon / 2 - 8.dp) / 34.dp); rotationZ = tilt()
                    }).size(34.dp).background(if (stock) Stock.colours.ink else NovaColors.Ink, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(NovaIcon.CLOSE, if (stock) Stock.colours.ground else NovaColors.Deep, 22.dp)
                    }
                }
            }
        }
        if (shown.isEmpty()) Box(Modifier.padding(start = wide, top = TILE_TOP).height(icon), contentAlignment = Alignment.CenterStart) { NoMusicApps(Modifier) }
        if (add) Box(Modifier.absoluteOffset { spot(shown.size).round() }.size(wide, high).padding(top = TILE_TOP), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.press(onClick = onAdd).size(icon).semanticsLabel("Add an app")
                .then(if (stock) Modifier.background(Stock.chip(false), RoundedCornerShape(icon / 4)) else Modifier.background(NovaColors.haze(0x1A), rounded(32.dp))), contentAlignment = Alignment.Center) {
                Icon(NovaIcon.PLUS, if (stock) Stock.colours.ink else NovaColors.Ink, icon * .4f)
            }
        }
    }
}

/** Every app that isn't in the row yet, those that offer music first: a tap puts it at the row's end, where it can be dragged on. */
@Composable
private fun AddMusicApp(modifier: Modifier, onBack: () -> Unit) {
    val context = LocalContext.current
    val seen = rememberMusicSeen()
    val own by MusicRowKept.flow(context).collectAsState()
    val row = remember(seen, own) { seen?.let { MusicRow.row(it.installed, it.music, own) }.orEmpty() }
    val more = remember(seen, row) { seen?.let { MusicRow.more(it.installed, it.music, row) }.orEmpty() }
    val stock = Stock.on
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tall = maxHeight >= 560.dp
        val side = if (stock && maxWidth >= 800.dp) 50.dp else 20.dp
        Column(Modifier.fillMaxSize().then(if (stock) Modifier else Modifier.glass())) {
            if (stock) StockBackHeader("Add an app", tall = tall, onBack = onBack)
            else {
                if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onBack() }
                Row(Modifier.padding(start = 26.dp, top = 22.dp, end = 26.dp).heightIn(min = ChipHeight), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChoiceChip("‹  Back", on = false, onClick = onBack)
                    Text("Add an app", Modifier.semantics { heading() }, color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead)
                }
            }
            LazyVerticalGrid(GridCells.Adaptive(if (stock) 165.dp else 140.dp), Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = side, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(if (stock) 12.dp else 22.dp)) {
                itemsIndexed(more, key = { _, pkg -> pkg }) { i, pkg ->
                    val put = { MusicRowKept.save(context, row + pkg); onBack() }
                    MusicTile(seen!!.apps.getValue(pkg), i, seen.installed.indexOf(pkg), 110.dp, may = true, onHold = put, onTap = put)
                }
            }
        }
    }
}

package org.oceanlive.nova.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.BackgroundCloser

/*
 * Apps, in every look: the menu on an app one holds ("Close", "Show first", "Hide"), and "Arrange", the list with a star and an
 * eye for each app (ui/AppOrder.kt). Arranging is for Park; closing an app is one tap and works while driving too.
 */

/** A tap and a hold, with the same small press-in as [press]. A tile that may not open now ([enabled] false) can still be held. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.pressHold(enabled: Boolean, held: String, onHold: () -> Unit, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    return this.scale(if (pressed) .94f else 1f).combinedClickable(source, indication = null, role = Role.Button, onLongClickLabel = held, onLongClick = onHold, onClick = { if (enabled) onClick() })
        .semantics { if (!enabled) disabled() }
}

/** An app that is held, and where its tile is on the page. */
internal class HeldApp(val app: AppsList.Entry, val at: Rect) {
    val pkg: String get() = app.info.activityInfo.packageName
}

/** Where the tiles are, for the menu: the page tells its own place, each tile its own. */
internal class HoldPlaces {
    var page: LayoutCoordinates? = null
    fun held(app: AppsList.Entry, tile: LayoutCoordinates?): HeldApp {
        val p = page?.takeIf { it.isAttached }; val t = tile?.takeIf { it.isAttached }
        return HeldApp(app, if (p == null || t == null) Rect.Zero else p.localBoundingBoxOf(t))
    }
}

/** Pure: whether holding an app does anything here: only the car's own screen can close one, and arranging waits for Park. */
internal fun holdDoes(icc: Boolean, parked: Boolean): Boolean = icc || parked

/**
 * The menu of [held], over the page and beside the app's picture; a tap elsewhere puts it away. [stays]: why the app can't be
 * closed (asked anew when the menu opens; given by the picture tests).
 */
@Composable
internal fun BoxScope.AppMenu(held: HeldApp, parked: Boolean, icc: Boolean, stays: String? = null, onAway: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val arranged by AppsArranged.flow(context).collectAsState()
    val preview = LocalInspectionMode.current
    val why by produceState(stays, held) { if (icc && !preview) value = withContext(Dispatchers.IO) { BackgroundCloser.staysOpen(context, held.pkg) } }
    val stock = Stock.on
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onAway() }
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .35f)).clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close the menu", onClick = onAway))
    // beside the picture, and always whole on the page
    Layout({
        Column(Modifier.width(300.dp).background(if (stock) Stock.colours.ground else NovaColors.Panel.copy(alpha = 1f), if (stock) RoundedCornerShape(20.dp) else rounded(24.dp)).padding(vertical = 12.dp)) {
            Text(held.app.label, Modifier.padding(horizontal = 26.dp, vertical = 10.dp).semantics { heading() }, color = if (stock) Stock.colours.ink else NovaColors.Ink, fontFamily = Display,
                fontWeight = FontWeight.Bold, fontSize = if (stock) stockHeading(StockType.Body) else NovaType.Lead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (icc) {
                if (why == null) MenuRow("Close") { onAway(); toast("Closing ${held.app.label}…"); BackgroundCloser.closeNow(context, held.pkg, held.app.label, toast) }
                else Text(why.orEmpty(), Modifier.padding(horizontal = 26.dp, vertical = 12.dp), color = if (stock) Stock.colours.quiet else NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary)
            }
            if (parked) {
                MenuRow(if (held.pkg in arranged.first) "Not first" else "Show first") { onAway(); arrange(context, AppOrder.star(arranged, held.pkg), toast) }
                if (!AppOrder.stays(held.pkg)) MenuRow(if (held.pkg in arranged.hidden) "Don't hide" else "Hide") {
                    onAway()
                    arrange(context, AppOrder.hide(arranged, held.pkg), toast)
                    if (held.pkg !in arranged.hidden) toast("${held.app.label} is in Arrange and in the search")
                }
            }
        }
    }, Modifier.matchParentSize()) { measured, room ->
        val menu = measured.first().measure(room.copy(minWidth = 0, minHeight = 0))
        layout(room.maxWidth, room.maxHeight) {
            menu.place((held.at.center.x - menu.width / 2f).toInt().coerceIn(0, maxOf(0, room.maxWidth - menu.width)),
                (held.at.top + held.at.height * .35f).toInt().coerceIn(0, maxOf(0, room.maxHeight - menu.height)))
        }
    }
}

@Composable
private fun MenuRow(text: String, onClick: () -> Unit) {
    val c = Stock.colours
    Box(Modifier.fillMaxWidth().press(onClick = onClick).height(70.dp).padding(horizontal = 26.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, color = if (Stock.on) c.ink else NovaColors.Ink, fontFamily = Body, fontSize = if (Stock.on) StockType.Body else NovaType.Lead)
    }
}

/** Keeps [to]; null: it was one star too many. */
private fun arrange(context: android.content.Context, to: AppOrder.Arranged?, toast: (String) -> Unit) {
    if (to != null) AppsArranged.save(context, to) else toast("${AppOrder.MOST_FIRST} at most. Take a star away first")
}

/** "Arrange": every app with a star (comes first) and an eye (shown or hidden). Leaving Park closes it ([onAway]). */
@Composable
internal fun ArrangeApps(modifier: Modifier = Modifier, onAway: () -> Unit) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    LaunchedEffect(parked) { if (!parked) onAway() }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { onAway() }
    val preview = LocalInspectionMode.current
    val apps by produceState(AppsList.last.orEmpty()) { if (!preview) value = withContext(Dispatchers.IO) { AppsList.load(context.packageManager, context.packageName, context) } }
    val arranged by AppsArranged.flow(context).collectAsState()
    // the order from when the page opened: a row stays under the finger that stars it
    val rows = remember(apps) { AppOrder.all(apps, arranged) { it.info.activityInfo.packageName } }
    val stock = Stock.on
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        LazyVerticalGrid(GridCells.Fixed(if (wide) 2 else 1), contentPadding = PaddingValues(start = if (stock) if (wide) 50.dp else 16.dp else 0.dp, end = if (stock) if (wide) 50.dp else 16.dp else 0.dp, top = 24.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(44.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                val words = "A star puts an app first, in the order you give them. The eye hides it: the search and your voice still find it."
                if (stock) StockLine(words, Modifier.padding(start = 10.dp, bottom = 14.dp)) else Text(words, Modifier.padding(bottom = 10.dp), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Body)
            }
            items(rows, key = { it.info.activityInfo.packageName + "/" + it.info.activityInfo.name }) { e ->
                val pkg = e.info.activityInfo.packageName
                val place = arranged.first.indexOf(pkg)
                val hidden = pkg in arranged.hidden
                Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = if (stock) 10.dp else 0.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(56.dp).alpha(if (hidden) .4f else 1f), contentAlignment = Alignment.Center) {
                        val icon = if (preview) null else AppsList.icon(context.packageManager, e.info)
                        if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(48.dp))
                        else Icon(NovaIcon.APPS, if (stock) Stock.colours.ink else NovaColors.Ink, 36.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(e.label, color = if (stock) Stock.colours.ink else NovaColors.Ink, fontFamily = Body, fontSize = if (stock) StockType.Body else NovaType.Lead, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.alpha(if (hidden) .6f else 1f))
                        val says = when { hidden -> "Hidden"; place >= 0 -> "Number ${place + 1}"; AppOrder.stays(pkg) -> "Always shown"; else -> null }
                        if (says != null) Text(says, color = NovaColors.Muted, fontFamily = Body, fontSize = if (stock) StockType.Small else NovaType.Secondary)
                    }
                    ListKey(if (place >= 0) NovaIcon.STAR_ON else NovaIcon.STAR, "${e.label} first", place >= 0) { arrange(context, AppOrder.star(arranged, pkg), toast) }
                    if (!AppOrder.stays(pkg)) ListKey(if (hidden) NovaIcon.EYE_OFF else NovaIcon.EYE, "Hide ${e.label}", hidden) { arrange(context, AppOrder.hide(arranged, pkg), toast) }
                    else Box(Modifier.size(70.dp, 60.dp))
                }
            }
        }
    }
}

/** A small key at the end of a list's row (an app's star or eye, a song's star): lit while it says something about it. [role]: a button does something at once. */
@Composable
internal fun ListKey(icon: NovaIcon, says: String, on: Boolean, role: Role = Role.Checkbox, onClick: () -> Unit) {
    val c = Stock.colours
    val stock = Stock.on
    Box(Modifier.press(role = role, onClick = onClick).semantics { contentDescription = says; selected = on }.size(70.dp, 60.dp)
        .background(if (stock) (if (on) c.on else c.control) else if (on) NovaColors.Cyan else NovaColors.haze(0x1A), RoundedCornerShape(30.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, if (stock) (if (on) c.onKey else c.ink) else if (on) NovaColors.OnCyan else NovaColors.Ink, 30.dp)
    }
}

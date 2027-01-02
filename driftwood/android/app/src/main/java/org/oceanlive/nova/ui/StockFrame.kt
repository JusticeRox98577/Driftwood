package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.oceanlive.nova.icc.DriveOverlay

/** What the frame and Home (which is a page inside it) tell each other. */
internal class StockFrameState {
    /** Home's "More" is open: it lies in the page's card like every other one, so the map makes room for it. */
    var homeMore by mutableStateOf(false)
    var energyOpen by mutableStateOf<Boolean?>(null)
    /** The car stands over the page (not on small screens). */
    var carPicture by mutableStateOf(false)
    /** A picture test's: the page opens on this part of it ([StockExtra.page]). */
    var part: String? = null
}

/** Source can request CoastPlay in the existing panel when this screen supports it. */
internal val LocalOpenCoastPlayPanel = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Given by [StockFrame]; a picture test may give its own round the frame. */
internal val LocalStockFrame = staticCompositionLocalOf<StockFrameState?> { null }

/**
 * Driftwood in the shape of the launcher the car came with (the Stock look): a thin status bar, the car from above, the
 * menu down the driver's edge, and beside it the map, the open page and the media bar as dark cards. In place of the dock
 * and the page header of the other looks; the pages are the same ones ([pages] draws the open one, [shown]).
 *
 * [tabs]: the pages offered here; [rhd]: the driver sits on the right, everything mirrored; [liftDp]: the owner's Dock
 * position, here the gap under the media bar. The sizes are in [StockSizes], the keys in [StockMenu].
 */
@Composable
fun StockFrame(shown: Tab, tabs: List<Tab>, rhd: Boolean, liftDp: Int, onPick: (Tab) -> Unit, restorePanel: Boolean = false, onRestore: (Boolean) -> Unit = {}, pages: @Composable (Modifier) -> Unit) {
    val context = LocalContext.current
    val c = Stock.colours
    val coastPlay = rememberCoastPlay()
    val keys = remember(tabs, coastPlay) { StockMenu.keys(tabs, coastPlay != null) }
    val divider = keys.any { StockMenu.dividerOver(it, keys) }
    val roadOn by RoadCardPref.flow(context).collectAsState()
    // the CoastPlay key's answer, while CoastPlay isn't there
    val coastPlayLine by CoastPlayKey.line.collectAsState()
    val here = rememberHere()
    val host = LocalPanelWindow.current
    // Under the car's lock, or with the gear unread, a tap uses CoastPlay's ordinary driving window.
    fun handleDrivingTap(): Boolean {
        if (OreoPanel.carShowsCamera()) return true
        if (!HomeProjection.localPanel()) return false
        val entry = OreoPanel.entry()
        return when {
            entry == OreoPanel.Entry.BLOCKED -> true
            OreoPanel.reachable(host) -> false
            else -> {
                coastPlay?.let { CoastPlayKey.tap(context, it, here) }
                true
            }
        }
    }
    val turned = rememberTurned()
    var expanded by remember(shown) { mutableStateOf(false) }
    // the floating CoastPlay button, over the floating Driftwood or a page without the panel
    if (host != null && HomeProjection.tall && shown.supportsPanel()) androidx.compose.runtime.LaunchedEffect(shown) { HomeProjection.tall = false; expanded = true }
    val frame = LocalStockFrame.current ?: remember(shown) { StockFrameState() }
    val screen = rememberScreenId()
    if (shown == Tab.HOME) {
        remember(frame) { PageKept.from(screen, Tab.HOME, "more")?.let { frame.homeMore = it.value == true } }
        androidx.compose.runtime.LaunchedEffect(frame) { androidx.compose.runtime.snapshotFlow { frame.homeMore }.collect { PageKept.note(screen, Tab.HOME, "more", it) } }
    }
    // goes up with a tap on the key that is lit: its page starts again at its first view
    // what opens under the status bar; another page closes it
    val bar = LocalStockBar.current ?: remember(shown) { StockBar() }
    var overviewPage by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var again by remember { mutableIntStateOf(0) }
    val slot = when {
        shown == Tab.BATTERY && (frame.energyOpen ?: (energyDetail(frame.part) == null)) -> StockSizes.Slot.WIDE
        frame.homeMore -> StockSizes.Slot.UNDER_MAP
        else -> StockSizes.slot(shown)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = remember(maxWidth, maxHeight, keys.size, slot, liftDp, rhd, roadOn, divider, tabs, shown) {
            StockSizes.of(maxWidth.value, maxHeight.value, keys.size, slot, liftDp.toFloat(), rhd, road = roadOn && Tab.ROAD in tabs, divider = divider)
                .forPage(shown)
        }
        val projectionToast = LocalToast.current
        if (expanded && host != null) {
            val homeSlot = remember(base, keys.size, divider, liftDp, rhd) {
                StockSizes.of(maxWidth.value, maxHeight.value, keys.size, StockSizes.Slot.HOME,
                    liftDp.toFloat(), rhd, divider = divider).withProjection(keys.size, divider)?.map
            }
            ExpandedCoastPlay(host, homeSlot, base.status.bottom, turned = turned, foot = (maxHeight.value - base.menu.bottom).takeIf { it > 0f }) { restore ->
                if (restore == true) {
                    frame.homeMore = false
                    val to = HomeProjection.returnTo?.takeIf { it in tabs }
                    if (to != null) onPick(to) else if (!shown.supportsPanel()) onPick(Tab.HOME)
                }
                HomeProjection.returnTo = null
                if (restore != null) onRestore(restore)
                expanded = false
            }
            return@BoxWithConstraints
        }
        // Anchor the player to Home even when the selected page normally has no map.
        // Keeping active=true across these pages avoids restarting the projection effect.
        val target = remember(base, shown, frame.homeMore, rhd, liftDp, keys.size, divider, context) {
            if (!shown.supportsPanel() || !HomeProjection.available(context)) null
            else StockSizes.of(maxWidth.value, maxHeight.value, keys.size, StockSizes.Slot.HOME,
                liftDp.toFloat(), rhd, divider = divider).withProjection(keys.size, divider)
                ?.let { base.projectedPage(shown, it, frame.homeMore) }
        }
        val panel = rememberHomeProjection(target != null && restorePanel, target != null, restorePanel, onRestore)
        val docked = android.os.Build.VERSION.SDK_INT == 27 && HomeProjection.available(context) &&
            base.small && base.map != null && slot == StockSizes.Slot.HOME &&
            (context as? android.app.Activity)?.isInMultiWindowMode == true
        // The shared map and the player occupy exactly the same rectangle.
        val mapInPanel = target != null && shown.panelMap(frame.homeMore) && !docked
        val grow = rememberGrow(host.takeIf { target != null }, shown, base.status.bottom, (maxHeight.value - base.menu.bottom).takeIf { it > 0f }) { expanded = true }
        if (host != null && target != null) {
            BindPanelShortcut(host, expanded = false, onTap = grow)
        }
        val z = base.panelLayout(target, shown, frame.homeMore, docked, panel != null)
        frame.carPicture = z.car != null
        val compactOverview = panel != null || mapInPanel || docked
        z.car?.let { car ->
            if (compactOverview && Tab.ROAD in tabs) {
                ProjectionOverview(Modifier.at(car), overviewPage, { overviewPage = it }, panel)
            } else if (compactOverview) CompactCarOverview(Modifier.at(car))
            else StockCarArea(Modifier.at(car))
        }
        val openPlayer: (() -> Unit)? = if (target == null) null else ({
            if (panel == null && !handleDrivingTap()) {
                if (HomeProjection.localPanel() && host == null) HomeProjection.requestHost(projectionToast)
                else onRestore(true)
            }
        })
        // one node on Home and over the other pages: the live map only changes its height
        z.map?.let { region ->
            if (panel == null) {
                StockMapCard(Modifier.at(region))
                if (openPlayer != null) Box(Modifier.at(region), contentAlignment = Alignment.BottomEnd) {
                    Box(Modifier.padding(end = 20.dp, bottom = 64.dp)) {
                        BigButton("Open CoastPlay here", true, onClick = openPlayer)
                    }
                }
            } else ProjectionSlot(Modifier.at(region), panel) {
                Box(Modifier.align(Alignment.Center)) { BigButton("Open CoastPlay here", true, onClick = panel.open) }
            }
        }
        z.road?.let { RoadCard(Modifier.at(it)) }
        // Home's own notes stand over the car's foot, as wide as the cards
        if (!compactOverview && shown == Tab.HOME && !frame.homeMore) z.car?.let { car ->
            val cards = z.map ?: z.page
            Box(Modifier.at(car.copy(x = cards.x, w = cards.w)), contentAlignment = Alignment.BottomCenter) { StockNotes(Modifier.fillMaxWidth().padding(bottom = 16.dp), aside = (car.x + car.w / 2 - cards.x - cards.w / 2).dp) }
        }
        // no map over Settings, so a trip's next turn stands over the car's foot
        if (panel == null && slot == StockSizes.Slot.TALL) z.car?.let { car ->
            Box(Modifier.at(car), contentAlignment = Alignment.BottomCenter) { StockNextTurn(Modifier.padding(bottom = 16.dp)) }
        }
        val musicPanel = if (shown == Tab.MEDIA && HomeProjection.available(context) &&
            remember(base, keys.size, divider, liftDp, rhd) {
                StockSizes.of(maxWidth.value, maxHeight.value, keys.size, StockSizes.Slot.HOME,
                    liftDp.toFloat(), rhd, divider = divider).withProjection(keys.size, divider)
                    ?.let { base.projectedPage(Tab.MEDIA, it) } != null
            }) {
            rememberPanelRequest { if (panel == null) onRestore(true) }
        } else null
        CompositionLocalProvider(LocalStockFrame provides frame, LocalOpenCoastPlayPanel provides musicPanel) {
            Box(Modifier.at(z.page).then(if (shown != Tab.HOME || frame.homeMore) Modifier.background(if (shown == Tab.CLIMATE) c.body else c.card, RoundedCornerShape(20.dp)) else Modifier)) {
                key(shown, again) {
                    StockPage(shown, tabs, Modifier.fillMaxSize(), inset(shown, z.small).dp, onPick, pages)
                }
            }
        }
        z.media?.let { StockMediaBar(Modifier.at(it)) }
        val fullScreen = grow
        StockMenuColumn(keys, StockMenu.of(shown), z, Modifier.at(z.menu)) { k ->
            if (k == StockKey.COASTPLAY && handleDrivingTap()) return@StockMenuColumn
            if (k == StockKey.COASTPLAY) when (CoastPlayKeyWay.of(turned, host != null, target != null, HomeProjection.localPanel())) {
                CoastPlayKeyWay.TALL -> fullScreen()
                // the floating Driftwood has no window for it: the screen under it brings it up, as large as this key means it
                CoastPlayKeyWay.PANEL -> if (HomeProjection.localPanel()) HomeProjection.requestHost(projectionToast, tall = true)
                    else if (panel == null) onRestore(true) else panel.open()
                CoastPlayKeyWay.APP -> coastPlay?.let { CoastPlayKey.tap(context, it, here) }
            }
            else StockMenu.entry(k, tabs)?.let { t -> if (t == shown) { frame.homeMore = false; again++ } else onPick(t) }
        }
        // under the bar, so that its other signs can be tapped at once
        if (bar.open != null) Box(Modifier.fillMaxSize().overPanel().stockTap(label = "Close") { bar.open = null })
        StockStatusBar(z.small, rhd, Modifier.at(z.status), bar = bar,
            onHideCoastPlay = if (panel != null) ({ host?.dismiss(onRestore) ?: onRestore(false) }) else null)
        // under the status bar, as wide as the cards
        coastPlayLine?.let { StockSaid(it, Modifier.absoluteOffset(z.page.x.dp, (z.status.bottom + 10f).dp).width(z.page.w.dp)) }
        StockDropdown(bar, z.small, rhd, Modifier.fillMaxSize().padding(top = (z.status.bottom + if (z.small) 4f else 10f).dp))
    }
}

/** One line the frame says for a moment, over whatever is there. */
@Composable
private fun StockSaid(text: String, modifier: Modifier) {
    val c = Stock.colours
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        StockLine(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.background(c.control, RoundedCornerShape(28.dp)).padding(horizontal = 28.dp, vertical = 14.dp), align = TextAlign.Center)
    }
}

/** Whether Driftwood is what the driver sees: its window over the driving lock is up, or its own screen is in front. */
@Composable
internal fun rememberHere(): () -> Boolean {
    val owner = LocalLifecycleOwner.current
    return remember(owner) { { DriveOverlay.showing || owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) } }
}

/**
 * The room round a page inside its card: it keeps the content off the round corners, so nothing has to be clipped. None
 * for Home, which has cards of its own, and for the map page, whose map is as big as the card.
 */
private fun inset(tab: Tab, small: Boolean): Int = if (tab == Tab.HOME || tab == Tab.NAVIGATE) 0 else if (small) 10 else 20

private fun Modifier.at(p: FrameBox): Modifier = absoluteOffset(p.x.dp, p.y.dp).size(p.w.dp, p.h.dp)

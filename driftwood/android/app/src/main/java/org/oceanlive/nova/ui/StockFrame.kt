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
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
    // A deliberate tap may use CoastPlay's ordinary driving window. Never resize tasks in motion.
    fun handleDrivingTap(): Boolean {
        if (!HomeProjection.localPanel()) return false
        return when (OreoPanel.entry()) {
            OreoPanel.Entry.BLOCKED -> true
            OreoPanel.Entry.PANEL -> false
            OreoPanel.Entry.STANDARD -> {
                coastPlay?.let { CoastPlayKey.tap(context, it, here) }
                true
            }
        }
    }
    var expanded by remember(shown) { mutableStateOf(false) }
    val frame = LocalStockFrame.current ?: remember(shown) { StockFrameState() }
    // goes up with a tap on the key that is lit: its page starts again at its first view
    var overviewPage by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var again by remember { mutableIntStateOf(0) }
    val slot = when {
        shown == Tab.BATTERY && (frame.energyOpen ?: (energyDetail(frame.part) == null)) -> StockSizes.Slot.WIDE
        frame.homeMore -> StockSizes.Slot.UNDER_MAP
        else -> StockSizes.slot(shown)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = remember(maxWidth, maxHeight, keys.size, slot, liftDp, rhd, roadOn, divider, tabs) {
            StockSizes.of(maxWidth.value, maxHeight.value, keys.size, slot, liftDp.toFloat(), rhd, road = roadOn && Tab.ROAD in tabs, divider = divider)
        }
        val projectionToast = LocalToast.current
        if (expanded && host != null) {
            val full = rememberHomeProjection(true, true, true, { if (!it) expanded = false }, expanded = true)
            if (full != null) {
                val scope = rememberCoroutineScope()
                var returning by remember { mutableStateOf(false) }
                val homeSlot = remember(base, keys.size, divider, liftDp, rhd) {
                    StockSizes.of(maxWidth.value, maxHeight.value, keys.size, StockSizes.Slot.HOME,
                        liftDp.toFloat(), rhd, divider = divider).withProjection(keys.size, divider)?.map
                }
                val destination = remember { ProjectionPanel(android.graphics.Rect(), false) {} }
                Box(Modifier.fillMaxSize()) {
                    // Measure the actual Home slot with the current window caption and insets.
                    if (homeSlot != null) ProjectionSlot(Modifier.at(homeSlot), destination) {}
                    ProjectionReturn(base.status, if (returning) "Returning…" else "Return to Driftwood") {
                        if (!HomeProjection.localPanel()) {
                            expanded = false
                        } else if (!returning) {
                            if (!OreoPanel.parked()) {
                                if (OreoPanel.entry() == OreoPanel.Entry.STANDARD) {
                                    onRestore(false)
                                    expanded = false
                                }
                            } else if (homeSlot == null || destination.bounds.isEmpty) {
                                projectionToast("Return needs upright Driftwood")
                            } else {
                                returning = true
                                scope.launch {
                                    try {
                                        // Switching the Compose page alone leaves CoastPlay covering it.
                                        // Reuse the live task and wait for the final bounds before handing off.
                                        val result = OreoPanel.fit(host.homeId, windowed = true) { android.graphics.Rect(destination.bounds) }
                                        if (result.bounds == null) {
                                            projectionToast("CoastPlay · ${result.reason}")
                                        } else {
                                            host.returned = result.bounds
                                            frame.homeMore = false
                                            onRestore(true)
                                            if (shown != Tab.HOME) onPick(Tab.HOME)
                                            expanded = false
                                        }
                                    } finally {
                                        returning = false
                                    }
                                }
                            }
                        }
                    }
                    // Match the Home slot's top edge to keep Oreo's resize region below the button.
                    ProjectionSlot(Modifier.fillMaxSize().padding(top = (base.status.bottom + StockSizes.GAP).dp), full) {}
                }
                return@BoxWithConstraints
            }
        }
        // Anchor the player to Home even when the selected page normally has no map.
        // Keeping active=true across these pages avoids restarting the projection effect.
        val target = remember(base, shown, frame.homeMore, rhd, liftDp, keys.size, divider, restorePanel, context) {
            if (!HomeProjection.available(context) || (shown != Tab.HOME && !restorePanel)) null
            else StockSizes.of(maxWidth.value, maxHeight.value, keys.size, StockSizes.Slot.HOME,
                liftDp.toFloat(), rhd, divider = divider).withProjection(keys.size, divider)
                ?.let { base.projectedPage(shown, it, frame.homeMore) }
        }
        val panel = rememberHomeProjection(target != null && restorePanel, target != null, restorePanel, onRestore)
        val docked = android.os.Build.VERSION.SDK_INT == 27 && HomeProjection.available(context) &&
            base.small && base.map != null && slot == StockSizes.Slot.HOME &&
            (context as? android.app.Activity)?.isInMultiWindowMode == true
        val z = when {
            docked -> base.withDockedOverview()
            panel != null && target != null -> target
            else -> base
        }
        frame.carPicture = z.car != null
        val swipeOverview = (panel != null || docked) && Tab.ROAD in tabs
        z.car?.let { car ->
            if (swipeOverview) {
                ProjectionOverview(Modifier.at(car), overviewPage, { overviewPage = it }, panel)
            } else StockCarArea(Modifier.at(car))
        }
        // one node on Home and over the other pages: the live map only changes its height
        z.map?.let { region ->
            if (panel == null) {
                StockMapCard(Modifier.at(region))
                if (target != null) Box(Modifier.at(region), contentAlignment = Alignment.BottomEnd) {
                    Box(Modifier.padding(20.dp)) { BigButton("Open CoastPlay here", true) {
                        if (handleDrivingTap()) return@BigButton
                        if (HomeProjection.localPanel() && host == null)
                            projectionToast("Turn off “Keep Driftwood on top in every gear” in Driving settings for windowed CoastPlay")
                        else onRestore(true)
                    } }
                }
            } else ProjectionSlot(Modifier.at(region), panel) {
                androidx.compose.foundation.layout.Row(Modifier.align(Alignment.Center), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(20.dp)) {
                    BigButton("Restore map", false) { host?.dismiss(onRestore) ?: onRestore(false) }
                    BigButton("Open CoastPlay here", true, onClick = panel.open)
                }
            }
        }
        z.road?.let { RoadCard(Modifier.at(it)) }
        // Home's own notes stand over the car's foot, as wide as the cards
        if (!swipeOverview && shown == Tab.HOME && !frame.homeMore) z.car?.let { car ->
            val cards = if (panel != null) z.page else z.map ?: z.page
            Box(Modifier.at(car.copy(x = cards.x, w = cards.w)), contentAlignment = Alignment.BottomCenter) { StockNotes(Modifier.fillMaxWidth().padding(bottom = 16.dp), aside = (car.x + car.w / 2 - cards.x - cards.w / 2).dp) }
        }
        // no map over Settings, so a trip's next turn stands over the car's foot
        if (panel == null && slot == StockSizes.Slot.TALL) z.car?.let { car ->
            Box(Modifier.at(car), contentAlignment = Alignment.BottomCenter) { StockNextTurn(Modifier.padding(bottom = 16.dp)) }
        }
        CompositionLocalProvider(LocalStockFrame provides frame) {
            Box(Modifier.at(z.page).then(if (shown != Tab.HOME || frame.homeMore) Modifier.background(c.body, RoundedCornerShape(20.dp)) else Modifier)) {
                key(shown, again) {
                    StockPage(shown, tabs, Modifier.fillMaxSize(), inset(shown, z.small).dp, onPick, pages)
                }
            }
        }
        z.media?.let { StockMediaBar(Modifier.at(it)) }
        StockMenuColumn(keys, StockMenu.of(shown), z, Modifier.at(z.menu)) { k ->
            if (k == StockKey.COASTPLAY && handleDrivingTap()) return@StockMenuColumn
            if (k == StockKey.COASTPLAY && host != null) {
                expanded = true
            } else if (k == StockKey.COASTPLAY && target != null) {
                if (panel == null) onRestore(true) else panel.open()
            } else if (k == StockKey.COASTPLAY) coastPlay?.let { CoastPlayKey.tap(context, it, here) }
            else StockMenu.entry(k, tabs)?.let { t -> if (t == shown) { frame.homeMore = false; again++ } else onPick(t) }
        }
        StockStatusBar(z.small, rhd, Modifier.at(z.status), showClock = host == null || panel == null)
        if (host != null && panel != null) {
            ProjectionReturn(z.status, "Restore map") { host.dismiss(onRestore) }
        }
        // under the status bar, as wide as the cards
        coastPlayLine?.let { StockSaid(it, Modifier.absoluteOffset(z.page.x.dp, (z.status.bottom + 10f).dp).width(z.page.w.dp)) }
    }
}

@Composable
private fun ProjectionReturn(status: FrameBox, label: String, onClick: () -> Unit) {
    Box(Modifier.at(status), contentAlignment = Alignment.Center) {
        BigButton(label, true, height = 56.dp, onClick = onClick)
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

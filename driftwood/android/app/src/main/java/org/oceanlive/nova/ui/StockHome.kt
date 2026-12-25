package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.voice.VoiceNav

/**
 * Home of the Stock look, under the car and the big map (ui/StockFrame.kt draws those): the climate card and the media
 * card side by side, then the battery with its range, and "More" at the foot. The rest of
 * Driftwood is behind that key: Home and Work, trips, chargers, the trip planner, the road view.
 */
@Composable
fun StockHome() {
    val frame = LocalStockFrame.current ?: remember { StockFrameState() }
    val tabs = LocalTabs.current
    val openTab = LocalOpenTab.current
    val context = LocalContext.current
    // asked for from elsewhere: what is behind "More" (Home and Work, from the settings search)
    val asked by VoiceNav.pending.collectAsState()
    LaunchedEffect(asked) { asked?.takeIf { it.tab == Tab.HOME && it.page == StockMore.MORE && VoiceNav.fresh(it) }?.let { frame.homeMore = true; VoiceNav.pendingTaken(it.id) } }
    if (frame.homeMore) {
        val extras = remember(tabs, frame.carPicture) { StockMenu.homeExtras(tabs, frame.carPicture) }
        StockExtrasPage(extras, onBack = { frame.homeMore = false }, first = { StockHomeWork() }, also = listOf({ StockShortcuts() })) { openStockExtra(context, it, Tab.HOME, openTab) }
        return
    }
    val rhd = DriveSide.flow(context).collectAsState().value == true
    val climate = Tab.CLIMATE in tabs
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val low = maxHeight < 600.dp
        val gap = if (low) 10.dp else 13.dp
        val foot = if (low) 64.dp else 100.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            // no car up there on a small screen, so the notes stand here
            if (!frame.carPicture) StockNotes(Modifier.fillMaxWidth())
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                val climateCard: @Composable () -> Unit = {
                    if (climate) StockHomeClimateCard(Modifier.weight(485f).fillMaxHeight()) { openTab(Tab.CLIMATE) }
                }
                if (!rhd) climateCard()
                Column(Modifier.weight(653f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    StockMediaCard(Modifier.weight(1f).fillMaxWidth())
                    Row(Modifier.fillMaxWidth().height(foot), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        if (rhd) HomeMoreKey(low) { frame.homeMore = true }
                        StockRangeCard(low, Modifier.weight(1f).fillMaxHeight())
                        if (!rhd) HomeMoreKey(low) { frame.homeMore = true }
                    }
                }
                if (rhd) climateCard()
            }
        }
    }
}

/** The square key at the foot; on a low screen the same key, drawn smaller as a whole. */
@Composable
private fun HomeMoreKey(low: Boolean, onClick: () -> Unit) {
    if (!low) { StockMoreKey(onClick = onClick); return }
    val d = LocalDensity.current
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalDensity provides Density(d.density * .64f, d.fontScale)) { StockMoreKey(Modifier.requiredSize(100.dp), onClick) }
    }
}

/** The battery in one glance, what Driftwood adds to the stock Home: percent and range, or while it charges when it is done. A tap opens Battery. */
@Composable
private fun StockRangeCard(low: Boolean, modifier: Modifier) {
    val signals = rememberCarSignals()
    val now = rememberChargeNow(signals, rememberLiveCar())
    // Home's line says when charging is done: then the range keeps its place here
    val said = rememberHomeNow()?.about.let { it == HomeNow.About.CHARGING || it == HomeNow.About.CHARGE_ERROR }
    val openTab = LocalOpenTab.current
    val opens = Tab.BATTERY in LocalTabs.current
    val metric = ClusterConfig.settings.collectAsState().value.units == Units.KM
    val c = Stock.colours
    val soc = signals[CarKeys.SOC]
    BoxWithConstraints(modifier.background(c.card, RoundedCornerShape(20.dp)).then(if (opens) Modifier.stockTap(label = "Open Battery") { openTab(Tab.BATTERY) } else Modifier)
        .semantics(mergeDescendants = true) { }) {
        // on a narrow card the numbers get the room, then the bar
        val slim = low || maxWidth < 340.dp
        val bar = maxWidth >= 220.dp
        Row(Modifier.fillMaxSize().padding(horizontal = if (slim) 16.dp else 30.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (slim) 12.dp else 24.dp)) {
            Text(BatteryCharging.socText(soc), color = c.ink, fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = if (slim) StockType.Title else StockType.Page, maxLines = 1, softWrap = false)
            if (!bar) Spacer(Modifier.weight(1f))
            else Box(Modifier.weight(1f).height(if (slim) 6.dp else 10.dp).background(c.track, RoundedCornerShape(5.dp))) {
                if (soc != null) Box(Modifier.fillMaxWidth((soc / 100).toFloat().coerceIn(0f, 1f)).fillMaxHeight()
                    .background(if (signals[CarKeys.CHARGING] == 1.0 || now.charging == true) NovaColors.Good else c.on, RoundedCornerShape(5.dp)))
            }
            Text(now.home?.takeIf { !said } ?: ((if (signals[CarKeys.RANGE_ESTIMATED] == 1.0) "≈ " else "") + BatteryCharging.rangeText(signals[CarKeys.RANGE_KM], metric)),
                color = c.ink, fontFamily = Body, fontSize = if (slim) StockType.Small else StockType.Body, maxLines = 1, softWrap = false)
        }
    }
}

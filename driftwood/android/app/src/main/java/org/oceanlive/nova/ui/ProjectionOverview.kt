package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

/** The native car and Road cards keep their tap targets. Car notes travel with the car page. */
@Composable
internal fun ProjectionOverview(
    modifier: Modifier, initialPage: Int, onPage: (Int) -> Unit, panel: ProjectionPanel?,
) {
    val pager = rememberPagerState(initialPage = initialPage) { 2 }
    val window = LocalWindowInfo.current
    val openWindow = LocalPanelWindow.current
    val currentPanel by rememberUpdatedState(panel)
    val currentOnPage by rememberUpdatedState(onPage)
    LaunchedEffect(pager) {
        while (true) {
            snapshotFlow { pager.isScrollInProgress }.first { it }
            snapshotFlow { pager.isScrollInProgress }.first { !it }
            currentOnPage(pager.settledPage)
            // Touching Driftwood can put the freeform window behind it. Bring it back
            // only after a swipe, never on composition, a camera tap or a tab change.
            currentPanel?.let { if (openWindow == null && window.isWindowFocused && !it.bounds.isEmpty) it.open() }
        }
    }
    val c = Stock.colours
    Box(modifier) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().semantics {
            stateDescription = if (pager.currentPage == 0) "Car overview, 1 of 2" else "Road view, 2 of 2"
        }, pageSpacing = 16.dp) { page ->
            if (page == 0) {
                CompactCarOverview(Modifier.fillMaxSize(), paged = true)
            } else RoadCard(Modifier.fillMaxSize())
        }
        Row(Modifier.align(Alignment.BottomStart).padding(16.dp)
            .background(c.card, CircleShape).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(2) { index ->
                val selected = pager.currentPage == index
                Spacer(Modifier.size(if (selected) 26.dp else 10.dp, 10.dp)
                    .background(if (selected) c.ink else c.quiet.copy(alpha = .45f), CircleShape))
            }
        }
    }
}

/** Keep camera targets and the status pill in separate rows, including with a raised dock. */
@Composable
internal fun CompactCarOverview(modifier: Modifier, paged: Boolean = false) {
    BoxWithConstraints(modifier) {
        val limit = (maxHeight - 160.dp).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                StockCarArea(Modifier.fillMaxSize())
                CarDoor(Modifier.align(Alignment.BottomEnd))
            }
            // The pager dots occupy the lower left corner. Keep the pill centred.
            StockNotes(Modifier.fillMaxWidth().padding(horizontal = if (paged) 100.dp else 0.dp)
                .heightIn(max = limit).verticalScroll(rememberScrollState()))
        }
    }
}

/** Says that the car's picture opens its page, and does it too; across from the dots of the two pages. */
@Composable
private fun CarDoor(modifier: Modifier) {
    val open = LocalOpenTab.current
    if (Tab.CAR !in LocalTabs.current) return
    val c = Stock.colours
    Row(modifier.padding(16.dp).stockTap(label = "Opens doors, windows, tires and locks") { open(Tab.CAR) }
        .background(c.card, CircleShape).heightIn(min = 56.dp).padding(start = 24.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        StockWord("Car", c.ink)
        Icon(NovaIcon.CHEVRON_RIGHT, c.quiet, 24.dp)
    }
}

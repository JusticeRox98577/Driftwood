package org.oceanlive.nova.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.HistoryProvider
import org.oceanlive.nova.ui.kit.OutlinedButton

/** The card's text (HistoryProviderTest). */
const val TRIPS_SHARED_TITLE = "Share your trips with CoastPlay?"
const val TRIPS_SHARED_TEXT = "CoastPlay, and phones allowed in its CoastPilot app, could then see your trips with their routes, your charging " +
    "sessions and the 12 V battery history, earlier ones too. Driftwood records routes only while you share. " +
    "You can change this in Settings, Trips."

/** Pure: whether the card shows: in Park only, as it wants reading, and never over the first start's tour. */
fun showTripsOffer(offered: Boolean, parked: Boolean, tourShowing: Boolean): Boolean = offered && parked && !tourShowing

/**
 * Asks once whether trips are shared with CoastPlay (icc/HistoryProvider.kt), in the style of [HomeHint]: on a car with a
 * genuine CoastPlay, until the owner has said "Share" or "No thanks" here or used the switch in Settings, Trips. Nothing is
 * recorded or shared before that. Only a button answers: left alone, or hidden outside Park or behind another app, it is
 * no answer and the card comes back.
 */
@Composable
fun TripsSharedHint(modifier: Modifier = Modifier, tourShowing: Boolean) {
    val context = LocalContext.current
    val offered by HistoryProvider.offering.collectAsState()
    val parked by rememberParked()
    if (!showTripsOffer(offered, parked, tourShowing)) return
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Muted), shadowElevation = 6.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(TRIPS_SHARED_TITLE, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
            Text(inThisLook(TRIPS_SHARED_TEXT), color = NovaColors.Muted, fontSize = NovaType.Label)
            // both alike: neither is the one to press
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { HistoryProvider.setShared(context, false) }) { Text("No thanks") }
                OutlinedButton(onClick = { HistoryProvider.setShared(context, true) }) { Text("Share") }
            }
        }
    }
}

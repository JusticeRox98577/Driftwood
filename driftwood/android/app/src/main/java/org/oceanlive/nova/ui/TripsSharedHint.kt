package org.oceanlive.nova.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.oceanlive.nova.icc.HistoryProvider

/** The card's text (HistoryProviderTest). */
const val TRIPS_SHARED_TITLE = "CoastPlay can show your trips"
const val TRIPS_SHARED_TEXT = "New trips are recorded with their route. Turn off in Settings, Trips."

/**
 * Trips are shared with CoastPlay without the owner having chosen it (icc/HistoryProvider.kt, SHARE_BY_DEFAULT): a small
 * card says so, once, in the style of [HomeHint]. It goes with either button, or by itself after 30 s; closed earlier with
 * Driftwood, it comes back the next time. Not shown to an owner who used the switch.
 */
@Composable
fun TripsSharedHint(modifier: Modifier = Modifier, tourShowing: Boolean) {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val sharing by HistoryProvider.sharing.collectAsState()
    var told by remember { mutableStateOf(false) }
    val visible = sharing && !tourShowing && !told && HistoryProvider.untold(context)
    fun done() { HistoryProvider.setTold(context); told = true }
    LaunchedEffect(visible) { if (visible) { delay(30_000); done() } }
    if (!visible) return
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Muted), shadowElevation = 6.dp) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(TRIPS_SHARED_TITLE, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
                Text(TRIPS_SHARED_TEXT, color = NovaColors.Muted, fontSize = NovaType.Label)
            }
            TextButton(onClick = { done(); SettingsFocus.request("Trips"); openTab(Tab.SETTINGS) }) { Text("Settings") }
            Button(onClick = { done() }) { Text("Got it") }
        }
    }
}

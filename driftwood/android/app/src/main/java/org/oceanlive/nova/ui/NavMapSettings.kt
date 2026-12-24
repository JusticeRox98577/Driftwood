package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.nav.map.MapTheme

/** Pure: the text of Settings, Map. */
object NavMapSettingsText {
    const val ABOUT = "Auto shows the light map by day and the dark map at night, from sunrise and sunset where the " +
        "car is (or the clock, 7 am to 7 pm, before there's a position). The open map switches by itself."
}

/** Settings, Map: the Navigate map's Day / Night choice ([MapTheme]); the open map follows a change at once. */
@Composable
fun NavMapSettings() {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { MapTheme.load(context) } }
    val mode by MapTheme.mode.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        Text(NavMapSettingsText.ABOUT, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        RowTitle("Map colours", color = NovaColors.Ink, fontSize = 18.sp, modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (m in MapTheme.Mode.entries) FilterChip(selected = m == mode, onClick = { MapTheme.set(context, m) }, label = { Text(m.label) })
        }
    }
}

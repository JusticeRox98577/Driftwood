package org.oceanlive.nova.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.ColorInversion

/** Says that Android's Color inversion is on, which spoils the car's cameras too, and switches it off. Nothing otherwise. */
@Composable
fun ColorInversionNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ColorInversion.watch(context) } }
    val on by ColorInversion.on.collectAsState()
    val kept by ColorInversion.kept.collectAsState()
    if (!on || kept) return
    val scope = rememberCoroutineScope()
    var why by remember { mutableStateOf<String?>(null) }
    Surface(modifier.widthIn(max = 640.dp).padding(horizontal = 16.dp), shape = RoundedCornerShape(18.dp),
        color = NovaColors.Panel.copy(alpha = 1f), border = BorderStroke(1.dp, NovaColors.Warn), shadowElevation = 6.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Color inversion is on", color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Secondary)
            Text(why ?: "Every color on the screen is flipped, on the backup camera too.", color = NovaColors.Ink, fontSize = NovaType.Secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    if (why != null) ColorInversion.openSettings(context)
                    else scope.launch { why = withContext(Dispatchers.IO) { ColorInversion.turnOff(context) } }
                }) { Text(if (why == null) "Turn off" else "Open Android's settings") }
                OutlinedButton(onClick = { ColorInversion.keep(context) }) { Text("Keep it") }
            }
        }
    }
}

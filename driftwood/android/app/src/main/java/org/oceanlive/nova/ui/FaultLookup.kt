package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.car.FaultDescriptions

/**
 * Settings, "Fault code descriptions": download Ocean Live's fault-code descriptions (car/FaultDescriptions.kt) and
 * look up a code by typing it. Driftwood does not read codes from the car; nothing here sends anything to the car.
 */
@Composable
fun FaultLookupSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var count by remember { mutableIntStateOf(FaultDescriptions.count) }
    var loading by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<FaultDescriptions.Fetch?>(null) }
    var code by rememberDraft("")
    LaunchedEffect(Unit) { count = withContext(Dispatchers.IO) { FaultDescriptions.load(context); FaultDescriptions.count } }

    Group(SettingsSection.FAULT_CODES) {
        Text("Type a fault code you saw (in Ocean Live, on the car's screen or on a service report) to see what it means, " +
            "likely causes and what to do. The descriptions are an optional download, kept on this box. Driftwood does " +
            "not read codes from the car.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !loading, onClick = {
                loading = true
                last = null
                scope.launch {
                    val r = withContext(Dispatchers.IO) { FaultDescriptions.download(context) }
                    last = r
                    count = FaultDescriptions.count
                    loading = false
                }
            }) { Text(if (count > 0) "Update descriptions" else "Get descriptions") }
            if (count > 0) OutlinedButton(enabled = !loading, onClick = {
                scope.launch { withContext(Dispatchers.IO) { FaultDescriptions.remove(context) }; count = 0; last = null }
            }) { Text("Remove") }
        }
        val status = when {
            loading -> "Downloading…"
            last is FaultDescriptions.Fetch.Unavailable -> "The fault descriptions aren't available yet."
            last is FaultDescriptions.Fetch.Failed -> "Couldn't download them. Check the internet connection and try again."
            count > 0 -> "Descriptions on this box: $count codes."
            else -> null
        }
        if (status != null) Text(status, color = if (last is FaultDescriptions.Fetch.Failed) NovaColors.Warn else NovaColors.Muted,
            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))

        if (count > 0) {
            OutlinedTextField(value = code, onValueChange = { code = it.take(12) }, singleLine = true,
                label = { Text("Fault code, e.g. P0A0D00") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            if (code.isNotBlank()) {
                val e = FaultDescriptions.lookup(code)
                when {
                    FaultDescriptions.normalize(code) == null ->
                        Text("A fault code is a letter (P, C, B or U) and 4 or 6 more characters.", color = NovaColors.Muted,
                            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
                    e == null ->
                        Text("No description for this code yet.", color = NovaColors.Muted, fontSize = NovaType.Secondary,
                            modifier = Modifier.padding(top = 6.dp))
                    else -> {
                        Text(e.name, fontSize = 20.sp, modifier = Modifier.padding(top = 8.dp))
                        if (e.module != null) Text("Module: ${e.module}", color = NovaColors.Muted, fontSize = NovaType.Secondary)
                        if (e.impact != null) Text(e.impact, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
                        if (e.causes.isNotEmpty()) Text("Likely causes:\n" + e.causes.joinToString("\n") { "• $it" },
                            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
                        if (e.steps.isNotEmpty()) Text("What to do:\n" + e.steps.joinToString("\n") { "• $it" },
                            fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
                        Text("Source: Ocean Live fault list", color = NovaColors.Dim, fontSize = NovaType.Secondary,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

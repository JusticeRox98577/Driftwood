package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import org.oceanlive.nova.ui.kit.OutlinedButton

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

    Group("Fault code descriptions") {
        SettingNote("Type a fault code you saw (in Ocean Live, on the car's screen or on a service report) to see what it means, " +
            "likely causes and what to do. The descriptions are an optional download, kept on this box. Driftwood does " +
            "not read codes from the car.", line = "Type a code you saw to read what it means")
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
        if (status != null) SettingStatus(status, Modifier.padding(top = 6.dp), if (last is FaultDescriptions.Fetch.Failed) NovaColors.Warn else NovaColors.Muted)

        if (count > 0) {
            OutlinedTextField(value = code, onValueChange = { code = it.take(12) }, singleLine = true,
                label = { Text("Fault code, e.g. P0A0D00") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            if (code.isNotBlank()) {
                val e = FaultDescriptions.lookup(code)
                when {
                    FaultDescriptions.normalize(code) == null ->
                        SettingStatus("A fault code is a letter (P, C, B or U) and 4 or 6 more characters.", Modifier.padding(top = 6.dp))
                    e == null ->
                        SettingStatus("No description for this code yet.", Modifier.padding(top = 6.dp))
                    else -> {
                        SettingTitle(e.name, Modifier.padding(top = 8.dp), 20.sp)
                        if (e.module != null) SettingStatus("Module: ${e.module}")
                        if (e.impact != null) SettingStatus(e.impact, Modifier.padding(top = 4.dp), NovaColors.Ink)
                        if (e.causes.isNotEmpty()) SettingStatus("Likely causes:\n" + e.causes.joinToString("\n") { "• $it" }, Modifier.padding(top = 6.dp), NovaColors.Ink)
                        if (e.steps.isNotEmpty()) SettingStatus("What to do:\n" + e.steps.joinToString("\n") { "• $it" }, Modifier.padding(top = 6.dp), NovaColors.Ink)
                        Text("Source: Ocean Live fault list", color = NovaColors.Dim, fontSize = NovaType.Secondary,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalCatalog
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Developer tools, "Car data (VHAL)": the owner's VHAL bridge (icc/VhalBridge.kt). Whether it answers, and
 * the properties of [VhalProps] by category with their live values: a tap reads one, "Live" reads the rows on screen
 * every 2 s (the bridge keeps it to ~20 reads a second). "Copy" puts the values read so far on the clipboard, to
 * share. The head unit's own commands (VhalBridge.WriteRules.writable) have a "Set" button: the value is typed, then
 * confirmed, and only sent in Park. Only built while the section is open; without the bridge it says so and reads nothing.
 */
@Composable
fun VhalSettings() {
    Group("Car data (VHAL)") {
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboardManager.current
        var answers by remember { mutableStateOf(VhalBridge.availableCached()) }
        var checking by remember { mutableStateOf(false) }
        fun check(again: Boolean) {
            checking = true
            scope.launch {
                answers = withContext(Dispatchers.IO) { if (again) VhalBridge.recheck(); VhalBridge.available() }
                checking = false
            }
        }
        LaunchedEffect(Unit) { check(false) }

        Text("The car's own property values through the VHAL bridge, if this car has it. Head-unit commands can be " +
            "set in Park (each one confirmed). Meanings are unconfirmed until checked on the car.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    checking || answers == null -> "Checking…"
                    answers == true -> "Bridge answers (${VhalBridge.HOST}:${VhalBridge.PORT})"
                    else -> "No VHAL bridge on this car"
                },
                fontSize = 18.sp, modifier = Modifier.weight(1f),
                color = if (answers == true) NovaColors.Good else NovaColors.Ink,
            )
            OutlinedButton(onClick = { check(true) }, enabled = !checking) { Text("Check again") }
        }
        if (answers != true) return@Group

        var query by remember { mutableStateOf("") }
        var category by remember { mutableStateOf<String?>(null) }
        var live by remember { mutableStateOf(false) }
        var copied by remember { mutableStateOf("") }
        val values = remember { mutableStateMapOf<String, String>() }
        val shown = remember(query, category) { VhalCatalog.filter(query, category) }
        val list = rememberLazyListState()
        var setting by remember { mutableStateOf<VhalProps.Prop?>(null) }
        var setText by remember { mutableStateOf("") }
        var setResult by remember { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }
        var writableOnly by remember { mutableStateOf(false) }
        val rows = remember(shown, writableOnly) { if (writableOnly) shown.filter(VhalBridge.WriteRules::writable) else shown }

        setting?.let { p ->
            val problem = if (setText.isBlank() || VhalBridge.WriteRules.value(p, setText) != null) null
                else if (p.t == "F") "A number from -100 to 1000" else "A whole number from 0 to 65535"
            // An inline panel, not a dialog: this screen can be hosted outside an activity, where a dialog crashes.
            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text("Set ${p.name.removePrefix("FISKER_")}", fontSize = 18.sp, color = NovaColors.Ink)
                Text("Current: ${values[p.name]?.let(VhalCatalog::shown) ?: "not read"}. Sent to the car only in Park. " +
                    "Check what the value means first: a wrong one can change a car setting.",
                    fontSize = NovaType.Secondary, color = NovaColors.Muted)
                OutlinedTextField(value = setText, onValueChange = { setText = it.take(12) }, singleLine = true,
                    label = { Text(if (p.t == "F") "Number" else "Whole number") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                if (problem != null) Text(problem, color = NovaColors.Warn, fontSize = NovaType.Secondary)
                if (setResult.isNotEmpty()) Text(setResult, fontSize = NovaType.Secondary,
                    color = if (setResult.startsWith("ERR")) NovaColors.Warn else NovaColors.Good)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !sending && setText.isNotBlank() && problem == null, onClick = {
                        sending = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { VhalBridge.writeProp(p, setText) }
                            setResult = r.text()
                            sending = false
                        }
                    }) { Text(if (sending) "Sending…" else "Send to car") }
                    OutlinedButton(enabled = !sending, onClick = { setting = null }) { Text("Close") }
                }
            }
        }

        OutlinedTextField(value = query, onValueChange = { query = it.take(60) }, singleLine = true,
            label = { Text("Search name or id") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf<String?>(null) + VhalCatalog.categories).forEach { c ->
                val label = c ?: "All"
                if (c == category) Button(onClick = { category = c }) { Text(label) }
                else OutlinedButton(onClick = { category = c }) { Text(label) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${rows.size} properties", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.weight(1f))
            RowTitle("Settable", fontSize = NovaType.Secondary, modifier = Modifier.padding(end = 8.dp))
            NovaSwitch(checked = writableOnly, onCheckedChange = { writableOnly = it })
            Spacer(Modifier.width(12.dp))
            RowTitle("Live (2 s)", fontSize = NovaType.Secondary, modifier = Modifier.padding(end = 8.dp))
            NovaSwitch(checked = live, onCheckedChange = { live = it })
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                val text = VhalCatalog.snapshot(rows, values, "Driftwood VHAL values")
                clipboard.setText(AnnotatedString(text))
                copied = "Copied ${VhalCatalog.withValues(rows, values).size} values"
            }) { Text("Copy values") }
            if (copied.isNotEmpty()) Text(copied, color = NovaColors.Muted, fontSize = NovaType.Secondary,
                modifier = Modifier.padding(start = 8.dp))
        }

        // Live: the rows on screen only, every 2 s; the bridge paces the reads (~20 a second at most).
        WhileShown(live, rows) {
            while (live) {
                val visible = list.layoutInfo.visibleItemsInfo.mapNotNull { info -> rows.getOrNull(info.index) }
                    .filter { !VhalCatalog.refused(values[it.name]) }       // commands can't be read: not every 2 s
                for (p in visible) values[p.name] = withContext(Dispatchers.IO) { VhalBridge.read(p).text() }
                delay(bridgeWait(2000))
            }
        }

        LazyColumn(state = list, modifier = Modifier.fillMaxWidth().height(440.dp).padding(top = 6.dp)) {
            items(rows, key = { it.name }) { p ->
                Row(Modifier.fillMaxWidth().press {
                    scope.launch { values[p.name] = VhalCatalog.PENDING; values[p.name] = withContext(Dispatchers.IO) { VhalBridge.read(p).text() } }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name.removePrefix("FISKER_"), fontSize = NovaType.Secondary, color = NovaColors.Ink)
                        Text("${p.hex} · ${p.t}${if (p.global) "" else " · zoned"} · ${p.category}",
                            fontSize = NovaType.Caption, color = NovaColors.Dim)
                    }
                    Text(values[p.name]?.let(VhalCatalog::shown) ?: "tap to read", fontFamily = FontFamily.Monospace, fontSize = NovaType.Secondary,
                        color = if (values[p.name]?.startsWith("ERR") == true) NovaColors.Warn else NovaColors.Muted,
                        modifier = Modifier.padding(start = 8.dp))
                    if (VhalBridge.WriteRules.writable(p)) OutlinedButton(onClick = {
                        setting = p; setText = ""; setResult = ""
                    }, modifier = Modifier.padding(start = 8.dp)) { Text("Set") }
                }
            }
        }
    }
}

/** Developer tools, "Camera test" (icc/CameraTest.kt): one tap in Park, and what the car answered. */
@Composable
fun CameraTestSettings() {
    Group("Camera test") {
        val context = androidx.compose.ui.platform.LocalContext.current
        val scope = rememberCoroutineScope()
        val parked by rememberParked()
        var answer by remember { mutableStateOf<String?>(null) }
        var running by remember { mutableStateOf(false) }
        Text("Opens the left camera for a few seconds and says what the car answers. In Park only. The cameras don't need this test; it helps when they stay black.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Button(enabled = parked && !running, modifier = Modifier.padding(top = 8.dp), onClick = {
            running = true
            val tap = org.oceanlive.nova.icc.GatedWrites.tap("camera test")
            scope.launch {
                answer = withContext(Dispatchers.IO) { runCatching { org.oceanlive.nova.icc.CameraTest.run(context.applicationContext, tap) }.getOrElse { "It stopped: ${it.message}" } }
                running = false
            }
        }) { Text(if (running) "Testing…" else "Test the left camera", Modifier.settingsRow("Test the left camera")) }
        answer?.let { Text(it, modifier = Modifier.padding(top = 10.dp), fontSize = NovaType.Secondary, color = NovaColors.Ink) }
    }
}

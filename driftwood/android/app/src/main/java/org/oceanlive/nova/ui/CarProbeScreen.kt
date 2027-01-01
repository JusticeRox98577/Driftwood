package org.oceanlive.nova.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.icc.BootState
import org.oceanlive.nova.icc.CarProbe
import org.oceanlive.nova.ui.kit.Button

/** Settings, "Car probe": runs [CarProbe] on the head unit Nova is installed on (the Ocean's ICC) and
 *  shows where the report was saved. Read-only. */
@Composable
fun CarProbeSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(listOf<String>()) }
    var report by remember { mutableStateOf("") }
    var uploaded by remember { mutableStateOf("") }
    var uploading by remember { mutableStateOf(false) }

    fun send() {
        uploading = true; uploaded = "Uploading…"
        scope.launch {
            uploaded = withContext(Dispatchers.IO) { CarProbe.upload(report) }
            uploading = false
        }
    }

    fun start() {
        running = true; report = ""; saved = emptyList(); uploaded = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) { CarProbe.run(context) { s -> status = "Reading: $s" } }
            report = r
            saved = withContext(Dispatchers.IO) { CarProbe.save(context, r) }
            status = "Done: ${r.length / 1024} KB"
            running = false                         // sent only with the button: it lists the installed apps, too
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { start() }

    Group("Boot lock", open = true) {
        var boot by remember { mutableStateOf<BootState.Reading?>(null) }
        var sent by remember { mutableStateOf("") }
        androidx.compose.runtime.LaunchedEffect(Unit) { boot = withContext(Dispatchers.IO) { BootState.read() } }
        Text("Whether this car's bootloader accepts Android images that aren't the car maker's. Only reads.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        val r = boot
        if (r == null) Text("Checking…", fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
        else {
            val v = BootState.classify(r)
            Text(v.title, fontSize = 20.sp, modifier = Modifier.padding(top = 8.dp),
                color = when (v.lock) { BootState.Lock.UNLOCKED -> NovaColors.Good; BootState.Lock.LOCKED -> NovaColors.Ink; else -> NovaColors.Warn })
            Text(v.detail, color = NovaColors.Ink, fontSize = NovaType.Body)
            SelectionContainer {
                Text(BootState.format(r, v).lines().drop(2).joinToString("\n").trimEnd(), fontFamily = FontFamily.Monospace,
                    fontSize = NovaType.Secondary, color = NovaColors.Muted, modifier = Modifier.padding(top = 6.dp))
            }
            Button(onClick = {
                sent = "Sending…"
                scope.launch { sent = withContext(Dispatchers.IO) { CarProbe.upload("Nova Car Probe report (boot lock)\n" + BootState.format(r, v)) } }
            }, modifier = Modifier.padding(top = 8.dp)) { Text("Send result to Ocean Live") }
            if (sent.isNotEmpty()) Text(sent, color = if (sent.startsWith("Uploaded")) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
        }
    }

    Group("Back button") {
        Text(
            "A floating Back button over every app, for screens without Android's navigation bar. Tap: Back. " +
                "Hold: Home. Drag: move it. Turn on \"Driftwood back button\" in the page this opens.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary,
        )
        Row(Modifier.padding(top = 10.dp)) {
            Button(onClick = {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { RowTitle("Open Accessibility settings") }
        }
    }

    Group("System screens") {
        Text("Screens of the head unit that any app may open (from the car probe). Look only: nothing here is pressed for you.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        val screens = listOf(
            "Android settings" to "com.android.settings/com.android.settings.Settings",
            "Car settings" to "com.android.car.settings/com.android.car.settings.common.CarSettingActivity",
            "Engineering menu (Android)" to "com.android.car.engineering.menu/com.android.car.engineering.menu.common.EngineeringMenuActivity",
            "Engineering mode (Fisker)" to "com.harman.fisker.hmi.engineermode/com.harman.fisker.hmi.engineermode.MainActivity",
            "Harman apps" to "com.harman.apps/com.harman.apps.MainActivity",
            "Center display test" to "com.harman.fisker.diagnostics/com.harman.fisker.diagnostics.CIDDisplayActivity",
            "Touch bar display test" to "com.harman.fisker.diagnostics/com.harman.fisker.diagnostics.TouchBarDisplayActivity",
            "OTA installer (Fisker): look, don't install" to "com.fisker.fiskerotainstaller/com.fisker.fiskerotainstaller.MainActivity",
        )
        var opened by remember { mutableStateOf("") }
        screens.forEach { (label, component) ->
            org.oceanlive.nova.ui.kit.OutlinedButton(onClick = {
                opened = runCatching {
                    context.startActivity(android.content.Intent().setComponent(android.content.ComponentName.unflattenFromString(component))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); "Opened: $label"
                }.getOrElse { "Can't open $label: ${it.javaClass.simpleName}" }
            }, modifier = Modifier.padding(top = 6.dp)) { Text(label) }
        }
        if (opened.isNotEmpty()) Text(opened, color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }

    if (org.oceanlive.nova.OwnerPreview.untriedCommands) Group("Spotify test") {
        Text("Whether the car's Spotify lets Driftwood show its playlists. Only looks: nothing plays, and nothing is sent.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        var asking by remember { mutableStateOf(false) }
        var found by remember { mutableStateOf("") }
        Button(enabled = !asking, onClick = {
            asking = true; found = "Asking Spotify…"
            scope.launch {
                found = withContext(Dispatchers.IO) {
                    runCatching {
                        val f = org.oceanlive.nova.media.SpotifyTest.run(context)
                        android.util.Log.i(org.oceanlive.nova.media.SpotifyTest.TAG, org.oceanlive.nova.media.SpotifyTest.words(f, titles = false))
                        org.oceanlive.nova.media.SpotifyTest.words(f, titles = true)
                    }.getOrElse { "The test didn't work: ${it.javaClass.simpleName}" }
                }
                asking = false
            }
        }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Ask Spotify") }
        if (found.isNotEmpty()) Text(found, color = NovaColors.Ink, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
    }

    Group("Network check") {
        Text("This unit's addresses, whether ADB answers on it, and whether your computer is reachable from here.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        var target by remember { mutableStateOf("192.0.2.10") }
        var net by remember { mutableStateOf("") }
        var netReady by remember { mutableStateOf(false) }
        var netSent by remember { mutableStateOf("") }
        androidx.compose.material3.OutlinedTextField(value = target, onValueChange = { target = it.trim() },
            label = { Text("Your computer's address") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
        Button(onClick = {
            net = "Checking…"; netReady = false; netSent = ""
            scope.launch {
                net = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.NetCheck.run(target) }
                netReady = true
            }
        }, modifier = Modifier.padding(top = 8.dp)) { RowTitle("Run network check") }
        if (net.isNotEmpty()) SelectionContainer {
            Text(net, fontFamily = FontFamily.Monospace, fontSize = NovaType.Label, color = NovaColors.Ink, modifier = Modifier.padding(top = 6.dp))
        }
        // sent only when asked: the result shows this network's addresses
        if (netReady) Button(onClick = {
            netSent = "Sending…"
            val r = net
            // the answer holds the report's ID, to ask for it or to have it deleted
            scope.launch { netSent = withContext(Dispatchers.IO) { CarProbe.upload("Nova Car Probe report (network check)\n" + r) } }
        }, modifier = Modifier.padding(top = 8.dp)) { Text("Send result to Ocean Live") }
        if (netSent.isNotEmpty()) Text(netSent, color = if (netSent.startsWith("Uploaded")) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
    }

    Group("Car probe") {
        Text(
            "Lists what this head unit's car interface lets an app read (vehicle properties, sensors, services) and the " +
                "installed apps, and saves a report. It only reads; nothing is sent to the car. \"Send result to Ocean Live\" " +
                "then uploads the report to hardware.oceanlive.org.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary,
        )
        Row(Modifier.padding(top = 10.dp)) {
            Button(enabled = !running, onClick = {
                val missing = CarProbe.missingRuntimePermissions(context)
                if (missing.isEmpty()) start() else ask.launch(missing)
            }) { Text(if (running) "Running…" else "Run car probe") }
        }
        if (status.isNotEmpty()) Text(status, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
        if (uploaded.isNotEmpty()) Text(uploaded, color = if (uploaded.startsWith("Uploaded")) NovaColors.Good else NovaColors.Warn, fontSize = NovaType.Body)
        if (report.isNotEmpty() && !uploading && !uploaded.startsWith("Uploaded")) {
            Button(onClick = { send() }, modifier = Modifier.padding(top = 6.dp)) { Text(if (uploaded.isEmpty()) "Send result to Ocean Live" else "Upload again") }
        }
        saved.forEach { Text(it, color = if (it.startsWith("saved")) NovaColors.Good else NovaColors.Dim, fontSize = NovaType.Secondary) }
        if (report.isNotEmpty()) {
            LogText(report, 520.dp)
        }
    }
}

/**
 * A long command or report text in a scrolling box: line by line, only the lines in view laid out (one Text of a whole
 * dump, tens of thousands of characters, froze the screen for seconds). Very long lines are cut into pieces.
 */
@Composable
internal fun LogText(text: String, maxHeight: androidx.compose.ui.unit.Dp) {
    val lines = remember(text) { LogLines.of(text) }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight).padding(top = 8.dp)) {
            items(lines.size) { i -> Text(lines[i], fontFamily = FontFamily.Monospace, fontSize = NovaType.Caption, color = NovaColors.Ink) }
        }
    }
}

/** Pure: [LogText]'s lines. */
internal object LogLines {
    const val MAX_CHARS = 80_000
    const val PIECE = 400
    fun of(text: String): List<String> {
        val t = text.take(MAX_CHARS)
        val out = t.lineSequence().flatMap { l -> if (l.length <= PIECE) sequenceOf(l) else l.chunkedSequence(PIECE) }.toList()
        return if (text.length > t.length) out + "… (${text.length - t.length} more characters)" else out
    }
}

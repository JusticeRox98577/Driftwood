package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.icc.BackgroundClose
import org.oceanlive.nova.icc.BackgroundCloser
import org.oceanlive.nova.icc.StartWithCar

/**
 * Settings, "Close apps in the background" (head unit only; icc/BackgroundCloser.kt): on/off (off by default), the
 * delay, "Keep apps that are playing or navigating", and the owner's own exceptions, picked from the installed apps.
 */
@Composable
fun BackgroundCloseSettings() {
    val context = LocalContext.current
    val pm = context.packageManager
    var config by remember { mutableStateOf(BackgroundCloser.load(context)) }
    var picking by remember { mutableStateOf(false) }
    // the apps a timer could close at all (installed, with a screen; not Driftwood, the OTA updater or the car's own)
    // read off the main thread: each label comes from another app's APK (slow on the head unit); until then the
    // exceptions show their package names
    val apps by androidx.compose.runtime.produceState(emptyList<Pair<String, String>>()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            StartWithCar.launchable(pm).map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { !BackgroundClose.neverByName(it.first, context.packageName) }
                .sortedBy { it.second.lowercase() }
        }
    }
    val labels = remember(apps) { apps.toMap() }
    fun save(c: BackgroundClose.Config) { config = c; BackgroundCloser.save(context, c) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Close apps left in the background", fontSize = 20.sp)
            Text("An app you leave is closed once it has stayed in the background for the time below; switch back in time " +
                "and it stays open. Never closed: Driftwood, Fisker's OTA updater (it hosts the bridge), the home screen, " +
                "the keyboard, accessibility apps, the car's own and system apps, apps set to start with the car, and your " +
                "exceptions. Each close is noted in the Drive check log.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = config.on, onCheckedChange = { save(config.copy(on = it)) })
    }
    if (!config.on) return

    RowTitle("Close after", fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.padding(top = 12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (ms in BackgroundClose.DELAYS_MS) FilterChip(selected = config.delayMs == ms, onClick = { save(config.copy(delayMs = ms)) },
            label = { Text(BackgroundClose.delayLabel(ms)) })
    }

    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            RowTitle("Keep apps that are playing or navigating", fontSize = NovaType.Body)
            Text("Music or video playing, navigation or another ongoing notification, or a phone call: the app stays open.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked = config.keepPlaying, onCheckedChange = { save(config.copy(keepPlaying = it)) })
    }

    RowTitle("Never close these apps", fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.padding(top = 12.dp))
    if (config.exceptions.isEmpty()) Text("None yet.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
    for (pkg in config.exceptions.sortedBy { (labels[it] ?: it).lowercase() }) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(labels[pkg] ?: pkg, fontSize = NovaType.Body, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { save(config.copy(exceptions = config.exceptions - pkg)) }) { Text("Remove") }
        }
    }
    if (config.exceptions.size < BackgroundClose.MAX_EXCEPTIONS)
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Add an app") }

    if (picking) NovaDialog(onDismissRequest = { picking = false }) {
        Column(Modifier.background(NovaColors.Panel.copy(alpha = 1f), rounded(28.dp)).padding(22.dp).heightIn(max = 620.dp)) {
            Text("Never close", fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = NovaColors.Ink)
            val choices = apps.filter { it.first !in config.exceptions }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (choices.isEmpty()) Text("No other apps to add.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
                for ((pkg, name) in choices) {
                    Text(name, fontSize = NovaType.Body, color = NovaColors.Ink, modifier = Modifier.fillMaxWidth()
                        .press { save(config.copy(exceptions = config.exceptions + pkg)); picking = false }
                        .padding(vertical = 12.dp))
                }
            }
            OutlinedButton(onClick = { picking = false }, modifier = Modifier.padding(top = 12.dp)) { Text("Cancel") }
        }
    }
}

package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import org.oceanlive.nova.ui.kit.OutlinedButton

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

    OnFirst(StockFirst.CLOSE) { SettingSwitch("Close apps left in the background", "An app you leave is closed once it has stayed in the background for the time below; switch back in time " +
        "and it stays open. Never closed: Driftwood, Fisker's OTA updater (it hosts the bridge), the home screen, " +
        "the keyboard, accessibility apps, the car's own and system apps, apps set to start with the car, and your " +
        "exceptions. Each close is noted in the Drive check log.", config.on, { save(config.copy(on = it)) },
        line = "Closes an app you left after a while", stockTitle = "Close apps in the background") }
    // where the first view has the switch, what follows is there while it is off too: a section is never just its name
    if (!config.on && !leftOut(StockFirst.CLOSE)) return

    OnFirst(StockFirst.CLOSE) {
        SettingPick("Close after", BackgroundClose.DELAYS_MS.map { BackgroundClose.delayLabel(it) }, BackgroundClose.DELAYS_MS.indexOfFirst { it == config.delayMs }, Modifier.padding(top = 12.dp)) {
            save(config.copy(delayMs = BackgroundClose.DELAYS_MS[it]))
        }
    }

    SettingSwitch("Keep apps that are playing or navigating", "Music or video playing, navigation or another ongoing notification, or a phone call: the app stays open.",
        config.keepPlaying, { save(config.copy(keepPlaying = it)) }, Modifier.padding(top = 12.dp), line = "Music, video, navigation and calls stay open", size = NovaType.Body)

    SettingTitle("Never close these apps", Modifier.padding(top = 12.dp))
    if (config.exceptions.isEmpty()) SettingStatus("None yet.")
    for (pkg in config.exceptions.sortedBy { (labels[it] ?: it).lowercase() }) {
        if (Stock.on) { StockListRow(labels[pkg] ?: pkg) { StockButton("Remove") { save(config.copy(exceptions = config.exceptions - pkg)) } }; continue }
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

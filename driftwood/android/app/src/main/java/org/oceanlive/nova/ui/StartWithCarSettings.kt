package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.BridgeSetup
import org.oceanlive.nova.icc.StartWithCar
import org.oceanlive.nova.ui.kit.FilterChip
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, "Start with the car" (icc/StartWithCar.kt): the installed apps in the order they start, each with
 * on/off, up/down, "In background" and "Show first". All off by default: the car starts as before.
 */
@Composable
fun StartWithCarSettings() {
    val context = LocalContext.current
    val pm = context.packageManager
    // read off the main thread: each label comes from another app's APK (slow on the head unit)
    val loaded by androidx.compose.runtime.produceState<List<Pair<String, String>>?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            StartWithCar.launchable(pm).filter { it.activityInfo.packageName != context.packageName }
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
        }
    }
    val apps = loaded ?: run {
        SettingStatus("Finding apps…")
        return
    }
    val labels = remember(apps) { apps.toMap() }
    var config by remember { mutableStateOf(StartWithCar.load(context)) }
    var note by remember { mutableStateOf<String?>(null) }
    val rows = StartWithCar.rows(config, apps.map { it.first }, context.packageName)
    fun save(c: StartWithCar.Config) {
        // the shown order is saved, so the off apps keep their place too
        val merged = StartWithCar.rows(c, apps.map { it.first }, context.packageName)
        val keep = c.copy(entries = StartWithCar.kept(StartWithCar.kept(merged, c.entries), config.entries))
        config = keep; StartWithCar.save(context, keep)
    }

    SettingNote("Apps that start when the car starts, top first, about 1.5 s apart, so they have their data when you switch to " +
        "them. Driftwood comes back to the front at the end, unless you pick another app to show first. Video apps start " +
        "in Park only. In background: the app's service where it has one, otherwise its screen opens for a moment.",
        line = "Top first. Video apps start in Park only")
    // Driftwood's own bridge: always here, whether or not the old bridge app is
    if (BridgeSetup.installed(context)) Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Car data bridge", fontSize = if (Stock.on) StockType.Body else NovaType.Body,
            color = if (StartWithCar.bridgeOn(config)) NovaColors.Ink else NovaColors.Muted,
            modifier = Modifier.weight(1f).padding(start = if (Stock.on) 10.dp else 0.dp))
        NovaSwitch(checked = StartWithCar.bridgeOn(config), onCheckedChange = { on -> save(StartWithCar.setOn(config, StartWithCar.BRIDGE, on)) })
    }
    val front = config.front?.takeIf { f -> rows.any { it.pkg == f } }
    SettingStatus("Shown first: " + (front?.let { labels[it] ?: it } ?: "Driftwood"), Modifier.padding(top = 8.dp), NovaColors.Ink, NovaType.Body)
    if (rows.isEmpty()) SettingStatus("No other apps installed.")
    for ((i, e) in rows.withIndex()) {
        Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(labels[e.pkg] ?: e.pkg, fontSize = if (Stock.on) StockType.Body else NovaType.Body, color = if (e.on) NovaColors.Ink else NovaColors.Muted,
                    modifier = Modifier.weight(1f).padding(start = if (Stock.on) 10.dp else 0.dp))
                // on Stock only an app that starts has a place to move (a list of plain names and switches else)
                if (!Stock.on || e.on) {
                    OutlinedButton(onClick = { save(config.copy(entries = StartWithCar.move(rows, e.pkg, up = true))) }, enabled = i > 0) { Text("↑") }
                    OutlinedButton(onClick = { save(config.copy(entries = StartWithCar.move(rows, e.pkg, up = false))) }, enabled = i < rows.lastIndex) { Text("↓") }
                }
                NovaSwitch(checked = e.on, onCheckedChange = { on -> save(StartWithCar.setOn(config.copy(entries = rows), e.pkg, on)) })
            }
            if (e.on) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = e.background && front != e.pkg, enabled = front != e.pkg, onClick = {
                    save(config.copy(entries = rows.map { if (it.pkg == e.pkg) it.copy(background = !it.background) else it }))
                }, label = { Text("In background") })
                FilterChip(selected = front == e.pkg, onClick = {
                    save(StartWithCar.setFront(config.copy(entries = rows), if (front == e.pkg) null else e.pkg))
                }, label = { Text("Show first") })
            }
        }
    }
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { note = StartWithCar.runNow(context) ?: "Starting the apps…" }) { RowTitle("Run now") }
        note?.let { SettingStatus(it, Modifier.padding(start = 12.dp)) }
    }
}

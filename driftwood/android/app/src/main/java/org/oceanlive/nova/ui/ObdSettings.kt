package org.oceanlive.nova.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.CarSource
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.Source
import org.oceanlive.nova.readsHeadUnit
import org.oceanlive.nova.readsObd
import org.oceanlive.nova.obd.AdapterHelp
import org.oceanlive.nova.obd.Battery
import org.oceanlive.nova.obd.DidSurvey
import org.oceanlive.nova.obd.FoundAdapter
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdStatus

/**
 * Settings on a box without Nova hardware: where the car data comes from (Demo car or OBD adapter; on the Ocean's ICC
 * also the car's own data, or both at once), and for the adapter a simple picker (paired and nearby adapters; the one
 * picked is remembered), the Bluetooth permission, and the battery size for the range estimate.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CarDataSettings(source: Source) {
    val context = LocalContext.current
    Group(SettingsSection.CAR_DATA) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // HeadUnit.available() looks a class up by name: once per opening, not on every recomposition
            val headUnit = remember { org.oceanlive.nova.icc.HeadUnit.available() }
            for (choice in CarSource.choices(hardware = false, headUnit = headUnit)) {
                FilterChip(selected = source == choice, onClick = { CarSource.choose(context, choice) }, label = { Text(CarSource.choiceName(choice)) })
            }
        }
        Text(
            carDataHelp(source),
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp),
        )
        if (source.readsObd) AdapterPicker()
        if (source.readsHeadUnit) {
            var status by remember { mutableStateOf("") }
            // built off the main thread; the state only changes when the line does
            WhileShown {
                while (true) {
                    status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { org.oceanlive.nova.icc.HeadUnit.logStatus() }
                    kotlinx.coroutines.delay(2000)
                }
            }
            Text(status, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

/** Pure: what Settings says about a car data choice. */
internal fun carDataHelp(source: Source): String = when (source) {
    Source.HEAD_UNIT ->
        "Reads speed, gear, odometer and ignition from this car's own screen computer (its Car API). " +
            "Battery, climate and the car maker's values are kept for the maker's own apps. Read-only."
    Source.OBD ->
        "Reads the battery, 12 V and more from a Bluetooth OBD adapter (such as a vLinker) in the car's OBD port. " +
            "Read-only: Driftwood never clears codes, restarts modules or changes anything in the car."
    Source.HEAD_UNIT_OBD ->
        "Reads the car's own data and a Bluetooth OBD adapter at the same time. The car's own value is used when it has one; " +
            "the adapter adds what it lacks (12 V, battery temperature and power) and fills in if the car's own data stops. " +
            "Values from the adapter say \"via OBD\". Both read-only, and the adapter still lets go so the car can sleep. " +
            "If the adapter isn't found, Driftwood tries it again now and then while the car is awake (briefly, so calls and CarPlay aren't disturbed)."
    else -> "Sample car data on the screens, for trying Driftwood. Nothing is read from or sent to a car, " +
        "and what waits for Park (video, games, browsers) stays closed."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdapterPicker() {
    val context = LocalContext.current
    val state by Obd.state.collectAsState()
    val found by Obd.found.collectAsState()
    var denied by remember { mutableStateOf(false) }
    var paired by remember { mutableStateOf(emptyList<FoundAdapter>()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Bonded devices and the permission/Bluetooth checks go through system services: read them off the main thread.
    fun recheck(then: () -> Unit = {}) = scope.launch {
        paired = withContext(Dispatchers.IO) { Obd.refreshChecks(); Obd.paired() }
        then()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        denied = !result.values.all { it }
        recheck { if (!denied) Obd.autoConnect() }
    }
    LaunchedEffect(Unit) { recheck() }
    // Leaving Settings ends a search, so nothing keeps listening in the background.
    DisposableEffect(Unit) { onDispose { Obd.cancelScan() } }

    Group(SettingsSection.ADAPTER) {
        when {
            state.needsPermission -> {
                Text("Driftwood needs the Nearby devices permission (Bluetooth) to find and talk to the adapter.", fontSize = NovaType.Body)
                if (denied) {
                    Text(
                        "Permission not given, so Driftwood can't use the adapter. If Android doesn't ask again, allow it in " +
                            "the box's Settings: Apps, Driftwood, Permissions, Nearby devices.",
                        color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { ask.launch(Obd.missingPermissions().toTypedArray()) }) { Text("Allow Bluetooth") }
                    if (denied) OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    }) { Text("Open app settings") }
                }
                return@Group
            }
            state.bluetoothOff -> {
                Text("Bluetooth is off on this box. Turn it on to use the adapter.", fontSize = NovaType.Body, color = NovaColors.Warn)
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text("Bluetooth settings") }
                    OutlinedButton(onClick = { recheck() }) { Text("Check again") }
                }
                return@Group
            }
        }

        // The saved adapter and what it's doing.
        val name = state.adapterName
        if (name != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, fontSize = 20.sp)
                    Text(
                        when (state.status) {
                            ObdStatus.Live -> "Connected, reading the car"
                            ObdStatus.Connecting -> "Connecting…"
                            ObdStatus.Reconnecting -> "Reconnecting…"
                            ObdStatus.Scanning -> "Looking for adapters…"
                            ObdStatus.Error -> "Not connected"
                            ObdStatus.Idle -> if (state.resting) "Stopped so the car can sleep" else "Not connected"
                        },
                        color = if (state.status == ObdStatus.Live) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary,
                    )
                }
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.status == ObdStatus.Live || state.status == ObdStatus.Connecting || state.status == ObdStatus.Reconnecting) {
                    OutlinedButton(onClick = { Obd.disconnect() }) { Text("Disconnect") }
                } else {
                    Button(onClick = { Obd.connectSaved() }) { Text("Connect") }
                }
                OutlinedButton(onClick = { Obd.forgetAdapter() }) { Text("Forget") }
            }
            if (state.status == ObdStatus.Live) {
                val ms by Obd.moduleScan.collectAsState()
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ms.running) OutlinedButton(onClick = { Obd.stopFindModules() }) { Text("Stop") }
                    else OutlinedButton(onClick = { Obd.findModules() }) { RowTitle("Find modules (read-only)") }
                }
                if (ms.progress.isNotEmpty()) Text(liveNumbers(ms.progress), color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
                ms.found.forEach { m ->
                    Text("${m.request} → ${m.response}: ${m.name ?: "?"}" + (m.partNumber?.let { " · $it" } ?: "") + (m.software?.let { " · sw $it" } ?: ""),
                        fontSize = NovaType.Body, modifier = Modifier.padding(top = 4.dp))
                }
                SurveyPanel(findRunning = ms.running)
            }
        } else {
            Text("No adapter chosen yet. Plug it into the car's OBD port, then find it below.", fontSize = NovaType.Body)
        }
        state.message?.let { Text(it, color = NovaColors.Warn, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp)) }
        state.movedAdapter?.let { moved ->
            Text("Found ${moved.name} nearby at a new Bluetooth address. Use it only if it's the adapter in your car.",
                fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { Obd.useMovedAdapter() }) { Text("Use it") }
                OutlinedButton(onClick = { Obd.dismissMovedAdapter() }) { Text("Not now") }
            }
        }

        // Picking one: the box's paired adapters, then whatever a search finds.
        RowTitle("Choose an adapter", fontSize = 20.sp, modifier = Modifier.padding(top = 18.dp))
        val scanning = state.status == ObdStatus.Scanning
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (scanning) OutlinedButton(onClick = { Obd.cancelScan() }) { Text("Stop looking") }
            else OutlinedButton(onClick = { scope.launch { paired = withContext(Dispatchers.IO) { Obd.paired() }; Obd.scan() } }) { Text("Find adapters") }
        }
        if (scanning) {
            Text("Looking for adapters… ${AdapterHelp.SCAN_HINT} ${AdapterHelp.SCAN_HINT_ASLEEP}", color = NovaColors.Muted, fontSize = NovaType.Secondary,
                modifier = Modifier.padding(top = 8.dp))
        }
        val list = (paired + found.filterNot { f -> paired.any { it.address == f.address } })
        for (a in list) AdapterRow(a, chosen = a.address == state.adapterAddress) {
            Obd.connect(a.address, a.name)     // ends the search too (cancelScan first would connect the saved adapter in between)
        }
        if (list.isEmpty() && !scanning) {
            Text("Bluetooth LE adapters such as vLinker MC+ or OBDLink CX work. Classic-only (SPP) adapters don't.",
                color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))
        }
    }

    Group(SettingsSection.OBD_BATTERY) {
        val prefs = remember { Prefs(context) }
        var battery by remember { mutableStateOf(Battery.of(prefs.obdBattery)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (b in Battery.entries) {
                FilterChip(selected = battery == b, onClick = { battery = b; prefs.obdBattery = b.id; Obd.refresh() }, label = { Text(b.label) })
            }
        }
        Text(
            "The range is an estimate from the battery level (about 210 Wh per km), shown with ≈. " +
                "Driftwood reads only while the car is awake and stops when it sleeps, or after 10 minutes parked with Driftwood in the " +
                "background, so the adapter doesn't keep the car awake. It connects to the adapter again by itself when the car wakes, " +
                "Driftwood comes back on screen or Bluetooth is turned on, and keeps trying while the car is awake. " +
                "An adapter left plugged in still draws a little from the 12 V battery.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * "Survey values": reads every DID in a few ranges from the chosen modules (read-only, parked only), then uploads
 * the report so the rest of the car can be mapped. Obd.startSurvey does the work; DidSurvey has the pure parts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurveyPanel(findRunning: Boolean) {
    val context = LocalContext.current
    val sv by Obd.survey.collectAsState()
    val ms by Obd.moduleScan.collectAsState()
    val candidates = remember(ms.found) { Obd.surveyCandidates() }
    var selected by remember(candidates) { mutableStateOf(candidates.map { it.request }.toSet()) }
    var ranges by remember { mutableStateOf(DidSurvey.DEFAULT_RANGES) }
    var parked by remember { mutableStateOf(false) }

    RowTitle("Survey values", fontSize = 20.sp, modifier = Modifier.padding(top = 18.dp))
    Text("Reads every value in these ranges from the chosen modules so more of the car can be shown. Read-only (it only " +
        "asks, with ReadDataByIdentifier) and only while parked. Driftwood's own readings pause meanwhile. It can take several " +
        "minutes per module; Stop ends it at any time.", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
    if (!sv.running) {
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in candidates) {
                FilterChip(selected = m.request in selected, onClick = {
                    selected = if (m.request in selected) selected - m.request else selected + m.request
                }, label = { Text("${m.request} ${m.name}".trim()) })
            }
        }
        // Kept exactly as typed (changing it here would reset the keyboard's word); the keyboard offers capitals and
        // the ranges are upper-cased when the survey starts (DidSurvey reads either case).
        OutlinedTextField(ranges, { ranges = it }, label = { Text("DID ranges") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Characters),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = parked, onCheckedChange = { parked = it })
            Text("The car is parked (in P)", fontSize = NovaType.Body)
        }
    }
    if (!sv.running && sv.report != null) Text("Send survey report sends the raw values, the control units' names and the Driftwood version to " +
        "Ocean Live, where only the developer can read them. The VIN, serial numbers and keys are taken out where Driftwood knows them. " +
        "More at oceanlive.org/privacy.", color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sv.running) OutlinedButton(onClick = { Obd.stopSurvey() }) { Text("Stop") }
        else OutlinedButton(enabled = !findRunning, onClick = {
            Obd.startSurvey(candidates.filter { it.request in selected }, ranges.uppercase(), parked,
                header = listOf("app: " + org.oceanlive.nova.BuildConfigInfo.version(context)))
        }) { Text("Survey values (read-only, parked)") }
        if (!sv.running && sv.report != null) {
            Button(enabled = !sv.uploading, onClick = { Obd.sendSurveyReport() }) { Text(if (sv.uploading) "Sending…" else "Send survey report") }
        }
    }
    if (sv.progress.isNotEmpty()) Text(liveNumbers(sv.progress), color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 6.dp))
    sv.uploadResult?.let { Text(it, fontSize = NovaType.Body, modifier = Modifier.padding(top = 4.dp)) }
    sv.modules.forEach { m ->
        Text("${m.module}: ${m.values} value(s), ${m.refused} refused" + if (m.skipped) ", stopped answering" else "",
            fontSize = NovaType.Body, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun AdapterRow(a: FoundAdapter, chosen: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).glass(rounded(16.dp), NovaColors.GlassDark).press { onPick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(a.name, fontSize = NovaType.Body, fontWeight = if (AdapterHelp.looksLikeObd(a.name)) FontWeight.SemiBold else FontWeight.Normal)
            Text(a.address + if (a.paired) " · paired" else "", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        Text(if (chosen) "Chosen" else "Connect", color = if (chosen) NovaColors.Good else NovaColors.Cyan, fontSize = NovaType.Body)
    }
}

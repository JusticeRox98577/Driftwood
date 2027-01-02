package org.oceanlive.nova.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.EnergyBackup
import org.oceanlive.nova.car.TripLog
import org.oceanlive.nova.car.TripStore

/** Scoped document access only. After uninstall Android needs the owner to pick a folder again. */
@Composable
internal fun EnergyFiles() {
    if (LocalInspectionMode.current || LocalActivityResultRegistryOwner.current == null) return
    val context = LocalContext.current.applicationContext
    val busy by EnergyBackup.busy.collectAsState()
    val automatic by EnergyBackup.automatic.collectAsState()
    val message by EnergyBackup.status.collectAsState()
    val state by Hub.state.collectAsState()
    val icc = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val parked = !icc || Driving.parked(state.vehicle)
    val ink = if (Stock.on) Stock.colours.ink else NovaColors.Ink
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) EnergyBackup.enable(context,it)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) EnergyBackup.restore(context,it)
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        if (it != null) EnergyBackup.csv(context,it)
    }
    fun pick(action: () -> Unit) {
        runCatching(action).onFailure { EnergyBackup.status.value = "Android could not open the file picker." }
    }
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        EnergyLink(if (expanded) "Hide energy backups" else "Energy backups and CSV", ink) { expanded = !expanded }
        if (message.isNotEmpty()) Text(message, color = ink, fontSize = 18.sp)
        if (expanded) {
            Text("Backups include timestamps, custom trip names, charging locations you enter, whether a charge was at home, your electricity plan, costs and battery readings. Anyone with the file can read them. GPS routes are excluded.", color = ink, fontSize = 18.sp)
            Text("After reinstalling, restore a Driftwood-Energy .gz file first. Existing records win. Choose a dedicated folder to keep two automatic backups. Clearing local history leaves shared files in place.", color = ink, fontSize = 18.sp)
            when {
                !parked -> Text("Manage files in Park.",color = ink)
                busy || !TripLog.loaded -> Text("Working…",color = ink)
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        EnergyLink("Restore backup",ink) { pick { file.launch(arrayOf("*/*")) } }
                        EnergyLink("Export CSV",ink) { pick { csv.launch("Driftwood-Energy.csv") } }
                    }
                    if (automatic) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            EnergyLink("Back up now",ink) { EnergyBackup.saveNow(context) }
                            EnergyLink("Stop backups",ink) { EnergyBackup.disable(context) }
                        }
                    } else EnergyLink("Choose backup folder",ink) { pick { folder.launch(null) } }
                }
            }
        }
    }
}

/** Keep only the recent recorder window alive outside history pages. */
@Composable
internal fun energyRecords(expand: Boolean): TripStore.Data {
    val drives by TripLog.trips.collectAsState()
    val sessions by TripLog.charges.collectAsState()
    val revision by TripLog.archiveRevision.collectAsState()
    val recent = remember(drives,sessions) { TripStore.Data(drives,sessions) }
    if (!expand || !TripLog.loaded || LocalInspectionMode.current ||
        drives.size < TripStore.MAX_TRIPS && sessions.size < TripStore.MAX_CHARGES) return recent
    val full by produceState(recent, revision) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { TripLog.archive.history(recent = false) }.getOrElse {
                EnergyBackup.status.value = "Older records could not be loaded."
                recent
            }
        }
    }
    return full
}

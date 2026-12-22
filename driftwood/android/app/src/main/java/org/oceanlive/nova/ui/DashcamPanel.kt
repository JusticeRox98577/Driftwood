package org.oceanlive.nova.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.dashcam.DashcamPlan
import org.oceanlive.nova.dashcam.DashcamRecorder
import org.oceanlive.nova.dashcam.DashcamService
import org.oceanlive.nova.dashcam.DashcamSettings
import org.oceanlive.nova.dashcam.DashcamStore

/**
 * With Developer options off the dashcam is off and its settings are gone, but the loop it recorded to the car's own
 * storage stays: this keeps the button that deletes it, for as long as there is something to delete.
 */
@Composable
fun DashcamLeftover() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { DashcamStore(context) }
    var loopMb by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(Unit) { loopMb = withContext(Dispatchers.IO) { store.internalLoopBytes() / 1_000_000 } }
    if (loopMb > 0) Group("Dashcam (test)") {
        Text("The dashcam is off, but the clips of its loop are still in the car's own storage.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        OutlinedButton(onClick = {
            scope.launch { loopMb = withContext(Dispatchers.IO) { store.clearInternalLoop(); store.internalLoopBytes() / 1_000_000 } }
        }, modifier = Modifier.padding(top = 8.dp)) { Text("Delete the loop ($loopMb MB)") }
    }
}

/** Settings, "Dashcam": records the car's camera to a USB stick in a loop (dashcam/). ICC only. */
@Composable
fun DashcamPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { DashcamStore(context) }
    var on by remember { mutableStateOf(DashcamSettings.enabled(context)) }
    var tree by remember { mutableStateOf(store.treeUri) }
    var clip by remember { mutableStateOf(DashcamSettings.clipMinutes(context)) }
    var storage by remember { mutableStateOf(DashcamSettings.storage(context)) }
    var loopGb by remember { mutableStateOf(DashcamSettings.loopGb(context)) }
    var camera by remember { mutableStateOf(DashcamSettings.camera(context)) }
    var cams by remember { mutableStateOf(emptyList<DashcamPlan.Cam>()) }
    var note by remember { mutableStateOf("") }
    val status by DashcamSettings.status.collectAsState()
    val saved by DashcamRecorder.lastSave.collectAsState()

    fun hasCamera() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    fun refreshCams() { scope.launch { cams = withContext(Dispatchers.IO) { if (hasCamera()) DashcamRecorder.cameras(context) else emptyList() } } }
    fun restart() { if (on) DashcamService.send(context, DashcamService.ACTION_RESTART) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { store.setTree(uri); tree = uri; restart() }
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) {
            // On the ICC Android's permission dialog may be missing: grant it over the car's own ADB instead.
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { org.oceanlive.nova.icc.LocalAdb.exec("pm grant ${context.packageName} android.permission.CAMERA", 15_000) }
                }
                note = if (hasCamera()) "" else "Driftwood couldn't get the camera permission"
                refreshCams(); DashcamService.startIfEnabled(context); restart()
            }
        } else { refreshCams(); DashcamService.startIfEnabled(context); restart() }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { refreshCams() }

    Text("Records the car's camera in a loop, to the car's own storage or a USB stick: short clips, oldest deleted first. No sound, nothing on " +
        "screen. Only in Drive. Check your local rules on dashcams before you turn it on.",
        color = NovaColors.Muted, fontSize = NovaType.Secondary)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Record", fontSize = 20.sp, modifier = Modifier.weight(1f))
        NovaSwitch(checked = on, onCheckedChange = { v ->
            on = v; DashcamSettings.setEnabled(context, v)
            if (v) { if (!hasCamera()) askCamera.launch(Manifest.permission.CAMERA) else DashcamService.startIfEnabled(context) }
            else DashcamService.send(context, DashcamService.ACTION_STOP)
        })
    }
    Text(status, color = if (status.startsWith("Recording")) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
    if (note.isNotEmpty()) Text(note, color = NovaColors.Warn, fontSize = NovaType.Body)
    if (saved.isNotEmpty()) Text("$saved (in \"${DashcamStore.BASE}/${DashcamStore.SAVED}\")", color = NovaColors.Good, fontSize = NovaType.Body)

    Text("Record to", fontSize = NovaType.Body, modifier = Modifier.padding(top = 10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(DashcamSettings.Storage.INTERNAL to "Car's storage", DashcamSettings.Storage.USB to "USB stick").forEach { (s, label) ->
            FilterChip(selected = storage == s, onClick = {
                if (storage == DashcamSettings.Storage.INTERNAL && s == DashcamSettings.Storage.USB)
                    scope.launch(Dispatchers.IO) { store.clearInternalLoop() }   // don't leave the loop on the car's storage
                storage = s; DashcamSettings.setStorage(context, s); loopGb = DashcamSettings.loopGb(context); restart()
            }, label = { Text(label) })
        }
    }
    if (storage == DashcamSettings.Storage.INTERNAL) {
        Text("Clips go to Driftwood's folder on the car (Android/data/org.oceanlive.nova/files/${DashcamStore.BASE}). The loop " +
            "stays small and recording pauses if the car has under ${DashcamSettings.INTERNAL_RESERVE_BYTES / (1024L * 1024 * 1024)} GB " +
            "free. Uninstalling Driftwood deletes them.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        var savedMb by remember { mutableStateOf(-1L) }
        var loopMb by remember { mutableStateOf(-1L) }
        var confirmDelete by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(saved) { savedMb = withContext(Dispatchers.IO) { store.internalSavedBytes() / 1_000_000 } }
        // Switched off, the loop stays on the car until it is deleted here.
        androidx.compose.runtime.LaunchedEffect(on, status) { loopMb = if (on) -1L else withContext(Dispatchers.IO) { store.internalLoopBytes() / 1_000_000 } }
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (on) OutlinedButton(onClick = { DashcamService.send(context, DashcamService.ACTION_SAVE); note = "" }) { Text("Save last minute") }
            if (savedMb > 0) OutlinedButton(onClick = {
                if (!confirmDelete) { confirmDelete = true; note = "Tap again to delete all saved clips ($savedMb MB). Copy them off first." }
                else scope.launch {
                    val n = withContext(Dispatchers.IO) { store.clearInternalSaved() }
                    confirmDelete = false; note = "Deleted $n saved clip${if (n == 1) "" else "s"}"
                    savedMb = withContext(Dispatchers.IO) { store.internalSavedBytes() / 1_000_000 }
                }
            }) { Text(if (confirmDelete) "Tap to confirm" else "Delete saved ($savedMb MB)") }
            if (!on && loopMb > 0) OutlinedButton(onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { store.clearInternalLoop() }
                    loopMb = withContext(Dispatchers.IO) { store.internalLoopBytes() / 1_000_000 }
                    note = "The loop's clips are deleted. Saved clips are kept."
                }
            }) { Text("Delete the loop ($loopMb MB)") }
        }
    } else {
        Text(if (tree == null) "No USB stick chosen" else "USB stick: ${tree?.lastPathSegment ?: ""}",
            fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { runCatching { pick.launch(null) }.onFailure { note = "This head unit has no folder picker" } }) {
                Text(if (tree == null) "Choose the USB stick" else "Change")
            }
            if (on) OutlinedButton(onClick = {
                DashcamService.send(context, DashcamService.ACTION_SAVE)
                note = ""
            }) { Text("Save last minute") }
        }
        Text("Clips go to \"${DashcamStore.BASE}/${DashcamStore.LOOP}\". Use a high-endurance stick, formatted exFAT.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
    }

    Text("Clip length", fontSize = NovaType.Body, modifier = Modifier.padding(top = 10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DashcamPlan.CLIP_MINUTES.forEach { m ->
            FilterChip(selected = clip == m, onClick = { clip = m; DashcamSettings.setClipMinutes(context, m); restart() },
                label = { Text("$m min") })
        }
    }
    Text("Space for the loop", fontSize = NovaType.Body, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DashcamSettings.loopGbChoices(context).forEach { gb ->
            FilterChip(selected = loopGb == gb, onClick = { loopGb = gb; DashcamSettings.setLoopGb(context, gb) },
                label = { Text("$gb GB") })
        }
    }
    Column(Modifier.padding(top = 6.dp)) {
        Text("Camera", fontSize = NovaType.Body)
        if (cams.isEmpty()) Text(if (hasCamera()) "No camera found on this head unit" else "Turn on Record to look for cameras",
            color = NovaColors.Muted, fontSize = NovaType.Secondary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val auto = DashcamPlan.pickCamera(cams, null)?.id
            cams.forEach { c ->
                val facing = when (c.facing) { DashcamPlan.FACING_FRONT -> "front"; DashcamPlan.FACING_BACK -> "back"; DashcamPlan.FACING_EXTERNAL -> "external"; else -> "?" }
                val best = DashcamPlan.pickSize(c.sizes)?.let { "${it.first}x${it.second}" } ?: "no video sizes"
                FilterChip(selected = (camera ?: auto) == c.id,
                    onClick = { camera = c.id; DashcamSettings.setCamera(context, c.id); restart() },
                    label = { Text("${c.id} · $facing · $best") })
            }
        }
    }
}

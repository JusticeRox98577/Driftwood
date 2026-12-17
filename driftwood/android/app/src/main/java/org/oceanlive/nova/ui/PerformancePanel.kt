package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.perf.Perf
import org.oceanlive.nova.perf.PerfMath

/**
 * Settings, Developer tools, Performance (docs/speed-plan.md, section 5): how fast Nova starts, how smoothly it draws,
 * how much memory it uses and how big it is, measured on the car itself. Built only while the page is open; the
 * numbers come from perf/Perf.kt. Each start is also logged once under the tag NovaPerf.
 */
@Composable
fun PerformancePanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    Group("Performance") {
        // ---- start ----
        val marks = Perf.marks
        val version = remember { Perf.version(context) }
        val history = remember { Perf.history(context) }
        Label("Start (process → first frame)")
        Mono(buildString {
            append("This start: ").append(marks.coldMs?.let { "$it ms" } ?: "not measured").append(", Home drawn at ")
                .append(marks.fullMs?.let { "$it ms" } ?: "–").append('\n')
            if (marks.processEarly) append("  (Driftwood's process was already running: counted from onCreate, not kept below)\n")
            for ((name, ms) in marks.phases()) append("  ").append(name).append(": ").append(ms?.let { "$it ms" } ?: "–").append('\n')
            append("Last starts (newest last): ")
            append(history.takeLast(10).joinToString(", ") { "${it.coldMs} ms" + if (it.version != version) " (v${it.version})" else "" }
                .ifEmpty { "none yet (kept a minute after Home is drawn)" })
            PerfMath.medianCold(history, version)?.let { append("\nMedian for this version: $it ms") }
        })

        // ---- frames ----
        var frames by remember { mutableStateOf(Perf.frameSummary()) }
        var keep by remember { mutableStateOf(Perf.keepMeasuring) }
        LaunchedEffect(Unit) { while (true) { frames = Perf.frameSummary(); delay(1000) } }
        Label("Frames (Driftwood's main screen)")
        Mono(frames.line() + if (Perf.measuring) "\nMeasuring now." else "\nNot measuring (only the first 3 minutes after a start, or with the switch on).")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NovaSwitch(keep, { keep = it; Perf.setKeepMeasuring(it) })
            Text("Keep measuring frames (go to Home for 30 s, then come back)", color = NovaColors.Ink, fontSize = NovaType.Body,
                modifier = Modifier.weight(1f))
        }
        val motion by Motion.flow(context, default = LocalHardware.current).collectAsState()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NovaSwitch(motion, { Motion.set(context, it) })
            Text("Motion effects (to compare with and without)", color = NovaColors.Ink, fontSize = NovaType.Body, modifier = Modifier.weight(1f))
        }
        var gfx by remember { mutableStateOf("") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedButton(onClick = { Perf.resetFrames(); frames = Perf.frameSummary() }) { Text("Reset frames") }
            OutlinedButton(onClick = {
                gfx = "Reading Android's frame stats…"
                scope.launch { gfx = adb("dumpsys gfxinfo ${context.packageName} | grep -E 'Total frames|Janky|percentile|Number '") }
            }) { Text("Android's frame stats") }
        }
        if (gfx.isNotEmpty()) Mono(gfx)

        // ---- memory ----
        var mem by remember { mutableStateOf<Perf.Memory?>(null) }
        LaunchedEffect(Unit) { while (true) { mem = withContext(Dispatchers.IO) { runCatching { Perf.memory(context) }.getOrNull() }; delay(5000) } }
        Label("Memory")
        Mono(mem?.let { m ->
            "Total (PSS) ${PerfMath.mbFromKb(m.pssKb)}: Java ${PerfMath.mbFromKb(m.javaKb)}, native ${PerfMath.mbFromKb(m.nativeKb)}, " +
                "graphics ${PerfMath.mbFromKb(m.graphicsKb)}, code ${PerfMath.mbFromKb(m.codeKb)}\n" +
                "The car has ${PerfMath.mbFromKb(m.systemAvailKb)} free" + if (m.systemLow) " (low on memory)" else ""
        } ?: "Reading…")

        // ---- sizes ----
        // read off the main thread: the voice model is a folder walk
        val bytes by produceState<Pair<Long?, Long?>?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { Perf.apkBytes(context) }.getOrNull() to runCatching { Perf.voiceModelBytes(context) }.getOrNull() }
        }
        Label("Size")
        Mono(bytes?.let { (apk, voice) -> "APK ${PerfMath.mb(apk)}, voice model ${PerfMath.mb(voice)}\n${Perf.abiLine(context)}" } ?: "Reading…")

        // ---- compile ----
        var compile by remember { mutableStateOf(compileNote(context)) }
        var compiling by remember { mutableStateOf(false) }
        // the compile loads the car's computer for minutes: only in Park
        val parked by remember { org.oceanlive.nova.Hub.state.map { org.oceanlive.nova.car.Driving.parked(it.vehicle) }.distinctUntilChanged() }
            .collectAsState(org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle))
        Label("Compiled ahead of time")
        Mono(compile)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !compiling, onClick = {
                compile = "Asking Android…"
                scope.launch {
                    val dump = adb("dumpsys package dexopt")
                    val pkg = context.packageName
                    compile = "Android says: ${PerfMath.compileFilter(dump, pkg) ?: "?"}" +
                        (PerfMath.compileReason(dump, pkg)?.let { " (reason: $it)" } ?: "") + "\n" + compileNote(context)
                }
            }) { Text("Check") }
            OutlinedButton(enabled = !compiling && parked && !org.oceanlive.nova.icc.Grants.compiling, onClick = {
                compiling = true; compile = "Compiling in the background (a few minutes; Driftwood keeps working)…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { org.oceanlive.nova.icc.Grants.compileFromPanel(context) }.getOrNull() }
                    compile = r?.note ?: "The car's ADB didn't answer."
                    compiling = false
                }
            }) { Text(if (parked) "Compile now" else "Compile now (in Park)") }
        }

        // ---- export ----
        val report = {
            PerfMath.logLine(version, Perf.marks, Perf.compiled(context), Perf.frameSummary(), mem?.pssKb, mem?.javaKb,
                mem?.nativeKb, mem?.graphicsKb, bytes?.first, bytes?.second)
        }
        var uploading by remember { mutableStateOf(false) }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Driftwood performance", report()))
                toast("Report copied")
            }) { Text("Copy report") }
            // Sends it to hardware.oceanlive.org with the car probe reports (POST /api/box/probe, which takes only
            // texts that start with its "Nova Car Probe report" line), so it can be read in /admin without copying.
            OutlinedButton(enabled = !uploading, onClick = {
                uploading = true
                val text = "Nova Car Probe report (Driftwood performance)\n" + report()
                scope.launch {
                    val r = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.CarProbe.upload(text) }
                    toast(if (r.startsWith("Uploaded: ")) "Report uploaded (" + r.removePrefix("Uploaded: ") + ")" else r)
                    uploading = false
                }
            }) { Text(if (uploading) "Uploading…" else "Upload report") }
        }
    }
}

private fun compileNote(context: android.content.Context): String {
    val p = context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE)
    val note = p.getString("compileNote", null) ?: "Not compiled by Driftwood yet"
    return "Last compile: $note" + if (Perf.compiled(context)) " (this version is done)" else ""
}

private suspend fun adb(command: String): String = withContext(Dispatchers.IO) {
    runCatching { org.oceanlive.nova.icc.LocalAdb.exec(command, 30_000).trim().ifEmpty { "(nothing)" } }.getOrElse { "Failed: ${it.message}" }
}

@Composable
private fun Mono(text: String) {
    SelectionContainer {
        Text(text, color = NovaColors.Muted, fontSize = NovaType.Secondary, fontFamily = FontFamily.Monospace, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
    }
}

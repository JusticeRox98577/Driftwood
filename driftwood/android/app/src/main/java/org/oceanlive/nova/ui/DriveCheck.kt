package org.oceanlive.nova.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import org.oceanlive.nova.BuildConfigInfo
import org.oceanlive.nova.Hub
import org.oceanlive.nova.icc.BackButtonService
import org.oceanlive.nova.icc.CarProbe
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.icc.DriveLog
import org.oceanlive.nova.icc.DriveOverlay
import org.oceanlive.nova.icc.Grants
import org.oceanlive.nova.icc.Setup
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.voice.MicMute
import org.oceanlive.nova.voice.MicTest
import org.oceanlive.nova.voice.VoiceEngine

/** One line of the Drive check: what it is, whether it is fine, and what to do if not. */
data class DriveCheckItem(val name: String, val ok: Boolean?, val value: String, val fix: String = "")

/**
 * Everything Nova needs to stay on screen (or hand over to CoastPlay) when the car leaves Park, in one place, plus the
 * last screen changes (app names, times, gear, speed). "Send report" uploads it (no VIN, location or account data) and shows
 * an ID to pass on.
 */
object DriveCheck {
    fun items(context: Context, adb: Boolean?): List<DriveCheckItem> {
        val gear = Hub.state.value.vehicle?.gear
        val coast = CoastPlaySwap.installed(context.packageManager)
        val coastVersion = coast?.let { runCatching { context.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() }
        val lockAt = DriveLog.lockSeenAt
        return listOfNotNull(
            DriveCheckItem("Driftwood buttons (Accessibility)", Setup.backButtonOn(context),
                if (Setup.backButtonOn(context)) "on" else "off", "Settings, Accessibility: switch on Driftwood's buttons service"),
            DriveCheckItem("Buttons service running", BackButtonService.isRunning(),
                if (BackButtonService.isRunning()) "yes" else "no", "Switch Driftwood's buttons off and on again in Accessibility"),
            DriveCheckItem("Keep Driftwood on screen in Drive", DriveOverlay.enabled(context),
                if (DriveOverlay.enabled(context)) "on" else "off", "Settings, Driftwood while driving: switch on \"Keep Driftwood on screen in Drive\""),
            DriveCheckItem("Driftwood is the home screen", Setup.novaIsHome(context),
                if (Setup.novaIsHome(context)) "yes" else "no", "Run the setup again (Show the tour again)"),
            DriveCheckItem("Gear reading", gearKnown(gear), gear?.takeIf { it != Gear.UNKNOWN }?.name ?: "none yet",
                "Driftwood needs the car's gear to know you left Park. Check car data permissions in the setup."),
            DriveCheckItem("Car logs readable", Setup.permissionsGranted(context),
                if (Setup.permissionsGranted(context)) "yes" else "no", "Run the setup again to grant Driftwood's permissions"),
            DriveCheckItem("Car's ADB", adb, when (adb) { null -> "checking…"; true -> "answers"; false -> "no answer" },
                "Some fixes need it; the drive overlay itself does not"),
            DriveCheckItem("Car's driving lock seen", if (lockAt > 0) true else null,
                if (lockAt > 0) "${DriveLog.lockClass} (${ago(lockAt)})" else "not yet (drive once, then check again)"),
            DriveCheckItem("Last overlay error", if (DriveLog.lastOverlayError == null) true else false,
                DriveLog.lastOverlayError ?: "none"),
            micItem(context),
            micMuteItem(context),
            DriveCheckItem("CoastPlay", if (coast != null) true else null, coast?.let { "$it $coastVersion" } ?: "not installed"),
            coast?.let {
                val can = CoastPlaySwap.canDrive(context.packageManager, it)
                DriveCheckItem("CoastPlay drive window", can, if (can) "supported" else "not in this CoastPlay build",
                    "Update CoastPlay; without it CoastPlay can't stay on screen while driving")
            },
            coast?.let {
                DriveCheckItem("Swap button", CoastPlaySwap.enabled(context), if (CoastPlaySwap.enabled(context)) "on" else "off",
                    "Open CoastPlay with the floating button that has its icon before driving, so Driftwood keeps it up in Drive")
            },
        )
    }

    /** Pure: the car's gear is really read (UNKNOWN is "no gear came", not a gear). */
    fun gearKnown(g: Gear?): Boolean = g != null && g != Gear.UNKNOWN

    fun report(context: Context, adb: Boolean?): String = buildString {
        appendLine("Nova Car Probe report: drive check")   // the server takes reports starting with this
        appendLine("Driftwood ${BuildConfigInfo.version(context)} (${BuildConfigInfo.versionCode(context)})")
        appendLine("Android ${Build.VERSION.RELEASE} / ${Build.DISPLAY} / ${Build.MODEL}")
        appendLine()
        items(context, adb).forEach { appendLine("${mark(it.ok)} ${it.name}: ${it.value}") }
        appendLine()
        appendLine("Recent screen changes:")
        DriveLog.recent().forEach { appendLine(it) }
        appendLine()
        appendLine("Freezes (what Driftwood was doing when its screen didn't answer):")
        appendLine(org.oceanlive.nova.FreezeWatch.read(context).ifEmpty { "none noted" })
    }

    /** Voice commands' microphone: the permission, then the last self-test (none yet: "Test microphone" below). */
    private fun micItem(context: Context): DriveCheckItem? {
        if (!VoicePrefs.enabled(context)) return null
        return micLine(Grants.micGranted(context), VoiceEngine.lastTest.value)
    }

    /** The car's microphone mute: "Microphone mute: muted by the car (Nova unmutes it while you talk)". */
    private fun micMuteItem(context: Context): DriveCheckItem? {
        if (!VoicePrefs.enabled(context)) return null
        val (ok, text) = MicMute.status(context)
        return muteLine(ok, text)
    }

    /** Pure: the mute line from MicMute.statusLine's (ok, text). */
    fun muteLine(ok: Boolean?, text: String) = DriveCheckItem("Microphone mute", ok, text,
        "Run Settings, Voice, \"Test microphone\" to see which paths carry sound, then send the report from the Drive check")

    /** Pure: the "Microphone" line from the permission and the last self-test. */
    fun micLine(granted: Boolean, test: MicTest?): DriveCheckItem = when {
        !granted -> DriveCheckItem("Microphone", false, "not allowed",
            "Settings, Voice: \"Grant it\" (or run the setup's Permissions step again)")
        test == null -> DriveCheckItem("Microphone", null, "allowed, not tested yet (tap \"Test microphone\")")
        else -> DriveCheckItem("Microphone", test.ok,
            test.message + if (test.source.isNotEmpty()) " (${VoiceUiText.micLevel(test.peakDb)}, ${test.source})" else "",
            "Another app (Alexa, a call) may hold the microphone; run Settings, Voice, \"Test microphone\" to try every path")
    }

    fun mark(ok: Boolean?) = when (ok) { true -> "✓"; false -> "✗"; null -> "–" }

    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60_000
        return if (m < 1) "just now" else if (m < 120) "$m min ago" else "${m / 60} h ago"
    }
}

/** How many of the Drive log's last lines the page lists (the report has all it keeps: DriveLog.MAX). */
private const val SHOWN_LINES = 40

@Composable
fun DriveCheckPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adb by remember { mutableStateOf<Boolean?>(null) }
    var tick by remember { mutableStateOf(0) }
    var sent by remember { mutableStateOf("") }
    var micTesting by remember { mutableStateOf(false) }
    // read off the main thread (permissions, packages, settings); the ADB line follows once it answered (up to 15 s)
    var items by remember { mutableStateOf<List<DriveCheckItem>>(emptyList()) }
    LaunchedEffect(tick) {
        items = withContext(Dispatchers.IO) { DriveCheck.items(context, adb) }
        val answers = withContext(Dispatchers.IO) { Setup.adbWorks() }
        adb = answers
        items = withContext(Dispatchers.IO) { DriveCheck.items(context, answers) }
    }
    Column {
        OutlinedButton(onClick = onBack, modifier = Modifier.padding(top = 12.dp)) { Text("‹  Back to settings") }
        Text("Drive check", fontSize = 26.sp, modifier = Modifier.padding(top = 12.dp))
        Text("What Driftwood needs to stay on screen when you leave Park. Drive once, come back here and send the report if " +
            "something doesn't work, or if Driftwood froze.", color = NovaColors.Muted, fontSize = NovaType.Secondary)
        items.forEach { i ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Text(DriveCheck.mark(i.ok), fontSize = 20.sp, color = if (i.ok == false) NovaColors.Warn else NovaColors.Cyan,
                    modifier = Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${i.name}: ${i.value}", fontSize = 18.sp)
                    if (i.ok == false && i.fix.isNotEmpty()) Text(i.fix, color = NovaColors.Muted, fontSize = NovaType.Secondary)
                }
            }
        }
        Row(Modifier.padding(top = 16.dp)) {
            OutlinedButton(onClick = { tick++ }, modifier = Modifier.padding(end = 12.dp)) { Text("Check again") }
            if (VoicePrefs.enabled(context)) OutlinedButton(enabled = !micTesting, modifier = Modifier.padding(end = 12.dp), onClick = {
                micTesting = true
                scope.launch { runCatching { VoiceEngine.selfTest(context) }; micTesting = false; tick++ }
            }) { Text(if (micTesting) "Say something…" else "Test microphone") }
            OutlinedButton(onClick = {
                sent = "Sending…"
                scope.launch { sent = withContext(Dispatchers.IO) { CarProbe.upload(DriveCheck.report(context, adb)) } }
            }) { Text("Send report") }
        }
        Text("Send report sends this to Ocean Live: the checks above, up to ${DriveLog.MAX} lines of the recent screen changes " +
            "(the newest $SHOWN_LINES are below) with the names of the apps that were opened, the times, the gear, the speed and any remote " +
            "diagnostics commands, the Driftwood and Android versions and screen model, and, if Driftwood froze, which part of it was busy. No VIN, location or account data.",
            color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 8.dp))
        if (sent.isNotEmpty()) Text(if (sent.startsWith("Uploaded")) "$sent  (give this ID to Ocean Live)" else sent, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
        Text("Recent screen changes", fontSize = 20.sp, modifier = Modifier.padding(top = 20.dp))
        DriveLog.recent().takeLast(SHOWN_LINES).reversed().forEach {
            Text(it, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

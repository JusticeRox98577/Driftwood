package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.voice.MicConfig
import org.oceanlive.nova.voice.MicExperiment
import org.oceanlive.nova.voice.MicReport
import org.oceanlive.nova.voice.MicStep
import org.oceanlive.nova.voice.VoiceCommands
import org.oceanlive.nova.voice.VoiceEngine
import org.oceanlive.nova.voice.VoiceModel
import org.oceanlive.nova.voice.VoiceState
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Voice: voice commands on or off, the speech model (download with progress, cancel, delete), the
 * microphone test, spoken replies, pausing music while listening, Nova's voice (natural voice online, or offline),
 * "Hey Nova" (opt-in) and what you can say. Without "Hey Nova", nothing listens until the mic is tapped; recognition
 * runs on the car.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun VoiceSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by VoiceEngine.state.collectAsState()
    // refresh checks the permission, the model's files and prefs: off the main thread
    LaunchedEffect(Unit) { VoiceUi.watch(context); withContext(Dispatchers.IO) { VoiceEngine.refresh(context) } }

    // file checks off the main thread; again whenever the engine moves (a download ends, the model is deleted)
    var ready by remember { mutableStateOf(false) }
    var sizeMb by remember { mutableStateOf(0) }
    var installedMb by remember { mutableStateOf(0) }
    var partialMb by remember { mutableStateOf(0) }
    // the microphone permission (a call into the system): read with the files, not on every recomposition
    var micAllowed by remember { mutableStateOf(true) }
    val stateKind = state::class
    LaunchedEffect(stateKind) {
        withContext(Dispatchers.IO) {
            val r = VoiceModel.isReady(context)
            val size = VoiceEngine.modelSizeMb(context)
            val inst = if (r) VoiceModel.installedMb(context) else 0
            val part = (VoiceModel.partialBytes(context) / (1024 * 1024)).toInt()
            val mic = VoiceEngine.hasPermission(context)
            withContext(Dispatchers.Main) { ready = r; sizeMb = size; installedMb = inst; partialMb = part; micAllowed = mic }
        }
    }

    Group("Voice") {
        val on = VoicePrefs.enabled(context)
        var wake by remember { mutableStateOf(org.oceanlive.nova.voice.WakeListener.enabled(context)) }   // "Hey Nova", below
        OnFirst(StockFirst.COMMANDS) { SwitchRow("Voice commands", VoiceUiText.commandsSub(on && wake), on) {
            VoicePrefs.setEnabled(context, it)
        } }
        val copilotStatus by org.oceanlive.nova.copilot.Copilot.status.collectAsState()
        // Declared here so the privacy line follows the "Natural voice" switch below at once.
        var natural by remember { mutableStateOf(org.oceanlive.nova.voice.CloudVoice.enabled(context)) }
        val naturalOn = natural && copilotStatus.ready
        // what is sent where: in every look
        SettingStatus(VoiceUiText.privacy(copilotStatus.ready, naturalOn), Modifier.padding(top = 4.dp, bottom = 8.dp), NovaColors.Good, NovaType.Body)

        // ---- the model
        SubTitle("Voice model")
        SettingStatus(when {
            state is VoiceState.Downloading -> "Downloading the English speech model. You can keep using Driftwood."
            ready -> "Installed${if (installedMb > 0) " ($installedMb MB)" else ""}. English (US), recognised on the car."
            else -> "Needed for voice commands: English (US), about $sizeMb MB, downloaded once from alphacephei.com over Wi-Fi or the hotspot."
        })
        val dl = state as? VoiceState.Downloading
        if (dl != null) {
            LinearProgressIndicator(
                progress = { dl.percent / 100f }, color = NovaColors.Cyan, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(8.dp),
            )
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                dl != null -> OutlinedButton(onClick = { VoiceEngine.cancelDownload() }) { Text(liveNumbers("Pause download (${dl.percent}%)")) }
                ready -> OutlinedButton(onClick = { VoiceEngine.deleteModel(context) }) { Text(VoiceUiText.modelButton(state, sizeMb, true)) }
                else -> Button(onClick = { VoiceEngine.downloadModel(context) }) { Text(VoiceUiText.modelButton(state, sizeMb, false, partialMb)) }
            }
            if (ready && on) Button(onClick = { VoiceUi.open(context) }) { Text("Try a command") }
        }
        (state as? VoiceState.Error)?.let { SettingStatus(it.message, Modifier.padding(top = 6.dp), NovaColors.Warn, NovaType.Body) }

        // ---- the microphone
        SubTitle("Microphone")
        var granting by remember { mutableStateOf(false) }
        var grantError by remember { mutableStateOf<String?>(null) }
        if (on && (state is VoiceState.NeedsPermission || !micAllowed)) {
            SettingStatus("Driftwood isn't allowed to use the microphone yet." + (if (Stock.on) "" else " \"Grant it\" does it over the car's ADB, or from the car's ADB shell:\n" +
                "pm grant org.oceanlive.nova android.permission.RECORD_AUDIO"), color = NovaColors.Warn, size = NovaType.Body)
            Button(enabled = !granting, modifier = Modifier.padding(top = 8.dp), onClick = {
                granting = true; grantError = null
                scope.launch {
                    grantError = withContext(Dispatchers.IO) { org.oceanlive.nova.icc.Grants.grantMic(context) }
                    micAllowed = withContext(Dispatchers.IO) { VoiceEngine.refresh(context); VoiceEngine.hasPermission(context) }
                    granting = false
                }
            }) { Text(if (granting) "Granting…" else "Grant it") }
            grantError?.let { SettingStatus(it, Modifier.padding(top = 6.dp), NovaColors.Warn, NovaType.Body) }
        }
        // The car's microphone mute (cleared only while Nova listens), re-read whenever the engine moves or a test ends.
        var testing by remember { mutableStateOf(false) }
        var mute by remember { mutableStateOf<Pair<Boolean?, String>?>(null) }
        LaunchedEffect(stateKind, testing) { mute = withContext(Dispatchers.IO) { org.oceanlive.nova.voice.MicMute.status(context) } }
        mute?.let { (ok, text) ->
            SettingStatus("Microphone: $text", Modifier.padding(top = 4.dp), if (ok == false) NovaColors.Warn else NovaColors.Muted)
        }
        val lastExp by VoiceEngine.lastExperiment.collectAsState()
        var exp by remember { mutableStateOf<MicExperiment?>(lastExp) }
        var progress by remember { mutableStateOf("") }
        var stepFrac by remember { mutableStateOf(0f) }
        fun runTest(all: Boolean) {
            testing = true; exp = null; progress = ""; stepFrac = 0f
            scope.launch {
                exp = runCatching {
                    VoiceEngine.micExperiment(context, all) { i, n, what ->
                        scope.launch { progress = "$i of up to $n: $what"; stepFrac = i / n.toFloat() }
                    }
                }.getOrNull()
                testing = false
            }
        }
        val canTest = !testing && state !is VoiceState.Listening && state !is VoiceState.Thinking
        // Help's "Test microphone" button opens this section and starts the quick test once (ui/HelpContent.kt)
        LaunchedEffect(Unit) { if (SettingsFocus.takeThen("Voice", "test_mic") && canTest) runTest(false) }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = canTest, onClick = { runTest(false) }, modifier = Modifier.settingsRow("Test microphone")) {
                Text(if (testing) "Testing… talk or tap the dash" else "Test microphone")
            }
            if (!testing) OutlinedButton(enabled = canTest, onClick = { runTest(true) }) { Text("Test all") }
        }
        if (!testing && exp == null) SettingNote(VoiceUiText.MIC_TEST_HINT, Modifier.padding(top = 4.dp), color = NovaColors.Dim)
        if (testing) {
            LinearProgressIndicator(
                progress = { stepFrac }, color = NovaColors.Cyan, trackColor = NovaColors.Panel, strokeCap = StrokeCap.Round,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(6.dp),
            )
            if (progress.isNotEmpty()) SettingStatus(progress, Modifier.padding(top = 4.dp), live = true)
        }
        exp?.let { e ->
            SettingStatus(e.verdict, Modifier.padding(top = 8.dp), if (e.chosen != null) NovaColors.Good else NovaColors.Warn, NovaType.Body, FontWeight.Medium)
            // the measurements themselves are for whoever looks into a microphone that doesn't work: not on Stock's page
            if (!e.refused && !Stock.on) {
                Text(e.muteLine, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(top = 4.dp))
                val base = e.steps.filter { it.phase == 0 }
                val cleared = e.steps.filter { it.phase == 1 }
                if (base.isNotEmpty()) StepList("Mute left as it was", base, e.chosen)
                if (cleared.isNotEmpty()) StepList("Mute cleared by Driftwood", cleared, e.chosen)
            }
        }

        // ---- replies and music
        SubTitle("While listening", stock = false)
        var speak by remember { mutableStateOf(VoicePrefs.speakReplies(context)) }
        OnFirst(StockFirst.REPLIES) { SwitchRow("Speak replies", "Say the answer aloud too. The answer is always on screen.", speak) {
            speak = it; VoicePrefs.setSpeakReplies(context, it)
        } }
        var pause by remember { mutableStateOf(VoiceEngine.pauseMedia(context)) }
        OnFirst(StockFirst.PAUSE) { SwitchRow("Pause music while listening", "The car's microphone hears the speakers, so music makes commands harder to catch.", pause, line = "So the microphone hears you, not the song") {
            pause = it; VoiceEngine.setPauseMedia(context, it)
        } }

        // ---- the climate
        if (LocalPlatform.current == org.oceanlive.nova.Platform.ICC) {
            SubTitle("Climate", stock = false)
            SwitchRow("Climate by voice", VoiceUiText.CLIMATE_SUB, VoicePrefs.climate(context), line = VoiceUiText.CLIMATE_LINE) { VoicePrefs.setClimate(context, it) }
        }

        // ---- the voice Nova speaks with
        SubTitle("Driftwood's voice", stock = false)
        OnFirst(StockFirst.NATURAL) { SwitchRow("Natural voice (online)", VoiceUiText.naturalVoiceSub(copilotStatus.ready), natural) {
            natural = it; org.oceanlive.nova.voice.CloudVoice.setEnabled(context, it)
        } }
        if (natural) {
            var voiceId by remember { mutableStateOf(org.oceanlive.nova.voice.CloudVoice.voice(context)) }
            val voices = org.oceanlive.nova.voice.CloudTts.VOICES
            val out = leftOut(StockFirst.NATURAL)
            fun pick(i: Int) {
                voiceId = voices[i].first; org.oceanlive.nova.voice.CloudVoice.setVoice(context, voiceId)
                if (speak) org.oceanlive.nova.voice.VoiceTts.say(context, VoiceUiText.VOICE_SAMPLE)
            }
            if (Stock.on && (out || LocalStockCompact.current)) SettingPick("Natural voice", voices.map { it.second }, voices.indexOfFirst { it.first == voiceId }, line = "Which one speaks", onPick = ::pick)
            else if (Stock.on) SettingChoices(voices.map { it.second }, voices.indexOfFirst { it.first == voiceId }, onPick = ::pick)
            else androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((id, name) in org.oceanlive.nova.voice.CloudTts.VOICES) org.oceanlive.nova.ui.kit.FilterChip(
                    selected = voiceId == id,
                    onClick = {
                        voiceId = id; org.oceanlive.nova.voice.CloudVoice.setVoice(context, id)
                        if (speak) org.oceanlive.nova.voice.VoiceTts.say(context, VoiceUiText.VOICE_SAMPLE)
                    },
                    label = { Text(name) },
                )
            }
            SettingStatus(VoiceUiText.NATURAL_VOICE_PRIVACY, Modifier.padding(top = 6.dp), NovaColors.Good, NovaType.Label)
        } else if (Stock.on && leftOut(StockFirst.NATURAL)) SettingTitle("Natural voice", line = "Off now")

        // ---- "Hey Nova"
        SubTitle("Hey Nova", stock = false)
        val armed by org.oceanlive.nova.voice.WakeListener.armed.collectAsState()
        OnFirst(StockFirst.WAKE) { SwitchRow("Listen for \"Hey Nova\"", VoiceUiText.wakeSub(copilotStatus.ready), wake) {
            wake = it; org.oceanlive.nova.voice.WakeListener.setEnabled(context, it)
        } }
        if (wake && leftOut(StockFirst.WAKE)) SettingTitle("Hey Nova")
        if (wake) SettingStatus(VoiceUiText.wakeStatus(on, ready, armed), Modifier.padding(top = 4.dp), if (armed) NovaColors.Good else NovaColors.Muted)

        // ---- what can I say
        OnFirst(StockFirst.SAY) { SubTitle("What can I say") }
        val sayings = VoiceCommands.help(climateByVoice())
        if (Stock.on) OnFirst(StockFirst.SAY) { StockReadAll("Show all", sayings.joinToString("\n\n") { (group, phrases) -> group + "\n" + phrases.joinToString("  ·  ") { VoiceUiText.quote(it) } } +
            "\n\n" + VoiceUiText.NOT_BY_VOICE) }
        else for ((group, phrases) in sayings) {
            Text(group, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
            Text(phrases.joinToString("  ·  ") { VoiceUiText.quote(it) }, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        SettingNote(VoiceUiText.NOT_BY_VOICE,
            Modifier.padding(top = 10.dp), color = NovaColors.Dim)
    }
}

/** One experiment phase: a line per config, the one Nova will use marked. */
@Composable
private fun StepList(title: String, steps: List<MicStep>, chosen: MicConfig?) {
    Text(title, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Body, modifier = Modifier.padding(top = 8.dp))
    for (s in steps) {
        val use = s.phase == 1 && s.config == chosen
        Text((if (use) "→ " else "   ") + MicReport.line(s) + if (use) "  (Driftwood uses this)" else "",
            color = if (s.live) NovaColors.Good else NovaColors.Muted, fontSize = NovaType.Secondary)
    }
}

@Composable
private fun SubTitle(text: String, stock: Boolean = true) {
    // on Stock every option carries its own big name: a title over switches would only say it twice
    if (Stock.on) { if (stock) SettingTitle(text); return }
    RowTitle(text, color = NovaColors.Cyan, fontFamily = Display, fontWeight = FontWeight.Medium, fontSize = NovaType.Body,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, line: String? = null, onChange: (Boolean) -> Unit) {
    if (Stock.on) { SettingSwitch(title, sub, checked, onChange, line = line); return }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            RowTitle(title, color = NovaColors.Ink, fontSize = NovaType.Lead, fontWeight = FontWeight.Medium)
            Text(sub, color = NovaColors.Muted, fontSize = NovaType.Secondary)
        }
        NovaSwitch(checked, onChange)
    }
}

package org.oceanlive.nova.ui

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.voice.VoiceActions
import org.oceanlive.nova.voice.VoiceCommands
import org.oceanlive.nova.voice.VoiceEngine
import org.oceanlive.nova.voice.VoiceState
import org.oceanlive.nova.voice.VoiceTts

/*
 * Voice commands, on screen: the listening panel (VoiceOverlay), its controller (VoiceUi), the window that shows it
 * over other apps and the driving overlay (VoiceOverlayWindow), the mic button (VoiceMicButton) and the voice options
 * (VoicePrefs). Settings are in VoiceSettings.kt. Recognition is voice/VoiceEngine (on the car only), the commands
 * voice/VoiceCommands + voice/VoiceActions.
 *
 * HOW TO WIRE IT (integrator):
 *  - BackButtonService.onServiceConnected(): VoiceOverlayWindow.install(this); onDestroy: VoiceOverlayWindow.uninstall() (done).
 *    The panel then shows above everything (other apps, the driving lock and DriveOverlay) whenever it is open.
 *    A floating "Voice" button just calls VoiceUi.toggle(context).
 *  - MainActivity: put VoiceOverlay() last in the root Box (it draws nothing while the window above is installed, so
 *    there's never two panels), and VoiceMicButton() in the top bar or dock.
 *  - SettingsScreen: VoiceSettings() where the groups are.
 *  - A push-to-talk key: VoiceUi.open(context) (or VoiceEngine.start: the panel opens by itself when listening starts).
 */

/** Voice options the UI owns (the engine keeps "pause music while listening" in the same "voice" prefs). */
object VoicePrefs {
    private const val FILE = "voice"
    private val enabledState = mutableStateOf<Boolean?>(null)
    private val speakState = mutableStateOf<Boolean?>(null)

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * Voice commands on (mic button shown, push-to-talk works). Off until the owner switches it on in Settings, Voice:
     * only then is the microphone permission granted, and nothing listens until the mic is tapped.
     */
    fun enabled(c: Context): Boolean = enabledState.value ?: p(c).getBoolean("enabled", false).also { enabledState.value = it }
    fun setEnabled(c: Context, on: Boolean) {
        enabledState.value = on
        p(c).edit().putBoolean("enabled", on).apply()
        org.oceanlive.nova.voice.WakeListener.refresh()     // "Hey Nova" needs this switch too, and waits for the word
        if (!on) VoiceUi.close()
        else if (!org.oceanlive.nova.icc.Grants.micGranted(c)) {
            val app = c.applicationContext
            kotlin.concurrent.thread(name = "grant-mic", isDaemon = true) { org.oceanlive.nova.icc.Grants.grantMic(app) }
        }
        org.oceanlive.nova.icc.BackButtonService.refreshVoice()   // the floating mic button follows
        org.oceanlive.nova.voice.WakeListener.refresh()
    }

    private val climateState = mutableStateOf<Boolean?>(null)
    /** "Set it to 70", "fan to three" (voice/ClimateByVoice.kt). Default on; locks, windows and the rest are never by voice. */
    fun climate(c: Context): Boolean = climateState.value ?: p(c).getBoolean("climate", true).also { climateState.value = it }
    fun setClimate(c: Context, on: Boolean) {
        climateState.value = on
        p(c).edit().putBoolean("climate", on).apply()
    }

    /** Say replies aloud (eSpeak or the default offline voice); the panel always shows them. Default on. */
    fun speakReplies(c: Context): Boolean = (speakState.value ?: p(c).getBoolean("speak_replies", true).also { speakState.value = it })
        .also { VoiceTts.enabled = it }
    fun setSpeakReplies(c: Context, on: Boolean) {
        speakState.value = on
        VoiceTts.enabled = on
        if (!on) VoiceTts.stop()
        p(c).edit().putBoolean("speak_replies", on).apply()
    }
}

/** Whether the climate can be asked for here: on the car's own screen, with the switch on. */
@Composable
internal fun climateByVoice(): Boolean = org.oceanlive.nova.Platform.get(LocalContext.current) == org.oceanlive.nova.Platform.ICC && VoicePrefs.climate(LocalContext.current)

/** Pure words and timings for the voice UI (unit-tested in VoiceUiTextTest). */
object VoiceUiText {
    const val PRIVACY = "Voice is recognised on the car; nothing is sent anywhere."
    const val PRIVACY_COPILOT = "Clear voice commands stay on the car. Anything else (a question, or a command the car isn't " +
        "sure of) is sent as audio to Ocean Live to be turned into text (not stored); a question then goes to the copilot."
    const val TAP_TO_CLOSE = "Tap to close"
    const val TAP_TO_CANCEL = "Tap to cancel"
    const val TAP_TO_ANSWER = "Tap the mic to answer"
    const val TAP_TO_FINISH = "Done talking? Tap anywhere"
    const val NOT_STARTED = "Voice didn't start. Try again."
    const val MIC_TEST_HINT = "Checks the way Driftwood opens the microphone (a few seconds). \"Test all\" tries every way (up to half a minute)."
    const val NATURAL_VOICE_PRIVACY = "With the natural voice, the text of each reply goes to Ocean Live's server to be spoken. " +
        "The text is not stored; short common replies are kept there as audio so they play at once. Offline, Driftwood uses its offline voice."
    /** Under "Climate by voice". */
    const val CLIMATE_SUB = "\"Set it to 70\", \"fan to three\", \"defrost the front\", \"warm up my seat\". Understood on the car; Driftwood says what it did."
    const val CLIMATE_LINE = "\"Set it to 70\", \"fan to three\", \"warm up my seat\""
    const val NOT_BY_VOICE = "Locks, windows, lights and the trunk aren't available by voice. Apps that are off the driving list open in Park only."
    const val VOICE_SAMPLE = "Hi, I'm Driftwood. This is how I sound."
    private const val WAKE_SUB = "Say \"Hey Nova\" instead of tapping the mic. Listens on the car only while the screen is on, " +
        "and steps aside for calls, CarPlay and other apps using the microphone. "

    /** The line under "Listen for Hey Nova": what follows the wake phrase is handled like a tap on the mic. */
    fun wakeSub(copilotReady: Boolean) = WAKE_SUB + if (copilotReady) "The words \"Hey Nova\" are recognised on the car. " +
        "What you say after them is handled like a tap on the mic: anything that isn't a clear command is sent as audio to Ocean Live."
        else "Listening for it happens on the car; nothing it hears is sent."

    /** The line under "Voice commands". [wake]: "Hey Nova" is on too. */
    fun commandsSub(wake: Boolean) = if (wake) "Tap the mic or say \"Hey Nova\", then say what you want. Driftwood listens for \"Hey Nova\" while the screen is on."
        else "Tap the mic and say what you want. Nothing listens until you tap."

    /** The line under "Natural voice (online)": it needs the copilot, switched on and signed in (Settings, Copilot). */
    fun naturalVoiceSub(copilotReady: Boolean) = if (copilotReady) "Replies spoken by a natural voice from Ocean Live's server."
        else "Needs the copilot switched on and signed in (Settings, Copilot). Until then Driftwood uses its offline voice."

    /** What "Hey Nova" is doing, under its switch. */
    fun wakeStatus(voiceOn: Boolean, modelReady: Boolean, armed: Boolean, phone: Boolean = false) = when {
        !voiceOn -> "Turn on voice commands above first."
        !modelReady -> "Download the voice model above first."
        phone -> "Off while CarPlay or Android Auto is connected."
        armed -> "Listening for \"Hey Nova\" (the dot on the mic button)."
        else -> "Waiting (screen off, a call, or another app has the microphone)."
    }

    const val PRIVACY_SPOKEN = "Voice is recognised on the car. Only the text of Driftwood's replies goes to Ocean Live, to be spoken " +
        "by the natural voice (the text is not stored; short common replies are kept as audio)."

    /** Added to [PRIVACY_COPILOT] with the natural voice: also a command recognised on the car has a spoken reply. */
    const val PRIVACY_REPLIES = "The text of every reply, also to a command, goes to Ocean Live to be spoken by the natural voice " +
        "(the text is not stored; short common replies are kept as audio)."

    /**
     * The voice privacy line: "nothing is sent" only as long as the copilot is off and replies aren't spoken by the
     * natural voice ([naturalVoice]: switched on and signed in).
     */
    fun privacy(copilotReady: Boolean, naturalVoice: Boolean = false) = when {
        copilotReady && naturalVoice -> "$PRIVACY_COPILOT $PRIVACY_REPLIES"
        copilotReady -> PRIVACY_COPILOT
        naturalVoice -> PRIVACY_SPOKEN
        else -> PRIVACY
    }

    /** What the panel shows. [title] is the big line, [body] the smaller one under it (may be ""). */
    data class Lines(val title: String, val body: String, val tone: Tone = Tone.NORMAL)
    enum class Tone { NORMAL, LISTENING, GOOD, PROBLEM }

    /**
     * The panel's text for an engine [state]. [heard] and [reply] are what the controller kept once the words were
     * handled (the engine may already be back at rest by then).
     */
    fun lines(state: VoiceState, heard: String?, reply: String?, starting: Boolean = false, problem: String? = null,
              copilotActivity: String? = null, copilotOn: Boolean = false): Lines = when {
        problem != null -> Lines(problem, "", Tone.PROBLEM)
        reply != null -> Lines(reply, heard?.let { quote(it) } ?: "", Tone.GOOD)
        state is VoiceState.Listening -> Lines(
            if (state.partial.isBlank()) "Listening…" else capitalise(state.partial),
            if (state.partial.isNotBlank()) "" else if (copilotOn) "Ask anything, like \"will I make it to Chicago?\""
                else "Say a command, like \"what's my range\"", Tone.LISTENING)
        state is VoiceState.Thinking -> Lines("One moment…", "", Tone.LISTENING)
        // A copilot question under way: what it is doing is the big line, the question the small one.
        state is VoiceState.Result && state.ask && copilotActivity != null -> Lines(copilotActivity, quote(state.text), Tone.LISTENING)
        state is VoiceState.Result -> Lines(capitalise(state.text), "", Tone.LISTENING)   // handled a moment later
        state is VoiceState.Error -> Lines(state.message, "", Tone.PROBLEM)
        state is VoiceState.NeedsModel -> Lines("Voice isn't set up yet",
            "Download the voice model (${state.sizeMb} MB) in Settings, Voice.", Tone.PROBLEM)
        state is VoiceState.Downloading -> Lines("Getting voice ready…", "Downloading the voice model, ${state.percent}%", Tone.PROBLEM)
        state is VoiceState.NeedsPermission -> Lines("Driftwood can't use the microphone yet",
            "Open Settings, Voice and tap Grant it.", Tone.PROBLEM)
        // the microphone isn't open yet: don't invite talking
        starting -> Lines("One moment…", "", Tone.NORMAL)
        else -> Lines("Tap the mic to talk", "", Tone.NORMAL)
    }

    /**
     * How long a reply stays up before the panel closes: about 3 s, longer for long replies (read while driving).
     * A copilot answer (names, distances to glance back at) stays longer: up to 20 s; the Home card keeps it after.
     */
    fun replyMs(reply: String, copilot: Boolean = false): Long {
        if (reply.length <= 12) return 2_000L                     // "Okay.", "Opening Media."
        val words = reply.trim().split(Regex("\\s+")).size
        return if (copilot) (4_000L + words * 500L).coerceIn(8_000L, 20_000L)
        else (1_200L + words * 330L).coerceIn(3_000L, 9_000L)
    }

    /** The copilot asked something back: the panel waits longer and invites an answer. */
    fun asksBack(reply: String): Boolean = reply.trimEnd().endsWith("?")

    /** How long a problem (error, missing model or permission) stays up. */
    const val PROBLEM_MS = 5_000L

    /** How long the "what can I say" list stays up. */
    const val HELP_MS = 15_000L

    /** Longest wait, after the reply's time, for its spoken version to finish before the panel closes. */
    const val SPEECH_WAIT_MS = 15_000L

    /** The hint at the bottom of the panel. */
    fun hint(state: VoiceState, reply: String?, copilotThinking: Boolean = false, followUpOpen: Boolean = false): String = when {
        reply == null && state is VoiceState.Listening -> TAP_TO_FINISH
        reply == null && copilotThinking -> TAP_TO_CANCEL
        reply != null && followUpOpen && asksBack(reply) -> TAP_TO_ANSWER
        else -> TAP_TO_CLOSE
    }

    /** Whether the panel offers an "Open Settings" button (something must be set up there first). */
    fun offersSettings(state: VoiceState, reply: String?): Boolean =
        reply == null && (state is VoiceState.NeedsModel || state is VoiceState.NeedsPermission)

    /** Whether the panel should close by itself in [state] (with no reply yet). */
    fun closesBySelf(state: VoiceState): Boolean =
        state is VoiceState.Error || state is VoiceState.NeedsModel || state is VoiceState.NeedsPermission

    /** "Download voice model (40 MB)" and friends, for the Settings button. */
    fun modelButton(state: VoiceState, sizeMb: Int, ready: Boolean, partialMb: Int = 0): String = when {
        state is VoiceState.Downloading -> "Downloading… ${state.percent}%"
        ready -> "Delete voice model"
        partialMb > 0 -> "Resume download ($partialMb of $sizeMb MB)"
        else -> "Download voice model ($sizeMb MB)"
    }

    /** One line for the mic test result. */
    fun micLevel(peakDb: Float): String = when {
        peakDb <= -90f -> "No sound at all"
        else -> "Loudest ${peakDb.toInt()} dB"
    }

    fun quote(s: String) = "“" + capitalise(s.trim()) + "”"

    fun capitalise(s: String) = s.trim().replaceFirstChar { it.uppercaseChar() }
}

/**
 * The one voice session on screen: opens the panel, starts the engine, runs the command when the words are in
 * (once, off the main thread), keeps the reply on screen and closes the panel after it. Every panel (in Nova, in the
 * window over other apps) just draws [panel] and the engine's state.
 */
object VoiceUi {
    data class Panel(
        val open: Boolean = false,
        /** Between open() and the engine's first state (the grammar is being made; the mic isn't open yet). */
        val starting: Boolean = false,
        val heard: String? = null,
        val reply: String? = null,
        /** The reply is "what can I say": the panel lists the phrases. */
        val help: Boolean = false,
        /** A problem of the panel's own (the engine didn't start), shown instead of the engine's state. */
        val problem: String? = null,
        /** Opened by a button for car commands ([carKey]): it does nothing else. */
        val carOnly: Boolean = false,
    )

    private val _panel = MutableStateFlow(Panel())
    val panel: StateFlow<Panel> = _panel.asStateFlow()
    /** For the picture tests: the panel as it is then, without a word being said. */
    internal fun setForPreview(p: Panel) { _panel.value = p }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var app: Context? = null
    private var watcher: Job? = null
    private var gearWatch: Job? = null
    private var closeJob: Job? = null
    private var work: Job? = null
    private var micAsked = false

    private fun inReverse() = org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)

    /** Starts following the engine (idempotent): the panel then also opens when listening starts from elsewhere. */
    fun watch(context: Context) {
        val c = context.applicationContext
        app = c
        if (watcher?.isActive == true) return
        watcher = scope.launch { VoiceEngine.state.collect { onState(it) } }
        // Reverse: the camera comes first, the panel closes at once
        gearWatch = scope.launch {
            org.oceanlive.nova.Hub.state.collect { st ->
                if (org.oceanlive.nova.car.Driving.reversing(st.vehicle) && _panel.value.open) close()
            }
        }
        // the app list for the grammar, read once ahead, so the mic opens quickly on the first tap
        if (VoicePrefs.enabled(c)) scope.launch(Dispatchers.Default) { runCatching { VoiceActions.appsQuick(c) } }
    }

    /** Opens the panel and starts listening (not in Reverse: the camera is showing). */
    fun open(context: Context) = open(context, carOnly = false)

    /** The car's own button for car commands (CarButtons.Action.CAR_VOICE): listen; pressed again while listening: that was all. */
    fun carKey(context: Context) {
        val c = context.applicationContext
        if (!VoicePrefs.enabled(c)) { org.oceanlive.nova.message.Messages.show(c, "Voice commands are off. Turn them on in Settings, Voice", org.oceanlive.nova.message.MessageIcon.VOICE); return }
        when (VoiceEngine.state.value) {
            is VoiceState.Listening -> VoiceEngine.stop()
            is VoiceState.Thinking -> Unit
            else -> open(c, carOnly = true)
        }
    }

    private fun open(context: Context, carOnly: Boolean) {
        val c = context.applicationContext
        watch(c)
        if (!VoicePrefs.enabled(c) || inReverse()) return
        VoicePrefs.speakReplies(c)          // loads the setting into VoiceTts
        VoiceTts.stop()                     // never listen to our own voice
        closeJob?.cancel(); work?.cancel()
        VoiceEngine.dismiss()
        _panel.value = Panel(open = true, starting = true, carOnly = carOnly)
        work = scope.launch {
            val phrases = withContext(Dispatchers.Default) {
                runCatching { if (carOnly) org.oceanlive.nova.voice.CarVoice.vocabulary() else VoiceCommands.vocabulary(VoiceActions.appsQuick(c).map { it.label }, VoiceActions.places(c)) }.getOrNull()
            }
            if (!_panel.value.open) return@launch
            VoiceEngine.start(c, phrases, carOnly)
            _panel.value = _panel.value.copy(starting = false)
            val s = VoiceEngine.state.value
            when {
                s is VoiceState.Listening -> {}
                s is VoiceState.NeedsPermission -> {
                    if (!micAsked) {        // Nova can grant it itself over the car's ADB: try once in the background
                        micAsked = true
                        launch(Dispatchers.IO) { runCatching { org.oceanlive.nova.icc.Grants.grantMic(c) } }
                    }
                    onState(s)
                }
                VoiceUiText.closesBySelf(s) -> onState(s)
                s is VoiceState.Downloading -> closeIn(VoiceUiText.PROBLEM_MS)
                else -> { _panel.value = _panel.value.copy(problem = VoiceUiText.NOT_STARTED); closeIn(VoiceUiText.PROBLEM_MS) }
            }
        }
    }

    /** The mic button: open and listen; while listening, stop and recognise now; otherwise close. */
    fun toggle(context: Context) {
        val p = _panel.value
        when {
            !p.open -> open(context)
            VoiceEngine.state.value is VoiceState.Listening -> VoiceEngine.stop()
            else -> close()
        }
    }

    /** The big mic in the panel: stop listening now, or listen again after a reply or a problem. */
    fun micTapped(context: Context) {
        when (VoiceEngine.state.value) {
            is VoiceState.Listening -> VoiceEngine.stop()
            is VoiceState.Thinking -> Unit
            else -> open(context, _panel.value.carOnly)
        }
    }

    /**
     * A tap on the dimmed screen around the panel: while listening it finishes (the words are kept: a tap where the
     * mic button was, or a bump on the road, must not throw them away); while the words are being worked out it
     * waits; otherwise it closes.
     */
    fun backgroundTapped() {
        val p = _panel.value
        when {
            p.reply == null && VoiceEngine.state.value is VoiceState.Listening -> VoiceEngine.stop()
            // A copilot question can take a while: a tap cancels it (the hint says "Tap to cancel").
            p.reply == null && org.oceanlive.nova.copilot.CopilotSession.thinking -> close()
            p.reply == null && p.problem == null && (VoiceEngine.state.value is VoiceState.Thinking || VoiceEngine.state.value is VoiceState.Result) -> Unit
            else -> close()
        }
    }

    /** Closes the panel (tap, cancel): abandons listening, stops a spoken reply. */
    fun close() = close(user = true)

    /** [user]: the driver closed it (a spoken reply stops too); else it timed out (the reply finishes on its own). */
    private fun close(user: Boolean) {
        org.oceanlive.nova.voice.WakeListener.refresh()     // "Hey Nova" comes back once the panel is gone
        closeJob?.cancel(); work?.cancel()
        when (VoiceEngine.state.value) {
            is VoiceState.Listening, is VoiceState.Thinking -> VoiceEngine.cancel()
            else -> VoiceEngine.dismiss()
        }
        if (user) VoiceTts.stop()
        VoiceEngine.releaseFocus()
        _panel.value = Panel()
    }

    private fun closeIn(ms: Long, waitForSpeech: Boolean = false) {
        closeJob?.cancel()
        closeJob = scope.launch {
            delay(ms)
            if (waitForSpeech) {
                val until = android.os.SystemClock.elapsedRealtime() + VoiceUiText.SPEECH_WAIT_MS
                while (VoiceTts.busy() && android.os.SystemClock.elapsedRealtime() < until) delay(200)
            }
            close(user = false)
        }
    }

    private fun onState(s: VoiceState) {
        val p = _panel.value
        val c = app ?: return
        if (s is VoiceState.Error) VoiceEngine.releaseFocus()
        if (!p.open) {
            // listening started somewhere else (a push-to-talk key): show it
            if (s is VoiceState.Listening && VoicePrefs.enabled(c)) { closeJob?.cancel(); _panel.value = Panel(open = true) }
            return
        }
        if (p.starting || p.reply != null || p.problem != null) return
        when {
            s is VoiceState.Result -> {
                closeJob?.cancel()
                _panel.value = p.copy(heard = s.text)
                work = scope.launch {
                    val speak = VoicePrefs.speakReplies(c)
                    if (p.carOnly) {
                        val said = withContext(Dispatchers.IO) { runCatching { org.oceanlive.nova.voice.CarVoice.run(c, s.text) }.getOrDefault("Sorry, that didn't work.") }
                        if (speak && said != org.oceanlive.nova.voice.VoiceReplies.CANCEL) VoiceTts.sayNav(c, said)      // the car's own voice
                        if (_panel.value.open) _panel.value = _panel.value.copy(reply = said)
                        VoiceEngine.dismiss()
                        if (_panel.value.open) closeIn(VoiceUiText.replyMs(said, false), waitForSpeech = true)
                        delay(300)
                        while (VoiceTts.busy()) delay(200)
                        VoiceEngine.releaseFocus()
                        return@launch
                    }
                    val intent = withContext(Dispatchers.Default) { runCatching { VoiceActions.parse(c, s.text) }.getOrNull() }
                    // closed meanwhile: the command does not run (nothing opens, nothing is said)
                    if (!isActive || !_panel.value.open) { VoiceEngine.releaseFocus(); return@launch }
                    // On IO, not Default: a copilot question blocks its thread for up to QUESTION_TIMEOUT_MS, and the
                    // Atom has few Default threads (the route planner computes there).
                    val reply = if (intent == null) "Sorry, that didn't work." else withContext(Dispatchers.IO) {
                        runCatching { VoiceActions.run(c, intent, speak) }.getOrDefault("Sorry, that didn't work.")
                    }
                    val help = intent is org.oceanlive.nova.voice.VoiceIntent.Help
                    val copilot = intent is org.oceanlive.nova.voice.VoiceIntent.AskCopilot
                    // Cancelled copilot question (panel closed): nothing to show.
                    if (copilot && reply.isBlank()) { if (_panel.value.open) close(user = false) else VoiceEngine.releaseFocus(); return@launch }
                    if (_panel.value.open) _panel.value = _panel.value.copy(reply = reply, help = help)
                    VoiceEngine.dismiss()
                    if (!_panel.value.open) { VoiceEngine.releaseFocus(); return@launch }
                    // The copilot asked something back: keep the panel up longer (the hint invites the answer).
                    val ms = when {
                        help -> VoiceUiText.HELP_MS
                        copilot && VoiceUiText.asksBack(reply) -> 30_000L
                        else -> VoiceUiText.replyMs(reply, copilot)
                    }
                    closeIn(ms, waitForSpeech = true)
                    // music comes back once the reply has been spoken (it was paused for listening)
                    delay(300)
                    while (VoiceTts.busy()) delay(200)
                    VoiceEngine.releaseFocus()
                }
            }
            VoiceUiText.closesBySelf(s) -> closeIn(VoiceUiText.PROBLEM_MS)
            s is VoiceState.Listening || s is VoiceState.Thinking -> closeJob?.cancel()
        }
    }
}

// ------------------------------------------------------------------ the panel

/**
 * The listening panel, drawn over the current screen while [VoiceUi.panel] is open: a big mic with a live level ring,
 * what's being heard, then the reply. Tap anywhere to close; tap the mic to stop listening (or to talk again).
 * Put it last in a full-screen Box. Draws nothing while [VoiceOverlayWindow] shows the panel in its own window.
 */
@Composable
fun VoiceOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { VoiceUi.watch(context) }
    val windowUp by VoiceOverlayWindow.installed.collectAsState()
    if (!windowUp) VoicePanelContent(modifier)
}

@Composable
internal fun VoicePanelContent(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val panel by VoiceUi.panel.collectAsState()
    val state by voiceStateWithoutLevel()
    AnimatedVisibility(panel.open, modifier.fillMaxSize(), enter = fadeIn(tween(160)), exit = fadeOut(tween(220))) {
        Box(
            Modifier.fillMaxSize().overPanel()
                .background(Color.Black.copy(alpha = .55f))
                .clickable(remember { MutableInteractionSource() }, indication = null) { VoiceUi.backgroundTapped() },
            contentAlignment = Alignment.TopCenter,
        ) {
            val copilotUi by org.oceanlive.nova.copilot.CopilotSession.ui.collectAsState()
            val copilotStatus by org.oceanlive.nova.copilot.Copilot.status.collectAsState()
            val thinking = copilotUi.phase == org.oceanlive.nova.copilot.CopilotSession.Phase.THINKING
            val lines = VoiceUiText.lines(state, panel.heard, panel.reply, panel.starting, panel.problem,
                copilotActivity = if (thinking) copilotUi.activity ?: "Thinking…" else null, copilotOn = copilotStatus.ready)
            val listening = state is VoiceState.Listening && panel.reply == null && panel.problem == null
            AnimatedVisibility(panel.open, enter = scaleIn(initialScale = .92f) + fadeIn(), exit = scaleOut(targetScale = .96f) + fadeOut()) {
                Column(
                    Modifier.padding(top = 140.dp, start = 32.dp, end = 32.dp)
                        .widthIn(max = 640.dp).fillMaxWidth()
                        .glass(rounded(36.dp), NovaColors.Panel.copy(alpha = .94f))
                        .padding(horizontal = 32.dp, vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                ) {
                    BigMic(listening, lines.tone, onClick = { VoiceUi.micTapped(context) })
                    Text(
                        lines.title, color = when (lines.tone) {
                            VoiceUiText.Tone.PROBLEM -> NovaColors.Warn
                            else -> NovaColors.Ink
                        },
                        fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = if (lines.title.length > 70) 26.sp else 34.sp,
                        lineHeight = if (lines.title.length > 70) 32.sp else 40.sp, textAlign = TextAlign.Center,
                        maxLines = 6, overflow = TextOverflow.Ellipsis,
                    )
                    if (lines.body.isNotEmpty()) Text(
                        liveNumbers(lines.body, live = state is VoiceState.Downloading),
                        color = NovaColors.Muted, fontFamily = Body, fontSize = 20.sp, lineHeight = 26.sp,
                        textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    // A copilot question under way: the title says what it is checking; the compact card only shows
                    // progress (a tap cancels). Once the reply is up the panel shows it, so the card goes.
                    if (panel.reply == null) CopilotCard(compact = true, onTap = { VoiceUi.close() })
                    if (panel.help && panel.reply != null) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        for ((group, phrases) in VoiceCommands.help(climateByVoice())) {
                            Column {
                                Text(group, color = NovaColors.Cyan, fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                Text(phrases.take(3).joinToString("  ·  ") { "“$it”" }, color = NovaColors.Ink, fontFamily = Body,
                                    fontSize = 20.sp, lineHeight = 26.sp)
                            }
                        }
                    }
                    if (VoiceUiText.offersSettings(state, panel.reply)) androidx.compose.material3.Button(onClick = {
                        VoiceUi.close()
                        VoiceActions.openTab(context, Tab.SETTINGS)
                    }) { Text("Open Settings", fontSize = 18.sp) }
                    Text(VoiceUiText.hint(state, panel.reply, copilotThinking = thinking && panel.reply == null,
                        followUpOpen = copilotUi.phase == org.oceanlive.nova.copilot.CopilotSession.Phase.ANSWER), color = NovaColors.Muted, fontFamily = Body, fontSize = NovaType.Lead)
                }
            }
        }
    }
}

/** The mic in a circle with a ring that grows with the voice (and a slow pulse while waiting for words). */
@Composable
private fun BigMic(listening: Boolean, tone: VoiceUiText.Tone, onClick: () -> Unit) {
    val motion = LocalMotion.current
    // read only while drawing: a change of the mic level redraws the ring, it doesn't recompose the panel
    val smoothState = rememberMicLevel(listening)
    // read only while drawing the rings below: a frame of the pulse redraws, it doesn't recompose the panel
    val pulseState: androidx.compose.runtime.State<Float>? = if (motion && listening) {
        rememberInfiniteTransition(label = "voice").animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "pulse")
    } else null
    val accent = when (tone) {
        VoiceUiText.Tone.PROBLEM -> NovaColors.Warn
        VoiceUiText.Tone.GOOD -> NovaColors.Good
        else -> NovaColors.Cyan
    }
    Box(
        Modifier.size(200.dp).semantics { contentDescription = if (listening) "Stop listening" else "Talk again" }
            .press(onClick = onClick)
            .drawBehind {
                val r0 = 56.dp.toPx()
                val span = size.minDimension / 2 - r0
                if (listening) {
                    val pulse = pulseState?.value ?: 0f
                    // the slow "waiting" ring
                    drawCircle(accent.copy(alpha = .35f * (1 - pulse)), radius = r0 + span * pulse, style = Stroke(3.dp.toPx()))
                    // the live level ring and its glow
                    val smooth = smoothState.value
                    val r = r0 + 8.dp.toPx() + (span - 12.dp.toPx()) * smooth
                    drawCircle(accent.copy(alpha = .14f + .18f * smooth), radius = r)
                    drawCircle(accent.copy(alpha = .9f), radius = r, style = Stroke((3 + 5 * smooth).dp.toPx()))
                } else drawCircle(accent.copy(alpha = .18f), radius = r0 + 14.dp.toPx())
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(112.dp).background(if (listening) accent else NovaColors.haze(0x22), CircleShape), contentAlignment = Alignment.Center) {
            MicIcon(if (listening) NovaColors.OnCyan else accent, 56.dp)
        }
    }
}

private val MIC_PATH: Path = PathParser().parsePathString(
    "M12 3a3 3 0 0 1 3 3v6a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3zM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3M8.5 21h7",
).toPath()

/** A microphone line icon on Nova's 24-unit grid (same strokes as ui/Icons.kt). */
@Composable
fun MicIcon(color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        scale(s, s, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(MIC_PATH, color, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

// ------------------------------------------------------------------ the mic button

/**
 * The voice state with its mic level left out, for what composition reads: the level changes many times a second
 * while listening, and only the rings drawn from [rememberMicLevel] need it.
 */
@Composable
private fun voiceStateWithoutLevel(): androidx.compose.runtime.State<VoiceState> {
    fun strip(s: VoiceState) = if (s is VoiceState.Listening) s.copy(level = 0f) else s
    return remember { VoiceEngine.state.map { strip(it) }.distinctUntilChanged() }.collectAsState(strip(VoiceEngine.state.value))
}

/** The mic level, smoothed (110 ms), while [active]; 0 otherwise. Read its value only while drawing. */
@Composable
private fun rememberMicLevel(active: Boolean): androidx.compose.runtime.State<Float> {
    val anim = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(active) {
        if (!active) { anim.animateTo(0f, tween(110)); return@LaunchedEffect }
        VoiceEngine.state.map { (it as? VoiceState.Listening)?.level ?: 0f }.distinctUntilChanged()
            .collectLatest { anim.animateTo(it, tween(110)) }
    }
    return anim.asState()
}

/**
 * The mic for the dock or the top bar: tap to talk (tap again to finish, or close). Lights up while the panel is
 * open, shows a level dot while listening. Hidden when voice is off in Settings (or [hideWhenOff] = false to keep it).
 */
@Composable
fun VoiceMicButton(modifier: Modifier = Modifier, size: Dp = 56.dp, hideWhenOff: Boolean = true, touch: Dp = maxOf(size, 48.dp)) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { VoiceUi.watch(context) }
    if (hideWhenOff && !VoicePrefs.enabled(context)) return
    val panel by VoiceUi.panel.collectAsState()
    val on = panel.open
    val smoothState = rememberMicLevel(on)
    val armed by org.oceanlive.nova.voice.WakeListener.armed.collectAsState()
    // the touch area is at least 48 dp (a moving car), the visible circle may be smaller
    Box(
        modifier.size(touch)
            .semantics { contentDescription = if (on) "Stop voice command" else "Voice command" }
            .press { VoiceUi.toggle(context) },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size)
                .drawBehind {
                    val smooth = smoothState.value
                    if (on && smooth > 0f) drawCircle(NovaColors.Cyan.copy(alpha = .25f * smooth + .1f), radius = this.size.minDimension / 2 * (1f + .25f * smooth))
                }
                .glass(CircleShape, if (on) NovaColors.Cyan else NovaColors.Glass),
            contentAlignment = Alignment.Center,
        ) { MicIcon(if (on) NovaColors.OnCyan else NovaColors.Ink, size * .5f) }
        // "Hey Nova" is listening: a small dot at the top right
        if (armed && !on) Box(Modifier.align(Alignment.TopEnd).padding((touch - size) / 2 + size * .08f)
            .size(maxOf(size * .18f, 8.dp)).background(NovaColors.Good, CircleShape)
            .semantics { contentDescription = "Listening for Hey Nova" })
    }
}

// ------------------------------------------------------------------ the window over everything

/**
 * Shows the panel above every app, the car's driving lock and Nova's driving overlay: a window of the accessibility
 * service (BackButtonService), added only while the panel is open, so it never blocks touches otherwise.
 */
object VoiceOverlayWindow {
    private val _installed = MutableStateFlow(false)
    /** True while the service hosts the panel (then the in-app VoiceOverlay() stays empty). */
    val installed: StateFlow<Boolean> = _installed.asStateFlow()

    private var service: AccessibilityService? = null
    private var follow: Job? = null
    private var view: ComposeView? = null
    private var owner: Owner? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Call from the accessibility service's onServiceConnected (main thread). */
    fun install(s: AccessibilityService) {
        uninstall()
        service = s
        VoiceUi.watch(s)
        _installed.value = true
        follow = scope.launch { VoiceUi.panel.collect { if (it.open) show() else hideSoon() } }
    }

    /** Call when the service goes away. */
    fun uninstall() {
        follow?.cancel(); follow = null
        hideNow()
        service = null
        _installed.value = false
    }

    private var hideJob: Job? = null

    private fun show() {
        hideJob?.cancel()
        if (view != null) return
        val s = service ?: return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val o = Owner().also { owner = it }
        Themes.load(s)
        val v = ComposeView(s).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setViewTreeViewModelStoreOwner(o)
            setContent { NovaTheme { androidx.compose.runtime.CompositionLocalProvider(LocalDialogsAllowed provides false) { VoicePanelContent() } } }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { wm.addView(v, lp) }.onSuccess {
            view = v; o.resume()
            _installed.value = true                                       // (again, after an earlier failure)
            org.oceanlive.nova.icc.BackButtonService.raiseFloating()       // the floating mic stays tappable
        }.onFailure {
            owner = null
            // could not add the window: fall back to the in-app panel
            _installed.value = false
        }
    }

    /** After the close animation. */
    private fun hideSoon() {
        if (view == null) return
        hideJob?.cancel()
        hideJob = scope.launch { delay(300); hideNow() }
    }

    private fun hideNow() {
        hideJob?.cancel()
        val v = view ?: return
        view = null
        owner?.destroy(); owner = null
        runCatching { service?.getSystemService(WindowManager::class.java)?.removeView(v) }
    }

    /** What Compose needs from an activity, for a window that has none. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this).also { it.performRestore(null) }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()
        fun resume() { registry.currentState = Lifecycle.State.RESUMED }
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
    }
}

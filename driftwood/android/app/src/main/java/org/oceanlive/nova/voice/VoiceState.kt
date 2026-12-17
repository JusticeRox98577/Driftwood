package org.oceanlive.nova.voice

/** What the voice engine is doing, for the UI (VoiceOverlay, VoiceSettings, VoiceMicButton). */
sealed interface VoiceState {
    /** Ready: the model is installed and the microphone permission is granted. */
    data object Idle : VoiceState
    /** The speech model is not downloaded yet. [sizeMb] is the download size, to show before asking. */
    data class NeedsModel(val sizeMb: Int) : VoiceState
    /** The speech model is downloading, [percent] 0..100. */
    data class Downloading(val percent: Int) : VoiceState
    /** RECORD_AUDIO is not granted (on the ICC: `pm grant org.oceanlive.nova android.permission.RECORD_AUDIO`). */
    data object NeedsPermission : VoiceState
    /** The microphone is open. [level] 0..1 for a level meter, [partial] the words heard so far. */
    data class Listening(val level: Float, val partial: String) : VoiceState
    /** The microphone is closed and the last words are being recognised. */
    data object Thinking : VoiceState
    /**
     * What was said (lower case, never blank). Stays until the next start() or dismiss(). [source]: which recogniser
     * heard it; [ask]: the words are a question for the copilot, not a command (VoiceActions.parse reads it).
     */
    data class Result(
        val text: String,
        val source: Dictation.Source = Dictation.Source.GRAMMAR,
        val ask: Boolean = false,
    ) : VoiceState
    /** Something went wrong, in words for the driver. */
    data class Error(val message: String) : VoiceState
}

/** Things that happen to the engine; [VoiceMachine.next] turns them into the next [VoiceState]. */
sealed interface VoiceEvent {
    /** Push-to-talk pressed. */
    data class Start(val hasPermission: Boolean, val modelReady: Boolean, val sizeMb: Int) : VoiceEvent
    /** Re-check what is missing (on screen open, after a permission grant) without starting. */
    data class Refresh(val hasPermission: Boolean, val modelReady: Boolean, val sizeMb: Int) : VoiceEvent
    data class Level(val level: Float) : VoiceEvent
    data class Partial(val text: String) : VoiceEvent
    /** The microphone has been closed (silence, time limit or button released). */
    data object EndOfSpeech : VoiceEvent
    data class Recognized(
        val text: String,
        val source: Dictation.Source = Dictation.Source.GRAMMAR,
        val ask: Boolean = false,
    ) : VoiceEvent
    data class Failed(val message: String) : VoiceEvent
    /** The model download failed: shown unless a voice command is under way (that one must not be lost). */
    data class DownloadFailed(val message: String) : VoiceEvent
    /** Cancel / dismiss: back to rest. */
    data object Cancel : VoiceEvent
    data class DownloadProgress(val percent: Int) : VoiceEvent
    data object DownloadDone : VoiceEvent
    data class ModelDeleted(val sizeMb: Int) : VoiceEvent
}

/** The pure state machine behind [VoiceEngine.state] (unit-tested in VoiceMachineTest). */
object VoiceMachine {
    const val NOT_CAUGHT = "Sorry, I didn't catch that."

    private fun busy(s: VoiceState) = s is VoiceState.Listening || s is VoiceState.Thinking || s is VoiceState.Downloading

    private fun rest(perm: Boolean, ready: Boolean, sizeMb: Int): VoiceState = when {
        !ready -> VoiceState.NeedsModel(sizeMb)
        !perm -> VoiceState.NeedsPermission
        else -> VoiceState.Idle
    }

    fun next(s: VoiceState, e: VoiceEvent): VoiceState = when (e) {
        is VoiceEvent.Start ->
            if (busy(s)) s
            else if (!e.modelReady || !e.hasPermission) rest(e.hasPermission, e.modelReady, e.sizeMb)
            else VoiceState.Listening(0f, "")
        is VoiceEvent.Refresh -> if (busy(s)) s else rest(e.hasPermission, e.modelReady, e.sizeMb)
        is VoiceEvent.Level -> if (s is VoiceState.Listening) s.copy(level = e.level.coerceIn(0f, 1f)) else s
        is VoiceEvent.Partial -> if (s is VoiceState.Listening) s.copy(partial = e.text) else s
        VoiceEvent.EndOfSpeech -> if (s is VoiceState.Listening) VoiceState.Thinking else s
        is VoiceEvent.Recognized ->
            if (s is VoiceState.Listening || s is VoiceState.Thinking)
                if (e.text.isBlank()) VoiceState.Error(NOT_CAUGHT) else VoiceState.Result(e.text.trim(), e.source, e.ask)
            else s
        is VoiceEvent.Failed -> VoiceState.Error(e.message)
        is VoiceEvent.DownloadFailed -> if (s is VoiceState.Listening || s is VoiceState.Thinking) s else VoiceState.Error(e.message)
        VoiceEvent.Cancel -> VoiceState.Idle
        is VoiceEvent.DownloadProgress ->
            if (s is VoiceState.Listening || s is VoiceState.Thinking) s else VoiceState.Downloading(e.percent.coerceIn(0, 100))
        VoiceEvent.DownloadDone -> if (s is VoiceState.Downloading) VoiceState.Idle else s
        is VoiceEvent.ModelDeleted -> if (s is VoiceState.Listening || s is VoiceState.Thinking) s else VoiceState.NeedsModel(e.sizeMb)
    }
}

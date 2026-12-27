package org.oceanlive.nova.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.coroutines.coroutineContext

/**
 * Push-to-talk speech recognition (Vosk, on the car). With the copilot off, no audio ever leaves the car. With the
 * copilot on and signed in, a command the grammar recognised clearly stays on the car too; any other utterance (a
 * question, or a command the car isn't sure of) is transcribed by Ocean Live's server (CopilotStt, POST /copilot/stt; not stored there), or on the car when the server can't be reached.
 *
 * start(): opens the cabin microphone (16 kHz mono; the config that last gave real sound, see MicInput) on a background thread,
 * recognises against a small grammar made from [VoiceCommands.vocabulary] plus "[unk]", and ends after ~1 s of silence,
 * 6 s in all, or when stop() is called (button released). The microphone is released as soon as the utterance ends;
 * it is never kept open between utterances. While it is open, Android's microphone mute (which the car's software sets
 * when its own assistant is off) is cleared and then put back (MicMute). The words end up in [state] as [VoiceState.Result]; running the command
 * (VoiceCommands.parse / VoiceActions.run) is up to the caller (the UI), which watches [state].
 *
 * The model is never loaded at app start: it loads on the first start() (or [warmUp]) and is freed after a few idle
 * minutes, since the ICC has little memory.
 */
object VoiceEngine {
    private const val TAG = "NovaVoice"
    private const val CHUNK = VoiceAudio.SAMPLE_RATE / 10           // 100 ms
    private const val MODEL_IDLE_MS = 90_000L
    /** Hard limit on one utterance, whatever the recorder does (a wedged audio HAL can return 0 samples forever). */
    private const val LISTEN_WALL_MS = 7_500L
    /** With the copilot on, questions are longer than commands: 12 s in all, 1.2 s of silence ends it. */
    private const val LISTEN_WALL_COPILOT_MS = 12_500L
    private const val COPILOT_MAX_MS = 12_000
    private const val COPILOT_SILENCE_MS = 1_200
    /** Longest on-car fallback decode of a buffered question (12 s of audio at the ICC's worst ~1.5x real time). */
    private const val FALLBACK_DECODE_MS = 25_000L
    /** Music stays paused at most this long after the mic closes, if the UI never says the command is done. */
    private const val FOCUS_HOLD_MS = 20_000L
    /** ... and, while a copilot question is still being worked on, up to this long (its answer is then spoken). */
    private const val FOCUS_HOLD_COPILOT_MS = 90_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    @Volatile private var app: Context? = null
    @Volatile private var finishNow = false
    private var listenJob: Job? = null
    private var downloadJob: Job? = null
    @Volatile private var downloadCancelled = false
    private var releaseJob: Job? = null
    private val mic = Mutex()
    private val modelLock = Any()
    @Volatile private var model: Model? = null
    /** True from start() until the utterance is fully recognised: the model must not be freed meanwhile. */
    @Volatile private var inUse = false
    /** A copilot answer is pending: the model stays loaded for a quick follow-up ([holdModel]). */
    @Volatile private var held = false
    private var vosLogSet = false
    /** "Hey Nova" keeps the model loaded while it is armed or about to be (WakeListener). */
    @Volatile private var wakeHold = false
    /** "Hey Nova" has a recogniser on the model right now: it must not be freed. */
    @Volatile private var wakeUsing = false

    private fun on(e: VoiceEvent) = _state.update { VoiceMachine.next(it, e) }

    private fun remember(context: Context): Context = context.applicationContext.also { c ->
        if (app == null) {
            // A capture cut short by a process death may have left the microphone unmuted: put the mute back.
            scope.launch { runCatching { MicMute.recover(c) } }
            // Frees the model (tens of MB in Nova's own process) as soon as Android runs low on memory.
            runCatching {
                c.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
                    override fun onTrimMemory(level: Int) { if (freesModel(level)) freeInBackground() }
                    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
                    @Deprecated("Deprecated in Java") override fun onLowMemory() = freeInBackground()
                })
            }
        }
        app = c
    }

    /** Pure: memory is really low (another app in front of Driftwood, TRIM_MEMORY_UI_HIDDEN, is no reason to load the model anew). */
    fun freesModel(level: Int): Boolean = level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
        level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN

    /** Not on the main thread: a model being loaded holds the lock for seconds. */
    private fun freeInBackground() { scope.launch { synchronized(modelLock) { if (!inUse && !wakeUsing) freeModel() } } }

    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isModelReady(context: Context) = VoiceModel.isReady(context)

    /** Download size of the model, in MB (to show before downloading). */
    fun modelSizeMb(context: Context) = VoiceModel.config(context).sizeMb

    /** Re-checks the model and the permission (call when a voice screen opens or after a grant). Cheap. */
    fun refresh(context: Context) {
        val c = remember(context)
        on(VoiceEvent.Refresh(hasPermission(c), VoiceModel.isReady(c), modelSizeMb(c)))
    }

    /**
     * Push-to-talk pressed. Does nothing while already listening or downloading (the state then stays as it is: the
     * caller sees it is not Listening). A previous utterance still being recognised (closed a moment ago) is
     * abandoned first, so a new start always works. [carOnly]: a car command (CarVoice): never the copilot, so nothing said
     * leaves the car.
     */
    fun start(context: Context, phrases: List<String>? = null, carOnly: Boolean = false) {
        val c = remember(context)
        // One that was cancelled a moment ago still counts: it may not have let go of the microphone yet (joined below).
        val old = listenJob?.takeIf { !it.isCompleted }
        if (old != null && old.isActive) {
            if (_state.value is VoiceState.Listening) return
            old.cancel()                                    // Thinking or just closed: its words are no longer wanted
            on(VoiceEvent.Cancel)
        }
        val before = _state.value
        on(VoiceEvent.Start(hasPermission(c), VoiceModel.isReady(c), modelSizeMb(c)))
        val now = _state.value
        if (now !is VoiceState.Listening || before is VoiceState.Listening) return
        finishNow = false
        // Music still paused from the last reply stays paused: the new listen takes that pause over, so nothing
        // resumes for a moment in between (Bluetooth players are slow to stop again).
        val carried = takeFocus()
        listenJob = scope.launch {
            val focus = carried ?: MediaPause(c)
            // Set once the pause is handed to holdFocus; until then it is this job's to give back, whatever happens.
            var handed = false
            try {
                old?.join()                                 // its microphone and recogniser are released first
                inUse = true
                releaseJob?.cancel()
                listen(c, phrases ?: runCatching { VoiceCommands.vocabulary() }.getOrDefault(emptyList()), focus, carOnly) { handed = true }
            }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: SecurityException) {
                releaseFocus(); on(VoiceEvent.Cancel); on(VoiceEvent.Refresh(false, VoiceModel.isReady(c), modelSizeMb(c)))
            }
            catch (e: Throwable) {
                Log.w(TAG, "listen failed", e)
                releaseFocus()
                on(VoiceEvent.Failed((e as? Problem)?.message ?: "Voice didn't work. Try again."))
            }
            finally { if (!handed) focus.abandon(); inUse = false; scheduleModelRelease() }
        }
    }

    /** A failure worded for the driver (anything else is shown as "Voice didn't work"). */
    private class Problem(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** Push-to-talk released: stop listening now and recognise what was said. */
    fun stop() { finishNow = true }

    /** Abandons the current utterance (the microphone is released) and goes back to rest. */
    fun cancel() {
        org.oceanlive.nova.copilot.CopilotSession.cancel()
        listenJob?.cancel()
        releaseFocus()
        on(VoiceEvent.Cancel)
        app?.let { refresh(it) }
    }

    // ---- music paused while a command is handled ----

    private val focusLock = Any()
    /** A copilot question's audio is being transcribed (server or on-car fallback): the music stays paused meanwhile. */
    @Volatile private var transcribing = false
    private var heldFocus: MediaPause? = null
    private var focusTimeout: Job? = null

    /** Keeps the players paused after the mic closed, until [releaseFocus] (the command ran, the reply was spoken). */
    private fun holdFocus(f: MediaPause) = synchronized(focusLock) {
        heldFocus?.abandon()
        heldFocus = f
        focusTimeout?.cancel()
        focusTimeout = scope.launch {
            delay(FOCUS_HOLD_MS)
            // A copilot question can take longer than a command: keep the music paused until its answer is in.
            var waited = FOCUS_HOLD_MS
            while ((transcribing || org.oceanlive.nova.copilot.CopilotSession.thinking) && waited < FOCUS_HOLD_COPILOT_MS) { delay(500); waited += 500 }
            releaseFocus()
        }
    }

    /**
     * Gives the audio focus taken for listening back, so paused music resumes (unless the command paused it). The UI
     * calls it once the command has run and its reply has been spoken; cancel, errors and a time limit call it too.
     */
    fun releaseFocus() = synchronized(focusLock) {
        focusTimeout?.cancel(); focusTimeout = null
        heldFocus?.abandon(); heldFocus = null
    }

    /** Takes the held pause without resuming anything (a new listen carries it on). */
    private fun takeFocus(): MediaPause? = synchronized(focusLock) {
        focusTimeout?.cancel(); focusTimeout = null
        heldFocus.also { heldFocus = null }
    }

    /** A "pause" command ran while the mic had paused the music: it stays paused when the focus is given back. */
    fun keepMusicPaused() = synchronized(focusLock) { heldFocus?.keepPaused() }

    /** The copilot holds the model while an answer is pending (CopilotSession), so a follow-up starts quickly. */
    fun holdModel(on: Boolean) {
        held = on
        if (!on) scheduleModelRelease()
    }

    /** Clears a Result or Error (after the UI has shown it). A copilot question still waiting is abandoned. */
    fun dismiss() {
        org.oceanlive.nova.copilot.CopilotSession.cancel()
        val s = _state.value
        if (s is VoiceState.Result || s is VoiceState.Error) { on(VoiceEvent.Cancel); app?.let { refresh(it) } }
    }

    /** Loads the model in the background ahead of the first start() (for example when the voice overlay opens). */
    fun warmUp(context: Context) {
        val c = remember(context)
        if (!VoiceModel.isReady(c) || model != null) return
        scope.launch { runCatching { loadModel(c) }; scheduleModelRelease() }
    }

    // ---- model management ----

    /** Downloads (or resumes downloading) the model; progress in [state] as Downloading. */
    fun downloadModel(context: Context) {
        val c = remember(context)
        if (downloadJob?.isActive == true || VoiceModel.isReady(c)) { refresh(c); return }
        downloadCancelled = false
        on(VoiceEvent.DownloadProgress(0))
        downloadJob = scope.launch {
            try {
                VoiceModel.download(c, onProgress = { on(VoiceEvent.DownloadProgress(it)) }, cancelled = { downloadCancelled })
                on(VoiceEvent.DownloadDone)
                refresh(c)
            } catch (e: VoiceModel.Cancelled) {
                on(VoiceEvent.ModelDeleted(modelSizeMb(c)))
            } catch (e: Throwable) {
                Log.w(TAG, "model download failed", e)
                on(VoiceEvent.DownloadFailed((e as? VoiceModel.Problem)?.message
                    ?: "Download failed. Check the internet connection, then try again to resume."))
            }
        }
    }

    /** As [downloadModel], with the context from an earlier call. */
    fun downloadModel() {
        val c = app ?: return on(VoiceEvent.DownloadFailed("Voice is not set up yet."))
        downloadModel(c)
    }

    /** Stops a download; what was downloaded so far is kept for resuming. */
    fun cancelDownload() { downloadCancelled = true }

    /** Deletes the model (and any partial download) to free space. */
    fun deleteModel(context: Context) {
        val c = remember(context)
        downloadCancelled = true
        listenJob?.cancel()
        WakeListener.yieldForSession()
        scope.launch {
            listenJob?.join()
            downloadJob?.join()
            withTimeoutOrNull(3_000L) { while (wakeUsing) delay(50) }
            wakeHold = false
            freeModel()
            VoiceModel.delete(c)
            on(VoiceEvent.ModelDeleted(modelSizeMb(c)))
        }
    }

    private fun loadModel(c: Context): Model = synchronized(modelLock) {
        model?.let { return it }
        if (!vosLogSet) { runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }; vosLogSet = true }
        val t = System.currentTimeMillis()
        val m = try { Model(VoiceModel.modelDir(c).absolutePath) }
        catch (e: Throwable) {
            // Files missing or cut short, or it failed twice (not just a moment without memory): offered for download again.
            if (++loadFailures >= 2 || !VoiceModel.intact(VoiceModel.modelDir(c))) { loadFailures = 0; VoiceModel.broken(c) }
            throw Problem("The voice model could not be loaded. If this happens again, download it again in Settings, Voice.", e)
        }
        loadFailures = 0
        Log.i(TAG, "model loaded in ${System.currentTimeMillis() - t} ms")
        model = m
        m
    }

    /** Loads that failed in a row (under [modelLock]). */
    private var loadFailures = 0

    private fun freeModel() = synchronized(modelLock) { model?.close(); model = null }

    private fun scheduleModelRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(MODEL_IDLE_MS)
            synchronized(modelLock) { if (!inUse && !held && !wakeHold && !wakeUsing) freeModel() }
        }
    }

    // ---- the microphone, shared with "Hey Nova" ----

    /** The lock every capture of Nova's holds (a voice command, the mic test, the "Hey Nova" listener). */
    internal val micMutex: Mutex get() = mic

    /** The mic for a capture of Nova's own: the "Hey Nova" listener lets go first (it holds the mic while armed). */
    private suspend fun acquireMic(): Boolean {
        if (mic.tryLock()) return true
        WakeListener.yieldForSession()
        return withTimeoutOrNull(1_500L) { mic.lock(); true } ?: false
    }

    /** The model for the "Hey Nova" listener (loaded if needed and kept while it is armed); null when not installed. */
    internal fun wakeModel(c: Context): Model? {
        if (!VoiceModel.isReady(c)) return null
        remember(c)
        wakeHold = true
        wakeUsing = true
        return try { loadModel(c) } catch (e: Throwable) { wakeUsing = false; null }
    }

    /** The "Hey Nova" listener closed its recogniser. */
    internal fun wakeDone() { wakeUsing = false }

    /** "Hey Nova" won't need the model soon (switched off, screen off): it is freed after the usual idle time. */
    internal fun releaseWakeModel() {
        if (!wakeHold) return
        wakeHold = false
        scheduleModelRelease()
    }

    // ---- listening ----

    /**
     * One utterance. [focus] is the music pause for it (new, or carried over from the last reply); [handed] runs when
     * it goes to [holdFocus]. Before that the caller gives it back, so a cancel or a failure never leaves music paused.
     */
    private suspend fun listen(c: Context, phrases: List<String>, focus: MediaPause, carOnly: Boolean, handed: () -> Unit) {
        // A call holds the microphone (Nova would only get silence) and must not be disturbed.
        if (MicMute.inCallNow(c)) return on(VoiceEvent.Failed(CALL_MIC)).also { releaseFocus() }
        if (!acquireMic()) return on(VoiceEvent.Failed("The microphone is busy (microphone test running).")).also { releaseFocus() }
        val grammar = VoiceGrammar.json(phrases)
        val pending = ArrayList<ShortArray>()
        var recognizer: Recognizer? = null
        val heard = StringBuilder()
        val wordsA = ArrayList<Dictation.Word>()
        var end: EndOfSpeech.End? = null
        val modelAsync: Deferred<Model> = scope.async { loadModel(c) }
        var micLocked = true
        var restorePriority: () -> Unit = {}
        // Copilot on and signed in: only the grammar recogniser runs live (the ICC's CPU is kept for it); the utterance's
        // PCM is kept in memory, and a question is transcribed by the server after the mic closes (on the car as a fallback).
        val copilot = !carOnly && runCatching { org.oceanlive.nova.copilot.Copilot.ready(c) }.getOrDefault(false)
        // Room for the whole utterance up front, so the mic thread never reallocates it.
        val pcm: PcmBuffer? = if (copilot) PcmBuffer(CloudStt.MAX_SAMPLES, (LISTEN_WALL_COPILOT_MS * VoiceAudio.SAMPLE_RATE / 1000).toInt()) else null
        val wallMs = if (copilot) LISTEN_WALL_COPILOT_MS else LISTEN_WALL_MS
        fun takeA(r: Recognizer, json: String) {
            heard.append(' ').append(VoiceGrammar.field(json, "text"))
            wordsA += Dictation.words(json)
        }
        fun newGrammarRecognizer(m: Model) = Recognizer(m, VoiceAudio.SAMPLE_RATE.toFloat(), grammar).also { r ->
            if (copilot) runCatching { r.setWords(true) }     // per-word confidence for the fast path
        }
        var guard: MicMute.Guard? = null
        val ctx = coroutineContext
        try {
            // Cleared before the recorder starts, kept clear while it runs, put back as soon as it is released.
            val g = MicMute.guard(c).also { guard = it }
            // The remembered config at once (no probe delay); its first ~400 ms are watched for digital silence.
            var stream = MicInput.openInstant(c) { !ctx.isActive } ?: return on(VoiceEvent.Failed(
                "The microphone could not be opened. Another app (such as Alexa or a phone call) may be using it."))
            val watch = SilenceWatch()
            val detector = if (copilot) EndOfSpeech(silenceMs = COPILOT_SILENCE_MS, maxMs = COPILOT_MAX_MS) else EndOfSpeech()
            val startedAt = SystemClock.elapsedRealtime()
            try {
                runCatching {
                    val oldPriority = Process.getThreadPriority(Process.myTid())
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    restorePriority = { runCatching { Process.setThreadPriority(oldPriority) } }
                }
                if (pauseMedia(c)) focus.request()
                val buf = ShortArray(CHUNK)
                var chunks = 0
                while (end == null && !finishNow) {
                    coroutineContext.ensureActive()
                    if (SystemClock.elapsedRealtime() - startedAt > wallMs) { end = EndOfSpeech.End.MAX_LENGTH; break }
                    val n = stream.read(buf)
                    if (n < 0) throw Problem("The microphone stopped working. Try again.")
                    if (n == 0) { delay(10); continue }
                    if (watch.verdict == SilenceWatch.Verdict.WAIT) when (watch.feed(buf, n)) {
                        SilenceWatch.Verdict.SILENT -> {
                            val old = stream.config
                            when (MicMute.onSilence(g.callSeen || MicMute.inCallNow(c), g.clearFailed, MicMute.isMuted(c))) {
                                MicMute.OnSilence.CALL -> throw Problem(CALL_MIC)
                                MicMute.OnSilence.MUTED -> throw Problem(MUTED_MIC)
                                MicMute.OnSilence.PROBE -> Unit
                            }
                            // Only zeros: try the other configs. The winner's audio is kept, so nothing said is lost.
                            Log.w(TAG, "${old.label} sends only zeros: probing the others")
                            stream.release()
                            stream = MicInput.probe(c, MicChoice.reprobe(old)) { !ctx.isActive || finishNow }
                                ?: throw Problem(if (finishNow) "I didn't hear anything." else SILENT_MIC)
                            continue
                        }
                        SilenceWatch.Verdict.LIVE -> MicInput.remember(c, stream.config)
                        SilenceWatch.Verdict.WAIT -> Unit
                    }
                    end = detector.feed(buf, n)
                    on(VoiceEvent.Level(detector.level))
                    pcm?.add(buf, n)
                    if (recognizer == null && modelAsync.isCompleted) {
                        recognizer = newGrammarRecognizer(modelAsync.await())
                        for (p in pending) if (recognizer.acceptWaveForm(p, p.size)) takeA(recognizer, recognizer.result)
                        pending.clear()
                    }
                    if (recognizer != null) {
                        if (recognizer.acceptWaveForm(buf, n)) takeA(recognizer, recognizer.result)
                        else if (++chunks % 3 == 0)
                            on(VoiceEvent.Partial(VoiceGrammar.clean(heard.toString() + " " + VoiceGrammar.field(recognizer.partialResult, "partial"))))
                    } else pending += buf.copyOf(n)   // the model is still loading: keep the audio for it
                }
            } finally {
                // The microphone is released the moment the utterance ends, before the last words are recognised.
                stream.release()
                guard?.close()
                // Music stays paused until the command has run (VoiceUi calls releaseFocus), so "pause" and "play" act
                // on the player as it really is and the reply isn't spoken over it.
                if (coroutineContext.isActive) { holdFocus(focus); handed() } else focus.abandon()
                restorePriority()
                mic.unlock(); micLocked = false
            }
            coroutineContext.ensureActive()
            on(VoiceEvent.EndOfSpeech)
            // Even when the level never looked like speech, the recogniser gets the audio: a short quiet word still counts.
            val r = recognizer ?: newGrammarRecognizer(modelAsync.await()).also { r ->
                recognizer = r
                for (p in pending) if (r.acceptWaveForm(p, p.size)) takeA(r, r.result)
                pending.clear()
            }
            takeA(r, r.finalResult)
            val rawA = heard.toString()
            val textA = VoiceGrammar.clean(rawA)
            coroutineContext.ensureActive()                 // closed while recognising: the words are not wanted
            var text = textA
            var source = Dictation.Source.GRAMMAR
            var ask = false
            if (pcm != null) {
                val apps = runCatching { VoiceActions.appsQuick(c).map { it.label } }.getOrDefault(emptyList())
                val places = VoiceActions.places(c)
                val parse = { t: String -> VoiceCommands.parse(t, apps, places) }
                // A confident command runs at once; its audio is never sent anywhere. Speech that goes on well past the
                // grammar's last word is more than a command (a question that starts like one), so it isn't one.
                if (!Dictation.fastPath(rawA, wordsA, "", parse, pcm.speechEndMs())) {
                    // The trim never discards what the end-of-speech detector called speech.
                    val audio = pcm.trimmed(detector.speechStarted)
                    pcm.clear()
                    val textB = try {
                        transcribing = true
                        transcribe(c, audio, modelAsync)
                    } finally {
                        transcribing = false
                        audio.fill(0)
                    }
                    coroutineContext.ensureActive()
                    when (val route = Dictation.route(textA, textB, parse)) {
                        is Dictation.Route.Command -> { text = route.text; source = route.source }
                        is Dictation.Route.Ask -> { text = route.text; source = Dictation.Source.DICTATION; ask = true }
                        Dictation.Route.Nothing -> text = ""
                    }
                }
            }
            // Never the words themselves: logcat can end up in diagnostic uploads.
            Log.i(TAG, "utterance: ${text.length} chars, ${text.split(' ').count { it.isNotEmpty() }} words ($end, ${detector.elapsedMs} ms, ${stream.config.label}, $source${if (ask) ", copilot" else ""})")
            if (text.isEmpty() && !detector.speechStarted) { releaseFocus(); return on(VoiceEvent.Failed("I didn't hear anything.")) }
            if (text.isEmpty()) releaseFocus()
            on(VoiceEvent.Recognized(text, source, ask))
        } finally {
            guard?.close()
            if (micLocked) mic.unlock()
            pcm?.clear()
            recognizer?.close()
            if (!modelAsync.isCompleted) modelAsync.cancel()
        }
    }

    /**
     * The text of a copilot question from its trimmed [audio]: the server's transcript (CopilotStt), or, offline, on a
     * 5xx, a timeout or a disabled server, the car's own free Vosk recogniser over the same audio. 401 forgets the token
     * (as /copilot does) and decodes on the car, so a command still runs and a question is told to sign in again.
     */
    private suspend fun transcribe(c: Context, audio: ShortArray, modelAsync: Deferred<Model>): String =
        when (CloudStt.plan(audio.size)) {
            CloudStt.Plan.NONE -> ""
            CloudStt.Plan.ON_CAR -> decodeOnCar(modelAsync.await(), audio)
            CloudStt.Plan.UPLOAD -> when (val o = org.oceanlive.nova.copilot.CopilotStt.transcribe(c, audio)) {
                is CloudStt.Outcome.Text -> o.text
                CloudStt.Outcome.SignedOut, is CloudStt.Outcome.OnCar -> decodeOnCar(modelAsync.await(), audio)
            }
        }

    /**
     * The fallback: a free (no grammar) Vosk recogniser decodes the buffered [audio] after the mic has closed, on a
     * thread of its own at audio priority. Cancellable between 100 ms chunks; "" after [FALLBACK_DECODE_MS] or on
     * failure. A decode slower than real time only sets the informational [Copilot.markSlowCpu] flag: the copilot is
     * never paused for it. Logs timings, never words.
     */
    private suspend fun decodeOnCar(m: Model, audio: ShortArray): String {
        if (audio.isEmpty()) return ""
        val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }; r.run() }, "nova-dictation").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        try {
            return withTimeoutOrNull(FALLBACK_DECODE_MS) {
                withContext(thread) {
                    val t = SystemClock.elapsedRealtime()
                    val r = Recognizer(m, VoiceAudio.SAMPLE_RATE.toFloat())
                    try {
                        val heard = StringBuilder()
                        val chunk = ShortArray(CHUNK)
                        try {
                            var i = 0
                            while (i < audio.size) {
                                ensureActive()
                                val n = minOf(CHUNK, audio.size - i)
                                System.arraycopy(audio, i, chunk, 0, n)
                                if (r.acceptWaveForm(chunk, n)) heard.append(' ').append(VoiceGrammar.field(r.result, "text"))
                                i += n
                            }
                        } finally { chunk.fill(0) }
                        heard.append(' ').append(VoiceGrammar.field(r.finalResult, "text"))
                        val audioMs = CloudStt.ms(audio.size)
                        val decodeMs = SystemClock.elapsedRealtime() - t
                        Log.i(TAG, "on-car dictation: audio $audioMs ms, decode $decodeMs ms, rtf ${"%.2f".format(java.util.Locale.ROOT, Dictation.rtf(decodeMs, audioMs))}")
                        if (Dictation.tooSlow(decodeMs, audioMs)) org.oceanlive.nova.copilot.Copilot.markSlowCpu()
                        VoiceGrammar.clean(heard.toString())
                    } finally { r.close() }
                }
            } ?: "".also { Log.w(TAG, "on-car dictation took over $FALLBACK_DECODE_MS ms") }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { Log.w(TAG, "on-car dictation failed", e); return "" }
        finally { thread.close() }
    }

    /** Every config handed out only zeros (the car's mute couldn't be cleared, or no path reaches the microphone). */
    private const val SILENT_MIC = "The microphone sends only silence. Settings, Voice, \"Test microphone\" shows why."

    /** A call is using the microphone: Nova doesn't listen meanwhile. */
    private const val CALL_MIC = "A call is using the microphone. Try again after the call."

    /** The car's microphone mute is on and Nova couldn't clear it. */
    private const val MUTED_MIC = "The car has muted the microphone and Driftwood couldn't unmute it."

    // ---- microphone self-test ----

    /** Records [seconds] s and reports the peak level ("Test microphone" in Settings). Releases the mic afterwards. */
    suspend fun selfTest(context: Context, seconds: Int = 2): MicTest = runSelfTest(context, seconds).also { _lastTest.value = it }

    private val _lastTest = MutableStateFlow<MicTest?>(null)
    /** The last microphone self-test (Settings, Voice; the Drive check), null until one ran in this process. */
    val lastTest: StateFlow<MicTest?> = _lastTest.asStateFlow()

    private suspend fun runSelfTest(context: Context, seconds: Int): MicTest = withContext(Dispatchers.IO) {
        val c = remember(context)
        if (!hasPermission(c)) return@withContext MicTest(false, 0f, 0f, "",
            "Driftwood can't use the microphone yet. Tap \"Grant it\" above.")
        if (MicMute.inCallNow(c)) return@withContext MicTest(false, 0f, 0f, "", CALL_MIC)
        if (!acquireMic()) return@withContext MicTest(false, 0f, 0f, "", "The microphone is busy (voice command running).")
        val ctx = coroutineContext
        try {
            // The same path as a voice command: the mute cleared, the remembered config, a re-probe on zeros.
            MicMute.guard(c).use { g ->
                var stream = MicInput.openInstant(c) { !ctx.isActive } ?: return@withContext MicTest(false, 0f, 0f, "",
                    "The microphone could not be opened. Another app (such as Alexa or a phone call) may be using it.")
                try {
                    val buf = ShortArray(CHUNK)
                    val watch = SilenceWatch()
                    var peak = 0f; var sumSq = 0.0; var count = 0L
                    val want = VoiceAudio.SAMPLE_RATE.toLong() * seconds
                    var until = SystemClock.elapsedRealtime() + seconds * 1000L + 2_000L
                    while (count < want) {
                        coroutineContext.ensureActive()
                        if (SystemClock.elapsedRealtime() > until) return@withContext MicTest(false, peak, 0f, stream.config.label,
                            "The microphone opened but sent no sound. Another app may be holding it.")
                        val n = stream.read(buf)
                        if (n < 0) return@withContext MicTest(false, peak, 0f, stream.config.label, "The microphone stopped working (error $n).")
                        if (n == 0) { delay(10); continue }
                        if (watch.verdict == SilenceWatch.Verdict.WAIT && watch.feed(buf, n) == SilenceWatch.Verdict.SILENT) {
                            val old = stream.config
                            when (MicMute.onSilence(g.callSeen || MicMute.inCallNow(c), g.clearFailed, MicMute.isMuted(c))) {
                                MicMute.OnSilence.CALL -> return@withContext MicTest(false, 0f, 0f, old.label, CALL_MIC)
                                MicMute.OnSilence.MUTED -> return@withContext MicTest(false, 0f, 0f, old.label, MUTED_MIC)
                                MicMute.OnSilence.PROBE -> Unit
                            }
                            stream.release()
                            stream = MicInput.probe(c, MicChoice.reprobe(old)) { !ctx.isActive }
                                ?: return@withContext VoiceAudio.judge(0f, 0f, old.label)
                            until = SystemClock.elapsedRealtime() + seconds * 1000L + 2_000L
                            continue
                        }
                        if (watch.verdict == SilenceWatch.Verdict.LIVE) MicInput.remember(c, stream.config)
                        peak = maxOf(peak, VoiceAudio.peak(buf, n))
                        val r = VoiceAudio.rms(buf, n); sumSq += r.toDouble() * r * n; count += n
                    }
                    VoiceAudio.judge(peak, kotlin.math.sqrt(sumSq / count.coerceAtLeast(1)).toFloat(), stream.config.label)
                } finally { stream.release() }
            }
        } catch (e: SecurityException) {
            MicTest(false, 0f, 0f, "", "Driftwood can't use the microphone yet. Tap \"Grant it\" above.")
        } finally { mic.unlock() }
    }

    // ---- the "Test microphone" experiment (Settings, Voice) ----

    /** Each experiment step records this long (the first 250 ms not judged), within MicPlan's per-step deadline. */
    private const val STEP_MS = MicPlan.STEP_MS

    private val _lastExperiment = MutableStateFlow<MicExperiment?>(null)
    /** The last experiment in this process (Settings, Voice shows it again). */
    val lastExperiment: StateFlow<MicExperiment?> = _lastExperiment.asStateFlow()

    /**
     * One tap. Quick (default, a few seconds): the config Nova opens first with the mute left alone, then with the mute
     * cleared that one first and the others only until one has sound. [all] ("Test all", about 30 s at most): every
     * config in both phases. Each step has a hard deadline (MicPlan), so a hanging config is skipped as "timed out".
     * Reports each step, picks the config Nova will use and remembers it. Refused during a call; stops if a call starts.
     * [onStep] gets (step, steps, what is being tried).
     */
    suspend fun micExperiment(context: Context, all: Boolean = false, onStep: (Int, Int, String) -> Unit = { _, _, _ -> }): MicExperiment = withContext(Dispatchers.IO) {
        val c = remember(context)
        fun refuse(why: String) = MicExperiment(emptyList(), MicMute.isMuted(c), MicMute.isMuted(c), 0, null, why, refused = true)
        if (!hasPermission(c)) return@withContext refuse("Driftwood can't use the microphone yet. Tap \"Grant it\" above.")
        if (MicMute.inCallNow(c)) return@withContext refuse("A call is on. Test the microphone after the call.")
        if (!acquireMic()) return@withContext refuse("The microphone is busy (voice command running).")
        val ctx = coroutineContext
        try {
            val before = MicMute.isMuted(c)
            val steps = ArrayList<MicStep>()
            val preferred = MicChoice.first(MicInput.remembered(c))
            val baseline = MicPlan.baseline(preferred, all)
            val experiment = MicPlan.experiment(preferred, all)
            val total = baseline.size + experiment.size
            var callStopped = false
            // Checked while each step records too, so a call that starts mid-step stops it within one read.
            val stopNow = { !ctx.isActive || (callStopped || MicMute.inCallNow(c)).also { if (it) callStopped = true } }
            for (cfg in baseline) {
                ensureActive()
                if (MicMute.inCallNow(c)) { callStopped = true; break }
                onStep(steps.size + 1, total, "${cfg.label}, mute untouched")
                val step = MicInput.capture(c, cfg, 0, STEP_MS, stopNow)
                if (callStopped) break
                steps += step
            }
            var reMutes = 0
            if (!callStopped) MicMute.guard(c).use { g ->
                for (cfg in experiment) {
                    ensureActive()
                    if (MicPlan.done(steps, all)) break
                    if (MicMute.inCallNow(c)) { callStopped = true; break }
                    onStep(steps.size + 1, total, "${cfg.label}, mute cleared")
                    val step = MicInput.capture(c, cfg, 1, STEP_MS, stopNow)
                    if (callStopped) break
                    steps += step
                }
                reMutes = g.reMuteCount
            }
            val after = MicMute.isMuted(c)
            val chosen = MicReport.choose(steps)
            if (chosen != null) MicInput.remember(c, chosen)
            val verdict = if (callStopped) "A call started, so the test stopped. Try again after the call." else MicReport.verdict(steps, before)
            Log.i(TAG, "mic experiment: muted $before -> $after, re-muted $reMutes, chosen ${chosen?.id}, " +
                steps.joinToString { "${it.config.id}/${it.phase}:${if (it.live) "live" else "zero"}" })
            val best = steps.firstOrNull { it.phase == 1 && it.config == chosen }
            _lastTest.value = if (best != null) MicTest(true, best.peak, best.rms, chosen!!.label, verdict)
                else MicTest(false, steps.maxOfOrNull { it.peak } ?: 0f, 0f, "", verdict)
            MicExperiment(steps, before, after, reMutes, chosen, verdict, callStopped = callStopped).also { _lastExperiment.value = it }
        } catch (e: SecurityException) {
            refuse("Driftwood can't use the microphone yet. Tap \"Grant it\" above.")
        } finally { mic.unlock() }
    }

    /** As [selfTest], with the context from an earlier call. */
    suspend fun selfTest(): MicTest = app?.let { selfTest(it) } ?: MicTest(false, 0f, 0f, "", "Voice is not set up yet.")

    // ---- options ----

    /** Pause music while listening (the ICC gives apps no echo cancelling, so loud music drowns the voice). Default on. */
    fun pauseMedia(context: Context) = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getBoolean("pause_media", true)

    fun setPauseMedia(context: Context, on: Boolean) =
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit().putBoolean("pause_media", on).apply()

    /**
     * Takes transient audio focus while listening, so players pause, and gives it back after. Players that keep playing
     * through a focus loss (the car's Bluetooth player, some apps) are paused outright too, and only those Nova paused
     * are resumed afterwards (media/MediaPauser.kt).
     */
    private class MediaPause(context: Context) {
        private val am = context.getSystemService(AudioManager::class.java)
        private val pauser = org.oceanlive.nova.media.MediaPauser(context)
        private var req: AudioFocusRequest? = null
        private var paused = false
        /** Safe to call again on a carried-over pause: the focus is kept, and only what started playing since is paused. */
        fun request() {
            if (req != null) { runCatching { pauser.pause() }; paused = true; return }
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build()
            if (runCatching { am?.requestAudioFocus(r) }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) req = r
            runCatching { pauser.pause() }
            paused = true
        }
        /** The driver said "pause": nothing Nova paused is resumed. */
        fun keepPaused() { pauser.forget() }
        fun abandon() {
            req?.let { r -> runCatching { am?.abandonAudioFocusRequest(r) } }; req = null
            if (paused) { paused = false; runCatching { pauser.resume() } }
        }
    }
}

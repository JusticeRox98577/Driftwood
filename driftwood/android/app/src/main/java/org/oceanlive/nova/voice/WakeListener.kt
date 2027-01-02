package org.oceanlive.nova.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.icc.CoastPlaySwap
import org.oceanlive.nova.ui.CoastPlaySession
import org.vosk.Recognizer
import java.util.concurrent.Executors

/**
 * "Hey Nova": an opt-in, always-on listener for the wake phrase (Settings, Voice; off by default). Pure decisions are
 * in WakeWord.kt.
 *
 * While it is switched on and the screen is on, it keeps the cabin microphone open on the config that last worked
 * (MicInput) and feeds Vosk's already-downloaded model, in grammar mode with only "hey nova" / "okay nova" / "[unk]",
 * the sound it hears (an energy gate keeps it idle in silence). Nothing it hears is sent anywhere (what follows
 * the wake phrase is handled like a tap on the mic, VoiceEngine). The car's microphone mute is
 * cleared only while it listens and put back when it stops (MicMute; never touched during a call).
 *
 * It lets go of the microphone (and puts the mute back) whenever: the screen goes off, a call is on, a phone runs CarPlay
 * or Android Auto in CoastPlay (for as long as it does), another app records, Nova's own voice session runs (the panel,
 * a spoken reply, the mic test), the switch goes off, or the CPU is busy; it comes back afterwards. On a wake it lets go
 * and opens the voice panel, which starts a normal listen. Logs timings only, never what was heard.
 */
object WakeListener {
    private const val TAG = "NovaWake"
    private const val PREFS = "voice"
    const val KEY = "hey_nova"
    private const val CHUNK = VoiceAudio.SAMPLE_RATE / 10        // 100 ms
    /** Inputs that cost a system call (the call state) are re-read this often while listening. */
    private const val CHECK_EVERY_CHUNKS = 5
    /** After a wake or a session request, the listener stays away at least this long. */
    private const val HOLD_MS = 3_000L

    private val _armed = MutableStateFlow(false)
    /** True while the listener holds the mic, waiting for "Hey Nova" (the mic button shows a dot). */
    val armed: StateFlow<Boolean> = _armed.asStateFlow()

    private val _offForPhone = MutableStateFlow(false)
    /** "Hey Nova" is off because a phone runs CarPlay or Android Auto. */
    val offForPhone: StateFlow<Boolean> = _offForPhone.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }; r.run() }, "nova-wake").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    @Volatile private var app: Context? = null
    @Volatile private var screenOn = true
    @Volatile private var otherRecording = false
    @Volatile private var holdUntil = 0L
    @Volatile private var backOffUntil = 0L
    /** Audio sessions of the listener's own recorders (the last few), known before each one starts recording. */
    private val ours = java.util.Collections.synchronizedSet(LinkedHashSet<Int>())
    /** The listener is opening the mic: recorder callbacks now may be about its own recorder, so they are ignored. */
    @Volatile private var opening = false
    @Volatile private var stopNow = false
    private var receiver: BroadcastReceiver? = null
    private var appsReceiver: BroadcastReceiver? = null
    private var sessionWatch: Job? = null
    /** When CoastPlay was last asked about its session (elapsed ms); 0: ask now. */
    @Volatile private var askedAt = 0L
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private val tracker = WakeMachine.Tracker()

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The "Hey Nova" switch (Settings, Voice). Off by default. */
    fun enabled(c: Context): Boolean = runCatching { p(c).getBoolean(KEY, false) }.getOrDefault(false)

    fun setEnabled(c: Context, on: Boolean) {
        p(c).edit().putBoolean(KEY, on).apply()
        if (on) start(c) else refresh()
    }

    /** Starts following the screen, calls and recorders (idempotent). Listens only while [WakeMachine] says so. */
    @Synchronized
    fun start(context: Context) {
        val c = context.applicationContext
        app = c
        if (loop?.isActive == true) { refresh(); return }
        screenOn = runCatching { c.getSystemService(PowerManager::class.java)?.isInteractive != false }.getOrDefault(true)
        if (receiver == null) runCatching {
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    screenOn = intent?.action != Intent.ACTION_SCREEN_OFF
                    if (!screenOn) stopNow = true
                    refresh()
                }
            }
            c.registerReceiver(r, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
            receiver = r
        }
        // CoastPlay was installed, updated, switched off or removed: its session may have ended without a word
        if (appsReceiver == null) runCatching {
            val r = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.data?.schemeSpecificPart in CoastPlaySwap.PACKAGES) { askedAt = 0L; refresh() }
                }
            }
            c.registerReceiver(r, IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
            })
            appsReceiver = r
        }
        if (recordingCallback == null) runCatching {
            val am = c.getSystemService(AudioManager::class.java) ?: return@runCatching
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    if (opening) return                     // looked at again once the mic is open
                    val others = WakeMachine.othersRecording(configs.orEmpty().map { it.clientAudioSessionId }, oursNow())
                    otherRecording = others
                    if (others && _armed.value) stopNow = true
                    refresh()
                }
            }
            am.registerAudioRecordingCallback(cb, Handler(Looper.getMainLooper()))
            recordingCallback = cb
        }
        // a session starts: the microphone is free before the phone asks for it
        sessionWatch = scope.launch { CoastPlaySession.said.collect { if (it?.session != null) stopNow = true; refresh() } }
        loop = scope.launch { supervise(c) }
    }

    /** Stops listening for good (the service ends). */
    @Synchronized
    fun stop() {
        stopNow = true
        loop?.cancel(); loop = null
        sessionWatch?.cancel(); sessionWatch = null
        val c = app ?: return
        runCatching { MicMute.restoreDeferred(c, othersNow(c)) }
        receiver?.let { runCatching { c.unregisterReceiver(it) } }; receiver = null
        appsReceiver?.let { runCatching { c.unregisterReceiver(it) } }; appsReceiver = null
        recordingCallback?.let { cb -> runCatching { c.getSystemService(AudioManager::class.java)?.unregisterAudioRecordingCallback(cb) } }
        recordingCallback = null
    }

    /** Something changed (a switch, the panel, a call): look again now. */
    fun refresh() { poke.trySend(Unit) }

    /** Nova's own voice session wants the microphone: let go now and stay away until it is over. */
    fun yieldForSession() {
        holdUntil = SystemClock.elapsedRealtime() + HOLD_MS
        if (_armed.value) stopNow = true
        refresh()
    }

    /** Nova's own voice is in use: the panel, the engine, a reply being spoken, or a request moments ago. */
    private fun session(): Boolean {
        val s = VoiceEngine.state.value
        return SystemClock.elapsedRealtime() < holdUntil || s is VoiceState.Listening || s is VoiceState.Thinking ||
            runCatching { org.oceanlive.nova.ui.VoiceUi.panel.value.open }.getOrDefault(false) || VoiceTts.busy()
    }

    /** Recordings now that aren't the listener's own (checked before opening: the callback only reports changes). */
    private fun othersNow(c: Context): Boolean = runCatching {
        val list = c.getSystemService(AudioManager::class.java)?.activeRecordingConfigurations.orEmpty()
        WakeMachine.othersRecording(list.map { it.clientAudioSessionId }, oursNow())
    }.getOrDefault(false)

    private fun oursNow(): Set<Int> = synchronized(ours) { ours.toSet() }

    /** Remembers one of the listener's recorders (the last 16 are kept, for late callbacks about them). */
    private fun addOurs(id: Int) = synchronized(ours) {
        if (id <= 0) return@synchronized
        ours += id
        while (ours.size > 16) ours.remove(ours.first())
    }

    /** A phone runs CarPlay or Android Auto in CoastPlay, as far as it last said. */
    private fun phoneSession(): Boolean =
        WakeMachine.phoneSession(CoastPlaySession.said.value?.session != null, CoastPlaySession.answeredAt, SystemClock.elapsedRealtime())

    /** Asks CoastPlay about its session where that is due; the answer comes to [sessionWatch]. Never while "Hey Nova" is off. */
    private fun askCoastPlay(c: Context) {
        val now = SystemClock.elapsedRealtime()
        if (!wanted(c) || !WakeMachine.askDue(CoastPlaySession.said.value?.let { it.session != null }, askedAt, now)) return
        askedAt = now
        CoastPlaySession.refresh(c)
    }

    /** The switch; "Hey Nova" needs voice commands on too (Settings, Voice). */
    private fun wanted(c: Context): Boolean = enabled(c) && runCatching { p(c).getBoolean("enabled", false) }.getOrDefault(false)

    private fun inputs(c: Context, checkCall: Boolean = true) = WakeMachine.Inputs(
        switchOn = wanted(c),
        screenOn = screenOn,
        modelReady = VoiceModel.isReady(c),
        permission = VoiceEngine.hasPermission(c),
        inCall = checkCall && MicMute.inCallNow(c),
        otherRecording = otherRecording,
        session = session(),
        backOffUntil = backOffUntil,
        phoneSession = phoneSession(),
    )

    private suspend fun supervise(c: Context) {
        var lastWhy: WakeMachine.Why? = null
        while (true) {
            if (!_armed.value) {
                otherRecording = othersNow(c)
                // A mute left off for an app that was recording comes back once that app stops.
                runCatching { MicMute.restoreDeferred(c, otherRecording) }
            }
            if (screenOn) askCoastPlay(c)
            val d = tracker.decide(inputs(c), SystemClock.elapsedRealtime())
            if (d is WakeMachine.Decision.Listen) {
                lastWhy = null
                _offForPhone.value = false
                val woke = withContext(thread) { listen(c) }
                // Whatever made it stop may not show as a blocker now: settle before opening the mic again.
                tracker.reset(SystemClock.elapsedRealtime())
                if (woke) onWake(c)
                continue
            }
            val why = (d as WakeMachine.Decision.Wait).why
            _offForPhone.value = why == WakeMachine.Why.PHONE_SESSION
            if (why != lastWhy) { Log.i(TAG, "waiting: $why"); lastWhy = why }
            // The model stays loaded only while the listener can soon use it.
            if (why == WakeMachine.Why.OFF || why == WakeMachine.Why.SCREEN_OFF) VoiceEngine.releaseWakeModel()
            val wait = pauseMs(why, MicMute.restorePending())
            if (wait == null) poke.receive() else withTimeoutOrNull(wait) { poke.receive() }
        }
    }

    /**
     * Pure: how long to wait before looking again. Null: until something changes ([refresh]). The switches and the
     * screen say so themselves, so nothing runs in the background while "Hey Nova" is off or the car sleeps, unless
     * a mute still has to be put back ([mutePending]).
     */
    fun pauseMs(why: WakeMachine.Why, mutePending: Boolean): Long? = when {
        why == WakeMachine.Why.SETTLING -> 300L
        (why == WakeMachine.Why.OFF || why == WakeMachine.Why.SCREEN_OFF) && !mutePending -> null
        else -> 2_000L
    }

    private fun onWake(c: Context) {
        holdUntil = SystemClock.elapsedRealtime() + HOLD_MS
        Handler(Looper.getMainLooper()).post { runCatching { org.oceanlive.nova.ui.VoiceUi.open(c) } }
    }

    /**
     * Holds the mic and listens until a wake (true) or a reason to stop (false). Releases the mic, puts the mute back
     * and unlocks the engine's mic lock before returning.
     */
    private suspend fun listen(c: Context): Boolean {
        val lock = VoiceEngine.micMutex
        if (!lock.tryLock()) { holdUntil = SystemClock.elapsedRealtime() + 1_000L; return false }
        stopNow = false
        if (phoneSession()) { lock.unlock(); return false }     // it started just now: its stop may have come before this
        var stream: MicStream? = null
        var guard: MicMute.Guard? = null
        var rec: Recognizer? = null
        // Stopped because another app started recording: the mute is left off for it (MicMute.restoreDeferred).
        var forOtherApp = false
        val t0 = SystemClock.elapsedRealtime()
        try {
            // A model that doesn't load won't a second later: without this pause it would be tried over and over.
            val model = VoiceEngine.wakeModel(c) ?: run { backOffUntil = SystemClock.elapsedRealtime() + 10 * 60_000L; return false }
            rec = Recognizer(model, VoiceAudio.SAMPLE_RATE.toFloat(), WakeWord.GRAMMAR).also { runCatching { it.setWords(true) } }
            guard = MicMute.guard(c)
            opening = true
            stream = try { MicInput.openInstant(c, onSession = ::addOurs) { stopNow } } catch (e: SecurityException) { null }
                finally { opening = false }
            if (stream == null) { backOffUntil = SystemClock.elapsedRealtime() + 30_000L; Log.w(TAG, "mic didn't open; trying again later"); return false }
            addOurs(stream.sessionId)
            // Callbacks were ignored while opening: look now, with all of the listener's own sessions known.
            otherRecording = othersNow(c)
            if (otherRecording) { forOtherApp = true; return false }
            _armed.value = true
            Log.i(TAG, "listening (${stream.config.label}, ready in ${SystemClock.elapsedRealtime() - t0} ms)")
            val buf = ShortArray(CHUNK)
            val gate = WakeGate()
            val preRoll = ArrayDeque<ShortArray>()
            var open = false
            var chunks = 0
            var busyMs = 0L; var audioMs = 0L
            val am = c.getSystemService(AudioManager::class.java)
            var music = false
            while (coroutineContextActive()) {
                if (stopNow && phoneSession()) otherRecording = othersNow(c)          // the phone may have the microphone already
                if (stopNow || guard.callSeen) { forOtherApp = otherRecording && !guard.callSeen; return false }
                if (++chunks % CHECK_EVERY_CHUNKS == 0) {
                    askCoastPlay(c)
                    val why = WakeMachine.blocker(inputs(c, checkCall = false), SystemClock.elapsedRealtime())   // calls: the guard watches
                    if (why != null) {
                        if (why == WakeMachine.Why.PHONE_SESSION) otherRecording = othersNow(c)
                        forOtherApp = why == WakeMachine.Why.OTHER_APP_RECORDING || why == WakeMachine.Why.PHONE_SESSION && otherRecording
                        return false
                    }
                    music = runCatching { am?.isMusicActive == true }.getOrDefault(false)
                    val back = WakeMachine.backOffMs(busyMs, audioMs)
                    if (back > 0) {
                        backOffUntil = SystemClock.elapsedRealtime() + back
                        Log.i(TAG, "CPU busy (decode $busyMs ms over $audioMs ms of audio): pausing ${back / 1000} s")
                        return false
                    }
                    if (audioMs >= 10_000) { busyMs = 0; audioMs = 0 }
                }
                val n = stream.read(buf)
                if (n < 0) { backOffUntil = SystemClock.elapsedRealtime() + 10_000L; return false }
                if (n == 0) { SystemClock.sleep(10); continue }
                val chunk = buf.copyOf(n)
                val loud = gate.feed(VoiceAudio.rms(chunk, n), music)
                if (!loud) {
                    if (open) {
                        // The sound ended: what the recogniser has is final now.
                        open = false
                        val t = SystemClock.elapsedRealtime()
                        val woke = WakeWord.detect(rec.finalResult)
                        rec.reset()
                        busyMs += SystemClock.elapsedRealtime() - t
                        if (woke) return wake(t0)
                    }
                    preRoll.addLast(chunk); while (preRoll.size > gate.preRollChunks) preRoll.removeFirst()
                    continue
                }
                val t = SystemClock.elapsedRealtime()
                if (!open) { open = true; for (p in preRoll) rec.acceptWaveForm(p, p.size); preRoll.clear() }
                val final = rec.acceptWaveForm(chunk, n)
                val woke = if (final) WakeWord.detect(rec.result) else {
                    // Said without a pause after it ("hey nova, what's my range"): settle as soon as the phrase is in.
                    val partial = VoiceGrammar.field(rec.partialResult, "partial")
                    if (WakeWord.PHRASES.any { it in partial }) WakeWord.detect(rec.finalResult).also { rec.reset() } else false
                }
                busyMs += SystemClock.elapsedRealtime() - t
                audioMs += VoiceAudio.SAMPLE_RATE.let { n * 1000L / it }
                if (woke) return wake(t0)
            }
            return false
        } catch (e: Throwable) {
            Log.w(TAG, "listener stopped: ${e.javaClass.simpleName}")
            backOffUntil = SystemClock.elapsedRealtime() + 30_000L
            return false
        } finally {
            _armed.value = false
            opening = false
            runCatching { stream?.release() }
            runCatching { guard?.close(restore = !forOtherApp) }
            runCatching { rec?.close() }
            VoiceEngine.wakeDone()
            lock.unlock()
        }
    }

    private fun wake(t0: Long): Boolean {
        Log.i(TAG, "wake phrase after ${SystemClock.elapsedRealtime() - t0} ms of listening")
        return true
    }

    private suspend fun coroutineContextActive(): Boolean = kotlin.coroutines.coroutineContext.isActive
}

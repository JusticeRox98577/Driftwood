package org.oceanlive.nova.copilot

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.oceanlive.nova.voice.StatusKind
import org.oceanlive.nova.voice.VoiceIntent

/** The copilot's replies when it can't answer, and the offline fallback. Pure, unit-tested. */
object CopilotFallback {
    const val OFFLINE = "I can't reach the copilot right now."
    const val SIGNED_OUT = "The copilot needs you to sign in again. Do it in Settings, Copilot, while parked."
    const val LIMIT = "You've reached today's copilot limit. Voice commands still work."
    const val DISABLED = "The copilot isn't available right now. Voice commands still work."
    const val FAILED = "Sorry, the copilot had a problem. Try asking again."
    const val TOO_MANY = "Sorry, I couldn't work that out. Try asking it a simpler way."
    const val TOO_LONG = "That conversation got long. Ask me again from the start."
    const val TIMEOUT = "The copilot is taking too long. Try again in a moment."
    /** Settings note only: the on-car fallback (used when Ocean Live can't be reached) is slow on this car. */
    const val SLOW_CPU = "When Ocean Live can't be reached, questions are recognised on the car, which is slow on this car's computer. Voice commands are not affected."
    const val COMMANDS_HINT = "Commands like \"find a fast charger\" or \"what's my range\" still work."

    fun message(kind: CopilotError.Kind): String = when (kind) {
        CopilotError.Kind.OFFLINE -> OFFLINE
        CopilotError.Kind.SIGNED_OUT -> SIGNED_OUT
        CopilotError.Kind.LIMIT -> LIMIT
        CopilotError.Kind.DISABLED -> DISABLED
        CopilotError.Kind.STALE, CopilotError.Kind.SERVER -> FAILED
        CopilotError.Kind.TOO_MANY_ROUNDS -> TOO_MANY
        CopilotError.Kind.TOO_LONG -> TOO_LONG
    }

    /**
     * Offline: the local command closest to the question, answered on the car without the copilot ("will I make it"
     * -> range, "is my 12 volt ok" -> the 12 V check). Null when nothing local fits.
     */
    fun localIntent(question: String): VoiceIntent? {
        val q = " " + question.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ") + " "
        fun has(vararg w: String) = w.any { q.contains(" $it ") || (it.contains(' ') && q.contains(it)) }
        return when {
            has("12 volt", "twelve volt", "12v", "small battery", "aux battery", "auxiliary battery") -> VoiceIntent.Status(StatusKind.BATTERY_12V)
            has("range", "make it", "how far", "miles left", "kilometers left", "kilometres left", "get there") -> VoiceIntent.Status(StatusKind.RANGE)
            has("charger", "chargers", "charging station", "supercharger", "plug in") -> VoiceIntent.FindCharger(fast = has("fast", "quick", "dc", "rapid"))
            has("battery", "percent", "charge level", "state of charge", "soc") -> VoiceIntent.Status(StatusKind.BATTERY)
            has("cold", "hot", "temperature", "weather", "outside") -> VoiceIntent.Status(StatusKind.OUTSIDE_TEMP)
            else -> null
        }
    }
}

/**
 * The copilot on the car: one conversation at a time, its state for [ui] (ui/CopilotCard.kt), and the follow-up
 * window. Called from VoiceActions (on a background thread) with the dictated question; never on the main thread.
 */
object CopilotSession {
    /** A follow-up must come within this long of the last answer. */
    const val FOLLOW_UP_MS = 90_000L
    /**
     * The whole question, all rounds included. Above the server's tool-round deadline (ask-proxy COPILOT_TOOLS_MS;
     * it should be ~40 s) plus one answer round, so the server's "answer from what you have" call can finish before
     * the car gives up. plan_route alone may take 35 s (CopilotTools.timeoutMs).
     */
    const val QUESTION_TIMEOUT_MS = 75_000L

    enum class Phase { IDLE, THINKING, ANSWER, ERROR }

    data class Ui(
        val phase: Phase = Phase.IDLE,
        val question: String = "",
        /** What the copilot is doing ("Checking chargers…"), while THINKING. */
        val activity: String? = null,
        val answer: String? = null,
        val error: String? = null,
        val at: Long = 0L,
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    /** The question's work (the tool loop). */
    @Volatile private var job: Job? = null
    /** The caller waiting for it ([ask]); cancelled too by [cancel], so the caller is released at once. */
    @Volatile private var waiter: Job? = null
    private var loop: CopilotLoop? = null
    private var car: CopilotCarAndroid? = null
    private var lastAnswerAt = 0L

    /** Words for the card while a tool runs. */
    fun activityOf(uses: List<CopilotProtocol.ToolUse>): String? = uses.firstOrNull()?.let {
        when (CopilotTools.canonical(it.name)) {
            CopilotTools.CHARGERS -> "Checking chargers…"
            CopilotTools.TRIPS -> "Looking at your trips…"
            CopilotTools.WEATHER -> "Checking the weather…"
            CopilotTools.PLAN_ROUTE -> "Planning the route…"
            CopilotTools.NAVIGATE -> "Starting navigation…"
            CopilotTools.BATTERY_12V -> "Checking the 12 V battery…"
            else -> "Checking the car…"
        }
    }

    /** "en-US" from a locale: language and region only, so extensions ("-u-...") never fail the server's check. */
    fun langTag(l: java.util.Locale): String {
        val lang = l.language.takeIf { it.matches(Regex("[A-Za-z]{2,3}")) } ?: return "en-US"
        val region = l.country.takeIf { it.matches(Regex("[A-Za-z]{2}|[0-9]{3}")) }
        return if (region != null) "$lang-$region" else lang
    }

    /** The context sent with a question: units, time, driving. Never a position. */
    fun contextOf(c: Context): CopilotProtocol.Context {
        val units = if (org.oceanlive.nova.Prefs(c).units == "km") "km" else "mi"
        return CopilotProtocol.Context(
            units = units,
            temp = if (units == "mi") "F" else "C",
            localTime = java.time.OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString(),
            driving = !org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle),
            lang = langTag(java.util.Locale.getDefault()),
        )
    }

    /**
     * Asks [question] (a follow-up when one is still open) and returns the answer: speech for TTS, display for the
     * panel. Failures come back as worded replies (the offline fallback answers locally where it can).
     */
    suspend fun ask(c: Context, question: String, localAnswer: (VoiceIntent) -> String? = { null }): CopilotProtocol.Answer = lock.withLock {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        val l = loop?.takeIf { it.canFollowUp && now - lastAnswerAt < FOLLOW_UP_MS }
        val follow = l != null
        val cr = car?.takeIf { follow } ?: CopilotCarAndroid(app).also { car = it }
        val lp = l ?: CopilotLoop(CopilotClient.transport(app), { u -> CopilotTools.dispatch(u, cr) }, org.oceanlive.nova.icc.AppLibrary.id(app),
            onRound = { r, uses -> if (r > 0) _ui.value = _ui.value.copy(activity = activityOf(uses)) }).also { loop = it }
        cr.noteDriverText(question)
        _ui.value = Ui(Phase.THINKING, question, "Thinking…", at = now)
        org.oceanlive.nova.voice.VoiceEngine.holdModel(true)
        // The loop runs in its own job; this caller only waits for it. A timeout or cancel() stops the waiting at once
        // and abandons that loop (its HTTP calls disconnect on cancel), so the lock is free for the next question.
        val d = scope.async { if (follow) lp.followUp(question) else lp.ask(question, contextOf(app)) }
        job = d
        waiter = currentCoroutineContext()[Job]
        fun abandon() { d.cancel(); if (loop === lp) { loop = null; car = null } }
        try {
            val a = CopilotProtocol.clamped(withTimeout(QUESTION_TIMEOUT_MS) { d.await() })
            lastAnswerAt = System.currentTimeMillis()
            _ui.value = _ui.value.copy(phase = Phase.ANSWER, activity = null, answer = a.display, at = lastAnswerAt)
            a
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            abandon()
            fail(question, CopilotFallback.TIMEOUT)
        } catch (e: kotlinx.coroutines.CancellationException) {
            abandon()
            _ui.value = Ui()
            throw e
        } catch (e: Throwable) {
            val err = CopilotClient.errorOf(e)
            var words = CopilotFallback.message(err.kind)
            if (err.kind == CopilotError.Kind.OFFLINE) {
                val local = CopilotFallback.localIntent(question)?.let { runCatching { localAnswer(it) }.getOrNull() }
                words = if (local != null) "$words $local" else "$words ${CopilotFallback.COMMANDS_HINT}"
            }
            fail(question, words)
        } finally {
            job = null
            waiter = null
            org.oceanlive.nova.voice.VoiceEngine.holdModel(false)
        }
    }

    private fun fail(question: String, words: String): CopilotProtocol.Answer {
        _ui.value = Ui(Phase.ERROR, question, error = words, at = System.currentTimeMillis())
        return CopilotProtocol.Answer(words, words)
    }

    /**
     * [ask] for callers on a plain background thread (VoiceActions.run). Blocks until the answer; [cancel] (the
     * voice panel closed) ends it at once. Never call it on the main thread.
     */
    fun askBlocking(c: Context, question: String, localAnswer: (VoiceIntent) -> String? = { null }): CopilotProtocol.Answer {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "copilot on the main thread" }
        return try { runBlocking(Dispatchers.IO) { ask(c, question, localAnswer) } }
        catch (e: kotlinx.coroutines.CancellationException) { CopilotProtocol.Answer("", "") }
    }

    /** Abandons the question under way at once (the conversation can't be followed up after that). */
    fun cancel() { job?.cancel(); waiter?.cancel() }

    /** A question is being worked on (the UI keeps music paused and offers to cancel). */
    val thinking: Boolean get() = _ui.value.phase == Phase.THINKING

    /** Clears the card; while thinking, a tap on the card cancels the question. */
    fun dismiss() { if (_ui.value.phase == Phase.THINKING) cancel() else _ui.value = Ui() }

    /** Forgets the conversation (sign-out, copilot switched off). */
    fun reset() { cancel(); loop = null; car = null; lastAnswerAt = 0L; _ui.value = Ui() }
}

package org.oceanlive.nova.voice

/**
 * Pure parts of "Hey Nova" (unit-tested in WakeWordTest): the wake grammar, the rule that decides a detection from
 * Vosk's per-word results, the energy gate that keeps the recogniser idle in silence, and the state machine that says
 * when the listener may hold the microphone. The Android side is WakeListener.kt.
 *
 * The listener uses the voice model Nova already has, in grammar mode with only "hey nova", "okay nova" and "[unk]"
 * (anything else), so it costs little CPU and nothing leaves the car. A phrase counts only when both words are clear
 * enough and long enough ([Rule]): a word cut short, or mumbled into "[unk]", is not a wake.
 */
object WakeWord {
    val PHRASES = listOf("hey nova", "okay nova")
    private val FIRST = setOf("hey", "okay")

    /** The Vosk grammar: the two phrases plus "[unk]" for everything else. */
    val GRAMMAR: String = VoiceGrammar.json(PHRASES)

    /** How sure and how long the words must be. Times in seconds (Vosk's word times). */
    data class Rule(
        val minFirstConf: Double = 0.70,
        val minNovaConf: Double = 0.85,
        val minFirstSec: Double = 0.10,
        val minNovaSec: Double = 0.22,
        val maxGapSec: Double = 0.45,
        val minPhraseSec: Double = 0.38,
        val maxPhraseSec: Double = 1.8,
    )

    /**
     * Whether [words] (one Vosk result, with word confidences and times) hold a wake phrase: "hey" or "okay" right
     * before "nova", each confident and long enough, close together, the whole phrase neither clipped nor dragged out.
     */
    fun detect(words: List<Dictation.Word>, rule: Rule = Rule()): Boolean {
        for (i in 1 until words.size) {
            val a = words[i - 1]; val b = words[i]
            if (a.word !in FIRST || b.word != "nova") continue
            if (a.start < 0 || a.end < 0 || b.start < 0 || b.end < 0) continue
            val ok = a.conf >= rule.minFirstConf && b.conf >= rule.minNovaConf &&
                a.end - a.start >= rule.minFirstSec && b.end - b.start >= rule.minNovaSec &&
                b.start - a.end <= rule.maxGapSec &&
                (b.end - a.start) in rule.minPhraseSec..rule.maxPhraseSec
            if (ok) return true
        }
        return false
    }

    /** [detect] on one of Vosk's result JSON objects. */
    fun detect(json: String?, rule: Rule = Rule()): Boolean = detect(Dictation.words(json), rule)
}

/**
 * Feeds the recogniser only around sound: a chunk louder than the noise floor opens the gate (with [preRollChunks]
 * before it, so the start of "hey" isn't lost), and it stays open [holdChunks] after the sound. In a quiet cabin the
 * recogniser then does nothing at all. Pure.
 *
 * Music on the speakers would keep the gate open (and the Atom decoding) almost all the time, so: while music plays
 * the bar is [musicOverFloor] instead of [overFloor] (the driver's voice over music is still well above it), and loud
 * sound that goes on past [steadyChunks] (music, not a short phrase) becomes the floor quickly.
 */
class WakeGate(
    private val overFloor: Float = 2.5f,
    private val minRms: Float = 0.004f,
    val preRollChunks: Int = 3,
    private val holdChunks: Int = 12,
    private val musicOverFloor: Float = 4f,
    private val steadyChunks: Int = 30,
) {
    private var floor = -1f
    private var hold = 0
    private var loudRun = 0

    /** Whether the chunk with this [rms] (0..1) should go to the recogniser. [music]: music is playing. */
    fun feed(rms: Float, music: Boolean = false): Boolean {
        val bar = if (music) musicOverFloor else overFloor
        val loud = rms > maxOf(minRms, if (floor < 0) 0f else floor * bar)
        loudRun = if (loud) loudRun + 1 else 0
        // The floor follows quiet audio quickly and loud audio very slowly (speech doesn't become the floor), unless
        // the loud sound has gone on for a while (about 3 s): then it is the background, and followed quickly too.
        val up = when {
            !loud -> 0.02f
            loudRun > steadyChunks -> 0.05f
            else -> 0.002f
        }
        floor = when {
            floor < 0 -> rms
            rms < floor -> floor + (rms - floor) * 0.3f
            else -> floor + (rms - floor) * up
        }
        if (loud) { hold = holdChunks; return true }
        if (hold > 0) { hold--; return true }
        return false
    }
}

/**
 * When "Hey Nova" may hold the microphone. Pure: [decide] turns what is going on into listen or wait (with why).
 *
 * It listens only while every one of these holds: the switch is on, the screen is on, the model and the microphone
 * permission are there, no call (MicMute's rules), no CarPlay or Android Auto session in CoastPlay (Android 8.1 lets one app
 * record: Siri, Gemini and calls get it), no other app recording (a phone app, Alexa), Nova's own
 * voice session isn't running (the panel, a spoken reply, the mic test), and the CPU isn't swamped (it backs off).
 * When a reason goes away it comes back after [resumeMs], so a reply that has just ended doesn't wake it.
 */
object WakeMachine {
    enum class Why { OFF, SCREEN_OFF, NO_MODEL, NO_PERMISSION, CALL, PHONE_SESSION, OTHER_APP_RECORDING, SESSION, BUSY_CPU, SETTLING }

    data class Inputs(
        val switchOn: Boolean,
        val screenOn: Boolean,
        val modelReady: Boolean,
        val permission: Boolean,
        val inCall: Boolean,
        val otherRecording: Boolean,
        val session: Boolean,
        /** Elapsed-ms until which the listener backs off (a slow CPU); 0 = none. */
        val backOffUntil: Long = 0L,
        /** A phone runs CarPlay or Android Auto in CoastPlay ([phoneSession]). */
        val phoneSession: Boolean = false,
    )

    sealed interface Decision {
        data object Listen : Decision
        data class Wait(val why: Why) : Decision
    }

    const val RESUME_MS = 1_500L

    /** The reason not to listen right now, in order of importance; null when nothing stands in the way. */
    fun blocker(i: Inputs, now: Long): Why? = when {
        !i.switchOn -> Why.OFF
        !i.screenOn -> Why.SCREEN_OFF
        !i.modelReady -> Why.NO_MODEL
        !i.permission -> Why.NO_PERMISSION
        i.inCall -> Why.CALL
        i.phoneSession -> Why.PHONE_SESSION
        i.session -> Why.SESSION
        i.otherRecording -> Why.OTHER_APP_RECORDING
        now < i.backOffUntil -> Why.BUSY_CPU
        else -> null
    }

    /** Remembers when the last blocker went away, so listening resumes only after [RESUME_MS]. */
    class Tracker(private val resumeMs: Long = RESUME_MS) {
        private var clearSince = -1L
        var last: Decision = Decision.Wait(Why.OFF); private set

        fun decide(i: Inputs, now: Long): Decision {
            val why = blocker(i, now)
            last = when {
                why != null -> { clearSince = -1L; Decision.Wait(why) }
                last is Decision.Listen -> Decision.Listen
                clearSince < 0 -> { clearSince = now; if (resumeMs <= 0) Decision.Listen else Decision.Wait(Why.SETTLING) }
                now - clearSince >= resumeMs -> Decision.Listen
                else -> Decision.Wait(Why.SETTLING)
            }
            return last
        }

        /**
         * The listener stopped without a blocker the tracker saw (it yielded, or the mic's state changed): settle for
         * [resumeMs] again before re-opening, so it never opens and closes the mic in a tight loop.
         */
        fun reset(now: Long) {
            last = Decision.Wait(Why.SETTLING)
            clearSince = now
        }
    }

    /** While a session runs, or as long as CoastPlay hasn't answered, it is asked this often: it may have ended without a word. */
    const val ASK_MS = 30_000L
    /** A session counts this long after CoastPlay last answered: one that is gone or hangs doesn't keep "Hey Nova" off. */
    const val ANSWER_MS = 90_000L

    /** [running]: CoastPlay's last answer, given at [answeredAt]. */
    fun phoneSession(running: Boolean, answeredAt: Long, now: Long): Boolean = running && now - answeredAt < ANSWER_MS

    /** Time to ask CoastPlay again. [running] null: it hasn't answered yet. No session: it says itself when one starts. [askedAt] 0: never asked. */
    fun askDue(running: Boolean?, askedAt: Long, now: Long): Boolean = askedAt == 0L || running != false && now - askedAt >= ASK_MS

    /** Another app is recording: any active recording that isn't one of Nova's own sessions ([ours]). */
    fun othersRecording(sessionIds: List<Int>, ours: Set<Int>): Boolean = sessionIds.any { it !in ours }

    /**
     * Back off when the recogniser costs too much: [busyMs] of decoding over [audioMs] of audio above [maxShare] (a
     * quarter of one core) means it would crowd the Atom (navigation, maps). Returns how long to pause, 0 for none.
     */
    fun backOffMs(busyMs: Long, audioMs: Long, maxShare: Double = 0.25, pauseMs: Long = 10_000L): Long =
        if (audioMs >= 2_000 && busyMs > audioMs * maxShare) pauseMs else 0L
}

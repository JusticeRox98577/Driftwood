package org.oceanlive.nova.voice

/**
 * Pure decisions for the copilot's dictation mode (unit-tested in DictationTest).
 *
 * While the copilot is on, only the cheap grammar recogniser (A, the command phrases) runs as the owner speaks; the
 * utterance's PCM is kept in memory. When the mic closes, A's answer is taken at once if it is clearly a command
 * ([fastPath], called with no partial B); its audio is never sent. Otherwise the free text B (the server's transcript
 * from /copilot/stt, or the car's own free Vosk decode of the buffered audio as a fallback, see CloudStt) decides
 * ([route]): a car control is refused locally, a command B caught runs locally, anything else is a copilot question.
 */
object Dictation {
    /** Every grammar word must be at least this sure for the fast path. */
    const val MIN_CONF = 0.80
    /** Above this real-time factor the on-car fallback decode is slow (an informational flag; the copilot never pauses). */
    const val MAX_RTF = 1.0
    /** RTF is judged only on utterances at least this long (short ones are dominated by start-up). */
    const val MIN_AUDIO_MS_FOR_RTF = 2_000L

    /**
     * Speech that goes on this long after the grammar's last word is more than the command it heard (a question that
     * starts like one: "find a fast charger that has coffee", the grammar keeping only "find a fast charger").
     */
    const val MAX_TRAILING_SPEECH_MS = 700L

    /** A grammar word: its confidence and, when Vosk gave them, its start and end in seconds from the stream's start (-1 if not). */
    data class Word(val word: String, val conf: Double, val start: Double = -1.0, val end: Double = -1.0)

    /** Where the recognised words came from. */
    enum class Source { GRAMMAR, DICTATION }

    /** What to do with an utterance once the mic has closed. */
    sealed interface Route {
        /** Run as a voice command, as today ([text] parses to a command or a car control). */
        data class Command(val text: String, val source: Source) : Route
        /** Send to the copilot. */
        data class Ask(val text: String) : Route
        /** Nothing usable was heard. */
        data object Nothing : Route
    }

    /** Words with confidence from a Vosk result JSON made with setWords(true): "result":[{"conf":..,"word":".."}]. */
    fun words(json: String?): List<Word> {
        if (json == null) return emptyList()
        val out = ArrayList<Word>()
        val obj = Regex("\\{[^{}]*\\}")
        val body = json.substringAfter("\"result\"", "")
        if (body.isEmpty()) return out
        for (m in obj.findAll(body)) {
            val s = m.value
            val w = VoiceGrammar.field(s, "word")
            val c = Regex("\"conf\"\\s*:\\s*([0-9.eE+-]+)").find(s)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            fun num(k: String) = Regex("\"$k\"\\s*:\\s*([0-9.eE+-]+)").find(s)?.groupValues?.get(1)?.toDoubleOrNull() ?: -1.0
            if (w.isNotEmpty()) out += Word(w, c, num("start"), num("end"))
        }
        return out
    }

    /** A real command: not Unknown, not a place to navigate to, not a car control (those wait for dictation). */
    fun isCommand(i: VoiceIntent): Boolean =
        i !is VoiceIntent.Unknown && i !is VoiceIntent.NavigateElsewhere && i !is VoiceIntent.CarControl && i !is VoiceIntent.AskCopilot

    /**
     * The grammar recogniser's answer can be used at once (dictation is cancelled): it parses to a command, has no
     * "[unk]", every word is at least [MIN_CONF] sure, and dictation's partial so far doesn't disagree.
     * [rawA] is A's text before "[unk]" was removed. [speechEndMs]: where the utterance's speech ends (CloudStt's
     * level-based [CloudStt.speechEndMs], same clock as the words' times); speech going on more than
     * [MAX_TRAILING_SPEECH_MS] past A's last word means more was said than A's command, so no fast path.
     */
    fun fastPath(rawA: String, wordsA: List<Word>, partialB: String, parse: (String) -> VoiceIntent,
                 speechEndMs: Long? = null): Boolean {
        val textA = VoiceGrammar.clean(rawA)
        if (textA.isEmpty() || rawA.contains(VoiceGrammar.UNK)) return false
        if (wordsA.any { it.word == VoiceGrammar.UNK }) return false
        val a = parse(textA)
        if (!isCommand(a)) return false
        if (wordsA.isEmpty() || wordsA.any { it.conf < MIN_CONF }) return false
        val lastEnd = wordsA.last().end
        if (speechEndMs != null && lastEnd >= 0 && speechEndMs - (lastEnd * 1000).toLong() > MAX_TRAILING_SPEECH_MS) return false
        val b = VoiceGrammar.clean(partialB)
        if (b.isEmpty()) return true
        // B heard more than a command: a question that starts like one ("find a fast charger that has coffee").
        if (wordCount(b) > wordCount(textA) + 2 || looksLikeQuestion(b)) return false
        val pb = parse(b)
        return when {
            pb is VoiceIntent.CarControl -> false
            isCommand(pb) -> pb.javaClass == a.javaClass        // a different command: wait for B's final words
            else -> true                                        // B is a little behind or noisier
        }
    }

    private val WAKE = setOf("hey", "hi", "ok", "okay", "nova", "please", "so", "um", "uh")
    private val QUESTION_START = setOf("why", "will", "would", "should", "could", "can", "how", "which", "when", "where",
        "who", "what", "does", "did", "do", "is", "are", "am", "was", "were", "has", "have", "shall")
    private val QUESTION_PARTS = listOf(" that has ", " that have ", " with ", " on my way", " on the way", " along ",
        " before ", " after ", " if ", " because ", " compared ", " than ", " enough ", " make it ")

    /**
     * Free speech that is more than a command: a long utterance, or one worded as a question beyond the few
     * question-shaped commands ("what's my range": short, so still a command).
     */
    fun looksLikeQuestion(text: String): Boolean {
        val t = VoiceGrammar.normalize(text).split(' ').filter { it.isNotEmpty() }
            .dropWhile { it in WAKE }.joinToString(" ").replace("'s ", " is ")
        val n = wordCount(t)
        if (n > 8) return true
        if (n <= 4) return false
        val first = t.substringBefore(' ')
        return first in QUESTION_START || QUESTION_PARTS.any { " $t ".contains(it) }
    }

    /** After dictation's final text [textB] (A's [textA] as the fallback when B heard nothing). */
    fun route(textA: String, textB: String, parse: (String) -> VoiceIntent): Route {
        val b = VoiceGrammar.clean(textB)
        val a = VoiceGrammar.clean(textA)
        if (b.isEmpty()) {
            if (a.isEmpty()) return Route.Nothing
            return Route.Command(a, Source.GRAMMAR)    // dictation failed: behave as without the copilot
        }
        val pb = parse(b)
        return when {
            pb is VoiceIntent.CarControl || pb is VoiceIntent.Climate -> Route.Command(b, Source.DICTATION)   // done or refused on the car, never asked
            isCommand(pb) && !looksLikeQuestion(b) -> Route.Command(b, Source.DICTATION)
            wordCount(b) < 2 && isCommand(parse(a)) -> Route.Command(a, Source.GRAMMAR)
            // Road noise or a cough decodes as "the" or "uh huh": never worth a copilot round. Too few real words
            // goes to the command parser, which answers "didn't catch that" (or runs the grammar's command).
            realWords(b) < MIN_ASK_WORDS -> if (isCommand(parse(a))) Route.Command(a, Source.GRAMMAR) else Route.Command(b, Source.DICTATION)
            else -> Route.Ask(b)
        }
    }

    /** A copilot question has at least this many words besides wake and filler words. */
    const val MIN_ASK_WORDS = 3

    private val FILLER = WAKE + setOf("the", "a", "an", "uh", "huh", "hmm", "mm", "ah", "oh", "er", "yeah", "yes", "no", "and")

    /** Words that carry meaning: the wake word, fillers and articles not counted. */
    fun realWords(text: String): Int = VoiceGrammar.normalize(text).split(' ').count { it.isNotBlank() && it !in FILLER }

    fun wordCount(s: String) = s.split(' ').count { it.isNotBlank() }

    /** Real-time factor: decode time over audio time. */
    fun rtf(decodeMs: Long, audioMs: Long): Double = if (audioMs <= 0) 0.0 else decodeMs.toDouble() / audioMs

    /** Whether one utterance's numbers show the ICC is too slow for dictation. */
    fun tooSlow(decodeMs: Long, audioMs: Long): Boolean = audioMs >= MIN_AUDIO_MS_FOR_RTF && rtf(decodeMs, audioMs) > MAX_RTF
}

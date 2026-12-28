package org.oceanlive.nova.cluster

/**
 * The line under the lights: what the lit warnings are, in words, red ones first, and whether any light can't be read. The
 * lights themselves always all show; the line only says it, so what has no room in it is counted, never dropped silently.
 * Pure.
 */
object WarningWords {
    data class Word(val text: String, val color: TelltaleColor)

    /** [more]: lit warnings beyond [words]. [unread]: what can't be read, or null. */
    data class Line(val words: List<Word>, val more: Int, val unread: String?) {
        val text: String get() = (words.map { it.text } + listOfNotNull(if (more > 0) "$more more" else null, unread)).joinToString(" · ")
    }

    /** Side by side: two warnings, so the line stays one line that is read at a glance. */
    const val ROOM = 2

    /** [most]: how many warnings the place has room for. */
    fun of(lights: List<Telltale>, unread: List<Telltale> = emptyList(), most: Int = ROOM): Line {
        // red before amber; within a colour the lights' own order
        val said = lights.filter { it.words != null }.sortedBy { it.color.ordinal }.mapNotNull { t -> t.words?.let { Word(it, t.color) } }
        return Line(said.take(most), (said.size - most).coerceAtLeast(0), unreadWords(unread))
    }

    /** From the longest to the shortest way to say it, for a line that isn't as wide as the display: the first that fits is shown. */
    fun ways(lights: List<Telltale>, unread: List<Telltale> = emptyList()): List<Line> {
        val short = if (unread.isNotEmpty()) "${unread.size} not read" else null
        val all = (ROOM downTo 1).flatMap { n -> of(lights, unread, n).let { l -> listOfNotNull(l, short?.takeIf { l.words.isNotEmpty() }?.let { l.copy(unread = it) }) } }
        // so many at once that not even that has room: the fault alone, without what to do ("Drive system fault")
        val last = all.last().let { l -> l.copy(words = l.words.map { it.copy(text = it.text.substringBefore(':')) }) }
        return (all + last).distinct()
    }

    /** "ABS fault: not read" for one, "12 warning lights can't be read" for more. */
    private fun unreadWords(unread: List<Telltale>): String? = when (unread.size) {
        0 -> null
        1 -> "Can't be read: ${unread[0].label}"
        else -> "${unread.size} warning lights can't be read"
    }
}

/**
 * The ground a turn signal's arrow brings with it on a light display: there from its first flash until [keepMs] after the
 * last, so that nothing but the arrow itself blinks. Pure: give it the lamp and a clock.
 */
class FlashGround(private val keepMs: Long = KEEP_MS) {
    private var litAt: Long? = null

    fun update(lit: Boolean, nowMs: Long): Boolean {
        if (lit) litAt = nowMs
        return litAt?.let { nowMs - it < keepMs } ?: false
    }

    /** Longer than the dark half of the slowest blinking there is (60 a minute). */
    companion object { const val KEEP_MS = 1_000L }
}

/**
 * The check of the lights when the car is switched on, as the rules ask (FMVSS 105/135, 126, 138): every warning light lit
 * for [forMs] while the car stands in Park, so a driver sees that they work. Pure: give it the state and a clock.
 */
class LampCheck(private val forMs: Long = FOR_MS) {
    private var wasOn: Boolean? = null
    private var since: Long? = null

    /**
     * Whether the lights are lit for the check at [nowMs]. Only from switching on: [ignition] was read off and is read on now.
     * Null, nothing read of it, is neither: a link that was gone for a moment, or a screen that starts later, checks nothing.
     */
    fun update(ignition: Boolean?, parked: Boolean, nowMs: Long): Boolean {
        if (ignition == true && wasOn == false && parked) since = nowMs
        if (ignition != null) wasOn = ignition
        if (!parked || ignition != true) since = null       // never over a real warning on the road
        val s = since ?: return false
        if (nowMs - s >= forMs) since = null
        return since != null
    }

    /** How long until [update] answers differently by itself; null: it won't. */
    fun msUntilChange(nowMs: Long): Long? = since?.let { (it + forMs - nowMs).coerceAtLeast(0) }

    companion object { const val FOR_MS = 2_500L }
}

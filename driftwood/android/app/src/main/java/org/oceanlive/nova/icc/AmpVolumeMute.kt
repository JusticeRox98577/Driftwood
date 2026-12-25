package org.oceanlive.nova.icc

/**
 * Speakers on/off by touch: tapping the strip's volume place turns the speakers off; tapping again, or turning the volume
 * up, turns them on. Off is the amplifier's own mute (VhalBridge.writeMute, ICC_MUTECTRL; read back as AMP_MUTECTRLSTS),
 * which leaves its level alone, but only where that may go out (VhalBridge.mayMute). Everywhere else it is the level 0, as in
 * every version up to 2.5.2, with the level before it remembered; whatever sends a level again (Fisker's launcher does, all
 * the time) undoes that one.
 *
 * The pure part (AmpVolumeMuteTest). The state is kept in prefs (CarButtonsRunner) so a restart keeps it.
 */
object AmpMute {
    /** The level put back when the remembered one is 0 or not known, and the most when the driver had turned it down to 0. */
    const val DEFAULT_RESTORE = 10
    const val PREF_MUTED = "ampMuted"
    const val PREF_SAVED = "ampMuteSaved"
    const val PREF_SEEN = "ampMuteSeen"

    /**
     * [muted]: the speakers are off, as last sent or read; [saved]: the level to put back (null: not known); [seen]: the
     * amplifier's mute reading may change [muted]. After speakers off/on was sent it may not until it has said the same
     * once: a car whose reading comes late, or never changes, can't turn the strip round.
     */
    data class State(val muted: Boolean = false, val saved: Int? = null, val seen: Boolean = muted)

    /** What a tap does: speakers off or on ([mute]), the [level] to send with it (null: left alone), and keep [state]. */
    data class Toggle(val level: Int?, val state: State, val mute: Boolean) {
        /** What goes to the amplifier's mute (null: nothing, off is the level 0). */
        val amp: Boolean? get() = if (mute && level != null) null else mute
    }

    /** Pure: the amplifier's mute reading (AMP_MUTECTRLSTS: anything but 0 is muted), or null (not read, junk). */
    fun reading(raw: String?): Boolean? = ClimatePages.intOf(raw, 0..255)?.let { it != 0 }

    /** Pure: whether the speakers count as off: turned off, or the volume reads 0. */
    fun isMuted(s: State, current: Int?): Boolean = s.muted || current == 0

    /**
     * Pure: the level put back: the remembered one (above 0, in [range]), else [DEFAULT_RESTORE]. At most that one when the
     * speakers weren't turned off: then the driver had turned the volume down to 0, and the remembered one is an old one.
     */
    fun restoreLevel(s: State, range: IntRange = 0..40): Int =
        (s.saved?.takeIf { it > 0 && it in range } ?: DEFAULT_RESTORE).let { if (s.muted) it else minOf(it, DEFAULT_RESTORE) }
            .coerceIn(range.first, range.last)

    /**
     * Pure: one tap on the volume place, from the volume [current]ly read (null: not read). [byMute]: off may be the
     * amplifier's own mute, else it is the level 0. Back on: a level only when it reads 0, or isn't read and one is remembered.
     */
    fun toggle(s: State, current: Int?, byMute: Boolean, range: IntRange = 0..40): Toggle = when {
        isMuted(s, current) -> Toggle(if (current == 0 || (current == null && s.saved != null)) restoreLevel(s, range) else null,
            State(false, s.saved), mute = false)
        else -> (current?.coerceIn(range.first, range.last) ?: restoreLevel(s, range)).let { keep ->
            if (byMute) Toggle(null, State(true, keep, seen = false), mute = true) else Toggle(range.first, State(true, keep), mute = true)
        }
    }

    /** Pure: what a volume-up press does while the speakers are off: the tap that turns them on; null: an ordinary step. */
    fun upUnmutes(s: State, current: Int?, dir: Int, range: IntRange = 0..40): Toggle? =
        if (dir > 0 && s.muted) toggle(s, current, byMute = false, range) else null

    /**
     * Pure: the state once the car was read: its level ([current]) and the amplifier's own mute ([amp]; null: not read).
     * Speakers that are off by the level 0 aren't muted, and stay off until the level is another one.
     */
    fun observe(s: State, current: Int?, amp: Boolean?): State = when {
        amp == null -> s
        amp == s.muted -> s.copy(seen = true)
        !s.seen -> s
        // turned off elsewhere (camping mode, the car's own switch): it is this level that comes back
        amp -> State(true, current?.takeIf { it > 0 })
        current != null && current > 0 -> s.copy(muted = false)
        else -> s
    }

    /** Pure: the state after a step or the slider sent [level]: while the speakers are off, that is what comes back. */
    fun sent(s: State, level: Int): State = when {
        !s.muted -> s
        level > 0 -> s.copy(saved = level)
        else -> s.copy(saved = minOf(s.saved ?: DEFAULT_RESTORE, DEFAULT_RESTORE))
    }

    /** Pure: the words shown for speakers off ([mute]) or on at [level] (null: not known). */
    fun note(mute: Boolean, level: Int?): String = if (mute) "Speakers off" else "Speakers on" + (level?.let { ": volume $it" } ?: "")

    /** What a tap on the speaker, or louder, says while they are off and there is no connection to the car. */
    const val OFF_NO_BRIDGE = "Speakers off: can't turn them on, the car isn't answering"
}

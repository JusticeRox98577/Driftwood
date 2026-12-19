package org.oceanlive.nova.icc

/**
 * Speakers on/off by touch, as Fisker's own bar did: tapping the strip's volume place when it is already selected
 * turns the volume to 0 and remembers the level; tapping again puts it back (10 when the remembered level is 0 or not
 * known). Turning the volume up while muted puts the remembered level back too. Sent through the same volume path as
 * every other volume step (VhalBridge.writeVolume, ICC_MAIVOLSET 0..40; Android's media volume without the bridge).
 *
 * The pure part (AmpVolumeMuteTest). The remembered level is kept in prefs (CarButtonsRunner) so a restart keeps it.
 */
object AmpMute {
    /** The level put back when the remembered one is 0 or not known. */
    const val DEFAULT_RESTORE = 10
    const val PREF_MUTED = "ampMuted"
    const val PREF_SAVED = "ampMuteSaved"

    /** [muted]: turned off from here; [saved]: the level to put back (null: not known). */
    data class State(val muted: Boolean = false, val saved: Int? = null)

    /** What a tap does: send [level] and keep [state]. [mute]: speakers off (level 0), else back on. */
    data class Toggle(val level: Int, val state: State, val mute: Boolean)

    /** Pure: whether the speakers count as off: the volume reads 0, or (not read) they were turned off from here. */
    fun isMuted(s: State, current: Int?): Boolean = if (current == null) s.muted else current == 0

    /** Pure: the level put back: the remembered one (above 0, in [range]), else [DEFAULT_RESTORE] (in [range]). */
    fun restoreLevel(s: State, range: IntRange = 0..40): Int =
        s.saved?.takeIf { it > 0 && it in range } ?: DEFAULT_RESTORE.coerceIn(range.first, range.last)

    /** Pure: one tap on the selected volume place, from the volume [current]ly read (null: not read). */
    fun toggle(s: State, current: Int?, range: IntRange = 0..40): Toggle =
        if (isMuted(s, current)) Toggle(restoreLevel(s, range), State(false, s.saved), mute = false)
        else {
            val keep = current?.coerceIn(range.first, range.last) ?: s.saved
            Toggle(range.first.coerceAtLeast(0), State(true, keep), mute = true)
        }

    /**
     * Pure: the level a volume-up press puts back while the speakers were turned off from here ([State.muted]) and
     * still read 0 (or not read); null: an ordinary step.
     */
    fun upUnmutes(s: State, current: Int?, dir: Int, range: IntRange = 0..40): Int? =
        if (dir > 0 && s.muted && (current == null || current == 0)) restoreLevel(s, range) else null

    /** Pure: the state after a reading: turned up elsewhere (above 0) means no longer muted from here. */
    fun observe(s: State, current: Int?): State = if (s.muted && current != null && current > 0) s.copy(muted = false) else s
}

package org.oceanlive.nova.icc

/**
 * The car's media volume: the amplifier's, set through VhalBridge.writeVolume (ICC_MAIVOLSET, any gear, 0..40:
 * VhalBridge.WriteRules.checkVolume) and read back as AMP_MAIVOLSETSTS. Android's STREAM_MUSIC (it reads 49 on the
 * owner's car) doesn't change what is heard. Confirmed in the car 2026-12-18 (docs/vhal-confirmed.md).
 *
 * The pure part, tested without Android (AmpVolumeTest): what one press or repeat sends. Every volume action (the
 * volume roller 287/288, the left scroll wheel 291/292, the strip's speaker, the floating buttons' VOLUME actions)
 * steps by exactly one from the last reading, or from the value just sent while it is fresh (CarButtons.PENDING_MS, as
 * the temperature does), so a held key moves smoothly and never jumps. A quickly turned roller presses faster than the
 * bridge writes: its notches go out together, one step each ([Roll]), at most [ROLL_MAX] at a time.
 */
object AmpVolume {
    /**
     * The volume is the call's own now: a call runs, and the car's bridge is there to set it. Without that bridge (another car or device, or
     * it doesn't answer) it stays Android's volume, as out of a call. Confirmed in a car 2027-01-01.
     */
    fun inCall(c: android.content.Context?) = c != null && callsOwn(VhalBridge.lately()) { org.oceanlive.nova.voice.MicMute.inCallNow(c) }
    /** Pure: [bridge]: it is there, or was a moment ago. */
    internal fun callsOwn(bridge: Boolean, call: () -> Boolean) = bridge && call()

    fun phoneLevel(): Int? = reading((VhalBridge.read(VhalBridge.WriteRules.CALL_STATUS) as? VhalBridge.Result.Ok)?.value)
        ?.takeIf { it in RANGE }

    private class Heard(val level: Int, val at: Long)
    @Volatile private var heard: Heard? = null
    /** The call's level to show: as read now, else as read a moment ago, so that one failed reading doesn't empty the strip or take the slider away. */
    fun phoneShown(now: Long = android.os.SystemClock.elapsedRealtime()): Int? =
        phoneLevel()?.also { heard = Heard(it, now) } ?: heard?.takeIf { now - it.at in 0..VhalBridge.LATELY_MS }?.level

    val SET: String get() = VhalBridge.WriteRules.VOLUME_SET
    val STATUS: String get() = VhalBridge.WriteRules.VOLUME_STATUS
    val RANGE: IntRange get() = VhalBridge.WriteRules.VOLUME_RANGE
    val MAX: Int get() = RANGE.last

    /** Pure: the amplifier's reading from its raw text ("10", "10.0"), or null (not read, a fraction, negative, junk). */
    fun reading(raw: String?): Int? = ClimatePages.intOf(raw, 0..255)

    /**
     * How long a level (or the mute) read before a press counts for it, so that the first notch goes out at once: a little longer
     * than from one look of the strip to the next (ClimatePages.POLL_MS), but not so long that a mute from elsewhere is missed.
     */
    const val AHEAD_MS = 2_900L

    /**
     * Pure: the level a press may go by without asking the car: [read] at [askedAt], unless a level went out after that
     * ([sentAt]; null: none yet) or so shortly before that the reading may still be the old one ([SETTLED_MS]).
     */
    fun ahead(read: Int?, askedAt: Long, sentAt: Long?, now: Long): Int? =
        read?.takeIf { now - askedAt in 0..AHEAD_MS && (sentAt == null || askedAt - sentAt >= SETTLED_MS) }

    /** The most notches of the roller that go out as one level. */
    const val ROLL_MAX = 4

    /**
     * The presses that wait for the volume write before them, so a quick roll loses none and nothing runs on after it: at
     * most one write waits, and takes along what came meanwhile.
     */
    class Roll(private val max: Int = ROLL_MAX) {
        private var steps = 0
        private var waits = false
        /** One press ([dir] +1 or -1). Returns whether a write must be asked for (none waits). */
        @Synchronized fun press(dir: Int): Boolean { steps += Integer.signum(dir); return !waits.also { waits = true } }
        /** The write's turn (or it couldn't be asked for): the presses since, louder less quieter. */
        @Synchronized fun take(): Int { waits = false; return steps.coerceIn(-max, max).also { steps = 0 } }
    }

    /** What one press does. */
    sealed interface Plan {
        /** Send [value] (one step from the base for each press). */
        data class Send(val value: Int) : Plan
        /** Neither a reading nor a fresh value sent from here: nothing is sent. */
        data object NotRead : Plan
        /** Already at the end that way ([level]): nothing is sent. */
        data class AtEnd(val level: Int) : Plan
        /** The car reports a level outside the range Driftwood sends ([level]): nothing is sent (no jump into range). */
        data class OutOfRange(val level: Int) : Plan
    }

    /**
     * Pure: one step ([dir] > 0 louder, < 0 quieter) from the base: [pending] (the value last sent from here) while it
     * is fresh ([pendingAgeMs] up to CarButtons.PENDING_MS), else the car's [current] reading. Never more than one
     * step for each of the [presses] ([ROLL_MAX] at most), never outside [RANGE].
     */
    fun plan(current: Int?, pending: Int?, pendingAgeMs: Long?, dir: Int, presses: Int = 1): Plan {
        val base = CarButtons.base(current, pending, pendingAgeMs) ?: return Plan.NotRead
        if (base !in RANGE) return Plan.OutOfRange(base)
        val next = (base + Integer.signum(dir) * presses.coerceIn(1, ROLL_MAX)).coerceIn(RANGE)
        if (next == base) return Plan.AtEnd(base)
        return Plan.Send(next)
    }

    /** Pure: the words shown for a plan or a level ("Volume 11", "Volume 40 (the loudest)"). */
    fun note(p: Plan): String = when (p) {
        is Plan.Send -> "Volume ${p.value}"
        Plan.NotRead -> "Volume not read: nothing sent"
        is Plan.AtEnd -> "Volume ${p.level}" + when (p.level) { RANGE.last -> " (the loudest)"; RANGE.first -> " (the quietest)"; else -> "" }
        is Plan.OutOfRange -> "Volume ${p.level}: outside ${RANGE.first}..${RANGE.last}, nothing sent"
    }

    /** The amplifier's reading follows a level within 1 s (docs/vhal-confirmed.md): one asked for this long after it counts. */
    const val SETTLED_MS = 1_100L

    /**
     * Pure: whether the car didn't keep the level [sent] from here: a [read]ing asked for [ageMs] after it, long enough to
     * have followed, is another one. After CarButtons.PENDING_MS the reading counts anyway.
     */
    fun notKept(sent: Int?, ageMs: Long, read: Int?): Boolean =
        sent != null && read != null && read != sent && ageMs in SETTLED_MS..CarButtons.PENDING_MS

    /** Pure: the words shown then. */
    fun notKeptNote(sent: Int, read: Int): String = "Volume $read: the car didn't keep $sent"

    /**
     * Pure: whether a press falls back to Android's media volume (AudioManager): only when the bridge isn't answering
     * ([bridgeUp] false: every car but the owner's, the bridge down). A bridge that answers but whose reading failed
     * sends nothing instead (STREAM_MUSIC doesn't change what is heard on this car).
     */
    fun fallback(bridgeUp: Boolean): Boolean = !bridgeUp

    /** What one volume step did (CarButtonsRunner.volume, logged under CarKeys.TAG). */
    sealed interface Step {
        /** The bridge isn't there (every car but the owner's): Android's media volume instead. */
        data object Android : Step
        /** Nothing sent ([plan]: not read, at the end, out of range). */
        data class Shown(val plan: Plan) : Step
        /** [value] sent and accepted. */
        data class Sent(val value: Int) : Step
        /** Sent (or read) but refused or unanswered ([message]): nothing changed, the next step rereads the car. */
        data class Failed(val message: String) : Step
    }

    /**
     * One volume step ([dir]; [presses]: as many as were pressed) through [read] (AMP_MAIVOLSETSTS) and [write] (VhalBridge.writeVolume): from [pending]
     * (the value last sent here, [pendingAgeMs] ago) while fresh, else the car's reading. Android's media volume only
     * when the bridge isn't there at all ([bridgeUp] false). A bridge that answered the probe but drops this read or
     * write is a failure shown on the strip, not a silent switch to STREAM_MUSIC (which changes nothing heard here).
     */
    fun step(dir: Int, pending: Int?, pendingAgeMs: Long, bridgeUp: Boolean, presses: Int = 1,
             read: () -> VhalBridge.Result?, write: (Int) -> VhalBridge.Result): Step {
        if (fallback(bridgeUp)) return Step.Android
        val fresh = pending != null && pendingAgeMs in 0..CarButtons.PENDING_MS
        var current: Int? = null
        if (!fresh) {
            val r = runCatching(read).getOrNull()
            if (r is VhalBridge.Result.Err && (r.message == VhalBridge.NOT_AVAILABLE || r.message == VhalBridge.NO_REPLY))
                return Step.Failed("bridge not answering")
            current = reading((r as? VhalBridge.Result.Ok)?.value)
        }
        val plan = plan(current, pending, pendingAgeMs, dir, presses)
        if (plan !is Plan.Send) return Step.Shown(plan)
        return when (val w = write(plan.value)) {
            is VhalBridge.Result.Err -> Step.Failed(if (w.message == VhalBridge.NOT_AVAILABLE) "bridge not answering" else w.message)
            else -> Step.Sent(plan.value)
        }
    }
}

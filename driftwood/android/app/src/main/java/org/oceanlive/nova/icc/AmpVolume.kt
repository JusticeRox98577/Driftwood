package org.oceanlive.nova.icc

/**
 * The car's media volume: the amplifier's, set through VhalBridge.writeVolume (ICC_MAIVOLSET, any gear, 0..40:
 * VhalBridge.WriteRules.checkVolume) and read back as AMP_MAIVOLSETSTS. Android's STREAM_MUSIC (it reads 49 on the
 * owner's car) doesn't change what is heard. Confirmed in the car 2026-12-18 (docs/vhal-confirmed.md).
 *
 * The pure part, tested without Android (AmpVolumeTest): what one press or repeat sends. Every volume action (the
 * volume roller 287/288, the left scroll wheel 291/292, the strip's speaker, the floating buttons' VOLUME actions)
 * steps by exactly one from the last reading, or from the value just sent while it is fresh (CarButtons.PENDING_MS, as
 * the temperature does), so a held key moves smoothly and never jumps.
 */
object AmpVolume {
    val SET: String get() = VhalBridge.WriteRules.VOLUME_SET
    val STATUS: String get() = VhalBridge.WriteRules.VOLUME_STATUS
    val RANGE: IntRange get() = VhalBridge.WriteRules.VOLUME_RANGE
    val MAX: Int get() = RANGE.last

    /** Pure: the amplifier's reading from its raw text ("10", "10.0"), or null (not read, a fraction, negative, junk). */
    fun reading(raw: String?): Int? = ClimatePages.intOf(raw, 0..255)

    /** What one press does. */
    sealed interface Plan {
        /** Send [value] (one step from the base). */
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
     * step, never outside [RANGE].
     */
    fun plan(current: Int?, pending: Int?, pendingAgeMs: Long?, dir: Int): Plan {
        val base = CarButtons.base(current, pending, pendingAgeMs) ?: return Plan.NotRead
        if (base !in RANGE) return Plan.OutOfRange(base)
        val next = base + Integer.signum(dir)
        if (next == base || next !in RANGE) return Plan.AtEnd(base)
        return Plan.Send(next)
    }

    /** Pure: the words shown for a plan or a level ("Volume 11", "Volume 40 (the loudest)"). */
    fun note(p: Plan): String = when (p) {
        is Plan.Send -> "Volume ${p.value}"
        Plan.NotRead -> "Volume not read: nothing sent"
        is Plan.AtEnd -> "Volume ${p.level}" + when (p.level) { RANGE.last -> " (the loudest)"; RANGE.first -> " (the quietest)"; else -> "" }
        is Plan.OutOfRange -> "Volume ${p.level}: outside ${RANGE.first}..${RANGE.last}, nothing sent"
    }

    /**
     * Pure: whether a press falls back to Android's media volume (AudioManager): only when the bridge isn't answering
     * ([bridgeUp] false: every car but the owner's, the bridge down). A bridge that answers but whose reading failed
     * sends nothing instead (STREAM_MUSIC doesn't change what is heard on this car).
     */
    fun fallback(bridgeUp: Boolean): Boolean = !bridgeUp
}

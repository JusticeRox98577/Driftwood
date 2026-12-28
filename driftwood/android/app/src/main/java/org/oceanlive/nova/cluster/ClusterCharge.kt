package org.oceanlive.nova.cluster

import org.oceanlive.nova.link.Gear
import kotlin.math.roundToInt

/** What is known about the charge that runs, for the driver display. Null is not read, and is left out: nothing here is guessed. */
data class ClusterCharge(
    /** Into the battery now. */
    val kw: Double? = null,
    /** Since this charge began. */
    val addedKwh: Double? = null,
    /** The percent the car charges to. */
    val limitPct: Int? = null,
    /** The clock time it gets there, in ms. */
    val doneMs: Long? = null,
    /** A trip goes on after it: its map stays. */
    val planned: Boolean = false,
) {
    companion object {
        /** Pure. [driveKw]: ClusterView's, negative while power goes in. [limit]: as the car gives it. */
        fun of(driveKw: Double?, addedKwh: Double?, limit: Double?, doneMs: Long?, planned: Boolean): ClusterCharge = ClusterCharge(
            kw = driveKw?.let { -it }?.takeIf { it.isFinite() && it >= .05 },
            addedKwh = addedKwh?.takeIf { it.isFinite() && it >= .1 },
            limitPct = limit?.takeIf { it.isFinite() }?.roundToInt()?.takeIf { it in LIMITS },
            doneMs = doneMs, planned = planned,
        )

        /** What the car's charge limit can be; anything else is no reading. */
        private val LIMITS = 50..100
    }
}

/**
 * When the driver display shows the charge in place of the drive: once the car has charged in Park for a moment, so that a
 * plug that is only tried changes nothing; and not any more as soon as it stops or the gear leaves Park. Pure: give it the
 * state and a clock.
 */
class ChargeFace(private val afterMs: Long = AFTER_MS) {
    private var since: Long? = null

    fun show(charging: Boolean, gear: Gear?, nowMs: Long): Boolean {
        if (!charging || gear != Gear.P) { since = null; return false }
        return nowMs - (since ?: nowMs.also { since = it }) >= afterMs
    }

    companion object { const val AFTER_MS = 3_000L }
}

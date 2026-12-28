package org.oceanlive.nova.phone

/**
 * The microphone and the sound system's echo line during a call (CallCareTest). Fisker's own app sees to both while it runs, so
 * with it shown, or while that isn't known, nothing is written here but what the driver taps. With it hidden the
 * microphone is opened when the car mutes it unasked, and the sound system is told of the call as that app tells it.
 * Both, and a mute of the driver's, are put back when the call is over, also after a crash ([recover]).
 */
internal class CallCare(private val env: Env) {
    interface Env {
        /** Fisker's launcher is known to be hidden, switched off or not there: none of them runs. */
        fun fiskerGone(): Boolean
        fun muted(): Boolean?
        fun mute(on: Boolean)
        fun echo(on: Boolean)
        /** What is kept on the car for a crash, for this start of Android only; null: nothing. No number, name or phone. */
        var kept: Kept?
    }

    /** [mutedBefore]: the microphone before the call, null: it wasn't written to; [echo]: the line is on; [driver]: the driver muted it; [wrote]: what was last written to it here. */
    data class Kept(val mutedBefore: Boolean?, val echo: Boolean, val driver: Boolean, val wrote: Boolean? = null)

    /** The driver's own mute, while a call is on. */
    var driverMuted = false; private set
    private var inCall = false

    /** Every second of a call, and once when the last one is gone. [active]: a call runs; [any]: there is one at all. */
    fun tick(active: Boolean, any: Boolean) {
        if (!any) { end(); return }
        if (!active) return
        if (!inCall) { inCall = true; env.kept?.let { driverMuted = it.driver } }
        if (!env.fiskerGone()) return
        val k = env.kept ?: Kept(null, echo = false, driver = driverMuted)
        if (!k.echo) { env.kept = k.copy(echo = true); env.echo(true) }
        if (env.muted() == true && !driverMuted) { remember(true, false); env.mute(false) }
    }

    /**
     * The driver's tap: always done, whoever else is there. With Fisker's app there, or not known, a microphone that is muted
     * already was muted by that app in this very call as likely as before it: only the driver's own mute is then undone
     * afterwards, and no call ever leaves the microphone off.
     */
    fun mute(on: Boolean) {
        val was = env.muted()
        driverMuted = on
        if (env.fiskerGone() || env.kept?.mutedBefore != null || (on && was != true)) remember(was ?: false, on) else env.kept?.let { env.kept = it.copy(driver = on) }
        env.mute(on)
    }

    /** The state to go back to is the one before the first change. */
    private fun remember(was: Boolean, now: Boolean) {
        val k = env.kept ?: Kept(null, echo = false, driver = false)
        env.kept = k.copy(mutedBefore = k.mutedBefore ?: was, driver = driverMuted, wrote = now)
    }

    private fun end() { inCall = false; driverMuted = false; putBack() }

    /** Driftwood starts and there is no call: what a crash left behind goes, once. */
    fun recover() = putBack()

    private fun putBack() {
        val k = env.kept ?: return
        env.kept = null
        if (k.echo) env.echo(false)
        // somebody else has changed it since: theirs stays
        k.mutedBefore?.let { if (it != k.wrote && env.muted() != it) env.mute(it) }
    }
}

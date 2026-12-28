package org.oceanlive.nova.car

/** The ICC's wall clock can be wrong until GPS or the network sets it after a boot. Decides whether a new record may be
 * dated by it, so a clock that is behind neither erases saved history nor adds days that never were. */
internal class HistoryClock(latest: Long = 0L) {
    /** The newest time taken as right. */
    var latest = latest
        private set
    /** Not saved: a drive shorter than [SETTLE_MS] starts the wait anew, so that is short. */
    private var behindSince: Long? = null

    fun accept(at: Long): Boolean {
        if (at < EARLIEST) return false
        if (at < latest) {
            // Behind what is saved: wait for the clock to be set. If it stays there, the saved time was the wrong one.
            val since = behindSince?.takeIf { at >= it } ?: at.also { behindSince = it }
            if (at - since < SETTLE_MS) return false
        }
        behindSince = null
        latest = at
        return true
    }

    companion object {
        /** 2026-01-01 UTC, before the first version that kept these records. */
        const val EARLIEST = 1_767_225_600_000L
        const val SETTLE_MS = 600_000L
    }
}

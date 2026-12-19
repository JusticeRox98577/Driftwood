package org.oceanlive.nova

/**
 * Pure: how often NovaService tries a Nova link UART again, and what it logs. On the ICC and the AI box there is no
 * supervisor UART (/dev/ttyNova never exists), and a fixed 2 s retry with a stack trace each time filled the head
 * unit's whole main log buffer. Now: 2 s, then doubling, capped ([cap]); a log line only when the kind of failure
 * changes (a stack trace only the first time), and one line when the port opens after failures.
 */
object UartRetry {
    /**
     * Pure: how long the link loop may wait for an event: 20 ms while a port is open (its session needs ticking), else
     * until the next retry [nextRetryAt], 20 ms to 1 s (the updater's and dev check-in's ticks still run). Bytes and
     * commands wake the loop at once either way.
     */
    fun pollWaitMs(anyOpen: Boolean, now: Long, nextRetryAt: Long): Long =
        if (anyOpen) 20L else (nextRetryAt - now).coerceIn(20L, 1_000L)

    const val FIRST_MS = 2_000L
    /** Anywhere but a confirmed ICC: a UART that comes and goes or appears late (a USB serial adapter plugged in
     *  later, the supervisor restarting) reconnects quickly. Not keyed on NOVA_HW: that platform is cached at the
     *  first Platform.get and needs the node to exist then, so a box whose node appears late is cached as AI_BOX. */
    const val CAP_MS = 30_000L
    /** The ICC (known from the Fisker app or device name, not the node): no Nova UART is expected there.
     *  "Save and reconnect" in Settings still tries at once. */
    const val CAP_ICC_MS = 300_000L
    /** An open that holds this long is a success: the failure count and log-once state reset only then. */
    const val STABLE_MS = 5_000L

    /** Why an attempt failed, for log-once. */
    enum class Kind { MISSING, NO_ACCESS, OPEN_FAILED, READER_DIED }

    fun cap(platform: Platform): Long = if (platform == Platform.ICC) CAP_ICC_MS else CAP_MS

    /** The wait before the next try after [failures] failures in a row (1 = the first failure). */
    fun delayMs(failures: Int, cap: Long): Long {
        if (failures <= 0) return 0L
        val shift = minOf(failures - 1, 16)
        return minOf(FIRST_MS shl shift, cap)
    }

    /** Whether a failure of [kind] is worth a log line: only when it differs from the last one logged. */
    fun shouldLog(kind: Kind, lastLogged: Kind?): Boolean = kind != lastLogged

    /** The failure kind from an open exception's message (FileNotFoundException says "(Permission denied)"). */
    fun kindOf(e: Throwable): Kind =
        if (e.message?.contains("Permission denied", ignoreCase = true) == true || e is SecurityException) Kind.NO_ACCESS
        else Kind.OPEN_FAILED
}

package org.oceanlive.nova.obd

/**
 * When Driftwood tries the saved adapter again by itself. Pure logic so it can be unit tested.
 *
 * Before this, only the first try of a session was made (a failure was never retried), a dropped adapter got three
 * tries and then gave up for good, and the ICC's "Both" mode stopped trying altogether until the driver tapped Connect.
 * An adapter that was still asleep when the head unit started (a vLinker wakes a few seconds after the car does) was
 * then lost for the whole drive. Now the saved adapter is tried again for as long as the car is awake: 2 s, 5 s, 15 s,
 * 30 s, then once a minute, never giving up while the car is awake, and stopping as soon as it sleeps.
 *
 * The sleep rules stay: nothing here runs while the car is asleep (so Driftwood can't keep it awake), the three-misses
 * rule and the 10 minutes parked in the background still stop reading, and those stops wait for the car (or Driftwood)
 * to wake again, never for a timer. A try only pages the adapter over Bluetooth LE: nothing reaches the car until the
 * adapter answers, and then only the reads ReadOnly allows.
 */
object ReconnectPolicy {
    /** Waits before tries 1, 2, 3 and 4; every later try waits [STEADY_MS]. */
    private val LADDER_MS = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L)

    /** The wait between tries once the ladder is used up: for as long as the car stays awake. */
    const val STEADY_MS = 60_000L

    /** On a box that isn't the car's own head unit: how long after the car last answered it still counts as awake. */
    const val RECENT_ANSWER_MS = 2 * 60_000L

    const val WAITING_FOR_CAR = "Waiting for the car to wake. Driftwood connects to the adapter by itself then."
    const val WAITING_FOR_BLUETOOTH = "Bluetooth is off. Driftwood connects to the adapter by itself once it's back on."

    /** The wait before automatic try [attempt] (1, 2, ...). Never null: while the car is awake it never gives up. */
    fun delayMs(attempt: Int): Long = if (attempt < 1) LADDER_MS[0] else LADDER_MS.getOrElse(attempt - 1) { STEADY_MS }

    /**
     * Whether the car counts as awake. On the ICC the head unit runs (screen on) only while the car is awake, so its
     * screen says it. Elsewhere (a phone or box in the car) the screen says nothing about the car: Driftwood on screen,
     * or the car answering within [RECENT_ANSWER_MS], counts.
     */
    fun carAwake(icc: Boolean, screenOn: Boolean, inForeground: Boolean, sinceLastAnswerMs: Long?): Boolean =
        if (icc) screenOn
        else inForeground || (sinceLastAnswerMs != null && sinceLastAnswerMs in 0 until RECENT_ANSWER_MS)

    /**
     * Whether the head unit says the car is being driven (gear D or R, or a real speed): in the ICC's "Both" mode that
     * turning true while the adapter rests is a wake event (the car was started after reading had stopped for its sleep).
     */
    fun drivenOff(v: org.oceanlive.nova.link.Vehicle?): Boolean =
        v != null && (v.gear == org.oceanlive.nova.link.Gear.D || v.gear == org.oceanlive.nova.link.Gear.R || v.speedKmh > Tracker.MOVING_KMH)

    /** What to do after an automatic try failed. */
    sealed interface Next {
        /** Try again after [ms]. */
        data class Retry(val ms: Long) : Next

        /** Stop, and wait for an event (the car or Bluetooth waking, the driver) to start again. [why] is shown. */
        data class Wait(val why: String, val asleep: Boolean) : Next

        /** Stop for good until the driver acts: [why] is shown. */
        data class GiveUp(val why: String?) : Next
    }

    /**
     * After failed try [attempt] (1, 2, ...). [notObd]: the device isn't an OBD adapter (trying again can't help).
     * [permitted]: the Bluetooth permissions are granted.
     */
    fun next(attempt: Int, carAwake: Boolean, bluetoothOn: Boolean, permitted: Boolean, userStopped: Boolean, notObd: Boolean): Next = when {
        userStopped -> Next.GiveUp(null)
        notObd || !permitted -> Next.GiveUp(null)
        !bluetoothOn -> Next.Wait(WAITING_FOR_BLUETOOTH, asleep = false)
        !carAwake -> Next.Wait(WAITING_FOR_CAR, asleep = true)
        else -> Next.Retry(delayMs(attempt))
    }

    /** How long an automatic try listens for the saved adapter before it pages it ([listensFirst]). */
    const val LISTEN_MS = 6_000L

    /**
     * Whether a try first listens for the saved adapter. Android 8 only knows from hearing an adapter what kind of address it
     * has: one it hasn't heard since Bluetooth started is paged as the wrong kind, and never answers, though it is awake and
     * "Find adapter" shows it at once. Only after a page went unanswered ([unreached]), and not in a phone call, which a
     * search could break up.
     */
    fun listensFirst(unreached: Boolean, canScan: Boolean, inCall: Boolean): Boolean = unreached && canScan && !inCall

    /** How long the ICC waits, with its screen still on, before trying again after the car seemed asleep. */
    const val AWAKE_RECHECK_MS = 5 * 60_000L

    /**
     * After reading stopped so the car can sleep: the wait before one more try, or null to wait for a wake event.
     * Only when the car stopped answering ([asleep], the three-misses rule) while the ICC's screen is still on: the ICC
     * runs only while the car is awake, so a try then can't keep a sleeping car awake. Never after the 10 minutes
     * parked in the background (that stop is for the car's sleep), and never off the ICC.
     */
    fun afterRest(asleep: Boolean, icc: Boolean, screenOn: Boolean): Long? =
        if (asleep && icc && screenOn) AWAKE_RECHECK_MS else null

    /**
     * Whether a wake event (the car or head unit waking, Driftwood coming on screen, Bluetooth turned on) may start
     * a session by itself: a saved adapter, the source reads OBD, the driver didn't tap Disconnect, the car is awake
     * and Bluetooth is on, and nothing is running already ([AutoConnect.allowed]).
     */
    fun onWake(status: ObdStatus, hasAdapter: Boolean, active: Boolean, userStopped: Boolean, carAwake: Boolean, bluetoothOn: Boolean): Boolean =
        active && carAwake && bluetoothOn && AutoConnect.allowed(status, hasAdapter, userStopped)
}

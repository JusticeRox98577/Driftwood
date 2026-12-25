package org.oceanlive.nova.icc

/**
 * One press, one act. A press of the car's keys can reach Driftwood twice: as a key event, while one of its windows has the
 * key focus, and as a line in the car's log, always (icc/CarKeyLog.kt). Whichever way it is taken first keeps the whole
 * press (its repeats and its up too); the same press the other way is swallowed. They are the same press when key and
 * direction match and the car sent them at the same time ([MATCH_MS]; two presses of one key are far further apart).
 *
 * While Driftwood has the focus the event is what counts, as it always was: a line then only waits [WAIT_MS] for its
 * event, and acts on its own only if the focus moved around the press ([actsAlone]), so it may have gone elsewhere.
 *
 * Pure (the times come in, since boot), one thread at a time. Tested in CarKeyOnceTest.
 */
class CarKeyOnce {
    /** One press, from the way that took it. */
    class Press internal constructor(internal val log: Boolean, internal val at: Long) {
        internal var both = false
        internal var waiting = false
        internal var taken = false
    }

    private class Key {
        /** The presses taken lately, to know them again when they come the other way. */
        val recent = ArrayList<Press>()
        /** The press each way is in the middle of. */
        var window: Press? = null
        var log: Press? = null
        /** When the up before came, each way (null: none yet, or a down since). */
        var windowUpAt: Long? = null
        var logUp = false

        fun match(log: Boolean, at: Long, near: Long) = recent.filter { it.log == log && !it.both && kotlin.math.abs(it.at - at) <= near }
            .minByOrNull { kotlin.math.abs(it.at - at) }
        fun keep(p: Press) {
            recent += p
            recent.removeAll { p.at - it.at > KEPT_MS }
            if (recent.size > KEPT) recent.removeAt(0)
        }
    }
    private val keys = HashMap<Int, Key>()
    private fun key(code: Int) = keys.getOrPut(code) { Key() }

    /**
     * A key event in one of Driftwood's windows, sent by the car at [at] (give or take [near]). [go] hands it on with the
     * repeat count to use and answers whether Driftwood took it. Returns that, also for a press the log already had.
     */
    @Synchronized fun window(code: Int, down: Boolean, repeat: Int, at: Long, near: Long = MATCH_MS, go: (repeat: Int) -> Boolean): Boolean {
        val k = key(code)
        if (!down) {
            val p = k.window
            k.window = null; k.windowUpAt = at
            return if (p != null && p.log) p.taken else go(repeat)
        }
        val same = k.match(log = true, at, near)
        if (same != null) {
            same.both = true
            if (!same.waiting) { k.window = same; return same.taken }        // the log had it first
            same.waiting = false                                            // its line waits for this event
            val mine = Press(log = false, at).also { it.both = true }
            if (k.log === same) k.log = mine
            return begin(k, mine, go)
        }
        if (repeat == 0) return begin(k, Press(log = false, at), go)
        // a repeat: of this window's press, of one the log took (it repeats by itself), or, for this car, a press of its own
        k.window?.let { p -> return if (p.log) p.taken else go(repeat) }
        k.log?.let { p -> if (p.log && !p.waiting) return p.taken }
        val up = k.windowUpAt
        return if (up != null && at - up in 0..AGAIN_MS) begin(k, Press(log = false, at), go) else go(repeat)
    }

    private fun begin(k: Key, p: Press, go: (Int) -> Boolean): Boolean {
        k.window = p; k.windowUpAt = null
        k.keep(p)
        p.taken = go(0)
        return p.taken
    }

    /**
     * A line in the car's log, written at [at]. [focused]: Driftwood has the key focus, [may]: the press is Driftwood's from
     * the log (CarKeyLog.takes; asked on a first down only). Returns the press when it waits for its event: call [settle]
     * for it [WAIT_MS] later.
     */
    @Synchronized fun log(code: Int, down: Boolean, repeat: Int, at: Long, focused: Boolean, may: () -> Boolean, go: (repeat: Int) -> Boolean): Press? {
        val k = key(code)
        if (!down) {
            val p = k.log
            k.log = null; k.logUp = true
            if (p != null && p.log && !p.waiting) go(repeat)
            return null
        }
        // this car counts a quick second notch as "repeat:1" of the one before, after its up: a press of its own
        if (repeat > 0 && !k.logUp) {
            val p = k.log
            if (p != null && p.log && !p.waiting) go(repeat)
            return null
        }
        k.logUp = false; k.log = null
        k.match(log = false, at, MATCH_MS)?.let { it.both = true; k.log = it; return null }     // the window had it first
        if (!may()) return null
        val p = Press(log = true, at)
        k.log = p
        k.keep(p)
        if (focused) { p.waiting = true; return p }
        p.taken = go(0)
        return null
    }

    /** The wait for [p]'s event is over: it acts now if it never came and [alone] ([actsAlone]), else it is forgotten. */
    @Synchronized fun settle(code: Int, p: Press, alone: Boolean, go: (down: Boolean, repeat: Int) -> Boolean) {
        if (!p.waiting) return
        p.waiting = false
        val k = key(code)
        if (!alone) { k.recent.remove(p); if (k.log === p) k.log = null; return }
        p.taken = go(true, 0)
        if (k.log !== p) go(false, 0)                                       // let go of meanwhile
    }

    companion object {
        /** How far apart the car's event and its line may say the same press was. */
        const val MATCH_MS = 120L
        /** The same for an event whose own time can't be read ([sentAt]): it is as late as the window was busy. */
        const val LATE_MS = 300L
        /** How long a line waits for its event, or for word that the focus had gone (only while Driftwood seems to have it). */
        const val WAIT_MS = 250L
        /** A "repeat" this soon after the key's up is a press of its own. */
        const val AGAIN_MS = 1_000L
        /** The focus moved this close to a press: it may have gone to the window before. */
        const val TURN_MS = 1_000L
        /**
         * How long a press is remembered to know it again. While Driftwood's page is opening no window has the focus: the log's
         * lines act, and Android keeps the same key events (5 s) and hands them all over once the page is there.
         */
        const val KEPT_MS = 10_000L
        /** Only against a car gone wild: more than anybody presses in [KEPT_MS]. */
        private const val KEPT = 256

        /**
         * Pure: whether a press whose event didn't come in time acts from the log: Driftwood lost the focus meanwhile, or got
         * it only around the press ([changedAt]: since boot). With the focus there all along, the event path has it.
         */
        fun actsAlone(focusedNow: Boolean, changedAt: Long, pressAt: Long): Boolean = !focusedNow || changedAt > pressAt - TURN_MS

        /**
         * Pure: when a key event was sent, since boot, and how exact that is. Android's own time for it doesn't count while
         * the car sleeps ([uptime]); a car's software may use the other clock ([sinceBoot]); neither: when it came.
         */
        fun sentAt(eventTime: Long, uptime: Long, sinceBoot: Long): Pair<Long, Long> = when {
            uptime - eventTime in 0..KEPT_MS -> sinceBoot - (uptime - eventTime) to MATCH_MS
            sinceBoot - eventTime in 0..KEPT_MS -> eventTime to MATCH_MS
            else -> sinceBoot to LATE_MS
        }
    }
}

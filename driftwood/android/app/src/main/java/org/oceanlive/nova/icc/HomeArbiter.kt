package org.oceanlive.nova.icc

/**
 * Who Android's HOME resolves to now (PackageManager.resolveActivity(ACTION_MAIN + CATEGORY_HOME)): Driftwood,
 * Fisker's home, nobody yet (Android's "Select a Home app" chooser), another launcher, or not read yet.
 */
enum class HomeOwner {
    DRIFTWOOD, FISKER, CHOOSER, OTHER, UNKNOWN;

    companion object {
        /** Pure: [resolvedPkg] is the resolved HOME package ("android" = the chooser, null = not read / none). */
        fun of(resolvedPkg: String?, novaPkg: String): HomeOwner = when (resolvedPkg) {
            null -> UNKNOWN
            novaPkg -> DRIFTWOOD
            BackButtonService.FISKER -> FISKER
            "android" -> CHOOSER
            else -> OTHER
        }
    }
}

/**
 * Pure: notices Driftwood and something else fighting over the screen, two ways:
 *  - QUICK LOSSES: Driftwood was brought to the front automatically and lost the front again within [quickMs] of that
 *    raise, [bounces] times within [windowMs]. Judged by how fast each raise is lost, not by how close the losses are:
 *    the loop BackButtonService really produces once Driftwood's window has been seen is paced by the rotation wait
 *    (Fisker's home -> WAIT_ROTATION -> a raise 5 s later -> Fisker's home again), so its losses land about 5 s apart.
 *  - A RAISE BURST: [maxRaises] automatic raises went within [burstMs], whatever came to the front after them (also a
 *    loop where the other screen is not a counted Activity: Android's chooser or fallback home, the dark start window).
 * Then every automatic raise stops for [quietMs] (the screen used to strobe between Driftwood and Fisker's home until
 * someone tapped it). Nothing the owner does resets it early: it simply never fights.
 */
class HomeFightDetector(
    private val bounces: Int = BOUNCES,
    private val quickMs: Long = QUICK_MS,
    private val windowMs: Long = WINDOW_MS,
    private val maxRaises: Int = MAX_RAISES,
    private val burstMs: Long = BURST_MS,
    private val quietMs: Long = QUIET_MS,
) {
    /** When the last automatic raise went (not yet counted as lost), or null. */
    private var raisedAt: Long? = null
    private val lost = ArrayDeque<Long>()
    private val raises = ArrayDeque<Long>()
    private var quietUntil: Long? = null

    /** Whether automatic raises are paused now (a fight was seen less than [quietMs] ago). */
    @Synchronized fun quiet(now: Long): Boolean {
        val until = quietUntil ?: return false
        // a clock that went back (a reboot) ends it too
        if (now >= until || now < until - quietMs) { quietUntil = null; return false }
        return true
    }

    private fun startQuiet(now: Long) {
        lost.clear(); raises.clear(); raisedAt = null
        quietUntil = now + quietMs
    }

    private fun trim(q: ArrayDeque<Long>, now: Long, span: Long) {
        while (q.isNotEmpty() && (now - q.first() >= span || q.first() > now)) q.removeFirst()
    }

    /**
     * Asked before an automatic raise goes: true when [maxRaises] automatic raises already went within the last
     * [burstMs], i.e. this one would be one too many. That is a fight too: the quiet time starts now.
     */
    @Synchronized fun burst(now: Long): Boolean {
        trim(raises, now, burstMs)
        if (raises.size < maxRaises) return false
        startQuiet(now)
        return true
    }

    /** An automatic raise of Driftwood just went. */
    @Synchronized fun onAutoRaise(now: Long) {
        raisedAt = now
        trim(raises, now, burstMs)
        raises.addLast(now)
    }

    /**
     * A real app screen came to the front: Driftwood's own ([novaInFront]) or another app's. Returns true when this
     * front change completes a fight (the quiet time starts now).
     */
    @Synchronized fun onFront(now: Long, novaInFront: Boolean): Boolean {
        if (novaInFront) return false                 // the raise landed (or the owner opened it): nothing lost yet
        val r = raisedAt ?: return false
        raisedAt = null
        if (now < r || now - r > quickMs) return false    // kept the front a while: the owner moved on, no bounce
        trim(lost, now, windowMs)
        lost.addLast(now)
        if (lost.size < bounces) return false
        startQuiet(now)
        return true
    }

    companion object {
        /** Quick losses that make a fight... */
        const val BOUNCES = 3
        /** ...each lost within this long after its automatic raise... */
        const val QUICK_MS = 3_000L
        /** ...all within this long (the rotation-paced loop loses one every ~5 s). */
        const val WINDOW_MS = 30_000L
        /** At most this many automatic raises... */
        const val MAX_RAISES = 3
        /** ...within this long; the next one is a fight, whatever screen followed them. */
        const val BURST_MS = 15_000L
        const val QUIET_MS = 120_000L
    }
}

/**
 * Pure: the one gate every automatic raise of Driftwood passes (NovaLaunch.auto). A user's own tap never asks it.
 *  - Driftwood comes up by itself only while it IS the default home ([HomeOwner.DRIFTWOOD]) or the owner picked it in
 *    Android's home chooser on this start ([pickedNova]) while no default home is set. Otherwise the default home (Fisker's) comes straight back
 *    after each raise (Fisker's app keeps sending the car "home"), and the two used to fight.
 *  - Even then, a fight ([HomeFightDetector]) pauses automatic raises for two minutes.
 */
class HomeArbiter(private val fights: HomeFightDetector = HomeFightDetector()) {
    /** QUIET: paused by an earlier fight. FIGHT: refused because this raise would complete a burst (log it). */
    enum class Verdict { GO, NOT_HOME, QUIET, FIGHT }

    /**
     * Pure: whether the home screen setup lets Driftwood come up by itself. [pickedNova] (Driftwood picked "Just once"
     * in Android's chooser) counts only while there is still no default home: once Fisker's (or another launcher) is
     * the default, Home brings that one back after every raise.
     */
    fun homeAllows(owner: HomeOwner, pickedNova: Boolean): Boolean =
        owner == HomeOwner.DRIFTWOOD || (pickedNova && owner == HomeOwner.CHOOSER)

    /** May an automatic raise go now? (Records only a burst it refuses: call [raised] once a raise actually went.) */
    fun autoRaise(now: Long, owner: HomeOwner, pickedNova: Boolean): Verdict = when {
        !homeAllows(owner, pickedNova) -> Verdict.NOT_HOME
        fights.quiet(now) -> Verdict.QUIET
        fights.burst(now) -> Verdict.FIGHT
        else -> Verdict.GO
    }

    /** The owner's own tap (Home button, a tab, voice): always goes, and changes nothing here. */
    fun userRaise(): Verdict = Verdict.GO

    /** An automatic raise went. */
    fun raised(now: Long) = fights.onAutoRaise(now)

    /** A real app screen came to the front. True: a fight was just detected (log it). */
    fun front(now: Long, novaInFront: Boolean): Boolean = fights.onFront(now, novaInFront)

    fun quiet(now: Long) = fights.quiet(now)

    companion object {
        /**
         * Pure: who the default home is for a decision now: the last read in this process ([cached]); before any, the
         * one saved by an earlier process ([saved]); with neither (the first run of a build that keeps it, a fresh
         * install, cleared data), read it right now ([readNow]: one resolveActivity call) rather than answer UNKNOWN,
         * which refuses every automatic raise (the reopen after the update, car start) even on a car where Driftwood
         * IS the default home.
         */
        fun ownerForDecision(cached: HomeOwner, saved: HomeOwner?, readNow: () -> HomeOwner): HomeOwner = when {
            cached != HomeOwner.UNKNOWN -> cached
            saved != null && saved != HomeOwner.UNKNOWN -> saved
            else -> readNow()
        }

        /**
         * Pure: whether Driftwood shows its one-time "make Driftwood the home screen" hint when the owner opens it:
         * on the car's screen, Driftwood not the default home but Fisker's (or nobody's yet), not shown before, and
         * not while the setup tour is up.
         */
        fun showHomeHint(icc: Boolean, owner: HomeOwner, shownBefore: Boolean, tourShowing: Boolean): Boolean =
            icc && !shownBefore && !tourShowing && (owner == HomeOwner.FISKER || owner == HomeOwner.CHOOSER)
    }
}

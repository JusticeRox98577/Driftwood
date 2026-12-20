package org.oceanlive.nova.icc

/**
 * Pure: lets one launch through per [windowMs]; the others in that window are coalesced into it (the one already on
 * its way brings the same screen to the front).
 */
class LaunchDebounce(private val windowMs: Long) {
    private var last: Long? = null

    @Synchronized fun allow(now: Long): Boolean {
        val l = last
        if (l != null && now - l in 0 until windowMs) return false
        last = now
        return true
    }
}

/**
 * Two kinds of launch: the owner's own ([start]: a tap on the floating Home button, a quick settings tab, the climate
 * strip, voice), which always go; and AUTOMATIC ones ([auto]: Fisker's home came up by itself, back in Park, after
 * climate AUTO, a rotation wait, car start, a paired phone, setup recovery, the reopen after an update), which all pass
 * ONE arbiter (HomeArbiter.kt): never over a default home that isn't Driftwood, and paused for 2 minutes after a home
 * fight. Before it, a car where Fisker's home was still the default HOME strobed: Fisker's home came up, Driftwood was
 * raised, Fisker's app sent the car "home" (= Fisker's) again, and so on, only slowed by the half-second coalescing.
 *
 * Every launch of Driftwood's own screen (MainActivity) from our code goes through here: the floating Home button and
 * the quick settings sheet's tabs (BackButtonService.openNova, showNovaAnywhere), HomeRecovery, voice ("open the
 * battery tab"), the climate strip's shortcuts (openDriftwoodAt), Start with the car, and the reopen after an update
 * (UpdatedReceiver). Several of those can fire within a moment of each other; launches within [WINDOW_MS] of the last
 * are coalesced into it (the one on its way brings the same screen, and the shared OpenTab request still applies).
 *
 * This is hygiene, not the proven cure for the Android 8.1 (API 27) "reportSizeConfigurations: ActivityRecord not found" crash:
 * which launch that crash came from is not known, and the system's own launches of the HOME activity (Home pressed in
 * another app, the task restored after a crash) never pass through our code. The protection for those, and for any
 * launch, is LaunchRaceGuard (CrashGuard.kt). (Grants.restart's relaunch is an alarm after the process ends: one launch.)
 */
object NovaLaunch {
    const val WINDOW_MS = 500L
    private val gate = LaunchDebounce(WINDOW_MS)

    fun allow(): Boolean = gate.allow(android.os.SystemClock.elapsedRealtime())

    /**
     * Runs [launch] unless another launch went less than [WINDOW_MS] ago. Returns true when it launched or a launch
     * is already on its way (so no caller falls back to a second one), false when [launch] failed.
     */
    fun start(launch: () -> Unit): Boolean {
        if (!allow()) { runCatching { DriveLog.add("   (Driftwood launch coalesced with the one just before)") }; return true }
        return runCatching(launch).isSuccess
    }

    /** [intent] (one of Driftwood's own activities) started from [context], as a new task, on the main display if [mainDisplay]. */
    fun start(context: android.content.Context, intent: android.content.Intent, mainDisplay: Boolean = false): Boolean = start launch@{
        // the main screen already there: brought to the front, not started again (a second task: MainTasks.kt)
        if (MainTasks.frontExisting(context, intent)) return@launch
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (mainDisplay) check(org.oceanlive.nova.ui.startOnMainDisplay(context, intent)) else context.startActivity(intent)
    }

    // ---- automatic raises (not the owner's own tap): one arbiter, HomeArbiter.kt ----

    private val arbiter = HomeArbiter()
    /** How long a read of the default home is trusted before it is read again (off the main thread). */
    const val HOME_TTL_MS = 10_000L
    private const val PREFS = "nova"
    private const val LAST_HOME = "homeOwnerLast"

    private val homeState = kotlinx.coroutines.flow.MutableStateFlow(HomeOwner.UNKNOWN)
    /** Who the default home is, as last read (UNKNOWN until the first read); refreshed by [homeOwner] and [refreshHome]. */
    val homeFlow: kotlinx.coroutines.flow.StateFlow<HomeOwner> get() = homeState
    @Volatile private var homeReadAt = Long.MIN_VALUE / 2
    private val reading = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The owner picked Driftwood in Android's home chooser ("Just once" or "Always") since this process started. */
    @Volatile private var pickedNova = false
    @Volatile private var lastRefusalLog = Long.MIN_VALUE / 2
    private var lastRefusal: HomeArbiter.Verdict? = null

    /**
     * Who the default home is: the last read, read again off the main thread when older than [HOME_TTL_MS]. Before any
     * read in this process, the last one saved (so a restart at car start still knows Driftwood is home); with none
     * saved either (the first run of this build, cleared data), read right now on this thread
     * (HomeArbiter.ownerForDecision): one resolveActivity call, as Setup.novaIsHome does, so the first automatic raise
     * (the reopen after the update, car start) is decided on the real default home, not refused as UNKNOWN.
     */
    fun homeOwner(context: android.content.Context): HomeOwner {
        val c = context.applicationContext
        // (a read that found no home at all is not repeated inline more than once per HOME_TTL_MS)
        if (homeState.value == HomeOwner.UNKNOWN && android.os.SystemClock.elapsedRealtime() - homeReadAt >= HOME_TTL_MS) {
            val saved = runCatching {
                c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(LAST_HOME, null)
                    ?.let { n -> HomeOwner.entries.firstOrNull { it.name == n } }
            }.getOrNull()
            val owner = HomeArbiter.ownerForDecision(homeState.value, saved) { readHome(c) }
            if (owner != HomeOwner.UNKNOWN) homeState.compareAndSet(HomeOwner.UNKNOWN, owner)
        }
        if (android.os.SystemClock.elapsedRealtime() - homeReadAt >= HOME_TTL_MS) refreshHome(c)
        return homeState.value
    }

    /** Reads the default home now, on this thread, and keeps it (a change is logged and saved). */
    private fun readHome(c: android.content.Context): HomeOwner {
        val pkg = runCatching {
            c.packageManager.resolveActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val owner = HomeOwner.of(pkg, c.packageName)
        homeReadAt = android.os.SystemClock.elapsedRealtime()
        if (owner != HomeOwner.UNKNOWN) {
            val was = homeState.value
            homeState.value = owner
            if (owner != was) {
                runCatching { DriveLog.add("default home: $owner") }
                runCatching { c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putString(LAST_HOME, owner.name).apply() }
            }
        }
        return owner
    }

    /** Reads the default home again now, off the main thread (one read at a time). */
    fun refreshHome(context: android.content.Context) {
        val c = context.applicationContext
        if (!reading.compareAndSet(false, true)) return
        runCatching {
            kotlin.concurrent.thread(name = "home-owner", isDaemon = true) {
                try { readHome(c) } finally { reading.set(false) }
            }
        }.onFailure { reading.set(false) }
    }

    /** MainActivity was started by Android's HOME (Home pressed and Driftwood picked, or Driftwood is the default home). */
    fun homeIntentArrived(context: android.content.Context) {
        pickedNova = true
        refreshHome(context)
    }

    /**
     * A real app screen came to the front (BackButtonService): Driftwood's main screen ([novaInFront]) or another app's.
     * Feeds the fight detector: an automatic raise that keeps losing the front pauses automatic raises (HomeArbiter.kt).
     */
    fun onFront(novaInFront: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (arbiter.front(now, novaInFront)) {
            android.util.Log.w("NovaFront", "home fight detected: no automatic raise of Driftwood for 2 minutes")
            runCatching { DriveLog.add("home fight detected: Driftwood and the default home kept taking the screen from each other; " +
                "Driftwood won't come up by itself for 2 minutes (a tap still opens it)") }
        }
    }

    /**
     * Every AUTOMATIC raise of Driftwood (Fisker's home came up unasked, back in Park, after an automation, car start,
     * after an update, setup recovery) goes through here; the owner's own taps use [start]. Goes only if the arbiter
     * agrees ([HomeArbiter]: Driftwood is the default home or was picked in the chooser, and no fight was seen in the
     * last 2 minutes), then the same half-second coalescing as [start]. Returns whether a launch went or is on its way.
     */
    fun auto(context: android.content.Context, why: String, launch: () -> Unit): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val owner = homeOwner(context)
        val v = arbiter.autoRaise(now, owner, pickedNova)
        if (v == HomeArbiter.Verdict.FIGHT) {
            android.util.Log.w("NovaFront", "home fight detected ($why): no automatic raise of Driftwood for 2 minutes")
            runCatching { DriveLog.add("home fight detected: Driftwood was raised by itself ${HomeFightDetector.MAX_RAISES} times " +
                "in ${HomeFightDetector.BURST_MS / 1000} s; it won't come up by itself for 2 minutes (a tap still opens it)") }
        }
        if (v != HomeArbiter.Verdict.GO) {
            // a refused raise is logged once per kind and then at most every 30 s (the service may ask often)
            if (v != lastRefusal || now - lastRefusalLog >= 30_000) {
                lastRefusal = v; lastRefusalLog = now
                runCatching { DriveLog.add("   (Driftwood not raised: $why; " + when (v) {
                    HomeArbiter.Verdict.NOT_HOME -> "default home is $owner, not Driftwood"
                    HomeArbiter.Verdict.FIGHT -> "home fight detected, paused"
                    else -> "home fight seen, paused"
                } + ")") }
            }
            return false
        }
        lastRefusal = null
        if (!allow()) { runCatching { DriveLog.add("   (Driftwood launch coalesced with the one just before)") }; return true }
        val ok = runCatching(launch).isSuccess
        if (ok) arbiter.raised(now)
        return ok
    }

    /** [auto] for [intent] (one of Driftwood's own activities), as a new task, on the main display if [mainDisplay]. */
    fun auto(context: android.content.Context, intent: android.content.Intent, why: String, mainDisplay: Boolean = false): Boolean = auto(context, why) launch@{
        if (MainTasks.frontExisting(context, intent)) return@launch
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (mainDisplay) check(org.oceanlive.nova.ui.startOnMainDisplay(context, intent)) else context.startActivity(intent)
    }
}

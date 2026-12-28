package org.oceanlive.nova.icc

/**
 * Settings, "Close apps in the background" (head unit only; off until the owner turns it on): an app that leaves the
 * front is closed once it has stayed in the background for the chosen time, so forgotten apps stop using the head
 * unit's memory and CPU. Driftwood itself, Fisker's OTA updater (which hosts the owner's bridge), the home screen, the
 * keyboard, accessibility apps, system apps and the car's own apps are never closed; nor, with "Keep apps that are
 * playing or navigating" on, an app that plays, navigates, shows a foreground notification or during a call.
 *
 * Everything here is pure (timers, exclusions, rate limit), so it is unit-tested (BackgroundCloseTest). The Android
 * side (what's in front, the facts, the closing itself) is [BackgroundCloser].
 */
object BackgroundClose {
    /** Fisker's OTA updater: hosts the owner's bridge, never closed. */
    const val OTA_UPDATER = "com.fisker.fiskerotainstaller"

    /** The delay choices, in ms (10 s, 30 s, 2 min); [DEFAULT_DELAY_MS] when nothing (or something else) is saved. */
    val DELAYS_MS = listOf(10_000L, 30_000L, 120_000L)
    const val DEFAULT_DELAY_MS = 30_000L

    /** At most one close per app in this time, whatever else happens (an app reopening itself is never looped on). */
    const val MIN_GAP_MS = 60_000L

    /** Exceptions the owner can add; more than this is cut (the list is short by design). */
    const val MAX_EXCEPTIONS = 30

    data class Config(
        val on: Boolean = false,
        val delayMs: Long = DEFAULT_DELAY_MS,
        val keepPlaying: Boolean = true,
        val exceptions: Set<String> = emptySet(),
    )

    /** Pure: a saved delay snapped to one of the choices. */
    fun delayOrDefault(ms: Long): Long = if (ms in DELAYS_MS) ms else DEFAULT_DELAY_MS

    /** Pure: "10 s", "30 s", "2 min". */
    fun delayLabel(ms: Long): String = if (ms >= 60_000 && ms % 60_000 == 0L) "${ms / 60_000} min" else "${ms / 1000} s"

    /** Pure: a package name that is safe to put in a shell command (letters, digits, '_' and dots only). */
    fun safePackage(pkg: String): Boolean = pkg.length <= 200 && Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$""").matches(pkg)

    /** Pure: Driftwood or one of its helpers (the switcher, ...): every org.oceanlive.* package. */
    fun isDriftwood(pkg: String, nova: String): Boolean = pkg == nova || pkg.startsWith("org.oceanlive.")

    /**
     * Pure: packages never closed whatever the moment (no timer is even started for them): Driftwood, the OTA updater,
     * Android's and the car's own (com.android.*, android, Harman's, TomTom's) and the owner's exceptions.
     */
    fun neverByName(pkg: String, nova: String, exceptions: Set<String> = emptySet()): Boolean =
        pkg.isBlank() || isDriftwood(pkg, nova) || pkg == OTA_UPDATER || pkg == "android" || pkg.startsWith("com.android.") ||
            pkg.startsWith("com.harman.") || pkg.startsWith("com.tomtom.") || pkg in exceptions

    /** Pure: an app is part of the system image (system, persistent, or installed under /system or /vendor). */
    fun systemApp(system: Boolean, persistent: Boolean, sourceDir: String?): Boolean =
        system || persistent || sourceDir?.let { it.startsWith("/system/") || it.startsWith("/vendor/") || it.startsWith("/product/") } == true

    /** What Android says about one installed app. Null fields: not known. */
    data class AppInfo(val system: Boolean, val persistent: Boolean, val sourceDir: String?)

    /** Android's process importance levels this file uses (ActivityManager.RunningAppProcessInfo). */
    const val IMPORTANCE_FOREGROUND = 100
    const val IMPORTANCE_VISIBLE = 200      // (125, a foreground service, and 150 are between: not on screen)
    const val IMPORTANCE_PERCEPTIBLE = 230

    /** Everything Android says at the moment a timer runs out. */
    data class Facts(
        val nova: String,
        /** The app in front now (BackButtonService). */
        val front: String?,
        /** The default home screen (null: none chosen). */
        val home: String?,
        /** The default and the enabled keyboards. */
        val imes: Set<String> = emptySet(),
        /** Apps with an enabled accessibility service. */
        val accessibility: Set<String> = emptySet(),
        /** Null: not installed any more (nothing to close). */
        val app: AppInfo?,
        /** Apps with a media session that is playing (null: sessions not readable, no notification access). */
        val playing: Set<String>? = emptySet(),
        /** Fallback without sessions: AudioManager.isMusicActive, and the last app Driftwood saw playing. */
        val musicActive: Boolean = false,
        val lastMedia: String? = null,
        /** Apps with an ongoing navigation / foreground-service notification (null: no notification access). */
        val ongoing: Set<String>? = emptySet(),
        /** A phone call (Bluetooth or other) is going on. */
        val inCall: Boolean = false,
        /** Apps the owner set to start with the car (icc/StartWithCar.kt): they are meant to keep running. */
        val startWithCar: Set<String> = emptySet(),
        /** The lowest (most important) importance of the app's processes; null: not known or not running. */
        val importance: Int? = null,
    )

    enum class Keep(val log: String?) {
        OFF(null), NAMED(null), FRONT(null), HOME(null), KEYBOARD(null), ACCESSIBILITY(null), SYSTEM(null),
        NOT_INSTALLED(null), START_WITH_CAR(null),
        ON_SCREEN("on screen"), PLAYING("playing"), NAVIGATING("navigating or busy"), CALL("call in progress"),
    }

    /** Pure: why [pkg] must stay (null: it may be closed now). Checked again right before closing. */
    fun keep(pkg: String, config: Config, f: Facts): Keep? = when {
        !config.on -> Keep.OFF
        neverByName(pkg, f.nova, config.exceptions) -> Keep.NAMED
        pkg == f.front -> Keep.FRONT
        pkg == f.home -> Keep.HOME
        pkg in f.imes -> Keep.KEYBOARD
        pkg in f.accessibility -> Keep.ACCESSIBILITY
        f.app == null -> Keep.NOT_INSTALLED
        systemApp(f.app.system, f.app.persistent, f.app.sourceDir) -> Keep.SYSTEM
        pkg in f.startWithCar -> Keep.START_WITH_CAR
        // something of it is on screen (a floating window, a picture-in-picture): never closed from under the owner
        f.importance == IMPORTANCE_FOREGROUND || f.importance == IMPORTANCE_VISIBLE -> Keep.ON_SCREEN
        !config.keepPlaying -> null
        f.inCall -> Keep.CALL
        playing(pkg, f) -> Keep.PLAYING
        f.ongoing?.contains(pkg) == true -> Keep.NAVIGATING
        // without notification access: a foreground service / perceptible process is doing something the owner notices
        f.importance != null && f.importance <= IMPORTANCE_PERCEPTIBLE -> Keep.NAVIGATING
        else -> null
    }

    /**
     * Pure: why a tap on "Close" (hold an app's icon in Apps) leaves [pkg] open, in the driver's words; null: it is closed. The
     * same apps stay as with the timer, whether that is switched on or not; one that only plays or shows the way is closed,
     * as the driver asked for this very one.
     */
    fun staysOpen(pkg: String, config: Config, f: Facts): String? = when (keep(pkg, config.copy(on = true, keepPlaying = false), f)) {
        null -> if (f.inCall && (f.ongoing?.contains(pkg) == true || f.importance != null && f.importance <= IMPORTANCE_PERCEPTIBLE)) "Not during a call" else null
        Keep.NAMED -> if (pkg in config.exceptions) "It is on your list of apps that stay open" else NEEDED
        Keep.HOME, Keep.KEYBOARD, Keep.ACCESSIBILITY, Keep.SYSTEM -> NEEDED
        Keep.START_WITH_CAR -> "It starts with the car and stays open"
        Keep.NOT_INSTALLED -> "It isn't installed any more"
        else -> "It is on the screen right now"
    }
    const val NEEDED = "The car needs it, so it stays open"

    /** Pure: what is said after a tap on "Close": [closed] null: Android doesn't tell. */
    fun closedWords(label: String, closed: Boolean?): String = when (closed) {
        true -> "$label is closed"
        false -> "$label is still running: the car's ADB doesn't answer"
        null -> "$label was told to close"
    }

    /**
     * Pure: [pkg] plays. From media sessions when readable; otherwise, while music plays, the last app seen playing, and
     * any app when that isn't known (keeping one too many beats stopping the owner's music).
     */
    fun playing(pkg: String, f: Facts): Boolean {
        if (f.playing != null) return pkg in f.playing || (f.musicActive && f.lastMedia == pkg)
        return f.musicActive && (f.lastMedia == null || f.lastMedia == pkg)
    }

    /** Pure: an ongoing notification that means "still working" (navigation, a foreground service, a call). */
    fun ongoingKeeps(foregroundService: Boolean, ongoing: Boolean, category: String?): Boolean =
        foregroundService || (ongoing && category in setOf("navigation", "transport", "call", "progress"))

    /**
     * Pure: whether a window that came up should count as "this app is now in front" for the timers. Fisker's climate
     * strip (buttonbar.ButtonBarActivity on the other display), the framework's debugpermissions.SetupActivity and
     * the car's other non-home windows fire when the strip is touched, while the owner's app stays on the main screen:
     * counting them would start a timer for the app the owner is using. Only Fisker's home screen counts of its windows.
     */
    fun countsAsFront(pkg: String?, className: String?): Boolean {
        if (pkg.isNullOrEmpty() || className.isNullOrEmpty()) return false
        if (className.contains("debugpermissions") || className.contains("ButtonBar")) return false
        if (pkg.startsWith("com.tomtom.ivi")) return DriveOverlay.isFiskerHome(className)
        return true
    }

    /**
     * What UsageStatsManager says about one app (wall-clock ms): its last MOVE_TO_FOREGROUND and MOVE_TO_BACKGROUND
     * events. Null as a whole: Driftwood has no usage access (it can't tell).
     */
    data class Usage(val lastForeground: Long?, val lastBackground: Long?)

    /** Clock slack between the accessibility event and Android's usage event for the same switch. */
    const val USAGE_SLACK_MS = 3_000L

    /**
     * Pure: Android confirms [usage]'s app is in the background and has stayed there since it left the front at
     * [leftAtWall]: it went to the background after it last came to the front, and it didn't come to the front again
     * after leaving. Without usage access ([usage] null) nothing is confirmed.
     */
    fun backgroundConfirmed(usage: Usage?, leftAtWall: Long): Boolean {
        val bg = usage?.lastBackground ?: return false
        val fg = usage.lastForeground
        if (fg != null && fg > bg) return false                          // in front (or resumed) since
        if (fg != null && fg > leftAtWall + USAGE_SLACK_MS) return false  // came back after the timer started
        return true
    }

    /** After ActivityManager.killBackgroundProcesses: what to do next. */
    enum class Next { DONE, FORCE_STOP, CHECK_WITH_ADB, GIVE_UP }

    /**
     * Pure: [alive] is whether the app still has a process (null: Android doesn't tell Driftwood about other apps'
     * processes); [adb] whether the car's ADB answers. Only `am force-stop` is ever sent (never a pm command).
     * [confirmed]: Android's usage events confirm the app is in the background ([backgroundConfirmed]). When Android
     * won't say whether the app runs ([alive] null), nothing proves it isn't still on screen, so the car's ADB is used
     * only with that confirmation; without it, killBackgroundProcesses (which never touches a visible app) is all.
     */
    fun afterKill(alive: Boolean?, adb: Boolean, confirmed: Boolean = true): Next = when {
        alive == false -> Next.DONE
        alive == null && !confirmed -> Next.DONE
        !adb -> if (alive == null) Next.DONE else Next.GIVE_UP
        alive == true -> Next.FORCE_STOP
        else -> Next.CHECK_WITH_ADB
    }

    /** Pure: the Drive log line for a close. */
    fun closedLine(label: String, delayMs: Long) = "Closed $label (in background ${delayLabel(delayMs)})"

    /**
     * The timers: which app left the front when, and when each was last closed. Thread-safe (the front changes on the
     * main thread, timers run out on Driftwood's closer thread).
     */
    class Book {
        private val leftAt = HashMap<String, Long>()
        private val lastClose = HashMap<String, Long>()
        var front: String? = null
            @Synchronized get
            private set

        /**
         * [pkg] came to the front at [now]: its own timer is cancelled (back before the delay), and the app it replaced
         * gets one, unless it is one never closed by name. Returns the app whose timer started (null: none).
         */
        @Synchronized
        fun onFront(pkg: String, now: Long, nova: String, exceptions: Set<String> = emptySet()): String? {
            leftAt.remove(pkg)
            val prev = front
            front = pkg
            if (prev == null || prev == pkg || neverByName(prev, nova, exceptions)) return null
            leftAt[prev] = now
            return prev
        }

        /** The timer for [pkg] ran out at [now]: whether it is still running (not cancelled), long enough and in the background. */
        @Synchronized
        fun due(pkg: String, now: Long, delayMs: Long): Boolean {
            val at = leftAt[pkg] ?: return false
            return pkg != front && now - at >= delayMs
        }

        /** When [pkg]'s pending timer started (null: none). */
        @Synchronized
        fun leftAt(pkg: String): Long? = leftAt[pkg]

        /** Whether a timer is pending for [pkg]. */
        @Synchronized
        fun pending(pkg: String): Boolean = pkg in leftAt

        /** Whether [pkg] may be closed now (one close per app per [MIN_GAP_MS]). */
        @Synchronized
        fun allowed(pkg: String, now: Long): Boolean = lastClose[pkg]?.let { now - it >= MIN_GAP_MS || now < it } ?: true

        /** The timer for [pkg] is done (kept or closed): it starts again only when the app comes back and leaves. */
        @Synchronized
        fun drop(pkg: String) { leftAt.remove(pkg) }

        /** [pkg] is being closed at [now]: the timer ends and the rate limit starts. */
        @Synchronized
        fun closing(pkg: String, now: Long) { leftAt.remove(pkg); lastClose[pkg] = now }

        /** The feature was turned off: every timer goes. */
        @Synchronized
        fun clear() { leftAt.clear() }
    }
}

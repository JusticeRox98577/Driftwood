package org.oceanlive.nova.car

import org.oceanlive.nova.link.Gear

/**
 * Whether the car is KNOWN to be driving, for anything that covers or closes the owner's apps (the floating Nova
 * over a video app). Only real evidence counts, held without a break for [HOLD_MS]: gear D, or a speed above
 * [SPEED_CENTI_KMH]. An unknown gear (this ICC often can't read P), N (the raw 0 may be what this car sends while
 * standing) and a reading that flickers never count, so a car standing in Park never has its apps covered.
 *
 * The car's own driving lock (the ICC's car service) stays the first line for "no video while driving": this only
 * adds Nova's own guard on top of it, and only on known driving.
 */
object DriveConfirm {
    /** 3 km/h, in the link's 0.01 km/h. */
    const val SPEED_CENTI_KMH = 300
    /** How long the evidence must hold without a break before it counts. */
    const val HOLD_MS = 3_000L

    /** [since]: when the current unbroken run of evidence began (null: none now). [driving]: confirmed. */
    data class State(val since: Long? = null, val driving: Boolean = false)

    /**
     * Pure: whether one reading is evidence of driving: gear D, or a real speed. Never UNKNOWN, N or no data alone, and
     * never while P is read (a car in P can't move: a speed then is stale or noise, and must not cover a parked app).
     */
    fun evidence(gear: Gear?, speedCentiKmh: Int?): Boolean =
        gear != Gear.P && (gear == Gear.D || (speedCentiKmh ?: 0) > SPEED_CENTI_KMH)

    /**
     * Pure: the next state after a reading at [nowMs]. Driving is confirmed once evidence has held for [HOLD_MS];
     * any reading without evidence (UNKNOWN, P, N, standing still) breaks the run and ends the confirmation.
     */
    fun step(s: State, gear: Gear?, speedCentiKmh: Int?, nowMs: Long): State {
        if (!evidence(gear, speedCentiKmh)) return State()
        val since = s.since ?: nowMs
        return State(since, nowMs - since >= HOLD_MS)
    }

    /** The live state, fed by BackButtonService every half second. */
    @Volatile var now: State = State()
        private set

    /** Feeds one reading of the car's latest data; returns whether driving is confirmed now. */
    fun update(gear: Gear?, speedCentiKmh: Int?, nowMs: Long): Boolean {
        now = step(now, gear, speedCentiKmh, nowMs)
        return now.driving
    }

    /** Video players (Nova's Watch tab) and the browser it opens streaming sites in: never on screen while driving. */
    private val videoApps = setOf(
        "org.schabi.newpipe",
        "org.schabi.newpipelegacy",           // NewPipe Legacy: not NewPipe, so not excepted
        "com.github.libretube",
        "com.teamsmart.videomanager.tv",      // SmartTube
        "com.liskovsoft.smarttubetv",         // SmartTube beta (com.liskovsoft.smarttubetv.beta)
        "org.polymorphicshade.tubular",       // Tubular
        "InfinityLoop1309.NewPipeEnhanced",   // PipePipe
        "com.futo.platformplayer",            // Grayjay
        "com.github.andreyasadchy.xtra",
        "org.jellyfin.mobile",
        "org.videolan.vlc",
        "is.xyz.mpv",
        "org.mozilla.fennec_fdroid",
        "org.mozilla.firefox",
        "org.mozilla.focus",
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient",
        "com.disney.disneyplus",
    )

    /** Screen projection apps (an addon board's companion that mirrors the board's Home screen onto the ICC, like
     *  CarPlay). Made for driving, so never treated as video even if they declare themselves as a video app.
     *  Add the companion's exact package name here. */
    val projectionApps = setOf<String>(
        "cn.manstep.phonemirrorBox",   // AutoKit: the AI box's CarPlay / Android Auto screen (it also opens web links, so the browser rule caught it)
        // "org.schabi.newpipe",
    )

    fun isProjectionApp(pkg: String?): Boolean = pkg != null && (pkg in projectionApps || projectionApps.any { pkg.startsWith("$it.") })

    fun isVideoApp(pkg: String?): Boolean = pkg != null && !isProjectionApp(pkg) &&
        (pkg in videoApps || videoApps.any { pkg.startsWith("$it.") })

    /**
     * Pure: whether [pkg] is of a kind kept off the screen while driving: a video-list app always; with the installed
     * apps' [kinds] read, also video, games, photo viewers and browsers (AppKinds), unless it is one of Driving's
     * exceptions (always-allowed, projection, the updater if allowed). [kinds] null: the video list only. A package
     * missing from read [kinds] (just installed or updated, the reread not finished) is covered unless excepted, as
     * mayOpen refuses it.
     */
    fun blockedWhileDriving(pkg: String?, kinds: Map<String, AppKinds.Kind>?, updaterAllowed: Boolean): Boolean =
        pkg != null && (isVideoApp(pkg) ||
            (kinds != null && kinds[pkg]?.blockedWhileDriving != false && !Driving.excepted(pkg, updaterAllowed)))

    /**
     * Pure: whether Nova should cover the app in front with its window now: only a video app, game, photo viewer or
     * browser ([blockedWhileDriving]), only when driving is confirmed ([driving], see [step]), never in Reverse (the
     * camera), never twice (already [overlayShowing]).
     */
    fun coverVideo(driving: Boolean, frontPkg: String?, overlayShowing: Boolean, reverse: Boolean,
                   kinds: Map<String, AppKinds.Kind>? = AppKinds.cache, updaterAllowed: Boolean = Driving.updaterWhileDriving): Boolean =
        driving && !overlayShowing && !reverse && blockedWhileDriving(frontPkg, kinds, updaterAllowed)

    /** How long the plain cover stays after driving was last confirmed (a gear reading that flickers), unless P is read. */
    const val COVER_KEEP_MS = 10_000L

    /**
     * Pure: whether the plain black cover (safe start: Nova's own window, which normally covers the app, stays away
     * then) is up: it comes when [wanted] ([coverVideo]) and stays while the app it covers is still in front
     * ([blocked]) until P is read, the camera shows ([reverse]) or driving wasn't confirmed for [COVER_KEEP_MS].
     */
    fun plainCover(wanted: Boolean, up: Boolean, blocked: Boolean, parked: Boolean, reverse: Boolean, sinceDrivingMs: Long): Boolean =
        wanted || (up && blocked && !parked && !reverse && sinceDrivingMs in 0..COVER_KEEP_MS)
}

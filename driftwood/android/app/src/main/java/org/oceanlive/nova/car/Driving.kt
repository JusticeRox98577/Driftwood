package org.oceanlive.nova.car

import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/**
 * What may be on screen while the car moves, CarPlay-style: every app opens at any speed except video apps, games,
 * photo viewers and web browsers (AppKinds), which open only when the car is known to be parked: gear P from the
 * supervisor. Unknown gear (link down, gear frame not set up yet, see docs/software.md open question 1) counts as
 * moving, so the safe answer is the default. The dashboard, navigation, music, CoastPlay and settings are always
 * allowed. Until the installed apps' kinds are read (AppKinds.cache null) only those always-allowed apps open outside
 * Park, as before.
 */
object Driving {
    /** Gear P is read. Never the Demo car's: someone may be driving the real one with Demo on. */
    fun parked(v: Vehicle?): Boolean = parked(v, org.oceanlive.nova.Demo.gearIsSample)

    /** Pure: [parked]; [sampleGear]: [v] is the Demo car's, so the gear isn't known. */
    fun parked(v: Vehicle?, sampleGear: Boolean): Boolean = v != null && v.gear == Gear.P && !sampleGear

    /**
     * Whether the car is in Reverse: its camera shows, and no window of Driftwood's may lie over it. With Demo on, [v] is
     * the Demo car's (always P), so the real gear is asked as well (CarFeed.reverseBehindDemo).
     */
    fun reversing(v: Vehicle?): Boolean = v?.gear == Gear.R || org.oceanlive.nova.CarFeed.reverseBehindDemo()

    /**
     * Pure: whether the car is known to be driving, for installs (Android's Install screen, which the car's driving
     * lock covers outside Park): a known gear other than P is read (D, R, N), or a speed above 0. An unknown gear
     * (null, or no reading: UNKNOWN) with the speed 0 or unknown isn't: this ICC may never read P, so a missing
     * reading never holds an install back.
     */
    fun knownDriving(gear: Gear?, speedCentiKmh: Int?): Boolean =
        (gear != null && gear != Gear.UNKNOWN && gear != Gear.P) || (speedCentiKmh ?: 0) > 0

    /** [knownDriving] for the car's latest data (null: no car data yet, which isn't driving). */
    fun knownDriving(v: Vehicle?): Boolean = knownDriving(v?.gear, v?.speedCentiKmh)

    /** Apps that are always fine while driving, even if they are of a kind that waits for Park: the exact package or
     *  its dot-separated children ("com.waze" matches "com.waze.beta", not "com.wazeX"); an entry ending in "." is a
     *  plain prefix. */
    private val alwaysAllowed = listOf(
        "org.oceanlive.",
        "com.google.android.apps.maps",
        "com.waze",
        "net.osmand",
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.pandora.android",
        "au.com.shiftyjelly.pocketcasts",
        "com.iternio.abrpapp",
        // CarPlay / Android Auto: made for driving. CoastPlay itself keeps video to Park.
        "com.coastplay",
        // NewPipe: opens any time for its audio-only player. Its video is still covered while driving (DriveConfirm.coverVideo).
        "org.schabi.newpipe",
    )

    /** Fisker's updater app. Owners with the vehicle-data bridge need it running while driving; it shows no video and
     *  goes to the background by itself. Openable while driving only when the owner turns this on (off by default). */
    const val FISKER_UPDATER = "com.fisker.fiskerotainstaller"

    /** Settings > Driftwood while driving > "Allow Fisker's updater while driving" (DriveSettings). */
    @Volatile var updaterWhileDriving: Boolean = false

    /** What the Park-only message says, wherever an app is refused outside Park. */
    const val PARK_ONLY = "Video, games and browsers open in Park"
    /** Added where no gear is read (an AI box, an adapter alone, a head unit whose gear stays unknown). */
    const val NO_GEAR = "Driftwood can't read the car's gear now, so it can't tell the car is parked."

    /** Pure: whether a gear is read at all: without one, "in Park" never comes true ([parked]). */
    fun gearRead(v: Vehicle?): Boolean = v != null && v.gear != Gear.UNKNOWN

    /** Pure: the words for a refusal outside Park, with the reason when it isn't the driving but a missing gear. */
    fun parkOnly(v: Vehicle?): String = if (gearRead(v)) "$PARK_ONLY." else "$PARK_ONLY. $NO_GEAR"

    fun mayOpen(packageName: String, v: Vehicle?): Boolean = mayOpen(packageName, v, updaterWhileDriving)

    /** Pure: an exception that opens at any speed whatever its kind: projection, always-allowed, the updater if allowed. */
    fun excepted(packageName: String, updaterAllowed: Boolean): Boolean =
        DriveConfirm.isProjectionApp(packageName) || alwaysAllowed.any { if (it.endsWith(".")) packageName.startsWith(it) else packageName == it || packageName.startsWith("$it.") } ||
            (updaterAllowed && packageName == FISKER_UPDATER)

    /**
     * Pure: [mayOpen] with the updater setting and the installed apps' [kinds] passed in. In Park: anything. Outside
     * Park (unknown gear included): the exceptions, and any installed app that isn't video, a game, a photo viewer or a
     * browser. [kinds] null (not read yet): only the exceptions, the old rule. A package missing from [kinds] isn't
     * installed and isn't opened.
     */
    fun mayOpen(packageName: String, v: Vehicle?, updaterAllowed: Boolean, kinds: Map<String, AppKinds.Kind>? = AppKinds.cache): Boolean =
        parked(v) || excepted(packageName, updaterAllowed) ||
            (kinds != null && !DriveConfirm.isVideoApp(packageName) && kinds[packageName]?.blockedWhileDriving == false)

    private const val PREF = "updaterWhileDriving"
    fun load(context: android.content.Context) {
        updaterWhileDriving = context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).getBoolean(PREF, false)
    }
    fun setUpdaterWhileDriving(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()
        updaterWhileDriving = on
    }
}

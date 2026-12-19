package org.oceanlive.nova.car

import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/**
 * What may be on screen while the car moves. Video and other apps that need the driver's eyes run only when
 * the car is known to be parked: gear P from the supervisor. Unknown gear (link down, gear frame not set up
 * yet, see docs/software.md open question 1) counts as moving, so the safe answer is the default.
 * The dashboard, navigation-style apps and settings are always allowed.
 */
object Driving {
    fun parked(v: Vehicle?): Boolean = v != null && v.gear == Gear.P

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

    /** Apps that are always fine while driving, by package name prefix. Everything else waits for Park. */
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

    fun mayOpen(packageName: String, v: Vehicle?): Boolean = mayOpen(packageName, v, updaterWhileDriving)

    /** Pure: [mayOpen] with the updater setting passed in. */
    fun mayOpen(packageName: String, v: Vehicle?, updaterAllowed: Boolean): Boolean =
        parked(v) || /* DriveConfirm.testBypass(packageName) || */ DriveConfirm.isProjectionApp(packageName) || alwaysAllowed.any { packageName.startsWith(it) } || (updaterAllowed && packageName == FISKER_UPDATER)

    private const val PREF = "updaterWhileDriving"
    fun load(context: android.content.Context) {
        updaterWhileDriving = context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).getBoolean(PREF, false)
    }
    fun setUpdaterWhileDriving(context: android.content.Context, on: Boolean) {
        context.getSharedPreferences("nova", android.content.Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()
        updaterWhileDriving = on
    }
}

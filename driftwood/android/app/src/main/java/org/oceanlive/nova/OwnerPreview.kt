package org.oceanlive.nova

/**
 * What not every build has (BuildConfig.OWNER_PREVIEW_FEATURES and NOVA_ICC_TEST, app/build.gradle.kts; OwnerPreviewGateTest).
 *
 * [enabled]: the test builds, the owner's (iccFast, the app-icc channel) and the testers' (iccTester, channel "owner" of
 * app-icc-public: only the cars the owner put on the list get it). A new page or reading may start there; it is about what is
 * shown, never about what is sent to the car. Today the Ocean network waits there (network/OceanNetwork.kt).
 *
 * [untriedCommands]: the owner's own car alone. With 2.8.0 the controls that were tried there first came to every build, as
 * normal settings; one that no car has confirmed yet says so where it stands ([NEW]), and looks whether the car followed. What
 * stays on the owner's car, each behind one question of its own:
 *  - the amplifier's own mute, which may silence the car's chimes (icc/AmpVolumeMute.kt),
 *  - the driver display's brightness and its day or night look (icc/DriverDisplaySettings.kt),
 *  - the side cameras above parking speed (icc/DrivingCameras.kt) and the driver display test (icc/InlayTest.kt),
 *  - the Phone page: calls, contacts and recent calls (phone/Calls.kt),
 *  - Workshop Mode (icc/CampingMode.kt), remote reading outside Park, and "Keep it on" of remote diagnostics (icc/RemoteDiag.kt).
 * And the doggy windows go by their position alone there, whose closed end was looked at; elsewhere the car's status has to agree (icc/OpenParts.kt).
 * Everywhere else none of these is drawn, found by the search or sent. Nobody has seen in a car what they do: a build of your own
 * that has them on is at your own risk.
 */
object OwnerPreview {
    val enabled: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES

    /** The owner's own car only, never a tester's: what is sent there and nowhere else asks this, not [enabled]. */
    val untriedCommands: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST

    /** Said once where a driver meets a control that no car has confirmed yet, in every build: on its page, or in its row's words. */
    const val NEW = "New, not tried in every car yet"

    /**
     * Pure: whether a reading nobody has compared with a car yet ([confirmed] false) says so where it stands: in every build
     * but the [owners], as that car is the one it is being compared in.
     */
    internal fun tellsGuess(confirmed: Boolean, owners: Boolean = untriedCommands): Boolean = !confirmed && !owners

    /** Pure: [words] made of such a reading, marked as one. */
    internal fun guess(words: String, confirmed: Boolean, owners: Boolean = untriedCommands): String = if (tellsGuess(confirmed, owners)) "$words (unconfirmed)" else words
}

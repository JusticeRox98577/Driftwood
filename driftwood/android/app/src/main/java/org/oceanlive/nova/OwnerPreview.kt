package org.oceanlive.nova

/**
 * Features the owner tries first (BuildConfig.OWNER_PREVIEW_FEATURES, app/build.gradle.kts; OwnerPreviewGateTest): in the
 * owner's test build (iccFast, the app-icc channel) and in the testers' build (iccTester, channel "owner" of
 * app-icc-public: only the cars the owner put on the list get it), never in the public build (iccPublic) nor any other.
 * Today: the redesigned Road view (ui/RadarScreen.kt) and its floating mini radar (icc/MiniRadarOverlay.kt).
 */
object OwnerPreview {
    val enabled: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES

    /**
     * Commands to the car that nobody has seen work yet: the owner's own car only, never a tester's. Everything that
     * writes to the car and isn't proven asks this, not [enabled].
     */
    val untriedCommands: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST
}

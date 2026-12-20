package org.oceanlive.nova

/**
 * Features the owner tries first: only in the owner's test build (iccFast, the app-icc channel), never in the public
 * build (iccPublic) nor any other (BuildConfig.OWNER_PREVIEW_FEATURES, app/build.gradle.kts; OwnerPreviewGateTest).
 * Today: the redesigned Road view (ui/RadarScreen.kt) and its floating mini radar (icc/MiniRadarOverlay.kt).
 */
object OwnerPreview {
    val enabled: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES
}

package org.oceanlive.nova.update

import android.content.Context

/**
 * Whether Nova itself is what the owner is looking at, for automatic installs: Android's install screen opens by
 * itself (a Nova update, a CoastPlay update) only then, never on top of another app. Otherwise the install waits and
 * its card says "Update ready – tap to install" (InstallPhase.ReadyToInstall); a tap (that card, Check now, Retry)
 * still opens the install screen at once.
 */
object NovaFront {
    /** MainActivity is resumed (set from its onResume / onPause). */
    @Volatile var activityResumed = false

    /** The car's own home screen (FiskerHome): with Nova's floating overlay over it, Nova is what shows. */
    const val CAR_HOME = "com.tomtom.ivi.fisker.product.fiskerapp"

    /** Now, from what the app knows: MainActivity, the floating drive overlay and the app in front (the ICC's service). */
    fun now(context: Context): Boolean = isFront(
        activityResumed,
        runCatching { org.oceanlive.nova.icc.DriveOverlay.showing }.getOrDefault(false),
        org.oceanlive.nova.icc.BackButtonService.frontPackage,
        context.packageName,
    )

    /**
     * Pure: Nova is in front when MainActivity is resumed, or its floating overlay is showing with no other app in
     * front (the app in front is Nova or the car's home screen; unknown is not enough).
     */
    fun isFront(activityResumed: Boolean, overlayShowing: Boolean, front: String?, own: String): Boolean = when {
        activityResumed -> true
        overlayShowing && front != null && (front == own || front == CAR_HOME) -> true
        else -> false
    }

    /**
     * Pure: whether Android's install screen may open now: always for the owner's own tap ([tapped]: the card's
     * Install, Check now, Retry, Install CoastPlay now), for an automatic install only with Nova in front and no phone
     * call on ([inCall]: an update ends Driftwood for a moment, and with it the call's keys on this screen).
     */
    fun mayOpenInstaller(tapped: Boolean, novaFront: Boolean, inCall: Boolean = org.oceanlive.nova.phone.Calls.live): Boolean = tapped || (novaFront && !inCall)
}

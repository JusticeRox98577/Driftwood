package org.oceanlive.nova.icc

import org.oceanlive.nova.car.DriveConfirm

/**
 * A screen projection app in front (car/DriveConfirm.projectionApps: AutoKit, the AI box's CarPlay / Android Auto
 * screen), treated like CoastPlay: made for driving, open at any speed, never covered. CoastPlay has its own drive
 * window and swap button (CoastPlaySwap.kt) and is left to them; everything here is for the other projection apps.
 * All pure (ProjectionFrontTest); BackButtonService does the windows.
 *
 * Two things:
 *  - Back to it ([step]): the car takes the screen away by itself when it leaves Park (it sends the car "home", which is
 *    Driftwood once Fisker's launcher is hidden, or Fisker's home; the driving lock may follow), and Driftwood's
 *    floating window then stayed over AutoKit, so the owner had to find their way back to it. When that happens
 *    within [LEFT_PARK_MS] of the last P (the gear lags the window, so P still read counts too), AutoKit comes back to
 *    the front once the car is out of Park, after Reverse (the camera) if the car backs out first. Still in Park after
 *    [SETTLE_MS], or the owner opening something else, ends it. At most once per [MIN_GAP_MS], so a car that locks the
 *    app is never fought.
 *  - The car's keys over it ([keysWanted], [route]): the car's key events (icc/CarKeys.kt: volume roller, left scroll
 *    wheel, wheel presses, the left pad) go to the focused window. Over AutoKit that was AutoKit's, so none of them
 *    reached Driftwood (an accessibility key filter doesn't see keys the car injects: CarKeysService.kt). A tiny,
 *    invisible, untouchable window of Driftwood's takes the key focus while AutoKit is in front (ProjectionKeys.kt):
 *    the keys the owner gave an action do it; media keys go on to the app's media session (CarPlay's next / previous);
 *    Back steps aside and goes to AutoKit; anything else is dropped. Touches always reach AutoKit.
 */
object ProjectionFront {
    /** How long after the last P a window that came up by itself counts as the car leaving Park. */
    const val LEFT_PARK_MS = 10_000L
    /** Still in Park this long after the window came up: it was the owner (or the car starting), not leaving Park. */
    const val SETTLE_MS = 1_500L
    /** The first look: the car's own "home" and lock are still arriving before this. */
    const val REOPEN_AFTER_MS = 600L
    /** Never waits longer than this (a long Reverse, the car parked without P read). */
    const val GIVE_UP_MS = 120_000L
    /** At most one return per this long: a car that keeps locking the app is left alone (Driftwood's window stays). */
    const val MIN_GAP_MS = 15_000L
    /** A window this soon after the owner's own Back or Home tap is the owner's doing (Back out of AutoKit), not the car's. */
    const val OWNER_TAP_MS = 3_000L

    /** Pure: a projection app other than CoastPlay ([coastPackages]: CoastPlaySwap.PACKAGES). */
    fun isProjection(pkg: String?, coastPackages: Collection<String> = CoastPlaySwap.PACKAGES): Boolean =
        pkg != null && DriveConfirm.isProjectionApp(pkg) && pkg !in coastPackages

    /**
     * Pure: whether a window that came over [covered] by itself (Driftwood's home, Fisker's home, the driving lock)
     * is the car leaving Park: [covered] is a projection app, nothing was asked for ([asked]: the owner's Home,
     * Fisker's or CoastPlay's screen chosen), and P is read now ([parkedNow]: the gear lags the window) or was read
     * [sinceParkedMs] ago, at most [LEFT_PARK_MS] (null: not read this start). [sinceReturnMs]: since the last return
     * (null: none yet); within [MIN_GAP_MS] the car is taken to refuse the app and nothing happens.
     */
    fun coveredByCar(covered: String?, asked: Boolean, parkedNow: Boolean, sinceParkedMs: Long?, sinceReturnMs: Long?): Boolean =
        isProjection(covered) && !asked && (parkedNow || (sinceParkedMs != null && sinceParkedMs in 0..LEFT_PARK_MS)) &&
            !(sinceReturnMs != null && sinceReturnMs in 0 until MIN_GAP_MS)

    enum class Step { REOPEN, WAIT, DROP }

    /**
     * Pure: what to do [elapsedMs] after the window came over the projection app. [ownerMoved]: the owner opened
     * something else meanwhile (another app, Driftwood's Home, Fisker's or CoastPlay's screen). Reverse waits (the
     * camera shows); P still read after [SETTLE_MS] drops it (the car didn't leave Park); out of Park it reopens.
     */
    fun step(elapsedMs: Long, parked: Boolean, reverse: Boolean, ownerMoved: Boolean): Step = when {
        ownerMoved || elapsedMs >= GIVE_UP_MS -> Step.DROP
        elapsedMs < REOPEN_AFTER_MS || reverse -> Step.WAIT
        parked -> if (elapsedMs < SETTLE_MS) Step.WAIT else Step.DROP
        else -> Step.REOPEN
    }

    /**
     * Pure: whether the owner moved on while a return waited: an app in front that is neither the projection app
     * ([covered]) nor one that keeps its own layout (AppMargin.ownLayout: Driftwood, Fisker's and the car's own screens,
     * the camera in Reverse), or Driftwood / Fisker's / CoastPlay's screen opened on purpose ([asked]).
     */
    fun ownerMoved(front: String?, covered: String, nova: String, asked: Boolean): Boolean =
        asked || (front != null && front != covered && !AppMargin.ownLayout(front, nova))

    // ---- the car's keys over it ----

    /**
     * Pure: whether Driftwood's key window is up: Settings' "Keys over AutoKit" ([setting]) and "Use the car's buttons"
     * ([buttonsOn]) on, a projection app in [front], not while Driftwood's own window is up ([overlayShowing]: it has
     * the keys then), not in Reverse, not while it steps aside for a Back ([aside]).
     */
    fun keysWanted(setting: Boolean, buttonsOn: Boolean, front: String?, overlayShowing: Boolean, reverse: Boolean, aside: Boolean): Boolean =
        setting && buttonsOn && isProjection(front) && !overlayShowing && !reverse && !aside

    /** Where a key that reached the key window goes. */
    enum class Route {
        /** Driftwood took it (CarButtonsRunner.onKey: the owner's map). */
        DRIFTWOOD,
        /** A media key nobody remapped: on to the media session (the projection app's CarPlay / Android Auto). */
        MEDIA,
        /** Back (the floating Back button's global action lands here): the window steps aside, Back goes to the app. */
        BACK,
        /** Anything else: not the app's to see while the window has the focus. */
        DROP,
    }

    const val KEYCODE_BACK = 4

    /** Pure: [taken] by Driftwood, else by its code. */
    fun route(taken: Boolean, code: Int): Route = when {
        taken -> Route.DRIFTWOOD
        code == KEYCODE_BACK -> Route.BACK
        code in CarKeys.MEDIA_KEYS -> Route.MEDIA
        else -> Route.DROP
    }

    /** How long the key window stays away for a Back (the app gets the focus back, then the Back). */
    const val ASIDE_MS = 800L
    /** The Back goes this long after the window went (the focus has moved back to the app). */
    const val BACK_AFTER_MS = 150L
}

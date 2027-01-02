package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * The floating swap button (BackButtonService): switches the screen between Nova and CoastPlay, a separate app.
 *
 * In Park both are ordinary apps: the button opens one or the other.
 *
 * While driving, the ICC's car service covers every app that is not on Fisker's list with its lock screen, so
 * an app can only be on screen in an overlay window. Nova already shows itself that way (DriveOverlay). For
 * CoastPlay the button asks CoastPlay to show its own overlay window and takes Nova's away; the way back asks
 * CoastPlay to hide its window and brings Nova's back. The floating buttons are accessibility overlays, so they
 * stay above CoastPlay's window.
 *
 * The hand-off is two explicit broadcasts to CoastPlay ([SHOW], [HIDE]) with the car's state as extras. [SHOW] is
 * ordered: CoastPlay sets the result code to Activity.RESULT_OK once its window is up, and only then does Nova take
 * its own window away; any other result keeps Nova on screen, and while driving SHOW is asked again for a while
 * ([declinedStep]): CoastPlay may not have a phone session yet. CoastPlay decides what it shows while driving;
 * CarPlay limits itself when told the car is moving ([EXTRA_PARKED]). A CoastPlay without a receiver for [SHOW]
 * only swaps in Park. To come back to Nova by itself, CoastPlay hides its window and calls Nova's update provider
 * ("show_nova", UpdateBridge.kt, which checks who calls); the CoastPlay versions already out send [SHOW_NOVA] instead.
 *
 * CoastPlay must declare its receiver for [SHOW] and [HIDE] in its manifest (exported): Nova looks for it there
 * ([canDrive]), and one manifest receiver gets the two in the order they were sent. Both are sent with
 * Intent.FLAG_RECEIVER_FOREGROUND. SHOW may come again while the window is up (a check that it still is): it must
 * not add a second window.
 */
object CoastPlaySwap {
    /** CoastPlay's release and debug builds; the first one installed is used. */
    val PACKAGES = listOf("com.coastplay", "com.coastplay.hudtest")

    const val SHOW = "com.coastplay.action.SHOW_DRIVE_OVERLAY"
    const val HIDE = "com.coastplay.action.HIDE_DRIVE_OVERLAY"
    const val EXTRA_PARKED = "parked"
    const val EXTRA_FROM = "from"
    /**
     * From CoastPlay to Nova: the owner chose Nova inside CoastPlay. A broadcast doesn't say who sent it: this goes once
     * the CoastPlay in the cars asks through the update provider's "show_nova" (UpdateBridge.kt).
     */
    const val SHOW_NOVA = "org.oceanlive.nova.action.SHOW_NOVA"

    /** Which app the owner last chose to have on screen. */
    enum class Front { NOVA, COASTPLAY, FISKER }

    fun enabled(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("coastSwap", true)
    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("coastSwap", on).apply()

    /** Whatever is installed under CoastPlay's name, whoever made it (the installer: one CoastPlay per car). */
    fun present(pm: PackageManager): String? = PACKAGES.firstOrNull { p ->
        runCatching { pm.getPackageInfo(p, 0) }.isSuccess
    }

    /** The installed CoastPlay ([genuine]), or null: an app that only took its name never gets the screen while driving. */
    fun installed(pm: PackageManager): String? = PACKAGES.firstOrNull { genuine(pm, it) }

    /** Whether [pkg] is installed and signed by CoastPlay's maintainer (his test build by anyone, in a debug Driftwood). */
    fun genuine(pm: PackageManager, pkg: String): Boolean {
        // one that is turned off (CoastPlayOff) counts as not there: no key, no swap button, nothing that would open it
        val uid = runCatching { pm.getApplicationInfo(pkg, 0).takeIf { it.enabled }?.uid }.getOrNull() ?: return false
        return genuineOf(pkg, CarDataProvider.allowedUid(pm, uid), org.oceanlive.nova.BuildConfig.DEBUG)
    }

    /** Pure: see [genuine]. [maintainer]: signed with the maintainer's certificate. */
    fun genuineOf(pkg: String, maintainer: Boolean, debug: Boolean): Boolean =
        pkg in PACKAGES && (maintainer || (debug && pkg == "com.coastplay.hudtest"))

    /** Whether this CoastPlay can show its own window while driving (it has a receiver for [SHOW]). */
    fun canDrive(pm: PackageManager, pkg: String): Boolean =
        runCatching { pm.queryBroadcastReceivers(Intent(SHOW).setPackage(pkg), 0).isNotEmpty() }.getOrDefault(false)

    /** Pure: what a tap on the swap button opens, from what is on screen now. [inPanel]: CoastPlay stands in Home's panel. */
    fun target(front: Front, inPanel: Boolean = false): Front = if (front == Front.COASTPLAY && !inPanel) Front.NOVA else Front.COASTPLAY

    /**
     * What Android says is on the screen ([at]: when it was asked). [app]: the uppermost app; [coastWindow]: a big window of
     * CoastPlay's over the apps; [whole]: CoastPlay has the whole height, so it isn't the one in Home's panel.
     */
    data class Look(val app: String?, val coastWindow: Boolean, val whole: Boolean, val at: Long)

    /**
     * Pure: the app the driver sees, for the swap button: what is on the screen counts, however it got there, and not what
     * Driftwood last opened ([chosen]). That one counts only for a moment after a tap ([chosenAt]: the new screen is still on
     * its way), and while Android doesn't answer. [novaWindow], [coastShowing]: Driftwood's and CoastPlay's windows for driving.
     */
    fun shown(look: Look?, chosen: Front, chosenAt: Long, now: Long, novaWindow: Boolean, coastShowing: Boolean, own: String): Front = when {
        chosenAt != 0L && now - chosenAt < CHOICE_HOLDS_MS -> chosen
        coastShowing -> Front.COASTPLAY
        novaWindow -> Front.NOVA
        look == null || now - look.at > LOOK_COUNTS_MS -> chosen
        look.coastWindow || look.app in PACKAGES -> Front.COASTPLAY
        look.app == own -> Front.NOVA
        look.app == null -> chosen
        else -> Front.FISKER                                            // his screen or some other app: a tap opens CoastPlay
    }
    const val CHOICE_HOLDS_MS = 2_500L
    const val LOOK_COUNTS_MS = 3_000L

    /**
     * Pure: whether CoastPlay stands in Home's panel: Android's word on its height, else what Home thinks ([panel]). Never
     * with its window for driving up ([coastShowing]), which lies over Home and its panel.
     */
    fun inPanel(look: Look?, now: Long, panel: Boolean, coastShowing: Boolean = false): Boolean =
        panel && !coastShowing && !(look != null && now - look.at <= LOOK_COUNTS_MS && (look.coastWindow || look.app in PACKAGES && look.whole))

    /** Pure: whether Driftwood's screen, up at [homeAt], ends a CoastPlay pressed at [pressedAt]: only one that came up after it. */
    fun homeEndsCoast(homeAt: Long, pressedAt: Long): Boolean = homeAt >= pressedAt

    /** Pure: whether CoastPlay ([front], [height] high) stands alone in a window lower than the [screen], where Home belongs under it. */
    fun homeMissing(parked: Boolean, front: String?, height: Int?, screen: Int): Boolean =
        parked && front in PACKAGES && height != null && height < screen * 9 / 10

    /** Pure: whether a window coming to the front belongs to CoastPlay (its activities, not its small notices). */
    fun isCoastPlay(pkg: String?, className: String?): Boolean =
        pkg != null && pkg in PACKAGES && className?.contains("Activity") == true

    /**
     * Pure: whether Nova should put its Drive overlay up when the car's lock screen appears. Not while CoastPlay
     * (its own window) or Fisker's screen was chosen; Nova comes back when the owner asks for it.
     */
    fun novaOverlayOnLock(front: Front, coastCanDrive: Boolean): Boolean =
        front == Front.NOVA || (front == Front.COASTPLAY && !coastCanDrive)

    /**
     * Pure: whether Nova may bring itself to the front on its own (after an update, or as the car parks) given the
     * app last seen in front. Not over CoastPlay: Nova's activity would take the input focus under CoastPlay's window.
     */
    fun novaMayTakeFront(lastFront: String?): Boolean = lastFront == null || lastFront !in PACKAGES

    /** Pure: whether a window coming to the front in Park is some other app, which ends the CoastPlay choice. */
    fun otherApp(pkg: String?, nova: String, fisker: String): Boolean =
        pkg != null && pkg != nova && pkg != fisker && pkg !in PACKAGES

    /**
     * Pure: whether [pkg] coming to the front ends the CoastPlay choice, being some [otherApp]: in Park, and while
     * driving when CoastPlay's window is only asked for ([asking]: declined and asked again, up to [DECLINED_RETRY_MS]).
     * Nothing of CoastPlay is on screen then: a choice that stayed would put Nova's window back over an app the car
     * allows (AutoKit) every few seconds.
     */
    fun otherAppEnds(pkg: String?, nova: String, fisker: String, parked: Boolean, asking: Boolean): Boolean =
        (parked || asking) && otherApp(pkg, nova, fisker)

    /**
     * Pure: a screen of Android's Settings, whose classes aren't all named "...Activity" (Settings, SubSettings): the car
     * allows it while driving, so it is another app in front like any [otherApp]. Not its dialogs ([settingsDialog]) or notices.
     */
    fun settingsScreen(pkg: String?, className: String?): Boolean =
        pkg == SETTINGS && className?.startsWith("$SETTINGS.") == true && !settingsDialog(pkg, className)

    /** Pure: a question of Android's Settings (the code while a phone pairs): it must be seen, but the owner is still where he was. */
    fun settingsDialog(pkg: String?, className: String?): Boolean = pkg == SETTINGS && className?.contains("Dialog") == true
    private const val SETTINGS = "com.android.settings"

    /**
     * Pure: whether the CoastPlay choice stays when Nova's own screen comes up without anyone asking (the car's lock went
     * as it parked, Fisker's app sent "home" while driving): CoastPlay's window is up or asked for ([wanted], [pending]),
     * stepped aside for the camera ([afterReverse]), or the car isn't in Park. Else the owner is on Nova now.
     */
    fun choiceStays(wanted: Boolean, pending: Boolean, afterReverse: Boolean, parked: Boolean): Boolean =
        wanted || pending || afterReverse || !parked

    /**
     * Pure: with the gear unread [choiceStays] can't tell the car leaving Park (it sends "home" then, and its lock follows)
     * from the owner going back to Nova. So where the Stock look's own key opened CoastPlay as an app with an unread gear
     * ([unreadApp]), it is looked at once more a moment later ([HOME_SETTLE_MS]): apps still show (no [windowsOnly]) and no
     * window of CoastPlay's is up, asked for or due. Then the owner is on Nova (Back, or CoastPlay closed), and the choice ends.
     */
    fun backOnNova(unreadApp: Boolean, windowsOnly: Boolean, wanted: Boolean, pending: Boolean, afterReverse: Boolean): Boolean =
        unreadApp && !windowsOnly && !wanted && !pending && !afterReverse
    const val HOME_SETTLE_MS = 1_500L

    /**
     * Pure: whether Nova can take the screen for a request nobody tapped in Nova (a destination CoastPlay handed over): as
     * an app, or in its window ([overlayOn]: "Use Driftwood while driving"; not in a safe start). When only a window can
     * show ([windowsOnly]) and Nova's can't, CoastPlay's stays: taking it away would leave just the car's lock.
     */
    fun novaCanShow(windowsOnly: Boolean, overlayOn: Boolean, safeStart: Boolean): Boolean =
        !windowsOnly || (overlayOn && !safeStart)

    /** How Nova opens an app the owner picked inside Nova (Apps, dock, voice, Store, any launcher path). */
    enum class Route {
        /** Not CoastPlay, or nothing better to do: an ordinary startActivity, as before. */
        PLAIN,
        /** CoastPlay chosen the swap button's way (BackButtonService): an app in Park, its drive window while driving. */
        SWAP,
        /** An ordinary startActivity, and the notice that this CoastPlay needs an update to stay up while driving. */
        PLAIN_UPDATE,
    }

    /**
     * Pure: how to open [pkg] from inside Nova. CoastPlay that can show its drive window goes the swap button's way
     * in any gear (the service keeps the watchdog and the fallback to Nova); in Reverse nothing changes (the camera
     * shows, and CoastPlay opens as before). An older CoastPlay opens as before, with the update notice while driving.
     */
    fun route(pkg: String, serviceRunning: Boolean, canDrive: Boolean, parked: Boolean, reverse: Boolean): Route = when {
        pkg !in PACKAGES || reverse -> Route.PLAIN
        canDrive && serviceRunning -> Route.SWAP
        !canDrive && !parked -> Route.PLAIN_UPDATE
        else -> Route.PLAIN
    }

    /**
     * Pure: the car's driving lock just came to the front ([newLock]: not a repeat while it stays) over CoastPlay,
     * the last real app in front ([lastFrontPkg]), and CoastPlay was not chosen yet: switch to CoastPlay's drive
     * window, as if the swap button chose it. Never in Reverse (the camera shows).
     */
    fun shouldDriveWindow(newLock: Boolean, lastFrontPkg: String?, canDrive: Boolean, reverse: Boolean): Boolean =
        newLock && lastFrontPkg != null && lastFrontPkg in PACKAGES && canDrive && !reverse

    /**
     * Pure: whether only a window can show now, no app: a gear other than P is read, the car moves, or its driving lock
     * is up ([lockUp]). At once, without the hold of DriveConfirm: just out of Park, CoastPlay must get its window. An
     * unknown gear alone (this ICC often can't read P) is not driving: apps open as in Park then.
     */
    fun onlyWindowsShow(gear: org.oceanlive.nova.link.Gear?, speedCentiKmh: Int?, lockUp: Boolean): Boolean =
        gear != org.oceanlive.nova.link.Gear.P && (lockUp || org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh))

    /** What Nova does when the car's driving lock comes up over CoastPlay (see [lockStep]). */
    enum class LockStep {
        /** Not a new lock over CoastPlay: nothing. */
        NONE,
        /** Still reads Park: the gear lags the lock, so look again in a moment (never a window over the camera). */
        WAIT,
        /** A drive gear: CoastPlay's drive window, as if the swap button chose it. */
        DRIVE_WINDOW,
        /** Reverse: the camera shows; CoastPlay's drive window once out of Reverse. */
        AFTER_REVERSE,
        /** A CoastPlay too old for a drive window: the update notice. */
        UPDATE_NOTICE,
    }

    /**
     * Pure: the lock just came up ([newLock]) over [lastFrontPkg]. The gear reading lags the lock, so a gear that
     * still reads Park ([parked]) decides nothing yet: [LockStep.WAIT], and the caller asks again with the settled
     * gear (where Park again means nothing to do).
     */
    fun lockStep(newLock: Boolean, lastFrontPkg: String?, canDrive: Boolean, parked: Boolean, reverse: Boolean): LockStep = when {
        !newLock || lastFrontPkg == null || lastFrontPkg !in PACKAGES -> LockStep.NONE
        !canDrive -> LockStep.UPDATE_NOTICE
        reverse -> LockStep.AFTER_REVERSE
        parked -> LockStep.WAIT
        else -> LockStep.DRIVE_WINDOW
    }

    /**
     * Pure: in Reverse CoastPlay's drive window ([showing], or asked for: [pending]) goes, so the camera shows. Also once
     * per Reverse ([hidden]: HIDE went in this one) when Nova knows of none: after a crash of Nova the old one may still be up.
     */
    fun coastAsideInReverse(reverse: Boolean, coastChosen: Boolean, showing: Boolean, pending: Boolean, hidden: Boolean): Boolean =
        reverse && coastChosen && (showing || pending || !hidden)

    /**
     * Pure: whether CoastPlay comes back after a Reverse its HIDE went in. Not when nothing of it was up or asked for
     * ([wanted]) and another app is what is in front ([otherInFront]): it would open over that app.
     */
    fun coastReturns(wanted: Boolean, otherInFront: Boolean): Boolean = wanted || !otherInFront

    /**
     * Pure: whether CoastPlay is at home in Driftwood's own screen: its window there stands ([held]) or was only covered ([covered]),
     * the car's lock is gone and one of the two is in front. Opened as an app or a window of its own it flashed up full screen as the
     * car went from Reverse into Park, and came back small (the owner, 2027-01-01).
     */
    fun panelKeeps(held: Boolean, covered: Boolean, lockUp: Boolean, ownInFront: Boolean): Boolean = (held || covered) && !lockUp && ownInFront

    /** Pure: out of Reverse while driving, CoastPlay's drive window comes back if it stepped aside for the camera. */
    fun coastBackAfterReverse(reverse: Boolean, afterReverse: Boolean, parked: Boolean, fiskerChosen: Boolean): Boolean =
        !reverse && afterReverse && !parked && !fiskerChosen

    /**
     * Pure: out of Reverse straight into Park with CoastPlay chosen: its drive window went for the camera and doesn't
     * come back in Park, so CoastPlay opens as an app, as it does when the car parks from Drive.
     */
    fun coastAppAfterReverse(reverse: Boolean, afterReverse: Boolean, parked: Boolean, coastChosen: Boolean, fiskerChosen: Boolean): Boolean =
        !reverse && afterReverse && parked && coastChosen && !fiskerChosen

    /** How often SHOW repeats while CoastPlay's window is up, counted from its answer. */
    const val HEARTBEAT_MS = 3_000L
    /** How long CoastPlay has to answer a SHOW. */
    const val SHOW_TIMEOUT_MS = 4_000L

    /**
     * Pure: the SHOW watchdog (BackButtonService's 500 ms watch). CoastPlay is chosen and the car is KNOWN to drive,
     * not in Reverse, nothing asked yet: SHOW again when no window is confirmed, or when the heartbeat chain broke (no
     * SHOW for longer than a heartbeat plus an answer). This is what brings SHOW back by itself after Driftwood
     * restarts (a self-update, an ANR kill) or a main-thread stall, without waiting for a new driving lock.
     */
    fun showDue(coastChosen: Boolean, drivingKnown: Boolean, reverse: Boolean, pending: Boolean, afterReverse: Boolean,
                showing: Boolean, sinceLastShowMs: Long): Boolean =
        coastChosen && drivingKnown && !reverse && !pending && !afterReverse &&
            sinceLastShowMs >= (if (showing) HEARTBEAT_MS + SHOW_TIMEOUT_MS + 1_000L else SHOW_TIMEOUT_MS + 1_000L)

    /**
     * How long a drive window CoastPlay declined stays chosen. CoastPlay answers SHOW with something other than
     * RESULT_OK when it has nothing to show yet (the phone's CarPlay or Android Auto session is still coming up, often
     * right after the car leaves Park): the choice is kept and SHOW asked again every [HEARTBEAT_MS] until it answers
     * OK, with Nova's window on screen meanwhile.
     */
    const val DECLINED_RETRY_MS = 120_000L

    /** What Nova does next after CoastPlay declined its drive window (see [declinedStep]). */
    enum class Declined {
        /** Still driving, within [DECLINED_RETRY_MS]: Nova's window stays, SHOW again in [HEARTBEAT_MS]. */
        ASK_AGAIN,
        /** Back in Park: CoastPlay opens as an app, as chosen. */
        PARK,
        /** Reverse: the camera shows. The choice stays, and SHOW goes again once out of Reverse. */
        AFTER_REVERSE,
        /** CoastPlay's own app is in front where apps can show (Park with an unread gear): the choice stays, the next lock asks. */
        IS_APP,
        /** Too long: the choice ends, as before. */
        GIVE_UP,
    }

    /** CoastPlay's drive window by what CoastPlay last answered. Pure: up or declined, never both, so a decline always gets its retry. */
    class DriveWindow(private val onShowing: (Boolean) -> Unit = {}) {
        /** CoastPlay answered OK: its window is up. */
        var showing = false
            set(v) { field = v; if (v) declinedAt = null; onShowing(v) }
        private var declinedAt: Long? = null
        /** The last answer was a decline that still waits for an OK. */
        val declined: Boolean get() = declinedAt != null
        /** Up, or declined and asked for again: back in Park CoastPlay opens as an app (else it is one already). */
        val wanted: Boolean get() = showing || declined

        /** An answer to SHOW at [now]. Declined with the window up (the phone session ended): it isn't up any more. */
        fun answered(ok: Boolean, now: Long) {
            showing = ok
            if (!ok && declinedAt == null) declinedAt = now
        }

        /** How long ago the first decline since the last OK (or the last choice) was. */
        fun declinedForMs(now: Long): Long = declinedAt?.let { now - it } ?: 0L

        /** The choice ended or is a new one: no retry is due. */
        fun settled() { declinedAt = null }
    }

    /**
     * Pure: CoastPlay's own app is in front with no lock over it ([lockUp]: none since that app came up). Apps show then,
     * whatever the gear reads: P can come up to 10 s after the lock went. A real drive brings the lock, which asks again.
     */
    fun openAsApp(lastFrontPkg: String?, lockUp: Boolean, covered: Boolean = false): Boolean = !covered && !lockUp && lastFrontPkg in PACKAGES

    /** Pure: CoastPlay first declined [declinedForMs] ago. [asApp]: its own app is in front, with nothing over it ([openAsApp]). */
    fun declinedStep(parked: Boolean, reverse: Boolean, declinedForMs: Long, asApp: Boolean = false): Declined = when {
        parked -> Declined.PARK
        reverse -> Declined.AFTER_REVERSE
        asApp -> Declined.IS_APP
        declinedForMs >= DECLINED_RETRY_MS -> Declined.GIVE_UP
        else -> Declined.ASK_AGAIN
    }

    /**
     * Pure: whether Nova's window covers the screen while CoastPlay's is asked for. Only where no app can show
     * ([windowsOnly]: in Park with an unread gear it would lie over CoastPlay's own app), and not over CoastPlay's own app
     * ([asApp], see [openAsApp]). Not over Fisker's own screen, which CoastPlay was chosen from and which is allowed while
     * driving, as long as it is what is in front ([fiskerInFront], not the car's lock: [lockUp]).
     */
    fun coverWhileAsking(windowsOnly: Boolean, fromFisker: Boolean, fiskerInFront: Boolean, lockUp: Boolean, asApp: Boolean = false): Boolean =
        windowsOnly && !asApp && (!(fromFisker && fiskerInFront) || lockUp)

    /** How long after the driving lock came up a gear that reads P may still be the old reading (see [parkHeld]). */
    const val LOCK_SETTLE_MS = 1_500L

    /** Pure: whether the floating Nova ([overlay]: it is up) has to go for a CoastPlay that is [chosen], in Park, once that is in front. */
    fun stepsAside(overlay: Boolean, chosen: Boolean, parked: Boolean): Boolean = overlay && chosen && parked

    /**
     * Pure: whether P means back in Park for CoastPlay's drive window. The gear reading lags the lock ([lockStep]), so P
     * just after the lock came up ([lockUp], [sinceLockMs]) is the car leaving Park, not back in it. With CoastPlay's
     * window up ([showing]) any P counts at once: the car may be backing out, and the window must not stay over the camera.
     */
    fun parkHeld(parked: Boolean, showing: Boolean, lockUp: Boolean, sinceLockMs: Long): Boolean =
        parked && (showing || !lockUp || sinceLockMs >= LOCK_SETTLE_MS)

    /**
     * Pure: after Driftwood restarted with CoastPlay chosen, what to do once the gear is read. Driving known: SHOW.
     * HIDE only on a Park that has held for [PARK_HOLD_MS] (a gear read just after a restart can be a stale P while
     * the car drives: HIDE then took CoastPlay's drive window away). Anything else: look again.
     */
    enum class Restore { SHOW, HIDE, WAIT }
    const val PARK_HOLD_MS = 5_000L
    fun restoreStep(vehicleKnown: Boolean, drivingKnown: Boolean, parked: Boolean, parkedForMs: Long): Restore = when {
        !vehicleKnown -> Restore.WAIT
        drivingKnown -> Restore.SHOW
        parked && parkedForMs >= PARK_HOLD_MS -> Restore.HIDE
        else -> Restore.WAIT
    }

    /** Pure: the lock covered CoastPlay that is too old for a drive window: the update notice (see [noticeDue]). */
    fun needsUpdateNotice(newLock: Boolean, lastFrontPkg: String?, canDrive: Boolean): Boolean =
        newLock && lastFrontPkg != null && lastFrontPkg in PACKAGES && !canDrive

    /** Pure: the update notice shows once per lock event ([lockSeq]) and never twice within [NOTICE_GAP_MS]. */
    fun noticeDue(lockSeq: Int, shownSeq: Int, nowMs: Long, shownAtMs: Long?): Boolean =
        lockSeq != shownSeq && (shownAtMs == null || nowMs - shownAtMs >= NOTICE_GAP_MS)

    const val NOTICE_GAP_MS = 30_000L
    /** A CoastPlay without a drive window may have no Update button of its own; Driftwood's updates any (Updater.installCoastPlayNow). */
    const val UPDATE_NOTICE = "Update CoastPlay to use it while driving (Settings, Update CoastPlay now)"

    /**
     * Opens [pkg] from inside Nova: CoastPlay goes [route]'s way, so it comes up like Nova does while driving.
     * Returns false when [pkg] is not CoastPlay, and the caller opens it as before. [unreadAsPark]: the Stock look's own
     * CoastPlay keys, see [whyNotUp].
     */
    fun openFromNova(context: Context, pkg: String, unreadAsPark: Boolean = false): Boolean {
        val pm = context.packageManager
        if (pkg !in PACKAGES || !genuine(pm, pkg)) return false
        // nothing of Driftwood's brings it up over the car's own camera; answered, so that nobody starts it another way
        fun camera() = org.oceanlive.nova.ui.OreoPanel.carShowsCamera() || org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)     // (the view isn't always read)
        if (camera()) return true
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val r = route(pkg, BackButtonService.isRunning(), canDrive(pm, pkg),
            org.oceanlive.nova.car.Driving.parked(v), org.oceanlive.nova.car.Driving.reversing(v))
        if (r == Route.SWAP && BackButtonService.openCoastPlay(pkg, unreadAsPark)) return true
        // on the main screen (display 0), named: this also runs from the climate display strip's page 2
        val launch = pm.getLaunchIntentForPackage(pkg)
        if (camera()) return true          // (looking it up takes a moment)
        launch?.let { org.oceanlive.nova.ui.startOnMainDisplay(context, it) }
        if (r == Route.PLAIN_UPDATE && !BackButtonService.coastUpdateNotice()) {
            org.oceanlive.nova.message.Messages.show(context, UPDATE_NOTICE, org.oceanlive.nova.message.MessageIcon.DOWNLOAD)
        }
        return true
    }

    /** How long after a tap on the Stock menu's CoastPlay key the reason may come, at the earliest. */
    const val KEY_CHECK_MS = 2_500L
    /** The same with the floating Nova over everything: it only goes with CoastPlay's first window, and starting an app takes a while on this screen. */
    const val KEY_CHECK_FLOATING_MS = 7_000L
    /** How long after the tap the key says nothing more. */
    const val KEY_DONE_MS = 14_000L
    const val KEY_OPENING = "Opening CoastPlay"

    /**
     * The car and CoastPlay a moment after that tap. [windowsOnly]: see [onlyWindowsShow]; [showing]: CoastPlay's window is
     * up; [canDrive]: it has one; [noPhone]: it answered that it has nothing to show yet; [pending]: it was asked for its
     * window and still has time to answer ([SHOW_TIMEOUT_MS]); [floating]: Nova's own window is up.
     */
    data class KeyState(val gearRead: Boolean, val reverse: Boolean, val windowsOnly: Boolean, val showing: Boolean, val canDrive: Boolean, val noPhone: Boolean,
                        val pending: Boolean = false, val floating: Boolean = false)

    /**
     * Pure: what the key says [ms] after the tap; null: nothing, now or later. [came]: a screen of CoastPlay's has been in
     * front since the tap, whatever is there now (the driver may be back already). [here]: Nova is what the driver sees; if
     * not, CoastPlay is on its way. A reason only comes once it is one: not before CoastPlay had its time to come or to answer.
     */
    fun keySays(s: KeyState, here: Boolean, came: Boolean, ms: Long): String? = when {
        came || s.showing || ms >= KEY_DONE_MS -> null
        !here || s.pending || ms < (if (s.floating && !s.windowsOnly) KEY_CHECK_FLOATING_MS else KEY_CHECK_MS) -> KEY_OPENING
        else -> whyNotUp(s)
    }

    /**
     * Pure: why CoastPlay isn't on screen some time after its key was tapped ([keySays]), and what to do, in one line.
     *
     * With a gear that isn't read (the vehicle-data bridge is down, as after each restart of some cars) the key opens the
     * app as in Park, unless the car moves or its driving lock is up. That is safe: while the car drives its own lock lies
     * over every app, this one too, and CoastPlay then gets its window the usual way ([lockStep]); Driftwood opens it from
     * its page of apps in just the same way. Asking for the window instead, as before, showed nothing at all in Park.
     */
    fun whyNotUp(s: KeyState): String = when {
        s.reverse -> "The camera shows in Reverse. Tap CoastPlay again after it"
        s.windowsOnly && !s.canDrive -> "This CoastPlay opens in Park only. Update it in Settings, Connectivity"
        s.windowsOnly && !s.gearRead && s.noPhone -> "CoastPlay declined the window and the gear isn't known. Check the vehicle-data bridge in Park"
        s.windowsOnly && !s.gearRead -> "CoastPlay didn't answer, and the gear isn't known. Start the vehicle-data bridge, then tap again in Park"
        s.windowsOnly && s.noPhone -> "CoastPlay didn't show its driving window. Tap CoastPlay to retry"
        s.windowsOnly -> "CoastPlay didn't answer. Tap again or check the connection in Park"
        !s.gearRead -> "CoastPlay didn't open, and the gear isn't known. Start the vehicle-data bridge, then tap again in Park"
        else -> "CoastPlay didn't open. Tap again, or update it in Settings, Connectivity"
    }

    /** The broadcast asking CoastPlay to show ([show]) or hide its drive window. */
    fun intent(pkg: String, show: Boolean, parked: Boolean, from: String): Intent =
        Intent(if (show) SHOW else HIDE).setPackage(pkg)
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)   // same queue for SHOW and HIDE
            .putExtra(EXTRA_PARKED, parked)
            .putExtra(EXTRA_FROM, from)
}

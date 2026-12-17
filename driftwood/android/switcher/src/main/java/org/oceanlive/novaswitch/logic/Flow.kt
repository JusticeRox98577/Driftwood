package org.oceanlive.novaswitch.logic

/**
 * Where the switch is. Saved after every change, so the switch picks up where it was after being killed, a reboot,
 * or the person wandering off. The order is fixed: nothing is removed until the public APK is checked and kept here.
 */
enum class Step {
    /** Nothing handed over yet. */
    NEW,
    /** The public APK is checked and kept here (and the settings, if any). Test Nova is still installed. */
    READY,
    /** Android's "uninstall Nova?" screen was opened. Stays until Nova is gone or the person cancelled it. */
    REMOVING_TEST,
    /** Test Nova is gone; public Nova isn't installed yet. The dangerous gap: the boot receiver brings the screen back. */
    TEST_REMOVED,
    /** Android's install screen for public Nova was opened. */
    INSTALLING,
    /** Public Nova is installed and signed by Ocean Live. Its settings wait here until it asks once. */
    INSTALLED,
    /** Public Nova took its settings. */
    HANDED_OVER,
    /** The person tapped Finish: data wiped, the switch asked Android to remove itself. */
    DONE,
}

/** What is on the car right now. */
data class Facts(
    val novaPresent: Boolean,
    /** Installed Nova is signed with Ocean Live's release key. */
    val novaPublic: Boolean,
    /** Installed Nova is part of the system image (a Nova OS car): never removed from here. */
    val novaSystem: Boolean,
    /** Android lets this app install apps (the "install unknown apps" switch for it). */
    val canInstall: Boolean,
    /** Installed Nova is the test build this switch may remove: signed with a pinned test certificate. */
    val novaTest: Boolean,
)

/** The one thing the screen offers next. */
enum class Action {
    /** Nothing was handed over: open Nova (test build) and start the move from there. */
    WAIT_FOR_NOVA,
    /** Allow this app to install apps first: done while Nova (and its floating Back button) is still there. */
    ALLOW_INSTALLS,
    /** The install permission is off although test Nova is already gone: the setting, and the switch comes back by itself. */
    ALLOW_INSTALLS_IN_GAP,
    REMOVE_TEST,
    INSTALL_PUBLIC,
    OPEN_NOVA,
    FINISH,
    /** Nova is part of the system image: removing it would only roll it back. Refused. */
    BLOCKED_SYSTEM,
    /** Some other Nova (neither the pinned test one nor Ocean Live's) is installed. Refused, never removed. */
    BLOCKED_OTHER,
}

object Flow {
    /** Nova may hand over (or re-hand over) the APK and settings only before anything was removed. */
    fun acceptsHandover(s: Step) = s == Step.NEW || s == Step.READY

    fun onHandedOver(s: Step): Step = if (acceptsHandover(s)) Step.READY else s
    fun onRemoveRequested(s: Step): Step = if (s == Step.READY) Step.REMOVING_TEST else s
    /** Android's uninstall screen answered and test Nova is still there: the person cancelled. */
    fun onRemoveCancelled(s: Step): Step = if (s == Step.REMOVING_TEST) Step.READY else s
    fun onInstallStarted(s: Step): Step = if (s == Step.TEST_REMOVED || s == Step.INSTALLING) Step.INSTALLING else s
    fun onInstallFailed(s: Step): Step = if (s == Step.INSTALLING) Step.TEST_REMOVED else s
    /** Public Nova took its settings (once). */
    fun onServed(s: Step): Step = if (s == Step.INSTALLED) Step.HANDED_OVER else s
    fun onFinish(@Suppress("UNUSED_PARAMETER") s: Step): Step = Step.DONE

    /** Settings are served only while public Nova is installed and hasn't taken them yet. */
    fun canServe(s: Step) = s == Step.INSTALLED

    /** Brings the saved step in line with what is installed now (after a restart, or coming back from Android's screens). */
    fun reconcile(s: Step, f: Facts): Step = when (s) {
        Step.NEW, Step.DONE -> s
        Step.READY, Step.REMOVING_TEST -> when {
            !f.novaPresent -> Step.TEST_REMOVED
            f.novaPublic -> Step.INSTALLED            // someone already put the public one in
            else -> s                                   // still the test one: a cancel comes back only by onRemoveCancelled
        }
        Step.TEST_REMOVED, Step.INSTALLING -> if (f.novaPresent && f.novaPublic) Step.INSTALLED else s
        Step.INSTALLED, Step.HANDED_OVER -> if (!f.novaPresent) Step.TEST_REMOVED else s
    }

    fun next(s: Step, f: Facts): Action = when (s) {
        Step.NEW -> Action.WAIT_FOR_NOVA
        Step.READY, Step.REMOVING_TEST -> when {
            f.novaSystem -> Action.BLOCKED_SYSTEM
            f.novaPresent && !f.novaTest -> Action.BLOCKED_OTHER
            !f.canInstall -> Action.ALLOW_INSTALLS
            else -> Action.REMOVE_TEST
        }
        Step.TEST_REMOVED, Step.INSTALLING -> when {
            f.novaPresent && !f.novaPublic -> Action.BLOCKED_OTHER
            !f.canInstall -> Action.ALLOW_INSTALLS_IN_GAP
            else -> Action.INSTALL_PUBLIC
        }
        Step.INSTALLED -> Action.OPEN_NOVA
        Step.HANDED_OVER, Step.DONE -> Action.FINISH
    }

    /** The gap: test Nova is gone, public Nova isn't in yet. The car has no Nova at all. */
    fun inGap(s: Step) = s == Step.TEST_REMOVED || s == Step.INSTALLING

    /**
     * At a car start: reopen in the gap (the screen), and also once public Nova is installed but hasn't started yet
     * (it is still in Android's stopped state then: its own start-up never runs until someone opens it).
     */
    fun reopenAtBoot(s: Step) = inGap(s) || s == Step.INSTALLED

    /**
     * Whether Nova Switch's HOME entry is on: from the hand-over until public Nova is in, so that whatever asks
     * Android for the home screen gets this screen while there is no Nova. Off again once public Nova is installed.
     */
    fun homeOn(s: Step, f: Facts): Boolean {
        if (!(s == Step.READY || s == Step.REMOVING_TEST || inGap(s))) return false
        val a = next(s, f)
        return a != Action.BLOCKED_SYSTEM && a != Action.BLOCKED_OTHER
    }

    /**
     * Whether the gap watch (GapService) runs: from the moment Android's uninstall screen is opened (so a removal
     * done on Settings' app page, with no answer to this app, still brings the screen back) until public Nova is in.
     */
    fun watch(s: Step) = s == Step.REMOVING_TEST || inGap(s)

    fun parse(name: String?): Step = Step.values().firstOrNull { it.name == name } ?: Step.NEW
}

package org.oceanlive.nova.icc

/**
 * Which bar the climate display (display 1, 1280 x 400) shows: Driftwood's own three-page strip (icc/ClimateOverlay.kt,
 * icc/ClimatePages.kt) or Fisker's own climate strip underneath it (Driftwood then takes its overlay away). The owner
 * picks it on quick settings' "Climate bar" tile (ui/QuickSettings.kt); it is kept in the "nova" prefs as
 * [PREF] ("DRIFTWOOD" or "FISKER"; "NOVA", the name before the rename, reads as DRIFTWOOD).
 *
 * Rules ([decide], pure):
 *  - "Driftwood climate strip" off (Settings, Driftwood while driving): Driftwood draws nothing ([Shown.OFF]), whatever
 *    the choice; the tile only points to that setting.
 *  - Fisker's bar only while Fisker's launcher is installed and shown for this profile ([FiskerLauncher.State.INSTALLED]).
 *    Hidden, uninstalled for the profile, not found or not yet read: Driftwood's bar stays up, so the display is never
 *    left empty, and the Fisker choice is shown disabled with [FISKER_UNAVAILABLE].
 *  - Safe start (CrashGuard.kt): the bar stays as it is (the owner's choice, by the rules above; the strip keeps running
 *    in a safe start as before), and the tile can't change it until Driftwood is resumed.
 */
object ClimateBar {
    /** The key, the same one the old swap button used (and the one Driftwood's settings handover allows). */
    const val PREF = "climateStripMode"

    /** What the owner chose. */
    enum class Choice(val label: String) { DRIFTWOOD("Driftwood"), FISKER("Fisker's") }

    /** What the display shows: Driftwood's bar, Fisker's, or (strip off in Settings) whatever is there without Driftwood. */
    enum class Shown { DRIFTWOOD, FISKER, OFF }

    const val FISKER_UNAVAILABLE = "Fisker's climate bar isn't available (Fisker's launcher is hidden)"
    const val SAFE_START_NOTE = "The climate bar stays as it is until Driftwood resumes after its safe start"
    /** Settings' group that holds the "Driftwood climate strip" switch. */
    const val SETTINGS_GROUP = "Driftwood while driving"

    /** Pure: the stored value as a [Choice]; anything unknown or missing is Driftwood's bar. */
    fun parse(stored: String?): Choice = if (stored?.trim()?.uppercase() == "FISKER") Choice.FISKER else Choice.DRIFTWOOD

    /** Pure: the stored value as a [Choice], or null when the owner never chose (nothing saved). */
    fun parseSaved(stored: String?): Choice? = stored?.let { parse(it) }

    /**
     * Pure: the bar to use for the owner's [saved] choice (null: never chose). An explicit choice always wins. With no
     * choice, Driftwood's bar is the default, except while Fisker's launcher is installed and shown and the vehicle-data
     * bridge isn't known to answer ([bridgeUp] not true): Driftwood's strip couldn't read or set the climate there
     * (every control needs the bridge), so Fisker's working bar is left in place.
     */
    fun effective(saved: Choice?, launcher: FiskerLauncher.State?, bridgeUp: Boolean?): Choice =
        saved ?: if (launcher == FiskerLauncher.State.INSTALLED && bridgeUp != true) Choice.FISKER else Choice.DRIFTWOOD

    /**
     * Pure: whether a tap at Fisker's button places (icc/ClimateStrip.kt) meets Fisker's strip and is the way to go. Never
     * while Driftwood's window is really up ([driftwoodUp]: on it the same spot is another control), whatever [decide]
     * says by now. Else with Fisker's bar [shown], or without the bridge: nothing else can press the buttons then.
     */
    fun tapFiskers(driftwoodUp: Boolean, shown: Shown, bridgeUp: Boolean?): Boolean =
        !driftwoodUp && (shown == Shown.FISKER || bridgeUp != true)

    /** Pure: whether Fisker's own bar is there to show: its launcher installed and visible for this profile. */
    fun fiskerAvailable(launcher: FiskerLauncher.State?): Boolean = launcher == FiskerLauncher.State.INSTALLED

    /**
     * The decision. [shown]: what the display shows now. [choice]: the owner's (kept even while it can't apply).
     * [fiskerSelectable]: the Fisker choice can be picked. [canChange]: the tile may change it now. [note]: the short
     * line under a disabled Fisker choice (null when there's nothing to say).
     */
    data class Decision(
        val shown: Shown,
        val choice: Choice,
        val fiskerSelectable: Boolean,
        val canChange: Boolean,
        val note: String?,
        val safeStart: Boolean = false,
    )

    /**
     * Pure: what the climate display shows for the owner's [choice], Fisker's [launcher] state (null: not read yet),
     * the "Driftwood climate strip" setting [stripOn] and [safeStart].
     */
    fun decide(choice: Choice, launcher: FiskerLauncher.State?, stripOn: Boolean, safeStart: Boolean): Decision {
        val fisker = fiskerAvailable(launcher)
        val shown = when {
            !stripOn -> Shown.OFF
            choice == Choice.FISKER && fisker -> Shown.FISKER
            else -> Shown.DRIFTWOOD
        }
        val note = if (!fisker && launcher != null) FISKER_UNAVAILABLE else null
        return Decision(shown, choice, fiskerSelectable = fisker && stripOn && !safeStart,
            canChange = stripOn && !safeStart, note = note, safeStart = safeStart)
    }

    /** What a tap on the tile does. */
    enum class Tap { SWAP, OPEN_SETTINGS, SHOW_CHOICES, PAUSED }

    /** Pure: the tap's action for [d]: swap when both bars can be shown; otherwise say why. */
    fun tap(d: Decision): Tap = when {
        d.shown == Shown.OFF -> Tap.OPEN_SETTINGS
        d.safeStart -> Tap.PAUSED
        !d.fiskerSelectable -> Tap.SHOW_CHOICES      // Fisker's bar unavailable: the two choices, Fisker's disabled with its note
        else -> Tap.SWAP
    }

    /**
     * Pure: why a tap on Fisker's bar ([fisker]) or Driftwood's, in Settings on Stock, can't be followed; null: it can. As the
     * tile: not in a safe start, and Fisker's never while its launcher isn't there to show it (the display would be empty).
     */
    fun refused(fisker: Boolean, launcher: FiskerLauncher.State?, safeStart: Boolean): String? = when {
        safeStart -> SAFE_START_NOTE
        fisker && !fiskerAvailable(launcher) -> FISKER_UNAVAILABLE
        else -> null
    }

    /** Pure: the other bar (the swap). */
    fun swapped(d: Decision): Choice = if (d.shown == Shown.FISKER) Choice.DRIFTWOOD else Choice.FISKER

    /** Pure: the tile's second line. */
    fun tileState(d: Decision): String = when {
        d.shown == Shown.OFF -> "Driftwood's strip is off"
        d.shown == Shown.FISKER -> "Fisker's"
        d.choice == Choice.FISKER || d.note != null -> "Driftwood (Fisker's unavailable)"
        else -> "Driftwood"
    }
}

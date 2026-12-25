package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * Settings, Fisker's launcher (the ICC): take Fisker's own home app off the screen, or bring it back.
 *
 * A newer bridge (icc/VhalBridge.kt) takes "SH <command>" and runs it as the system user, answering "OK exit=<n>"
 * and then the command's output lines (an older bridge: "ERR unknown sub SH"). Driftwood only ever sends the two
 * fixed lines of [Command], word for word: nothing is built from input, there is no other way to send "SH", and
 * FiskerLauncherTest checks that no other SH line can be produced anywhere in the app.
 *  - [Command.REMOVE]: "pm hide": hides the app for this profile (Android no longer lists or starts it). Nothing on
 *    the system partition changes and the app's data stays, so it is reversible.
 *  - [Command.BRING_BACK]: "pm unhide": shows that same app again.
 * Checked on the car: run through the bridge (system uid, not shell), an uninstall for the user answers "OK exit=0"
 * and then a NullPointerException (Android 8.1's (API 27) PackageInstallerService gets no caller package for a non-shell uid)
 * and changes nothing, while "pm hide" works. So "OK exit=0" alone never counts: only pm's own "new hidden state"
 * line does ([succeeded]), and an exception, "Error" or "Failure" line is shown as a failure.
 * Rules: never on the main thread, only in Park (the head unit's own gear; unknown is not Park), always after a
 * confirmation, and Remove only while Driftwood is the home screen.
 */
object FiskerLauncher {
    /** Fisker's home app (the same package as BackButtonService.FISKER). */
    const val PACKAGE = "com.tomtom.ivi.fisker.product.fiskerapp"

    /** This build handles the car's buttons itself (icc/CarButtons.kt, icc/CarKeys.kt), which Fisker's app did. */
    const val CAR_BUTTONS_IN_BUILD = true

    /** The only two SH lines Driftwood can send: whole, fixed strings. */
    enum class Command(val line: String) {
        REMOVE("SH pm hide com.tomtom.ivi.fisker.product.fiskerapp"),
        BRING_BACK("SH pm unhide com.tomtom.ivi.fisker.product.fiskerapp"),
    }

    /**
     * [REMOVED]: still on the system but hidden for this profile (what Remove does). [UNINSTALLED]: on the system but
     * uninstalled for this profile, not hidden; "pm unhide" can't bring that back, so it gets no button. [DISABLED]:
     * installed but switched off (Android's app settings, "pm disable-user"): it doesn't run and shows nothing, and
     * "pm unhide" doesn't switch it on, so no button either.
     */
    enum class State { INSTALLED, REMOVED, UNINSTALLED, DISABLED, UNKNOWN }

    sealed class Outcome {
        data class Done(val command: Command) : Outcome()
        /** The bridge answers but doesn't know SH yet. */
        object NoSh : Outcome()
        object BridgeDown : Outcome()
        /** Sent, but no reply line came in time: it may or may not have run (the status line says). */
        object NoAnswer : Outcome()
        /** Not sent: [why]. */
        data class Refused(val why: String) : Outcome()
        /** Anything else: the reply's first line (with the first output line, if any). */
        data class Other(val text: String) : Outcome()
    }

    /** Pure: the button for [state] (the opposite of it), or none while it isn't known. */
    fun commandFor(state: State): Command? = when (state) {
        State.INSTALLED -> Command.REMOVE
        State.REMOVED -> Command.BRING_BACK
        State.UNINSTALLED, State.DISABLED, State.UNKNOWN -> null
    }

    /** Pure: the status line. */
    fun stateText(state: State): String = when (state) {
        State.INSTALLED -> "Fisker's launcher: installed"
        State.REMOVED -> "Fisker's launcher: hidden (removed)"
        State.UNINSTALLED -> "Fisker's launcher: uninstalled for this profile, not hidden"
        State.DISABLED -> "Fisker's launcher: disabled (Android's app settings can enable it)"
        State.UNKNOWN -> "Fisker's launcher: not found on this screen"
    }

    /** Pure: the shell command behind [c], without the bridge prefix, e.g. "pm hide <package>". */
    fun shellCommand(c: Command): String = c.line.substringAfter(' ')

    /** Pure: the same command for a computer with ADB connected to the screen. */
    fun adbCommand(c: Command): String = "adb shell " + shellCommand(c)

    fun buttonText(c: Command): String = when (c) {
        Command.REMOVE -> "Remove Fisker's launcher"
        Command.BRING_BACK -> "Bring back Fisker's launcher"
    }

    /**
     * Pure: whether a Driftwood default that stands in for Fisker's launcher (the button lights, the ambient light, the
     * car's buttons) may act: always once the owner saved a choice in Driftwood ([ownerSaved]); by default only once
     * Fisker's launcher was looked for ([launcher], null: not yet, a few seconds after the start) and isn't installed
     * and shown, so the two apps don't fight over the same setting or press.
     */
    fun defaultMayAct(ownerSaved: Boolean, launcher: State?): Boolean = ownerSaved || (launcher != null && launcher != State.INSTALLED)

    /** Why the button is off on a car without the vehicle-data bridge (said before the confirmation, not after). */
    const val NEEDS_BRIDGE = "Needs the vehicle-data bridge"

    /**
     * Pure: null when [c] may be sent now, otherwise why not. ICC only, known Park only; Remove also needs Driftwood
     * to be the default home screen and a build that handles the car's buttons.
     */
    fun gate(c: Command, icc: Boolean, parked: Boolean, driftwoodIsHome: Boolean,
             carButtonsInBuild: Boolean = CAR_BUTTONS_IN_BUILD, bridge: Boolean = true): String? = when {
        !icc -> "Only on the car's own screen"
        !bridge -> NEEDS_BRIDGE
        !parked -> "Only in Park"
        c == Command.REMOVE && !carButtonsInBuild -> "Update Driftwood first: this version doesn't handle the car's buttons"
        c == Command.REMOVE && !driftwoodIsHome -> "Make Driftwood the home screen first, so the screen has a home without Fisker's launcher"
        else -> null
    }

    /** Pure: warnings shown before removing (they don't block it; [gate] does that). */
    fun warnings(driftwoodIsHome: Boolean, carButtonsOn: Boolean, carButtonsInBuild: Boolean = CAR_BUTTONS_IN_BUILD): List<String> {
        val w = ArrayList<String>()
        if (!driftwoodIsHome) w += "Driftwood isn't the home screen: without Fisker's launcher the screen would have no home app."
        if (!carButtonsInBuild) w += "This Driftwood doesn't handle the car's buttons: Home, temperature and fan would stop working."
        else if (!carButtonsOn) w += "\"Use the car's buttons\" is off: turn it on under Car buttons so Home, temperature and fan keep working."
        return w
    }

    fun confirmTitle(c: Command): String = when (c) {
        Command.REMOVE -> "Remove Fisker's launcher?"
        Command.BRING_BACK -> "Bring back Fisker's launcher?"
    }

    /** Pure: what the confirmation says. */
    fun confirmText(c: Command): String = when (c) {
        Command.REMOVE ->
            "Fisker's home app is hidden for this profile: Android stops listing and starting it. Driftwood stays the home " +
                "screen and handles the car's buttons.\n\n" +
                "You lose what lives in Fisker's app: TomTom navigation and maps, Alexa, and Fisker's phone, contacts and " +
                "settings screens.\n\n" +
                "It's reversible: nothing on the screen's system changes and the app's data stays. \"Bring back Fisker's " +
                "launcher\" (or a factory reset) shows it again, and a Fisker system update may too.\n\n" +
                "Restart the screen afterwards to finish."
        Command.BRING_BACK ->
            "Fisker's home app is shown again and comes back as it was (TomTom navigation and maps, Alexa, Fisker's phone, contacts and settings " +
                "screens). Driftwood stays installed.\n\nRestart the screen afterwards to finish."
    }

    /** Pure: the bridge's reply lines to [c] (null: no connection) as an [Outcome]. */
    fun outcome(c: Command, reply: List<String>?): Outcome {
        if (reply == null) return Outcome.BridgeDown
        val lines = reply.map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull() ?: return Outcome.Other("no response")
        if (noSh(first)) return Outcome.NoSh
        val out = lines.drop(1)
        // a failure line wins, whatever the exit code ("OK exit=0" then an exception is a failure)
        val bad = out.indexOfFirst { failed(it) }
        if (bad >= 0) {
            val l = out[bad]
            // "Exception occurred while executing:" is followed by the exception itself
            val shown = if (l.startsWith(EXCEPTION_LINE) && bad + 1 < out.size) "$l ${out[bad + 1]}" else l
            return Outcome.Other("$first · $shown".take(160))
        }
        if (first == "OK exit=0" && out.any { succeeded(c, it) }) return Outcome.Done(c)
        val shown = if (lines.size > 1) "$first · ${lines[1]}" else first
        return Outcome.Other(shown.take(160))
    }

    /** What "pm hide" / "pm unhide" print when they worked. */
    const val HIDDEN_LINE = "Package $PACKAGE new hidden state: true"
    const val SHOWN_LINE = "Package $PACKAGE new hidden state: false"

    /** What pm prints before the exception when a command threw (its exit code can still be 0). */
    const val EXCEPTION_LINE = "Exception occurred while executing"

    /** Pure: whether output line [line] says [c] worked: pm's own "new hidden state" line, for that command only. */
    fun succeeded(c: Command, line: String): Boolean = when (c) {
        Command.REMOVE -> line.trim() == HIDDEN_LINE
        Command.BRING_BACK -> line.trim() == SHOWN_LINE
    }

    /** Pure: whether output line [line] says the command failed ("Exception occurred while executing", "Error", "Failure"). */
    fun failed(line: String): Boolean {
        val t = line.trim()
        return t.startsWith(EXCEPTION_LINE) || t.startsWith("Error") || t.startsWith("Failure")
    }

    /** An exception's own line, the one after [EXCEPTION_LINE] ("java.lang.NullPointerException: ..."). */
    private val exceptionClass = Regex("""^(?:java|javax|android|com\.android)\.[\w.$]*(?:Exception|Error)\b""")

    /**
     * Pure: whether the reply is complete once [line] (an output line after "OK exit=<n>") has arrived: pm's last
     * line ([HIDDEN_LINE], [SHOWN_LINE], "Failure ...", "Error: ...") or, after [EXCEPTION_LINE], the exception's
     * own line (so it can be shown; the stack trace after it isn't needed). The bridge keeps the connection open, so
     * the reader stops here instead of waiting for it to close.
     */
    fun replyEnds(line: String): Boolean {
        val t = line.trim()
        return t == HIDDEN_LINE || t == SHOWN_LINE || t.startsWith("Failure") || t.startsWith("Error") ||
            exceptionClass.containsMatchIn(t)
    }

    /** Pure: the older bridge's answer to SH ("ERR unknown sub SH"). */
    fun noSh(first: String): Boolean {
        val t = first.trim()
        if (!t.startsWith("ERR")) return false
        val m = t.removePrefix("ERR").trimStart(' ', ':').lowercase()
        return m.startsWith("unknown sub") && Regex("\\bsh\\b").containsMatchIn(m)
    }

    /** Pure: what the owner sees after a try. */
    fun message(o: Outcome): String = when (o) {
        is Outcome.Done -> when (o.command) {
            Command.REMOVE -> "Hidden (removed) - restart the screen to finish"
            Command.BRING_BACK -> "Brought back - restart the screen"
        }
        Outcome.NoSh -> "Your bridge doesn't support this yet (needs a bridge with SH)"
        Outcome.BridgeDown -> "Vehicle data bridge not connected"
        Outcome.NoAnswer -> "No answer from the bridge - check the status above"
        is Outcome.Refused -> o.why
        is Outcome.Other -> o.text
    }

    /**
     * Pure: [ApplicationInfo] flags from a normal query ([visible]: null when Android doesn't show the package, as for
     * a hidden one) and from one that includes uninstalled and hidden packages ([present]) as a [State]: visible and
     * installed is INSTALLED. A hidden package keeps FLAG_INSTALLED (only the private hidden flag is added), so one
     * that is invisible to the normal query but still FLAG_INSTALLED is REMOVED (hidden); one whose FLAG_INSTALLED is
     * clear was uninstalled for this profile (UNINSTALLED: "pm unhide" would print "new hidden state: false" without
     * bringing it back, so no button); unknown to both, UNKNOWN. Visible but not [enabled]: DISABLED.
     */
    fun stateFromFlags(visible: Int?, present: Int?, enabled: Boolean = true): State {
        fun inst(f: Int?) = f != null && f and ApplicationInfo.FLAG_INSTALLED != 0
        return when {
            inst(visible) -> if (enabled) State.INSTALLED else State.DISABLED
            visible == null && inst(present) -> State.REMOVED
            visible != null || present != null -> State.UNINSTALLED
            else -> State.UNKNOWN
        }
    }

    /**
     * Pure: "pm list packages" output (installed and visible only, [installed]) and the same with -u ([all], hidden
     * and removed-but-kept included) as a [State]; null outputs (ADB didn't answer) give UNKNOWN. This can't tell
     * hidden from uninstalled-for-the-user; it only runs when Android's own package list knows nothing. [enabled]: the
     * list with -e (enabled packages only; null: not asked or no answer, taken as enabled).
     */
    fun stateFromPmList(installed: String?, all: String?, enabled: String? = installed): State {
        fun has(out: String?) = out?.lines()?.any { it.trim() == "package:$PACKAGE" } == true
        return when {
            has(installed) -> if (enabled == null || has(enabled)) State.INSTALLED else State.DISABLED
            installed != null && has(all) -> State.REMOVED
            else -> State.UNKNOWN
        }
    }

    /**
     * Read-only: whether Fisker's app is installed and visible for this user. Android's own package list first: a
     * hidden app is invisible to a normal query but still found with MATCH_UNINSTALLED_PACKAGES (which also finds one
     * that was uninstalled for the user but kept; FLAG_INSTALLED tells the two apart); the car's ADB ("pm list packages" against "-u") only if Android
     * can't tell. Off the main thread (the ADB fallback may take seconds).
     */
    fun state(context: Context): State {
        val pm = context.packageManager
        val visible = runCatching { pm.getApplicationInfo(PACKAGE, PackageManager.MATCH_DISABLED_COMPONENTS) }.getOrNull()
        val present = runCatching {
            pm.getApplicationInfo(PACKAGE,
                PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS).flags
        }.getOrNull()
        val s = stateFromFlags(visible?.flags, present, visible?.enabled ?: true)
        if (s != State.UNKNOWN) return s
        val installed = runCatching { LocalAdb.exec("pm list packages --user 0 $PACKAGE", 10_000, waitMs = 5_000) }.getOrNull()
        val all = installed?.let { runCatching { LocalAdb.exec("pm list packages -u --user 0 $PACKAGE", 10_000, waitMs = 5_000) }.getOrNull() }
        val enabled = installed?.let { runCatching { LocalAdb.exec("pm list packages -e --user 0 $PACKAGE", 10_000, waitMs = 5_000) }.getOrNull() }
        return stateFromPmList(installed, all, enabled)
    }

    /**
     * Sends [c] through the bridge (VhalBridge.fiskerLauncher: Park only, never on the main thread). Before the launcher
     * comes back, the car gets a screen sleep time again that it knows (icc/ScreenSleep.kt); without that it stays hidden.
     */
    fun run(context: Context, c: Command): Outcome =
        if (c == Command.BRING_BACK) ScreenSleep.beforeLauncher(context, refused = { Outcome.Refused(it) }) { VhalBridge.fiskerLauncher(c) }
        else VhalBridge.fiskerLauncher(c)
}

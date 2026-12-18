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
 *  - [Command.REMOVE]: "pm uninstall -k --user 0": removed for the car's user only; the app and its data stay on the
 *    screen's system image, so it is reversible.
 *  - [Command.BRING_BACK]: "pm install-existing": puts that same app back.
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
        REMOVE("SH pm uninstall -k --user 0 com.tomtom.ivi.fisker.product.fiskerapp"),
        BRING_BACK("SH pm install-existing com.tomtom.ivi.fisker.product.fiskerapp"),
    }

    enum class State { INSTALLED, REMOVED, UNKNOWN }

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
        State.UNKNOWN -> null
    }

    /** Pure: the status line. */
    fun stateText(state: State): String = when (state) {
        State.INSTALLED -> "Fisker's launcher: installed"
        State.REMOVED -> "Fisker's launcher: removed"
        State.UNKNOWN -> "Fisker's launcher: not found on this screen"
    }

    fun buttonText(c: Command): String = when (c) {
        Command.REMOVE -> "Remove Fisker's launcher"
        Command.BRING_BACK -> "Bring back Fisker's launcher"
    }

    /**
     * Pure: null when [c] may be sent now, otherwise why not. ICC only, known Park only; Remove also needs Driftwood
     * to be the default home screen and a build that handles the car's buttons.
     */
    fun gate(c: Command, icc: Boolean, parked: Boolean, driftwoodIsHome: Boolean,
             carButtonsInBuild: Boolean = CAR_BUTTONS_IN_BUILD): String? = when {
        !icc -> "Only on the car's own screen"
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
            "Fisker's home app is removed for the car's user. Driftwood stays the home screen and handles the car's buttons.\n\n" +
                "You lose what lives in Fisker's app: TomTom navigation and maps, Alexa, and Fisker's phone, contacts and " +
                "settings screens.\n\n" +
                "It's reversible: the app stays on the screen's system, and \"Bring back Fisker's launcher\" (or a factory " +
                "reset) puts it back. A Fisker system update may bring it back too.\n\n" +
                "Restart the screen afterwards to finish."
        Command.BRING_BACK ->
            "Fisker's home app comes back as it was (TomTom navigation and maps, Alexa, Fisker's phone, contacts and settings " +
                "screens). Driftwood stays installed.\n\nRestart the screen afterwards to finish."
    }

    /** Pure: the bridge's reply lines to [c] (null: no connection) as an [Outcome]. */
    fun outcome(c: Command, reply: List<String>?): Outcome {
        if (reply == null) return Outcome.BridgeDown
        val lines = reply.map { it.trim() }.filter { it.isNotEmpty() }
        val first = lines.firstOrNull() ?: return Outcome.Other("no response")
        if (first == "OK exit=0" && lines.drop(1).any { succeeded(c, it) }) return Outcome.Done(c)
        if (noSh(first)) return Outcome.NoSh
        val shown = if (lines.size > 1) "$first · ${lines[1]}" else first
        return Outcome.Other(shown.take(160))
    }

    /** What "pm install-existing" prints when it worked (it never prints "Success"). */
    const val INSTALLED_LINE = "Package $PACKAGE installed for user: 0"

    /**
     * Pure: whether output line [line] says [c] worked. "pm uninstall" prints "Success"; "pm install-existing" prints
     * [INSTALLED_LINE] instead.
     */
    fun succeeded(c: Command, line: String): Boolean = when (c) {
        Command.REMOVE -> line.trim() == "Success"
        Command.BRING_BACK -> line.trim() == INSTALLED_LINE
    }

    /**
     * Pure: whether the reply is complete once [line] (an output line after "OK exit=<n>") has arrived: pm's last
     * line for either command ("Success", "Failure ...", "Error: ...", [INSTALLED_LINE]). The bridge keeps the
     * connection open, so the reader stops here instead of waiting for it to close.
     */
    fun replyEnds(line: String): Boolean {
        val t = line.trim()
        return t == "Success" || t.startsWith("Failure") || t.startsWith("Error") || t == INSTALLED_LINE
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
            Command.REMOVE -> "Removed - restart the screen to finish"
            Command.BRING_BACK -> "Brought back - restart the screen"
        }
        Outcome.NoSh -> "Your bridge doesn't support this yet (needs a bridge with SH)"
        Outcome.BridgeDown -> "Vehicle data bridge not connected"
        Outcome.NoAnswer -> "No answer from the bridge - check the status above"
        is Outcome.Refused -> o.why
        is Outcome.Other -> o.text
    }

    /** Pure: [ApplicationInfo] flags (null: Android doesn't know the package) as a [State]. */
    fun stateFromFlags(flags: Int?): State = when {
        flags == null -> State.UNKNOWN
        flags and ApplicationInfo.FLAG_INSTALLED != 0 -> State.INSTALLED
        else -> State.REMOVED
    }

    /**
     * Pure: "pm list packages" output (installed only, [installed]) and the same with -u ([all], removed-but-kept
     * included) as a [State]; null outputs (ADB didn't answer) give UNKNOWN.
     */
    fun stateFromPmList(installed: String?, all: String?): State {
        fun has(out: String?) = out?.lines()?.any { it.trim() == "package:$PACKAGE" } == true
        return when {
            has(installed) -> State.INSTALLED
            installed != null && has(all) -> State.REMOVED
            else -> State.UNKNOWN
        }
    }

    /**
     * Read-only: whether Fisker's app is installed for this user. Android's own package list first (a removed-but-kept
     * app is still listed with FLAG_INSTALLED off); the car's ADB ("pm list packages") only if Android can't tell.
     * Off the main thread (the ADB fallback may take seconds).
     */
    fun state(context: Context): State {
        val flags = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES).flags
        }.getOrNull()
        if (flags != null) return stateFromFlags(flags)
        val installed = runCatching { LocalAdb.exec("pm list packages --user 0 $PACKAGE", 10_000, waitMs = 5_000) }.getOrNull()
        val all = installed?.let { runCatching { LocalAdb.exec("pm list packages -u --user 0 $PACKAGE", 10_000, waitMs = 5_000) }.getOrNull() }
        return stateFromPmList(installed, all)
    }

    /** Sends [c] through the bridge (VhalBridge.fiskerLauncher: Park only, never on the main thread). */
    fun run(c: Command): Outcome = VhalBridge.fiskerLauncher(c)
}

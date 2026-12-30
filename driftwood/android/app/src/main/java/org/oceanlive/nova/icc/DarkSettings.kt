package org.oceanlive.nova.icc

/**
 * Android's own Settings in the colours of Driftwood's look: dark with a dark look, as Android has them with a light one.
 * Two small add-ons do it (resource overlays, no code: android/darksettings), one for Android's Settings and one for the
 * car's first page of it. Android 8.1 knows a new one only after the car's screen has restarted once; from then on it
 * is switched at once and stays as it is. All pure (DarkSettingsTest); [DarkSettingsRunner] installs and switches.
 */
object DarkSettings {
    /** An add-on: its package, the app it colours, and its APK among Driftwood's assets. */
    enum class Part(val pkg: String, val target: String, val asset: String) {
        SETTINGS("org.oceanlive.nova.darksettings", "com.android.settings", "darksettings/settings.apk"),
        CAR("org.oceanlive.nova.darkcarsettings", "com.android.car.settings", "darksettings/carsettings.apk"),
    }

    /** Whether the add-ons are to be on: the look is dark now, and the owner lets Settings match it ([match]). */
    fun wanted(match: Boolean, light: Boolean): Boolean = match && !light

    /**
     * What "cmd overlay list" says: each add-on Android knows, and whether it is on ("[x] name", "[ ] name"). One it can't
     * use ("--- name") isn't known, and neither is a new one before the screen's restart.
     */
    fun listed(out: String): Map<String, Boolean> = out.lineSequence().mapNotNull { LINE.matchEntire(it.trim()) }
        .associate { it.groupValues[2] to (it.groupValues[1] == "x") }
    private val LINE = Regex("""\[([x ])] (\S+)""")

    /**
     * The add-ons to switch to [wanted]: the ones Android knows that aren't there yet, and of those that are on the [renewed]
     * ones. Android 8.1 goes on looking for the old file of an add-on updated meanwhile, and shows none of its colours until
     * it is switched off and on.
     */
    fun changes(listed: Map<String, Boolean>, wanted: Boolean, renewed: Set<Part> = emptySet()): List<Part> =
        Part.entries.filter { listed[it.pkg] == !wanted || (wanted && it in renewed && listed[it.pkg] == true) }

    /** The commands for one of the [changes]; [on]: how Android has it now. */
    fun commands(part: Part, on: Boolean, wanted: Boolean): List<String> = if (on && wanted) listOf(switch(part, false), switch(part, true)) else listOf(switch(part, wanted))

    /** The ones that are installed and that Android doesn't know yet: they start with the screen's next restart. */
    fun waiting(installed: Set<Part>, listed: Map<String, Boolean>): Boolean = installed.any { it.pkg !in listed }

    /** What to do about the switch now: nothing, later (its page would be drawn anew under the driver's hand), or [changes]. */
    enum class Step { DONE, WAIT, SWITCH }

    /** [front]: whether Settings is in front; null: Android didn't say, so it may be. */
    fun step(changes: List<Part>, front: Boolean?): Step = if (changes.isEmpty()) Step.DONE else if (front != false) Step.WAIT else Step.SWITCH

    /** Whether one of the two apps is in front, by the "ResumedActivity" lines of "dumpsys activity activities". */
    fun settingsInFront(dump: String): Boolean = dump.lineSequence().filter { "ResumedActivity" in it }
        .any { l -> Part.entries.any { " ${it.target}/" in l } }

    /** Whether to look after the add-ons now: once per start of Driftwood, with the option on, and only in Park. */
    fun mayInstall(match: Boolean, tried: Boolean, parked: Boolean): Boolean = match && !tried && parked

    /** Whether an add-on is to be installed: its app is there, and it is missing or older than the one Driftwood brings. */
    fun needed(targetThere: Boolean, installed: Long?, carried: Long): Boolean = targetThere && (installed == null || installed < carried)

    fun list(): String = piped("cmd overlay list --user 0")
    fun switch(part: Part, on: Boolean): String = piped("cmd overlay ${if (on) "enable" else "disable"} --user 0 ${part.pkg}")
    fun install(path: String): String = piped("pm install -r $path")
    fun uninstall(part: Part): String = piped("pm uninstall ${part.pkg}")

    /** With ADB's own stream as its input or output, "cmd" of Android 8.1 ends the whole connection: it gets neither. */
    private fun piped(command: String) = "$command </dev/null 2>&1 | cat"

    fun installed(out: String): Boolean = out.lineSequence().any { it.trim() == "Success" }

    /** Refused because the one that is there is signed with another key (from another build of Driftwood): it has to go first. */
    fun otherKey(out: String): Boolean = "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out
}

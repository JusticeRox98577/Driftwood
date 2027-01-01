package org.oceanlive.nova.icc

/**
 * Android's own Settings in the colours of Driftwood's look: dark with a dark look, as Android has them with a light one.
 * Small add-ons do it (resource overlays, no code: android/darksettings), one for Android's Settings, one for the car's
 * first page of it, two for its Files (dark, or only its keys higher), and two for Android's installer, whose full page with its keys on the lowest edge becomes a popup, dark
 * or light. Android 8.1 knows a new one only after the car's screen has restarted once; from then on it
 * is switched at once and stays as it is. All pure (DarkSettingsTest); [DarkSettingsRunner] installs and switches.
 */
object DarkSettings {
    /** An add-on: its package, the app it colours, and its APK among Driftwood's assets. */
    enum class Part(val pkg: String, val target: String, val asset: String) {
        SETTINGS("org.oceanlive.nova.darksettings", "com.android.settings", "darksettings/settings.apk"),
        CAR("org.oceanlive.nova.darkcarsettings", "com.android.car.settings", "darksettings/carsettings.apk"),
        FILES("org.oceanlive.nova.darkfiles", "com.android.documentsui", "darksettings/files.apk"),
        FILES_LIGHT("org.oceanlive.nova.lightfiles", "com.android.documentsui", "darksettings/fileslight.apk"),
        INSTALLER_DARK("org.oceanlive.nova.installerdark", INSTALLER, "darksettings/installerdark.apk"),
        INSTALLER_LIGHT("org.oceanlive.nova.installerlight", INSTALLER, "darksettings/installerlight.apk"),
    }
    private const val INSTALLER = "com.android.packageinstaller"
    /** The installer's styles the two name by number, and those numbers (darksettings/installer-ids.txt). Another installer is left as it is. */
    val INSTALLER_IDS = mapOf("MediumText" to 0x7f1000b9, "SmallText" to 0x7f100107, "TitleText" to 0x7f10017c, "LeanbackPreference" to 0x7f1000af, "LeanbackPreference.Category" to 0x7f1000b0)

    /** Whether [part] fits the app on this car; [id]: that app's number for one of its styles, 0 for none. */
    fun fits(part: Part, id: (String) -> Int): Boolean = part.target != INSTALLER || INSTALLER_IDS.all { (name, n) -> id(name) == n }

    /** The add-ons that are to be on with the look as it is now; none while the owner doesn't let Android match it ([match]). */
    fun wanted(match: Boolean, light: Boolean): Set<Part> = if (!match) emptySet() else if (light) setOf(Part.FILES_LIGHT, Part.INSTALLER_LIGHT) else setOf(Part.SETTINGS, Part.CAR, Part.FILES, Part.INSTALLER_DARK)

    /**
     * What "cmd overlay list" says: each add-on Android knows, and whether it is on ("[x] name", "[ ] name"). One it can't
     * use ("--- name") isn't known, and neither is a new one before the screen's restart.
     */
    fun listed(out: String): Map<String, Boolean> = out.lineSequence().mapNotNull { LINE.matchEntire(it.trim()) }
        .associate { it.groupValues[2] to (it.groupValues[1] == "x") }
    private val LINE = Regex("""\[([x ])] (\S+)""")

    /**
     * The add-ons to switch so that the [wanted] ones are on and the others off: the ones Android knows that aren't there yet, and of those that are on the [renewed]
     * ones. Android 8.1 goes on looking for the old file of an add-on updated meanwhile, and shows none of its colours until
     * it is switched off and on.
     */
    fun changes(listed: Map<String, Boolean>, wanted: Set<Part>, renewed: Set<Part> = emptySet()): List<Part> =
        Part.entries.filter { listed[it.pkg] == (it !in wanted) || (it in wanted && it in renewed && listed[it.pkg] == true) }

    /** The commands for one of the [changes]; [on]: how Android has it now. */
    fun commands(part: Part, on: Boolean, wanted: Boolean): List<String> = if (on && wanted) listOf(switch(part, false), switch(part, true)) else listOf(switch(part, wanted))

    /** The ones that are installed and that Android doesn't know yet: they start with the screen's next restart. */
    fun waiting(installed: Set<Part>, listed: Map<String, Boolean>): Boolean = installed.any { it.pkg !in listed }

    /** What to do about the switch now: nothing, later (its page would be drawn anew under the driver's hand), or [changes]. */
    enum class Step { DONE, WAIT, SWITCH }

    /** [front]: whether Settings is in front; null: Android didn't say, so it may be. */
    fun step(changes: List<Part>, front: Boolean?): Step = if (changes.isEmpty()) Step.DONE else if (front != false) Step.WAIT else Step.SWITCH

    /** Whether one of these apps is in front, by the "ResumedActivity" lines of "dumpsys activity activities". */
    fun settingsInFront(dump: String): Boolean = dump.lineSequence().filter { "ResumedActivity" in it }
        .any { l -> Part.entries.any { " ${it.target}/" in l } }

    /** Whether to look after the add-ons now: once per start of Driftwood, with the option on, and not while the car is known to drive. */
    fun mayInstall(match: Boolean, tried: Boolean, drives: Boolean): Boolean = match && !tried && !drives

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

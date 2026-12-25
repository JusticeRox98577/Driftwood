package org.oceanlive.nova

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What not every build has (BuildConfig.OWNER_PREVIEW_FEATURES and NOVA_ICC_TEST, app/build.gradle.kts; OwnerPreviewGateTest).
 *
 * [enabled]: the test builds, the owner's (iccFast, the app-icc channel) and the testers' (iccTester, channel "owner" of
 * app-icc-public: only the cars the owner put on the list get it). A new page or reading may start there; it is about what is
 * shown, never about what is sent. Today nothing waits there: with 2.7.0 all of it came to every build.
 *
 * What is sent to the car and hasn't been tried in one asks [untriedCommands], and the climate page's new controls
 * [newControls] on top of it. Nobody has seen in a car what those do: a build of your own that has them on is at your own risk.
 */
object OwnerPreview {
    val enabled: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES

    /**
     * Commands to the car that nobody has seen work yet: the owner's own car only, never a tester's. Everything that
     * writes to the car and isn't proven asks this, not [enabled].
     */
    val untriedCommands: Boolean get() = BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST

    /**
     * Pure: whether a reading nobody has compared with a car yet ([confirmed] false) says so where it stands: in every build
     * but the [owners], as that car is the one it is being compared in.
     */
    internal fun tellsGuess(confirmed: Boolean, owners: Boolean = untriedCommands): Boolean = !confirmed && !owners

    /** Pure: [words] made of such a reading, marked as one. */
    internal fun guess(words: String, confirmed: Boolean, owners: Boolean = untriedCommands): String = if (tellsGuess(confirmed, owners)) "$words (unconfirmed)" else words

    /** What becomes of a new car control (climate power, SYNC, the rear seats, the rear panel's lock, the screen's sleep time, the sound, the cheap hours, the driver display's brightness). */
    enum class NewControl {
        /** Everyone else's build, the testers' too: it isn't drawn, and nothing goes out. */
        NOT_HERE,
        /** The owner's car with the switch off, as it is at first: drawn, and a tap says where the switch is. */
        SWITCHED_OFF,
        /** The owner's car with the switch on: it goes out. */
        ON,
    }

    /** Pure: for a build with the [preview] features, the [owners] own or not, and the switch [on] or off. */
    internal fun newControl(preview: Boolean, owners: Boolean, on: Boolean): NewControl = when {
        !preview || !owners -> NewControl.NOT_HERE
        on -> NewControl.ON
        else -> NewControl.SWITCHED_OFF
    }

    /** The switch in Settings, Developer tools. */
    const val NEW_CONTROLS_SWITCH = "New car controls (untested)"
    /** What a tap on one says while the switch is off: where it is, by the names Settings has on OV Oops' pages. */
    const val NEW_CONTROLS_OFF = "switch on New car controls: Settings, Vehicle and Service, More, Developer tools"
    /** The same while Developer options is off: without it there are no Developer tools. */
    const val NEW_CONTROLS_NO_TOOLS = "switch on Developer options first: Settings, Software"
    /**
     * Pure: which of the two, with Developer options ([dev]) on or off, by the names on the screen: the one [list] of OV Oops
     * has no "More", and the other looks ([oops] false) have none of its nine names.
     */
    internal fun newControlsOff(dev: Boolean, oops: Boolean, list: Boolean): String = (if (dev) NEW_CONTROLS_OFF else NEW_CONTROLS_NO_TOOLS).let { w ->
        if (!oops) w.replace(", Vehicle and Service, More, ", ", ").replace("Settings, Software", "Settings, About") else if (list) w.replace(", More, ", ", ") else w
    }
    /** Whether Developer options is on, OV Oops is the look, and its Settings are one list; asked anew at each tap (replaceable in tests). */
    @Volatile internal var devOptions: () -> Boolean = { true }
    @Volatile internal var oops: () -> Boolean = { org.oceanlive.nova.ui.Stock.on }
    @Volatile internal var oneList: () -> Boolean = { org.oceanlive.nova.ui.StockSettingsLayout.isList }
    /** What a tap on a new car control says now, its switch being off: for the middle of a sentence, and as one of its own. */
    val newControlsOff: String get() = newControlsOff(devOptions(), oops(), oneList())
    val newControlsOffSaid: String get() = newControlsOff.replaceFirstChar { it.uppercaseChar() }
    /** Pure: whether [message] is one of these. */
    fun saysNewControlsOff(message: String): Boolean = listOf(NEW_CONTROLS_OFF, NEW_CONTROLS_NO_TOOLS).any { message.startsWith(it.substringBefore(": ") + ": ", ignoreCase = true) }
    private const val KEY = "newCarControls"
    /** A build that comes with it on (BuildConfig.OWN_SWITCHES) did so once: whoever switches it off afterwards keeps it off. */
    private const val KEY_GIVEN = "newCarControlsGiven"
    /** Pure: whether this build switches it on by itself now. */
    internal fun givesOnce(own: Boolean, untried: Boolean, given: Boolean): Boolean = own && untried && !given
    private val switch = MutableStateFlow(false)

    /** The switch, off until the owner turns it on (and until [load] has read it). It counts for nothing in the other builds: ask [newControls]. */
    val newControlsSwitch: StateFlow<Boolean> get() = switch

    /** Whether a new car control may go out now. The one place that says so: the vehicle-data bridge asks it before it sends one, the climate page before a tap. */
    val newControls: Boolean get() = newControl(BuildConfig.OWNER_PREVIEW_FEATURES, BuildConfig.NOVA_ICC_TEST, switch.value) == NewControl.ON

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Reads the switch at the start of the process (DriftwoodApp). */
    fun load(c: Context) {
        val app = c.applicationContext
        devOptions = { org.oceanlive.nova.ui.DevMode.on(app) }
        oneList = { org.oceanlive.nova.ui.StockSettingsLayout.flow(app).value }
        runCatching { prefs(c).let { p -> if (givesOnce(BuildConfig.OWN_SWITCHES, untriedCommands, p.getBoolean(KEY_GIVEN, false))) p.edit().putBoolean(KEY, true).putBoolean(KEY_GIVEN, true).apply() } }
        switch.value = untriedCommands && runCatching { prefs(c).getBoolean(KEY, false) }.getOrDefault(false)
    }

    fun setNewControls(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(KEY, on).apply()
        switch.value = untriedCommands && on
        org.oceanlive.nova.icc.ClimateOverlay.restyle()      // the Stock look's strip has SYNC only with it
    }

    /** Tests: the switch, without the setting. */
    internal fun setNewControlsForTest(on: Boolean) { switch.value = on }
}

package org.oceanlive.nova.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which tabs the owner keeps in the dock (Settings, Dock). Stored as the names of the HIDDEN tabs in prefs "nova",
 * so a tab added later (e.g. Charge) shows by default and needs nothing here. Home and Settings can't be hidden.
 */
object DockTabs {
    const val KEY = "dockHidden"
    /** Always in the dock: Home, and Settings (the only way back to this switch). */
    val ALWAYS: Set<Tab> = setOf(Tab.HOME, Tab.SETTINGS)

    /**
     * Pure: the tabs that can't be hidden. In the [stock] look Climate is one of them: the car's own menu and Home always
     * have it, and without it Home's corner stands empty. A choice made in another look stays saved for that one.
     */
    fun kept(stock: Boolean): Set<Tab> = if (stock) ALWAYS + Tab.CLIMATE else ALWAYS

    /** The tabs this device offers before the owner's choice (the platform rules). */
    fun platformTabs(hardware: Boolean, platform: org.oceanlive.nova.Platform, phone: Boolean = org.oceanlive.nova.phone.Calls.OFFERED): List<Tab> = when {
        // the Phone page: the Ocean's own screen, in a build that has it (phone/Calls.kt)
        hardware || platform != org.oceanlive.nova.Platform.ICC || !phone -> others(hardware, platform) - Tab.PHONE
        else -> others(hardware, platform)
    }

    private fun others(hardware: Boolean, platform: org.oceanlive.nova.Platform): List<Tab> = when {
        // Road (beta) reads driver assist through the head unit's vehicle-data bridge: the ICC only.
        hardware -> Tab.entries - Tab.STORE - Tab.CLIMATE - Tab.WATCH - Tab.ROAD
        // An AI box: no car log (Car), no climate strip, and its own Play Store instead of Nova's (x86) store.
        // Charge (nearby chargers), Route (the energy planner, from the car's own trip log) and Navigate (turn-by-turn)
        // are for the car's own screens: the ICC and Nova hardware.
        platform == org.oceanlive.nova.Platform.AI_BOX -> Tab.entries - Tab.STATUS - Tab.CLIMATE - Tab.CAR - Tab.STORE - Tab.CHARGE - Tab.ROUTE - Tab.NAVIGATE - Tab.ROAD
        platform == org.oceanlive.nova.Platform.ICC -> Tab.entries - Tab.STATUS
        else -> Tab.entries - Tab.STATUS - Tab.ROAD
    }

    /** [tabs] less the [hidden] names, in the same order; the [kept] ones always stay, unknown names are ignored. */
    fun filter(tabs: List<Tab>, hidden: Set<String>, stock: Boolean = false): List<Tab> = kept(stock).let { k -> tabs.filter { it in k || it.name !in hidden } }

    /**
     * Pure: [hidden] while a phone call is on ([inCall]) or its page is the [open] one: a page that was hidden is there for
     * the call, or its keys could be reached from nowhere, and goes again when it is left.
     */
    fun forCall(hidden: Set<String>, inCall: Boolean, open: Tab?): Set<String> = if (inCall || open == Tab.PHONE) hidden - Tab.PHONE.name else hidden

    /** The tabs the owner may switch off (for the Settings list). */
    fun hideable(tabs: List<Tab>, stock: Boolean = false): List<Tab> = kept(stock).let { k -> tabs.filter { it !in k } }

    private var flow: MutableStateFlow<Set<String>>? = null

    /** Pure: this device has [tab], but it was hidden here (or by the driver's profile): [tabs] are the ones shown. */
    fun isHidden(tab: Tab, platformTabs: Collection<Tab>, tabs: Collection<Tab>): Boolean = tab in platformTabs && tab !in tabs

    /** Pure: the first of [wanted] this dock shows (the owner may have hidden some), or null. */
    fun firstShown(tabs: Collection<Tab>, vararg wanted: Tab): Tab? = wanted.firstOrNull { it in tabs }

    private fun prefs(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** The hidden tab names, applied live. */
    fun flow(context: Context): StateFlow<Set<String>> = flow
        ?: MutableStateFlow(prefs(context).getStringSet(KEY, null)?.toSet() ?: emptySet()).also { flow = it }

    fun setShown(context: Context, tab: Tab, shown: Boolean) {
        if (tab in ALWAYS) return
        val now = flow(context).value
        save(context, if (shown) now - tab.name else now + tab.name)
    }

    /** Reads the saved choice again (a driver profile was just put in place, profile/Profiles.kt). */
    fun reload(context: Context) {
        val hidden = prefs(context).getStringSet(KEY, null)?.toSet() ?: emptySet()
        (flow(context) as MutableStateFlow).value = hidden
    }

    /** Every tab back in the dock. */
    fun reset(context: Context) = save(context, emptySet())

    private fun save(context: Context, hidden: Set<String>) {
        prefs(context).edit().putStringSet(KEY, HashSet(hidden)).apply()
        (flow(context) as MutableStateFlow).value = hidden
    }
}

/** Developer options (Settings), live: the dock's shortcuts and the tools they switch follow it at once. */
object DevMode {
    private const val KEY = "devMode"
    private var flow: MutableStateFlow<Boolean>? = null
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE)
    fun flow(c: Context): StateFlow<Boolean> = flow ?: MutableStateFlow(on(c)).also { flow = it }
    fun on(c: Context): Boolean = runCatching { prefs(c).getBoolean(KEY, false) }.getOrDefault(false)
    fun set(c: Context, on: Boolean) { prefs(c).edit().putBoolean(KEY, on).apply(); (flow(c) as MutableStateFlow).value = on }
}

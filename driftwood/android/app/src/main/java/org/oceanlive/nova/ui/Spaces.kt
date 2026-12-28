package org.oceanlive.nova.ui

/**
 * The launcher's five spaces (the redesign's left dock, docs/brand-driftwood.md): each holds one or more of the old
 * tabs as its segments. [Tab] stays the name of a page everywhere (LocalOpenTab, voice, help, deep links, the owner's
 * hidden tabs), so opening a tab lands on its space with that segment chosen.
 *
 * - Home: Home
 * - Drive: Navigate, Route, Charge
 * - Media: Media, Watch (video in Park only, as before)
 * - Car: Car (Controls), Battery, Climate, Status, Road (beta: the driver-assist view of the road, ICC only)
 * - Apps: Apps, Store, Settings
 */
enum class Space(val label: String, val icon: NovaIcon, val tabs: List<Tab>) {
    HOME("Home", NovaIcon.HOME, listOf(Tab.HOME)),
    DRIVE("Drive", NovaIcon.NAVIGATE, listOf(Tab.NAVIGATE, Tab.ROUTE, Tab.CHARGE)),
    MEDIA("Media", NovaIcon.MUSIC, listOf(Tab.MEDIA, Tab.PHONE, Tab.WATCH)),
    CAR("Car", NovaIcon.CAR, listOf(Tab.CAR, Tab.BATTERY, Tab.CLIMATE, Tab.STATUS, Tab.ROAD)),
    APPS("Apps", NovaIcon.APPS, listOf(Tab.APPS, Tab.STORE, Tab.SETTINGS)),
}

/** Pure: the tab-to-space mapping and what the dock shows for a list of offered tabs. */
object Spaces {
    /** The space a [tab] lives in (every tab is in exactly one). */
    fun of(tab: Tab): Space = Space.entries.first { tab in it.tabs }

    /** A segment's name on its space's chips ("Controls" for the Car page, "Listen" for Media). */
    fun segmentLabel(tab: Tab): String = when (tab) {
        Tab.CAR -> "Controls"
        Tab.MEDIA -> "Listen"
        else -> tab.label
    }

    /** The spaces with at least one of [tabs] offered, in dock order (Home and Apps always, as Home and Settings always are). */
    fun visible(tabs: List<Tab>): List<Space> = Space.entries.filter { s -> s.tabs.any { it in tabs } }

    /** The segments of [space] that are offered (in [tabs]), in the space's order. */
    fun segments(space: Space, tabs: List<Tab>): List<Tab> = space.tabs.filter { it in tabs }

    /**
     * The tab to open when the driver taps [space] in the dock: the segment last used there ([last]) if still offered,
     * else the space's first offered segment, else Home.
     */
    fun entry(space: Space, tabs: List<Tab>, last: Tab?): Tab =
        last?.takeIf { it in tabs && of(it) == space } ?: segments(space, tabs).firstOrNull() ?: Tab.HOME
}
